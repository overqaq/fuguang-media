#!/usr/bin/env python3
"""浮光收源流水线 · 通用规范化层（norm）—— S1 与 S11 共用同一套规则。

本模块把端上既有的频道名归一逻辑（``app/src/main/java/com/fanqie/media/
core/ChannelNormalizer.kt``）抽成服务端可复用件，并补上 S1 需要、S11
（EPG 免费兜底）同样会用到的另外三件事：

1. :func:`url_key` / :func:`is_internal_only`
   —— URL 去重指纹（``http://`` 与 ``https://`` 同一 URL 折叠为 1，其余
   host:port/path/query/``{{令牌}}`` 原样保留）与「内网专用」标记。
2. :func:`classify`
   —— 分类归一（央视 / 卫视 / 地方 / 港澳台 / 其他 五类）。
3. :func:`align_tvg_id`
   —— 与浮光现有 340 频道表做**结构性归一后的精确匹配**对齐，对不上返回
   空串：不猜、不做模糊匹配、不建人工别名表（任务书 R3「对不上留空、不猜」）。

S11 复用点：:func:`display_name_key` 只做 EPG display-name 的基础规范化
（去空格 / 全半角统一 / 繁简统一 / 去「频道」类后缀），与流水线四格约束
11③「不建人工别名映射表」一致；S11 拿它对 EPG ``<display-name>`` 求同。

设计约束：纯标准库、纯函数、无 I/O、无全局可变状态，Python 3.8+ 可 import
（VPS 与开发机共用；S1 不引入第三方依赖）。

命名说明：:func:`channel_key` 与 Kotlin ``ChannelNormalizer.normalize()``
逐条对齐（含 ``CCTV-5+`` 保留 ``+``、``CCTV-4K`` 不剥 ``4k`` 两条特例），
改动这里等于改端上口径，需同步 Kotlin 侧。
"""

from __future__ import annotations

import re
import unicodedata
from typing import Dict, Iterable, Mapping, Tuple

# ---------------------------------------------------------------- 分类常量

#: 分类归一后的五个类，顺序即报表 / 产出里的展示顺序。
CATEGORIES: Tuple[str, ...] = ("央视", "卫视", "地方", "港澳台", "其他")

#: 非 http(s) 的直播协议：rtmp 可公网播放；rtp/rtsp/udp 多为内网/组播。
NON_HTTP_SCHEMES: Tuple[str, ...] = ("rtmp", "rtsp", "rtp", "udp")

#: 繁 -> 简。只覆盖电视/节目单常见字，不追求全量 OpenCC。
#: 与 ``ChannelNormalizer.kt`` 的 map 对齐，并补 EPG display-name 需要的字。
TRAD_TO_SIMP = str.maketrans({
    "頻": "频", "視": "视", "衛": "卫", "衞": "卫", "臺": "台", "灣": "湾",
    "東": "东", "廣": "广", "電": "电", "劇": "剧", "綜": "综", "藝": "艺",
    "紀": "纪", "實": "实", "際": "际", "聞": "闻", "農": "农", "業": "业",
    "軍": "军", "兒": "儿", "動": "动", "畫": "画", "華": "华", "國": "国",
    "語": "语", "樂": "乐", "點": "点", "時": "时", "間": "间", "開": "开",
    "關": "关", "雲": "云", "龍": "龙", "鳳": "凤", "線": "线", "網": "网",
    "體": "体", "財": "财", "經": "经", "戲": "戏", "錄": "录", "場": "场",
    "標": "标", "測": "测", "備": "备", "萬": "万", "峽": "峡", "縣": "县",
    "陽": "阳", "陰": "阴", "寧": "宁", "遼": "辽", "蘇": "苏", "滬": "沪",
    "粵": "粤", "閩": "闽", "贛": "赣", "陝": "陕", "貴": "贵", "慶": "庆",
    "訊": "讯", "財": "财", "電": "电", "劇": "剧", "聞": "闻", "報": "报",
    "紙": "纸", "環": "环", "球": "球", "亞": "亚", "歐": "欧", "美": "美",
    "韓": "韩", "陸": "陆", "黃": "黄", "河": "河", "漢": "汉", "鄉": "乡",
    "村": "村", "鎮": "镇", "區": "区", "號": "号", "廳": "厅", "樓": "楼",
    "園": "园", "場": "场", "館": "馆", "圖": "图", "書": "书", "館": "馆",
    "課": "课", "堂": "堂", "學": "学", "習": "习", "師": "师", "範": "范",
    "營": "营", "銷": "销", "購": "购", "買": "买", "賣": "卖", "貨": "货",
    "價": "价", "錢": "钱", "銀": "银", "鐵": "铁", "車": "车", "機": "机",
    "飛": "飞", "場": "场", "陽": "阳", "陰": "阴", "霧": "雾", "霾": "霾",
})

