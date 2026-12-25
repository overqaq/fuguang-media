#!/usr/bin/env python3
"""洛雪音源脚本定向检测一轮（Mac 侧，服务器派发用）。

为什么在本地测不在海外 VPS 测：脚本上游基本都是国内 CDN/国内服务器，海外 VPS
直连测出来的延迟对中国用户没代表性（跟点播采集源同一个理由）。家里 Mac 是电信
出口，跟用户侧同构。

**检测员用的宿主跟手机端是同一套契约**（tools/sources/lx_probe/harness.mjs 对齐
music/lx/LxRuntime.kt）：resp.body 是解析好的 JSON、音质放 info.type、id 放
musicInfo.id。检测员说能过的，手机上应该也能过；过不了就是契约漂移，先修宿主。

每条脚本测四件事：
  1) 装不装得上（send(inited) 且 status=true）
  2) 声明了哪些平台（wy/tx/kw/kg/mg）
  3) 探针歌能不能给出整首直链（默认 3 首 × 声明的平台）
  4) 直链是不是真能下（Range GET，正文 ≥ 1MB 才算整首，防 30s 试听冒充）

健康度照 CoreConstants 的口径：0.5*命中率 + 0.3*延迟分 + 0.2*成功率。

用法:
  python3 tools/sources/probe_lx_sources.py                 # 测注册表里全部
  python3 tools/sources/probe_lx_sources.py --only doubao   # 只测一条
  python3 tools/sources/probe_lx_sources.py --node /path/to/node
输出: outputs/evidence/lx_probe/lx_probe.json（逐条实测）+ 控制台表格
"""
from __future__ import annotations

import argparse
import concurrent.futures
import datetime as dt
import hashlib
import json
import os
import re
import subprocess
import sys
import time
import urllib.request

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
REGISTRY = os.path.join(REPO_ROOT, "tools/sources/lx_probe/sources.json")
HARNESS = os.path.join(REPO_ROOT, "tools/sources/lx_probe/harness.mjs")
ASSET_DIR = os.path.join(REPO_ROOT, "app/src/main/assets/lx")
OUT_DIR = os.path.join(REPO_ROOT, "outputs/evidence/lx_probe")

# 探针歌：都是「网易无登录只给试听」的 VIP 曲，脚本给得出整首才算真本事。
PROBES = [
    {"title": "晴天", "artist": "周杰伦", "id": "186016"},
    {"title": "孤勇者", "artist": "陈奕迅", "id": "1813098722"},
    {"title": "葡萄成熟时", "artist": "陈奕迅", "id": "26570417"},
]
QUALITY = "320k"
# 整首下限（照 CoreConstants 的流探针口径：小于这个数当试听片段）。
MIN_FULL_BYTES = 1_000_000
NODE_CANDIDATES = [
    os.environ.get("NODE_BIN", ""),
    os.path.expanduser("~/.local/node22/bin/node"),
    "node",
]


def find_node(explicit: str) -> str:
    for cand in [explicit] + NODE_CANDIDATES:
        if not cand:
            continue
        if cand in ("node",) or os.path.sep in cand:
            probe = subprocess.run([cand, "--version"], capture_output=True, text=True)
            if probe.returncode == 0:
                return cand
    raise SystemExit("找不到 node（检测员宿主是 Node 跑的）")


def fetch_script(entry: dict) -> str | None:
    """本地内置脚本直接读文件，远程的下载。"""
    path = entry.get("path")
    if path:
        full = path if os.path.isabs(path) else os.path.join(REPO_ROOT, path)
        if os.path.isfile(full):
            with open(full, encoding="utf-8", errors="ignore") as handle:
                return handle.read()
    url = entry.get("url")
    if not url:
        return None
    try:
        req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0 lx-music"})
        with urllib.request.urlopen(req, timeout=25) as resp:
            return resp.read().decode("utf-8", errors="ignore")
    except Exception as error:  # noqa: BLE001 - 拉不下来就是这条候选没戏
        print(f"  下载失败 {url} {error}", file=sys.stderr)
        return None


def playable(url: str, timeout: int) -> tuple[bool, int]:
    """直链能不能真下、是不是整首。返回 (可播, 字节数)。"""
    try:
        req = urllib.request.Request(
            url,
            headers={"User-Agent": "Mozilla/5.0 (Linux; Android 10) lx-music", "Range": "bytes=0-65535"},
        )
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            head = resp.read(65536)
            total = resp.headers.get("Content-Range") or resp.headers.get("Content-Length") or ""
            digits = re.findall(r"\d+", total)
            size = int(digits[-1]) if digits else 0
            ok = resp.status in (200, 206) and len(head) > 1024
            return ok, size
    except Exception:  # noqa: BLE001
        return False, 0


