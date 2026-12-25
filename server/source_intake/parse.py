#!/usr/bin/env python3
"""解析层：M3U（含 ``#EXTGRP``）与 TVBox ``名称,URL`` / ``#genre#`` 两种格式。

只把文本变成 :class:`~server.source_intake.models.Entry`，不做任何判断、
不联网、不写文件 —— 单测直接喂字符串。

支持的输入形态：

* 标准 M3U：``#EXTINF:-1 tvg-id="..." group-title="...",名称`` + URL 行；
  ``#EXTGRP:分组`` 作为无 ``group-title`` 时的补充分组；
* TVBox TXT：``📺央视频道,#genre#`` 分段 + ``CCTV-1,http://...``；
  同一行用 ``#`` 连接多 URL 时逐条展开；
* 主人手投的 ``名称,URL`` 裸列表（无 ``#genre#``）；
* 带 UTF-8 BOM 的清单（Guovin Pages 就是 BOM 头）。

两类伪条目会被丢弃：

* ``🕘️更新时间`` / ``更新时间`` 分段里的 ``2026-10-12 11:25:50,http://...``
  这类上游元数据行（不是频道）；
* 没有 URL 或 URL 不带协议头的残行。
"""

from __future__ import annotations

import re
from typing import List, Optional

from .models import Entry

ATTR_RE = re.compile(r'([\w-]+)="([^"]*)"')
URL_START_RE = re.compile(r"^(?:https?|rtmp|rtsp|rtp|udp|p3p)://", re.IGNORECASE)
COMMENT_GROUP_PREFIX = "更新时间"


def _clean_text(text: str) -> str:
    if text.startswith("\ufeff"):
        text = text[1:]
    return text.replace("\r\n", "\n").replace("\r", "\n").replace("\ufeff", "")


def _is_url(value: str) -> bool:
    return bool(URL_START_RE.match((value or "").strip()))


def _split_url_headers(raw: str) -> str:
    """Kodi 风格 ``url|User-Agent=...``：URL 与请求头分开，头信息本轮不用。"""
    url = (raw or "").strip()
    if "|" in url:
        head, blob = url.split("|", 1)
        if "=" in blob or "@" in blob:
            url = head.strip()
    return url


def _is_meta_group(group: str) -> bool:
    return COMMENT_GROUP_PREFIX in (group or "")


def parse_m3u(
    text: str, source_id: str, source_rank: int = 50, seq_start: int = 0
) -> List[Entry]:
    """解析 M3U 文本。"""
    entries: List[Entry] = []
    current: Optional[Entry] = None
    pending_group = ""
    seq = seq_start

    for raw in _clean_text(text).splitlines():
        line = raw.strip()
        if not line:
            continue
        if line.startswith("#EXTINF"):
            attrs = dict(ATTR_RE.findall(line))
            comma = line.rfind(",")
            label = line[comma + 1:].strip() if comma >= 0 else ""
            name = label or attrs.get("tvg-name", "").strip()
            group = attrs.get("group-title", "").strip() or pending_group
            current = Entry(
                name=name,
                url="",
                group=group,
                tvg_id=attrs.get("tvg-id", "").strip(),
                source_id=source_id,
                source_rank=source_rank,
                seq=seq,
            )
            seq += 1
            continue
        if line.startswith("#EXTGRP:"):
            pending_group = line[len("#EXTGRP:"):].strip()
            if current is not None and not current.group:
                current.group = pending_group
            continue
        if line.startswith("#"):
            continue
        if current is None:
            continue
        url = _split_url_headers(line)
        if not _is_url(url):
            continue
        if _is_meta_group(current.group):
            current = None
            continue
        current.url = url
        if current.name:
            entries.append(current)
        current = None
    return entries


def parse_tvbox(
    text: str, source_id: str, source_rank: int = 50, seq_start: int = 0
) -> List[Entry]:
    """解析 TVBox TXT / 裸 ``名称,URL`` 列表。"""
    entries: List[Entry] = []
    group = ""
    seq = seq_start

    for raw in _clean_text(text).splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        line = line.replace("，", ",")
        if "#genre#" in line:
            head = line.split(",", 1)[0].strip()
            if head:
                group = head
            continue
        if "," not in line:
            continue
        name, rest = line.split(",", 1)
        name = name.strip()
        if not name:
            continue
        if _is_meta_group(group):
            continue
        for piece in rest.split("#"):
            url = _split_url_headers(piece)
            if not _is_url(url):
                continue
            entries.append(
                Entry(
                    name=name,
                    url=url,
                    group=group,
                    source_id=source_id,
                    source_rank=source_rank,
                    seq=seq,
                )
            )
            seq += 1
    return entries


UPDATE_TIME_RE = re.compile(r"(\d{4}-\d{2}-\d{2}[ T]\d{2}:\d{2}:\d{2})")


def extract_update_time(text: str) -> str:
    """从清单里抽上游自带的「更新时间」标记（vbskycn / Guovin 都有）。

    找不到返回空串。这是除 HTTP ``Last-Modified`` 之外的新鲜度证据：vbskycn
    的发布端点不回 ``Last-Modified``，只能看清单内的 ``🕘️更新时间`` 行。
    """
    clean = _clean_text(text)
    idx = clean.find("更新时间")
    if idx >= 0:
        window = clean[max(0, idx - 120): idx + 120]
        match = UPDATE_TIME_RE.search(window)
        if match:
            return match.group(1).replace("T", " ")
    match = UPDATE_TIME_RE.search(clean)
    return match.group(1).replace("T", " ") if match else ""


def detect_format(text: str) -> str:
    """按内容猜格式：m3u / tvbox / unknown。"""
    head = _clean_text(text)[:4096]
    if "#EXTM3U" in head or "#EXTINF" in head:
        return "m3u"
    if "#genre#" in text or re.search(r"^[^,\n]+,(?:https?|rtmp|rtsp|rtp|udp)://", text, re.M):
        return "tvbox"
    return "unknown"


def parse_any(
    text: str,
    source_id: str,
    source_rank: int = 50,
    fmt: Optional[str] = None,
    seq_start: int = 0,
) -> List[Entry]:
    """按 ``fmt`` 或自动识别格式解析。"""
    resolved = (fmt or "").lower() or detect_format(text)
    if resolved in ("m3u", "m3u8"):
        return parse_m3u(text, source_id, source_rank, seq_start)
    if resolved in ("tvbox", "txt", "genre"):
        return parse_tvbox(text, source_id, source_rank, seq_start)
    return []


def count_entries(text: str) -> int:
    """粗数条数（给抓取护栏用，不建对象）。"""
    fmt = detect_format(text)
    if fmt == "m3u":
        return sum(1 for line in _clean_text(text).splitlines() if line.startswith("#EXTINF"))
    if fmt == "tvbox":
        hits = 0
        for line in _clean_text(text).splitlines():
            line = line.strip()
            if not line or line.startswith("#") or "#genre#" in line:
                continue
            if re.search(r",(?:https?|rtmp|rtsp|rtp|udp)://", line):
                hits += 1
        return hits
    return 0


__all__ = [
    "count_entries",
    "detect_format",
    "extract_update_time",
    "parse_any",
    "parse_m3u",
    "parse_tvbox",
]
