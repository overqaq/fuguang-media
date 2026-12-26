#!/usr/bin/env python3
"""音乐与漫画源稳定 ID 与名称归一化正本（与客户端 MusicKeys / MangaSourceIds 同口径）。

所有稳定 ID 严格遵循 `src-xxx` 语义规范，**绝不绑定 URL、绝不绑定站点域名**：
  1) 音乐 L1 源：`src-music-<canonical>`（如 `src-music-kugou`, `src-music-netease`,
     `src-music-gdstudio`, `src-music-meting-netease`, `src-music-meting-kugou`），
     新站由归一化站名算确定性哈希 `src-music-<sha1(norm)[:10]>`。
  2) 音乐 L2 洛雪脚本：`src-lx-<canonical>`（如 `src-lx-doubao`, `src-lx-jiexiang` 等），
     新脚本 `src-lx-<sha1(norm)[:10]>`。
  3) 音乐作品进度主键：`music_track_stable_key(title, artist)` —— 逐字镜像客户端
     `MusicKeys.stableKey(title, artist)`（`normalize(title)::normalize(artist)`），
     完全不绑源 ID / URL / 域名，换源/换域名/剔死站用户收藏与历史 100% 不受影响。
  4) 漫画源：`src-manga-<canonical>`（如 `src-manga-copymanga`, `src-manga-zaimanhua`,
     `src-manga-dm5`, `src-manga-manben`, `src-manga-woimh`, `src-manga-1kkk`,
     `src-manga-goda` 等），新站 `src-manga-<sha1(norm)[:10]>`。
  5) 漫画进度存储键：`manga_storage_source_id(source_id)` —— 绑定稳定源 ID（并兼容
     存量 `manga-copymanga` <-> `src-manga-copymanga`），不绑域名/镜像 URL，
     换镜像或改 `api_base` 时 Room 书架/进度/历史 100% 不受影响。
"""
from __future__ import annotations

import hashlib
import os
import re
import sys
import unicodedata
from typing import Dict, Optional

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import vod_identity  # noqa: E402

_BRACKET_RE = re.compile(r"[\[\(（【][^\]\)）】]*[\]\)）】]")
_SEP_RE = re.compile(r"[\s\-_./·、,，:：;；'\"“”‘’]+")
_MUSIC_KEY_STRIP_RE = re.compile(r"[\s\-_·、,，.。!！?？'\"()（）\[\]【】]+")
_LINE_SUFFIX_RE = re.compile(r"(?:线路\d+|\d+号?站|v\d+(?:\.\d+)*|\d+)$")

_MUSIC_SUFFIXES = (
    "音乐直连", "直连源", "直连", "音乐台", "音乐源", "音乐网", "音乐",
    "聚合音源", "公益版", "音源", "接口", "脚本", "备用", "镜像", "主站", "备站",
)
_MANGA_SUFFIXES = (
    "漫画站", "漫画网", "漫画", "主站", "备站", "备用", "镜像", "线路",
)

CANONICAL_MUSIC_SLUGS: Dict[str, str] = {
    "酷狗": "src-music-kugou",
    "网易云": "src-music-netease",
    "网易": "src-music-netease",
    "gd": "src-music-gdstudio",
    "gdstudio": "src-music-gdstudio",
    "meting聚合网易": "src-music-meting-netease",
    "meting网易": "src-music-meting-netease",
    "meting聚合酷狗": "src-music-meting-kugou",
    "meting酷狗": "src-music-meting-kugou",
}

LEGACY_MUSIC_ID_MAP: Dict[str, str] = {
    "m-kugou": "src-music-kugou",
    "m-netease": "src-music-netease",
    "m-gdstudio": "src-music-gdstudio",
    "m-meting-netease": "src-music-meting-netease",
    "m-meting-kugou": "src-music-meting-kugou",
}

CANONICAL_LX_SLUGS: Dict[str, str] = {
    "豆包定制": "src-lx-doubao",
    "豆包": "src-lx-doubao",
    "杰翔": "src-lx-jiexiang",
    "轻量": "src-lx-qingliang",
    "溯音": "src-lx-suyin",
    "hywmusic": "src-lx-hyw",
    "hyw": "src-lx-hyw",
    "聚合api": "src-lx-juhe",
    "聚合": "src-lx-juhe",
    "星海": "src-lx-xinghai",
    "星澜": "src-lx-xinglan",
}

