#!/usr/bin/env python3
"""把内置订阅里实测出来的短剧映射，同步进**远程下发**的点播清单。

为什么需要（2026-12-24 短剧一期发现的硬伤）：
远程下发的源列表是**整份盖掉**内置 `subscription.json` 的（`VOD_APPLY tier=network`），
而远程那份正本 `server/crowd_latency/app/vod_sources.json` 是手维护的，比内置旧：

* 短剧整格没有（`type_map` 只有 movie/tv/anime，`home.sections` 没有 shortdrama 行）
  → 老用户联网拉到远程清单后，「短剧」页直接空白；
* 百度的 movie/tv/anime 还指着实测 0 条的父分类（雷 693 的口径），金鹰 anime=17 同理。

所以内置是短剧号段的**唯一正本**（有 `SubscriptionTypeMapTest` / `ShortDramaSubscriptionTest`
守着），这个脚本负责把内置的映射灌进远程清单，别让两份各说各话。

用法:
  python3 tools/sources/apply_shortdrama_to_vod_doc.py                 # 就地同步 + bump vod_version
  python3 tools/sources/apply_shortdrama_to_vod_doc.py --min-version 20270037   # 推送前对齐线上版本
  python3 tools/sources/apply_shortdrama_to_vod_doc.py --check         # 只检查不改（checks 门禁用）
退出码: 0=OK / 1=需要改或有缺口 / 2=用法或文件错
"""
from __future__ import annotations

import argparse
import json
import os
import sys

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
ASSET = os.path.join(REPO_ROOT, "app/src/main/assets/subscription.json")
DOC = os.path.join(REPO_ROOT, "server/crowd_latency/app/vod_sources.json")

# 短剧首页至少要几行才铺得满一屏（跟内置口径一致：4 行起）。
MIN_SHORT_ROWS = 4
# 补行时轮转的排序，跟点播首页行一致（时间/最热/高分）。
SORTS = ("time", "hits", "score")
SORT_TITLE = {"time": "最新", "hits": "热门", "score": "高分"}


def load(path: str) -> dict:
    if not os.path.isfile(path):
        print(f"FATAL 找不到 {path}")
        raise SystemExit(2)
    with open(path, encoding="utf-8") as fh:
        return json.load(fh)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--asset", default=ASSET, help="内置订阅（短剧号段正本）")
    ap.add_argument("--doc", default=DOC, help="远程下发清单正本")
    ap.add_argument("--min-version", type=int, default=0,
                    help="线上 vod_version；新版本取 max(现有, 该值)+1，同号客户端会用缓存白推")
    ap.add_argument("--check", action="store_true", help="只检查，不写文件")
    args = ap.parse_args()

    asset_vod = load(args.asset)["categories"]["vod"]
    doc = load(args.doc)
    doc_vod = doc["vod"]

    asset_sources = {s["id"]: s for s in asset_vod["sources"]}
    doc_sources = {s["id"]: s for s in doc_vod["sources"]}
    problems: list[str] = []
    changes: list[str] = []

    # ---------- 1) 逐源同步 type_map / shortdrama_types / search ----------
    for sid, src in doc_sources.items():
        ref = asset_sources.get(sid)
        if ref is None:
            # 远程有、内置没有：内置是实测正本，这条要么是历史遗留要么该进内置，这里只报不动。
            problems.append(f"{sid} 在远程清单里但内置订阅没有，内置才是实测正本，请人工确认")
            continue
        for key, value in (ref.get("type_map") or {}).items():
            if src.get("type_map", {}).get(key) != value:
                changes.append(f"{sid} type_map.{key}: {src.get('type_map', {}).get(key)} -> {value}")
                src.setdefault("type_map", {})[key] = value
        sdt = ref.get("shortdrama_types")
        if sdt is not None and src.get("shortdrama_types") != sdt:
            changes.append(f"{sid} shortdrama_types -> {sdt}")
            src["shortdrama_types"] = list(sdt)
        if "shortdrama" not in (src.get("type_map") or {}):
            problems.append(f"{sid} 同步后仍没有 shortdrama 映射")
        # 内置标了 search:false（搜索不过滤关键词的站）才写；没标就不写，保持默认开。
        if ref.get("search") is False:
            if src.get("search") is not False:
                changes.append(f"{sid} search -> false（wd= 不按关键词过滤）")
            src["search"] = False
        elif src.get("search") is False:
            changes.append(f"{sid} search: false -> 默认开")
            src.pop("search", None)

    # ---------- 2) 短剧首页行：内置的行只保留远程池里有的源 ----------
    pooled = set(doc_sources)
    asset_short = [s for s in asset_vod["home"]["sections"] if s.get("category") == "shortdrama"]
    rows = [dict(s) for s in asset_short if s.get("source") in pooled]
    used_sources = {r["source"] for r in rows}
    # 内置那几行绑的源可能不在远程池里（比如分集短剧绑西瓜），行数不够就用池里的源补，
    # 每个源一行、排序轮转，保证短剧页不是两三行空页。
    for sid in doc_sources:
        if len(rows) >= MIN_SHORT_ROWS:
            break
        if sid in used_sources:
            continue
        # 排序挑没出现过的，不然首页会出现两行同名（两行「最新短剧」）。
        used_sorts = {r.get("sort") for r in rows}
        sort = next((s for s in SORTS if s not in used_sorts), SORTS[len(rows) % len(SORTS)])
        rows.append({
            "id": f"{sort}-short",
            "title": f"{SORT_TITLE[sort]}短剧",
            "category": "shortdrama",
            "source": sid,
            "sort": sort,
            "pg": 1,
            "n": 20,
        })
        used_sources.add(sid)
    if len({r["title"] for r in rows}) != len(rows):
        problems.append("短剧首页行有重名，用户会看到两行一样的标题")
    if len(rows) < MIN_SHORT_ROWS:
        problems.append(f"短剧首页行只有 {len(rows)} 行（要求 >= {MIN_SHORT_ROWS}），远程池里的源不够")
    if len(rows) < 4:
        problems.append("短剧行绑的源在远程池里不存在，短剧页会空白")

    others = [s for s in doc_vod["home"]["sections"] if s.get("category") != "shortdrama"]
    merged = others + rows
    if json.dumps(merged, sort_keys=True) != json.dumps(doc_vod["home"]["sections"], sort_keys=True):
        changes.append(f"home.sections 短剧行 -> {len(rows)} 行（总 {len(merged)} 行）")
    doc_vod["home"]["sections"] = merged

    # ---------- 3) 版本 bump ----------
    old_version = int(doc.get("vod_version") or 0)
    new_version = max(old_version, args.min_version) + 1
    if changes or args.min_version >= old_version:
        doc["vod_version"] = new_version
        changes.append(f"vod_version {old_version} -> {new_version}")
    else:
        new_version = old_version

    for line in changes:
        print("  改:", line)
    for line in problems:
        print("  缺口:", line)

    if args.check:
        if changes or problems:
            print("FAIL: 远程清单与内置订阅不一致（跑 apply_shortdrama_to_vod_doc.py 同步）")
            return 1
        print("PASS: 远程清单已覆盖内置的短剧映射（sources=%d 短剧行=%d vod_version=%d）"
              % (len(doc_sources), len(rows), old_version))
        return 0

    with open(args.doc, "w", encoding="utf-8") as fh:
        json.dump(doc, fh, ensure_ascii=False, indent=2, sort_keys=True)
        fh.write("\n")
    print(f"OK 已写回 {args.doc}（vod_version={new_version}，改动 {len(changes)} 处）")
    return 1 if problems else 0


if __name__ == "__main__":
    raise SystemExit(main())