# 端上 ChannelNormalizer 的同一份后缀表（顺序有意义：先长后短）。
QUALITY_SUFFIXES = (
    "超高清", "高清版", "高清", "超清", "蓝光", "標清", "标清", "流畅", "流暢",
    "4k", "8k", "uhd", "fhd", "hd", "sd", "1080p", "1080i", "720p", "576p",
    "480p", "360p", "h265", "hevc", "直播", "在線", "在线", "測試", "测试",
    "備用", "备用", "频道", "頻道",
)

# CCTV 台名描述后缀：CCTV-1综合 / CCTV1综合 -> cctv1。
CCTV_DESCRIPTORS = (
    "综合", "綜合", "财经", "財經", "综艺", "綜藝", "体育赛事", "体育", "體育",
    "电影", "電影", "电视剧", "電視劇", "纪录", "紀錄", "科教", "戏曲", "戲曲",
    "社会与法", "社會與法", "新闻", "新聞", "少儿", "少兒", "音乐", "音樂",
    "农业", "農業", "军事", "軍事", "中文国际", "中文國際", "外语", "外語",
    "奧林匹克", "奥林匹克",
)

# 与 ChannelNormalizer.kt 完全一致的别名表（端上既有口径，不是本轮新加的猜名）。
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

BRACKET_RE = re.compile(r"[\[\(（【][^\]\)）】]*[\]\)）】]")
# 注意：不含 '+'，否则 CCTV-5+ 会被并成 cctv5。
SEPARATOR_RE = re.compile(r"[\s\-_./·、,，:：;；'\"“”‘’]+")
CCTV_PREFIX_RE = re.compile(r"^cctv\d+")
BARE_CCTV_RE = re.compile(r"^cctv\d*$")
SCHEME_RE = re.compile(r"^([A-Za-z][A-Za-z0-9+.\-]*)://")
HOST_RE = re.compile(r"^[^/]+")

#: EPG display-name 基础规范化要去掉的「频道」类后缀。
DISPLAY_SUFFIXES = ("频道", "頻道", "电视台", "電視台", "台")

# 港澳台判据（在 卫视/地方 之前判定：凤凰卫视、香港卫视这类归港澳台）。
HMT_WORDS = (
    "香港", "澳门", "澳門", "台湾", "臺灣", "港台", "港澳", "凤凰", "鳳凰",
    "翡翠", "明珠", "tvb", "无线", "無線", "亚视", "亞視", "中天", "东森",
    "東森", "三立", "民视", "民視", "台视", "台視", "华视", "華視", "中视",
    "中視", "八大", "纬来", "緯來", "靖天", "龙华", "龍華", "寰宇", "澳视",
    "澳視", "莲花", "蓮花", "hoy", "viutv", "tvbs", "非凡", "大爱", "大愛",
    "人间", "人間", "公视", "公視", "美亚", "美亞", "now", "港视", "港視",
)

