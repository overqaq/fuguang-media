#!/usr/bin/env python3
"""Offline IPTV prefilter for the Fanqie client.

Merges the public Chinese live playlists named in the MVP spec, normalises
channel names, probes every http(s) URL with a DIRECT connection (no proxy:
the host TUN proxy distorts domestic CDN measurements), then writes a small
built-in M3U subset where every channel keeps at least two CDN URLs.

Usage:
  python3 -I tools/prefilter/prefilter_iptv.py \
      --input-dir tmp/iptv-src \
      --out app/src/main/assets/iptv/cn_prefiltered.m3u \
      --report outputs/evidence/fanqie/iptv/prefilter_report.json

Keep the probe direct: `curl --noproxy '*'`. The script only shells out to
curl with fixed arguments and never executes anything from the input files.
"""

from __future__ import annotations

import argparse
import concurrent.futures
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import unicodedata
from dataclasses import dataclass, field
from typing import Iterable
from urllib.parse import parse_qsl, urljoin, urlsplit

# ---------------------------------------------------------------- normalise

TRAD_TO_SIMP = str.maketrans({
    "頻": "频", "視": "视", "衛": "卫", "臺": "台", "灣": "湾", "東": "东",
    "廣": "广", "電": "电", "劇": "剧", "綜": "综", "藝": "艺", "紀": "纪",
    "實": "实", "際": "际", "聞": "闻", "農": "农", "業": "业", "軍": "军",
    "兒": "儿", "動": "动", "畫": "画", "華": "华", "國": "国", "語": "语",
    "樂": "乐", "點": "点", "時": "时", "間": "间", "開": "开", "關": "关",
    "雲": "云", "龍": "龙", "鳳": "凤", "視": "视", "線": "线", "網": "网",
    "體": "体", "育": "育", "財": "财", "經": "经", "戲": "戏", "曲": "曲",
    "紀": "纪", "錄": "录", "劇": "剧", "場": "场", "兒": "儿", "少": "少",
    "衛": "卫", "星": "星", "國": "国", "際": "际", "聞": "闻", "綜": "综",
    "萬": "万", "峽": "峡", "縣": "县", "陽": "阳", "陰": "阴", "寧": "宁",
    "遼": "辽", "蘇": "苏", "滬": "沪", "粵": "粤", "閩": "闽", "贛": "赣",
    "陝": "陕", "貴": "贵", "雲": "云", "遼": "辽", "慶": "庆", "龍": "龙",
})

QUALITY_SUFFIXES = [
    "超高清", "高清版", "高清", "超清", "蓝光", "標清", "标清", "流畅", "流暢",
    "4k", "8k", "uhd", "fhd", "hd", "sd", "1080p", "1080i", "720p", "576p", "480p", "360p",
    # Bare resolution tags left over after separators are removed:
    # CCTV10-576 -> cctv10576, CCTV14M1080 -> cctv14m1080.
    "4m1080p", "m1080p", "4m1080", "m1080", "1080", "720", "576",
    "h265", "hevc", "直播", "在線", "在线", "測試", "测试",
    "備用", "备用", "频道", "頻道",
]
CCTV_DESCRIPTORS = [
    "综合", "綜合", "财经", "財經", "综艺", "綜藝", "体育赛事", "体育", "體育",
    "电影", "電影", "电视剧", "電視劇", "纪录", "紀錄", "科教", "戏曲", "戲曲",
    "社会与法", "社會與法", "新闻", "新聞", "少儿", "少兒", "音乐", "音樂",
    "农业", "農業", "军事", "軍事", "中文国际", "中文國際", "外语", "外語",
    "农业农村", "国防", "奧林匹克", "奥林匹克",
]
BRACKET_RE = re.compile(r"[\[\(（【][^\]\)）】]*[\]\)）】]")
SEPARATOR_RE = re.compile(r"[\s\-_./·、,，:：;；'\"“”‘’]+")
ALIASES = {
    "brtv北京卫视": "北京卫视",
    "黑龙卫视": "黑龙江卫视",
    "cgtndocumentary": "cgtn纪录",
    "cgtnspanish": "cgtn西语",
    "cgtnfrench": "cgtn法语",
    "cgtnrussian": "cgtn俄语",
    "cgtnarabic": "cgtn阿语",
    "上海东方卫视": "东方卫视",
}


def normalize_channel(name: str) -> str:
    """Mirror of Kotlin ChannelNormalizer.normalize()."""
    s = unicodedata.normalize("NFKC", name or "").lower()
    s = s.translate(TRAD_TO_SIMP)
    s = BRACKET_RE.sub("", s)
    s = SEPARATOR_RE.sub("", s)
    changed = True
    while changed:
        changed = False
        for suffix in QUALITY_SUFFIXES:
            if s.endswith(suffix) and len(s) > len(suffix):
                # CCTV-4K / CCTV-8K are channel names, not quality tags on CCTV.
                stem = s[: -len(suffix)]
                if suffix in ("4k", "8k") and re.fullmatch(r"cctv\d*", stem):
                    continue
                s = stem
                changed = True
                break
        if changed:
            continue
        # CCTV-1 综合 / CCTV1综合 -> cctv1; keep CCTV-5+ distinct.
        if re.match(r"^cctv\d+", s):
            for descriptor in CCTV_DESCRIPTORS:
                if s.endswith(descriptor) and len(s) > len(descriptor):
                    s = s[: -len(descriptor)]
                    changed = True
                    break
    s = s.strip()
    return ALIASES.get(s, s)


def display_name(original: str, normalized: str) -> str:
    """Pick a clean, stable label for the channel group."""
    if re.fullmatch(r"cctv\d+\+?", normalized):
        return normalized.upper().replace("CCTV", "CCTV-")
    # Prefer the shortest original name that is not obviously a mirror/quality tag.
    return original.strip()


