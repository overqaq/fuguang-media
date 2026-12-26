#!/usr/bin/env python3
"""将 Mac 侧漫画实测结果（manga_probe.json）并入服务器漫画清单 `manga_sources.json`，
单一正本同时驱动 `GET /v1/sources` 的 `categories.manga` 与 `GET /v1/manga/sources`。

用法:
  python3 tools/sources/build_manga_doc.py \
      --probe outputs/evidence/source_cycle/manga_probe.json \
      --server-version 20280001 \
      --out outputs/evidence/source_cycle/manga_sources_staged.json
"""
from __future__ import annotations

import argparse
import copy
import json
import os
import sys
import time
from typing import Any, Dict, List
from urllib.parse import urlsplit

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import media_identity  # noqa: E402
import probe_manga_round  # noqa: E402

REPO_ROOT = os.path.dirname(os.path.dirname(HERE))
ASSET_DOC = os.path.join(REPO_ROOT, "app/src/main/assets/subscription.json")
SEED_FILE = os.path.join(HERE, "manga_seed_sources.json")

FAST_STEP = 5
MIN_ALIVE_PRIORITY = 20
DEAD_PRIORITY = 10
MANGA_VERSION_BASE = 20280000


def build_doc(
    probe: Dict[str, Any],
    asset_path: str = ASSET_DOC,
    seed_path: str = SEED_FILE,
    server_version: int = 0,
) -> tuple[Dict[str, Any], List[str]]:
    with open(asset_path, encoding="utf-8") as fh:
        asset = json.load(fh)
    asset_manga = (asset.get("categories") or {}).get("manga") or {}
    candidates = probe_manga_round.load_candidates(asset_path, seed_path)
    probe_ts = int(probe.get("generated_at") or time.time())

    measured_by_id: Dict[str, Dict[str, Any]] = {}
    for row in probe.get("sources") or []:
        sid = media_identity.stable_manga_source_id(
            str(row.get("name") or row.get("id") or ""), row.get("id")
        )
        measured_by_id[sid] = row

    alive_non_copy = [
        r for r in (probe.get("sources") or [])
        if r.get("alive") and r.get("protocol") != "copymanga_v3"
    ]
    alive_non_copy.sort(key=lambda r: r.get("ttfb_ms") or 10 ** 9)
    rank_of = {
        media_identity.stable_manga_source_id(str(r.get("name") or r.get("id") or ""), r.get("id")): i
        for i, r in enumerate(alive_non_copy)
    }

    changes: List[str] = []
    sources_out: List[Dict[str, Any]] = []
    for raw_src in candidates:
        src = copy.deepcopy(raw_src)
        src.pop("origin_ref", None)
        orig_id = str(src.get("id") or "")
        name = str(src.get("name") or orig_id)
        sid = media_identity.stable_manga_source_id(name, orig_id)
        src["id"] = sid
        row = measured_by_id.get(sid)
        before = src.get("priority")

        if row is None:
            src.setdefault("state", "alive")
            src["urls"] = [{"url": src["api_base"], "rank": 1, "state": src["state"], "source": name}]
            changes.append(f"  {sid:24} 未探测，保留 priority={before} state={src['state']}")
        elif row["alive"]:
            if src.get("protocol") == "copymanga_v3":
                src["priority"] = 100
            else:
                src["priority"] = max(MIN_ALIVE_PRIORITY, 95 - rank_of.get(sid, len(alive_non_copy)) * FAST_STEP)
            src["state"] = "alive"
            src["measured_ms"] = row.get("ttfb_ms")
            src["measured_at"] = probe_ts

            urls: List[Dict[str, Any]] = []
            mirrors_probe = row.get("mirrors_probe") or []
            if mirrors_probe:
                sorted_m = sorted(
                    mirrors_probe,
                    key=lambda m: (0 if m.get("alive") else 1, m.get("ttfb_ms") or 10 ** 9),
                )
                for idx, m in enumerate(sorted_m, start=1):
                    u_state = "alive" if m.get("alive") else "dead"
                    entry: Dict[str, Any] = {
                        "url": m["url"],
                        "rank": idx,
                        "state": u_state,
                        "source": name,
                        "evidence": {"at": probe_ts, "stage": "ok" if m.get("alive") else (m.get("note") or "dead")},
                    }
                    if m.get("alive") and m.get("ttfb_ms") is not None:
                        entry["latencyMs"] = m["ttfb_ms"]
                    urls.append(entry)
                alive_m = [m for m in sorted_m if m.get("alive")]
                src["api_base"] = alive_m[0]["url"]
                src["mirrors"] = [m["host"] for m in alive_m]
            else:
                urls = [
                    {
                        "url": src["api_base"],
                        "rank": 1,
                        "state": "alive",
                        "source": name,
                        "latencyMs": row.get("ttfb_ms"),
                        "evidence": {"at": probe_ts, "stage": "ok"},
                    }
                ]
                h = urlsplit(src["api_base"]).hostname or ""
                if h and not src.get("mirrors"):
                    src["mirrors"] = [h]
            src["urls"] = urls
            changes.append(
                f"  {sid:24} priority {before} -> {src['priority']} state=alive"
                f"  (实测 {row.get('ttfb_ms')}ms mirrors={len(src.get('mirrors') or [])})"
            )
        else:
            src["priority"] = DEAD_PRIORITY
            src["state"] = "dead"
            src["measured_ms"] = None
            src["measured_at"] = probe_ts
            src["urls"] = [
                {
                    "url": src["api_base"],
                    "rank": 1,
                    "state": "dead",
                    "source": name,
                    "evidence": {"at": probe_ts, "stage": row.get("note") or "dead"},
                }
            ]
            changes.append(
                f"  {sid:24} priority {before} -> {DEAD_PRIORITY} state=dead"
                f"  (判死: {row.get('note') or '不可达'})"
            )
        sources_out.append(src)

    base_ver = max(MANGA_VERSION_BASE, int(server_version or 0))
    new_version = base_ver + 1

    manga_block: Dict[str, Any] = {
        "protocol": asset_manga.get("protocol", "fanqie_manga_v1"),
        "version": new_version,
        "cache_hours": int(asset_manga.get("cache_hours") or 6),
        "probe": copy.deepcopy(asset_manga.get("probe") or {"title_probes": ["海贼", "咒术", "名侦探"]}),
        "sources": sources_out,
    }
    doc: Dict[str, Any] = {
        "manga_version": new_version,
        "min_client_version": "0.5.0",
        "generated_at": probe_ts,
        "manga": manga_block,
    }
    return doc, changes


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--probe", required=True, help="probe_manga_round.py 的输出")
    ap.add_argument("--asset", default=ASSET_DOC)
    ap.add_argument("--seed", default=SEED_FILE)
    ap.add_argument("--server-version", type=int, default=0)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    with open(args.probe, encoding="utf-8") as fh:
        probe = json.load(fh)
    doc, changes = build_doc(
        probe=probe,
        asset_path=args.asset,
        seed_path=args.seed,
        server_version=args.server_version,
    )
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as fh:
        json.dump(doc, fh, ensure_ascii=False, indent=2)
        fh.write("\n")

    print(f"manga_version -> {doc['manga_version']} (sources={len(doc['manga']['sources'])})")
    print("\n".join(changes))
    print(f"-> {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
