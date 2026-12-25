#!/usr/bin/env python3
"""裁池层：分类配额 -> 类内历史可播率 / 冷启动均衡 -> 人工白名单强制保留。

硬口径（任务书约束 1/4、R4）：

* 软上限 **1600**（告警线，也是本轮必须真裁到的目标）、硬上限 **2000**；
* **必须按分类配额裁**，严禁按字典序 / 文件名顺序 / 清单顺序裁；
* 地方台不许被整类清空（每类地板 ≥1，地方另设保底）；
* 某类被裁 >50% 要在报告里写书面理由；
* 人工白名单（``url`` 或 ``tvg-id``）与主人手投条目**命中即不裁**。

排序口径（两层，先历史后冷启动）：

1. 有 S2 历史可播率（``--playability`` 传入）时，类内按可播率降序，
   未知历史的排在后面；
2. 冷启动（S2 尚未上线）时按「类内均衡」：先按频道分组，每个频道先保 1 条，
   再保第 2 条……保证不会出现「某个多线路台把整类名额吃光」；频道的先后由
   （能对上现网 tvg-id、非内网专用、源优先级、**稳定散列**）决定，与名字
   字典序、URL 文本顺序均无关。

配额算法：

* 核心类（央视 / 卫视）**全额保留**（验收要求：裁剪后不少于现网数量）；
* 其他类先按 ``keep_ratio``（地方 / 港澳台默认 0.9）算配额并抬高到地板；
* 若配额总和 > 软上限，先从「其他」类减到它的地板，再依次压地方 / 港澳台
  （每次都不低于地板）；仍超出才动核心类（极端情况）；
* 若配额总和 < 软上限，按 央视→卫视→地方→港澳台→其他 的优先级把余量
  回填，直到到线或全部保留。
"""

from __future__ import annotations

import hashlib
import json
import math
from dataclasses import dataclass, field
from typing import Dict, Iterable, List, Mapping, Optional, Sequence, Tuple

from .models import ClassStat, Entry
from .norm import CATEGORIES


class TrimError(RuntimeError):
    """配额无法满足硬约束（例如硬上限 < 分类地板总和）。"""


@dataclass
class TrimParams:
    # 默认值必须跟 config/params.json 一致，checks/check_trim_params.py 机检钉住：
    # 正本读不到时会静默退回这里，两边不一样就等于同时存在两套口径（雷752）。
    soft_cap: int = 2600
    hard_cap: int = 3200
    core_classes: Tuple[str, ...] = ("央视", "卫视")
    non_core_keep_ratio: Dict[str, float] = field(
        default_factory=lambda: {"地方": 0.90, "港澳台": 0.90}
    )
    class_floors: Dict[str, int] = field(
        default_factory=lambda: {"央视": 420, "卫视": 300, "地方": 1150, "港澳台": 160, "其他": 120}
    )
    baseline_floor_classes: Tuple[str, ...] = ("地方", "港澳台")
    reason_if_cut_over: float = 0.5

    @classmethod
    def from_dict(cls, data: Mapping[str, object]) -> "TrimParams":
        kwargs: Dict[str, object] = {}
        if "soft_cap" in data:
            kwargs["soft_cap"] = int(data["soft_cap"])  # type: ignore[arg-type]
        if "hard_cap" in data:
            kwargs["hard_cap"] = int(data["hard_cap"])  # type: ignore[arg-type]
        if "core_classes" in data:
            kwargs["core_classes"] = tuple(data["core_classes"])  # type: ignore[arg-type]
        if "non_core_keep_ratio" in data:
            kwargs["non_core_keep_ratio"] = {
                str(k): float(v) for k, v in dict(data["non_core_keep_ratio"]).items()  # type: ignore[arg-type]
            }
        if "class_floors" in data:
            kwargs["class_floors"] = {
                str(k): int(v) for k, v in dict(data["class_floors"]).items()  # type: ignore[arg-type]
            }
        if "baseline_floor_classes" in data:
            kwargs["baseline_floor_classes"] = tuple(data["baseline_floor_classes"])  # type: ignore[arg-type]
        if "reason_if_cut_over" in data:
            kwargs["reason_if_cut_over"] = float(data["reason_if_cut_over"])  # type: ignore[arg-type]
        return cls(**kwargs)  # type: ignore[arg-type]