# ---------------------------------------------------------------- parsing

@dataclass
class Entry:
    name: str
    group: str
    url: str
    headers: dict[str, str] = field(default_factory=dict)
    source: str = ""


def _parse_header_blob(blob: str) -> dict[str, str]:
    headers: dict[str, str] = {}
    for part in re.split(r"[&|]", blob):
        if not part:
            continue
        if "@" in part:
            k, v = part.split("@", 1)
        elif "=" in part:
            k, v = part.split("=", 1)
        else:
            continue
        k = k.strip()
        if not k:
            continue
        headers[k] = v.strip()
    return headers


def _split_url_headers(raw: str) -> tuple[str, dict[str, str]]:
    url = raw.strip()
    headers: dict[str, str] = {}
    if "|" in url:
        url, blob = url.split("|", 1)
        headers.update(_parse_header_blob(blob))
    if "$" in url and url.count("$") >= 1:
        # TVBox legacy: url$User-Agent=...&Referer=...
        # 但公开清单里更常见的是 url$IPV4•线路1 —— 后面是**显示名不是 header**，
        # 旧逻辑只在 blob 含 = / @ 时才剔，脏名字就被当成 query 写进清单（雷747）。
        head, blob = url.split("$", 1)
        url = head.strip()
        if "=" in blob or "@" in blob:
            headers.update(_parse_header_blob(blob))
    return url.strip(), headers


def parse_m3u(path: str) -> list[Entry]:
    try:
        text = open(path, encoding="utf-8", errors="replace").read()
    except OSError:
        return []
    if "#EXTM3U" not in text:
        return []
    entries: list[Entry] = []
    current: dict | None = None
    pending_headers: dict[str, str] = {}
    for raw in text.splitlines():
        line = raw.strip()
        if not line:
            continue
        if line.startswith("#EXTINF"):
            attrs = dict(re.findall(r'([\w-]+)="([^"]*)"', line))
            comma = line.rfind(",")
            name = line[comma + 1:].strip() if comma >= 0 else ""
            name = attrs.get("tvg-name") or name
            current = {
                "name": name,
                "group": attrs.get("group-title", ""),
                "source": attrs.get("x-source", "") or os.path.basename(path),
            }
            pending_headers = {}
            continue
        if line.startswith("#EXTVLCOPT:"):
            opt = line[len("#EXTVLCOPT:"):]
            if "=" in opt:
                k, v = opt.split("=", 1)
                key = k.strip().lower()
                if key == "http-user-agent":
                    pending_headers["User-Agent"] = v.strip()
                elif key in ("http-referrer", "http-referer"):
                    pending_headers["Referer"] = v.strip()
                elif key == "http-origin":
                    pending_headers["Origin"] = v.strip()
            continue
        if line.startswith("#"):
            continue
        if current is None:
            continue
        url, inline_headers = _split_url_headers(line)
        headers = dict(pending_headers)
        headers.update(inline_headers)
        entries.append(Entry(current["name"], current["group"], url, headers, current["source"]))
        current = None
        pending_headers = {}
    return entries


def parse_txt(path: str) -> list[Entry]:
    """TVBox TXT: `group,#genre#` then `name,url[#url2]`, or a bare name,url list."""
    try:
        text = open(path, encoding="utf-8", errors="replace").read()
    except OSError:
        return []
    has_genre = "#genre#" in text
    entries: list[Entry] = []
    group = ""
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        line = line.replace("，", ",")
        parts = line.split(",")
        if len(parts) >= 2 and parts[1].strip() == "#genre#":
            group = parts[0].strip()
            continue
        if "," not in line:
            continue
        name, rest = line.split(",", 1)
        if not has_genre and not rest.strip().lower().startswith(("http", "rtsp", "rtp", "udp", "rtmp")):
            continue
        for piece in rest.split("#"):
            url, headers = _split_url_headers(piece)
            if url:
                entries.append(Entry(name.strip(), group, url, headers, os.path.basename(path)))
    return entries


def parse_json(path: str) -> list[Entry]:
    try:
        data = json.load(open(path, encoding="utf-8"))
    except Exception:
        return []
    entries: list[Entry] = []
    groups = data.get("groups") if isinstance(data, dict) else None
    if not isinstance(groups, list):
        return []
    for g in groups:
        if not isinstance(g, dict):
            continue
        gname = str(g.get("name", ""))
        for ch in g.get("channel", []) or []:
            if not isinstance(ch, dict):
                continue
            name = str(ch.get("name", ""))
            urls = ch.get("urls") or ch.get("url") or []
            if isinstance(urls, str):
                urls = [urls]
            for u in urls:
                if isinstance(u, str):
                    url, headers = _split_url_headers(u)
                    if url:
                        entries.append(Entry(name, gname, url, headers, os.path.basename(path)))
    return entries


def load_entries(input_dir: str) -> list[Entry]:
    entries: list[Entry] = []
    for fn in sorted(os.listdir(input_dir)):
        path = os.path.join(input_dir, fn)
        if not os.path.isfile(path):
            continue
        lower = fn.lower()
        if lower.endswith((".m3u", ".m3u8")):
            entries.extend(parse_m3u(path))
        elif lower.endswith(".txt"):
            entries.extend(parse_txt(path))
        elif lower.endswith(".json"):
            entries.extend(parse_json(path))
    return entries


# ---------------------------------------------------------------- probing

