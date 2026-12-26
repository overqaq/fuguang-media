#!/usr/bin/env python3
"""漫画源实测一轮（Mac 侧，6 小时周期用，与 probe_vod_round.py 同打法）。

输入：
  1) `app/src/main/assets/subscription.json` 的 `categories.manga.sources`（拷贝漫画 + 5 镜像）；
  2) `tools/sources/manga_seed_sources.json`（仓内 `candidates.json` 实测可达中文非 NSFW 源）。

每条源用 DoH + `curl --resolve` 绕过本机 TUN fake-ip 直连实测：
  - `copymanga_v3`：逐镜像测真实 `/comics?limit=3&offset=0&ordering=-datetime_updated` JSON 列表；
  - `mihon_web`：测首页 HTTP 2xx + 非 Cloudflare 挑战页 + 正文 > 3000B。

用法: python3 tools/sources/probe_manga_round.py [--out DIR] [--timeout 10]
输出: DIR/manga_probe.json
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

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import media_identity  # noqa: E402

REPO_ROOT = os.path.dirname(os.path.dirname(HERE))
SUBSCRIPTION = os.path.join(REPO_ROOT, "app/src/main/assets/subscription.json")
SEED_FILE = os.path.join(HERE, "manga_seed_sources.json")
DOH = "https://dns.alidns.com/resolve"
CF_MARKERS = ("just a moment", "attention required", "cf-browser-verification")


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


def probe_copymanga_mirror(host: str, api_path: str, headers: dict[str, str], timeout: int) -> dict:
    url = f"https://{host}{api_path}/comics?limit=3&offset=0&ordering=-datetime_updated"
    row = {
        "host": host,
        "url": f"https://{host}{api_path}",
        "ip": None,
        "alive": False,
        "http_code": 0,
        "ttfb_ms": None,
        "items": 0,
        "note": "",
    }
    ip = doh_ip(host)
    if not ip:
        row["note"] = "DoH 拿不到 IP"
        return row
    row["ip"] = ip
    hdrs = dict(headers or {})
    hdrs.setdefault("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:109.0) Gecko/20100101 Firefox/114.0")
    hdrs.setdefault("Accept", "application/json")
    code, ttfb, body = curl_get(url, ip, hdrs, timeout)
    row["http_code"] = code
    row["ttfb_ms"] = ttfb
    if code // 100 != 2:
        row["note"] = f"HTTP {code}"
        return row
    try:
        payload = json.loads(body)
        items = ((payload.get("results") or {}).get("list")) or []
        row["items"] = len(items)
        if items:
            row["alive"] = True
        else:
            row["note"] = "JSON 无漫画列表"
    except Exception:  # noqa: BLE001
        row["note"] = "非 JSON 响应"
    return row


def probe_web_source(source: dict, timeout: int) -> dict:
    orig_id = str(source.get("id") or "")
    name = str(source.get("name") or orig_id)
    stable_id = media_identity.stable_manga_source_id(name, orig_id)
    api_base = str(source.get("api_base") or "").strip()
    host = urlsplit(api_base).hostname or ""
    row = {
        "id": stable_id,
        "legacy_id": orig_id,
        "name": name,
        "protocol": source.get("protocol", "mihon_web"),
        "api_base": api_base,
        "host": host,
        "ip": None,
        "alive": False,
        "http_code": 0,
        "ttfb_ms": None,
        "size": 0,
        "mirrors_probe": [],
        "note": "",
    }
    ip = doh_ip(host)
    if not ip:
        row["note"] = "DoH 拿不到 IP"
        return row
    row["ip"] = ip
    hdrs = dict(source.get("headers") or {})
    hdrs.setdefault("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0 Safari/537.36")
    code, ttfb, body = curl_get(api_base, ip, hdrs, timeout)
    row["http_code"] = code
    row["ttfb_ms"] = ttfb
    row["size"] = len(body)
    if code // 100 != 2:
        row["note"] = f"HTTP {code}"
        return row
    head = body[:4000].lower()
    if any(m in head for m in CF_MARKERS):
        row["note"] = "CF 挑战"
        return row
    if len(body) < 1500:
        row["note"] = f"正文过小({len(body)}B)"
        return row
    row["alive"] = True
    row["mirrors_probe"] = [{"host": host, "url": api_base, "alive": True, "http_code": code, "ttfb_ms": ttfb, "note": ""}]
    return row


def probe_source(source: dict, timeout: int) -> dict:
    if source.get("protocol") == "copymanga_v3":
        orig_id = str(source.get("id") or "")
        name = str(source.get("name") or orig_id)
        stable_id = media_identity.stable_manga_source_id(name, orig_id)
        api_base = str(source.get("api_base") or "")
        api_path = urlsplit(api_base).path.rstrip("/") or "/api/v3"
        mirrors = list(source.get("mirrors") or [])
        if not mirrors:
            h = urlsplit(api_base).hostname
            if h:
                mirrors = [h]
        m_rows = [probe_copymanga_mirror(h, api_path, source.get("headers") or {}, timeout) for h in mirrors]
        alive_m = sorted([m for m in m_rows if m["alive"]], key=lambda x: x.get("ttfb_ms") or 10 ** 9)
        best = alive_m[0] if alive_m else (m_rows[0] if m_rows else {})
        return {
            "id": stable_id,
            "legacy_id": orig_id,
            "name": name,
            "protocol": "copymanga_v3",
            "api_base": best.get("url") or api_base,
            "host": best.get("host") or urlsplit(api_base).hostname or "",
            "ip": best.get("ip"),
            "alive": bool(alive_m),
            "http_code": best.get("http_code", 0),
            "ttfb_ms": best.get("ttfb_ms"),
            "size": best.get("items", 0),
            "alive_mirrors": len(alive_m),
            "total_mirrors": len(m_rows),
            "mirrors_probe": m_rows,
            "note": "" if alive_m else "全部镜像不可达",
        }
    return probe_web_source(source, timeout)


def load_candidates(asset_path: str, seed_path: str) -> list[dict]:
    out: list[dict] = []
    seen: set[str] = set()
    if asset_path and os.path.isfile(asset_path):
        with open(asset_path, encoding="utf-8") as fh:
            sub = json.load(fh)
        for s in ((sub.get("categories") or {}).get("manga") or {}).get("sources") or []:
            sid = media_identity.stable_manga_source_id(str(s.get("name") or s.get("id") or ""), s.get("id"))
            if sid not in seen:
                seen.add(sid)
                out.append(s)
    if seed_path and os.path.isfile(seed_path):
        with open(seed_path, encoding="utf-8") as fh:
            seed = json.load(fh)
        for s in seed.get("sources") or []:
            sid = media_identity.stable_manga_source_id(str(s.get("name") or s.get("id") or ""), s.get("id"))
            if sid not in seen:
                seen.add(sid)
                out.append(s)
    return out


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=os.path.join(REPO_ROOT, "outputs/evidence/source_cycle"))
    ap.add_argument("--asset", default=SUBSCRIPTION)
    ap.add_argument("--seed", default=SEED_FILE)
    ap.add_argument("--timeout", type=int, default=10)
    args = ap.parse_args()

    candidates = load_candidates(args.asset, args.seed)
    if not candidates:
        print("没有漫画候选源", file=sys.stderr)
        return 1

    os.makedirs(args.out, exist_ok=True)
    with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
        rows = list(pool.map(lambda s: probe_source(s, args.timeout), candidates))

    doc = {
        "generated_at": int(time.time()),
        "generated_at_human": dt.datetime.now().astimezone().isoformat(timespec="seconds"),
        "method": "DoH + curl --resolve 直连（绕本机 TUN fake-ip）",
        "sources": rows,
    }
    out_path = os.path.join(args.out, "manga_probe.json")
    with open(out_path, "w", encoding="utf-8") as fh:
        json.dump(doc, fh, ensure_ascii=False, indent=2)

    alive = [r for r in rows if r["alive"]]
    print(f"{'漫画源':14} {'稳定ID':24} {'协议':12} {'活':3} {'HTTP':5} {'TTFB':>7} 备注")
    for r in rows:
        extra = f"镜像 {r['alive_mirrors']}/{r['total_mirrors']}" if "alive_mirrors" in r else r["note"]
        print(
            f"{r['name']:14} {r['id']:24} {r['protocol']:12} {'是' if r['alive'] else '否':3} "
            f"{r['http_code']:>5} {(str(r['ttfb_ms']) + 'ms') if r['ttfb_ms'] is not None else '-':>7} {extra}"
        )
    print(f"\n漫画合计 {len(rows)} 条，可用 {len(alive)} 条 -> {out_path}")
    return 0 if alive else 2


if __name__ == "__main__":
    sys.exit(main())
