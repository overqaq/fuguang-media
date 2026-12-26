#!/usr/bin/env python3
"""直播流**内容真实性**校验（老板 2026-12-22 22:29 实锤：「CCTV一的源全都是广告，根本就不是CCTV 1」）。

现有验收（prefilter 探线）只测**流可达性**：能拉到 m3u8、能下到一个 ts 段就判 alive。
广告循环流恰好满足这条——它是个合法 HLS，段还下得动，于是广告被当成 CCTV1 推上去。
这里补的是第二层：**抽段抽帧，看画面里到底是不是这个台**。

判定口径（规则在 `content_rules.json`，可配可单测）：

  confirmed       抽帧 OCR 出台标，且跟频道名对得上
  wrong_channel   OCR 出台标但是**别的台**（CCTV5 的流里是 CCTV3 这种）→ 直接剔
  ad_loop         短循环（段列表总时长 < loop_max 且两次拉取段完全一样 = 不推进的 VOD 轮播）
                  且抽不到台标 → 直接剔（老板：「短循环无台标的广告流直接剔」）
  unverified      拉不通 / 抽不到帧 / OCR 读不出台标 → **标「未确认」，不许当 alive 推**

用法:
  python3 tools/sources/verify_live_content.py --m3u app/src/main/assets/iptv/cn_prefiltered.m3u \
      --only "CCTV" --out /tmp/cctv_audit.json --workers 6
  # 收源链里（去掉坏流 + 落报告）：
  python3 tools/sources/verify_live_content.py --m3u <清单> --apply --report <json>
"""
from __future__ import annotations

import argparse
import concurrent.futures
import json
import os
import re
import subprocess
import sys
import time
import urllib.request
from dataclasses import dataclass, field
from typing import Any, Dict, List, Optional, Tuple
from urllib.parse import urljoin

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DEFAULT_RULES = os.path.join(os.path.dirname(os.path.abspath(__file__)), "content_rules.json")
FFMPEG = os.environ.get("FUGUANG_FFMPEG", os.path.expanduser("~/.local/bin/ffmpeg"))
FFPROBE = os.environ.get("FUGUANG_FFPROBE", os.path.expanduser("~/.local/bin/ffprobe"))
# 与端上 StreamProbe / prefilter 同一个 UA：探测口径必须等于播放口径。
UA = ("Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36")

DEFAULT_RULES_DICT: Dict[str, Any] = {
    "loop_max_seconds": 300,
    "loop_recheck_gap_seconds": 6,
    "sample_seconds": 20,
    "frame_interval": 5,
    "frame_repeat_similarity": 0.985,
    "silence_mean_db": -60.0,
    "audio_probe_seconds": 12,
    "android_audio_codecs": [
        "aac", "mp4a", "mp3", "mp3adu", "mp3adufloat", "mp3float", "mp3on4", "mp3on4float",
        "flac", "opus", "vorbis", "pcm_s16le", "pcm_s16be", "pcm_s24le", "pcm_f32le",
        "amrnb", "amrwb", "evrc", "qcelp", "alac",
    ],
    "ffmpeg_timeout_seconds": 45,
    "http_timeout_seconds": 12,
    "playlist_retries": 4,
    "playlist_retry_gap_seconds": 2,
    "max_urls_per_channel": 5,  # 与 content_rules.json 同口径（雷742：以前是 2，第 3 条永远验不到）
    "verify_names_regex": ["CCTV", "央视"],
    "cache_hours": 168,
    "drop_verdicts": ["wrong_channel", "ad_loop", "no_audio", "silent_audio", "bad_audio_codec"],
    "unverified_policy": "keep_mark_unconfirmed",
    "ocr": True,
}