@dataclass
class Probe:
    url: str
    ok: bool
    code: int
    content_type: str
    size: int
    latency_ms: int
    err: str = ""
    final_url: str = ""
    # 实际试了几次（直播线会抖，一次失败不算死）。
    attempts: int = 1
    # 分片级口径：playlist 取到后再取第一个分片，拿到真字节才算「真能出帧」。
    # None = 没测（--no-segment 或清单级就没过）。
    segment_ok: bool | None = None
    segment_bytes: int = 0
    segment_ms: int = 0
    segment_err: str = ""
    # playlist 正文前缀，只给分片阶段用，不进报告。
    body: bytes = b""


def is_usable_url(url: str) -> bool:
    if not url.lower().startswith(("http://", "https://")):
        return False
    if "{{" in url:
        return False
    host = (urlsplit(url).hostname or "").lower()
    if not host or ":" in host:  # IPv6 literal or broken host
        return False
    if host in ("localhost", "127.0.0.1"):
        return False
    return True


def probe_url(
    url: str,
    headers: dict[str, str],
    timeout: float,
    default_ua: str = "",
    keep_body: int = 64,
    range_bytes: int = 8191,
) -> Probe:
    with tempfile.NamedTemporaryFile(prefix="fanqie-probe-", delete=False) as body:
        body_path = body.name
    fmt = "%{http_code}|%{content_type}|%{size_download}|%{time_starttransfer}|%{url_effective}"
    cmd = [
        "curl", "--noproxy", "*", "-sL", "--max-time", str(timeout),
        "--connect-timeout", str(timeout), "--range", f"0-{max(0, range_bytes - 1)}",
        "-o", body_path, "-w", fmt,
    ]
    # 探测口径必须与端上一致：端上 StreamProbe 会带 DEFAULT_UA，只拿 curl 默认 UA
    # 探线会把「UA 403 但播放器能播」的线误判为死线而丢出清单。
    has_ua = any(k.lower() == "user-agent" for k in (headers or {}))
    if default_ua and not has_ua:
        cmd += ["-A", default_ua]
    for k, v in (headers or {}).items():
        if k.lower() == "user-agent":
            cmd += ["-A", v]
        elif k.lower() == "referer":
            cmd += ["-e", v]
        elif k.lower() == "origin":
            cmd += ["-H", f"Origin: {v}"]
        else:
            cmd += ["-H", f"{k}: {v}"]
    cmd.append(url)
    try:
        p = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout + 2)
        out = (p.stdout or "").strip().split("|")
        code = int(out[0]) if out and out[0].isdigit() else 0
        ctype = out[1] if len(out) > 1 else ""
        size = int(float(out[2])) if len(out) > 2 and out[2] else 0
        latency = int(float(out[3]) * 1000) if len(out) > 3 and out[3] else 0
        final_url = out[4] if len(out) > 4 else url
        head = b""
        try:
            with open(body_path, "rb") as fh:
                # 得读够 keep_body：分片验真要从 playlist 正文里取第一个分片地址，
                # 只读 64 字节会把分片行切掉，把活线误判成“出不了帧”。
                head = fh.read(max(64, keep_body))
        except OSError:
            pass
        ctype_l = ctype.lower()
        text_head = head.lstrip(b"\xef\xbb\xbf \t\r\n")
        alive = code in (200, 206) and (
            size > 1_000_000
            or ctype_l.startswith(("video/", "audio/"))
            or "mpegurl" in ctype_l
            or text_head.startswith(b"#EXTM3U")
            or (size > 0 and ctype_l.startswith("application/octet-stream") and text_head.startswith(b"#EXT"))
        )
        return Probe(
            url, alive, code, ctype, size, latency,
            "" if p.returncode == 0 else f"curl={p.returncode}", final_url,
            body=head[:keep_body] if keep_body else b"",
        )
    except Exception as exc:  # noqa: BLE001 - probe failures are data
        return Probe(url, False, 0, "", 0, 0, str(exc))
    finally:
        try:
            os.unlink(body_path)
        except OSError:
            pass


# ---------------------------------------------------------------- 分片级验真

# 同一条直播流在不同公开池里的地址往往只差一串轮换 token，
# 去掉这些参数后按 host+path 归一，就能认出“其实是同一条流”。
VOLATILE_QUERY_KEYS = {
    "a", "auth", "authkey", "ctime", "cur_time", "exp", "hash", "key", "md5",
    "nonce", "rand", "random", "session", "sid", "sess", "sign", "signature",
    "timestamp", "time", "tok", "token", "t", "ts", "ws_time", "wstime",
}


def canonical_stream_key(url: str) -> str:
    """去掉轮换 token 后的流地址指纹（host + path + 稳定参数）。"""
    parts = urlsplit(url)
    host = (parts.hostname or "").lower()
    try:
        port = parts.port
    except ValueError:
        port = None
    if port and port not in (80, 443):
        host = f"{host}:{port}"
    path = (parts.path or "/").rstrip("/").lower()
    stable = sorted(
        f"{k.lower()}={v}"
        for k, v in parse_qsl(parts.query, keep_blank_values=True)
        if k.lower() not in VOLATILE_QUERY_KEYS
    )
    return host + path + ("?" + "&".join(stable) if stable else "")


def resolve_uri(base: str, ref: str) -> str:
    """分片常写相对路径，按 playlist 地址解析。"""
    ref = (ref or "").strip()
    if not ref:
        return ""
    if re.match(r"^[a-z][a-z0-9+.-]*:", ref, re.I):
        return ref
    return urljoin(base, ref)


def first_stream_uri(playlist_text: str) -> str:
    """取 playlist 里第一个可取对象：主列表先取第一个变体，媒体列表取第一个分片。"""
    lines = [ln.strip() for ln in (playlist_text or "").splitlines()]
    for marker in ("#EXT-X-STREAM-INF", "#EXTINF"):
        for i, line in enumerate(lines):
            if not line.startswith(marker):
                continue
            for nxt in lines[i + 1:]:
                if nxt and not nxt.startswith("#"):
                    return nxt
            break
    return ""


