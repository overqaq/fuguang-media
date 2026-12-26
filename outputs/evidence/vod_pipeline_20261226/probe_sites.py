#!/usr/bin/env python3
"""网站打包成源·一期：候选影视站国内直连实测（Mac 本机，禁 VPS）。

口径（老板 12-26 拍板）：
  * 选站以「国内直连可用 + 速度快」为主，所有实测必须在这台 Mac 上跑，`--noproxy '*'`；
    **不许用美国 VPS 测站**（VPS 快不代表国内快，VPS 只负责存和发）。
  * 本机开着 TUN 时系统 DNS 被劫成 fake-ip（198.18.x.x，雷700），`--noproxy` 挡不住 TUN，
    所以照 tools/vod/probe_cms_sources.py 的老打法：DoH 拿真 IP + `curl --resolve` 直连。

每个站测六件事（前三件就是客户端要的搜索/详情/播放三接口）：
  0) 分类表 `?ac=list`            → type_id/type_name + 全站 total
  1) 分类实测 `?ac=list&t=<id>`   → 逐个分类试，**一级分类可能是空壳**（非凡 t=1 total=0、t=6 有 4640）
  2) 搜索 `?ac=videolist&wd=狂飙` → 命中数（搜索可解析）
  3) 详情 `?ac=videolist&t=<有货的分类>` → vod_play_url 播放直链 + 内容样本（防里番站混进来）
  4) 播放直链：DoH+`--resolve` 拉 m3u8 数分片，再拉第一个分片算国内 KB/s
  5) `ffprobe` 解流（走本机协议栈，证明真能解出音视频轨）

用法: python3 outputs/evidence/vod_pipeline_20261226/probe_sites.py --candidates 文件 [--workers 5]
输出: DIR/site_probe.json + 控制台按国内播放速度排序的表
"""
from __future__ import annotations

import argparse
import concurrent.futures
import datetime as dt
import json
import os
import re
import subprocess
import sys
import time
from urllib.parse import quote, urljoin, urlsplit

DOH = ["https://dns.alidns.com/resolve?name={h}&type=A", "https://doh.pub/dns-query?name={h}&type=A"]
UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Fuguang-SiteProbe/1.0"
MOVIE_KEYS = ("电影", "动作片", "喜剧片", "科幻片", "恐怖片", "剧情片", "movie", "film")
TV_KEYS = ("电视剧", "连续剧", "国产剧", "美剧", "韩剧", "tv", "series")
ANIME_KEYS = ("动漫", "动画片", "动漫片", "综艺", "anime", "cartoon")
SHORT_KEYS = ("短剧", "新短剧", "短视频", "短电影", "shortdrama", "duanju")
# 内容体检：命中这些词说明是里番/成人站，不能当影视源
ADULT_RE = re.compile(
    r"里番|理番|无码|有码|国产传媒|麻豆|果冻传媒|人妻|巨乳|背德|淫|伦电|做爱|AV女优|三级|伦理片|限制级|"
    r"FINALFUCK|夜勤病栋|THE ?ANIMATION|奴隶船", re.I,
)
# 番号（ACJDP-0050）是成人站强特征
FANHAO_RE = re.compile(r"[A-Za-z]{2,8}[-请]\d{3,5}")
ADULT_TYPE_RE = re.compile(r"里番|理番|无码|有码|国模|亚洲传媒|麻豆|果冻|swag|国产传媒|三级|伦理|福利|情色|成人")


def curl(url: str, resolve: str = "", timeout: int = 10, extra: list[str] | None = None) -> tuple[str, str, float, float, int]:
    """返回 (body, http_code, ttfb_ms, total_ms, bytes)，全程 --noproxy '*'。"""
    cmd = ["curl", "-s", "--noproxy", "*", "-m", str(timeout), "-A", UA]
    if resolve:
        cmd += ["--resolve", resolve]
    if extra:
        cmd += extra
    cmd += ["-w", "\n@@%{http_code} %{time_starttransfer} %{time_total} %{size_download}", url]
    try:
        proc = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout + 5)
    except Exception:  # noqa: BLE001 - 探测脚本，任何异常都当没拿到
        return "", "000", 0.0, 0.0, 0
    body = proc.stdout or ""
    head, _, tail = body.rpartition("\n@@")
    parts = (tail or "").split()
    if len(parts) < 4:
        return body, "000", 0.0, 0.0, 0
    try:
        return head, parts[0], float(parts[1]) * 1000, float(parts[2]) * 1000, int(float(parts[3]))
    except ValueError:
        return head, "000", 0.0, 0.0, 0


