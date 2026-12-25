#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
epg_fetch.py — 节目单（EPG）自建抓取器
抓取方式：国内直连 tv.cctv.com 官方接口 getChannelProgram（与 CCTV 节目单页同源）。
语义：
  - 成功且非空 -> 写入产物
  - 成功且空   -> 写空产物（空≠错，页面本身可能无排期）
  - 失败       -> 重试 1 次（共 2 次尝试）；仍失败则沿用上一份产物并标 stale（禁静默假数据：不造新数据）
产物：
  epg/data/exchange/<epg_channel_id>.json  （逐台，逐日）
  epg/data/exchange/index.json             （清单+状态，供 App 与 VPS 校验）
时区：全部以 Asia/Shanghai 语义处理；HTTP Last-Modified 为 GMT，解析时显式标注，不与本地时刻混减。
"""
import json
import os
import sys
import time
import hashlib
import urllib.request
import urllib.error
from datetime import datetime, timezone, timedelta
from email.utils import parsedate_to_datetime

TZ = timezone(timedelta(hours=8))  # Asia/Shanghai（无夏令时）
API = "https://api.cntv.cn/epg/epginfo?service=cctvjs&c={c}&d={d}&format=json"
UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleTV/16.1 EPGFetch/1.0"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT_DIR = os.path.join(ROOT, "epg", "data", "exchange")
STATE_DIR = os.path.join(ROOT, "epg", "state")
FAILS_FILE = os.path.join(STATE_DIR, "fails.json")
MAX_FAILS = 2          # 单台连败 2 次 -> 标 no_schedule（该台无节目单），不追
HTTP_TIMEOUT = 20
RETRIES = 2            # 每轮每台最多尝试次数（含首次）


def now_local():
    return datetime.now(TZ)


def load_channels():
    with open(os.path.join(ROOT, "epg", "channels.json"), encoding="utf-8") as f:
        cfg = json.load(f)
    return cfg["channels"], cfg.get("comment", "")


def load_fails():
    try:
        with open(FAILS_FILE, encoding="utf-8") as f:
            return json.load(f)
    except Exception:
        return {}


def save_fails(d):
    os.makedirs(STATE_DIR, exist_ok=True)
    with open(FAILS_FILE, "w", encoding="utf-8") as f:
        json.dump(d, f, ensure_ascii=False, indent=1)


def fetch(url):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=HTTP_TIMEOUT) as resp:
        body = resp.read()
        lm = resp.headers.get("Last-Modified")
        lm_local = None
        if lm:
            # Last-Modified 是 GMT：显式转换，禁止与本地时刻混减
            try:
                lm_local = parsedate_to_datetime(lm).astimezone(TZ).isoformat()
            except Exception:
                lm_local = "GMT:" + lm
        return body, lm_local


def parse_events(raw, channel_name, date_str):
    data = json.loads(raw.decode("utf-8", errors="replace"))
    node = next(iter(data.values()), {}) if isinstance(data, dict) else {}
    day0 = datetime.strptime(date_str, "%Y-%m-%d").replace(tzinfo=TZ)
    out = []
    for ev in node.get("program", []):
        title = (ev.get("t") or "").strip()
        st, et = ev.get("st"), ev.get("et")
        if not title or not isinstance(st, (int, float)):
            continue
        start = datetime.fromtimestamp(st, TZ)
        stop = datetime.fromtimestamp(et, TZ) if isinstance(et, (int, float)) else None
        out.append({
            "start": start.isoformat(),
            "stop": stop.isoformat() if stop else None,
            "title": title,
            "channel": channel_name,
        })
    # 只保留落在目标日期（Asia/Shanghai）内的节目，跨日节目归属其开始日
    out = [e for e in out
           if datetime.fromisoformat(e["start"]).date() == day0.date()]
    out.sort(key=lambda e: e["start"])
    return out


def atomic_write(path, obj):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(obj, f, ensure_ascii=False, separators=(",", ":"))
    os.replace(tmp, path)


def main():
    dates = sys.argv[1:] or [now_local().strftime("%Y-%m-%d")]
    channels, _ = load_channels()
    fails = load_fails()
    os.makedirs(OUT_DIR, exist_ok=True)
    index_entries = {}
    stats = {"ok": 0, "empty": 0, "stale": 0, "no_schedule": 0}
    t0 = time.time()

    for ch in channels:
        cid, name, cname = ch["epg_channel_id"], ch["name"], ch.get("cname", ch["name"])
        safe = cid.replace("/", "_")
        if fails.get(cid, 0) >= MAX_FAILS:
            stats["no_schedule"] += 1
            index_entries[cid] = {"name": name, "status": "no_schedule",
                                  "consecutive_fails": fails[cid]}
            continue
        entry = {"name": name, "days": {}}
        all_ok = True
        any_data = False
        for d in dates:
            url = API.format(c=cname, d=d.replace("-", ""))
            body = None
            err = None
            for attempt in range(RETRIES):
                try:
                    body, lm = fetch(url)
                    break
                except Exception as e:
                    err = f"{type(e).__name__}: {e}"
                    time.sleep(1.5)
            path_day = os.path.join(OUT_DIR, f"{safe}.{d}.json")
            if body is not None:
                try:
                    events = parse_events(body, name, d)
                except Exception as e:
                    events, err = None, f"parse {type(e).__name__}: {e}"
                if events is not None:
                    fails[cid] = 0
                    doc = {"epg_channel_id": cid, "name": name, "date": d,
                           "source": "api.cntv.cn getChannelProgram",
                           "fetched_at": now_local().isoformat(),
                           "count": len(events), "events": events}
                    atomic_write(path_day, doc)
                    entry["days"][d] = {"status": "ok" if events else "empty",
                                        "count": len(events)}
                    any_data = any_data or bool(events)
                    if events:
                        stats["ok"] += 1
                    else:
                        stats["empty"] += 1
                    continue
            # 本轮该日失败：沿用上一份（stale），不造假数据
            all_ok = False
            prev = path_day
            entry["days"][d] = {"status": "stale", "error": err}
            stats["stale"] += 1
        if all_ok:
            entry["status"] = "ok" if any_data else "empty"
        else:
            fails[cid] = fails.get(cid, 0) + 1
            if fails[cid] >= MAX_FAILS:
                entry["status"] = "no_schedule"
                stats["no_schedule"] += 1
            else:
                entry["status"] = "stale"
        entry["consecutive_fails"] = fails.get(cid, 0)
        index_entries[cid] = entry

    index = {
        "generated_at": now_local().isoformat(),
        "dates": dates,
        "tz": "Asia/Shanghai",
        "source": "api.cntv.cn getChannelProgram (domestic direct)",
        "channel_count": len(channels),
        "stats": stats,
        "elapsed_sec": round(time.time() - t0, 1),
        "channels": index_entries,
    }
    atomic_write(os.path.join(OUT_DIR, "index.json"), index)
    save_fails(fails)
    print(json.dumps({"dates": dates, "stats": stats,
                      "elapsed_sec": index["elapsed_sec"]}, ensure_ascii=False))
    # 全部失败视为整体失败（launchd 可感知）
    if stats["ok"] == 0 and stats["empty"] == 0 and stats["stale"] > 0:
        sys.exit(2)


if __name__ == "__main__":
    main()
