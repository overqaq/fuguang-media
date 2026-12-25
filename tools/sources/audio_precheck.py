#!/usr/bin/env python3
"""音频预筛（雷764）：抽帧 OCR 之前先用 ffprobe 判音频，坏编码直接不送内容闸。

为什么要有这个（雷764 实测）：内容闸门每条要拉段 + 抽 4 帧 + OCR + 音频探测，
是整轮最贵的预算（45 分钟只出 4 条判定那一轮）。而 tsfile 族这类老切片服务
音频普遍是 mp2 —— Android 保证支持的编码列表里没有它（雷729），
手机解不了 = 没声音 = 注定判死。实测 tsfile 族 22 条送验只 confirmed 3 条（13%），
一半闸门预算烧在注定判死的线上。

ffprobe 看音频编码 + 音量只要 1-2 秒，比抽帧 OCR 便宜两个数量级，
所以顺序应该是：**可达 → 音频 → 台标/广告循环**，不是反过来。

口径直接复用 `check_source_sla.audio_ok()`（和 SLA 判「可用活源」的第二关同一个函数），
预筛过了的内容闸再判一遍不会翻案，只是省掉了抽帧那一步。

用法:
  python3 tools/sources/audio_precheck.py --m3u 候选.m3u --out 音频预筛.json [--workers 12]
  python3 tools/sources/audio_precheck.py --url <一条>          # 单条排查
退出码: 0=有过的 1=全没过 2=参数/文件问题
"""
from __future__ import annotations
import argparse
import concurrent.futures as cf
import json
import os
import re
import sys

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
sys.path.insert(0, os.path.join(REPO, "tools", "sources"))
for _k in ("HTTP_PROXY", "HTTPS_PROXY", "http_proxy", "https_proxy"):
    os.environ.pop(_k, None)          # 直连不挂代理（雷727）
from check_source_sla import audio_ok  # noqa: E402

EXTINF_RE = re.compile(r'^#EXTINF:.*?tvg-name="([^"]*)"[^,]*,(.*)$')


def parse_m3u(path: str):
    """[(channel, url)]，EXTINF 与 URL 成对；解析不出 tvg-name 的用行尾显示名兜底。"""
    lines = open(path, encoding="utf-8", errors="ignore").read().splitlines()
    out = []
    for i, line in enumerate(lines):
        if not line.startswith("#EXTINF"):
            continue
        url = lines[i + 1].strip() if i + 1 < len(lines) else ""
        if not url.startswith("http"):
            continue
        m = EXTINF_RE.match(line.strip())
        if m:
            out.append((m.group(1) or m.group(2).strip(), url))
        else:
            out.append((line.strip().rsplit(",", 1)[-1].strip(), url))
    return out


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--m3u", default="", help="候选清单（EXTINF + URL 成对）")
    ap.add_argument("--url", default="", help="只查一条（排查用）")
    ap.add_argument("--out", default="", help="结果 json")
    ap.add_argument("--workers", type=int, default=12)
    args = ap.parse_args()

    if args.url:
        items = [("", args.url)]
    elif args.m3u:
        if not os.path.isfile(args.m3u):
            print(f"FATAL 清单不存在：{args.m3u}", file=sys.stderr)
            return 2
        items = parse_m3u(args.m3u)
    else:
        print("FATAL 需要 --m3u 或 --url", file=sys.stderr)
        return 2
    if not items:
        print("FATAL 清单里解析不出候选", file=sys.stderr)
        return 2

    def one(item):
        ch, url = item
        try:
            ok, why = audio_ok(url)
        except Exception as exc:                       # noqa: BLE001 探测异常只算这条没过
            ok, why = False, f"probe_error:{exc}"
        return {"channel": ch, "url": url, "audio_ok": ok, "why": why}

    rows = []
    with cf.ThreadPoolExecutor(max_workers=args.workers) as pool:
        for row in pool.map(one, items):
            rows.append(row)
            mark = "过" if row["audio_ok"] else "不过"
            print(f"[{mark}] {(row['channel'] or '-')[:18]:<18} {row['url'][:72]:<72} {row['why'][:48]}")

    passed = [r for r in rows if r["audio_ok"]]
    print(f"AUDIO_PRECHECK 送 {len(rows)} 条 → 过 {len(passed)} 条"
          f"（挡掉 {len(rows) - len(passed)} 条，省掉等量抽帧 OCR）")
    if args.out:
        json.dump({"total": len(rows), "passed": len(passed), "rows": rows},
                  open(args.out, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
        print("AUDIO_OUT ->", args.out)
        # 只过音频的单独出一份 m3u，直接喂 verify_live_content.py
        ok_path = args.out.rsplit(".", 1)[0] + "_passed.m3u"
        with open(ok_path, "w", encoding="utf-8") as fh:
            fh.write("#EXTM3U\n")
            for r in passed:
                fh.write(f'#EXTINF:-1 tvg-name="{r["channel"]}",{r["channel"]}\n{r["url"]}\n')
        print("AUDIO_PASSED_M3U ->", ok_path)
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
