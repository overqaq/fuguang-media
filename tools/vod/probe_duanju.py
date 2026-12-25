#!/usr/bin/env python3
"""短剧叶子分类实测器（DoH 绕 fake-ip，口径同 tools/vod/probe_cms_sources.py）。

为什么要单独一个工具（2026-12-24 实测）：
 1. 短剧在 maccms 里**不挂在根分类**：`短剧` 根类型（金鹰 30 / 红牛 30 / 极速 38）
    `total=0`，货全挂在叶子分类（现代都市 / 古装仙侠 / 女频恋爱 / 都市脑洞…）——
    与雷 693「type_map 必须指叶子」同一个坑，短剧更严重。
 2. 短剧的 `vod_play_url` 有两种形态：整剧一条 m3u8（魔都/无尽/金鹰 m3u8 线），
    和分集 m3u8（西瓜 xiguam3u8 线，一部 88 集）。首页/选集/连播要分开处理，
    所以必须把「分集数」测出来，不能只测「能不能起播」。
 3. 播放线路里第一条常是**播放页**（`/play/xxx`，正文里 `const vid='…index.m3u8'`），
    直接打它拿到的是 HTML。本工具优先选 `.m3u8` 结尾的线路，
    只有播放页时回正文里抠真流地址。

用法：
  python3 tools/vod/probe_duanju.py [candidates.txt]
candidates.txt 每行：源名<TAB>接口地址（同 probe_cms_sources.py）
"""
from __future__ import annotations

import json
import re
import subprocess
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import quote, urlsplit

UA = "Mozilla/5.0 (Linux; Android 14) Fuguang/0.5"
DOH = ["https://dns.alidns.com/resolve?name={h}&type=A", "https://doh.pub/dns-query?name={h}&type=A"]
KEYS = ("短剧", "女频", "男频", "爽", "擦边", "古装仙侠", "现代都市", "穿越", "言情", "重生", "脑洞", "都市")
LINE_SEP = "$$$"


def curl(url: str, resolve: str = "", timeout: int = 12, rng: str = "", follow: bool = False) -> tuple[str, str]:
    cmd = ["curl", "-s", "--noproxy", "*", "-m", str(timeout), "-A", UA]
    if follow:
        # CDN 常见 302 到真正的分片清单（西瓜 svip.xgplay19.com 实测 302），
        # ExoPlayer 会跟跳，探测也必须跟，否则把能播的源判成不能播。
        cmd += ["-L", "--max-redirs", "3"]
    if rng:
        cmd += ["-H", f"Range: {rng}"]
    if resolve:
        cmd += ["--resolve", resolve]
    cmd += ["-w", "\n@@%{http_code}", url]
    try:
        p = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout + 4)
        body, _, code = (p.stdout or "").rpartition("\n@@")
        return body, (code.strip() or "000")
    except Exception as exc:  # noqa: BLE001
        return "", f"ERR:{type(exc).__name__}"


def real_ip(host: str) -> str:
    for tpl in DOH:
        body, code = curl(tpl.format(h=host), timeout=8)
        if code != "200":
            continue
        try:
            data = json.loads(body)
        except Exception:  # noqa: BLE001
            continue
        for ans in data.get("Answer") or []:
            if ans.get("type") == 1:
                return str(ans.get("data", ""))
    return ""


def resolve_arg(api: str) -> str:
    parts = urlsplit(api)
    host = parts.hostname or ""
    port = parts.port or (443 if parts.scheme == "https" else 80)
    ip = real_ip(host)
    return f"{host}:{port}:{ip}" if ip else ""


def jget(api: str, resolve: str, query: str):
    body, code = curl(api + query, resolve)
    if code != "200":
        return None
    try:
        return json.loads(body)
    except Exception:  # noqa: BLE001
        return None