LEGACY_LX_ID_MAP: Dict[str, str] = {
    "doubao": "src-lx-doubao",
    "jiexiang": "src-lx-jiexiang",
    "qingliang": "src-lx-qingliang",
    "suyin": "src-lx-suyin",
    "hyw": "src-lx-hyw",
    "juhe": "src-lx-juhe",
    "xinghai": "src-lx-xinghai",
    "xinglan": "src-lx-xinglan",
}

CANONICAL_MANGA_SLUGS: Dict[str, str] = {
    "拷贝": "src-manga-copymanga",
    "copymanga": "src-manga-copymanga",
    "再": "src-manga-zaimanhua",
    "再漫画": "src-manga-zaimanhua",
    "zaimanhua": "src-manga-zaimanhua",
    "漫本": "src-manga-manben",
    "manben": "src-manga-manben",
    "动漫屋": "src-manga-dm5",
    "dm5": "src-manga-dm5",
    "我爱": "src-manga-woimh",
    "我爱漫画": "src-manga-woimh",
    "极速": "src-manga-1kkk",
    "极速漫画": "src-manga-1kkk",
    "goda": "src-manga-goda",
    "goda漫画": "src-manga-goda",
    "瓜子": "src-manga-guazi",
    "瓜子漫画": "src-manga-guazi",
    "泰拉记事社": "src-manga-terrahistoricus",
}

LEGACY_MANGA_ID_MAP: Dict[str, str] = {
    "manga-copymanga": "src-manga-copymanga",
}

_SAFE_SRC_ID_RE = re.compile(r"^src-[a-z0-9][a-z0-9-]{1,48}$")


_EXTRA_TRAD_TO_SIMP = str.maketrans({
    "貝": "贝", "書": "书", "館": "馆", "頂": "顶", "紳": "绅", "漢": "汉",
    "機": "机", "極": "极", "樂": "乐", "網": "网", "藝": "艺", "術": "术",
})


def _to_simp(text: str) -> str:
    return text.translate(vod_identity._TRAD_TO_SIMP).translate(_EXTRA_TRAD_TO_SIMP)


def is_url_or_domain_bound_id(source_id: str) -> bool:
    return vod_identity.is_url_or_domain_bound_id(source_id)


def normalize_music_source_name(name: str) -> str:
    """归一化音乐源品牌名（保留 Meting 括号内的平台区分，如 网易/酷狗）。"""
    raw = _to_simp(unicodedata.normalize("NFKC", str(name or "")).lower())
    # 特例：Meting聚合(网易) 与 Meting聚合(酷狗) 必须保留括号内平台词，不能误合并！
    if "meting" in raw:
        s = _SEP_RE.sub("", raw).replace("(", "").replace(")", "").replace("（", "").replace("）", "")
        return s.strip()
    s = _BRACKET_RE.sub("", raw)
    s = _SEP_RE.sub("", s).strip()
    changed = True
    while changed:
        changed = False
        m = _LINE_SUFFIX_RE.search(s)
        if m and m.start() > 0:
            s = s[: m.start()]
            changed = True
            continue
        for suffix in _MUSIC_SUFFIXES:
            if s.endswith(suffix) and len(s) > len(suffix):
                s = s[: -len(suffix)]
                changed = True
                break
    return s or _SEP_RE.sub("", raw).strip()


def stable_music_source_id(name: str, existing_id: Optional[str] = None) -> str:
    """生成音乐 L1 源的稳定 ID（`src-music-*`，不绑 URL/域名）。"""
    eid = str(existing_id or "").strip().lower()
    if eid in LEGACY_MUSIC_ID_MAP:
        return LEGACY_MUSIC_ID_MAP[eid]
    norm = normalize_music_source_name(name)
    if norm in CANONICAL_MUSIC_SLUGS:
        return CANONICAL_MUSIC_SLUGS[norm]
    if eid and _SAFE_SRC_ID_RE.match(eid) and not is_url_or_domain_bound_id(eid):
        return eid
    seed = norm or "unnamed"
    return f"src-music-{hashlib.sha1(seed.encode('utf-8')).hexdigest()[:10]}"


