#!/usr/bin/env python3
"""死线自动退种子（第十轮，雷792 的修法）。

问题：种子 `sla_confirmed.m3u` 只进不出（11 → 53 条）。confirmed 过的线永远留在种子里，
可它哪天彻底死了没人管——死线一直占着 `max_urls_per_channel=5` 的名额，
把新候选挤在池外，而且「清单里共 5 条」这个数字会骗人（实际能用的只有 2 条）。

判据（`evictable()` 里）：
  1) **单轮不可达不算死**（雷785 实证：网抖的时候每轮缺的台都不一样），
     连续 `--threshold`（默认 5）轮都不可达才退；任何一轮通了就清零重算。
  2) 只退**种子里**的线：不在种子上的线退了也没意义（它本来就没占名额）。
  3) 退种子必须可追溯：哪条、连续失败几轮、退前最后一轮的失败原因、
     它在种子里挂的频道名，全部写进证据文件（`--evidence`）。
  4) 名额要能被新候选补上：`publish_cycle.sh` 在合并种子**之前**跑本工具，
     退完紧接着 `merge_confirmed_seed.py`，同一轮就把空位填上。

台账由 `check_source_sla.py` 每轮写（`reach_ledger.json`，逐条可达/不可达 + 原因），
本工具只读台账、改种子，不自己探测。

用法:
  python3 tools/sources/seed_evict.py --ledger <reach_ledger.json> --seed <种子> [--pool <池子>]
                                          [--apply] [--threshold 5] [--evidence <json>]
退出码: 0=正常（含无可退）1=参数/文件问题
"""
from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import re
import sys

DEFAULT_THRESHOLD = 5


def update_ledger(ledger: dict, observations: dict, round_id: str) -> dict:
    """把本轮逐条可达结果并进台账。

    observations: {url: {"ok": bool, "reason": str}}
    通了 → `fail_streak` 归零（雷785：抖动一轮不算死）；不通 → 连续计数 +1。
    """
    out = {k: dict(v) for k, v in (ledger or {}).items()}
    for url, obs in (observations or {}).items():
        row = out.get(url, {})
        ok = bool(obs.get("ok"))
        if ok:
            row["fail_streak"] = 0
            row["last_ok_round"] = round_id
        else:
            row["fail_streak"] = int(row.get("fail_streak", 0)) + 1
            row["last_reason"] = str(obs.get("reason", ""))[:120]
        row["last_round"] = round_id
        row["last_ok"] = ok
        out[url] = row
    return out


def evictable(ledger: dict, seed_urls, threshold: int = DEFAULT_THRESHOLD) -> list:
    """台账里连续失败 >= threshold 轮、且确实挂在种子上的线。"""
    out = []
    for url in seed_urls:
        row = (ledger or {}).get(url)
        if not row:
            continue          # 没观测过（比如被同主机规则挤在池外）不算死
        streak = int(row.get("fail_streak", 0))
        if streak >= threshold:
            out.append({"url": url, "fail_streak": streak,
                        "last_round": row.get("last_round", ""),
                        "last_reason": row.get("last_reason", ""),
                        "last_ok_round": row.get("last_ok_round", "")})
    return out


def parse_seed(text: str):
    """种子 m3u → [(头部行, url)]，头部含它前面的 #EXTINF。"""
    out, head = [], []
    for line in text.splitlines():
        if line.startswith("#EXTINF"):
            head = [line]
        elif line and not line.startswith("#") and head:
            out.append((head, line.strip()))
            head = []
        elif not line:
            head = []
    return out


def refresh_header(header: list, channels: int) -> list:
    """刷新头部的 `# generated_at=<UTC> channels=N`（雷786）。

    m3u 的头部注释是下游输入（check_iptv_pool 拿它核频道数、scope_pool 拿它记来源），
    改写器不能丢；条数变了还必须同步刷新 channels=，否则下游拿旧数字核新清单。
    """
    stamp = dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    pat = re.compile(r"^#\s*generated_at=\S+\s+channels=\d+\s*$")
    out = [l for l in header if not pat.match(l)]
    line = f"# generated_at={stamp} channels={channels}"
    if out and out[0].startswith("#EXTM3U"):
        out.insert(1, line)
    else:
        out.insert(0, line)
    return out