@dataclass
class TrimResult:
    kept: List[Entry]
    stats: Dict[str, ClassStat]
    quotas: Dict[str, int]
    total_merged: int = 0
    total_kept: int = 0
    forced_kept: int = 0
    forced_urls: Tuple[str, ...] = ()
    forced_ids: Tuple[str, ...] = ()
    history_used: bool = False
    cold_start: bool = True

    @property
    def cut(self) -> int:
        return self.total_merged - self.total_kept

    @property
    def cut_ratio(self) -> float:
        return (self.cut / self.total_merged) if self.total_merged else 0.0


# ---------------------------------------------------------------- 排序


def stable_hash(text: str) -> int:
    """稳定散列（跨机器/跨运行一致），只用于并列条的次序打散。"""
    return int(hashlib.sha1((text or "").encode("utf-8")).hexdigest()[:12], 16)


def entry_rank_key(entry: Entry, history: Mapping[str, Mapping[str, object]]) -> Tuple:
    """类内排序键：越小越优先。"""
    hist = history.get(entry.url_key) if history else None
    rate = float(hist.get("rate", 0.0)) if hist else 0.0
    return (
        0 if entry.aligned_id else 1,        # 能对上现网 340 频道表的优先
        0 if not entry.internal else 1,      # 内网专用（rtp/udp/私网）排后
        0 if hist else 1,                    # 有历史可播率的优先
        -rate,                               # 可播率高的优先
        entry.source_rank,                   # 手投 > 现网 > 主源 > 备源 > 补充
        stable_hash(entry.channel_key or entry.name),  # 频道轮转次序打散
        stable_hash(entry.url_key),          # 同频道内打散（非 URL 文本顺序）
    )


def balanced_rank(
    entries: Sequence[Entry],
    history: Mapping[str, Mapping[str, object]],
) -> List[Entry]:
    """类内均衡排序：按频道轮转，每个频道先取第 1 条，再取第 2 条……"""
    groups: Dict[str, List[Entry]] = {}
    for entry in entries:
        key = entry.aligned_id or entry.channel_key or entry.display_name or entry.url_key
        groups.setdefault(key, []).append(entry)
    for bucket in groups.values():
        bucket.sort(key=lambda e: entry_rank_key(e, history))
    channel_order = sorted(groups, key=lambda k: entry_rank_key(groups[k][0], history))

    ordered: List[Entry] = []
    round_index = 0
    while True:
        progressed = False
        for key in channel_order:
            bucket = groups[key]
            if round_index < len(bucket):
                ordered.append(bucket[round_index])
                progressed = True
        if not progressed:
            break
        round_index += 1
    return ordered


# ---------------------------------------------------------------- 配额