def verify_frames(
    url: str,
    body: bytes,
    headers: dict[str, str],
    timeout: float,
    default_ua: str,
    min_bytes: int,
    max_hops: int = 2,
) -> tuple[bool, int, int, str]:
    """playlist → 第一个分片 → 真字节。返回 (能不能出帧, 字节, 耗时, 原因)。"""
    current = url
    text = (body or b"").decode("utf-8", errors="replace")
    total_ms = 0
    for _ in range(max_hops):
        ref = first_stream_uri(text)
        if not ref:
            return False, 0, total_ms, "no_segment_in_playlist"
        target = resolve_uri(current, ref)
        if not is_usable_url(target):
            return False, 0, total_ms, "bad_segment_url"
        seg = probe_url(
            target, headers, timeout, default_ua,
            keep_body=0, range_bytes=min_bytes + 4096,
        )
        total_ms += max(seg.latency_ms, 0)
        if seg.size < min_bytes:
            return False, seg.size, total_ms, f"segment_small={seg.size}"
        return True, seg.size, total_ms, ""
    return False, 0, total_ms, "too_many_hops"


def probe_line(
    url: str,
    headers: dict[str, str],
    timeout: float,
    default_ua: str,
    retries: int = 2,
    retry_delay: float = 2.0,
    measure_segment: bool = False,
    segment_timeout: float = 6.0,
    segment_min_bytes: int = 50_000,
) -> Probe:
    """一条线的完整判定：重试防误杀 + 分片级验真。

    直播线会抖，也会“playlist 能取但分片是死的”（实测两者差 37 个百分点）。
    所以：任何一次清单级成功就算 ok；分片级单独记录 segment_ok，
    选线路时优先把“真能出帧”的那条排第一，而不是把频道直接剔掉。
    """
    probe = Probe(url, False, 0, "", 0, 0, "not_probed")
    attempts = max(1, retries)
    for i in range(attempts):
        probe = probe_url(
            url, headers, timeout, default_ua,
            keep_body=65536, range_bytes=65536,
        )
        probe.attempts = i + 1
        if not probe.ok:
            if i + 1 < attempts and retry_delay:
                time.sleep(retry_delay)
            continue
        if measure_segment:
            ok, nbytes, ms, err = verify_frames(
                probe.final_url or url, probe.body, headers,
                segment_timeout, default_ua, segment_min_bytes,
            )
            probe.segment_ok = ok
            probe.segment_bytes = nbytes
            probe.segment_ms = ms
            probe.segment_err = err
            if ok:
                break
            if i + 1 < attempts and retry_delay:
                # 分片过期/偶发失败：下一轮会重取 playlist 再拿分片
                time.sleep(retry_delay)
            continue
        break
    if probe.body:
        probe.body = b""
    return probe


def load_alias_file(path: str) -> dict[str, str]:
    """频道别名表（已规范化的小写键 → 规范名）。"""
    try:
        with open(path, encoding="utf-8") as fh:
            data = json.load(fh)
    except Exception:  # noqa: BLE001 - 没表就用内置的
        return {}
    if not isinstance(data, dict):
        return {}
    return {
        str(k).strip().lower(): str(v).strip().lower()
        for k, v in data.items()
        if str(k).strip() and str(v).strip()
    }


# 内置别名表（跟脚本同目录）：导入时就合进来，这样工具跑和单测看到的是同一份。
DEFAULT_ALIAS_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "channel_aliases.json")
ALIASES.update(load_alias_file(DEFAULT_ALIAS_FILE))


# ---------------------------------------------------------------- selection

GROUP_PRIORITY = [
    (re.compile(r"^cctv\d+\+?$"), 1000),
    (re.compile(r"^cgtn"), 950),
    (re.compile(r"卫视$"), 800),
    (re.compile(r"^cctv"), 850),
]
CJK_RE = re.compile(r"[一-鿿]")


def is_chinese_channel(norm: str, names: Iterable[str] = (), groups: Iterable[str] = ()) -> bool:
    """Domestic / Chinese-language channels outrank foreign ones at equal rank."""
    if CJK_RE.search(norm):
        return True
    if any(CJK_RE.search(name or "") for name in names):
        return True
    return any(CJK_RE.search(group or "") for group in groups)


def channel_priority(norm: str, names: Iterable[str] = (), groups: Iterable[str] = ()) -> int:
    base = 400
    for pattern, score in GROUP_PRIORITY:
        if pattern.search(norm):
            base = score
            break
    if is_chinese_channel(norm, names, groups):
        base = max(base, 550)
    return base


SOURCE_LABELS = [
    ("iptv-org", "iptv-org"),
    ("fanmingming", "fanmingming"),
    ("YanG-1989", "yang"),
    ("vbskycn", "vbskycn"),
    ("YueChan", "yuechan"),
    ("Guovin", "guovin"),
    ("Supprise0901", "tvbox-live"),
    ("ssili126", "ssili126"),
    ("wwb521", "wwb521"),
    ("hujingguang", "chinaiptv"),
    ("BurningC4", "burningc4"),
    ("frankwuzp", "frankwuzp"),
    ("microjo", "microjo"),
    ("xiechangan", "xiechangan"),
    ("brick713", "brick713"),
    ("ngo5", "ngo5"),
    ("suxuang", "suxuang"),
]


def canonical_source(raw: str) -> str:
    name = raw or "unknown"
    for needle, label in SOURCE_LABELS:
        if needle.lower() in name.lower():
            return label
    return os.path.splitext(os.path.basename(name))[0][:40] or "unknown"


