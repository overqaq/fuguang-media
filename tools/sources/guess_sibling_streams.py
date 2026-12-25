#!/usr/bin/env python3
"""按「已 confirmed 主机的命名规律」猜兄弟流（补台用）。

来历：CCTV-1 全池拉不通，主管靠眼看猜出 `cctv1hd` / `cctv1md` 两条能用的流
（`107.150.60.122/live/cctv9hd.m3u8` 能播 → 猜 `live/cctv1hd.m3u8`；
`gslb/zbdq5.m3u8?id=cctv9hd` → 猜 `?id=cctv1hd`）。这活儿不能只留在聊天记录里，
所以固化成脚本：**输入 = 已验证流 + 缺台清单，输出 = 候选 m3u**，
候选一律还得过 `verify_live_content.py` 才算数（猜出来 ≠ 可用）。

用法:
  python3 tools/sources/guess_sibling_streams.py \
      --m3u app/src/main/assets/iptv/cn_prefiltered.m3u \
      --confirmed outputs/evidence/source_chain_20261222/content/content_cache.json \
      --need cctv1,cctv3,CCTV-6 \
      --out /tmp/guess_cctv1.m3u

`--confirmed` 吃 `verify_live_content.py` 的判定缓存（只认 verdict=confirmed 的流），
也吃普通 m3u（全当候选主机）。猜法：从已验证流里抽出「主机 + 路径/查询模板」，
把频道代号换成目标频道的多种常见写法（`cctv1` / `cctv1hd` / `cctv1md` / `cctv1fhd`）再实例化。
"""
from __future__ import annotations

import argparse
import json
import os
import re
import sys
from typing import Dict, List, Tuple
from urllib.parse import urlsplit

# 频道代号的常见写法：裸号、hd、md（移动）、fhd/hd2（超清）、sd（标清）。
SLUG_SUFFIXES = ["", "hd", "md", "fhd", "sd", "50hd"]
# 只有「末段带频道代号」的 url 才能当模板；`1080p`/`index`/`zbdq5` 这类是清晰度或入口名。
CHANNEL_STEM_RE = re.compile(r"(?i)^(cctv|cetv|cgtn|hunan|hubei|hdbctv|sd[hx]?|bj[a-z]|js[a-z]|zj[a-z]|cq[tv]|anhui|jiangsu)\w*$")


def channel_slug(channel_id: str, name: str = "") -> str:
    """cctv1 / cctv-1 / CCTV-1 → cctv1；非 CCTV 系退化成去符号小写。"""
    raw = (channel_id or name or "").strip().lower()
    raw = re.sub(r"[\s\-_./]+", "", raw)
    return raw


def slug_variants(channel_id: str, name: str = "") -> List[str]:
    base = channel_slug(channel_id, name)
    out: List[str] = []
    for suffix in SLUG_SUFFIXES:
        candidate = f"{base}{suffix}" if suffix else base
        if candidate and candidate not in out:
            out.append(candidate)
    if base.startswith("cctv"):
        bare = base[4:].lstrip("0") or base[4:]
        for suffix in SLUG_SUFFIXES:
            candidate = f"cctv{bare}{suffix}"
            if candidate not in out:
                out.append(candidate)
    return out


def templates_from_urls(urls: List[str]) -> List[Tuple[str, str]]:
    """从已验证 url 里抽模板：把频道代号那段换成 `{slug}`。

    返回 [(模板, 说明)]。识别两种落点：路径末段 `live/<slug>.m3u8`、
    查询参数 `?id=<slug>` / `?channel=<slug>`。
    """
    out: List[Tuple[str, str]] = []
    seen = set()
    for url in urls:
        parts = urlsplit(url)
        stem = os.path.splitext(parts.path.split("/")[-1])[0] if parts.path else ""
        # 只认「末段带频道代号」的模板（cctv9hd / cctv15hd 这种）。
        # `.../1080p.m3u8`、`.../index.m3u8` 是清晰度/入口名，拿去换 slug 只会猜出垃圾。
        if stem and CHANNEL_STEM_RE.search(stem) and "." in (parts.path or ""):
            tmpl = url.replace(f"{stem}.", "{slug}.")
            if tmpl not in seen:
                seen.add(tmpl)
                out.append((tmpl, f"路径末段 {stem}"))
        for key in ("id", "channel", "ch", "name"):
            m = re.search(rf"(?:^|[?&]){key}=([^&]+)", parts.query or "")
            if m and CHANNEL_STEM_RE.search(m.group(1)):
                tmpl = url.replace(f"{key}={m.group(1)}", f"{key}={{slug}}")
                if tmpl not in seen:
                    seen.add(tmpl)
                    out.append((tmpl, f"查询参数 {key}={m.group(1)}"))
    return out


