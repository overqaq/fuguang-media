#!/usr/bin/env python3
"""把「已验 confirmed 的线」种子清单并回直播下发清单（可重复跑，幂等）。

为什么需要（雷757）：`refresh_live_list.sh` 每轮从原始清单重算下发清单，
按缺口人工补进来、并且过了 `verify_live_content.py` 的线**不在原始清单里**，
于是每轮重算都把 confirmed 整批抹掉（实测：线上 sla_cctv / sla_rescue 计数都归零）。
根治办法是把 confirmed 落成一份**提交进仓的种子清单**
`app/src/main/assets/iptv/sla_confirmed.m3u`，由 `publish_cycle.sh` 在重算之后、
闸门之前用本脚本并回去，这样重算多少轮都还在。

规则（和 `check_iptv_pool.py` 的硬门禁对齐）：
  - 频道按 `prefilter_iptv.normalize_channel` 规范名对齐（马甲名也能对上正本）
  - 同频道内主机互异；同 URL 不重复插
  - 每频道条数上限走 `dedupe_rules.json` 的 live.max_urls_per_channel，超了砍尾巴
  - 插在该频道块最前面，`x-source="sla_confirmed" x-rank="0"`（端上 rank1 优先取）

用法: python3 tools/sources/merge_confirmed_seed.py --pool <m3u> [--seed <m3u>] [--dry-run]
"""
from __future__ import annotations
import argparse
import importlib.util
import json
import os
import re
import sys
from urllib.parse import urlsplit

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
DEFAULT_SEED = os.path.join(REPO, "app/src/main/assets/iptv/sla_confirmed.m3u")
RULES = os.path.join(REPO, "tools/sources/dedupe_rules.json")
TAG = "sla_confirmed"

_spec = importlib.util.spec_from_file_location("pf", os.path.join(REPO, "tools/prefilter/prefilter_iptv.py"))
_pf = importlib.util.module_from_spec(_spec)
sys.modules.setdefault("pf", _pf)
_spec.loader.exec_module(_pf)
normalize = _pf.normalize_channel


def attr(line: str, key: str) -> str:
    m = re.search(key + r'="([^"]*)"', line)
    return m.group(1) if m else ""


def parse_pairs(lines):
    """[(header, url)]；文件头的 #EXTM3U 等散行按 prefix 带过。"""
    pairs, prefix, i = [], [], 0
    while i < len(lines):
        l = lines[i]
        if l.startswith("#EXTINF") and i + 1 < len(lines) and lines[i + 1].strip() \
                and not lines[i + 1].startswith("#"):
            pairs.append((l, lines[i + 1].strip()))
            i += 2
        else:
            if not pairs:
                prefix.append(l)
            i += 1
    return prefix, pairs


def merge(pool_lines, seed_lines, cap: int):
    """返回 (新清单行, 实际插入的 url 列表)。幂等：已在不重复插。"""
    prefix, pairs = parse_pairs(pool_lines)
    _, seed = parse_pairs(seed_lines)
    by_ch, order = {}, []
    for h, u in pairs:
        c = normalize(attr(h, "tvg-name"))
        if c not in by_ch:
            by_ch[c] = []
            order.append(c)
        by_ch[c].append((h, u))
    have = {u for _, u in pairs}
    hosts = {}
    for c, rows in by_ch.items():
        hosts[c] = {urlsplit(u).netloc for _, u in rows}

    added = []
    for sh, su in seed:
        c = normalize(attr(sh, "tvg-name"))
        if c not in by_ch or su in have:
            continue                      # 没这个台 / 已经在了
        if urlsplit(su).netloc in hosts[c]:
            continue                      # 同主机（频道内主机互异是硬门禁）
        head = by_ch[c][0][0]
        newh = re.sub(r'x-source="[^"]*"', f'x-source="{TAG}"', head)
        newh = re.sub(r'x-rank="[^"]*"', 'x-rank="0"', newh)
        if 'x-source="' not in newh:
            newh = newh[:-1] + f' x-source="{TAG}" x-rank="0",' + newh.split(",")[-1]
        by_ch[c].insert(0, (newh, su))
        hosts[c].add(urlsplit(su).netloc)
        have.add(su)
        added.append(su)
        by_ch[c] = by_ch[c][:cap]         # 超上限砍尾巴

    out = list(prefix)
    for c in order:
        for h, u in by_ch[c]:
            out.append(h)
            out.append(u)
    return out, added


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--pool", required=True, help="要并回的下发清单（原地改写）")
    ap.add_argument("--seed", default=DEFAULT_SEED)
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()
    cap = int(json.load(open(RULES, encoding="utf-8"))["live"]["max_urls_per_channel"])
    pool = open(args.pool, encoding="utf-8").read().splitlines()
    seed = open(args.seed, encoding="utf-8").read().splitlines()
    out, added = merge(pool, seed, cap)
    print(f"SEED_MERGE seed={os.path.basename(args.seed)} 种子 {len(parse_pairs(seed)[1])} 条 "
          f"→ 实并回 {len(added)} 条（其余已在清单里/同主机）cap={cap}"
          f"{'（dry-run 未写回）' if args.dry_run else ''}")
    for u in added:
        print(f"  + {u[:88]}")
    if not args.dry_run and added:
        open(args.pool, "w", encoding="utf-8").write("\n".join(out) + "\n")


if __name__ == "__main__":
    main()
