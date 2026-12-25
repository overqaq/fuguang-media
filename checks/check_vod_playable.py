#!/usr/bin/env python3
"""S2 影视可播闸门：checks/check_vod_playable.py（四格 work/taskbook_vod_gate.md，
sha256 前16 4b37ae97162c50cc；通用条款 v2.2 §1/§1b/§17 照贴）。

输入 vod_sample.json（S1 产物）。逐条走与端上同一条解析链口径：
  L1 地址可达：对样本 play_url 用端上 VodPlayUrlParser 同规则拆线路/分集
      （$$$ 分线路、# 分集、name$url），取首集播放地址（端上 VodPlayPlanner.pickEpisode
      对 movie/无记忆 tv 均取 episodes.first()），HEAD/GET 拿到 HTTP 2xx/3xx/403 之外
      的可达响应即 L1 记 OK（403 记 REJECTED 归因 403）。
  L2 首分片实拉：对 L1 拿到的地址发 `Range: bytes=0-1023`（与端上
      VodPoolCoordinator.probeMedia 完全同判定：2xx 且 body 头含 #EXTM3U/#EXT-X-
      或 Content-Type 为 mpegurl/video/*\/octet-stream），过则 L2 OK。
  L3 解码器起：本脚本不跑解码器（AVD 首帧属 S3 设备段），恒记 SKIPPED，仅归因用。
三级记法只作失败归因，不作通过依据；**通过 = L2 OK**（与端上 VOD_START 同口径）。

失败模式分类：无源（无播放线路/无 http 地址）/ 解析失败（详情拆不出地址）/
403 / 超时 / 其他拒绝（DNS、连接拒绝、非媒体内容等）。

--selftest：内置三反例（无源页面、403、超时），必须 3/3 判 FAIL，否则 exit 2。
退出码：可播率 ≥60% → 0；<60% → 1；工具异常 → 2。

首跑只写文件令：每条查询/请求返回即 append 落盘 raw/（UTC + 原始行）；落盘优先于分析。
同一请求重试 ≤2（§1/§1b：环境失败第 2 次即停）。

用法：
  python3 checks/check_vod_playable.py --sample <vod_sample.json> --raw-dir <dir> [--limit N]
  python3 checks/check_vod_playable.py --selftest
"""
import argparse
import json
import math
import os
import re
import subprocess
import sys
import time
from collections import Counter
from datetime import datetime, timezone

UA = "Mozilla/5.0 (Linux; Android 14) Fuguang/0.5"
CURL = ["curl", "-g", "--noproxy", "*", "-m", "8", "-sS", "--compressed"]
PASS_LINE = 0.60
MAX_TRIES = 2  # §1：同一请求重试 ≤2


def utcnow():
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


# ---------- 与端上同口径的解析（VodPlayUrlParser 的 Python 等价实现） ----------

def parse_play_url(play_from, play_url):
    """端上 VodPlayUrlParser 等价：返回 [(line_name, [(ep_name, url), ...]), ...]"""
    if not play_url or not play_url.strip():
        return []
    url_parts = play_url.split("$$$")
    from_parts = play_from.split("$$$") if play_from and play_from.strip() else [""] * len(url_parts)
    n = min(len(from_parts), len(url_parts))
    lines = []
    for i in range(n):
        name = from_parts[i].strip() or f"线路{i + 1}"
        eps = []
        for seg in url_parts[i].split("#"):
            pos = seg.find("$")
            if pos < 0:
                continue
            ep_name = seg[:pos].strip()
            url = seg[pos + 1:].strip()
            if not url:
                continue
            eps.append((ep_name, url))
        lines.append((name, eps))
    return lines


def is_direct_media(url):
    """端上 VodPlayPlanner.isDirectMedia / VodPoolCoordinator.isDirectMedia 等价。"""
    lower = url.lower()
    if not lower.startswith("http"):
        return False
    path = lower.split("?", 1)[0]
    return (path.endswith(".m3u8") or path.endswith(".mp4")
            or "/index.m3u8" in path or path.endswith(".mkv"))


def pick_first_episode(lines):
    """端上口径：VodPlayPlanner.pickLine 优先选含直连媒体地址（isDirectMedia）的线路，
    再 pickEpisode 取首集（movie/无记忆 tv 均 episodes.first()）。"""
    first_any = None
    for _, eps in lines:
        if not eps:
            continue
        if first_any is None:
            first_any = eps[0]
        for ep in eps:
            if is_direct_media(ep[1]):
                return ep
    return first_any


# ---------- HTTP（curl，与端上 OkHttp 判定等价） ----------