# 地方台判据：省级行政区 + 主要城市名（卫视已在前面单独判走）。
LOCAL_WORDS = (
    "北京", "天津", "上海", "重庆", "重慶", "河北", "山西", "辽宁", "遼寧",
    "吉林", "黑龙江", "黑龍江", "江苏", "江蘇", "浙江", "安徽", "福建", "江西",
    "山东", "山東", "河南", "湖北", "湖南", "广东", "廣東", "海南", "四川",
    "贵州", "貴州", "云南", "雲南", "陕西", "陝西", "甘肃", "甘肅", "青海",
    "内蒙古", "內蒙古", "广西", "廣西", "西藏", "宁夏", "寧夏", "新疆",
    "深圳", "广州", "廣州", "杭州", "南京", "苏州", "蘇州", "武汉", "武漢",
    "成都", "西安", "沈阳", "瀋陽", "大连", "大連", "青岛", "青島", "厦门",
    "廈門", "福州", "长沙", "長沙", "郑州", "鄭州", "济南", "濟南", "昆明",
    "合肥", "南昌", "南宁", "南寧", "贵阳", "貴陽", "兰州", "蘭州", "太原",
    "石家庄", "石家莊", "哈尔滨", "哈爾濱", "长春", "長春", "呼和浩特",
    "乌鲁木齐", "烏魯木齊", "拉萨", "拉薩", "银川", "銀川", "西宁", "西寧",
    "海口", "三亚", "三亞", "东莞", "東莞", "佛山", "无锡", "無錫", "常州",
    "宁波", "寧波", "温州", "溫州", "徐州", "扬州", "揚州", "南通", "洛阳",
    "洛陽", "襄阳", "襄陽", "宜昌", "株洲", "湘潭", "衡阳", "衡陽", "赣州",
    "贛州", "泉州", "漳州", "莆田", "珠海", "中山", "惠州", "汕头", "汕頭",
    "江门", "江門", "湛江", "绵阳", "綿陽", "德阳", "德陽", "宜宾", "宜賓",
    "遵义", "遵義", "柳州", "桂林", "鞍山", "抚顺", "撫順", "地方", "城市",
)

#: 内网 / 组播地址段（这类条目对公网必然不可播，标记不判死）。
_PRIVATE_HOST_RE = re.compile(
    r"^(?:10\.|127\.|169\.254\.|192\.168\.|172\.(?:1[6-9]|2\d|3[01])\.|::1|fe80:)"
)
_MULTICAST_RE = re.compile(r"^(?:22[4-9]|23\d)\.", re.ASCII)
_UDP_PATH_RE = re.compile(r"/(?:udp|rtp)/\d{1,3}(?:\.\d{1,3}){3}", re.ASCII)


# ---------------------------------------------------------------- 基础折叠


def fold_width(text: str) -> str:
    """全角 -> 半角（NFKC），顺带折叠兼容字符（①②、™ 等）。"""
    return unicodedata.normalize("NFKC", text or "")


def to_simplified(text: str) -> str:
    """繁 -> 简（只覆盖电视/节目单常见字）。"""
    return (text or "").translate(TRAD_TO_SIMP)


def display_name_key(name: str) -> str:
    """EPG 用的 display-name 基础规范化（S11 复用同一函数）。

    步骤：NFKC 全半角统一 -> 小写 -> 繁简统一 -> 去括号补充 -> 去分隔符
    -> 去掉「频道 / 电视台 / 台」后缀。**不建人工别名表**。
    """
    s = fold_width(name).strip().lower()
    s = to_simplified(s)
    s = BRACKET_RE.sub("", s)
    s = SEPARATOR_RE.sub("", s)
    for suffix in DISPLAY_SUFFIXES:
        if s.endswith(suffix) and len(s) > len(suffix):
            s = s[: -len(suffix)]
            break
    return s.strip()


def channel_key(name: str) -> str:
    """端上口径的频道身份键（mirror ``ChannelNormalizer.normalize``）。"""
    s = fold_width(name).strip().lower()
    s = to_simplified(s)
    s = BRACKET_RE.sub("", s)
    s = SEPARATOR_RE.sub("", s)

    changed = True
    while changed:
        changed = False
        for suffix in QUALITY_SUFFIXES:
            if s.endswith(suffix) and len(s) > len(suffix):
                stem = s[: -len(suffix)]
                # CCTV-4K / CCTV-8K 是台名，不是 CCTV 的画质后缀。
                if suffix in ("4k", "8k") and BARE_CCTV_RE.match(stem):
                    continue
                s = stem
                changed = True
                break
        if changed:
            continue
        # CCTV-1综合 / CCTV1综合 -> cctv1；CCTV-5+ 保持独立。
        if CCTV_PREFIX_RE.match(s):
            for descriptor in CCTV_DESCRIPTORS:
                if s.endswith(descriptor) and len(s) > len(descriptor):
                    s = s[: -len(descriptor)]
                    changed = True
                    break
    s = s.strip()
    return ALIASES.get(s, s)


