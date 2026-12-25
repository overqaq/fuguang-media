#!/usr/bin/env python3
"""Reprobe the built-in asset and print the measured rank1/2/3 order.

This is the host-side mirror of the app's RankingEngine: alive URLs first,
then ascending latency. It is evidence only; the app performs its own probe
on the device with the same ordering rule.
"""

from __future__ import annotations

import argparse
import concurrent.futures
import json
import os
import sys
import time
from collections import OrderedDict

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import prefilter_iptv as pf  # noqa: E402


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--asset", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--concurrency", type=int, default=24)
    ap.add_argument("--timeout", type=float, default=3.0)
    args = ap.parse_args()

    entries = pf.parse_m3u(args.asset)
    grouped: "OrderedDict[str, list]" = OrderedDict()
    for index, entry in enumerate(entries):
        norm = pf.normalize_channel(entry.name)
        if not norm:
            continue
        grouped.setdefault(norm, []).append((index, entry))

    unique_urls = {}
    for rows in grouped.values():
        for _, entry in rows:
            unique_urls.setdefault(entry.url, entry.headers)
    print(f"asset_entries={len(entries)} channels={len(grouped)} unique_urls={len(unique_urls)}", flush=True)

    probes = {}
    started = time.time()
    done = 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.concurrency) as ex:
        futs = {
            ex.submit(pf.probe_url, url, headers, args.timeout): url
            for url, headers in unique_urls.items()
        }
        for fut in concurrent.futures.as_completed(futs):
            url = futs[fut]
            try:
                probes[url] = fut.result()
            except Exception as exc:  # noqa: BLE001
                probes[url] = pf.Probe(url, False, 0, "", 0, 0, str(exc))
            done += 1
            if done % 100 == 0:
                print(f"probed {done}/{len(unique_urls)}", flush=True)
    print(f"probe_done {time.time() - started:.1f}s", flush=True)

    channels = []
    rank_lines = []
    for norm, rows in grouped.items():
        ordered = sorted(
            rows,
            key=lambda item: (
                0 if probes[item[1].url].ok else 1,
                probes[item[1].url].latency_ms,
                item[0],
            ),
        )
        sources = []
        for index, (_, entry) in enumerate(ordered[:3]):
            probe = probes[entry.url]
            sources.append({
                "rank": index + 1,
                "url": entry.url,
                "source": entry.source,
                "ok": probe.ok,
                "latency_ms": probe.latency_ms,
                "code": probe.code,
            })
        channels.append({
            "channel": rows[0][1].name,
            "norm": norm,
            "sources": sources,
        })
        if len(rank_lines) < 12:
            detail = " ".join(
                f"rank{s['rank']}={s['url']} latency{s['rank']}={s['latency_ms']}ms"
                for s in sources
            )
            rank_lines.append(f"RANK category=iptv channel={rows[0][1].name} {detail}")

    alive_urls = sum(1 for p in probes.values() if p.ok)
    with_alive = sum(1 for c in channels if any(s["ok"] for s in c["sources"]))
    report = {
        "generated_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "asset": args.asset,
        "channels": len(channels),
        "unique_urls": len(unique_urls),
        "alive_urls": alive_urls,
        "channels_with_alive": with_alive,
        "rank_lines": rank_lines,
        "channels_detail": channels,
    }
    os.makedirs(os.path.dirname(args.out), exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as fh:
        json.dump(report, fh, ensure_ascii=False, indent=2)
    print(json.dumps({
        "channels": len(channels),
        "unique_urls": len(unique_urls),
        "alive_urls": alive_urls,
        "channels_with_alive": with_alive,
    }, ensure_ascii=False))
    for line in rank_lines:
        print(line)
    return 0


if __name__ == "__main__":
    sys.exit(main())