def curl_probe(url, referer=None, timeout=8):
    """GET + Range 0-1023，返回 dict(http, rc, ms, head, ctype)."""
    cmd = CURL + ["-A", UA, "-r", "0-1023", "-o", "-",
                  "-w", "\n__CODE__%{http_code}__CT__%{content_type}", "-L", url]
    if referer:
        cmd += ["-e", referer]
    t0 = time.time()
    try:
        p = subprocess.run(cmd, capture_output=True, timeout=timeout + 3)
    except subprocess.TimeoutExpired:
        return {"http": None, "rc": "timeout", "ms": int((time.time() - t0) * 1000),
                "head": "", "ctype": ""}
    ms = int((time.time() - t0) * 1000)
    body = p.stdout.decode("utf-8", "replace")
    tail = body.rpartition("__CODE__")[2]
    code, _, ctype = tail.partition("__CT__")
    head = body.rpartition("__CODE__")[0][:512]
    rc = "rc_%d" % p.returncode if p.returncode != 0 else 0
    return {"http": code.strip(), "rc": rc, "ms": ms, "head": head, "ctype": ctype.strip().lower()}


def is_media_head(head, ctype):
    """端上 VodPoolCoordinator.probeMedia 的 OK 判定等价。"""
    if "mpegurl" in ctype or ctype.startswith("video/") or "octet-stream" in ctype:
        return True
    return head.startswith("#EXTM3U") or "#EXT-X-" in head


def classify_fail(probe):
    """失败模式归因。"""
    if probe is None:
        return "无源"
    rc = probe.get("rc")
    http = probe.get("http") or ""
    if rc == "timeout" or rc == "rc_28":
        return "超时"
    if http == "403":
        return "403"
    if rc in ("rc_6",):  # couldn't resolve host
        return "DNS失败"
    if rc in ("rc_7", "rc_22", "rc_35", "rc_52", "rc_56"):
        return "连接拒绝/中断"
    if http and not http.startswith("2") and not http.startswith("3"):
        return f"HTTP{http}"
    return "非媒体内容"


# ---------- 单条样本探测 ----------

def probe_item(item, raw_dir):
    rec = {
        "utc": utcnow(), "provider": item["provider"], "source_id": item["source_id"],
        "category": item["category"], "title": item["title"], "vod_id": item["vod_id"],
        "hot_rank_in_provider_top200": item.get("hot_rank_in_provider_top200"),
    }
    lines = parse_play_url(item.get("play_from"), item.get("play_url"))
    rec["n_lines"] = len(lines)
    first = pick_first_episode(lines)
    if first is None:
        rec.update(L1="FAIL", L2="FAIL", L3="SKIPPED", fail_mode="无源",
                   fail_detail="样本无可用播放地址（play_url 拆不出 http 分集）")
        _append(raw_dir, rec)
        return rec
    ep_name, url = first
    rec["first_ep"] = ep_name
    rec["play_addr"] = url
    if not url.startswith("http"):
        rec.update(L1="FAIL", L2="FAIL", L3="SKIPPED", fail_mode="解析失败",
                   fail_detail=f"首集地址非 http: {url[:60]}")
        _append(raw_dir, rec)
        return rec
    referer = item.get("api_base") if item.get("needs_referer") else None
    stub = item.get("_stub")
    probe = None
    for attempt in range(1, MAX_TRIES + 1):
        if stub == "timeout":
            # 本地 fixture 挂起 12s > curl -m 8：真走 curl 超时路径（rc_28）
            probe = curl_probe(url, referer=referer)
        else:
            probe = curl_probe(url, referer=referer)
        rec[f"try{attempt}"] = {"http": probe["http"], "rc": probe["rc"], "ms": probe["ms"]}
        if probe["http"] and (probe["http"].startswith("2") or probe["http"].startswith("3")):
            break
        if probe["http"] == "403":
            break  # 403 是确定性拒绝，不重试（§1b 环境失败第 2 次即停）
        if probe["rc"] in ("rc_6", "rc_7"):
            break  # DNS/拒连确定性，重试无益
    # L1：拿到任何 HTTP 响应（含 4xx）= 地址可达；无响应（超时/DNS）= L1 FAIL
    if probe["http"] and probe["http"] != "000":
        rec["L1"] = "OK" if probe["http"].startswith(("2", "3")) else "REJECTED"
    else:
        rec["L1"] = "FAIL"
    # L2：端上同判定
    l2_ok = (probe["http"] or "").startswith("2") and is_media_head(probe["head"], probe["ctype"])
    rec["L2"] = "OK" if l2_ok else "FAIL"
    rec["L3"] = "SKIPPED"  # 解码器起 = S3 AVD 段，本脚本不判
    if rec["L2"] != "OK":
        rec["fail_mode"] = classify_fail(probe)
        rec["fail_detail"] = f"http={probe['http']} rc={probe['rc']} ctype={probe['ctype'][:40]}"
    _append(raw_dir, rec)
    return rec


def _append(raw_dir, rec):
    os.makedirs(raw_dir, exist_ok=True)
    with open(os.path.join(raw_dir, "s3_probe_raw.jsonl"), "a", encoding="utf-8") as fh:
        fh.write(json.dumps(rec, ensure_ascii=False) + "\n")


# ---------- Wilson 95% CI ----------

def wilson_ci(k, n, z=1.96):
    if n == 0:
        return (0.0, 0.0)
    p = k / n
    d = 1 + z * z / n
    c = p + z * z / (2 * n)
    s = z * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n))
    return ((c - s) / d, (c + s) / d)


# ---------- selftest（§12 脏样本自测：三反例必须 3/3 判 FAIL） ----------

