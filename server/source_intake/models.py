#!/usr/bin/env python3
"""收源流水线的统一数据结构。

一条直播源条目（:class:`Entry`）在流水线里只走一个方向：

    抓取/解析(RawEntry 形态) -> 规范化(norm) -> 去重合并 -> 裁剪 -> 产出

派生字段（``url_key`` / ``channel_key`` / ``aligned_id`` / ``category`` /
``internal`` / ``sources``）只在 :mod:`server.source_intake.pipeline` 里
一次性填好，后面各步只读，保证可重放、可测试。
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import List, Tuple


@dataclass
class Entry:
    """一条直播源（解析层产物，带派生字段）。"""

    name: str
    url: str
    group: str = ""
    tvg_id: str = ""
    source_id: str = ""
    source_rank: int = 99
    seq: int = 0

    # ---- 派生字段（由 pipeline 填充） ----
    url_key: str = ""
    channel_key: str = ""
    aligned_id: str = ""
    category: str = "其他"
    internal: bool = False
    sources: Tuple[str, ...] = field(default_factory=tuple)
    rank: int = 0  # 类内保留名次（1 最好），仅裁剪后条目有值

    @property
    def display_id(self) -> str:
        """产出里的 tvg-id：对不上现网表就留空，不猜。"""
        return self.aligned_id

    @property
    def display_name(self) -> str:
        return (self.name or "").strip()

    def source_order(self) -> Tuple[int, int, int]:
        """跨源合并时的稳定次序：手投 > 现网 > 主源 > 备源 > 补充源。"""
        return (self.source_rank, self.seq, 0)


@dataclass
class SourceResult:
    """单个抓取源的结局（写进运行报告）。"""

    source_id: str
    name: str
    role: str
    primary_url: str = ""
    used_url: str = ""
    ok: bool = False
    degraded: bool = False  # 主 url 失败但回落成功
    stale: bool = False  # 用了上次快照
    http_code: int = 0
    nbytes: int = 0
    sha256: str = ""
    last_modified: str = ""
    etag: str = ""
    content_type: str = ""
    fetched_at: str = ""
    update_time: str = ""  # 清单内的「更新时间」标记（上游自带新鲜度字段）
    age_days: float = -1.0  # 距抓取时刻的天数（-1 表示未知）
    entries: int = 0
    uniq: int = 0
    error: str = ""
    notes: List[str] = field(default_factory=list)

    @property
    def status(self) -> str:
        if self.ok and not self.stale and not self.degraded:
            return "ok"
        if self.ok and self.stale:
            return "stale"
        if self.ok and self.degraded:
            return "degraded"
        return "failed"


@dataclass
class ClassStat:
    """一个分类在裁剪前后的计数。"""

    category: str
    merged: int = 0
    quota: int = 0
    kept: int = 0
    baseline: int = 0
    merged_channels: int = 0
    kept_channels: int = 0
    forced: int = 0  # 白名单/手投强制保留
    reason: str = ""

    @property
    def cut(self) -> int:
        return self.merged - self.kept

    @property
    def cut_ratio(self) -> float:
        return (self.cut / self.merged) if self.merged else 0.0


__all__ = ["ClassStat", "Entry", "SourceResult"]
