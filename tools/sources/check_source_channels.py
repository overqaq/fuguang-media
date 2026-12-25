#!/usr/bin/env python3
"""收源渠道巡检：逐渠道拉取 → 解析条数 → 与现有池查重算净新增 → 出健康表。

渠道清单正本在 `server/source_intake/config/sources.json`。本脚本干两件事：

1. **巡检已登记渠道**（默认）：逐渠道实测存活、条数、净新增、上游更新时间，
   和上一轮对比；**连续 `--stale-after` 轮拉不通的渠道自动标 `stale`**，
   标了的渠道收源时会被跳过（`pipeline` 读同一个状态文件），不用手工删配置。
2. **探候选**（`--probe-list`）：给一份 url 清单（一行一个），走同一套判定，
   用来决定「这条渠道值不值得登记」，不写状态文件。

判活口径（都是踩过的坑，别偷懒）：
  - **HTTP 200 先核 body**（雷722）：正文里必须有 `#EXTM3U`/`#EXTINF`/`#genre#`/`名称,url`，
    `{"error":"..."}` 这种 200 空壳判死。
  - **大清单先 Range 探大小**（老板 04:26 条款）：> `--max-mb`（默认 50）先记 `too_big` 不整份拉。
  - **直连不挂代理**（雷727）：探测走的环境把 HTTP(S)_PROXY 摘掉，代理出口会把好渠道判成慢渠道。
  - **连接类错误重试**（雷732）：一次拉不通不判死，重试 `--retries` 次。
  - **净新增才算价值**（老板 04:26 条款）：同一条流地址换份清单不算新，跟现有池比集合差。

用法:
  python3 tools/sources/check_source_channels.py                        # 巡检已登记渠道
  python3 tools/sources/check_source_channels.py --probe-list /tmp/cand.txt
  python3 tools/sources/check_source_channels.py --only vbskycn,guovin --workers 6
产物:
  outputs/evidence/source_channels/latest.json   机器读（盯工读这份）
  outputs/evidence/source_channels/latest.md     人读健康表
  server/source_intake/out/state/channel_health.json  跨轮状态（连续死计数）
退出码: 0=全部存活 1=有渠道死了 2=配置/状态读不出来
"""
from __future__ import annotations

import argparse
import concurrent.futures as cf
import json
import os
import re
import subprocess
import sys
import tempfile
import time
from datetime import datetime, timezone
from typing import Dict, List, Optional, Tuple
from urllib.parse import urlparse

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
if REPO_ROOT not in sys.path:
    sys.path.insert(0, REPO_ROOT)

from server.source_intake.parse import count_entries, extract_update_time, parse_any  # noqa: E402

CONFIG_PATH = "server/source_intake/config/sources.json"
STATE_PATH = "server/source_intake/out/state/channel_health.json"
OUT_DIR = "outputs/evidence/source_channels"
UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
# 200 但正文是错误壳的特征（雷722 家族）
ERROR_BODY_RE = re.compile(r'"error"\s*:|^\s*<(html|head|!doctype)|^\s*(抱歉|错误|Not Found)',
                           re.I | re.M)
URL_RE = re.compile(r"(?:https?|rtmp|rtsp|rtp|udp)://\S+")


def utcnow() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def url_key(url: str) -> str:
    """流地址归一化做查重键：去协议大小写、去末尾斜杠、去 fragment。"""
    parsed = urlparse(url.strip())
    netloc = parsed.netloc.lower()
    path = parsed.path.rstrip("/")
    return f"{netloc}{path}?{parsed.query}" if parsed.query else f"{netloc}{path}"


def pool_url_keys(repo_root: str, extra_files: List[str]) -> set:
    """现有池的流地址集合（基线清单 + 上轮产出 + 额外文件）。"""
    keys = set()
    files = list(extra_files)
    if not files:
        candidates = ["app/src/main/assets/iptv/cn_prefiltered.m3u",
                      "server/source_intake/out/sources.m3u"]
        files = [os.path.join(repo_root, c) for c in candidates]
    for path in files:
        if not os.path.exists(path):
            continue
        try:
            with open(path, encoding="utf-8", errors="replace") as fh:
                text = fh.read()
        except OSError:
            continue
        for entry in parse_any(text, "pool"):
            keys.add(url_key(entry.url))
        for match in URL_RE.finditer(text):
            keys.add(url_key(match.group(0)))
    return keys


