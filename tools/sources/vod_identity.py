#!/usr/bin/env python3
"""影视源稳定 ID 与名称归一化正本（与客户端 TitleNormalizer.kt 同口径）。

两层稳定 ID，均**不绑 URL、不绑站点域名**：
  1) 影视源/站点条目稳定 ID (`stable_vod_source_id`)：
     绑定归一化站点品牌名（去后缀/括号/线路号），不绑域名和接口路径。
     同一站换域名（如 hongniuzy2.com -> hongniuzy3.com）或多镜子合并进 urls[]，
     条目 ID 严格不变，保证 home.sections[].source、VodSourcePrefs、排序缓存不漂。
  2) 影视作品内容稳定 ID (`vod_content_stable_id` / `vod_episode_stable_id`)：
     逐字镜像客户端 `app/src/main/java/com/fanqie/media/vod/TitleNormalizer.kt`：
       stableKey  = sha1(f"{category}|{norm_title}|{year or ''}")[:12]
       episodeKey = sha1(f"{category}|{norm_title}|{year or ''}|{index}")[:12]
     客户端播放进度（Room `history(category_id, stable_key)`）与收藏
     （`favorite(category_id, stable_key)`）只认此 ID，不绑源 ID/URL/域名，
     因此换源、合并多站、剔除死站时用户已看进度和记录 100% 不受影响。
"""
from __future__ import annotations

import hashlib
import re
import unicodedata
from typing import Dict, Optional, Tuple

# 已知站点归一化品牌名 -> 规范稳定 ID（兼容存量客户端 VodSourcePrefs / home.sections）
CANONICAL_VOD_SOURCE_SLUGS: Dict[str, str] = {
    "魔都": "src-modu",
    "金鹰": "src-jinying",
    "红牛": "src-hongniu",
    "无尽": "src-wujin",
    "百度云": "src-baidu",
    "百度": "src-baidu",
    "极速": "src-jisu",
    "西瓜": "src-xigua",
    "暴风": "src-baofeng",
    "光速": "src-guangsu",
    # 12-26 网站打包成源一期（Mac 国内直连实测入选，见 outputs/evidence/vod_pipeline_20261226/）
    "非凡": "src-ffzy",
    "量子": "src-liangzi",
    "360": "src-360",
    # 12-26 网站 API 化解析器一期（HTML 影视站网关 /v1/vod/site/<slug>/）
    "独播库": "src-duboku",
    "可可": "src-keke",
    "努努": "src-nnyy",
    "努努影院": "src-nnyy",
}

_TRAD_TO_SIMP = str.maketrans({
    "頻": "频", "視": "视", "衛": "卫", "臺": "台", "灣": "湾", "東": "东",
    "廣": "广", "電": "电", "劇": "剧", "綜": "综", "藝": "艺", "紀": "纪",
    "實": "实", "際": "际", "聞": "闻", "農": "农", "業": "业", "軍": "军",
    "兒": "儿", "動": "动", "畫": "画", "華": "华", "國": "国", "語": "语",
    "樂": "乐", "點": "点", "時": "时", "間": "间", "開": "开", "關": "关",
    "雲": "云", "龍": "龙", "鳳": "凤", "線": "线", "網": "网", "體": "体",
    "財": "财", "經": "经", "戲": "戏", "錄": "录", "場": "场", "標": "标",
    "測": "测", "備": "备", "萬": "万", "峽": "峡", "縣": "县", "陽": "阳",
    "陰": "阴", "寧": "宁", "遼": "辽", "蘇": "苏", "滬": "沪", "粵": "粤",
    "閩": "闽", "贛": "赣", "陝": "陕", "貴": "贵", "慶": "庆", "資": "资",
    "源": "源", "採": "采", "集": "集", "無": "无", "盡": "尽", "極": "极",
    "風": "风", "鷹": "鹰",
})

_BRACKET_RE = re.compile(r"[\[\(（【][^\]\)）】]*[\]\)）】]")
_SEP_RE = re.compile(r"[\s\-_./·、,，:：;；'\"“”‘’]+")
_VOD_SOURCE_SUFFIXES = (
    "资源站", "资源网", "资源", "采集站", "采集网", "采集",
    "影视站", "影视网", "影视", "maccms", "api", "zy",
    "主站", "备站", "备用", "镜像",
)
_LINE_NUM_SUFFIX_RE = re.compile(r"(?:线路\d+|\d+号?站|v\d+|\d+)$")
_SAFE_SLUG_ID_RE = re.compile(r"^(?:src|vod-src)-[a-z0-9][a-z0-9-]{1,48}$")
_URL_OR_DOMAIN_RE = re.compile(
    r"(?:://|/|\.(?:com|cn|net|org|tv|xyz|cc|io|top|vip|me|la|app|info|biz|co|uk|hk|tw)\b|\b\d{1,3}(?:\.\d{1,3}){3}\b)",
    re.IGNORECASE,
)

# --- 客户端 ChannelNormalizer / TitleNormalizer 逐字镜像 ---
_QUALITY_SUFFIXES = (
    "超高清", "高清版", "高清", "超清", "蓝光", "標清", "标清", "流畅", "流暢",
    "4k", "8k", "uhd", "fhd", "hd", "sd", "1080p", "1080i", "720p", "576p",
    "480p", "360p", "h265", "hevc", "直播", "在線", "在线", "測試", "测试",
    "備用", "备用", "频道", "頻道",
)
_SEASON_SUFFIX_RE = re.compile(
    r"(?:第[一二三四五六七八九十百零〇两\d]+季|season\d+|s\d{1,2})$",
    re.IGNORECASE,
)
_YEAR_SUFFIX_RE = re.compile(r"(?:19|20)\d{2}$")
_FOUR_DIGIT_YEAR_RE = re.compile(r"^\d{4}$")