# 台标识别：CCTV 系用正则抠编号，卫视系用名字表（OCR 出来的字经常少一两个，做子串匹配）。
# 台标里的 CCTV 编号：`(?<!\d)`/`(?!\d)` 很关键——付费频道画面角标写着
# `CCTV 1080/50I 980 780 580`（码率档），不卡边界会把 "1080" 里的 10 当成 CCTV10 = 误判错台。
CCTV_RE = re.compile(r"c[\s\-]?ctv[\s\-]?(?<!\d)(\d{1,2})(?!\d)", re.IGNORECASE)
# OCR 常把码率/分辨率读进来，先当噪声抹掉再比台标。
NOISE_RE = re.compile(r"\d{3,4}\s*/\s*\d{2}\s*[ip]?|\d{3,4}\s*kbps?|\d{3,4}\s*[ip]\b", re.IGNORECASE)
SATELLITE_NAMES = [
    "湖南卫视", "浙江卫视", "江苏卫视", "东方卫视", "北京卫视", "广东卫视", "深圳卫视",
    "天津卫视", "湖北卫视", "山东卫视", "河南卫视", "四川卫视", "重庆卫视", "辽宁卫视",
    "黑龙江卫视", "吉林卫视", "河北卫视", "山西卫视", "陕西卫视", "甘肃卫视", "云南卫视",
    "贵州卫视", "广西卫视", "江西卫视", "安徽卫视", "福建卫视", "东南卫视", "内蒙古卫视",
    "宁夏卫视", "青海卫视", "新疆卫视", "西藏卫视", "海南卫视", "旅游卫视", "兵团卫视",
    "凤凰卫视", "翡翠台", "明珠台", "台视", "中视", "华视", "公视",
]
# 频道名 → 台标上可能出现的字样（CCTV 大标之外，部分台在角标里写栏目名）。
NAME_HINTS = {
    "cctv1": ["综合"], "cctv2": ["财经"], "cctv3": ["综艺"], "cctv4": ["中文国际", "中文"],
    "cctv5": ["体育"], "cctv5+": ["体育赛事", "体育"], "cctv6": ["电影"], "cctv7": ["军事农业", "国防军事"],
    "cctv8": ["电视剧"], "cctv9": ["纪录", "记录"], "cctv10": ["科教"], "cctv11": ["戏曲"],
    "cctv12": ["社会与法", "社会"], "cctv13": ["新闻"], "cctv14": ["少儿"], "cctv15": ["音乐"],
    "cctv16": ["奥林匹克", "奥运"], "cctv17": ["农业农村", "农业"],
}


def load_rules(path: Optional[str] = None) -> Dict[str, Any]:
    rules = json.loads(json.dumps(DEFAULT_RULES_DICT))
    src = path or DEFAULT_RULES
    if os.path.isfile(src):
        with open(src, encoding="utf-8") as fh:
            rules.update(json.load(fh) or {})
    return rules


# ------------------------------------------------------------- 播放列表解析

@dataclass
class Playlist:
    ok: bool = False
    is_master: bool = False
    variants: List[str] = field(default_factory=list)
    segments: List[str] = field(default_factory=list)
    total_seconds: float = 0.0
    has_endlist: bool = False
    error: str = ""

    def loop_signature(self) -> str:
        return "|".join(self.segments[-8:])


EXTINF_RE = re.compile(r"#EXTINF:([0-9.]+)")


def parse_playlist(text: str) -> Playlist:
    """master（只有变体地址）/ media（有 ts 段）两种都认。"""
    pl = Playlist(ok=bool(text))
    if not text.lstrip().startswith("#EXTM3U"):
        pl.ok = False
        pl.error = "not_m3u8"
        return pl
    pl.has_endlist = "#EXT-X-ENDLIST" in text
    has_extinf = EXTINF_RE.search(text) is not None
    for line in text.splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        if has_extinf:
            pl.segments.append(line)
        else:
            pl.variants.append(line)
    pl.total_seconds = sum(float(m.group(1)) for m in EXTINF_RE.finditer(text))
    pl.is_master = bool(pl.variants) and not pl.segments
    return pl


def pick_variant(master_text: str, base_url: str) -> str:
    """master playlist 取第一条变体（带宽最高的通常排最前，但很多站就一条）。"""
    for line in master_text.splitlines():
        line = line.strip()
        if line and not line.startswith("#"):
            return urljoin(base_url, line)
    return ""


