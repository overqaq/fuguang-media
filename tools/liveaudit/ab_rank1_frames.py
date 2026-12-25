#!/usr/bin/env python3
"""A/B：两份清单各自的「第一条线路真能出帧」比例。

口径：只取每个频道 x-rank="1" 的那条（端上第一条就是它，直接决定首帧），
按端上同款 UA 直连探测，playlist 取到后再取第一个分片，≥50KB 才算真能出帧。
"""
import concurrent.futures
import json
import re
import sys

sys.path.insert(0, "tools/prefilter")
import prefilter_iptv as pf  # noqa: E402

UA = ("Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36")


def rank1_urls(path: str) -> list[tuple[str, str, dict]]:
    out = []
    pending = None
    for raw in open(path, encoding="utf-8", errors="replace"):
        line = raw.strip()
        if line.startswith("#EXTINF"):
            name = re.search(r'tvg-name="([^"]*)"', line)
            # 只要第一条：端上先试 rank 1，首帧体验就取决于它
            if 'x-rank="1"' not in line:
                pending = None
                continue
            pending = name.group(1) if name else ""
            continue
        if line.startswith("#") or not line:
            continue
        if pending is None:
            continue
        url, headers = pf._split_url_headers(line)
        out.append((pending, url, headers))
        pending = None
    return out


def check(item):
    name, url, headers = item
    p = pf.probe_line(url, headers, 4.0, UA, retries=1, retry_delay=0.0,
                      measure_segment=True, segment_timeout=6.0,
                      segment_min_bytes=50_000)
    return name, url, p.ok, p.segment_ok, p.segment_err


def main(paths):
    for path in paths:
        items = rank1_urls(path)
        alive = frames = 0
        reasons = {}
        with concurrent.futures.ThreadPoolExecutor(max_workers=12) as ex:
            for name, url, ok, seg, err in ex.map(check, items):
                alive += 1 if ok else 0
                if seg is True:
                    frames += 1
                elif seg is False:
                    key = (err or "unknown").split("=")[0]
                    reasons[key] = reasons.get(key, 0) + 1
        n = len(items)
        print(json.dumps({
            "list": path,
            "channels": n,
            "rank1_list_ok": alive,
            "rank1_list_pct": round(100.0 * alive / n, 1) if n else 0,
            "rank1_frames_ok": frames,
            "rank1_frames_pct": round(100.0 * frames / n, 1) if n else 0,
            "fail_reasons": reasons,
        }, ensure_ascii=False))


if __name__ == "__main__":
    main(sys.argv[1:])
