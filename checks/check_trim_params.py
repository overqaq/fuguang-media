#!/usr/bin/env python3
"""机检：裁池/配额口径不许悬空（老板 2026-12-23 二期 D 条）。

「拍板在笔记、执行在代码常量、没人核对」就是这类数字的下场。本脚本把三处钉在一起：

  1. 正本 `server/source_intake/config/params.json`（唯一真源）
  2. 代码默认值 `server/source_intake/trim.py::TrimParams` 的 dataclass 默认
     —— 正本文件读不到时代码会退回它，两边不一致就等于有两套口径
  3. 文档 `server/source_intake/README.md` 里写的配额数字 —— 文档漂移也算没改完

还钉住二期新加的闸门口径：`quota_basis` 必须是 `usable_lines`（裁池按过闸可用线数算），
`gate` 段必须存在且参数合理。

用法: python3 checks/check_trim_params.py     # 退出码 0=口径一致，1=漂移
"""
from __future__ import annotations

import json
import os
import re
import sys

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PARAMS = os.path.join(REPO, "server/source_intake/config/params.json")
README = os.path.join(REPO, "server/source_intake/README.md")

# 每类至少要保住多少个台（SLA 口径：央视/热门每台 3 条可用线，其他每台 1 条）。
# 台数变了就改这里，同时改 params.json 的 class_floors，机检会盯着两边一起动。
MIN_CHANNELS = {"央视": 136, "卫视": 94, "地方": 1138, "港澳台": 155, "其他": 119}
MAX_GATE_AGE_HOURS = 48.0


def fail(msgs: list[str], msg: str) -> None:
    msgs.append(msg)


def main() -> int:
    errs: list[str] = []
    with open(PARAMS, encoding="utf-8") as fh:
        params = json.load(fh)

    soft = int(params.get("soft_cap", 0))
    hard = int(params.get("hard_cap", 0))
    floors = {k: int(v) for k, v in (params.get("class_floors") or {}).items()}
    per_ch = {k: int(v) for k, v in (params.get("lines_per_channel") or {}).items()}
    gate = params.get("gate") or {}

    # 1) 闸门口径必须钉在「过闸后的可用线数」
    if params.get("quota_basis") != "usable_lines":
        fail(errs, f"quota_basis={params.get('quota_basis')!r}，必须是 'usable_lines'（B 条）")
    if not gate.get("file"):
        fail(errs, "params.json 缺 gate.file（闸门判定文件路径）")
    for key in ("usable_keep", "spare_unreachable", "spare_unprobed", "gate_max_age_hours"):
        if key not in gate:
            fail(errs, f"params.json 缺 gate.{key}")
    if float(gate.get("gate_max_age_hours", 0)) <= 0 or \
            float(gate.get("gate_max_age_hours", 9999)) > MAX_GATE_AGE_HOURS:
        fail(errs, f"gate.gate_max_age_hours={gate.get('gate_max_age_hours')} 要在 0~{MAX_GATE_AGE_HOURS} 之间"
                   "（判定太旧会拿过期结论裁线）")
    if int(gate.get("usable_keep", 0)) < 3:
        fail(errs, f"gate.usable_keep={gate.get('usable_keep')} 要 >= 3（央视/热门每台要 3 条可用线）")

    # 2) 上限自洽
    if not (0 < soft < hard):
        fail(errs, f"soft_cap({soft}) 必须 < hard_cap({hard}) 且都 > 0")
    if sum(floors.values()) >= soft:
        fail(errs, f"class_floors 之和 {sum(floors.values())} 必须 < soft_cap {soft}，否则配额全被 floor 吃掉")

    # 3) 每类 floor 要够 SLA 用：floor >= lines_per_channel × 该类台数
    for cat, need_per_ch in per_ch.items():
        if cat not in floors:
            fail(errs, f"class_floors 缺 {cat}")
            continue
        min_channels = MIN_CHANNELS.get(cat, 0)
        want = need_per_ch * min_channels
        if floors[cat] < want:
            fail(errs, f"class_floors[{cat}]={floors[cat]} < lines_per_channel[{cat}]({need_per_ch})"
                       f" × MIN_CHANNELS[{cat}]({min_channels}) = {want}（台数变了要同步改这里和 params.json）")
    if set(floors) != set(per_ch):
        fail(errs, f"class_floors 与 lines_per_channel 的类别不一致：{sorted(floors)} vs {sorted(per_ch)}")

    # 4) 代码默认值不能跟正本各说一套（正本读不到时退回的就是它）
    sys.path.insert(0, REPO)
    from server.source_intake.trim import TrimParams  # noqa: E402

    defaults = TrimParams()
    if defaults.soft_cap != soft:
        fail(errs, f"TrimParams 默认 soft_cap={defaults.soft_cap} 与正本 {soft} 不一致（正本缺失时会静默退回旧口径）")
    if defaults.hard_cap != hard:
        fail(errs, f"TrimParams 默认 hard_cap={defaults.hard_cap} 与正本 {hard} 不一致")
    if defaults.class_floors != floors:
        fail(errs, f"TrimParams 默认 class_floors={defaults.class_floors} 与正本 {floors} 不一致")

    # 5) 文档数字不能漂
    if os.path.exists(README):
        text = open(README, encoding="utf-8").read()
        for cat, value in floors.items():
            pat = rf"`{cat}`[^|0-9]*{value}\b|{cat}[^\n]{{0,24}}\b{value}\b"
            if not re.search(pat, text):
                fail(errs, f"README 里找不到 `{cat} = {value}` 的记载（文档与 params.json 漂移）")
    else:
        fail(errs, f"README 不存在：{README}")

    if errs:
        print("TRIM_PARAMS check=FAIL")
        for e in errs:
            print(f"  - {e}")
        return 1
    print(f"TRIM_PARAMS check=OK soft_cap={soft} hard_cap={hard} floors={floors} "
          f"per_channel={per_ch} quota_basis={params.get('quota_basis')} "
          f"gate_age_h={gate.get('gate_max_age_hours')}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
