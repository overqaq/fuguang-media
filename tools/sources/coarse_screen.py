#!/usr/bin/env python3
"""可达阶段粗筛：全探之前先用一次轻量请求把明显死的候选拒掉（第十二轮）。

背景（雷799 实测）：host 预筛只砍掉 9% 候选，时间大头在可达全探——
`check_source_sla.probe_alive` 每条要拉清单（最多 2MB）+ 下一个首分片，
失败还重拉 3 次（雷732 GSLB 必须重拉），最坏一条 ~40 秒。
彻底不通的候选（实测 CCTV-2 那批 33 条里 22 条两轮都不通）
照样把这套流程走完，纯浪费。

判据（**保守优先**，误杀一条活线比多探一条死线贵得多）：
  1) 只拒「有定论的死」：
     - 每次尝试都拿到 HTTP >= 400（服务器明确拒绝）；
     - 每次尝试都是连接层失败（连不上 / DNS 失败 / 拒连）；
     - 两次都超时，且第二次给了比第一次长一倍的宽限（慢但活着的线放行）。
  2) 拿不准一律放行去全探：3xx、403/405（HEAD/Range 被禁）、
     空响应、curl 自身报错、第一次超时第二次通——都不算死。
  3) 粗筛只做「提前拒收」，**不改变** SLA 的 usable 判据：
     活线判定仍然是雷764 那三条（可达 + 有声音 + 台标对得上）。
  4) 可追溯：每条拒收记 url / reason / 耗时 / 每次尝试的原始结果。

**实测结论（第十二轮，30 条真实候选）：默认不启用。**
  关粗筛            全探 30 条            86.4s
  开粗筛（安全档）  粗筛 16.1s + 全探 27 条 93.0s   → 慢 7.6%，误杀 0
  开粗筛（激进档）  粗筛 + 全探 10 条      57.0s   → 快 34%，但误杀 1/20（5%）
原因：全探本来就 12 路并发，死线的耗时和好线的耗时在墙上时间里是**重叠**的，
粗筛省不下多少；而保守判据（空响应不算死，雷732 抖动主机）又让它只拒 3/30。
激进档把「空响应两次」判死能快 34%，但实测误杀了 173.208.212.130 那条
（空响应两次、全探第三次就通）——误杀一条活线比多探一条死线贵，不划算。
所以：工具留着（并发低、串行探测的场合仍然有用），**挖掘链路默认不加这一层**。

用法:
  python3 tools/sources/coarse_screen.py --candidates cand.json --out kept.json \
      --evidence ev.json [--workers 12] [--disable]
候选格式：[{"channel","url"}] 或 ["url", ...] 或 [["台","url"]]
退出码: 0=正常 1=参数/文件问题
"""
from __future__ import annotations

import argparse
import concurrent.futures
import datetime as dt
import json
import os
import subprocess
import sys
import time
from urllib.parse import urlsplit

UA = ("Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120 Mobile Safari/537.36")

# 连接层失败的 curl 退出码（这些是「有定论的死」）：
# 5= Couldn't resolve proxy, 6= Couldn't resolve host, 7= Failed to connect,
# 52= Empty reply from server —— **不算有定论的死**（实测 173.208.212.130 空响应两次，
# 全探第三次就通了，是雷732 那类抖动主机），单独归成 empty_reply 放行。
_CONNECT_FAIL = {"5", "6", "7"}
_EMPTY_REPLY = {"52"}


