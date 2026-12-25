#!/usr/bin/env python3
"""把检测员的实测结果合并成下发清单（服务器派发 §M4 的「合并」这一步）。

输入 `outputs/evidence/lx_probe/lx_probe.json`（定向检测员产物），输出两样东西：

  1. `music_sources.json` —— 下发口 `/v1/music/sources` 的正文，
     字段照客户端 `MusicWireParser`：`music_version` / `scripts[]`（url+sha256+health）。
  2. `publish/*.js` —— 要放到 VPS 静态目录的脚本正文。
     客户端拿到的 url 就是这个静态地址，sha256 对不上直接丢。

只留实测能用的：`init=1` 且 `health >= --min-health`（默认 0.3）。
检测员全挂时**不产新清单**——宁可不更新，也不能把用户手机上的好源池清空。

`music_version` 用「本轮时间戳」当不透明 id（跟 vod_version 一样只做比对，不做数值比较）。

用法:
  python3 tools/sources/build_lx_doc.py
  python3 tools/sources/build_lx_doc.py --min-health 0.5 --base-url https://api.example.com/music
"""
from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import shutil
import sys

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
PROBE = os.path.join(REPO_ROOT, "outputs/evidence/lx_probe/lx_probe.json")
OUT_DIR = os.path.join(REPO_ROOT, "outputs/evidence/lx_probe")
PUBLISH_DIR = os.path.join(OUT_DIR, "publish")
DEFAULT_BASE_URL = os.environ.get("FUGUANG_MUSIC_BASE_URL", "https://api.example.com/music")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--min-health", type=float, default=0.3)
    parser.add_argument("--base-url", default=DEFAULT_BASE_URL)
    parser.add_argument("--max", type=int, default=12, help="下发上限，别把清单撑爆")
    parser.add_argument("--probe", default=PROBE)
    args = parser.parse_args()

    if not os.path.isfile(args.probe):
        print(f"LX_DOC_FAIL 没有检测员结果 {args.probe}，先跑 probe_lx_sources.py", file=sys.stderr)
        return 1
    with open(args.probe, encoding="utf-8") as handle:
        doc = json.load(handle)
    rows = [r for r in doc.get("results", []) if r.get("init") and (r.get("health") or 0) >= args.min_health]
    rows.sort(key=lambda row: -(row.get("health") or 0))
    rows = rows[: args.max]
    if not rows:
        print(
            f"LX_DOC_FAIL 本轮没有健康度 ≥{args.min_health} 的脚本，不产新清单（保住手机上现有池）",
            file=sys.stderr,
        )
        return 1

    os.makedirs(PUBLISH_DIR, exist_ok=True)
    scripts = []
    for row in rows:
        source_path = row.get("path") or ""
        if not source_path:
            # 远程候选已经有可下载 url，直接透传，不用再托管一份。
            if not row.get("url"):
                continue
            hosted = row["url"]
        else:
            full = source_path if os.path.isabs(source_path) else os.path.join(REPO_ROOT, source_path)
            if not os.path.isfile(full):
                continue
            target = os.path.join(PUBLISH_DIR, os.path.basename(full))
            shutil.copyfile(full, target)
            hosted = f"{args.base_url.rstrip('/')}/{os.path.basename(full)}"
        scripts.append(
            {
                "url": hosted,
                "name": row.get("name", ""),
                "version": row.get("version", ""),
                "sha256": row.get("sha256", ""),
                "platforms": row.get("platforms", []),
                "qualities": [doc.get("quality", "320k")],
                "health": round(float(row.get("health") or 0.0), 4),
                "hits": row.get("hits", 0),
                "attempts": row.get("attempts", 0),
                "avg_ms": row.get("avg_ms", 0),
            }
        )
    if not scripts:
        print("LX_DOC_FAIL 一条都没合并出来（脚本正文都取不到？）", file=sys.stderr)
        return 1

    version = int(dt.datetime.now().strftime("%Y%m%d%H%M"))
    payload = {
        "music_version": str(version),
        "min_client_version": "",
        "generatedAt": int(dt.datetime.now().timestamp()),
        "probed_at": doc.get("probed_at", 0),
        "scripts": scripts,
    }
    out = os.path.join(OUT_DIR, f"music_sources_{version}.json")
    with open(out, "w", encoding="utf-8") as handle:
        json.dump(payload, handle, ensure_ascii=False, indent=2)
    latest = os.path.join(OUT_DIR, "music_sources.json")
    shutil.copyfile(out, latest)
    print(
        f"LX_DOC music_version={version} scripts={len(scripts)} "
        f"健康度区间={scripts[-1]['health']}~{scripts[0]['health']} 正文目录={PUBLISH_DIR}"
    )
    print(f"LX_DOC 清单={latest}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