# 雷833：探测必须直连，不挂代理（工单坑条款同雷727）。
# macOS 上 `urllib.request.urlopen` 会自动读**系统代理**（`getproxies()` → `_scproxy`），
# clash-verge 把系统代理指到 127.0.0.1:7897 后，国内 CDN 全绕本地代理：
# 实测内容闸一轮从 7 分钟拖到 35+ 分钟，还多出 `RemoteDisconnected` 误判（unverified 变多）。
# 同一个坑在 curl 那边早就用 `--noproxy '*'` 隔开了，urllib 这边一直裸奔。
_NO_PROXY_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def http_get(url: str, timeout: float, retries: int = 1, gap: float = 2.0) -> Tuple[Optional[bytes], str]:
    """拉一次播放列表。

    `retries` >1 是给 GSLB 用的：`gslb/zbdq5.m3u8?id=` 这类地址每次 302 到**不同后端**，
    后端有死的也有活的，一次 `RemoteDisconnected` 不能判死线（雷732）。
    """
    last_err = ""
    attempts = max(1, int(retries))
    for attempt in range(attempts):
        req = urllib.request.Request(url, headers={"User-Agent": UA})
        try:
            with _NO_PROXY_OPENER.open(req, timeout=timeout) as resp:  # noqa: S310
                return resp.read(), ""
        except Exception as exc:  # noqa: BLE001 网络层什么都可能抛，统一成错误串
            last_err = f"{type(exc).__name__}:{getattr(exc, 'reason', '') or exc}"[:160]
        if attempt + 1 < attempts:
            time.sleep(gap)
    return None, last_err


# ------------------------------------------------------------------ 抽帧 OCR

