#!/usr/bin/env python3
"""音乐 L1 聚合 API 源实测一轮（Mac 侧，6 小时周期用，与 probe_vod_round.py 同打法）。

从内置订阅 `app/src/main/assets/subscription.json` 的 `categories.music.sources`
读出全部在用音乐源，先 DoH 拿真 IP，再 `curl --resolve 域名:端口:真IP` 直连实测
搜索端点（绕过本机 TUN fake-ip），判活并记录 TTFB 与命中条数。

用法: python3 tools/sources/probe_music_round.py [--out DIR] [--timeout 10]
输出: DIR/music_probe.json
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
from urllib.parse import urlencode, urlsplit

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import media_identity  # noqa: E402

REPO_ROOT = os.path.dirname(os.path.dirname(HERE))
SUBSCRIPTION = os.path.join(REPO_ROOT, "app/src/main/assets/subscription.json")
DOH = "https://dns.alidns.com/resolve"


def doh_ip(host: str) -> str | None:
    try:
        out = subprocess.run(
            ["curl", "-s", "--noproxy", "*", "--max-time", "5", f"{DOH}?name={host}&type=A"],
            capture_output=True, text=True, timeout=8,
        ).stdout
        data = json.loads(out)
        for a in data.get("Answer") or []:
            ip = str(a.get("data", ""))
            if re.fullmatch(r"\d+(\.\d+){3}", ip):
                return ip
    except Exception:  # noqa: BLE001
        return None
    return None


def curl_get(url: str, ip: str, headers: dict[str, str], timeout: int) -> tuple[int, int, str]:
    part = urlsplit(url)
    host = part.hostname or ""
    port = part.port or (443 if part.scheme == "https" else 80)
    cmd = ["curl", "-sL", "--noproxy", "*", "--max-time", str(timeout)]
    if ip:
        cmd += ["--resolve", f"{host}:{port}:{ip}"]
    for k, v in (headers or {}).items():
        cmd += ["-H", f"{k}: {v}"]
    cmd += ["-w", r"\n@@%{http_code} %{time_starttransfer}", url]
    started = time.monotonic()
    try:
        proc = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout + 4)
    except Exception:  # noqa: BLE001
        return 0, int((time.monotonic() - started) * 1000), ""
    body = proc.stdout or ""
    prefix, sep, tail = body.rpartition("@@")
    if not sep:
        return 0, int((time.monotonic() - started) * 1000), body
    code_s, _, ttfb_s = tail.strip().partition(" ")
    try:
        return int(code_s), int(float(ttfb_s) * 1000), prefix.rstrip("\n")
    except ValueError:
        return 0, int((time.monotonic() - started) * 1000), prefix


def extract_list_len(payload: object, list_path: str) -> int:
    cur = payload
    if not list_path:
        return len(cur) if isinstance(cur, list) else 0
    for seg in list_path.split("."):
        seg = seg.replace("[]", "")
        if not seg:
            continue
        if isinstance(cur, dict):
            cur = cur.get(seg)
        else:
            return 0
    return len(cur) if isinstance(cur, list) else 0


def build_search_url(source: dict, query_word: str) -> str:
    ep = (source.get("endpoints") or {}).get("search") or {}
    path = str(ep.get("path") or "")
    base = str(source.get("base") or "").rstrip("/")
    link = path if path.startswith("http") else (base + path)
    raw_query = ep.get("query") or {}
    params = {
        k: str(v).replace("{q}", query_word).replace("{limit}", "10")
        for k, v in raw_query.items()
    }
    if params:
        sep = "&" if "?" in link else "?"
        link += sep + urlencode(params)
    return link


def probe_source(source: dict, probe_word: str, timeout: int) -> dict:
    orig_id = str(source.get("id") or "")
    name = str(source.get("name") or orig_id)
    stable_id = media_identity.stable_music_source_id(name, orig_id)
    base = str(source.get("base") or "")
    search_url = build_search_url(source, probe_word)
    host = urlsplit(search_url).hostname or urlsplit(base).hostname or ""
    row = {
        "id": stable_id,
        "legacy_id": orig_id,
        "name": name,
        "base": base,
        "probe_url": search_url,
        "host": host,
        "ip": None,
        "alive": False,
        "http_code": 0,
        "ttfb_ms": None,
        "hits": 0,
        "note": "",
    }
    ip = doh_ip(host)
    if not ip:
        row["note"] = "DoH 拿不到 IP"
        return row
    row["ip"] = ip

    headers = dict(source.get("headers") or {})
    headers.setdefault("User-Agent", "Mozilla/5.0 (Linux; Android 14) Fuguang/0.5")
    code, ttfb, body = curl_get(search_url, ip, headers, timeout)
    row["http_code"] = code
    row["ttfb_ms"] = ttfb
    if code // 100 != 2:
        row["note"] = f"搜索接口 HTTP {code}"
        return row
    try:
        payload = json.loads(body)
    except Exception:  # noqa: BLE001
        row["note"] = "响应不是 JSON"
        return row
    list_path = str(((source.get("endpoints") or {}).get("search") or {}).get("list") or "")
    hits = extract_list_len(payload, list_path)
    row["hits"] = hits
    if hits <= 0:
        row["note"] = "接口活但搜索 0 命中"
        return row
    row["alive"] = True
    return row


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=os.path.join(REPO_ROOT, "outputs/evidence/source_cycle"))
    ap.add_argument("--asset", default=SUBSCRIPTION)
    ap.add_argument("--timeout", type=int, default=10)
    args = ap.parse_args()

    with open(args.asset, encoding="utf-8") as fh:
        sub = json.load(fh)
    music = (sub.get("categories") or {}).get("music") or {}
    sources = music.get("sources") or []
    probes = music.get("hit_probes") or ["晴天"]
    if not sources:
        print("subscription.json 里没有 music.sources", file=sys.stderr)
        return 1

    os.makedirs(args.out, exist_ok=True)
    with concurrent.futures.ThreadPoolExecutor(max_workers=5) as pool:
        rows = list(pool.map(lambda s: probe_source(s, str(probes[0]), args.timeout), sources))

    doc = {
        "generated_at": int(time.time()),
        "generated_at_human": dt.datetime.now().astimezone().isoformat(timespec="seconds"),
        "method": "DoH + curl --resolve 直连（绕本机 TUN fake-ip）",
        "probe_word": str(probes[0]),
        "sources": rows,
    }
    out_path = os.path.join(args.out, "music_probe.json")
    with open(out_path, "w", encoding="utf-8") as fh:
        json.dump(doc, fh, ensure_ascii=False, indent=2)

    alive = [r for r in rows if r["alive"]]
    print(f"{'音乐源':18} {'稳定ID':24} {'活':3} {'HTTP':5} {'TTFB':>7} {'命中':>5} 备注")
    for r in rows:
        print(
            f"{r['name']:18} {r['id']:24} {'是' if r['alive'] else '否':3} {r['http_code']:>5} "
            f"{(str(r['ttfb_ms']) + 'ms') if r['ttfb_ms'] is not None else '-':>7} {r['hits']:>5} {r['note']}"
        )
    print(f"\n音乐 L1 合计 {len(rows)} 条，可用 {len(alive)} 条 -> {out_path}")
    return 0 if alive else 2


if __name__ == "__main__":
    sys.exit(main())