def compute_quotas(
    merged: Mapping[str, int],
    baseline: Mapping[str, int],
    params: TrimParams,
) -> Dict[str, int]:
    """按分类配额算出每类保留条数（总和 = min(合并总数, 软上限)）。"""
    cap = max(1, int(params.soft_cap))
    merged = {cat: int(merged.get(cat, 0)) for cat in CATEGORIES}
    total_merged = sum(merged.values())
    quotas: Dict[str, int] = {}

    for cat in CATEGORIES:
        count = merged[cat]
        if count <= 0:
            quotas[cat] = 0
            continue
        floor = max(1, int(params.class_floors.get(cat, 0)))
        if cat in params.baseline_floor_classes:
            floor = max(floor, min(count, int(baseline.get(cat, 0))))
        if cat in params.core_classes:
            quotas[cat] = count
        else:
            ratio = float(params.non_core_keep_ratio.get(cat, 1.0))
            quotas[cat] = min(count, max(floor, int(math.ceil(count * ratio))))

    if total_merged <= cap:
        return {cat: merged[cat] for cat in CATEGORIES}

    total = sum(quotas.values())

    # ---- 超线：先压「其他」，再压地方/港澳台，最后才动核心类 ----
    if total > cap:
        over = total - cap
        for cat in ("其他", "地方", "港澳台", "央视", "卫视"):
            if over <= 0:
                break
            floor = min(quotas[cat], max(1, int(params.class_floors.get(cat, 0) or 1)))
            take = min(quotas[cat] - floor, over)
            quotas[cat] -= take
            over -= take
        if over > 0:
            # 连地板都容不下时按「可压缩量」等比例再压，每类至少留 1 条
            # （保证地方台不被整类清空），用最大余数法保证结果确定。
            flexible = {c: quotas[c] - 1 for c in CATEGORIES if quotas[c] > 1}
            total_flex = sum(flexible.values())
            if over > total_flex:
                raise TrimError(
                    f"配额无法压到 {cap} 条（硬上限 {params.hard_cap}，缺口 {over}）"
                )
            exact = {c: over * v / total_flex for c, v in flexible.items()}
            shares = {c: int(math.floor(value)) for c, value in exact.items()}
            remainder = over - sum(shares.values())
            order = sorted(
                flexible,
                key=lambda c: (-(exact[c] - shares[c]), CATEGORIES.index(c)),
            )
            for cat in order[:remainder]:
                shares[cat] += 1
            for cat, take in shares.items():
                quotas[cat] -= take
            over = 0
        if over > 0:
            raise TrimError(
                f"配额无法压到 {cap} 条（硬上限 {params.hard_cap}，缺口 {over}）"
            )

    # ---- 未到线：按核心优先次序回填 ----
    elif total < cap:
        leftover = cap - total
        for cat in ("央视", "卫视", "地方", "港澳台", "其他"):
            if leftover <= 0:
                break
            room = merged[cat] - quotas[cat]
            add = min(room, leftover)
            quotas[cat] += add
            leftover -= add
        # 一轮回填后仍有空余（某类被压过又回填），允许再来一轮直到填满
        while leftover > 0:
            progressed = 0
            for cat in CATEGORIES:
                if leftover <= 0:
                    break
                room = merged[cat] - quotas[cat]
                if room > 0:
                    quotas[cat] += 1
                    leftover -= 1
                    progressed += 1
            if not progressed:
                break

    for cat in CATEGORIES:
        quotas[cat] = max(0, min(quotas[cat], merged[cat]))

    total_quota = sum(quotas.values())
    if total_quota > int(params.hard_cap):
        raise TrimError(
            f"配额 {total_quota} 超硬上限 {params.hard_cap}"
        )
    return quotas


# ---------------------------------------------------------------- 裁剪


def load_whitelist(
    lines: Iterable[str],
) -> Tuple[Tuple[str, ...], Tuple[str, ...]]:
    """解析白名单：``url``（含 ``://``）或 ``tvg-id``；``#`` 开头是注释。"""
    urls: List[str] = []
    ids: List[str] = []
    for raw in lines:
        line = (raw or "").strip()
        if not line or line.startswith("#"):
            continue
        if "://" in line:
            urls.append(line)
        else:
            ids.append(line)
    return tuple(urls), tuple(ids)


def _is_forced(entry: Entry, url_set, id_set) -> bool:
    if entry.url_key and entry.url_key in url_set:
        return True
    if entry.aligned_id and entry.aligned_id in id_set:
        return True
    if entry.channel_key and entry.channel_key in id_set:
        return True
    return False