def load_confirmed_urls(path: str) -> List[str]:
    """判定缓存 json（只取 confirmed）或普通 m3u。"""
    if path.endswith(".json"):
        with open(path, encoding="utf-8") as fh:
            data = json.load(fh)
        urls = [v.get("url") or k.split("|", 2)[-1]
                for k, v in (data or {}).items()
                if isinstance(v, dict) and v.get("verdict") == "confirmed"]
        # 缓存里没存 url 时键里带着（id|name|url）
        if not urls:
            urls = [k.split("|", 2)[-1] for k, v in (data or {}).items()
                    if isinstance(v, dict) and v.get("verdict") == "confirmed"]
        return [u for u in urls if u]
    from verify_live_content import load_m3u_channels

    _, channels = load_m3u_channels(path)
    return [e["url"] for ch in channels for e in ch["urls"]]


def guess(templates: List[Tuple[str, str]], targets: List[Tuple[str, str]],
          existing: Dict[str, set]) -> List[Dict[str, str]]:
    out: List[Dict[str, str]] = []
    for cid, name in targets:
        for tmpl, why in templates:
            for slug in slug_variants(cid, name):
                url = tmpl.replace("{slug}", slug)
                if url in existing.get(cid, set()):
                    continue
                out.append({"id": cid, "name": name, "url": url,
                            "slug": slug, "template": tmpl, "why": why})
    return out


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--m3u", required=True, help="现有清单（读频道 id/名 + 已有流，避免猜重复）")
    ap.add_argument("--confirmed", default="", help="判定缓存 json 或 m3u，用来抽命名模板")
    ap.add_argument("--need", required=True, help="缺的台，逗号分隔（id 或名字）")
    ap.add_argument("--out", default="", help="候选 m3u 输出")
    ap.add_argument("--max-per-channel", type=int, default=6)
    args = ap.parse_args()

    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    from verify_live_content import load_m3u_channels

    _, channels = load_m3u_channels(args.m3u)
    by_key = {}
    for ch in channels:
        by_key[ch["id"].lower()] = ch
        by_key[ch["name"].lower()] = ch
    existing = {ch["id"]: {e["url"] for e in ch["urls"]} for ch in channels}

    targets: List[Tuple[str, str]] = []
    for token in [t.strip() for t in args.need.split(",") if t.strip()]:
        ch = by_key.get(token.lower())
        targets.append((ch["id"] or token.lower(), ch["name"] or token))

    confirmed_urls = load_confirmed_urls(args.confirmed) if args.confirmed else []
    if not confirmed_urls:
        confirmed_urls = [e["url"] for ch in channels for e in ch["urls"]]
    templates = templates_from_urls(confirmed_urls)

    guessed = guess(templates, targets, existing)
    per_channel: Dict[str, int] = {}
    lines = ["#EXTM3U",
             f"# 猜出来的候选（guess_sibling_streams.py），必须再过 verify_live_content.py 判定",
             f"# 模板 {len(templates)} 条 × 目标台 {len(targets)} 个 = {len(guessed)} 条候选"]
    for g in guessed:
        if per_channel.get(g["id"], 0) >= args.max_per_channel:
            continue
        per_channel[g["id"]] = per_channel.get(g["id"], 0) + 1
        rank = per_channel[g["id"]]
        note = f'猜法:{g["why"]} slug={g["slug"]}'
        lines.append('#EXTINF:-1 tvg-id="%s" tvg-name="%s" group-title="央视" '
                     'x-note="%s" x-source="guessed" x-rank="%d",%s'
                     % (g["id"], g["name"], note, rank, g["name"]))
        lines.append(g["url"])
        print(f'[{g["id"]}] {g["url"]}   <- {g["why"]} slug={g["slug"]}')
    text = "\n".join(lines) + "\n"
    if args.out:
        with open(args.out, "w", encoding="utf-8") as fh:
            fh.write(text)
        print(f"GUESS_OUT -> {args.out}（下一步：verify_live_content.py --m3u {args.out} --all）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
