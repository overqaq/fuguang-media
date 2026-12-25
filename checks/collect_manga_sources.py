#!/usr/bin/env python3
"""漫画源采集器：把市面源生态收成一份可分发的清单（manga_ 段，规格 §11）。

为什么需要它：中文漫画站一家一套解析代码，手写源永远追不上站点数量。
市面最大的机器可读语料是 **Mihon/Komikku 扩展索引**（keiyoushi 那份，
1743 个扩展 APK / 2844 个源，中文 85 个），每条带 `homeUrl`，
所以「收集 → 探针筛 → 分发」这条管线能自动化。

三步：
  1. **收**：拉扩展索引（可配多个源仓库），解析出扩展名 / 包名 / 语言 / NSFW / homeUrl；
  2. **筛**：并发探 `homeUrl`，分 `OK / CF挑战 / 连不上 / 过小`，按语言与可达性打分；
  3. **分发**：写 `inventory.json`（全量）+ `candidates.json`（可达、非 NSFW、按延迟排序）
     + `inventory.md`（人看的表）。

用法: python3 -I checks/collect_manga_sources.py [--lang zh,all] [--out DIR] [--no-probe]
退出: 0 正常 / 1 索引拉不下来 / 2 用法错
"""

from __future__ import annotations

import argparse
import concurrent.futures as cf
import json
import os
import ssl
import time
import urllib.request
from datetime import date

# 已实测可用的扩展索引（Mihon 官方扩展仓库停更后，社区主力是 keiyoushi 这份）。
INDEXES = {
    "keiyoushi": "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.json",
}
UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
CTX = ssl.create_default_context()
CTX.check_hostname = False
CTX.verify_mode = ssl.CERT_NONE
# 探针只拿这么多字节就够判可达性，别把带宽喂狗。
PROBE_BYTES = 60_000
PROBE_TIMEOUT = 12
WORKERS = 14


def fetch(url: str, timeout: int = 30) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=timeout, context=CTX) as resp:
        return resp.read()


def parse_index(name: str, raw: bytes) -> list[dict]:
    """扩展索引 → 扁平源列表。索引里 extensionList.extensions 是列表，
    每个扩展的 sources[] 才是源（一个扩展可能带多个源）。"""
    doc = json.loads(raw)
    entries = doc.get("extensionList", {}).get("extensions", [])
    out = []
    for ext in entries:
        pkg = ext.get("packageName", "")
        parts = pkg.split(".")
        lang = parts[4] if len(parts) > 5 else "?"
        nsfw = ext.get("contentWarning") == "CONTENT_WARNING_SEXUAL"
        for src in ext.get("sources", []) or []:
            out.append({
                "repo": name,
                "source_id": src.get("id"),
                "source_name": src.get("name"),
                "lang": src.get("language") or lang,
                "ext_name": ext.get("name"),
                "package": pkg,
                "ext_lib": ext.get("extensionLib"),
                "nsfw": nsfw,
                "home": src.get("homeUrl"),
                "apk": (ext.get("resources") or {}).get("apkUrl"),
            })
    return out


def probe(row: dict) -> dict:
    url = row.get("home")
    if not url:
        row["probe"] = "无homeUrl"
        return row
    start = time.time()
    try:
        body = fetch(url, PROBE_TIMEOUT)
        ms = int((time.time() - start) * 1000)
        head = body[:4000].decode("utf-8", "replace").lower()
        if "just a moment" in head or "attention required" in head or "cf-browser-verification" in head:
            verdict = "CF挑战"
        elif len(body) > 3000:
            verdict = "OK"
        else:
            verdict = "过小"
        row.update(probe=verdict, size=len(body), ms=ms)
    except Exception as exc:  # noqa: BLE001
        row.update(probe="连不上", ms=int((time.time() - start) * 1000),
                   reason=(str(exc) or exc.__class__.__name__)[:60])
    return row


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--lang", default="zh,all", help="逗号分隔语言码，默认 zh,all")
    ap.add_argument("--out", default=None, help="输出目录，默认 outputs/evidence/manga_sources_<日期>")
    ap.add_argument("--no-probe", action="store_true", help="只收不探（离线出全量清单）")
    args = ap.parse_args()

    langs = {x.strip() for x in args.lang.split(",") if x.strip()}
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    out_dir = args.out or os.path.join(root, "outputs/evidence", f"manga_sources_{date.today():%Y%m%d}")
    os.makedirs(out_dir, exist_ok=True)

    rows: list[dict] = []
    for name, url in INDEXES.items():
        try:
            raw = fetch(url)
        except Exception as exc:  # noqa: BLE001
            print(f"MANGA_COLLECT repo={name} ok=0 reason={exc}")
            return 1
        parsed = parse_index(name, raw)
        print(f"MANGA_COLLECT repo={name} ok=1 扩展源总数={len(parsed)}")
        rows += parsed

    if not args.no_probe:
        picked = [r for r in rows if r["lang"] in langs]
        print(f"MANGA_COLLECT 待探 lang={sorted(langs)} 数量={len(picked)}")
        with cf.ThreadPoolExecutor(max_workers=WORKERS) as pool:
            probed = list(pool.map(probe, picked))
        by = {}
        for r in probed:
            by[r["probe"]] = by.get(r["probe"], 0) + 1
        print(f"MANGA_COLLECT 探针结果 {by}")
    else:
        probed = [r for r in rows if r["lang"] in langs]

    reachable = [r for r in probed if r.get("probe") == "OK"]
    safe = [r for r in reachable if not r["nsfw"]]
    safe.sort(key=lambda r: r.get("ms", 9999))

    with open(os.path.join(out_dir, "inventory.json"), "w", encoding="utf-8") as fh:
        json.dump(probed, fh, ensure_ascii=False, indent=1)
    with open(os.path.join(out_dir, "candidates.json"), "w", encoding="utf-8") as fh:
        json.dump(safe, fh, ensure_ascii=False, indent=1)

    lines = [
        f"# 漫画源市面清单（{date.today():%Y-%m-%d}）",
        "",
        f"- 语料：Mihon/Komikku 扩展索引（`{'`, `'.join(INDEXES)}`），全量 {len(rows)} 源",
        f"- 本次筛选语言：`{', '.join(sorted(langs))}` → {len(probed)} 源",
        f"- 本机可达：**{len(reachable)}**，其中非 NSFW：**{len(safe)}**",
        "",
        "| 源 | 语言 | 探针 | 延迟 | NSFW | 首页 |",
        "|---|---|---|---|---|---|",
    ]
    for r in sorted(probed, key=lambda x: (x.get("probe") != "OK", x.get("ms", 9999))):
        lines.append(
            f"| {r['source_name']} | {r['lang']} | {r.get('probe','-')} | "
            f"{str(r.get('ms','-'))+'ms' if r.get('ms') else '-'} | "
            f"{'是' if r['nsfw'] else ''} | {r.get('home') or ''} |"
        )
    with open(os.path.join(out_dir, "inventory.md"), "w", encoding="utf-8") as fh:
        fh.write("\n".join(lines) + "\n")

    print(f"MANGA_COLLECT 输出 {out_dir}/inventory.json|candidates.json|inventory.md")
    print(f"MANGA_COLLECT 候选（可达+非NSFW）= {len(safe)}")
    for r in safe[:12]:
        print(f"  {r['source_name']:<16} {r['lang']:<4} {r.get('ms'):>5}ms {r.get('home')}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