def choose_urls(urls: list[tuple[str, dict[str, str], Probe]], max_urls: int = 5) -> list[tuple[str, dict[str, str], Probe]]:
    """每频道选几条线（上限 5，雷739/雷742：硬指标要 >=3 条**可用**，上限必须 > 需求数留冗余位）。

    Prefer alive URLs, then keep CDN diversity (one URL per host first).

    硬约束：一个频道内选出的 URL 必须主机互异（`checks/check_iptv_pool.py` 把它当
    HARD gate），否则一条 CDN 挂了就等于整个频道挂。
    """
    def host(u: str) -> str:
        return (urlsplit(u).hostname or "").lower()

    alive = [x for x in urls if x[2].ok]
    dead = [x for x in urls if not x[2].ok]

    def alive_key(item):
        u, _h, pr = item
        # 真能出帧的排最前；没测过（None）的中间；测过但出不了帧的垫底。
        verified = 0 if pr.segment_ok is True else (1 if pr.segment_ok is None else 2)
        return (verified, pr.latency_ms, host(u))

    alive.sort(key=alive_key)
    dead.sort(key=lambda x: (0 if x[2].code in (200, 206) else 1, host(x[0])))
    picked: list[tuple[str, dict[str, str], Probe]] = []
    seen_hosts: set[str] = set()
    for pool in (alive, dead):
        for item in pool:
            if len(picked) >= max_urls:
                break
            h = host(item[0])
            if h in seen_hosts:
                continue
            picked.append(item)
            seen_hosts.add(h)
    return picked


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--input-dir", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--report", required=True)
    ap.add_argument("--concurrency", type=int, default=40)
    ap.add_argument("--timeout", type=float, default=3.0)
    ap.add_argument("--max-channels", type=int, default=340)
    ap.add_argument("--min-channels", type=int, default=300)
    ap.add_argument("--min-urls", type=int, default=3)
    ap.add_argument("--max-urls", type=int, default=5)  # 全仓同一个口径（雷742）
    ap.add_argument("--allow-foreign", action="store_true",
                    help="Include non-Chinese channels when filling the subset (default: domestic only)")
    ap.add_argument("--ua", default="",
                    help="探线默认 User-Agent（与端上 StreamProbe.DEFAULT_UA 对齐）；条目自带 UA 时以条目为准")
    ap.add_argument("--only-alive", action="store_true",
                    help="只保留至少探到一条活线的频道（可播率优先，台数会变少）")
    ap.add_argument("--keep-core-dead", action="store_true",
                    help="搭配 --only-alive：央视/CGTN/卫视这类核心台即使当前全死也保留（排在清单尾部）")
    ap.add_argument("--note", action="append", default=[],
                    help="往清单头部追加一行来源说明（可多次），用于 P0-2「采集日期/版本」口径")
    ap.add_argument("--cap", action="append", default=[], metavar="分组=上限",
                    help="按 group-title 限额（可多次，如 --cap 其他=60）；超额部分按优先级从尾部砍")
    ap.add_argument("--drop-name-regex", action="append", default=[], metavar="正则",
                    help="按频道显示名剔除（可多次）；用于掉公开池里的 VOD 轮播/不可用标记台")
    ap.add_argument("--scope-rules", default="",
                    help="直播白名单配置（sla_scope_rules.json）；只保留 main_cctv_channels + hot_satellite_channels")
    ap.add_argument("--skip-probe", action="store_true")
    ap.add_argument("--aliases", default=DEFAULT_ALIAS_FILE,
                    help="频道别名表（规范化小写名 → 规范名），不存在则跳过")
    ap.add_argument("--retries", type=int, default=2,
                    help="一条线最多试几次（直播线会抖，一次失败不算死）")
    ap.add_argument("--retry-delay", type=float, default=2.0, help="重试间隔秒数")
    ap.add_argument("--no-segment", dest="segment", action="store_false", default=True,
                    help="关掉分片级验真（只按清单级判活，快但偏乐观）")
    ap.add_argument("--require-segment", action="store_true",
                    help="严格模式：分片取不到直接判死（台数会明显变少）")
    ap.add_argument("--segment-timeout", type=float, default=6.0)
    ap.add_argument("--segment-min-bytes", type=int, default=50_000,
                    help="第一个分片至少拿多少字节才算真能出帧")
    ap.add_argument("--reprobe-dead", type=int, default=1,
                    help="主轮结束后，对判死的线再补测几轮（防误杀）")
    ap.add_argument("--no-stream-dedup", dest="stream_dedup", action="store_false", default=True,
                    help="关掉“同一条流改名重复列”去重")
    args = ap.parse_args()

    loaded_aliases = load_alias_file(args.aliases)
    if loaded_aliases:
        ALIASES.update(loaded_aliases)
        print(f"aliases loaded={len(loaded_aliases)} file={args.aliases}", flush=True)

    entries = load_entries(args.input_dir)
    usable = [e for e in entries if is_usable_url(e.url)]
    drop_res = [re.compile(p) for p in (args.drop_name_regex or [])]
    if drop_res:
        before = len(usable)
        usable = [e for e in usable if not any(r.search(e.name or "") for r in drop_res)]
        print(f"name_drops dropped={before - len(usable)} patterns={len(drop_res)}", flush=True)
    scope_allowed: set[str] = set()
    if args.scope_rules:
        try:
            scope_cfg = json.load(open(args.scope_rules, encoding="utf-8"))
            scope_names = list(scope_cfg.get("main_cctv_channels") or []) + \
                list(scope_cfg.get("hot_satellite_channels") or [])
            scope_allowed = {normalize_channel(str(n)) for n in scope_names if str(n).strip()}
        except (OSError, ValueError) as exc:
            print(f"scope_rules_error path={args.scope_rules} err={exc}", flush=True)
            scope_allowed = set()
        if scope_allowed:
            before = len(usable)
            usable = [e for e in usable if normalize_channel(e.name) in scope_allowed]
            print(
                f"scope_filter kept_entries={len(usable)}/{before} "
                f"allowed={len(scope_allowed)} rules={args.scope_rules}",
                flush=True,
            )
    print(f"parsed entries={len(entries)} usable_http={len(usable)}", flush=True)

    # Group by normalized channel name, dedupe by URL. Track which source
    # contributed a URL first, so the report can attribute pool coverage.
    grouped: dict[str, dict] = {}
    url_source: dict[str, str] = {}
    source_files: dict[str, set[str]] = {}
    for e in usable:
        norm = normalize_channel(e.name)
        if not norm:
            continue
        src = canonical_source(e.source)
        source_files.setdefault(src, set()).add(os.path.basename(e.source))
        g = grouped.setdefault(
            norm,
            {"names": [], "group": e.group, "groups": [], "urls": {}, "url_sources": {}},
        )
        g["names"].append(e.name)
        g["groups"].append(e.group)
        if e.group and not g["group"]:
            g["group"] = e.group
        g["urls"].setdefault(e.url, e.headers)
        g["url_sources"].setdefault(e.url, src)
        url_source.setdefault(e.url, src)

    print(f"groups={len(grouped)} unique_urls={sum(len(g['urls']) for g in grouped.values())}", flush=True)

    # ③ 同一条流被好几个池改名重复列：按去 token 后的 host+path 归一。
    #    同一频道内重复的线只留一条；所有线都跟优先级更高的频道重复的，整个频道并过去。
    stream_dedup_stats = {"duplicate_urls_dropped": 0, "duplicate_channels_dropped": 0}
    duplicate_of: dict[str, str] = {}
    if args.stream_dedup:
        key_norms: dict[str, set[str]] = {}
        for norm, g in grouped.items():
            for u in g["urls"]:
                key_norms.setdefault(canonical_stream_key(u), set()).add(norm)

        def prio(n: str) -> int:
            g = grouped[n]
            return channel_priority(n, g["names"], g["groups"])

        key_owner = {
            key: max(sorted(norms), key=prio) for key, norms in key_norms.items() if norms
        }
        # 频道内：同指纹只留第一条
        for norm, g in grouped.items():
            seen: set[str] = set()
            kept: dict[str, dict[str, str]] = {}
            for u, h in g["urls"].items():
                key = canonical_stream_key(u)
                if key in seen:
                    continue
                seen.add(key)
                kept[u] = h
            stream_dedup_stats["duplicate_urls_dropped"] += len(g["urls"]) - len(kept)
            g["urls"] = kept
        # 频道间：全部线都是别人家的 → 并进那台，同时记下建议别名
        for norm in list(grouped):
            keys = {canonical_stream_key(u) for u in grouped[norm]["urls"]}
            if not keys or any(key_owner.get(k) == norm for k in keys):
                continue
            owners = [key_owner[k] for k in keys if key_owner.get(k)]
            if not owners:
                continue
            owner = max(owners, key=prio)
            # 名字不同但拉的是同一条流：多数是县级台的占位循环（挂着县台名字、
            # 实际放省台/测试轮播）。这是“同一条流”，不是“同一个台的别名”。
            duplicate_of[norm] = owner
            stream_dedup_stats["duplicate_channels_dropped"] += 1
            for u in grouped[norm]["urls"]:
                url_source.setdefault(u, url_source.get(u, "unknown"))
            del grouped[norm]
        print(
            f"stream_dedup dropped_urls={stream_dedup_stats['duplicate_urls_dropped']} "
            f"dropped_channels={stream_dedup_stats['duplicate_channels_dropped']} "
            f"groups={len(grouped)}",
            flush=True,
        )

    all_urls = [(norm, url, headers) for norm, g in grouped.items() for url, headers in g["urls"].items()]
    probes: dict[str, Probe] = {}
    if not args.skip_probe:
        started = time.time()
        done = 0
        with concurrent.futures.ThreadPoolExecutor(max_workers=args.concurrency) as ex:
            futs = {
                ex.submit(
                    probe_line, url, headers, args.timeout, args.ua,
                    args.retries, args.retry_delay,
                    args.segment, args.segment_timeout, args.segment_min_bytes,
                ): url
                for _, url, headers in all_urls
            }
            for fut in concurrent.futures.as_completed(futs):
                url = futs[fut]
                try:
                    probes[url] = fut.result()
                except Exception as exc:  # noqa: BLE001
                    probes[url] = Probe(url, False, 0, "", 0, 0, str(exc))
                done += 1
                if done % 100 == 0:
                    alive = sum(1 for p in probes.values() if p.ok)
                    frames = sum(1 for p in probes.values() if p.segment_ok)
                    print(f"probed {done}/{len(all_urls)} alive={alive} frames={frames}", flush=True)
        print(f"probe_done {time.time() - started:.1f}s", flush=True)

        # 判死的线补测：主轮里可可能正好撞上对方拥塞/瞬时拒连。
        for round_no in range(max(0, args.reprobe_dead)):
            dead_urls = [u for u, p in probes.items() if not p.ok]
            if not dead_urls:
                break
            print(f"reprobe_dead round={round_no + 1} urls={len(dead_urls)}", flush=True)
            if args.retry_delay:
                time.sleep(args.retry_delay)
            with concurrent.futures.ThreadPoolExecutor(max_workers=args.concurrency) as ex:
                futs = {
                    ex.submit(
                        probe_line, u, next(
                            (h for n, uu, h in all_urls if uu == u), {},
                        ), args.timeout, args.ua,
                        args.retries, args.retry_delay,
                        args.segment, args.segment_timeout, args.segment_min_bytes,
                    ): u
                    for u in dead_urls
                }
                for fut in concurrent.futures.as_completed(futs):
                    u = futs[fut]
                    try:
                        again = fut.result()
                    except Exception as exc:  # noqa: BLE001
                        continue
                    if again.ok:
                        again.attempts += probes[u].attempts
                        probes[u] = again
    else:
        for _, url, _ in all_urls:
            probes[url] = Probe(url, True, 200, "application/vnd.apple.mpegurl", 1, 1)

    # 严格模式：分片取不到就判死（默认只把它排序垫底，不剔频道）。
    if args.require_segment:
        for p in probes.values():
            if p.ok and p.segment_ok is not True:
                p.ok = False
                p.segment_err = p.segment_err or "require_segment"

    segment_stats = {
        "measured": sum(1 for p in probes.values() if p.segment_ok is not None),
        "frames_ok": sum(1 for p in probes.values() if p.segment_ok is True),
        "frames_failed": sum(1 for p in probes.values() if p.segment_ok is False),
        "retried_urls": sum(1 for p in probes.values() if p.attempts > 1),
    }
    # 为什么出不了帧：分片太小 / playlist 里没分片行 / 地址不可用……
    fail_reasons: dict[str, int] = {}
    for p in probes.values():
        if p.segment_ok is False:
            key = (p.segment_err or "unknown").split("=")[0]
            fail_reasons[key] = fail_reasons.get(key, 0) + 1
    segment_stats["fail_reasons"] = dict(sorted(fail_reasons.items(), key=lambda x: -x[1]))

    # Rank groups: target >=3 distinct CDN hosts, then alive, then priority.
    def url_host(u: str) -> str:
        return (urlsplit(u).hostname or "").lower()

    candidates = []
    for norm, g in grouped.items():
        if not args.allow_foreign and not is_chinese_channel(norm, g["names"], g["groups"]):
            continue
        urls = [(u, h, probes.get(u, Probe(u, False, 0, "", 0, 0, "not_probed"))) for u, h in g["urls"].items()]
        if len(urls) < args.min_urls:
            continue
        alive = sum(1 for x in urls if x[2].ok)
        if args.only_alive and alive == 0 and not (
            args.keep_core_dead and channel_priority(norm, g["names"], g["groups"]) >= 800
        ):
            continue
        hosts = len({url_host(u) for u, _, _ in urls})
        picked = choose_urls(urls, args.max_urls)
        if len(picked) < args.min_urls:
            continue
        candidates.append({
            "norm": norm,
            "group": g["group"],
            "names": g["names"],
            "groups": g["groups"],
            "alive": alive,
            "total": len(urls),
            "hosts": hosts,
            "picked": picked,
            "priority": channel_priority(norm, g["names"], g["groups"]) + min(alive, 4) * 10,
        })

    candidates.sort(key=lambda c: (-c["priority"], -c["hosts"], -c["alive"], c["norm"]))
    with_target = [c for c in candidates if len(c["picked"]) >= args.min_urls]
    below_target = [c for c in candidates if len(c["picked"]) < args.min_urls]
    with_target.sort(key=lambda c: (-c["priority"], -int(c["alive"] > 0), -c["hosts"], -c["alive"], c["norm"]))
    below_target.sort(key=lambda c: (-c["priority"], -int(c["alive"] > 0), -c["hosts"], -c["alive"], c["norm"]))
    selected = with_target[: args.max_channels]
    if len(selected) < args.min_channels:
        selected += below_target[: args.min_channels - len(selected)]
    selected.sort(key=lambda c: (-c["priority"], -c["alive"], c["norm"]))

    # 分组限额：公开池里「其他」类大量是轮播/回放（春晚合集、明星电影合集），
    # 能播但不是电视频道，不限额会把清单冲淡。
    if args.cap:
        caps: dict[str, int] = {}
        for item in args.cap:
            name, sep, value = item.partition("=")
            if sep and value.isdigit():
                caps[name.strip()] = int(value)
        used: dict[str, int] = {}
        capped: list[dict] = []
        dropped: dict[str, int] = {}
        for c in selected:
            gname = c["group"] or "其他"
            limit = caps.get(gname)
            if limit is not None and used.get(gname, 0) >= limit:
                dropped[gname] = dropped.get(gname, 0) + 1
                continue
            used[gname] = used.get(gname, 0) + 1
            capped.append(c)
        if dropped:
            print(f"group_caps {json.dumps(dropped, ensure_ascii=False)} caps={json.dumps(caps, ensure_ascii=False)}", flush=True)
        selected = capped

    os.makedirs(os.path.dirname(args.out), exist_ok=True)
    lines = [
        "#EXTM3U",
        "# Fanqie built-in IPTV prefiltered subset (generated by tools/prefilter/prefilter_iptv.py)",
        f"# Target: >={args.min_urls} distinct-CDN URLs per channel where available; alive URLs rank first.",
        "# Probe was direct (curl --noproxy '*').",
        f"# probe_ua={'client' if args.ua else 'curl-default'} timeout={args.timeout}s",
        f"# probe_policy retries={args.retries} segment={'off' if not args.segment else ('required' if args.require_segment else 'rank-first')} min_segment_bytes={args.segment_min_bytes}",
        f"# generated_at={time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())} channels={len(selected)}",
    ] + [f"# {n}" for n in (args.note or [])]
    total_urls = 0
    playable_urls = 0
    channel_rows = []
    source_stats: dict[str, dict] = {}
    for src, files in source_files.items():
        source_stats[src] = {
            "source": src,
            "files": sorted(files),
            "entries": 0,
            "unique_urls": set(),
            "contributed_urls": set(),
            "probed_urls": set(),
            "alive_urls": set(),
            "selected_urls": set(),
            "selected_channels": set(),
        }
    for e in usable:
        src = canonical_source(e.source)
        source_stats[src]["entries"] += 1
        source_stats[src]["unique_urls"].add(e.url)
    for url, src in url_source.items():
        stats = source_stats.setdefault(
            src,
            {"source": src, "files": [], "entries": 0, "unique_urls": set(),
             "contributed_urls": set(), "probed_urls": set(), "alive_urls": set(),
             "selected_urls": set(), "selected_channels": set()},
        )
        stats["contributed_urls"].add(url)
        if url in probes:
            stats["probed_urls"].add(url)
            if probes[url].ok:
                stats["alive_urls"].add(url)
    for c in selected:
        label = display_name(min(c["names"], key=len), c["norm"])
        group = c["group"] or "其他"
        alive = 0
        for rank, (url, headers, probe) in enumerate(c["picked"], start=1):
            total_urls += 1
            src = url_source.get(url, "unknown")
            source_stats.setdefault(
                src,
                {"source": src, "files": [], "entries": 0, "unique_urls": set(),
                 "contributed_urls": set(), "probed_urls": set(), "alive_urls": set(),
                 "selected_urls": set(), "selected_channels": set()},
            )["selected_urls"].add(url)
            source_stats[src]["selected_channels"].add(c["norm"])
            if probe.ok:
                playable_urls += 1
                alive += 1
            attrs = [
                f'tvg-id="{c["norm"]}"',
                f'tvg-name="{label}"',
                f'group-title="{group}"',
                f'x-source="{src}"',
                f'x-rank="{rank}"',
            ]
            lines.append("#EXTINF:-1 " + " ".join(attrs) + "," + label)
            for k, v in headers.items():
                lk = k.lower()
                if lk == "user-agent":
                    lines.append(f"#EXTVLCOPT:http-user-agent={v}")
                elif lk == "referer":
                    lines.append(f"#EXTVLCOPT:http-referrer={v}")
                elif lk == "origin":
                    lines.append(f"#EXTVLCOPT:http-origin={v}")
            lines.append(url)
        channel_rows.append({
            "channel": label,
            "norm": c["norm"],
            "group": group,
            "urls": len(c["picked"]),
            "hosts": c["hosts"],
            "alive": alive,
            "frames": sum(1 for _, _, pr in c["picked"] if pr.segment_ok is True),
        })
    with open(args.out, "w", encoding="utf-8") as fh:
        fh.write("\n".join(lines) + "\n")

    shortfall_selected = [
        {"channel": c["names"][0] if c["names"] else c["norm"], "norm": c["norm"],
         "urls": len(c["picked"]), "hosts": c["hosts"]}
        for c in selected if len(c["picked"]) < args.min_urls
    ]
    source_rows = []
    for stats in source_stats.values():
        probed = len(stats["probed_urls"])
        alive = len(stats["alive_urls"])
        source_rows.append({
            "source": stats["source"],
            "files": stats["files"],
            "entries": stats["entries"],
            "unique_urls": len(stats["unique_urls"]),
            "contributed_urls": len(stats["contributed_urls"]),
            "probed_urls": probed,
            "alive_urls": alive,
            "pass_rate": round(alive / probed, 3) if probed else None,
            "selected_urls": len(stats["selected_urls"]),
            "selected_channels": len(stats["selected_channels"]),
        })
    source_rows.sort(key=lambda x: (-x["selected_urls"], -x["contributed_urls"], x["source"]))

    report = {
        "generated_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "probe_direct": True,
        "targets": {
            "min_channels": args.min_channels,
            "min_urls_per_channel": args.min_urls,
            "max_urls_per_channel": args.max_urls,
        },
        "input_entries": len(entries),
        "usable_http_entries": len(usable),
        "scope_rules": args.scope_rules,
        "scope_allowed_channels": len(scope_allowed),
        "groups": len(grouped),
        "unique_urls": len(all_urls),
        "channels": len(selected),
        "total_urls": total_urls,
        "playable_urls": playable_urls,
        "segment_probe": segment_stats,
        "stream_dedup": stream_dedup_stats,
        "stream_duplicate_of": duplicate_of,
        "pass_rate": round(playable_urls / total_urls, 3) if total_urls else 0.0,
        "channels_with_alive": sum(1 for c in channel_rows if c["alive"] > 0),
        "channels_with_3_urls": sum(1 for c in channel_rows if c["urls"] >= args.min_urls),
        "channels_with_3_hosts": sum(1 for c in channel_rows if c["hosts"] >= args.min_urls),
        # checks/check_iptv_pool.py 从顶层读这三项（读不到会退回默认 2/3）。
        "min_urls_per_channel": args.min_urls,
        "max_urls_per_channel": args.max_urls,
        "single_url_channels": [c["norm"] for c in channel_rows if c["urls"] == 1],
        "shortfall_channels": shortfall_selected,
        "excluded_below_target": len(below_target),
        "sources": source_rows,
        "channels_detail": channel_rows,
    }
    os.makedirs(os.path.dirname(args.report), exist_ok=True)
    with open(args.report, "w", encoding="utf-8") as fh:
        json.dump(report, fh, ensure_ascii=False, indent=2)
    print(json.dumps({k: report[k] for k in (
        "channels", "total_urls", "playable_urls", "pass_rate", "channels_with_alive",
        "channels_with_3_urls", "channels_with_3_hosts", "excluded_below_target",
        "segment_probe", "stream_dedup",
    )}, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    sys.exit(main())
