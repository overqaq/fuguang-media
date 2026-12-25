#!/usr/bin/env python3
"""把下发清单（m3u）按直播白名单收窄（雷776 的修复工具）。

背景：白名单收窄本来在 `refresh_live_list.sh → prefilter_iptv.py --scope-rules`（step 1）里做，
但 `publish_cycle.sh --skip-live` 会跳过 step 1，于是**池子没收窄就直接推**，
端上清单退回全量（实测 336 台）。`--no-gate` 又连去重闸门一起跳（雷776），
所以需要一个能单独跑的收窄步骤。

口径不自己定义：读 `sla_scope_rules.json` 的 `main_cctv_channels` + `hot_satellite_channels`，
比对走采集端同一个 `normalize_channel`（含 channel_aliases.json 马甲归一），
所以 `CCTV4美洲咪咕` 这种马甲名会归进 CCTV-4 一起留下，不会被误剔（雷754/雷767）。

用法:
  python3 tools/sources/scope_pool.py --m3u <清单> [--dry-run] [--rules <json>]
退出码: 0=成功（含 dry-run）2=参数/文件问题
"""
from __future__ import annotations

import argparse
import json
import os
import re
import sys
import time

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
sys.path.insert(0, os.path.join(REPO, "tools", "prefilter"))
from prefilter_iptv import normalize_channel  # noqa: E402

DEFAULT_RULES = os.path.join(REPO, "tools", "sources", "sla_scope_rules.json")
EXTINF_RE = re.compile(r'^#EXTINF:.*?tvg-name="([^"]*)"[^,]*,(.*)$', re.S)


def allowed_names(path: str) -> set:
    cfg = json.load(open(path, encoding="utf-8"))
    names = list(cfg.get("main_cctv_channels") or []) + list(cfg.get("hot_satellite_channels") or [])
    if not names:
        raise SystemExit(f"白名单读出来是空的（{path}），不收窄")
    return {normalize_channel(str(n)) for n in names if str(n).strip()}


def split_blocks(text: str):
    """[(头部行列表, url)]，头部含 #EXTINF 及其前面的属性行。"""
    blocks, head = [], []
    for line in text.splitlines():
        if line.startswith("#EXTINF"):
            head = [line]
        elif line and not line.startswith("#") and head:
            blocks.append((head, line.strip()))
            head = []
        elif not line and head:
            head = []
    return blocks


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--m3u", required=True)
    ap.add_argument("--rules", default=DEFAULT_RULES)
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()
    if not os.path.isfile(args.m3u):
        print(f"FATAL 清单不存在 {args.m3u}", file=sys.stderr)
        return 2
    allow = allowed_names(args.rules)
    text = open(args.m3u, encoding="utf-8").read()
    # 头部注释全留（`# generated_at=` / `# dedupe_gate:` 这些是下游检查读的，
    # 只留前三行会把它们弄丢——本轮就差点把 asset header 检查搞成新的 FAIL）
    header = []
    for ln in text.splitlines():
        if ln.startswith("#EXTINF") or (ln and not ln.startswith("#")):
            break
        if ln.strip():
            header.append(ln)
    blocks = split_blocks(text)
    kept, dropped = [], {}
    for head, url in blocks:
        m = EXTINF_RE.search(head[0])
        name = (m.group(2).strip() if m else "") or (m.group(1).strip() if m else "")
        if normalize_channel(name) in allow:
            kept.append((head, url))
        else:
            dropped[name] = dropped.get(name, 0) + 1
    print(f"SCOPE_POOL 条目 {len(blocks)} → 保留 {len(kept)} 条 "
          f"（白名单 {len(allow)} 台），剔 {len(dropped)} 个台名")
    if args.dry_run:
        print("dry-run 不写文件；被剔台名样例：", "、".join(sorted(dropped)[:12]))
        return 0
    out = [h for h in header if h.strip() and not h.startswith("# generated_at=")]
    if not any(h.startswith("#EXTM3U") for h in out):
        out.insert(0, "#EXTM3U")
    # `# generated_at=<UTC> channels=N` 是 checks/check_iptv_pool.py 读的头部行（上游
    # prefilter 写、下游重写头部时容易弄丢），收窄后频道数变了，由本工具刷新。
    n_channels = len({normalize_channel((EXTINF_RE.search(h[0]).group(2).strip()
                                         if EXTINF_RE.search(h[0]) else "") or "")
                      for h, _u in kept})
    out.insert(1, "# generated_at=" + time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
               + f" channels={n_channels}")
    out.append(f"# scope_pool: kept {len(kept)} lines for whitelist "
               f"(tools/sources/scope_pool.py)")
    for head, url in kept:
        out.extend(head)
        out.append(url)
    tmp = args.m3u + ".scoping"
    open(tmp, "w", encoding="utf-8").write("\n".join(out) + "\n")
    os.replace(tmp, args.m3u)
    print(f"SCOPE_POOL 已写回 {args.m3u}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