SELFTEST_CASES = [
    # 三反例走本地 fixture（不依赖外网，防外网抖动误判工具坏）：
    # 无源 = play_url 拆不出地址；403 = fixture 回 403；超时 = fixture 挂起 12s > curl -m 8。
    ("无源", {"provider": "自测", "source_id": "self", "category": "movie",
              "title": "自测-无源页面", "vod_id": -1, "play_from": "", "play_url": ""}),
    ("403", {"provider": "自测", "source_id": "self", "category": "movie",
             "title": "自测-403", "vod_id": -2, "play_from": "self",
             "play_url": "正片$http://127.0.0.1:{port}/stub403/index.m3u8"}),
    ("超时", {"provider": "自测", "source_id": "self", "category": "movie",
              "title": "自测-超时", "vod_id": -3, "play_from": "self",
              "play_url": "正片$http://127.0.0.1:{port}/stubtimeout/index.m3u8"}),
]


def selftest(raw_dir):
    import http.server
    import socketserver
    import threading

    class Stub(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            if "403" in self.path:
                self.send_response(403)
                self.end_headers()
            else:  # 挂起直到 curl -m 8 触发超时
                time.sleep(12)
                self.send_response(200)
                self.end_headers()

        def log_message(self, *args):
            pass

    class Tc(socketserver.ThreadingTCPServer):
        allow_reuse_address = True
        daemon_threads = True

    try:
        srv = Tc(("127.0.0.1", 0), Stub)
    except OSError as e:
        print(f"[selftest] 本地 fixture 起不来（环境失败）: {e}", file=sys.stderr)
        return 2
    port = srv.server_address[1]
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    results = []
    try:
        for expect_mode, item in SELFTEST_CASES:
            it = {k: (v.replace("{port}", str(port)) if isinstance(v, str) else v)
                  for k, v in item.items()}
            rec = probe_item(it, raw_dir)
            ok = rec["L2"] == "FAIL" and rec.get("fail_mode") == expect_mode
            results.append((expect_mode, rec.get("fail_mode"), rec["L2"], ok))
    finally:
        srv.shutdown()
        srv.server_close()
    for mode, got, l2, ok in results:
        print(f"[selftest] 反例={mode} 判定L2={l2} 归因={got} -> {'FAIL(正确)' if ok else 'PASS(错误!)'}")
    n_fail = sum(1 for r in results if r[3])
    print(f"[selftest] {n_fail}/3 反例判 FAIL")
    if n_fail != 3:
        print("[selftest] exit 2（工具坏，不是数据好）")
        return 2
    return 0


# ---------- 主流程 ----------

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--sample")
    ap.add_argument("--raw-dir", default="outputs/evidence/vod_gate/raw")
    ap.add_argument("--limit", type=int, default=0)
    ap.add_argument("--selftest", action="store_true")
    a = ap.parse_args()

    if a.selftest:
        sys.exit(selftest(a.raw_dir))

    if not a.sample:
        print("缺 --sample 或 --selftest", file=sys.stderr)
        sys.exit(2)
    try:
        sample = json.load(open(a.sample))
        items = sample["items"]
        if a.limit:
            items = items[: a.limit]
    except Exception as e:
        print(f"工具异常: {e}", file=sys.stderr)
        sys.exit(2)

    recs = []
    for i, it in enumerate(items, 1):
        rec = probe_item(it, a.raw_dir)
        recs.append(rec)
        print(f"[{i}/{len(items)}] {rec['provider']} {rec['title'][:24]} "
              f"L1={rec['L1']} L2={rec['L2']} {rec.get('fail_mode', '')}", flush=True)

    n = len(recs)
    ok = sum(1 for r in recs if r["L2"] == "OK")
    rate = ok / n if n else 0.0
    lo, hi = wilson_ci(ok, n)
    modes = Counter(r.get("fail_mode") for r in recs if r["L2"] != "OK")
    prov = Counter(r["source_id"] for r in recs)
    prov_ok = Counter(r["source_id"] for r in recs if r["L2"] == "OK")
    out = {
        "snapshot_utc": sample.get("snapshot_utc"),
        "run_utc": utcnow(),
        "seed": sample.get("seed"),
        "n": n, "l2_ok": ok, "playable_rate": round(rate, 4),
        "wilson95_ci": [round(lo, 4), round(hi, 4)],
        "fail_modes": dict(modes),
        "provider_dist": {k: f"{prov_ok[k]}/{prov[k]}" for k in sorted(prov)},
        "pass_line": PASS_LINE,
        "verdict": "PASS" if rate >= PASS_LINE else "FAIL",
    }
    print(json.dumps(out, ensure_ascii=False, indent=1))
    with open(os.path.join(a.raw_dir, "s3_summary.json"), "w", encoding="utf-8") as fh:
        json.dump(out, fh, ensure_ascii=False, indent=1)
    sys.exit(0 if rate >= PASS_LINE else 1)


if __name__ == "__main__":
    try:
        main()
    except SystemExit:
        raise
    except Exception as e:
        import traceback
        traceback.print_exc()
        print("工具异常", file=sys.stderr)
        sys.exit(2)
