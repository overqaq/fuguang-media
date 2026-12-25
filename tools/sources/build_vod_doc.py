#!/usr/bin/env python3
"""把 Mac 侧点播实测并进服务器点播清单（`vod_sources.json`），供统一清单 `/v1/sources` 与 `/v1/vod/sources` 共用。

改造口径（多类源统一管道一期 2026-12-25）：
  1) 候选正本合并内置订阅 `app/src/main/assets/subscription.json` 的全部点播源
     （含短剧叶子映射 `type_map` / `shortdrama_types` / `search` / `home.sections`），
     再与服务器清单底座对齐，避免内置加了新源而远程清单长期漏掉。
  2) 每个站点按 `vod_identity.stable_vod_source_id` 归一化稳定 ID（不绑 URL、不绑域名）。
  3) 按家里 Mac 电信直连实测 TTFB 计算 `priority`，写入统一 `urls[]` 结构与 `state`
     （`alive` / `dead`）；判死源标记 `state="dead"` + `priority=10`，交由下游
     `dedupe_gate.py --mode vod-doc` 剔除不进线上清单（种子仍留在内置订阅里，
     下轮 6h 周期复活自动回池）。
  4) `vod_version` 从服务器现值往上 +1，同时写入 `generated_at` 供 `/v1/sources` 单调推进。

用法:
  python3 tools/sources/build_vod_doc.py --probe outputs/evidence/source_cycle/vod_probe.json \
      --server-version 20270043 --out /tmp/vod_sources.json
"""
from __future__ import annotations

import argparse
import copy
import json
import os
import sys
import time
from typing import Any, Dict, List

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import vod_identity  # noqa: E402

REPO_ROOT = os.path.dirname(os.path.dirname(HERE))
SERVER_DOC = os.path.join(REPO_ROOT, "server/crowd_latency/app/vod_sources.json")
ASSET_DOC = os.path.join(REPO_ROOT, "app/src/main/assets/subscription.json")

# 实测活的源按快慢分档；死的统一压到 DEAD（并标 state="dead"，下游闸门剔除）。
FAST_STEP = 5
MIN_ALIVE_PRIORITY = 20
DEAD_PRIORITY = 10


def _merge_seed_sources(
    base_doc: Dict[str, Any], asset_path: str
) -> Tuple_Dict:
    """将内置订阅 `subscription.json` 的点播源池与首页行并入底座，避免远程池落后。"""
    doc = copy.deepcopy(base_doc)
    vod = doc.setdefault("vod", {})
    base_sources: List[Dict[str, Any]] = list(vod.get("sources") or [])

    if asset_path and os.path.isfile(asset_path):
        with open(asset_path, encoding="utf-8") as fh:
            asset = json.load(fh)
        asset_vod = (asset.get("categories") or {}).get("vod") or {}
        asset_sources: List[Dict[str, Any]] = list(asset_vod.get("sources") or [])

        by_id: Dict[str, Dict[str, Any]] = {}
        order: List[str] = []
        # 先收内置正本（type_map / shortdrama_types / search / has_ad 为实测正本）
        for src in asset_sources:
            sid = vod_identity.stable_vod_source_id(
                str(src.get("name") or src.get("id") or ""), src.get("id")
            )
            item = copy.deepcopy(src)
            item["id"] = sid
            by_id[sid] = item
            order.append(sid)
        # 再并入底座中独有的扩展源（如人工追加的镜像站/同品牌多站）
        for src in base_sources:
            sid = vod_identity.stable_vod_source_id(
                str(src.get("name") or src.get("id") or ""), src.get("id")
            )
            if sid not in by_id:
                item = copy.deepcopy(src)
                item["id"] = sid
                by_id[sid] = item
                order.append(sid)
            else:
                # 保留底座里额外的 mirrors
                existing_mirrors = list(by_id[sid].get("mirrors") or [])
                for m in src.get("mirrors") or []:
                    if m and m not in existing_mirrors and m != by_id[sid].get("api_base"):
                        existing_mirrors.append(m)
                if existing_mirrors:
                    by_id[sid]["mirrors"] = existing_mirrors
        vod["sources"] = [by_id[sid] for sid in order]

        # 首页行优先取内置正本（覆盖 movie/tv/anime/shortdrama 全 4 类）
        asset_sections = (asset_vod.get("home") or {}).get("sections") or []
        if asset_sections:
            vod.setdefault("home", {})["sections"] = copy.deepcopy(asset_sections)
        if asset_vod.get("probe") and not vod.get("probe"):
            vod["probe"] = copy.deepcopy(asset_vod["probe"])
        if asset_vod.get("protocol") and not vod.get("protocol"):
            vod["protocol"] = asset_vod["protocol"]
        if asset_vod.get("search_fanout") and not vod.get("search_fanout"):
            vod["search_fanout"] = asset_vod["search_fanout"]
    else:
        for src in base_sources:
            src["id"] = vod_identity.stable_vod_source_id(
                str(src.get("name") or src.get("id") or ""), src.get("id")
            )

    return doc


