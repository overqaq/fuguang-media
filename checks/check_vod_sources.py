#!/usr/bin/env python3
"""VOD source-pool asset invariants (project check, S-A2 + S-A3).

Verifies the bundled `subscription.json` keeps at least five AppleCMS sources,
each with an explicit movie/tv/anime/shortdrama type_map, three non-empty hit
probes, and home rows (4 per category, each referencing a known source). It is
static half of the source gate; live search/playability is covered by the T1
`VOD_PROBE` run documented in README (雷 689 / 雷 691: HTTP 200 and a non-empty
`ac=list` alone do not prove a source is searchable or playable). Remember
雷 693: root type ids often return near-empty pages, so type_map must point at
a content-bearing child type.

Usage: python3 -I checks/check_vod_sources.py [repo_root]
Exit: 0 PASS / 1 FAIL / 2 usage
"""

from __future__ import annotations

import json
import os
import sys

MIN_SOURCES = 5
# 短剧必须一起断言：maccms 的短剧**不挂根分类**（金鹰 30 / 红牛 30 / 极速 38 的
# 「短剧」根类型 total=0），type_map 必须指到有货的叶子分类（雷 693 同源）。
# 实测号段见 outputs/duanju_20261224/probe_duanju.txt。
TYPES = ("movie", "tv", "anime", "shortdrama")
SECTION_CATEGORIES = ("movie", "tv", "anime", "shortdrama")
PROBES = 3
HOME_ROWS_PER_CATEGORY = 4


def fail(message: str) -> int:
    print(f"FAIL: {message}")
    return 1


def main() -> int:
    if len(sys.argv) > 2:
        print(__doc__)
        return 2
    root = sys.argv[1] if len(sys.argv) == 2 else os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    asset = os.path.join(root, "app", "src", "main", "assets", "subscription.json")
    if not os.path.isfile(asset):
        return fail(f"missing asset: {asset}")

    try:
        with open(asset, encoding="utf-8") as handle:
            doc = json.load(handle)
    except (OSError, json.JSONDecodeError) as exc:
        return fail(f"cannot parse {asset}: {exc}")

    vod = (doc.get("categories") or {}).get("vod") or {}
    sources = vod.get("sources") or []
    if not isinstance(sources, list) or len(sources) < MIN_SOURCES:
        return fail(f"sources={len(sources) if isinstance(sources, list) else 'invalid'}, expected >= {MIN_SOURCES}")

    ids = []
    for index, source in enumerate(sources):
        if not isinstance(source, dict):
            return fail(f"source[{index}] is not an object")
        sid = str(source.get("id") or "").strip()
        name = str(source.get("name") or "").strip()
        api_base = str(source.get("api_base") or "").strip()
        if not sid:
            return fail(f"source[{index}] has a blank id")
        if not name:
            return fail(f"{sid} has a blank name")
        if not api_base.startswith("https://"):
            return fail(f"{sid} api_base is not https: {api_base!r}")
        ids.append(sid)

        type_map = source.get("type_map") or {}
        for media_type in TYPES:
            value = type_map.get(media_type)
            if not isinstance(value, int) or value <= 0:
                return fail(f"{sid} type_map[{media_type}] must be a positive int, got {value!r}")

    duplicates = sorted({sid for sid in ids if ids.count(sid) > 1})
    if duplicates:
        return fail(f"duplicate source ids: {duplicates}")

    probes = (vod.get("probe") or {}).get("hit_probes") or []
    probes = [str(probe).strip() for probe in probes if str(probe).strip()]
    if len(probes) < PROBES:
        return fail(f"hit_probes={len(probes)}, expected >= {PROBES}")
    if len(set(probes)) != len(probes):
        return fail(f"duplicate hit_probes: {probes}")

    sections = (vod.get("home") or {}).get("sections") or []
    if not isinstance(sections, list):
        return fail("home.sections must be a list")
    section_ids = []
    seen_sources = set(ids)
    for index, section in enumerate(sections):
        if not isinstance(section, dict):
            return fail(f"home.sections[{index}] is not an object")
        section_id = str(section.get("id") or "").strip()
        title = str(section.get("title") or "").strip()
        category = str(section.get("category") or "").strip()
        source = str(section.get("source") or "").strip()
        if not section_id or not title:
            return fail(f"home.sections[{index}] needs non-blank id/title")
        if category not in SECTION_CATEGORIES:
            return fail(f"{section_id} category={category!r}, expected {'/'.join(SECTION_CATEGORIES)}")
        if source not in seen_sources:
            return fail(f"{section_id} references unknown source {source!r}")
        page = section.get("pg", 1)
        limit = section.get("n", 20)
        if not isinstance(page, int) or page < 1:
            return fail(f"{section_id} pg={page!r}, expected >= 1")
        if not isinstance(limit, int) or not 1 <= limit <= 60:
            return fail(f"{section_id} n={limit!r}, expected 1..60")
        section_ids.append(section_id)

    duplicates = sorted({sid for sid in section_ids if section_ids.count(sid) > 1})
    if duplicates:
        return fail(f"duplicate home section ids: {duplicates}")
    for category in SECTION_CATEGORIES:
        count = sum(1 for section in sections if section.get("category") == category)
        if count < HOME_ROWS_PER_CATEGORY:
            return fail(f"home.sections category={category} rows={count}, expected >= {HOME_ROWS_PER_CATEGORY}")

    print(
        f"PASS: sources={len(sources)} ids={','.join(ids)} "
        f"types=movie/tv/anime/shortdrama probes={len(probes)} home_rows={len(sections)}"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
