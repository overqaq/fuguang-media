#!/usr/bin/env python3
"""「每频道条数上限」必须全仓一个口径（雷742 的机检）。

来历：老板硬指标是央视/热门 >=3 条**可用**活源，而这个上限在仓里散在 6 处，
上轮只把 `dedupe_rules.json` 提到 5，内容闸门 `content_rules.json` 还是 2 ——
第 3 条永远拿不到 verdict，可用数被物理锁死在 2，央视永远达不了标。
本测试把「同一个值」钉住：任何一处漂移就红。

跑法: python3 -m pytest tools/sources/test_url_cap_consistency.py -q
"""
from __future__ import annotations

import json
import os
import re

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
CANON = 5  # 硬指标 >=3 条可用，上限必须 > 需求数留冗余位（雷739/雷742）


def _json_key(path, *keys):
    d = json.load(open(os.path.join(REPO, path), encoding="utf-8"))
    for k in keys:
        d = d[k]
    return int(d)


def _read(rel):
    return open(os.path.join(REPO, rel), encoding="utf-8").read()


def test_content_rules_cap():
    assert _json_key("tools/sources/content_rules.json", "max_urls_per_channel") == CANON


def test_dedupe_rules_cap():
    assert _json_key("tools/sources/dedupe_rules.json", "live", "max_urls_per_channel") == CANON


def test_dedupe_gate_fallback_cap():
    m = re.search(r'"max_urls_per_channel":\s*(\d+)', _read("tools/sources/dedupe_gate.py"))
    assert m and int(m.group(1)) == CANON, "dedupe_gate 内置兜底跟规则不同值"


def test_verify_default_cap():
    m = re.search(r'"max_urls_per_channel":\s*(\d+)', _read("tools/sources/verify_live_content.py"))
    assert m and int(m.group(1)) == CANON, "内容闸门默认值锁死可用数上限（雷742）"


def test_prefilter_defaults_cap():
    src = _read("tools/prefilter/prefilter_iptv.py")
    m = re.search(r"def choose_urls\(.*max_urls: int = (\d+)", src)
    assert m and int(m.group(1)) == CANON
    m = re.search(r'add_argument\("--max-urls", type=int, default=(\d+)\)', src)
    assert m and int(m.group(1)) == CANON


def test_refresh_script_cap():
    m = re.search(r"--max-urls\s+(\d+)", _read("tools/liveaudit/refresh_live_list.sh"))
    assert m and int(m.group(1)) == CANON, "收源脚本把上限压回旧值，下一轮 6h 周期会整批盖掉"


def test_pool_gate_fallback_cap():
    m = re.search(r'max_urls_per_channel",\s*(\d+)', _read("checks/check_iptv_pool.py"))
    assert m and int(m.group(1)) == CANON