def resolve_all(url: str, limit: int = 3) -> list[str]:
    """DoH 真 IP 列表（GSLB 站一个域名多个 IP，第一个可能是死节点，雷734 家族）。"""
    part = urlsplit(url)
    host = part.hostname
    if not host:
        return []
    port = part.port or (443 if part.scheme == "https" else 80)
    for tpl in DOH:
        body, code, *_ = curl(tpl.format(h=host), timeout=6)
        if code != "200":
            continue
        try:
            data = json.loads(body)
        except Exception:  # noqa: BLE001
            continue
        ips = [str(a.get("data", "")) for a in (data.get("Answer") or [])
               if re.fullmatch(r"\d+(\.\d+){3}", str(a.get("data", "")))]
        if ips:
            return [f"{host}:{port}:{ip}" for ip in ips[:limit]]
    return []


def resolve_for(url: str) -> str | None:
    got = resolve_all(url, limit=1)
    return got[0] if got else None


def real_ip(host: str) -> str | None:
    res = resolve_for(f"http://{host}/")
    return res.rsplit(":", 1)[-1] if res else None


def jget(url: str, res: str, timeout: int) -> tuple[dict | None, str, float]:
    body, code, ms, *_ = curl(url, res, timeout)
    try:
        return json.loads(body), code, ms
    except Exception:  # noqa: BLE001
        return None, code, ms


def fetch_seg(url: str, resolves: list[str], timeout: int, referers: list[str | None]) -> tuple[str, float, int]:
    """拉一个分片：多个真 IP × Referer 都试一遍（GSLB 死节点 / 强制 Referer 两类坑）。"""
    cands = [(r, ref) for r in (resolves or [""]) for ref in referers]
    for res, ref in cands:
        extra = ["-e", ref] if ref else None
        _, code, _, ms, size = curl(url, res, timeout, extra)
        if code.startswith("2") and size:
            tag = ("ok" if ref is None else f"referer:{ref}") + ("" if res else "+norealdns")
            return tag, ms, size
    return "fail", 0.0, 0


def play_links(item: dict) -> list[str]:
    """maccms `vod_play_url` 正确拆法：`#` 分集，每集内 `$` 分字段（集名$主链$备用链…）。

    只取每集第一个 http 字段——但很多站第一个字段是无后缀伪链（404），
    真 m3u8 在后面的字段，所以把每集所有 http 字段都带回去，由调用方逐个试。
    """
    out = []
    for part in str(item.get("vod_play_url") or "").split("#"):
        for token in part.split("$"):
            u = token.strip()
            if u.startswith("http") and u not in out:
                out.append(u)
    return out


def probe_play(url: str, timeout: int, referer: str = "") -> dict:
    """播放直链国内实测：DoH+resolve 拉 m3u8 数分片 + 拉一个分片算 KB/s，再 ffprobe 解流。"""
    out = {"play_ms": None, "segments": 0, "play_kbps": None, "ffprobe": None,
           "play_note": "", "needs_referer": False, "seg_how": ""}
    resolves = resolve_all(url)
    if not resolves:
        out["play_note"] = "播放域名 DoH 拿不到 IP"
        return out
    body = code = ""
    ttfb = total_ms = size = 0
    for res in resolves:
        body, code, ttfb, total_ms, size = curl(url, res, timeout)
        if code.startswith("2"):
            break
    if not code.startswith("2"):
        out["play_note"] = f"m3u8 HTTP {code}"
        return out
    out["play_ms"] = round(ttfb)
    if "#EXTM3U" not in body[:200]:
        # 有些站给的是 /share/hash 加壳链（非凡），body 里藏真 m3u8 或靠 JS 跳转
        m = re.search(r"https?://[^\"'\s]+\.m3u8[^\"'\s]*", body)
        if m:
            url = m.group(0)
            resolves = resolve_all(url) or resolves
            res = resolves[0]
            for res in resolves:
                body, code, ttfb, total_ms, size = curl(url, res, timeout)
                if code.startswith("2"):
                    break
            out["play_ms"] = round(ttfb)
            out["play_unwrapped"] = url
        if "#EXTM3U" not in body[:200]:
            out["play_note"] = f"直链不是 m3u8（{body[:40]!r}）"
            return out
    lines = [l.strip() for l in body.splitlines() if l.strip() and not l.startswith("#")]
    if lines:
        first = lines[0]
        looks_uri = (first.startswith(("http://", "https://", "/", "./")) or "/" in first
                     or first.endswith((".m3u8", ".ts", ".mp4", ".flv")))
        if not looks_uri:
            lines = []  # 加密 m3u8（非凡/量子那种 hex 伪 URI，本地解不动）
    if not lines:
        out["play_note"] = "m3u8 里没有分片"
        return out
    out["segments"] = len(lines)
    seg = urljoin(url, lines[0])
    seg_res = resolve_all(seg)
    origin = f"{urlsplit(url).scheme}://{urlsplit(url).netloc}/"
    how, seg_ms, seg_size = fetch_seg(seg, seg_res or [""], timeout + 15, [None, referer, origin])
    if seg_size:
        out["play_kbps"] = int(seg_size / max(seg_ms, 1) * 1000 / 1024)
        out["seg_how"] = how
        out["needs_referer"] = how.startswith("referer")
    else:
        out["play_note"] = f"分片拉不通 {seg[:60]}"
    try:  # ffprobe 走本机协议栈（TUN），只用来证明解得出音视频轨
        proc = subprocess.run(
            ["ffprobe", "-v", "error", "-show_entries",
             "format=format_name,duration:stream=codec_type,codec_name",
             "-of", "json", url],
            capture_output=True, text=True, timeout=timeout + 15,
        )
        data = json.loads(proc.stdout or "{}")
        fmt = data.get("format") or {}
        streams = data.get("streams") or []
        if fmt:
            out["ffprobe"] = {
                "format": fmt.get("format_name"),
                "duration_s": fmt.get("duration"),
                "streams": [f"{s.get('codec_type')}:{s.get('codec_name')}" for s in streams],
            }
        else:
            out["play_note"] = (out["play_note"] + " ffprobe 解不出流").strip()
    except Exception as exc:  # noqa: BLE001
        out["play_note"] = f"{out['play_note']} ffprobe {type(exc).__name__}".strip()
    return out


