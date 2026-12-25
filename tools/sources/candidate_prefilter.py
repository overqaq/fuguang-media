#!/usr/bin/env python3
"""候选预筛：送内容闸**之前**先按 host 剔掉同主机变体（第十一轮，雷797 的修法）。

问题（雷797 实锤）：第十轮给 CCTV-2 补源，挖到 33 条候选，其中不少是池子里
已有线的 scheme/路径变体（`shangyan-livod-cdn.cmsrict.com` 的 http 和 https 是同一条流）。
这些线一路过可达、过音频预检，最后花掉内容闸抽帧预算，判完 confirmed 才发现
「同主机已经有一条」被 `dedupe_gate` 挡在池外——预算白花。

口径只有一份（雷742）：开关读 `dedupe_rules.json` 的
`live.one_url_per_host_per_channel`，和产出端 `dedupe_gate.py` 同一个键、
同一种 host 算法（`urlsplit(url).hostname.lower()`），本轮只是把检查**前置**到挖掘端。

判据：
  1) 只按 host 比对，且**只在同频道内**比：候选的频道归一化后，
     若该频道在池子里已有同 host 的线 → 直接跳过，不进内容闸。
  2) 不同主机的候选一条不动。
  3) 开关关掉 = 老行为（不预筛），不偷偷改口径。
  4) 可追溯：候选多少条、预筛掉哪几条（host + 池子里撞车的那条）、
     送内容闸几条，全部写进 `--evidence`。

用法:
  python3 tools/sources/candidate_prefilter.py --candidates cand.json --pool <池子m3u> \
      --out kept.json --evidence evidence.json
候选格式：[{"channel": "CCTV-2", "url": "http://..."}] 或 [["CCTV-2", "http://..."]]
退出码: 0=正常 1=参数/文件问题
"""
from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import re
import sys
from urllib.parse import urlsplit

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
REPO = os.environ.get("FUGUANG_REPO") or os.path.dirname(os.path.dirname(
    os.path.dirname(os.path.abspath(__file__))))
# 频道名归一用采集端那一份（雷742：两份归一规则一旦漂移，候选的台名就和池子对不上）
sys.path.insert(0, os.path.join(REPO, "tools", "prefilter"))
from prefilter_iptv import normalize_channel  # noqa: E402  频道名归一口径（同 SLA/端上）

RULES_PATH = os.path.join(REPO, "tools", "sources", "dedupe_rules.json")


def host_of(url: str) -> str:
    """和 dedupe_gate.py 完全同一算法，别在这儿发明第二种 host 口径。"""
    return (urlsplit(url).hostname or "").lower()


def load_one_host_rule(path: str = RULES_PATH) -> bool:
    """读产出端同一个开关（雷742：口径只有一份）。"""
    try:
        return bool(json.load(open(path, encoding="utf-8"))["live"]
                    .get("one_url_per_host_per_channel", False))
    except (OSError, ValueError, KeyError):
        return False


def pool_hosts(pool_text: str) -> dict:
    """池子 → {归一化频道名: {host: 该 host 在池子里的那条 URL}}。"""
    out: dict = {}
    name = None
    for line in pool_text.splitlines():
        line = line.strip()
        if line.startswith("#EXTINF"):
            m = re.search(r'tvg-name="([^"]+)"', line) or re.search(r",([^,]*)$", line)
            name = normalize_channel(m.group(1)) if m else None
        elif line and not line.startswith("#"):
            if name:
                h = host_of(line)
                if h:
                    out.setdefault(name, {}).setdefault(h, line)
            name = None
    return out


def prefilter(cands, hosts_by_channel: dict, enabled: bool = True) -> tuple:
    """返回 (留下的候选, 被预筛掉的记录)。cands: [(channel, url)]。"""
    kept, dropped = [], []
    for ch, url in cands:
        h = host_of(url)
        clash = hosts_by_channel.get(normalize_channel(ch or ""), {}).get(h) if h else None
        if enabled and clash:
            dropped.append({"url": url, "channel": ch, "host": h, "clash_with": clash,
                            "reason": "same_host_in_pool"})
            continue
        kept.append((ch, url))
    return kept, dropped


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--candidates", required=True, help="候选 json：[{channel,url}] 或 [[channel,url]]")
    ap.add_argument("--pool", required=True, help="当前下发清单 m3u（拿它算每台已有 host）")
    ap.add_argument("--out", default="", help="预筛后留下的候选写这里（json）")
    ap.add_argument("--evidence", default="", help="预筛记录写这里（可追溯）")
    ap.add_argument("--rules", default=RULES_PATH, help="口径正本（默认 dedupe_rules.json）")
    args = ap.parse_args()

    try:
        raw = json.load(open(args.candidates, encoding="utf-8"))
    except (OSError, ValueError) as exc:
        print(f"PREFILTER 候选读不到（{exc}）", file=sys.stderr)
        return 1
    cands = []
    for r in raw if isinstance(raw, list) else []:
        if isinstance(r, dict):
            cands.append((r.get("channel") or r.get("name"), r.get("url")))
        elif isinstance(r, (list, tuple)) and len(r) >= 2:
            cands.append((r[0], r[1]))
    cands = [c for c in cands if c[1]]
    try:
        pool_text = open(args.pool, encoding="utf-8").read()
    except OSError as exc:
        print(f"PREFILTER 池子读不到（{exc}）", file=sys.stderr)
        return 1

    enabled = load_one_host_rule(args.rules)
    hosts = pool_hosts(pool_text)
    kept, dropped = prefilter(cands, hosts, enabled)
    print(f"PREFILTER 候选 {len(cands)} 条 → 预筛掉 {len(dropped)} 条（同主机，开关={enabled}）"
          f"→ 送内容闸 {len(kept)} 条")
    for d in dropped[:12]:
        print(f"  剔 {d['channel']} host={d['host']} 撞池子里 {d['clash_with'][:56]}")
    if len(dropped) > 12:
        print(f"  ...另 {len(dropped) - 12} 条")

    if args.out:
        json.dump([{"channel": c, "url": u} for c, u in kept],
                  open(args.out, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
        print(f"PREFILTER 留下 {len(kept)} 条 -> {args.out}")
    if args.evidence:
        doc = {"at": dt.datetime.now(dt.timezone.utc).isoformat(timespec="seconds"),
               "rule": "live.one_url_per_host_per_channel", "enabled": enabled,
               "pool": os.path.abspath(args.pool), "candidates": len(cands),
               "dropped_count": len(dropped), "to_content_gate": len(kept),
               "dropped": dropped}
        os.makedirs(os.path.dirname(os.path.abspath(args.evidence)) or ".", exist_ok=True)
        json.dump(doc, open(args.evidence, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
        print(f"PREFILTER 证据 -> {args.evidence}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
