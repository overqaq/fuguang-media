#!/usr/bin/env python3
"""合并音乐 L1 聚合源实测（music_probe.json）+ L2 洛雪脚本实测（lx_probe / music_sources.json），
生成单一正本 `music_sources.json`（同时驱动 `GET /v1/sources` 的 `categories.music` 与 `/v1/music/sources`）。

用法:
  python3 tools/sources/build_music_doc.py \
      --probe outputs/evidence/source_cycle/music_probe.json \
      --lx-doc outputs/evidence/lx_probe/music_sources.json \
      --server-version 20290001 \
      --out outputs/evidence/source_cycle/music_sources_staged.json
"""
from __future__ import annotations

import argparse
import copy
import json
import os
import sys
import time
from typing import Any, Dict, List, Optional

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import media_identity  # noqa: E402

REPO_ROOT = os.path.dirname(os.path.dirname(HERE))
ASSET_DOC = os.path.join(REPO_ROOT, "app/src/main/assets/subscription.json")
DEFAULT_LX_DOC = os.path.join(REPO_ROOT, "outputs/evidence/lx_probe/music_sources.json")

FAST_STEP = 5
MIN_ALIVE_PRIORITY = 20
DEAD_PRIORITY = 10
MUSIC_VERSION_BASE = 20290000


def _stage_from_probe(row: Dict[str, Any]) -> str:
    if row.get("alive"):
        return "ok"
    code = row.get("http_code")
    if code == 0:
        return "connect_fail"
    if isinstance(code, int) and code > 0:
        return f"http_{code}"
    return "dead"