def remove_from_seed(text: str, urls) -> tuple:
    """从种子文本里剔掉这些 URL（连同它们的 #EXTINF 行）。返回 (新文本, 被剔条目)。

    头部注释（#EXTM3U 与 `# generated_at=` / `# dedupe_gate:` / `# scope_pool:` 等）全部保留，
    只刷新 channels= 数字（雷786）。
    """
    targets = set(urls)
    lines = text.splitlines()
    header, first = [], len(lines)
    for i, line in enumerate(lines):
        if line.startswith("#EXTINF"):
            first = i
            break
        header.append(line)
    blocks = parse_seed("\n".join(lines[first:]))
    kept, removed = [], []
    for head, url in blocks:
        if url in targets:
            removed.append({"url": url, "extinf": head[0][:160]})
        else:
            kept.append((head, url))
    names = set()
    for head, _u in kept:
        m = re.search(r'tvg-name="([^"]+)"', head[0]) or re.search(r",([^,]*)$", head[0])
        if m:
            names.add(m.group(1))
    out = refresh_header(header, len(names))
    for head, url in kept:
        out.extend(head)
        out.append(url)
    return "\n".join(out) + "\n", removed


def _now() -> str:
    return dt.datetime.now(dt.timezone.utc).isoformat(timespec="seconds")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--ledger", required=True, help="check_source_sla.py 写的 reach_ledger.json")
    ap.add_argument("--seed", action="append", required=True,
                    help="种子文件，可多次（仓内和镜像都要退，否则下次同步又活过来）")
    ap.add_argument("--pool", action="append", default=[],
                    help="下发清单 m3u，可多次：死线光退种子不释放名额——"
                         "名额在池子里（每台 5 条），不同步剔掉新候选还是挤不进来")
    ap.add_argument("--threshold", type=int, default=DEFAULT_THRESHOLD)
    ap.add_argument("--apply", action="store_true", help="真写种子；不给就是 dry-run")
    ap.add_argument("--evidence", default="", help="退种子记录写这里（可追溯）")
    args = ap.parse_args()

    try:
        ledger = json.load(open(args.ledger, encoding="utf-8"))
    except (OSError, ValueError) as exc:
        print(f"SEED_EVICT 台账读不到（{exc}）——本轮不退，等台账攒够轮次", file=sys.stderr)
        return 1

    seeds = {}
    for path in args.seed:
        if not os.path.isfile(path):
            print(f"SEED_EVICT 种子不存在 {path}", file=sys.stderr)
            return 1
        seeds[path] = open(path, encoding="utf-8").read()
    all_urls = {u for text in seeds.values() for _h, u in parse_seed(text)}
    dead = evictable(ledger, all_urls, args.threshold)
    if not dead:
        print(f"SEED_EVICT 无可退线（阈值 连续{args.threshold} 轮不可达；"
              f"台账 {len(ledger)} 条、种子 {len(all_urls)} 条）")
        return 0

    for d in dead:
        print(f"SEED_EVICT 退 {d['url'][:70]} 连续失败{d['fail_streak']}轮 "
              f"最后不通={d['last_round']} 原因={d['last_reason'][:40] or '-'}")
    if args.apply:
        extinf_by_url = {}
        for path, text in seeds.items():
            new_text, removed = remove_from_seed(text, [d["url"] for d in dead])
            open(path, "w", encoding="utf-8").write(new_text)
            for r in removed:
                extinf_by_url.setdefault(r["url"], r["extinf"])
            print(f"SEED_EVICT 已写回 {path}（剔 {len(removed)} 条，剩 {new_text.count('#EXTINF')} 条）")
        # 可追溯（验收线 2）：除了 URL 和连续失败轮次，还要记下它当初挂在哪个台，
        # 否则事后查「谁把这条源删了」会查不到上下文。
        for d in dead:
            d["extinf"] = extinf_by_url.get(d["url"], "")
        for path in args.pool:
            if not os.path.isfile(path):
                print(f"SEED_EVICT 池子不存在 {path}", file=sys.stderr)
                return 1
            text = open(path, encoding="utf-8").read()
            new_text, removed = remove_from_seed(text, [d["url"] for d in dead])
            open(path, "w", encoding="utf-8").write(new_text)
            print(f"SEED_EVICT 已从池子剔 {len(removed)} 条死线 -> {path}"
                  f"（剩 {new_text.count('#EXTINF')} 条，名额已释放）")
    else:
        print("SEED_EVICT dry-run（加 --apply 才写种子）")

    if args.evidence:
        entry = {"at": _now(), "threshold": args.threshold, "applied": bool(args.apply),
                 "items": dead}
        history = []
        if os.path.isfile(args.evidence):
            try:
                history = json.load(open(args.evidence, encoding="utf-8")).get("evictions", [])
            except (OSError, ValueError):
                history = []
        doc = {"ledger_file": os.path.abspath(args.ledger),
               "evictions": history + [entry]}
        os.makedirs(os.path.dirname(os.path.abspath(args.evidence)), exist_ok=True)
        json.dump(doc, open(args.evidence, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
        print(f"SEED_EVICT 证据 -> {args.evidence}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