def _curl_once(url: str, timeout: float) -> dict:
    """一次轻量请求：跟跳转、只取头部（最多 64KB）、不下载分片。

    两个坑：① `-w` 的格式串**不能以 `@` 开头**（curl 会把 `@xxx` 当文件名读，
    exit 26 `option -w: error encountered when reading a file`，整条秒失败），
    前面必须给个换行；失败原因用 curl 退出码判，不要用 `%{errormsg}`；
    ② 不要加 `-r 0-8191`：相当多服务器对 Range 请求直接回 4xx，会被当成「明确死」误杀。
    """
    cmd = ["curl", "-sS", "--noproxy", "*", "-L", "--max-redirs", "3",
           "--max-time", f"{timeout:.1f}", "--max-filesize", "65536",
           "-A", UA, "-o", "-", "-w", "\n@@CODE=%{http_code}", url]
    t0 = time.time()
    try:
        p = subprocess.run(cmd, capture_output=True, timeout=timeout + 2)
    except subprocess.TimeoutExpired:
        return {"verdict": "timeout", "ms": int((time.time() - t0) * 1000)}
    err = p.returncode or 0
    tail = p.stderr.decode("utf-8", "replace").strip()
    ms = int((time.time() - t0) * 1000)
    if err:
        # 22 = --max-filesize 提前断开（内容比 64KB 大，说明拉得通 = 活）
        if err == 22:
            return {"verdict": "alive", "http": "200", "ms": ms}
        # 28 = curl 自己 --max-time 到点（不是 subprocess 杀的），这就是超时，
        # 别归成 curl_error——不然「两次都超时 = 死」这条永远触发不了。
        if err == 28:
            return {"verdict": "timeout", "ms": ms}
        if str(err) in _EMPTY_REPLY:
            return {"verdict": "empty_reply", "curl_exit": str(err), "detail": tail[:80], "ms": ms}
        return {"verdict": "connect" if str(err) in _CONNECT_FAIL else "curl_error",
                "curl_exit": str(err), "detail": tail[:80], "ms": ms}
    out = p.stdout.decode("utf-8", "replace")
    code = ""
    if "@@CODE=" in out:
        try:
            code = out.rsplit("@@CODE=", 1)[1].strip()[:3]
        except IndexError:
            code = ""
    if code.startswith("2") or code.startswith("3"):
        return {"verdict": "alive", "http": code, "ms": ms}
    if code and code[0] in "45":
        return {"verdict": "http_error", "http": code, "ms": ms}
    # 200 但没读到内容 / 空响应：拿不准，放行
    return {"verdict": "unknown", "http": code, "ms": ms}


def coarse_probe(url: str, t1: float = 3.0, t2: float = 6.0) -> dict:
    """粗筛一条。返回 {"dead": bool, "reason": str, "ms": int, "tries": [...]}。"""
    if not url.lower().startswith("http"):
        return {"dead": False, "reason": "not_http", "ms": 0, "tries": []}
    tries = [_curl_once(url, t1)]
    if tries[0]["verdict"] in ("alive", "unknown", "curl_error", "empty_reply"):
        return {"dead": False, "reason": tries[0]["verdict"],
                "ms": tries[0]["ms"], "tries": tries}
    tries.append(_curl_once(url, t2))          # 第二次给双倍宽限，慢线放行
    v1, v2 = tries[0]["verdict"], tries[1]["verdict"]
    if v2 in ("alive", "unknown", "curl_error", "empty_reply"):
        return {"dead": False, "reason": f"{v1}_then_{v2}",
                "ms": sum(t["ms"] for t in tries), "tries": tries}
    if v2 == "timeout":
        # 两次都超时才算死（第二次已经是 t2 宽限）；第一次超时第二次不通也算慢，放行
        if v1 != "timeout":
            return {"dead": False, "reason": f"{v1}_then_timeout",
                    "ms": sum(t["ms"] for t in tries), "tries": tries}
        return {"dead": True, "reason": "timeout_twice",
                "ms": sum(t["ms"] for t in tries), "tries": tries}
    if v1 == "http_error" and v2 == "http_error":
        return {"dead": True, "reason": f"http_{tries[1].get('http', '?')}_twice",
                "ms": sum(t["ms"] for t in tries), "tries": tries}
    if v1 == "connect" and v2 == "connect":
        return {"dead": True, "reason": "connect_fail_twice",
                "ms": sum(t["ms"] for t in tries), "tries": tries}
    # 两次尝试都没拿到过一个 HTTP 状态码（超时 / 连不上 / 空响应），
    # 且至少一次是硬连接失败——直播源不会这样：这就是有定论的死。
    no_status = {"timeout", "connect"}
    if v1 in no_status and v2 in no_status and ("connect" in (v1, v2)):
        return {"dead": True, "reason": f"no_response_twice({v1}+{v2})",
                "ms": sum(t["ms"] for t in tries), "tries": tries}
    # 一连接失败一 HTTP 错这种混搭：不算有定论，放行
    return {"dead": False, "reason": f"{v1}_then_{v2}",
            "ms": sum(t["ms"] for t in tries), "tries": tries}