def normalize_lx_script_name(name: str) -> str:
    raw = _to_simp(unicodedata.normalize("NFKC", str(name or "")).lower())
    s = _BRACKET_RE.sub("", raw)
    s = _SEP_RE.sub("", s).strip()
    changed = True
    while changed:
        changed = False
        m = _LINE_SUFFIX_RE.search(s)
        if m and m.start() > 0:
            s = s[: m.start()]
            changed = True
            continue
        for suffix in _MUSIC_SUFFIXES:
            if s.endswith(suffix) and len(s) > len(suffix):
                s = s[: -len(suffix)]
                changed = True
                break
    return s or _SEP_RE.sub("", raw).strip()


def stable_lx_script_id(name: str, existing_id: Optional[str] = None) -> str:
    """生成音乐 L2 洛雪脚本的稳定 ID（`src-lx-*`，不绑 URL/域名）。"""
    eid = str(existing_id or "").strip().lower()
    if eid in LEGACY_LX_ID_MAP:
        return LEGACY_LX_ID_MAP[eid]
    norm = normalize_lx_script_name(name)
    if norm in CANONICAL_LX_SLUGS:
        return CANONICAL_LX_SLUGS[norm]
    if eid and _SAFE_SRC_ID_RE.match(eid) and not is_url_or_domain_bound_id(eid):
        return eid
    seed = norm or "unnamed"
    return f"src-lx-{hashlib.sha1(seed.encode('utf-8')).hexdigest()[:10]}"


def normalize_manga_source_name(name: str) -> str:
    """归一化漫画源品牌名（繁简归一、去括号线路标注、去常见后缀）。"""
    raw = _to_simp(unicodedata.normalize("NFKC", str(name or "")).lower())
    s = _BRACKET_RE.sub("", raw)
    s = _SEP_RE.sub("", s).strip()
    if s in CANONICAL_MANGA_SLUGS:
        return s
    changed = True
    while changed:
        changed = False
        m = _LINE_SUFFIX_RE.search(s)
        if m and m.start() > 0 and s[: m.start()] not in ("dm", ""):
            s = s[: m.start()]
            changed = True
            continue
        for suffix in _MANGA_SUFFIXES:
            if s.endswith(suffix) and len(s) > len(suffix):
                stem = s[: -len(suffix)]
                if stem in ("再", "我爱", "极速", "瓜子"):
                    # 保留辨识度（如「再漫画」「我爱漫画」）
                    break
                s = stem
                changed = True
                break
    return s or _SEP_RE.sub("", raw).strip()


def stable_manga_source_id(name: str, existing_id: Optional[str] = None) -> str:
    """生成漫画源条目的稳定 ID（`src-manga-*`，不绑 URL/域名）。"""
    eid = str(existing_id or "").strip().lower()
    if eid in LEGACY_MANGA_ID_MAP:
        return LEGACY_MANGA_ID_MAP[eid]
    norm = normalize_manga_source_name(name)
    if norm in CANONICAL_MANGA_SLUGS:
        return CANONICAL_MANGA_SLUGS[norm]
    if eid and _SAFE_SRC_ID_RE.match(eid) and not is_url_or_domain_bound_id(eid):
        return eid
    seed = norm or "unnamed"
    return f"src-manga-{hashlib.sha1(seed.encode('utf-8')).hexdigest()[:10]}"


def music_track_stable_key(title: str, artist: str) -> str:
    """镜像客户端 MusicKeys.stableKey(title, artist)，不绑任何源 ID 或 URL。"""
    t = _MUSIC_KEY_STRIP_RE.sub("", str(title or "").strip().lower())
    a = _MUSIC_KEY_STRIP_RE.sub("", str(artist or "").strip().lower())
    return f"{t}::{a}"


def manga_storage_source_id(source_id: str) -> str:
    """镜像客户端 MangaSourceIds.storageId(sourceId)：兼容历史 manga-copymanga 与 src-manga-copymanga。"""
    sid = str(source_id or "").strip().lower()
    if sid in ("manga-copymanga", "src-manga-copymanga"):
        return "manga-copymanga"
    return sid