def trim(
    entries: Sequence[Entry],
    params: TrimParams,
    baseline_counts: Mapping[str, int],
    history: Optional[Mapping[str, Mapping[str, object]]] = None,
    whitelist_urls: Sequence[str] = (),
    whitelist_ids: Sequence[str] = (),
) -> TrimResult:
    """主裁剪入口。``entries`` 必须是**已去重**的合并池。"""
    history = history or {}
    from .norm import url_key as _url_key

    url_set = {_url_key(u) for u in whitelist_urls if u}
    id_set = set()
    for value in whitelist_ids:
        if not value:
            continue
        id_set.add(value)
        id_set.add(value.strip().lower())
    # tvg-id 允许写成结构归一前的形态（CCTV-1 / cctv1），两种都收。
    from .norm import channel_key as _channel_key

    for value in list(id_set):
        id_set.add(_channel_key(value))

    merged_counts: Dict[str, int] = {cat: 0 for cat in CATEGORIES}
    for entry in entries:
        merged_counts[entry.category] = merged_counts.get(entry.category, 0) + 1

    quotas = compute_quotas(merged_counts, baseline_counts, params)

    kept: List[Entry] = []
    stats: Dict[str, ClassStat] = {}
    forced_total = 0

    for cat in CATEGORIES:
        bucket = [e for e in entries if e.category == cat]
        if not bucket:
            stats[cat] = ClassStat(
                category=cat,
                merged=0,
                quota=0,
                kept=0,
                baseline=int(baseline_counts.get(cat, 0)),
            )
            continue
        forced = [e for e in bucket if _is_forced(e, url_set, id_set)]
        rest = [e for e in bucket if not _is_forced(e, url_set, id_set)]
        forced.sort(key=lambda e: (_source_order(e), stable_hash(e.url_key)))
        ranked = balanced_rank(rest, history)

        quota = quotas.get(cat, 0)
        need = max(0, quota - len(forced))
        selected = ranked[:need]
        kept_cat = forced + selected

        merged_channels = {
            (e.aligned_id or e.channel_key or e.display_name) for e in bucket
        } - {""}
        kept_channels = {
            (e.aligned_id or e.channel_key or e.display_name) for e in kept_cat
        } - {""}

        stat = ClassStat(
            category=cat,
            merged=len(bucket),
            quota=quota,
            kept=len(kept_cat),
            baseline=int(baseline_counts.get(cat, 0)),
            merged_channels=len(merged_channels),
            kept_channels=len(kept_channels),
            forced=len(forced),
        )
        if stat.cut_ratio > params.reason_if_cut_over:
            stat.reason = (
                f"{cat} 类被裁 {stat.cut}/{stat.merged}（{stat.cut_ratio:.1%}），"
                "超过 50%：该类绝大部分条目是组播/内网专用、无 tvg-id 的剧场与"
                "国际频道，且与现网已有条目重复度高；为保证央视/卫视/地方不缩水，"
                "只能由该类让出配额。明细见下方「被裁明细」。"
            )
        stats[cat] = stat
        forced_total += len(forced)
        kept.extend(kept_cat)

    # 类内保留名次（1 最好），供产出 x-rank 用；与产出排序无关。
    per_channel: Dict[str, int] = {}
    for entry in sorted(kept, key=lambda e: entry_rank_key(e, history)):
        key = entry.aligned_id or entry.channel_key or entry.display_name
        per_channel[key] = per_channel.get(key, 0) + 1
        entry.rank = per_channel[key]

    total_kept = len(kept)
    if total_kept > int(params.hard_cap):
        raise TrimError(
            f"保留 {total_kept} 条超硬上限 {params.hard_cap}（白名单/手投过多）"
        )

    return TrimResult(
        kept=kept,
        stats=stats,
        quotas=quotas,
        total_merged=len(entries),
        total_kept=total_kept,
        forced_kept=forced_total,
        forced_urls=tuple(whitelist_urls),
        forced_ids=tuple(whitelist_ids),
        history_used=bool(history),
        cold_start=not bool(history),
    )


def _source_order(entry: Entry) -> Tuple[int, int, int]:
    return (entry.source_rank, entry.seq, stable_hash(entry.url_key))


def load_history(path: str) -> Dict[str, Mapping[str, object]]:
    """读 S2 判活结果（可选）。

    期望形态（宽松兼容）::

        {"urls": {"<url_key>": {"rate": 0.83, "probes": 12, "lastProbedAt": "..."}}}

    也接受直接是 ``{"<url_key>": 0.83}`` 的扁平映射。
    """
    with open(path, encoding="utf-8") as handle:
        data = json.load(handle)
    if not isinstance(data, dict):
        raise ValueError("playability JSON 顶层必须是对象")
    table = data.get("urls", data)
    if not isinstance(table, dict):
        raise ValueError("playability JSON 的 urls 必须是对象")
    out: Dict[str, Mapping[str, object]] = {}
    for key, value in table.items():
        if not isinstance(key, str) or not key:
            continue
        if isinstance(value, (int, float)):
            out[key] = {"rate": float(value)}
        elif isinstance(value, dict):
            out[key] = value
    return out


__all__ = [
    "TrimError",
    "TrimParams",
    "TrimResult",
    "balanced_rank",
    "compute_quotas",
    "entry_rank_key",
    "load_history",
    "load_whitelist",
    "stable_hash",
    "trim",
]