def extract_stream(url: str, resolve: str) -> tuple[bool, str, int]:
    """返回 (可播?, 形态, 首字节 ms)。播放页形态会回正文抠 vid。"""
    t0 = time.time()
    body, code = curl(url, resolve, timeout=10, rng="bytes=0-4095", follow=True)
    ms = int((time.time() - t0) * 1000)
    if code in ("200", "206") and "#EXTM3U" in body[:200]:
        return True, "m3u8", ms
    page, pcode = curl(url, resolve, timeout=10, follow=True)
    if pcode == "200":
        m = re.search(r"(https?://[^'\"\s]+\.m3u8[^'\"\s]*)", page)
        if m:
            real = m.group(1)
            t1 = time.time()
            b2, c2 = curl(real, resolve, timeout=10, rng="bytes=0-4095", follow=True)
            ms = int((time.time() - t1) * 1000)
            if c2 in ("200", "206") and "#EXTM3U" in b2[:200]:
                return True, "playpage->m3u8", ms
    return False, "-", ms


def probe_item(api: str, resolve: str, vid: str):
    det = jget(api, resolve, f"?ac=detail&ids={vid}")
    if not det or not det.get("list"):
        return None
    d = det["list"][0]
    play = d.get("vod_play_url") or ""
    roads = play.split(LINE_SEP)
    best = None
    for road in roads:
        eps = [p.split("$", 1) for p in road.split("#") if "$" in p]
        if not eps:
            continue
        url = eps[-1][1].strip()
        if not url.startswith("http"):
            continue
        ok, kind, ms = extract_stream(url, resolve)
        if ok:
            best = (len(eps), kind, ms)
            if url.lower().endswith(".m3u8"):
                break
    return best


def probe_source(name: str, api: str) -> list[dict]:
    resolve = resolve_arg(api)
    listing = jget(api, resolve, "?ac=list")
    if not listing:
        print(f"{name:14} 接口不可用")
        return []
    classes = listing.get("class") or []
    hits = [c for c in classes if any(k in (c.get("type_name") or "") for k in KEYS)]
    rows = []
    for c in hits:
        t = c.get("type_id")
        lst = jget(api, resolve, f"?ac=videolist&t={t}&pg=1&pagesize=6&sort=hits")
        if not lst:
            continue
        items = (lst.get("list") or [])[:6]
        with ThreadPoolExecutor(max_workers=6) as pool:
            res = [r for r in pool.map(lambda it: probe_item(api, resolve, it["vod_id"]), items) if r]
        ok = [r for r in res if r]
        eps = sorted({r[0] for r in ok})
        lat = sorted(r[2] for r in ok)
        kinds = sorted({r[1] for r in ok})
        rows.append({
            "source": name, "type_id": t, "type_name": c.get("type_name"),
            "total": lst.get("total"), "start_ok": f"{len(ok)}/{len(items)}",
            "episodes": eps, "kind": ",".join(kinds) or "-",
            "p50_ms": lat[len(lat) // 2] if lat else 0,
        })
        print(f"{name:14} t={t:<4}{(c.get('type_name') or ''):<8} total={str(lst.get('total')):<7} "
              f"起播 {len(ok)}/{len(items)} 分集数={eps} 形态={','.join(kinds) or '-':16} p50={rows[-1]['p50_ms']}ms",
              flush=True)
    return rows


def main() -> int:
    path = sys.argv[1] if len(sys.argv) > 1 else "candidates.txt"
    rows = []
    for raw in open(path, encoding="utf-8"):
        line = raw.rstrip("\n")
        if not line or line.startswith("#"):
            continue
        name, _, api = line.partition("\t")
        if not api:
            continue
        rows += probe_source(name.strip(), api.strip())
        time.sleep(0.5)
    out = "outputs/duanju_20261224/probe_duanju.json"
    try:
        with open(out, "w", encoding="utf-8") as handle:
            json.dump(rows, handle, ensure_ascii=False, indent=1)
    except OSError:
        pass
    good = [r for r in rows if int(str(r["start_ok"]).split("/")[0]) >= 4 and (r["total"] or 0) >= 500]
    print(f"\n合计 {len(rows)} 个短剧叶子分类，达标(起播>=4 且 total>=500) {len(good)}")
    for r in good:
        print(f"  {r['source']} t={r['type_id']} {r['type_name']} total={r['total']} 分集数={r['episodes']} 形态={r['kind']}")
    return 0


main()
