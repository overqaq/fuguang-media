#!/usr/bin/env python3
"""闸门（B 条）：新渠道的线先过可达性 + 音频判定，再参与裁池配额。

来历：2026-12-23 渠道从 7 路扩到 30 路后，候选涨了 4 倍但 SLA 达标数没涨
（hot 12/65 → 10/136）。根因是裁池只看分类原始条数，不看可达性——
移动内网段/组播/IPv6/死站的线跟能播的线抢同一份配额，好线被裁掉、垃圾留着。

判定输入不是本模块自己探的，而是 `tools/sources/check_source_sla.py --gate-out` 的产物，
**跟 SLA 走同一套代码口径**（可达 = 拉到播放列表且首分片够大；可用 = 可达 + 有声音），
这样「闸门说能用」和「SLA 说能用」不会两套标准（雷751）。

规则（都写进 params.json，机检钉住，别留在代码常量里）：
  - 过闸可用的线（usable）：每频道最多保留 `usable_keep` 条（默认 need+1，多一条当备胎）
  - 探过但不可达的线：每频道最多留 `spare_unreachable` 条（今天死了明天可能活，别一刀切删光）
  - 没探过的线：每频道最多留 `spare_unprobed` 条（探测预算有限，没探到不等于死，也不等于能留一堆）
  - 闸门文件超过 `gate_max_age_hours` 没更新 → 整份不采信，退回旧行为（宁可退回，不要拿过期判定裁线）
"""
from __future__ import annotations

import json
import os
from collections import defaultdict
from datetime import datetime, timedelta, timezone
from typing import Dict, List, Optional, Tuple

from .models import Entry

DEFAULTS = {
    "usable_keep": 4,
    "spare_unreachable": 1,
    "spare_unprobed": 2,
    "gate_max_age_hours": 30,
}


def load_gate(path: str, max_age_hours: float = 30.0,
              now: Optional[datetime] = None) -> Optional[Dict[str, object]]:
    """读闸门判定；文件缺失或太旧返回 None（调用方退回无闸门裁法）。"""
    if not path or not os.path.exists(path):
        return None
    try:
        with open(path, encoding="utf-8") as fh:
            gate = json.load(fh)
    except (OSError, ValueError):
        return None
    stamp = str(gate.get("generated_at") or "")
    if max_age_hours and stamp:
        try:
            made = datetime.fromisoformat(stamp.replace("Z", "+00:00"))
        except ValueError:
            made = None
        if made is not None:
            now = now or datetime.now(timezone.utc)
            if made < now - timedelta(hours=float(max_age_hours)):
                return None
    if not isinstance(gate.get("lines"), dict):
        return None
    return gate


def apply_gate(entries: List[Entry], gate: Dict[str, object],
               params: Optional[Dict[str, int]] = None) -> Tuple[List[Entry], Dict[str, object]]:
    """按闸门判定筛线：可用优先，不可达/未探只留少量备胎。

    返回 (保留的条目, 统计)。统计里带每类可用条数，裁池配额就是按它算的。
    """
    limits = dict(DEFAULTS)
    limits.update({k: int(v) for k, v in (params or {}).items() if k in DEFAULTS})
    lines: Dict[str, Dict[str, object]] = gate.get("lines") or {}  # type: ignore[assignment]
    per_channel: Dict[str, Dict[str, List[Entry]]] = defaultdict(lambda: {"usable": [], "unreachable": [], "unprobed": []})

    for entry in entries:
        verdict = lines.get(entry.url)
        if verdict is None:
            bucket = "unprobed"
        elif verdict.get("usable"):
            bucket = "usable"
        elif verdict.get("reachable"):
            bucket = "unprobed"          # 可达但音频没过/没探到：当未探处理，别当可用
        else:
            bucket = "unreachable"
        key = entry.channel_key or entry.display_id or entry.display_name
        per_channel[key][bucket].append(entry)

    kept: List[Entry] = []
    usable_by_class: Dict[str, int] = defaultdict(int)
    stats = {"probed": 0, "usable": 0, "unreachable": 0, "unprobed": 0, "dropped": 0}
    for bucket_entries in per_channel.values():
        keep_usable = bucket_entries["usable"][: max(1, limits["usable_keep"])]
        keep_unreach = bucket_entries["unreachable"][: max(0, limits["spare_unreachable"])]
        keep_unprobed = bucket_entries["unprobed"][: max(0, limits["spare_unprobed"])]
        kept.extend(keep_usable)
        kept.extend(keep_unreach)
        kept.extend(keep_unprobed)
        for e in keep_usable:
            usable_by_class[e.category] += 1
        stats["usable"] += len(keep_usable)
        stats["unreachable"] += len(bucket_entries["unreachable"])
        stats["unprobed"] += len(bucket_entries["unprobed"])
        stats["probed"] += len(bucket_entries["usable"]) + len(bucket_entries["unreachable"])
        stats["dropped"] += (len(bucket_entries["usable"]) - len(keep_usable)
                             + len(bucket_entries["unreachable"]) - len(keep_unreach)
                             + len(bucket_entries["unprobed"]) - len(keep_unprobed))
    kept.sort(key=lambda e: (e.category, e.channel_key, -int(bool((gate.get("lines") or {}).get(e.url, {}).get("usable")))))
    return kept, {"gate": {"probed": stats["probed"], "usable": stats["usable"],
                           "unreachable": stats["unreachable"], "unprobed": stats["unprobed"],
                           "dropped": stats["dropped"],
                           "usable_by_class": dict(usable_by_class),
                           "generated_at": gate.get("generated_at", ""),
                           "source": gate.get("source", "")}}
