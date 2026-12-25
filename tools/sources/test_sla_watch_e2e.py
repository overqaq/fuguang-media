#!/usr/bin/env python3
"""看门狗端到端自测（第九轮改进项 3，钉住雷789）。

单测只能证明 `sla_watch_decide.py` 自己对；雷789 那个坑是**接线**接坏的——
shell 里残留的状态重建把判据台账抹掉了，CLI 全对但整条线不生效。
所以必须有一份「喂构造缺口 + 跑真 shell」的串测。

不写真 SLA（一轮十几分钟）：用桩 `python3` 拦掉 `check_source_sla.py` 直接返回不达标，
其余 python 调用透传真解释器。报警投递用 `ALMA_BIN=/usr/bin/true` 吞掉，不骚扰真人。

跑法: python3 -m pytest tools/sources/test_sla_watch_e2e.py -q
"""
from __future__ import annotations

import json
import os
import shutil
import subprocess
import sys

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
WATCH = os.path.join(REPO, "tools", "sources", "source_sla_watch.sh")
STUB = """#!/bin/bash
for a in "$@"; do case "$a" in *check_source_sla.py) exit 1;; esac; done
exec %s "$@"
"""


def _fails(tmp, items):
    """items = [(台名, gap, 组)]，写成看门狗要读的 latest.json。"""
    doc = {"hot_or_cctv_pass": 27 - sum(g for _, g, _ in items), "hot_or_cctv_channels": 27,
           "other_pass": 0, "other_channels": 0, "failing": len(items),
           "scope_dropped_channels": 0,
           "fail_list": [{"name": n, "gap": g, "group": gr, "need": 3,
                          "usable": 3 - g, "urls_total": 5} for n, g, gr in items]}
    json.dump(doc, open(os.path.join(tmp, "latest.json"), "w"), ensure_ascii=False)


def _round(tmp, stub_dir):
    env = dict(os.environ, FUGUANG_SLA_DIR=tmp, ALMA_BIN="/usr/bin/true",
               PATH=f"{stub_dir}:{os.environ['PATH']}")
    p = subprocess.run(["bash", WATCH, "--no-dispatch"], env=env,
                       capture_output=True, text=True, timeout=120)
    line = next((ln for ln in p.stdout.splitlines() if "decide alert=" in ln), "")
    return line, p.stdout


def test_e2e_new_then_persist_then_worsen(tmp_path):
    tmp = str(tmp_path)
    stub_dir = os.path.join(tmp, "stubbin")
    os.makedirs(stub_dir)
    stub = os.path.join(stub_dir, "python3")
    open(stub, "w").write(STUB % sys.executable)
    os.chmod(stub, 0o755)

    # 第 1 轮：新坏台 → 只记不报
    _fails(tmp, [("山东卫视", 1, "卫视"), ("CCTV-8", 1, "央视")])
    line, out = _round(tmp, stub_dir)
    assert "alert=0" in line and "branch=new" in line, out

    # 第 2 轮：同一缺口还在 → 确认报警（台账必须跨轮活着，雷789）
    line, out = _round(tmp, stub_dir)
    assert "branch=persist" in line and "alert=1" in line, out
    st = json.load(open(os.path.join(tmp, "watch_state.json")))
    assert st.get("confirmed"), f"判据台账没活到第二轮：{st}"

    # 第 3 轮：签名整个变了，但 CCTV-8 从缺1变缺2 → 变大立刻报
    _fails(tmp, [("CCTV-8", 2, "央视"), ("江苏卫视", 1, "卫视")])
    line, out = _round(tmp, stub_dir)
    assert "branch=worsen" in line and "alert=1" in line, out


def test_e2e_flap_window_does_not_alert(tmp_path):
    """坏台数 2→5（+3）落抖动窗口：真历史里 18:34→20:36 就是这个形状，不该报警。"""
    tmp = str(tmp_path)
    stub_dir = os.path.join(tmp, "stubbin")
    os.makedirs(stub_dir)
    stub = os.path.join(stub_dir, "python3")
    open(stub, "w").write(STUB % sys.executable)
    os.chmod(stub, 0o755)
    _fails(tmp, [("山东卫视", 1, "卫视"), ("CCTV-8", 1, "央视")])
    _round(tmp, stub_dir)
    _fails(tmp, [("江苏卫视", 2, "卫视"), ("安徽卫视", 1, "卫视"), ("深圳卫视", 1, "卫视"),
                 ("湖南卫视", 1, "卫视"), ("CCTV-8", 1, "央视")])
    line, out = _round(tmp, stub_dir)
    assert "branch=flap" in line and "alert=0" in line, out


def test_e2e_hard_gap_channel_named_in_alert(tmp_path):
    """已定罪难台掉线，报警文案要点名「别再派挖源单」（改进项 5）。"""
    tmp = str(tmp_path)
    stub_dir = os.path.join(tmp, "stubbin")
    os.makedirs(stub_dir)
    stub = os.path.join(stub_dir, "python3")
    open(stub, "w").write(STUB % sys.executable)
    os.chmod(stub, 0o755)
    _fails(tmp, [("山东卫视", 1, "卫视")])
    _round(tmp, stub_dir)
    line, out = _round(tmp, stub_dir)
    assert "branch=persist" in line, out
    assert "已定罪难台" in out and "别再派挖源单" in out, out


def test_e2e_pass_is_silent(tmp_path):
    """达标那轮：不报警不派单，日志只写 PASS。"""
    tmp = str(tmp_path)
    stub_dir = os.path.join(tmp, "stubbin")
    os.makedirs(stub_dir)
    stub = os.path.join(stub_dir, "python3")
    # 这个桩让 SLA 探测返回 0（达标）
    open(stub, "w").write("#!/bin/bash\nfor a in \"$@\"; do case \"$a\" in *check_source_sla.py) exit 0;; esac; done\n"
                          f"exec {sys.executable} \"$@\"\n")
    os.chmod(stub, 0o755)
    _fails(tmp, [("山东卫视", 1, "卫视")])
    env = dict(os.environ, FUGUANG_SLA_DIR=tmp, ALMA_BIN="/usr/bin/true",
               PATH=f"{stub_dir}:{os.environ['PATH']}")
    p = subprocess.run(["bash", WATCH, "--no-dispatch"], env=env,
                       capture_output=True, text=True, timeout=120)
    assert "PASS 全部达标，静默" in p.stdout, p.stdout
    assert "ALERT" not in p.stdout
