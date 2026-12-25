#!/usr/bin/env python3
"""现测内置直播清单可播率（liveaudit）。

口径：
  - 输入 = 端上真正消费的内置清单 app/src/main/assets/iptv/cn_prefiltered.m3u
  - 直连探测（--noproxy '*'，绕开本机 TUN 代理，与 prefilter 同口径）
  - 判「可播」= m3u8 在超时内返回 2xx 且正文含真实分片（#EXTINF 或 .m3u8/.ts/.m4s/.mp4 片段），
    或直连媒体流能拿到 >= 32KB 字节；HTTP 200 但正文是错误页/空壳一律判死。
  - 每频道取其全部线路（清单里每频道 2-3 条），频道级可播 = 至少一条线路可播。

用法: python3 -I tools/liveaudit/probe_live_sources.py [--out DIR] [--concurrency 12] [--timeout 4]
输出: DIR/results.tsv (逐条) + DIR/summary.json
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
from collections import defaultdict
from urllib.parse import urlsplit

ASSET = "app/src/main/assets/iptv/cn_prefiltered.m3u"
PLAYLIST_MARK_RE = re.compile(r"(?im)^#EXT(INF:|-X-STREAM-INF|-M3U)")
SEG_RE = re.compile(r"(?i)\.(m3u8|ts|m4s|mp4|aac|mpg|flv)(\?|$)")


def parse_m3u(path: str):
    """One EXTINF per URL in this file -> group by tvg-id."""
    chans = []  # [{id, name, group, urls:[{rank, url, source}]}]
    index = {}
    cur = None
    for raw in open(path, encoding="utf-8", errors="replace"):
        line = raw.strip()
        if line.startswith("#EXTINF:"):
            tid = re.search(r'tvg-id="([^"]*)"', line)
            name = re.search(r'tvg-name="([^"]*)"', line)
            grp = re.search(r'group-title="([^"]*)"', line)
            src = re.search(r'x-source="([^"]*)"', line)
            rank = re.search(r'x-rank="([^"]*)"', line)
            label = line.split(",", 1)[1] if "," in line else ""
            cur = {
                "id": tid.group(1) if tid else "",
                "name": (name.group(1) if name else label) or label,
                "group": grp.group(1) if grp else "",
                "rank": int(rank.group(1)) if rank and rank.group(1).isdigit() else 0,
                "source": src.group(1) if src else "",
                "urls": [],
            }
            key = cur["id"] or cur["name"]
            if key in index:
                cur = index[key]
            else:
                index[key] = cur
                chans.append(cur)
        elif line and not line.startswith("#") and cur is not None:
            cur["urls"].append({"url": line, "rank": len(cur["urls"]) + 1})
    return chans


def probe(url: str, timeout: int, ua: str = "", segments: bool = False) -> dict:
    """Returns dict(ok, kind, bytes, ms, http_code, note)."""
    t0 = time.time()
    parts = urlsplit(url)
    if parts.scheme not in ("http", "https"):
        return {"ok": False, "kind": "scheme", "bytes": 0, "ms": 0, "http_code": "", "note": parts.scheme}
    cmd = [
        "curl", "-sS", "--noproxy", "*", "--compressed", "-L", "--max-redirs", "3",
        "--max-time", str(timeout), "--max-filesize", str(2 * 1024 * 1024),
        "-o", "-", "-w", "\n@@HTTP_CODE=%{http_code} SIZE=%{size_download}",
    ]
    if ua:
        cmd += ["-A", ua]
    cmd.append(url)
    try:
        p = subprocess.run(cmd, capture_output=True, timeout=timeout + 3)
    except subprocess.TimeoutExpired:
        return {"ok": False, "kind": "timeout", "bytes": 0, "ms": int((time.time() - t0) * 1000), "http_code": "", "note": "timeout"}
    ms = int((time.time() - t0) * 1000)
    out = p.stdout.decode("utf-8", "replace")
    m = re.search(r"@@HTTP_CODE=(\d+) SIZE=(\d+)", out)
    code = m.group(1) if m else ""
    body = out[: m.start()] if m else out
    size = int(m.group(2)) if m else len(body)
    head = body[:4096]
    if code in ("000", ""):
        return {"ok": False, "kind": "conn", "bytes": size, "ms": ms, "http_code": code,
                "note": (p.stderr.decode("utf-8", "replace").strip()[:120] or "no response")}
    if not code.startswith("2"):
        return {"ok": False, "kind": "http", "bytes": size, "ms": ms, "http_code": code, "note": "http " + code}
    if PLAYLIST_MARK_RE.search(head) or SEG_RE.search(head):
        if segments:
            # 分片级复核：清单能拉到不算数，首个分片取不到 = 播放器出不了帧。
            return verify_segment(url, head, timeout, ua)
        return {"ok": True, "kind": "playlist", "bytes": size, "ms": ms, "http_code": code, "note": "has segments"}
    if size >= 32 * 1024:
        return {"ok": True, "kind": "media", "bytes": size, "ms": ms, "http_code": code, "note": "raw bytes"}
    low = head.lower()
    note = "empty/thin body"
    for kw in ("not found", "error", "404", "failed", "offline", "无信号", "未找到"):
        if kw in low:
            note = "error page: " + kw
            break
    return {"ok": False, "kind": "thin", "bytes": size, "ms": ms, "http_code": code, "note": note}


def verify_segment(url: str, body: str, timeout: int, ua: str) -> dict:
    """Playlist 拉到了 → 再取首个分片；取不到就判死（kind=playlist_no_seg）。"""
    lines = [l.strip() for l in body.splitlines() if l.strip() and not l.startswith("#")]
    seg = lines[0] if lines else ""
    if not seg:
        return {"ok": False, "kind": "noseg", "bytes": 0, "ms": 0, "http_code": "200",
                "note": "playlist has no segment line"}
    seg_url = seg if seg.startswith("http") else url.rsplit("/", 1)[0] + "/" + seg.lstrip("/")
    cmd = ["curl", "-sS", "--noproxy", "*", "-L", "--max-redirs", "3", "--max-time", str(timeout),
           "-o", "/dev/null", "-w", "%{http_code} %{size_download}", seg_url]
    if ua:
        cmd += ["-A", ua]
    try:
        p = subprocess.run(cmd, capture_output=True, timeout=timeout + 3)
    except subprocess.TimeoutExpired:
        return {"ok": False, "kind": "seg_timeout", "bytes": 0, "ms": timeout * 1000,
                "http_code": "200", "note": "segment timeout"}
    out = (p.stdout or b"").decode("utf-8", "replace").split()
    code = out[0] if out else ""
    size = int(float(out[1])) if len(out) > 1 else 0
    if code.startswith("2") and size >= 50 * 1024:
        return {"ok": True, "kind": "playlist+seg", "bytes": size, "ms": 0, "http_code": code,
                "note": "first segment fetched"}
    return {"ok": False, "kind": "noseg", "bytes": size, "ms": 0, "http_code": code or "200",
            "note": f"segment unusable code={code} size={size}"}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--asset", default=ASSET)
    ap.add_argument("--out", default="outputs/evidence/liveaudit_20261221/raw")
    ap.add_argument("--concurrency", type=int, default=12)
    ap.add_argument("--timeout", type=int, default=4)
    ap.add_argument("--limit-channels", type=int, default=0)
    ap.add_argument("--ua", default="", help="User-Agent；与端上 StreamProbe.DEFAULT_UA 对齐时口径一致")
    ap.add_argument("--segments", action="store_true",
                    help="分片级严口径：playlist 可取后再拉首个分片，拉不到判死")
    args = ap.parse_args()

    os.makedirs(args.out, exist_ok=True)
    chans = parse_m3u(args.asset)
    if args.limit_channels:
        chans = chans[: args.limit_channels]
    jobs = []
    for ci, c in enumerate(chans):
        for ui, u in enumerate(c["urls"]):
            jobs.append((ci, ui, c["id"], c["name"], c["group"], u["url"]))

    print(f"# asset={args.asset} channels={len(chans)} urls={len(jobs)} "
          f"seed-free full census timeout={args.timeout}s concurrency={args.concurrency}", flush=True)

    results = {}
    t0 = time.time()
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.concurrency) as ex:
        futs = {ex.submit(probe, j[5], args.timeout, args.ua, args.segments): j for j in jobs}
        done = 0
        for fut in concurrent.futures.as_completed(futs):
            j = futs[fut]
            try:
                r = fut.result()
            except Exception as e:  # noqa
                r = {"ok": False, "kind": "exception", "bytes": 0, "ms": 0, "http_code": "", "note": str(e)[:120]}
            results[(j[0], j[1])] = r
            done += 1
            if done % 50 == 0:
                print(f"  ...{done}/{len(jobs)} elapsed={time.time()-t0:.0f}s", flush=True)

    per_channel = defaultdict(list)
    with open(os.path.join(args.out, "results.tsv"), "w", encoding="utf-8") as fh:
        fh.write("channel_id\tchannel_name\tgroup\turl_index\tok\tkind\tbytes\tms\thttp_code\turl\tnote\n")
        for (ci, ui), r in sorted(results.items()):
            cid, name, grp, url = chans[ci]["id"], chans[ci]["name"], chans[ci]["group"], chans[ci]["urls"][ui]["url"]
            fh.write(f"{cid}\t{name}\t{grp}\t{ui+1}\t{int(r['ok'])}\t{r['kind']}\t{r['bytes']}\t{r['ms']}\t{r['http_code']}\t{url}\t{r['note']}\n")
            per_channel[cid].append(r["ok"])

    ok_ch = sum(1 for v in per_channel.values() if any(v))
    ok_url = sum(1 for r in results.values() if r["ok"])
    lat = sorted(r["ms"] for r in results.values() if r["ok"])
    summary = {
        "generated_at_utc": dt.datetime.now(dt.timezone.utc).isoformat(),
        "asset": args.asset,
        "timeout_s": args.timeout,
        "ua": args.ua,
        "segments": args.segments,
        "channels": len(per_channel),
        "urls": len(results),
        "channels_playable": ok_ch,
        "channel_playable_rate": round(ok_ch / max(1, len(per_channel)), 4),
        "urls_playable": ok_url,
        "url_playable_rate": round(ok_url / max(1, len(results)), 4),
        "latency_ms_p50_ok": lat[len(lat) // 2] if lat else None,
        "latency_ms_p90_ok": lat[int(len(lat) * 0.9)] if lat else None,
        "fail_kinds": {},
        "elapsed_s": round(time.time() - t0, 1),
    }
    kinds = defaultdict(int)
    for r in results.values():
        if not r["ok"]:
            kinds[r["kind"] + ":" + r["note"][:40]] += 1
    summary["fail_kinds"] = dict(sorted(kinds.items(), key=lambda kv: -kv[1]))
    with open(os.path.join(args.out, "summary.json"), "w", encoding="utf-8") as fh:
        json.dump(summary, fh, ensure_ascii=False, indent=2)
    print(json.dumps(summary, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