def screen(urls, workers: int = 12, enabled: bool = True,
           probe=coarse_probe) -> tuple:
    """返回 (放行的 url 列表, 拒收记录列表)。enabled=False 时全放行（老行为）。"""
    if not enabled:
        return list(urls), []
    kept, rejected = [], []
    with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, workers)) as ex:
        futs = {ex.submit(probe, u): u for u in urls}
        for fut in concurrent.futures.as_completed(futs):
            u = futs[fut]
            try:
                res = fut.result()
            except Exception as exc:  # noqa: BLE001  粗筛自己坏了不能带崩一轮
                kept.append(u)
                continue
            if res.get("dead"):
                rejected.append({"url": u, "reason": res.get("reason", ""),
                                 "ms": res.get("ms", 0), "tries": res.get("tries", [])})
            else:
                kept.append(u)
    return kept, rejected


def _norm(raw):
    out = []
    for r in raw if isinstance(raw, list) else []:
        if isinstance(r, dict) and r.get("url"):
            out.append(r["url"])
        elif isinstance(r, (list, tuple)) and len(r) >= 2:
            out.append(r[1])
        elif isinstance(r, str):
            out.append(r)
    return [u for u in out if isinstance(u, str) and u.strip()]


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--candidates", required=True)
    ap.add_argument("--out", default="", help="放行清单（json 列表）")
    ap.add_argument("--evidence", default="", help="拒收记录（可追溯）")
    ap.add_argument("--workers", type=int, default=12)
    ap.add_argument("--disable", action="store_true", help="关掉粗筛（对照跑）")
    args = ap.parse_args()
    try:
        urls = _norm(json.load(open(args.candidates, encoding="utf-8")))
    except (OSError, ValueError) as exc:
        print(f"COARSE 候选读不到（{exc}）", file=sys.stderr)
        return 1
    t0 = time.time()
    kept, rejected = screen(urls, args.workers, enabled=not args.disable)
    secs = round(time.time() - t0, 1)
    print(f"COARSE 候选 {len(urls)} 条 → 粗筛拒收 {len(rejected)} 条 → 送全探 {len(kept)} 条"
          f"（粗筛耗时 {secs}s，开关={'关' if args.disable else '开'}）")
    for r in rejected[:10]:
        print(f"  拒 {r['reason']:22s} {r['ms']:5d}ms  {r['url'][:66]}")
    if len(rejected) > 10:
        print(f"  ...另 {len(rejected) - 10} 条")
    if args.out:
        json.dump(kept, open(args.out, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
        print(f"COARSE 放行 {len(kept)} 条 -> {args.out}")
    if args.evidence:
        doc = {"at": dt.datetime.now(dt.timezone.utc).isoformat(timespec="seconds"),
               "enabled": not args.disable, "candidates": len(urls),
               "rejected_count": len(rejected), "to_full_probe": len(kept),
               "coarse_secs": secs, "rejected": rejected}
        os.makedirs(os.path.dirname(os.path.abspath(args.evidence)) or ".", exist_ok=True)
        json.dump(doc, open(args.evidence, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
        print(f"COARSE 证据 -> {args.evidence}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
