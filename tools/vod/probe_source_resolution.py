#!/usr/bin/env python3
"""采集站真实分辨率验真（防「假 4K」）。

坑（2026-12-21）：maccms 的 `vod_play_url` 给的是**播放页**（`/play/xxx`），
不是流地址；ffprobe 直接打它会报 Invalid data，加 `.m3u8` 又 404。
真地址在播放页正文里：`const vid = 'https://.../play/xxx/index.m3u8'`。

用法：
  python3 tools/vod/probe_source_resolution.py            # 跑内置候选
  python3 tools/vod/probe_source_resolution.py <名称> <api> <type_id> [条数]
"""
from __future__ import annotations

import json
import re
import subprocess
import sys
import time
from urllib.parse import urlsplit

UA = "Mozilla/5.0 (Linux; Android 14) Fuguang/0.5"
DOH = ["https://dns.alidns.com/resolve?name={h}&type=A", "https://doh.pub/dns-query?name={h}&type=A"]


def curl(url: str, resolve: str = "", timeout: int = 15) -> str:
    cmd = ["curl", "-s", "--noproxy", "*", "-m", str(timeout), "-A", UA]
    if resolve:
        cmd += ["--resolve", resolve]
    cmd.append(url)
    try:
        return subprocess.run(cmd, capture_output=True, text=True, timeout=timeout + 4).stdout
    except Exception:  # noqa: BLE001
        return ""


def real_ip(host: str) -> str:
    for tpl in DOH:
        try:
            data = json.loads(curl(tpl.format(h=host), 8))
            for ans in data.get("Answer") or []:
                if ans.get("type") == 1:
                    return str(ans.get("data", ""))
        except Exception:  # noqa: BLE001
            continue
    return ""


def api_get(api: str, query: str) -> str:
    parts = urlsplit(api)
    host = parts.hostname or ""
    port = parts.port or (443 if parts.scheme == "https" else 80)
    ip = real_ip(host)
    return curl(api + query, f"{host}:{port}:{ip}" if ip else "")


def stream_of(play_url: str) -> str:
    """播放页 → 真流地址。"""
    body = curl(play_url)
    m = re.search(r"(https?://[^'\"\s]+\.m3u8)", body or "")
    return m.group(1) if m else ""


def resolution(stream: str) -> tuple[str, int, int]:
    try:
        p = subprocess.run(
            ["ffprobe", "-v", "error", "-user_agent", UA, "-rw_timeout", "25000000",
             "-show_entries", "stream=codec_name,width,height", "-of", "csv=p=0", stream],
            capture_output=True, text=True, timeout=40,
        )
        first = (p.stdout or "").strip().splitlines()
        if first:
            bits = first[0].split(",")
            if len(bits) >= 3 and bits[1].isdigit() and bits[2].isdigit():
                return bits[0], int(bits[1]), int(bits[2])
    except Exception:  # noqa: BLE001
        pass
    return "-", 0, 0


def check(name: str, api: str, type_id: int, limit: int = 3) -> None:
    data = json.loads(api_get(api, f"?ac=videolist&t={type_id}&pg=1") or "{}")
    print(f"\n### {name} t={type_id} 抽 {limit} 条")
    for item in (data.get("list") or [])[:limit]:
        play = item.get("vod_play_url") or ""
        first = re.findall(r"\$(https?://[^$]+)", play)
        title = item.get("vod_name")
        marked = bool(re.search(r"4k|uhd|ud|2160", str(title), re.I))
        if not first:
            print(f"   《{title}》 无播放地址")
            continue
        stream = stream_of(first[0])
        if not stream:
            print(f"   《{title}》 播放页解析不出流地址")
            continue
        codec, w, h = resolution(stream)
        verdict = "真4K" if h >= 2160 or w >= 3840 else ("1080p级" if h >= 1080 else "低于1080p")
        print(f"   《{title[:22]}》 标4K={marked} {codec} {w}x{h} → {verdict}")
        time.sleep(1)


def main() -> int:
    if len(sys.argv) >= 4:
        check(sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4]) if len(sys.argv) > 4 else 3)
        return 0
    for name, api, tid in [
        ("极速", "https://jisuzy.com/api.php/provide/vod/", 14),
        ("西瓜", "https://xgzy.tv/api.php/provide/vod/", 11),
    ]:
        check(name, api, tid)
    return 0


if __name__ == "__main__":
    sys.exit(main())