def build_doc(
    probe: Dict[str, Any],
    asset_path: str = ASSET_DOC,
    lx_doc: Optional[Dict[str, Any]] = None,
    server_version: int = 0,
) -> tuple[Dict[str, Any], List[str]]:
    with open(asset_path, encoding="utf-8") as fh:
        asset = json.load(fh)
    asset_music = copy.deepcopy((asset.get("categories") or {}).get("music") or {})
    probe_ts = int(probe.get("generated_at") or time.time())

    measured_by_id: Dict[str, Dict[str, Any]] = {}
    for row in probe.get("sources") or []:
        sid = media_identity.stable_music_source_id(
            str(row.get("name") or row.get("id") or ""), row.get("id")
        )
        measured_by_id[sid] = row

    alive_rows = [r for r in (probe.get("sources") or []) if r.get("alive")]
    alive_rows.sort(key=lambda r: r.get("ttfb_ms") or 10 ** 9)
    rank_of: Dict[str, int] = {}
    for i, r in enumerate(alive_rows):
        sid = media_identity.stable_music_source_id(
            str(r.get("name") or r.get("id") or ""), r.get("id")
        )
        rank_of.setdefault(sid, i)

    changes: List[str] = []
    sources_out: List[Dict[str, Any]] = []
    for raw_src in asset_music.get("sources") or []:
        src = copy.deepcopy(raw_src)
        orig_id = str(src.get("id") or "")
        name = str(src.get("name") or orig_id)
        sid = media_identity.stable_music_source_id(name, orig_id)
        src["id"] = sid
        row = measured_by_id.get(sid)
        before = src.get("priority")

        if row is None:
            src.setdefault("state", "alive")
            src["urls"] = [{"url": src["base"], "rank": 1, "state": src["state"], "source": name}]
            changes.append(f"  {sid:24} 未探测，保留 priority={before} state={src['state']}")
        else:
            stage = _stage_from_probe(row)
            if row["alive"]:
                # 酷狗/网易等直连主源保持高优先，同级按实测延迟微调
                prio = max(MIN_ALIVE_PRIORITY, 100 - rank_of.get(sid, len(alive_rows)) * FAST_STEP)
                if sid == "src-music-kugou":
                    prio = max(prio, 110)
                elif sid == "src-music-netease":
                    prio = max(prio, 105)
                src["priority"] = prio
                src["state"] = "alive"
                src["measured_ms"] = row.get("ttfb_ms")
                src["measured_at"] = probe_ts
                src["urls"] = [
                    {
                        "url": src["base"],
                        "rank": 1,
                        "state": "alive",
                        "source": name,
                        "latencyMs": row.get("ttfb_ms"),
                        "evidence": {"at": probe_ts, "stage": stage, "hits": int(row.get("hits") or 0)},
                    }
                ]
            else:
                src["priority"] = DEAD_PRIORITY
                src["state"] = "dead"
                src["measured_ms"] = None
                src["measured_at"] = probe_ts
                src["urls"] = [
                    {
                        "url": src["base"],
                        "rank": 1,
                        "state": "dead",
                        "source": name,
                        "evidence": {"at": probe_ts, "stage": stage, "hits": 0},
                    }
                ]
            changes.append(
                f"  {sid:24} priority {before} -> {src['priority']} state={src['state']}"
                f"  ({'实测 ' + str(row.get('ttfb_ms')) + 'ms hits=' + str(row.get('hits')) if row['alive'] else '判死: ' + (row.get('note') or '不可用')})"
            )
        sources_out.append(src)

    # 榜单 source 迁移为稳定 ID
    charts_out: List[Dict[str, Any]] = []
    for ch in asset_music.get("charts") or []:
        c = copy.deepcopy(ch)
        ref = str(c.get("source") or "")
        if ref:
            c["source"] = media_identity.stable_music_source_id(ref, ref)
        charts_out.append(c)

    # L2 洛雪脚本（如有实测产物则并入）
    scripts_out: List[Dict[str, Any]] = []
    if lx_doc and isinstance(lx_doc.get("scripts"), list):
        for sc in lx_doc["scripts"]:
            s_copy = copy.deepcopy(sc)
            sid = media_identity.stable_lx_script_id(
                str(s_copy.get("name") or s_copy.get("id") or ""), s_copy.get("id")
            )
            s_copy["id"] = sid
            s_copy.setdefault("state", "alive" if float(s_copy.get("health") or 0) > 0 else "dead")
            scripts_out.append(s_copy)

    base_ver = max(MUSIC_VERSION_BASE, int(server_version or 0))
    new_version = base_ver + 1

    music_block: Dict[str, Any] = {
        "protocol": asset_music.get("protocol", "fanqie_music_v1"),
        "version": new_version,
        "cache_hours": 6,
        "hit_probes": list(asset_music.get("hit_probes") or ["晴天", "孤勇者", "起风了"]),
        "sources": sources_out,
        "charts": charts_out,
        "scripts": scripts_out,
    }
    doc: Dict[str, Any] = {
        "music_version": new_version,
        "min_client_version": "0.5.0",
        "generated_at": probe_ts,
        "music": music_block,
        # 保留顶层 scripts 镜像以便老版 MusicWireParser 直接读 `/v1/music/sources`
        "scripts": scripts_out,
    }
    return doc, changes


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--probe", required=True, help="probe_music_round.py 的输出")
    ap.add_argument("--asset", default=ASSET_DOC)
    ap.add_argument("--lx-doc", default=DEFAULT_LX_DOC, help="build_lx_doc.py 产出的脚本清单（可选）")
    ap.add_argument("--server-version", type=int, default=0)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    with open(args.probe, encoding="utf-8") as fh:
        probe = json.load(fh)
    lx_doc = None
    if args.lx_doc and os.path.isfile(args.lx_doc):
        try:
            with open(args.lx_doc, encoding="utf-8") as fh:
                lx_doc = json.load(fh)
        except Exception:  # noqa: BLE001
            lx_doc = None

    doc, changes = build_doc(
        probe=probe,
        asset_path=args.asset,
        lx_doc=lx_doc,
        server_version=args.server_version,
    )
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as fh:
        json.dump(doc, fh, ensure_ascii=False, indent=2)
        fh.write("\n")

    print(
        f"music_version -> {doc['music_version']} "
        f"(L1={len(doc['music']['sources'])} L2_scripts={len(doc['music']['scripts'])})"
    )
    print("\n".join(changes))
    print(f"-> {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