def _curl(url: str, out_path: str, timeout: int, range_header: Optional[str] = None) -> Tuple[int, str, str]:
    """直连 curl（摘掉代理环境变量），返回 (http_code, 正文或空, 错误串)。"""
    env = dict(os.environ)
    for key in ("HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "http_proxy", "https_proxy", "all_proxy"):
        env.pop(key, None)
    cmd = ["curl", "-sS", "-L", "-m", str(timeout), "--noproxy", "*",
           "-A", UA, "-D", out_path + ".hdr", "-o", out_path]
    if range_header:
        cmd += ["-H", f"Range: {range_header}"]
    cmd.append(url)
    try:
        proc = subprocess.run(cmd, capture_output=True, text=True, env=env, timeout=timeout + 15)
    except subprocess.TimeoutExpired:
        return 0, "", "curl timeout"
    except OSError as exc:
        return 0, "", f"curl missing: {exc}"
    code = 0
    hdr = ""
    if os.path.exists(out_path + ".hdr"):
        with open(out_path + ".hdr", encoding="utf-8", errors="replace") as fh:
            hdr = fh.read()
        for line in hdr.splitlines():
            match = re.match(r"HTTP/[\d.]+\s+(\d{3})", line, re.I)
            if match:
                code = int(match.group(1))
    body = ""
    if os.path.exists(out_path):
        with open(out_path, encoding="utf-8", errors="replace") as fh:
            body = fh.read()
    if code == 0:
        return 0, "", (proc.stderr or "no response")[:160]
    return code, body, ""


def probe_channel(url: str, timeout: int, retries: int, max_bytes: int,
                  pool: Optional[set] = None) -> Dict[str, object]:
    """单渠道实测：Range 探大小 -> 整份拉 -> 核 body -> 解析条数 -> 算净新增。"""
    workdir = tempfile.mkdtemp(prefix="chanprobe_")
    range_path = os.path.join(workdir, "range")
    body_path = os.path.join(workdir, "body")
    result: Dict[str, object] = {"url": url, "alive": False, "http": 0, "bytes": 0,
                                 "entries": 0, "net_new": 0, "new_channels": 0,
                                 "format": "unknown", "upstream_updated": "", "reason": ""}
    # 1) Range 探大小（大清单不整份拉）
    code, body, err = _curl(url, range_path, timeout, "0-262143")
    total = None
    if code in (200, 206):
        hdr_path = range_path + ".hdr"
        if os.path.exists(hdr_path):
            with open(hdr_path, encoding="utf-8", errors="replace") as fh:
                for line in fh:
                    match = re.search(r"content-range:\s*\d+-\d+/(\d+)", line, re.I)
                    if match:
                        total = int(match.group(1))
    if total is not None and total > max_bytes:
        result["reason"] = f"too_big:{total // (1024 * 1024)}MB>{max_bytes // (1024 * 1024)}MB"
        result["bytes"] = total
        return result
    # 2) 整份拉（连接类错误重试，雷732）
    text = ""
    for attempt in range(max(1, retries)):
        code, body, err = _curl(url, body_path, timeout)
        result["http"] = code
        if code and body:
            text = body
            break
        time.sleep(2)
    if not text:
        result["reason"] = f"fetch_failed:http={code}:{err}"[:180]
        return result
    result["bytes"] = len(text.encode("utf-8", "replace"))
    # 3) 核 body（200 不等于可用，雷722）
    head = text[:4096]
    if ERROR_BODY_RE.search(head) and "#EXTINF" not in text and "#genre#" not in text:
        result["reason"] = f"error_body:http={code}:{head[:80].strip()}"[:180]
        return result
    fmt = "m3u" if "#EXTINF" in text or "#EXTM3U" in text else (
        "tvbox" if ("#genre#" in text or re.search(r"^[^,\n]+,(?:https?|rtmp|rtsp)://", text, re.M)) else "unknown")
    result["format"] = fmt
    if fmt == "unknown":
        if text.lstrip().startswith(("{", "[")):
            result["format"] = "api"
            result["reason"] = "api_json:解析器不认（要单独写取源逻辑）"
        else:
            result["reason"] = f"unparsable:http={code}:fmt=unknown"
        return result
    entries = count_entries(text)
    result["entries"] = entries
    result["upstream_updated"] = extract_update_time(text)
    if entries == 0:
        result["reason"] = f"empty_parse:http={code}:fmt={fmt}"
        return result
    result["alive"] = True
    if pool is not None:
        urls = {url_key(e.url) for e in parse_any(text, "probe")}
        result["net_new"] = len(urls - pool)
        names = {(e.group or "").strip() for e in parse_any(text, "probe") if (e.group or "").strip()}
        result["new_channels"] = len(names)
    return result


def load_state(path: str) -> Dict[str, Dict[str, object]]:
    if not os.path.exists(path):
        return {}
    try:
        with open(path, encoding="utf-8") as fh:
            return json.load(fh) or {}
    except (OSError, ValueError):
        return {}


def save_state(path: str, state: Dict[str, Dict[str, object]]) -> None:
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as fh:
        json.dump(state, fh, ensure_ascii=False, indent=1, sort_keys=True)


def load_channels(repo_root: str) -> List[Dict[str, object]]:
    path = os.path.join(repo_root, CONFIG_PATH)
    with open(path, encoding="utf-8") as fh:
        cfg = json.load(fh)
    out = []
    baseline = cfg.get("baseline") or {}
    if baseline.get("enabled", True):
        out.append({"id": "baseline", "name": baseline.get("name", "现网内置清单"),
                    "format": "m3u", "local_path": baseline.get("path", ""), "urls": []})
    manual = cfg.get("manual_dir")
    if manual:
        out.append({"id": "manual", "name": "主人手投目录", "format": "m3u",
                    "local_path": manual, "urls": []})
    for src in cfg.get("sources", []):
        if not src.get("enabled", True):
            continue
        out.append({"id": src["id"], "name": src.get("name", src["id"]),
                    "format": src.get("format", "m3u"),
                    "urls": [src.get("url", "")] + list(src.get("fallbacks") or [])})
    return out


def check_local(entry: Dict[str, object], repo_root: str, pool: set) -> Dict[str, object]:
    path = os.path.join(repo_root, str(entry.get("local_path") or ""))
    result: Dict[str, object] = {"url": entry.get("local_path", ""), "alive": False, "http": 0,
                                 "bytes": 0, "entries": 0, "net_new": 0, "new_channels": 0,
                                 "format": entry.get("format", "m3u"), "upstream_updated": "",
                                 "reason": ""}
    if entry["id"] == "manual":
        files = []
        for root, _dirs, names in os.walk(path):
            files += [os.path.join(root, n) for n in names if n.endswith((".m3u", ".txt"))]
        text = ""
        for f in files:
            with open(f, encoding="utf-8", errors="replace") as fh:
                text += fh.read() + "\n"
        result["entries"] = count_entries(text) if text else 0
        result["alive"] = result["entries"] > 0
        result["bytes"] = len(text.encode("utf-8", "replace"))
        if not result["alive"]:
            result["reason"] = "manual_dir_empty"
        return result
    if not os.path.exists(path):
        result["reason"] = f"missing_file:{path}"
        return result
    with open(path, encoding="utf-8", errors="replace") as fh:
        text = fh.read()
    entries = count_entries(text)
    urls = {url_key(e.url) for e in parse_any(text, "pool")}
    result.update({"alive": entries > 0, "entries": entries,
                   "bytes": len(text.encode("utf-8", "replace")),
                   "net_new": len(urls - pool) if pool else 0})
    if not result["alive"]:
        result["reason"] = "empty_file"
    return result


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--repo-root", default=REPO_ROOT)
    ap.add_argument("--probe-list", default="", help="候选 url 清单（一行一个），只探不登记")
    ap.add_argument("--only", default="", help="只巡检这些渠道 id，逗号分隔")
    ap.add_argument("--workers", type=int, default=6)
    ap.add_argument("--timeout", type=int, default=25)
    ap.add_argument("--retries", type=int, default=3)
    ap.add_argument("--max-mb", type=int, default=50)
    ap.add_argument("--stale-after", type=int, default=3, help="连续死多少轮标 stale")
    ap.add_argument("--out-dir", default=OUT_DIR)
    ap.add_argument("--state", default=STATE_PATH)
    ap.add_argument("--pool-file", action="append", default=[],
                    help="查重基准文件（默认基线清单 + 上轮产出）")
    args = ap.parse_args()

    repo_root = args.repo_root
    pool = pool_url_keys(repo_root, [os.path.abspath(p) for p in args.pool_file])
    max_bytes = args.max_mb * 1024 * 1024

    if args.probe_list:
        with open(args.probe_list, encoding="utf-8") as fh:
            urls = [ln.strip() for ln in fh if ln.strip() and not ln.startswith("#")]
        channels = [{"id": f"probe{i:02d}", "name": u[:60], "urls": [u], "format": "?"}
                    for i, u in enumerate(urls)]
        state: Dict[str, Dict[str, object]] = {}
        write_state = False
    else:
        channels = load_channels(repo_root)
        if args.only:
            wanted = {t.strip() for t in args.only.split(",") if t.strip()}
            channels = [c for c in channels if c["id"] in wanted]
        state = load_state(os.path.join(repo_root, args.state))
        write_state = True

    def work(channel: Dict[str, object]) -> Dict[str, object]:
        row: Dict[str, object] = {"id": channel["id"], "name": channel["name"],
                                  "type": channel.get("format", "m3u")}
        if channel.get("local_path"):
            row.update(check_local(channel, repo_root, pool))
            return row
        last_err = ""
        for url in channel["urls"]:
            probed = probe_channel(url, args.timeout, args.retries, max_bytes, pool)
            probed["url"] = url
            if probed["alive"]:
                row.update(probed)
                return row
            last_err = str(probed.get("reason") or last_err)
        row.update({"alive": False, "url": channel["urls"][0] if channel["urls"] else "",
                    "http": 0, "bytes": 0, "entries": 0, "net_new": 0,
                    "format": channel.get("format", "m3u"), "upstream_updated": "",
                    "reason": last_err or "all_urls_failed"})
        return row

    with cf.ThreadPoolExecutor(max_workers=max(1, args.workers)) as pool_exec:
        rows = list(pool_exec.map(work, channels))

    now = utcnow()
    for row in rows:
        prev = state.get(str(row["id"]), {}) if write_state else {}
        streak = 0 if row["alive"] else int(prev.get("dead_streak", 0)) + 1
        row["dead_streak"] = streak
        row["stale"] = bool(streak >= args.stale_after)
        row["last_alive"] = now if row["alive"] else str(prev.get("last_alive") or "")
        row["prev_entries"] = int(prev.get("entries") or 0)
        row["delta_entries"] = int(row["entries"]) - int(prev.get("entries") or 0) \
            if row["alive"] and prev.get("entries") else 0
        if write_state:
            state[str(row["id"])] = {"entries": row["entries"], "alive": row["alive"],
                                     "dead_streak": streak, "last_alive": row["last_alive"],
                                     "url": row["url"], "checked_at": now}

    rows.sort(key=lambda r: (not r["alive"], -int(r["net_new"] or 0)))
    live = [r for r in rows if r["alive"]]
    dead = [r for r in rows if not r["alive"]]
    total_net_new = sum(int(r["net_new"] or 0) for r in live)

    os.makedirs(os.path.join(repo_root, args.out_dir), exist_ok=True)
    payload = {"checked_at": now, "pool_urls": len(pool), "channels": len(rows),
               "live": len(live), "dead": len(dead), "net_new_total": total_net_new,
               "rows": rows}
    with open(os.path.join(repo_root, args.out_dir, "latest.json"), "w", encoding="utf-8") as fh:
        json.dump(payload, fh, ensure_ascii=False, indent=1)

    lines = [f"# 收源渠道健康表 · {now}", "",
             f"渠道 {len(rows)} 路：存活 **{len(live)}**、死 **{len(dead)}**；"
             f"净新增流地址合计 **{total_net_new}**（查重基准 = 现有池 {len(pool)} 个流地址）", "",
             "| 渠道 | 类型 | 存活 | 条数 | Δ | 净新增 | 独台分组 | 大小 | 上游更新 | 连续死 | 说明 |",
             "| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |"]
    for r in rows:
        size = f"{int(r['bytes']) // 1024}KB"
        lines.append("| {} | {} | {} | {} | {} | {} | {} | {} | {} | {} | {} |".format(
            r["name"][:34], r.get("type", ""), "✅" if r["alive"] else "❌",
            r["entries"], (f"{r['delta_entries']:+d}" if r.get("delta_entries") else "—"),
            r["net_new"], r.get("new_channels", ""), size, r.get("upstream_updated") or "—",
            r["dead_streak"], str(r.get("reason") or "")[:60]))
    with open(os.path.join(repo_root, args.out_dir, "latest.md"), "w", encoding="utf-8") as fh:
        fh.write("\n".join(lines) + "\n")
    if write_state:
        save_state(os.path.join(repo_root, args.state), state)

    print(f"CHANNELS checked={len(rows)} live={len(live)} dead={len(dead)} "
          f"net_new={total_net_new} pool_urls={len(pool)}")
    for r in rows:
        flag = "STALE" if r.get("stale") else ("OK   " if r["alive"] else "DEAD")
        print(f"[{flag}] {r['id']:<16} {str(r.get('type','')):<6} entries={r['entries']:<6} "
              f"net_new={r['net_new']:<6} {str(r.get('reason') or '')[:58]:<60} {str(r['url'])[:52]}")
    print(f"CHANNEL_REPORT -> {os.path.join(args.out_dir, 'latest.md')}")
    return 0 if not dead else 1


if __name__ == "__main__":
    sys.exit(main())