def normalize_vod_source_name(name: str) -> str:
    """将采集站显示名归一化为品牌核心键（用于同名合并与稳定 ID 生成）。"""
    raw = unicodedata.normalize("NFKC", str(name or "")).lower().translate(_TRAD_TO_SIMP)
    s = _BRACKET_RE.sub("", raw)
    s = _SEP_RE.sub("", s).strip()
    changed = True
    while changed:
        changed = False
        m = _LINE_NUM_SUFFIX_RE.search(s)
        if m and m.start() > 0:
            s = s[: m.start()]
            changed = True
            continue
        for suffix in _VOD_SOURCE_SUFFIXES:
            if s.endswith(suffix) and len(s) > len(suffix):
                s = s[: -len(suffix)]
                changed = True
                break
    if not s:
        s = _SEP_RE.sub("", raw).strip()
    return s


def is_url_or_domain_bound_id(source_id: str) -> bool:
    """判断 ID 是否错误地绑定了 URL、路径或站点域名。"""
    sid = str(source_id or "").strip()
    if not sid:
        return True
    return bool(_URL_OR_DOMAIN_RE.search(sid))


def stable_vod_source_id(name: str, existing_id: Optional[str] = None) -> str:
    """生成影视源条目的稳定 ID（不绑 URL、不绑站点域名）。

    优先级：
      1. 归一化站名命中规范品牌表 `CANONICAL_VOD_SOURCE_SLUGS` -> 返回规范 slug
         （例如「红牛资源」「红牛采集」「红牛资源(2站)」均稳定映射到 `src-hongniu`）。
      2. 已有 `existing_id` 是合法语义 slug（`src-*` / `vod-src-*` 且不含 URL/域名）
         -> 沿用该稳定 ID。
      3. 兜底 -> 仅由归一化站名算确定性哈希 `vod-src-<sha1(norm)[:10]>`。
    """
    norm = normalize_vod_source_name(name)
    if norm in CANONICAL_VOD_SOURCE_SLUGS:
        return CANONICAL_VOD_SOURCE_SLUGS[norm]
    eid = str(existing_id or "").strip().lower()
    if eid and _SAFE_SLUG_ID_RE.match(eid) and not is_url_or_domain_bound_id(eid):
        return eid
    seed = norm or "unnamed"
    digest = hashlib.sha1(seed.encode("utf-8")).hexdigest()[:10]
    return f"vod-src-{digest}"


def _normalize_channel_like(raw: str) -> str:
    """镜像客户端 ChannelNormalizer.normalize()（影视片名共用）。"""
    s = unicodedata.normalize("NFKC", str(raw or "")).lower().translate(_TRAD_TO_SIMP)
    s = _BRACKET_RE.sub("", s)
    s = _SEP_RE.sub("", s)
    changed = True
    while changed:
        changed = False
        for suffix in _QUALITY_SUFFIXES:
            if s.endswith(suffix) and len(s) > len(suffix):
                stem = s[: -len(suffix)]
                if suffix in ("4k", "8k") and re.match(r"^cctv\d*$", stem):
                    continue
                s = stem
                changed = True
                break
    return s.strip()


def normalize_vod_title(raw_title: str) -> str:
    """镜像客户端 TitleNormalizer.normalize()。"""
    text = _normalize_channel_like(raw_title)
    while True:
        nxt = _SEASON_SUFFIX_RE.sub("", text)
        if nxt == text:
            break
        text = nxt
    return text.strip()


def parse_vod_title(
    raw_title: str,
    year_hint: Optional[object] = None,
    category: str = "movie",
) -> Tuple[str, Optional[int], str]:
    """镜像客户端 TitleNormalizer.parse()，返回 (norm_title, year, stable_key)。"""
    title = normalize_vod_title(raw_title) or str(raw_title or "").strip().lower()
    hint_str = "" if year_hint is None else str(year_hint).strip()
    year: Optional[int] = int(hint_str) if _FOUR_DIGIT_YEAR_RE.match(hint_str) else None
    changed = True
    while changed:
        changed = False
        m_season = _SEASON_SUFFIX_RE.search(title)
        if m_season and m_season.start() > 0:
            title = title[: m_season.start()]
            changed = True
            continue
        m_year = _YEAR_SUFFIX_RE.search(title)
        if m_year:
            stripped = title[: m_year.start()]
            if stripped.strip():
                if year is None:
                    year = int(m_year.group(0))
                title = stripped
                changed = True
    if not title.strip():
        title = "untitled"
    return title, year, vod_content_stable_id(category, title, year)


def vod_content_stable_id(category: str, norm_title: str, year: Optional[int] = None) -> str:
    """镜像客户端 TitleNormalizer.stableKey(category, title, year)。"""
    payload = f"{category}|{norm_title}|{'' if year is None else year}"
    return hashlib.sha1(payload.encode("utf-8")).hexdigest()[:12]


def vod_episode_stable_id(
    category: str, norm_title: str, year: Optional[int], index: int
) -> str:
    """镜像客户端 TitleNormalizer.episodeKey(category, title, year, index)。"""
    payload = f"{category}|{norm_title}|{'' if year is None else year}|{index}"
    return hashlib.sha1(payload.encode("utf-8")).hexdigest()[:12]