def run_harness(node: str, script_path: str, platform: str, probe: dict, timeout: int) -> dict:
    cmd = [
        node, HARNESS, script_path, platform, QUALITY,
        probe["title"], probe["artist"], probe.get("id", ""),
    ]
    try:
        proc = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        return {"ok": 0, "err": "harness 超时", "ms": timeout * 1000}
    # 脚本自己会 console.log 一堆，结果固定在最后一行。
    for line in reversed((proc.stdout or "").strip().splitlines()):
        line = line.strip()
        if line.startswith("{") and line.endswith("}"):
            try:
                return json.loads(line)
            except json.JSONDecodeError:
                continue
    return {"ok": 0, "err": (proc.stderr or proc.stdout or "无输出").strip()[-160:]}


def probe_script(node: str, entry: dict, timeout: int) -> dict:
    name = entry.get("name") or entry.get("id") or "unknown"
    text = fetch_script(entry)
    if text is None:
        return {"name": name, "id": entry.get("id", ""), "path": entry.get("path", ""),
                "url": entry.get("url", ""), "init": 0, "health": 0.0,
                "reason": "取不到脚本正文"}
    tmp = os.path.join(OUT_DIR, f"_{name}.js")
    with open(tmp, "w", encoding="utf-8") as handle:
        handle.write(text)
    started = time.time()
    first = run_harness(node, tmp, "wy", PROBES[0], timeout)
    platforms = first.get("platforms") or []
    if not first.get("init"):
        return {"name": name, "id": entry.get("id", ""), "path": entry.get("path", ""),
                "url": entry.get("url", ""), "init": 0, "health": 0.0,
                "reason": first.get("err", "装载失败"), "ms": int((time.time() - started) * 1000)}
    targets = [p for p in platforms if p in ("wy", "tx", "kw", "kg", "mg")] or ["wy"]
    hits = 0
    attempts = 0
    latencies = []
    urls = []
    for platform in targets:
        for probe in PROBES:
            attempts += 1
            result = first if (platform == "wy" and probe is PROBES[0]) else run_harness(
                node, tmp, platform, probe, timeout)
            latencies.append(int(result.get("ms") or 0))
            url = result.get("url") or ""
            if not result.get("ok") or not url:
                continue
            ok, size = playable(url, timeout)
            if ok and size >= MIN_FULL_BYTES:
                hits += 1
                urls.append(url[:120])
            elif ok:
                latencies[-1] = latencies[-1]
                urls.append(f"疑似试听({size}B) {url[:80]}")
    hit_rate = hits / attempts if attempts else 0.0
    avg_ms = sum(latencies) / len(latencies) if latencies else 0
    latency_score = max(0.0, 1.0 - avg_ms / 15000.0)
    health = round(0.5 * hit_rate + 0.3 * latency_score + 0.2 * (1.0 if hits else 0.0), 4)
    return {
        "name": name,
        "id": entry.get("id", ""),
        "path": entry.get("path", ""),
        "url": entry.get("url", ""),
        "sha256": hashlib.sha256(text.encode()).hexdigest(),
        "version": entry.get("version", ""),
        "init": 1,
        "platforms": platforms,
        "attempts": attempts,
        "hits": hits,
        "hit_rate": round(hit_rate, 3),
        "avg_ms": int(avg_ms),
        "health": health,
        "sample_urls": urls[:3],
        "ms": int((time.time() - started) * 1000),
    }


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--only", default="", help="只测名字里含这个串的脚本")
    parser.add_argument("--node", default="", help="node 可执行文件路径")
    parser.add_argument("--timeout", type=int, default=40)
    parser.add_argument("--workers", type=int, default=3)
    args = parser.parse_args()

    with open(REGISTRY, encoding="utf-8") as handle:
        registry = json.load(handle)
    if args.only:
        registry = [e for e in registry if args.only in (e.get("name", "") + e.get("id", ""))]
    os.makedirs(OUT_DIR, exist_ok=True)
    node = find_node(args.node)
    print(f"检测员启动：{len(registry)} 条候选，node={node}")

    results = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
        futures = {pool.submit(probe_script, node, entry, args.timeout): entry for entry in registry}
        for future in concurrent.futures.as_completed(futures):
            row = future.result()
            results.append(row)
            print(
                f"  {row['name'][:22]:24s} init={row.get('init')} 命中={row.get('hits', 0)}/{row.get('attempts', 0)} "
                f"健康度={row.get('health')} {row.get('reason', '')}"
            )
    results.sort(key=lambda row: -(row.get("health") or 0))
    doc = {
        "probed_at": int(time.time()),
        "probed_at_iso": dt.datetime.now().isoformat(timespec="seconds"),
        "quality": QUALITY,
        "min_full_bytes": MIN_FULL_BYTES,
        "results": results,
    }
    out = os.path.join(OUT_DIR, "lx_probe.json")
    with open(out, "w", encoding="utf-8") as handle:
        json.dump(doc, handle, ensure_ascii=False, indent=2)
    passed = [r for r in results if (r.get("health") or 0) > 0]
    print(f"LX_PROBE_ROUND scripts={len(results)} 可用={len(passed)} 输出={out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
