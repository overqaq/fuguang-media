#!/usr/bin/env python3
"""点播采集源实测一轮（Mac 侧，6 小时周期用）。

为什么要本地测而不是海外 VPS 测：这些 maccms 站基本都是国内 CDN，海外 VPS 直连
测出来的延迟对中国用户没有代表性；家里 Mac 是电信出口，跟用户侧同构。

口径（照 tools/vod/probe_cms_sources.py 的雷 700 打法）：
  本机开着 TUN 代理时系统 DNS 被劫持成 fake-ip，`--noproxy '*'` 挡不住 TUN。
  所以先 DoH 拿真 IP，再 `curl --resolve 域名:端口:真IP` 直连。

每条源测三件事：
  1) 接口活不活（HTTP 2xx + JSON 能解析）
  2) 有没有内容（maccms `total` > 0）
  3) 能不能给出可播地址（ac=detail 首条的 vod_play_url 里有 http 直链）

用法: python3 tools/sources/probe_vod_round.py [--out DIR] [--timeout 8]
输出: DIR/vod_probe.json（逐源实测）+ 控制台表格
"""
from __future__ import annotations

import argparse
import concurrent.futures
import datetime as dt
import json
import os
import re
import subprocess
import sys
import time
from urllib.parse import urlsplit

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SUBSCRIPTION = os.path.join(REPO_ROOT, "app/src/main/assets/subscription.json")
DOH = "https://dns.alidns.com/resolve"


def doh_ip(host: str) -> str | None:
    """DoH 拿真 IP，绕开本机 TUN 的 fake-ip 劫持。"""
    try:
        out = subprocess.run(
            ["curl", "-s", "--noproxy", "*", "--max-time", "5",
             f"{DOH}?name={host}&type=A"],
            capture_output=True, text=True, timeout=8,
        ).stdout
        data = json.loads(out)
        answers = data.get("Answer") or []
        for a in answers:
            ip = a.get("data", "")
            if re.fullmatch(r"\d+(\.\d+){3}", ip):
                return ip
    except Exception:  # noqa: BLE001 - 探测脚本，任何失败都当拿不到 IP
        return None
    return None


def curl_json(url: str, ip: str, timeout: int) -> tuple[int, float, str]:
    """返回 (http_code, ttfb_ms, body)。"""
    part = urlsplit(url)
    host, port = part.hostname, part.port or (443 if part.scheme == "https" else 80)
    started = time.monotonic()
    proc = subprocess.run(
        ["curl", "-s", "--noproxy", "*", "--max-time", str(timeout),
         "--resolve", f"{host}:{port}:{ip}",
         "-w", r"\n@@%{http_code} %{time_starttransfer}", url],
        capture_output=True, text=True, timeout=timeout + 4,
    )
    ttfb_ms = int((time.monotonic() - started) * 1000)
    body = proc.stdout or ""
    code, _, tail = body.rpartition("@@")
    http_code, _, ttfb_raw = (tail or "").strip().partition(" ")
    try:
        return int(http_code), int(float(ttfb_raw) * 1000), body[:-len("@" + tail) - 1] if tail else body
    except ValueError:
        return 0, ttfb_ms, body


def probe_source(source: dict, timeout: int) -> dict:
    api = source["api_base"]
    part = urlsplit(api)
    host = part.hostname or ""
    # 必须按 app 真正用的分类 id 探。maccms 的 `t=` 是分类型号，每个站不一样
    # （魔都 movie=10、金鹰 movie=9、红牛 movie=6），写死 t=1 会把好站误判成空站。
    type_map = source.get("type_map") or {}
    type_id = type_map.get("movie") or type_map.get("tv") or type_map.get("anime")
    suffix = f"&t={type_id}" if type_id else ""
    row = {
        "id": source["id"],
        "name": source.get("name", source["id"]),
        "api_base": api,
        "host": host,
        "type_id": type_id,
        "ip": None,
        "alive": False,
        "http_code": 0,
        "ttfb_ms": None,
        "total": 0,
        "playable_sample": False,
        "note": "",
    }
    ip = doh_ip(host)
    if not ip:
        row["note"] = "DoH 拿不到 IP"
        return row
    row["ip"] = ip

    # ① 列表接口活着吗 + ② 有没有内容
    code, ttfb, body = curl_json(f"{api.rstrip('/')}/?ac=list{suffix}&pg=1", ip, timeout)
    row["http_code"], row["ttfb_ms"] = code, ttfb
    if code // 100 != 2:
        row["note"] = f"列表接口 HTTP {code}"
        return row
    try:
        payload = json.loads(body)
        row["total"] = int(payload.get("total") or 0)
    except Exception:  # noqa: BLE001
        row["note"] = "列表响应不是 JSON"
        return row
    if row["total"] <= 0:
        row["note"] = "接口活但 total=0"
        return row

    # ③ 能不能给出可播直链（跟 app 首页同口径：ac=detail&t=<分类>&by=score）
    code2, _, body2 = curl_json(
        f"{api.rstrip('/')}/?ac=detail{suffix}&pg=1&by=score", ip, timeout,
    )
    if code2 // 100 != 2:
        row["note"] = f"detail 接口 HTTP {code2}"
        return row
    try:
        detail = json.loads(body2)
        first = (detail.get("list") or [{}])[0]
        raw = str(first.get("vod_play_url") or "")
        urls = [u.split("$", 1)[-1] for u in raw.split("#") if "$" in u]
        row["playable_sample"] = any(u.startswith("http") for u in urls)
        if not row["playable_sample"]:
            row["note"] = "detail 有数据但没解析出可播直链"
    except Exception:  # noqa: BLE001
        row["note"] = "detail 响应解析失败"
        return row

    row["alive"] = row["playable_sample"] and row["total"] > 0
    return row


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=os.path.join(REPO_ROOT, "outputs/evidence/source_cycle"))
    ap.add_argument("--timeout", type=int, default=8)
    args = ap.parse_args()

    with open(SUBSCRIPTION, encoding="utf-8") as fh:
        sub = json.load(fh)
    sources = (sub.get("categories") or {}).get("vod", {}).get("sources") or []
    if not sources:
        print("subscription.json 里没有 vod.sources", file=sys.stderr)
        return 1

    os.makedirs(args.out, exist_ok=True)
    with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
        rows = list(pool.map(lambda s: probe_source(s, args.timeout), sources))

    doc = {
        "generated_at": int(time.time()),
        "generated_at_human": dt.datetime.now().astimezone().isoformat(timespec="seconds"),
        "method": "DoH + curl --resolve 直连（绕本机 TUN fake-ip）",
        "subscription_version": sub.get("version"),
        "sources": rows,
    }
    out_path = os.path.join(args.out, "vod_probe.json")
    with open(out_path, "w", encoding="utf-8") as fh:
        json.dump(doc, fh, ensure_ascii=False, indent=2)

    alive = [r for r in rows if r["alive"]]
    print(f"{'源':12} {'活':3} {'HTTP':5} {'TTFB':>7} {'total':>7} {'可播链':5} 备注")
    for r in rows:
        print(f"{r['name']:12} {'是' if r['alive'] else '否':3} {r['http_code']:>5} "
              f"{str(r['ttfb_ms']) + 'ms':>7} {r['total']:>7} "
              f"{'有' if r['playable_sample'] else '无':5} {r['note']}")
    print(f"\n合计 {len(rows)} 条，可播 {len(alive)} 条 -> {out_path}")
    return 0 if alive else 2


if __name__ == "__main__":
    sys.exit(main())