# Python 3.9+ typing alias for readability
Tuple_Dict = Dict[str, Any]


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
    base_doc: Dict[str, Any],
    server_version: int = 0,
    asset_path: str = ASSET_DOC,
) -> tuple[Dict[str, Any], List[str]]:
    doc = _merge_seed_sources(base_doc, asset_path)
    probe_ts = int(probe.get("generated_at") or time.time())

    measured_by_id: Dict[str, Dict[str, Any]] = {}
    measured_by_api: Dict[str, Dict[str, Any]] = {}
    for row in probe.get("sources") or []:
        sid = vod_identity.stable_vod_source_id(
            str(row.get("name") or row.get("id") or ""), row.get("id")
        )
        measured_by_id[sid] = row
        api = str(row.get("api_base") or "").strip().rstrip("/").lower()
        if api:
            measured_by_api[api] = row

    alive_rows = [r for r in (probe.get("sources") or []) if r.get("alive")]
    alive_rows.sort(key=lambda r: r.get("ttfb_ms") or 10 ** 9)
    rank_of: Dict[str, int] = {}
    for i, r in enumerate(alive_rows):
        sid = vod_identity.stable_vod_source_id(
            str(r.get("name") or r.get("id") or ""), r.get("id")
        )
        rank_of.setdefault(sid, i)

    changes: List[str] = []
    for source in doc["vod"]["sources"]:
        sid = vod_identity.stable_vod_source_id(
            str(source.get("name") or source.get("id") or ""), source.get("id")
        )
        source["id"] = sid
        api_key = str(source.get("api_base") or "").strip().rstrip("/").lower()
        row = measured_by_id.get(sid) or measured_by_api.get(api_key)
        before = source.get("priority")
        name = str(source.get("name") or sid)

        if row is None:
            source.setdefault("state", "alive")
            urls = [
                {
                    "url": source["api_base"],
                    "rank": 1,
                    "state": source["state"],
                    "source": name,
                }
            ]
            for idx, m in enumerate(source.get("mirrors") or [], start=2):
                urls.append({"url": m, "rank": idx, "state": source["state"], "source": name})
            source["urls"] = urls
            changes.append(f"  {sid:14} 没测到，保留 priority={before} state={source['state']}")
            continue

        stage = _stage_from_probe(row)
        if row["alive"]:
            prio = max(MIN_ALIVE_PRIORITY, 100 - rank_of.get(sid, len(alive_rows)) * FAST_STEP)
            source["priority"] = prio
            source["state"] = "alive"
            source["measured_ms"] = row.get("ttfb_ms")
            source["measured_at"] = probe_ts
            source["total"] = int(row.get("total") or 0)
            url_entry: Dict[str, Any] = {
                "url": source["api_base"],
                "rank": 1,
                "state": "alive",
                "source": name,
                "latencyMs": row.get("ttfb_ms"),
                "evidence": {
                    "at": probe_ts,
                    "stage": stage,
                    "total": int(row.get("total") or 0),
                },
            }
        else:
            source["priority"] = DEAD_PRIORITY
            source["state"] = "dead"
            source["measured_ms"] = None
            source["measured_at"] = probe_ts
            source["total"] = int(row.get("total") or 0)
            url_entry = {
                "url": source["api_base"],
                "rank": 1,
                "state": "dead",
                "source": name,
                "evidence": {
                    "at": probe_ts,
                    "stage": stage,
                    "total": int(row.get("total") or 0),
                },
            }

        urls = [url_entry]
        for idx, m in enumerate(source.get("mirrors") or [], start=2):
            if m and m != source["api_base"]:
                urls.append({"url": m, "rank": idx, "state": source["state"], "source": name})
        source["urls"] = urls

        changes.append(
            f"  {sid:14} priority {before} -> {source['priority']} state={source['state']}"
            f"  ({'实测 ' + str(row.get('ttfb_ms')) + 'ms' if row['alive'] else '判死: ' + (row.get('note') or '不可播')})"
        )

    old_version = int(doc.get("vod_version") or 0)
    base = max(old_version, server_version)
    doc["vod_version"] = base + 1
    doc["generated_at"] = probe_ts
    doc["vod"]["cache_hours"] = 6
    return doc, changes


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--probe", required=True, help="probe_vod_round.py 的输出")
    ap.add_argument("--in", dest="src", default=SERVER_DOC, help="服务器现用清单")
    ap.add_argument("--asset", default=ASSET_DOC, help="内置订阅正本（并入全量点播源与短剧映射）")
    ap.add_argument("--out", required=True, help="合并结果写到哪")
    ap.add_argument("--server-version", type=int, default=0,
                    help="服务器当前 vod_version；新版本从它往上加，不能只看仓库副本")
    args = ap.parse_args()

    with open(args.probe, encoding="utf-8") as fh:
        probe = json.load(fh)
    with open(args.src, encoding="utf-8") as fh:
        base_doc = json.load(fh)

    old_version = int(base_doc.get("vod_version") or 0)
    doc, changes = build_doc(
        probe=probe,
        base_doc=base_doc,
        server_version=args.server_version,
        asset_path=args.asset,
    )
    if args.server_version > old_version:
        print(f"仓库副本 vod_version={old_version} 落后于服务器 {args.server_version}，按服务器算")

    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as fh:
        json.dump(doc, fh, ensure_ascii=False, indent=2)
        fh.write("\n")

    print(f"vod_version {old_version} (服务器 {args.server_version}) -> {doc['vod_version']}")
    print("\n".join(changes))
    print(f"-> {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