# ---------------------------------------------------------------- URL


def url_scheme(url: str) -> str:
    m = SCHEME_RE.match((url or "").strip())
    return m.group(1).lower() if m else ""


def url_host(url: str) -> str:
    rest = SCHEME_RE.sub("", (url or "").strip(), count=1)
    m = HOST_RE.match(rest)
    return (m.group(0) if m else "").lower()


def url_key(url: str) -> str:
    """去重指纹。

    ``http(s)://`` 前缀被去掉（http 与 https 同 URL 折叠为 1），其余
    host:port / path / query（含 ``{{令牌}}`` 占位）**逐字保留**，不做
    大小写折叠或尾斜杠归一 —— 令牌与 query 大小写敏感，改了就换了条源。
    非 http(s) 协议（rtmp/rtp/...）保留协议前缀，避免与同名 http URL 撞键。
    """
    u = fold_width(url or "").strip().strip("\ufeff").strip()
    low = u.lower()
    if low.startswith("https://"):
        return u[8:]
    if low.startswith("http://"):
        return u[7:]
    return u


def is_internal_only(url: str) -> bool:
    """rtp/udp、私网 IP、组播地址段 -> 内网专用（标记但保留，不参与判死）。"""
    scheme = url_scheme(url)
    if scheme in ("rtp", "udp"):
        return True
    host = url_host(url)
    if host and (_PRIVATE_HOST_RE.match(host) or _MULTICAST_RE.match(host)):
        return True
    if _UDP_PATH_RE.search(url or ""):
        return True
    if host.startswith("[") and any(host.startswith(p) for p in ("[2409:", "[ff0", "[fc")):
        return True
    return False


# ---------------------------------------------------------------- 分类


def classify(name: str, group: str = "", tvg_id: str = "") -> str:
    """归一为五类之一：央视 / 卫视 / 地方 / 港澳台 / 其他。

    判定顺序：央视 -> 港澳台 -> 卫视 -> 地方 -> 其他。
    港澳台优先于卫视，是为了让「凤凰卫视 / 香港卫视 / 澳门卫视」落在港澳台
    （它们不是大陆卫视）；这条顺序在 S1 报表里有单独说明。
    """
    n = display_name_key(name)
    g = display_name_key(group)
    i = channel_key(tvg_id) if tvg_id else ""

    if (
        i.startswith(("cctv", "cgtn"))
        or n.startswith(("cctv", "cgtn", "央视"))
        or ("央视" in g and "卫视" not in n and "卫视" not in g)
    ):
        return "央视"

    blob = n + "|" + g
    if any(word in blob for word in HMT_WORDS):
        return "港澳台"

    if "卫视" in n or "卫视" in g:
        return "卫视"

    if any(word in blob for word in LOCAL_WORDS):
        return "地方"

    return "其他"


# ---------------------------------------------------------------- tvg-id 对齐


def build_channel_table(pairs: Iterable[Tuple[str, str]]) -> Dict[str, str]:
    """用现网 (tvg-id, 频道名) 建查找表：结构键 -> 规范 id。

    同一结构键出现多次时**保留先出现者**（现网清单顺序 = 既有口径），
    不做任何合并猜测。
    """
    table: Dict[str, str] = {}
    for tvg_id, display in pairs:
        tvg_id = (tvg_id or "").strip()
        if not tvg_id:
            continue
        table.setdefault(channel_key(tvg_id), tvg_id)
        if display:
            table.setdefault(channel_key(display), tvg_id)
    return table


def align_tvg_id(
    name: str, tvg_id: str, table: Mapping[str, str]
) -> str:
    """对齐现有频道表；对不上返回空串（不猜、不模糊匹配）。"""
    candidates = []
    if tvg_id:
        candidates.append(channel_key(tvg_id))
    if name:
        candidates.append(channel_key(name))
    for key in candidates:
        if key and key in table:
            return table[key]
    return ""


__all__ = [
    "CATEGORIES",
    "NON_HTTP_SCHEMES",
    "TRAD_TO_SIMP",
    "align_tvg_id",
    "build_channel_table",
    "channel_key",
    "classify",
    "display_name_key",
    "fold_width",
    "is_internal_only",
    "to_simplified",
    "url_host",
    "url_key",
    "url_scheme",
]