def grab_frames(url: str, rules: Dict[str, Any], out_dir: str) -> List[str]:
    os.makedirs(out_dir, exist_ok=True)
    pattern = os.path.join(out_dir, "frame_%02d.png")
    cmd = [
        FFMPEG, "-hide_banner", "-loglevel", "error",
        "-rw_timeout", str(int(rules["ffmpeg_timeout_seconds"] * 1_000_000 // 2)),
        "-user_agent", UA, "-i", url,
        "-t", str(rules["sample_seconds"]),
        "-vf", f"fps=1/{rules['frame_interval']},scale=640:-2",
        "-y", pattern,
    ]
    try:
        subprocess.run(cmd, capture_output=True, timeout=rules["ffmpeg_timeout_seconds"] + 20)
    except Exception:  # noqa: BLE001
        return []
    return sorted(
        os.path.join(out_dir, n) for n in os.listdir(out_dir)
        if n.startswith("frame_") and n.endswith(".png")
    )


def audio_mean_db(url: str, rules: Dict[str, Any]) -> Optional[float]:
    info = probe_audio(url, rules)
    return info.get("mean_volume_db")


def probe_audio(url: str, rules: Dict[str, Any]) -> Dict[str, Any]:
    """音频实探：有没有音轨、什么编码、音量多大。

    老板 2026-12-23：「cctv4 播放是没有声音的」。画面能动不代表有声：
    ①可能根本没音轨；②可能有音轨但静音；③可能是 mp2/ac3 这种 **Android 不保证能解**
    的编码（官方保证的是 AAC/MP3/FLAC/Opus/Vorbis/AMR/PCM），手机解不了就是无声。
    """
    out: Dict[str, Any] = {"has_audio": False, "audio_codecs": [], "audio_channels": None,
                           "mean_volume_db": None, "max_volume_db": None}
    probe = [
        FFPROBE, "-v", "error", "-show_entries",
        "stream=codec_type,codec_name,channels", "-of", "csv=p=0", url,
    ]
    try:
        proc = subprocess.run(probe, capture_output=True, text=True,
                              timeout=rules["ffmpeg_timeout_seconds"])
        for line in (proc.stdout or "").splitlines():
            cols = [c.strip() for c in line.split(",")]
            if "audio" in cols:
                out["has_audio"] = True
                if cols and cols[0] not in out["audio_codecs"]:
                    out["audio_codecs"].append(cols[0])
                for c in cols[1:]:
                    if c.isdigit():
                        out["audio_channels"] = int(c)
                        break
    except Exception:  # noqa: BLE001
        pass
    cmd = [
        FFMPEG, "-hide_banner", "-loglevel", "info",
        "-rw_timeout", str(int(rules["ffmpeg_timeout_seconds"] * 1_000_000 // 2)),
        "-user_agent", UA, "-i", url,
        "-t", str(rules.get("audio_probe_seconds", 12)), "-af", "volumedetect", "-f", "null", "-",
    ]
    try:
        proc = subprocess.run(cmd, capture_output=True, text=True,
                              timeout=rules["ffmpeg_timeout_seconds"] + 20)
    except Exception:  # noqa: BLE001
        return out
    err = proc.stderr or ""
    if re.search(r"Stream #\d+[:\.]\d+.*: Audio", err):
        out["has_audio"] = True
    mean = re.search(r"mean_volume:\s*(-?[0-9.]+)\s*dB", err)
    peak = re.search(r"max_volume:\s*(-?[0-9.]+)\s*dB", err)
    if mean:
        out["mean_volume_db"] = float(mean.group(1))
    if peak:
        out["max_volume_db"] = float(peak.group(1))
    return out


_ocr_engine = None
_ocr_failed = False


def ocr_text(images: List[str]) -> str:
    """rapidocr（中文 OCR）读台标；装不上就返回空串，判定退成 unverified。"""
    global _ocr_engine, _ocr_failed
    if _ocr_failed or not images:
        return ""
    if _ocr_engine is None:
        try:
            from rapidocr_onnxruntime import RapidOCR  # noqa: PLC0415

            _ocr_engine = RapidOCR()
        except Exception:  # noqa: BLE001
            _ocr_failed = True
            return ""
    chunks: List[str] = []
    for img in images:
        try:
            result, _ = _ocr_engine(img)
        except Exception:  # noqa: BLE001
            continue
        for row in result or []:
            chunks.append(str(row[1]))
    return " ".join(chunks)


def frame_similarity(paths: List[str]) -> float:
    """首尾帧相似度：广告循环流翻来覆去就那几帧，直播不会。"""
    if len(paths) < 2:
        return 0.0
    try:
        import cv2  # noqa: PLC0415
        import numpy as np  # noqa: PLC0415

        a = cv2.imread(paths[0], cv2.IMREAD_GRAYSCALE)
        b = cv2.imread(paths[-1], cv2.IMREAD_GRAYSCALE)
        if a is None or b is None or a.shape != b.shape:
            return 0.0
        diff = np.abs(a.astype("int16") - b.astype("int16"))
        return float(1.0 - min(1.0, diff.mean() / 32.0))
    except Exception:  # noqa: BLE001
        return 0.0


# --------------------------------------------------------------- 台标 ↔ 频道

def channel_expectation(name: str, channel_id: str = "") -> Dict[str, Any]:
    clean = (name or "").strip()
    m = re.search(r"cctv[\s\-]*(\d{1,2})", clean.lower())
    expected_cctv = int(m.group(1)) if m else None
    satellite = next((s for s in SATELLITE_NAMES if s in clean), "")
    hints = []
    if channel_id:
        hints = NAME_HINTS.get(channel_id.lower(), [])
    elif expected_cctv:
        hints = NAME_HINTS.get(f"cctv{expected_cctv}", [])
    own = re.sub(r"^(CCTV[\-\s]*|央视)", "", clean, flags=re.IGNORECASE).strip()
    return {"cctv": expected_cctv, "satellite": satellite, "hints": hints, "own": own}


def _lcs_ratio(a: str, b: str) -> float:
    """最长公共子序列比例，用来兜 OCR 错字（风云剧场被读成「川云剧场」这种）。"""
    if not a or not b:
        return 0.0
    prev = [0] * (len(b) + 1)
    for i in range(1, len(a) + 1):
        cur = [0] * (len(b) + 1)
        for j in range(1, len(b) + 1):
            cur[j] = prev[j - 1] + 1 if a[i - 1] == b[j - 1] else max(prev[j], cur[j - 1])
        prev = cur
    return prev[len(b)] / max(len(a), len(b))


CJK_ONLY = re.compile(r"[\u4e00-\u9fa5]+")


def match_logo(ocr_text: str, expectation: Dict[str, Any]) -> Tuple[str, str]:
    """返回 (match|other|none, 说明)。OCR 读出台标但编号不同 = 错台，最狠的一条。"""
    text = (ocr_text or "").lower().replace("　", " ")
    text = NOISE_RE.sub(" ", text)
    found = [int(n) for n in CCTV_RE.findall(text)]
    expected = expectation.get("cctv")
    if expected is not None:
        if expected in found:
            return "match", f"台标 CCTV{expected}"
        if found:
            return "other", f"台标是 CCTV{found[0]}，不是 CCTV{expected}"
    sat = expectation.get("satellite") or ""
    if sat:
        if sat in ocr_text:
            return "match", f"台标 {sat}"
        others = [s for s in SATELLITE_NAMES if s in ocr_text and s != sat]
        if others:
            return "other", f"台标是 {others[0]}，不是 {sat}"
    for hint in expectation.get("hints") or []:
        if hint in (ocr_text or ""):
            return "match", f"栏目字样 {hint}"
    # 频道自己的名字近似出现在画面里（付费频道台标就是栏目名，不带 CCTV 编号）也算对上。
    own = expectation.get("own") or ""
    own_cjk = "".join(CJK_ONLY.findall(own))
    text_cjk = "".join(CJK_ONLY.findall(ocr_text or ""))
    if len(own_cjk) >= 2 and _lcs_ratio(own_cjk, text_cjk) >= 0.6:
        return "match", f"画面字样近似频道名 {own}"
    # 只有「频道标的是 CCTV-N」而画面读出别的 CCTV-N 才叫错台；
    # 付费频道挂着 CCTV 总标不算错。
    return "none", "读不出台标"


def decide(
    playlist: Playlist,
    second_signature: str,
    frames: int,
    similarity: float,
    ocr_text: str,
    expectation: Dict[str, Any],
    mean_db: Optional[float],
    rules: Dict[str, Any],
    audio: Optional[Dict[str, Any]] = None,
) -> Tuple[str, str]:
    """把各路信号合成一个判定（纯函数，单测盯的就是这个）。

    `audio` 是 `probe_audio()` 的结果（不传就只看 `mean_db`，旧口径不变）。
    顺序：错台 > 没声音（无音轨/静音/编码手机解不了）> 广告循环 > 未确认。
    """
    if not playlist.ok or frames == 0:
        return "unverified", "拉不通或抽不到帧"
    logo, why = match_logo(ocr_text, expectation)
    if logo == "other":
        return "wrong_channel", why

    # 音频闸门（老板 2026-12-23：「cctv4 播放是没有声音的」）——台标对了但听不见一样不能推。
    if audio is not None:
        if not audio.get("has_audio"):
            return "no_audio", "没有音轨（画面能动但手机听不到声）"
        codecs = [str(c).lower() for c in (audio.get("audio_codecs") or [])]
        allowed = [str(c).lower() for c in (rules.get("android_audio_codecs") or [])]
        if codecs and allowed and not any(c in allowed for c in codecs):
            return "bad_audio_codec", (
                f"音频编码 {'/'.join(codecs)} 不在 Android 保证支持的列表里（手机解不了 = 无声）"
            )
        level = audio.get("mean_volume_db")
        if level is not None and level <= float(rules["silence_mean_db"]):
            return "silent_audio", f"音轨存在但静音（mean {level} dB）"

    short_loop = (
        playlist.total_seconds > 0
        and playlist.total_seconds < float(rules["loop_max_seconds"])
        and bool(second_signature)
        and second_signature == playlist.loop_signature()
    )
    silent = mean_db is not None and mean_db <= float(rules["silence_mean_db"])
    if logo == "match":
        return "confirmed", why
    if short_loop and (similarity >= float(rules["frame_repeat_similarity"]) or silent or not ocr_text.strip()):
        return "ad_loop", f"短循环 {playlist.total_seconds:.0f}s 不推进 + 无台标"
    if short_loop:
        return "ad_loop", f"短循环 {playlist.total_seconds:.0f}s 段列表不推进"
    return "unverified", f"没读出台标（{why}）" + ("；音频接近静音" if silent else "")


# ------------------------------------------------------------------- 单条流

def verify_stream(url: str, name: str, channel_id: str, rules: Dict[str, Any], workdir: str) -> Dict[str, Any]:
    timeout = float(rules["http_timeout_seconds"])
    retries = int(rules.get("playlist_retries", 1))
    gap = float(rules.get("playlist_retry_gap_seconds", 2))
    body, err = http_get(url, timeout, retries, gap)
    text = (body or b"").decode("utf-8", "replace")
    playlist = parse_playlist(text)
    real_url = url
    if playlist.ok and playlist.is_master:
        real_url = pick_variant(text, url) or url
        body2, err2 = http_get(real_url, timeout)
        playlist = parse_playlist((body2 or b"").decode("utf-8", "replace"))
        err = err2 or err
    if not playlist.ok:
        return {"url": url, "verdict": "unverified", "reason": f"playlist: {err or playlist.error}",
                "frames": 0, "total_seconds": 0.0}

    time.sleep(float(rules["loop_recheck_gap_seconds"]))
    second_body, _ = http_get(real_url, timeout, retries, gap)
    second = parse_playlist((second_body or b"").decode("utf-8", "replace"))
    second_signature = second.loop_signature() if second.ok else ""

    frames = grab_frames(real_url, rules, workdir)
    similarity = frame_similarity(frames)
    text_ocr = ocr_text(frames) if rules.get("ocr", True) else ""
    audio = probe_audio(real_url, rules)
    mean_db = audio.get("mean_volume_db")
    expectation = channel_expectation(name, channel_id)
    verdict, reason = decide(playlist, second_signature, len(frames), similarity,
                             text_ocr, expectation, mean_db, rules, audio)
    for path in frames:
        try:
            os.remove(path)
        except OSError:
            pass
    return {
        "url": url,
        "verdict": verdict,
        "reason": reason,
        "frames": len(frames),
        "frame_similarity": round(similarity, 4),
        "total_seconds": round(playlist.total_seconds, 1),
        "segments": len(playlist.segments),
        "ocr_text": (text_ocr or "")[:200],
        "has_audio": audio.get("has_audio"),
        "audio_codecs": audio.get("audio_codecs"),
        "mean_volume_db": mean_db,
        "max_volume_db": audio.get("max_volume_db"),
    }


# --------------------------------------------------------------------- m3u

def load_m3u_channels(path: str) -> Tuple[List[str], List[Dict[str, Any]]]:
    header: List[str] = []
    channels: List[Dict[str, Any]] = []
    index: Dict[Tuple[str, str], Dict[str, Any]] = {}
    pending: Dict[str, str] = {}
    for raw in open(path, encoding="utf-8"):
        line = raw.strip()
        if line.startswith("#EXTINF"):
            attrs = dict(re.findall(r'([\w-]+)="([^"]*)"', line))
            # 标题在 EXTINF 行最后一个逗号后面（URL 里也可能有逗号，所以只切第一刀）。
            attrs["_title"] = line.split(",", 1)[1].strip() if "," in line else ""
            pending = attrs
            continue
        if line.startswith("#"):
            if not channels:
                header.append(raw.rstrip("\n"))
            continue
        if not pending:
            continue
        name = pending.get("tvg-name") or pending.get("_title") or ""
        key = (pending.get("tvg-id", ""), name)
        entry = index.get(key)
        if entry is None:
            entry = {"id": pending.get("tvg-id", ""), "name": name,
                     "group": pending.get("group-title", ""), "urls": []}
            index[key] = entry
            channels.append(entry)
        entry["urls"].append({"url": line, "source": pending.get("x-source", ""),
                              "rank": int(pending.get("x-rank", "99") or 99)})
        pending = {}
    return header, channels


def render_m3u(header: List[str], channels: List[Dict[str, Any]], note: str = "") -> str:
    out = list(header)
    if note:
        out.append(f"# {note}")
    for ch in channels:
        for rank, entry in enumerate(ch["urls"], start=1):
            attrs = f'#EXTINF:-1 tvg-id="{ch["id"]}" tvg-name="{ch["name"]}" group-title="{ch["group"]}"'
            if entry.get("source"):
                attrs += f' x-source="{entry["source"]}"'
            attrs += f' x-rank="{rank}",{ch["name"]}'
            out.append(attrs)
            out.append(entry["url"])
    return "\n".join(out) + "\n"


# --------------------------------------------------------------------- main

def render_markdown(report: Dict[str, Any], title: str = "直播内容真实性审计") -> str:
    """把报告渲成人看的清单（老板要的就是这份：哪个台是广告/错台/未确认）。"""
    verdict_cn = {
        "confirmed": "✅ 已验证（台标对得上、音频正常）",
        "wrong_channel": "❌ 错台（台标是别的台）",
        "ad_loop": "❌ 广告循环流",
        "no_audio": "❌ 没音轨（播放无声）",
        "silent_audio": "❌ 音轨静音（播放无声）",
        "bad_audio_codec": "❌ 音频编码手机解不了（播放无声）",
        "unverified": "⚠️ 未确认（拉不通/读不出台标）",
    }
    lines = [
        f"# {title}", "",
        f"- 规则：`tools/sources/content_rules.json`（loop<{report['rules']['loop_max_seconds']}s 不推进=广告；"
        "台标对不上=错台；判不出=未确认，不许当 alive）",
        f"- 抽到频道 **{report['channels_checked']}** 个、流 **{report['streams_checked']}** 条；"
        + " ".join(f"{verdict_cn.get(k, k)} {v} 条" for k, v in sorted(report["verdicts"].items())),
        "",
        "| 频道 | 判定 | 流 | 依据 |",
        "| --- | --- | --- | --- |",
    ]
    order = {"wrong_channel": 0, "ad_loop": 1, "unverified": 2, "confirmed": 3}
    for row in sorted(report["results"], key=lambda r: (order.get(r["verdict"], 9), str(r.get("channel")))):
        url = str(row.get("url", ""))
        audio = ""
        if row.get("audio_codecs"):
            audio = f" / 音频 {'/'.join(row['audio_codecs'])}"
            if row.get("mean_volume_db") is not None:
                audio += f" mean {row['mean_volume_db']}dB"
        elif row.get("has_audio") is False:
            audio = " / 无音轨"
        lines.append(
            f"| {row.get('channel','')} | {verdict_cn.get(row['verdict'], row['verdict'])} | "
            f"`{url[:64]}{'…' if len(url) > 64 else ''}` | {row.get('reason','')} "
            f"(段 {row.get('segments','-')} / {row.get('total_seconds','-')}s / OCR `{str(row.get('ocr_text',''))[:24]}`{audio}) |"
        )
    lines.append("")
    return "\n".join(lines) + "\n"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--m3u", required=True)
    ap.add_argument("--rules", default=DEFAULT_RULES)
    ap.add_argument("--out", default="", help="报告 json")
    ap.add_argument("--markdown", default="", help="同时渲一份人看的 md 清单")
    ap.add_argument("--only", default="", help="只验频道名/分组匹配这个正则的；不给就用规则里的 verify_names_regex")
    ap.add_argument("--all", action="store_true", help="全量验（不看 verify_names_regex，一轮要一个多小时）")
    ap.add_argument("--workers", type=int, default=6)
    ap.add_argument("--apply", action="store_true", help="把判死的流从 m3u 里剔掉（原地改写）")
    ap.add_argument("--cache", default="", help="判定缓存（url+台 -> verdict），避免每轮全量重抽")
    ap.add_argument("--limit", type=int, default=0, help="只验前 N 个频道（冒烟用）")
    args = ap.parse_args()

    rules = load_rules(args.rules)
    header, channels = load_m3u_channels(args.m3u)
    only_pattern = args.only
    if not only_pattern and not args.all:
        # 默认只验重点台（规则里配），其余靠缓存轮换：全量一轮比探线还贵。
        only_pattern = "|".join(rules.get("verify_names_regex") or [])
    only = re.compile(only_pattern, re.IGNORECASE) if only_pattern else None
    if only:
        targets = [c for c in channels if only.search(c["name"] or "") or only.search(c["group"] or "")]
    else:
        targets = channels
    if args.limit:
        targets = targets[: args.limit]

    cache: Dict[str, Dict[str, Any]] = {}
    if args.cache and os.path.isfile(args.cache):
        try:
            with open(args.cache, encoding="utf-8") as fh:
                cache = json.load(fh)
        except Exception:  # noqa: BLE001
            cache = {}
    ttl = float(rules["cache_hours"]) * 3600

    work_root = os.path.join(os.path.dirname(os.path.abspath(args.out or args.m3u)), "content_frames")
    os.makedirs(work_root, exist_ok=True)

    jobs: List[Tuple[Dict[str, Any], Dict[str, Any]]] = []
    results: List[Dict[str, Any]] = []
    for ch in targets:
        for entry in ch["urls"][: int(rules["max_urls_per_channel"])]:
            key = f'{ch["id"]}|{ch["name"]}|{entry["url"]}'
            hit = cache.get(key)
            if hit and time.time() - float(hit.get("at", 0)) < ttl:
                entry["verdict"] = hit["verdict"]
                entry["reason"] = hit.get("reason", "") + "（缓存判定）"
                results.append({"channel": ch["name"], "id": ch["id"], **entry})
                continue
            jobs.append((ch, entry))

    def run(job):
        ch, entry = job
        workdir = os.path.join(work_root, re.sub(r"[^A-Za-z0-9]", "_", entry["url"])[:60])
        out = verify_stream(entry["url"], ch["name"], ch["id"], rules, workdir)
        return ch, entry, out

    with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, args.workers)) as pool:
        for ch, entry, out in pool.map(run, jobs):
            entry["verdict"] = out["verdict"]
            entry["reason"] = out["reason"]
            cache[f'{ch["id"]}|{ch["name"]}|{entry["url"]}'] = {
                "verdict": out["verdict"], "reason": out["reason"], "at": time.time(),
            }
            results.append({"channel": ch["name"], "id": ch["id"], "group": ch["group"], **entry, **out})
            print(f'[{out["verdict"]:>12}] {ch["name"]:<18} {entry["url"][:70]} {out["reason"]}', flush=True)

    drop = set(rules["drop_verdicts"])
    dropped_urls = 0
    dropped_channels: List[str] = []
    if args.apply:
        for ch in channels:
            keep = []
            for entry in ch["urls"]:
                if entry.get("verdict") in drop:
                    dropped_urls += 1
                else:
                    keep.append(entry)
            ch["urls"] = keep
        kept_channels = []
        for ch in channels:
            if ch["urls"]:
                kept_channels.append(ch)
            else:
                dropped_channels.append(ch["name"])
        channels[:] = kept_channels
        with open(args.m3u, "w", encoding="utf-8") as fh:
            fh.write(render_m3u(
                header, channels,
                note=("content_gate dropped_urls=%d dropped_channels=%d (tools/sources/verify_live_content.py)"
                      % (dropped_urls, len(dropped_channels))),
            ))

    counts: Dict[str, int] = {}
    for r in results:
        counts[r["verdict"]] = counts.get(r["verdict"], 0) + 1
    report = {
        "rules": rules,
        "channels_checked": len(targets),
        "streams_checked": len(results),
        "verdicts": counts,
        "dropped_urls": dropped_urls,
        "dropped_channels": dropped_channels,
        "unverified_policy": rules["unverified_policy"],
        "results": results,
    }
    out_path = args.out or os.path.join(work_root, "content_report.json")
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    with open(out_path, "w", encoding="utf-8") as fh:
        json.dump(report, fh, ensure_ascii=False, indent=2)
        fh.write("\n")
    if args.cache:
        os.makedirs(os.path.dirname(os.path.abspath(args.cache)), exist_ok=True)
        with open(args.cache, "w", encoding="utf-8") as fh:
            json.dump(cache, fh, ensure_ascii=False, indent=2)
    if args.markdown:
        with open(args.markdown, "w", encoding="utf-8") as fh:
            fh.write(render_markdown(report, title=os.path.splitext(os.path.basename(args.markdown))[0]))
        print(f"CONTENT_MD -> {args.markdown}")
    print(f"CONTENT mode=live channels={len(targets)} streams={len(results)} "
          + " ".join(f"{k}={v}" for k, v in sorted(counts.items()))
          + (f" dropped_urls={dropped_urls} dropped_channels={len(dropped_channels)}" if args.apply else ""))
    print(f"CONTENT_REPORT -> {out_path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