def probe_site(entry: dict, timeout: int) -> dict:
    name, api = entry["name"], entry["api"].rstrip("/")
    row = {
        "name": name, "api": api, "host": urlsplit(api).hostname, "ip": None,
        "total_all": 0, "types_seen": 0, "type_map": {}, "type_totals": {},
        "list_ms": None, "search_hits": 0, "search_ms": None, "detail_ms": None,
        "sample_titles": [], "adult_suspect": False, "adult_types": [], "play_urls": [],
        "play_title": None, "play_used": None,
        "play_ms": None, "segments": 0, "play_kbps": None, "ffprobe": None, "needs_referer": False,
        "playable": False, "alive": False, "note": "", "play_note": "",
    }
    res = resolve_for(api + "/")
    if not res:
        row["note"] = "DoH 拿不到接口域名真 IP"
        return row
    row["ip"] = res.rsplit(":", 1)[-1]

    # 0) 分类表（不带 t，很多站 t=1 是空壳）
    payload, code, ms = jget(f"{api}/?ac=list", res, timeout)
    row["list_ms"] = round(ms)
    if payload is None:
        row["note"] = f"列表接口 HTTP {code}，不是可解析的 maccms JSON 接口"
        return row
    row["total_all"] = int(payload.get("total") or 0)
    types = payload.get("class") or []
    row["types_seen"] = len(types)
    row["adult_types"] = [str(t.get("type_name")) for t in types if ADULT_TYPE_RE.search(str(t.get("type_name", "")))]
    if row["total_all"] <= 0 or not types:
        row["note"] = "接口活但 total=0 或无分类表"
        return row

    # 1) 逐分类实测，挑真正有货的（一级分类可能是空壳）
    def totals_for(keys):
        best = (None, 0)
        for t in types:
            nm = str(t.get("type_name", ""))
            if not any(k in nm for k in keys):
                continue
            try:
                tid = int(t.get("type_id"))
            except (TypeError, ValueError):
                continue
            p2, _, _ = jget(f"{api}/?ac=list&t={tid}&pg=1", res, timeout)
            tot = int((p2 or {}).get("total") or 0)
            row["type_totals"][f"{tid}:{nm}"] = tot
            if tot > best[1]:
                best = (tid, tot)
            if best[1] > 50:
                break
        return best

    for cat, keys in (("movie", MOVIE_KEYS), ("tv", TV_KEYS), ("anime", ANIME_KEYS), ("shortdrama", SHORT_KEYS)):
        tid, tot = totals_for(keys)
        row["type_map"][cat] = tid
        row[f"{cat}_total"] = tot
    if not any(row["type_map"].values()):
        row["note"] = "分类表里认不出 电影/电视剧/动漫/短剧"
        return row

    use_t = row["type_map"]["movie"] or row["type_map"]["tv"] or row["type_map"]["anime"] or row["type_map"]["shortdrama"]
    row["used_type"] = use_t

    # 3) 详情 → 播放直链 + 内容体检（先拿详情，搜索词从详情里取，保证“搜自己”能命中）
    payload, code, ms = jget(f"{api}/?ac=videolist&t={use_t}&pg=1&by=score", res, timeout)
    row["detail_ms"] = round(ms)
    lst = (payload or {}).get("list") or []
    row["sample_titles"] = [str(i.get("vod_name"))[:24] for i in lst[:4]]
    row["adult_suspect"] = bool(
        ADULT_RE.search(" ".join(row["sample_titles"]))
        or FANHAO_RE.search(" ".join(row["sample_titles"]))
    )

    # 2) 搜索（用详情里真存在的片名；写死“狂飙”会把没上这部的站误判成搜索不可用）
    probe_title = re.sub(r"[：:【】\[\].\s].*$", "", row["sample_titles"][0]) if row["sample_titles"] else "狂飙"
    payload, code, ms = jget(f"{api}/?ac=videolist&wd={quote(probe_title)}&pg=1", res, timeout)
    row["search_ms"] = round(ms)
    row["search_query"] = probe_title
    row["search_hits"] = len((payload or {}).get("list") or [])
    if not row["search_hits"]:
        payload, _, ms = jget(f"{api}/?ac=videolist&wd={quote('狂飙')}&pg=1", res, timeout)
        row["search_hits"] = len((payload or {}).get("list") or [])
        row["search_query"] = "狂飙"

    for item in lst[:8]:
        links = play_links(item)
        if links:
            row["play_urls"], row["play_title"] = links[:4], str(item.get("vod_name"))[:30]
            break
    if not row["play_urls"]:
        row["note"] = "详情有数据但没解析出播放直链"
        return row

    # 4)+5) 播放直链实测（一个源多个字段，伪链 404 就往下一个试）
    last = {}
    for cand in row["play_urls"][:4]:
        got = probe_play(cand, timeout, referer=api.split("/api.php")[0] + "/")
        if got["play_kbps"]:
            row.update(got)
            row["play_used"] = cand
            break
        last = got
    else:
        row.update(last)
        row["play_used"] = row["play_urls"][0]
    row["playable"] = bool(row["play_kbps"])
    row["alive"] = row["playable"] and row["search_hits"] > 0 and not row["adult_suspect"]
    if not row["alive"] and not row["note"]:
        row["note"] = "里番/成人站（内容体检不过）" if row["adult_suspect"] else (row["play_note"] or "播放直链国内拉不通")
    return row


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--candidates", required=True, help="每行：站名<TAB>接口地址")
    ap.add_argument("--out", default=os.path.dirname(os.path.abspath(__file__)))
    ap.add_argument("--workers", type=int, default=5)
    ap.add_argument("--timeout", type=int, default=10)
    args = ap.parse_args()

    entries = []
    with open(args.candidates, encoding="utf-8") as fh:
        for line in fh:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t") if "\t" in line else line.split()
            if len(parts) < 2:
                continue
            entries.append({"name": parts[0].strip(), "api": parts[1].strip()})

    with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
        rows = list(pool.map(lambda e: probe_site(e, args.timeout), entries))

    rows.sort(key=lambda r: (-(r["play_kbps"] or 0), r["list_ms"] or 10 ** 9))
    doc = {
        "generated_at": int(time.time()),
        "generated_at_human": dt.datetime.now().astimezone().isoformat(timespec="seconds"),
        "method": "Mac 本机国内直连：DoH 真 IP + curl --resolve --noproxy '*'；"
                  "分分类实测挑有货分类；播放直链 DoH+resolve 拉 m3u8/分片算 KB/s + ffprobe 解流",
        "vps_used": False,
        "sites": rows,
    }
    os.makedirs(args.out, exist_ok=True)
    out_path = os.path.join(args.out, "site_probe.json")
    with open(out_path, "w", encoding="utf-8") as fh:
        json.dump(doc, fh, ensure_ascii=False, indent=2)

    print(f"{'站':<10}{'过':3}{'列表ms':>7}{'全站':>8}{'搜索':>5}{'详情ms':>7}{'播放ms':>7}{'分片':>5}{'KB/s':>7}{'需Refer':>8}  备注")
    for r in rows:
        print(f"{r['name']:<10}{'是' if r['alive'] else '否':<3}"
              f"{str(r['list_ms'] or '-'):>7}{r['total_all']:>8}{r['search_hits']:>5}"
              f"{str(r['detail_ms'] or '-'):>7}{str(r['play_ms'] or '-'):>7}"
              f"{r['segments']:>5}{str(r['play_kbps'] or '-'):>7}"
              f"{('是' if r.get('needs_referer') else '否'):>8}  {r['note']}")
    ok = [r for r in rows if r["alive"]]
    print(f"\n合计 {len(rows)} 站，达标 {len(ok)} 站 -> {out_path}")
    return 0 if ok else 2


if __name__ == "__main__":
    sys.exit(main())
