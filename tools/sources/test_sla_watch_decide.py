#!/usr/bin/env python3
"""看门狗抖动容忍判据自测（第九轮验收线 1/2）。

跑法: python3 -m pytest tools/sources/test_sla_watch_decide.py -q
不碰网络、不跑 SLA，只喂构造的缺口签名和状态。
"""
from __future__ import annotations

import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import sla_watch_decide as wd  # noqa: E402

T0 = 1_800_000_000.0
H = 3600


def _step(prev, sig, **kw):
    """喂一轮，返回 (结果, 要传给下一轮的状态)。"""
    r = wd.decide(prev, wd.parse_sig(sig), **kw)
    return r, r["state"]


# ---------- 判据 1：持续才报 ----------

def test_first_round_new_gap_only_logs():
    r, st = _step({}, "山东卫视:1")
    assert r["alert"] is False and r["dispatch"] is False
    assert r["branch"] == "new"
    assert st["pending"] == {"山东卫视": 1}


def test_persistent_gap_alerts_on_second_round():
    _, st = _step({}, "山东卫视:1")
    r, st2 = _step(st, "山东卫视:1")
    assert r["branch"] == "persist" and r["alert"] is True and r["dispatch"] is True
    assert st2["confirmed"] == {"山东卫视": 1} and st2["pending"] == {}


def test_persistent_gap_with_smaller_gap_does_not_alert():
    """好转中的缺口不算持续（gap 不小于上次才报）。"""
    _, st = _step({}, "山东卫视:2")
    r, _ = _step(st, "山东卫视:1")
    assert r["alert"] is False


# ---------- 判据 2：抖动不报 ----------

def test_different_channels_never_alert():
    """两轮缺的台不同 → 各自算第一轮，都不报警（第八轮 r8c/r8d 就是这个形状）。"""
    r1, st = _step({}, "山东卫视:1")
    r2, st2 = _step(st, "CCTV-8:1")
    assert r1["alert"] is False and r2["alert"] is False
    assert r2["branch"] == "new" and st2["pending"] == {"CCTV-8": 1}


def test_flapping_between_two_sets_never_alerts():
    a, st = _step({}, "山东卫视:1")
    b, st = _step(st, "CCTV-8:1")
    c, st = _step(st, "山东卫视:1")
    d, _ = _step(st, "CCTV-8:1")
    assert not any(x["alert"] for x in (a, b, c, d))


# ---------- 判据 3：变大立刻报，不被「签名不同」吞掉 ----------

def test_worsening_pending_alerts_immediately():
    _, st = _step({}, "CCTV-8:1")
    r, _ = _step(st, "CCTV-8:2")
    assert r["branch"] == "worsen" and r["alert"] is True


def test_confirmed_channel_worsening_alerts_despite_signature_change():
    """已报过的台 gap 变大，哪怕这轮签名整个变了也要立刻报。"""
    _, st = _step({}, "CCTV-8:1")
    _, st = _step(st, "CCTV-8:1")          # 第二轮确认并报警
    assert st["confirmed"] == {"CCTV-8": 1}
    r, _ = _step(st, "江苏卫视:1、CCTV-8:2".replace("、", ","))
    assert r["branch"] == "worsen" and r["alert"] is True


def test_worsening_bypasses_alert_throttle():
    """6h 内变坏也要再报——变坏是新事实，不能被节流压住。"""
    _, st = _step({}, "CCTV-8:1", now=T0)
    r, st = _step(st, "CCTV-8:1", now=T0 + H)
    assert r["alert"] is True
    st["alert_at"] = T0 + H
    r, _ = _step(st, "CCTV-8:2", now=T0 + 2 * H)
    assert r["alert"] is True and r["branch"] == "worsen"


# ---------- 判据 4：抖动窗口护栏 ----------

def test_mass_flap_suppresses_alert():
    """一轮里坏台数比上轮多 ≥3 判抖动窗口：只记日志不报警。"""
    _, st = _step({}, "山东卫视:1,CCTV-8:1")
    r, st2 = _step(st, "江苏卫视:1,安徽卫视:1,深圳卫视:1,湖南卫视:1,CCTV-8:1")
    assert r["branch"] == "flap" and r["alert"] is False
    assert len(st2["pending"]) == 5


def test_real_mass_outage_alerts_the_next_round():
    """真整体掉线只晚一轮：下一轮签名重复就确认报警，不会漏。"""
    _, st = _step({}, "CCTV-6:1")
    _, st = _step(st, "CCTV-6:1,CCTV-8:1,CCTV-1:1,CCTV-2:1")   # 抖动窗口，不报
    r, _ = _step(st, "CCTV-6:1,CCTV-8:1,CCTV-1:1,CCTV-2:1")    # 签名重复 → 确认
    assert r["alert"] is True and r["branch"] == "persist"


# ---------- 验收线 2：真实历史回放 ----------

def test_replay_1834_then_2036_neither_round_alerts():
    """watch.log 实据：18:34 报 25/27（山东+CCTV-8）→ 20:36 报 22/27（江苏+安徽+深圳+湖南+CCTV-8），
    当时真实状态是 27/27，两轮都该判为噪声。"""
    r1, st = _step({}, "山东卫视:1,CCTV-8:1")            # 18:34
    r2, st = _step(st, "江苏卫视:1,安徽卫视:1,深圳卫视:1,湖南卫视:1,CCTV-8:1")  # 20:36
    assert r1["alert"] is False, "18:34 是首轮观测，只记不报"
    assert r2["branch"] == "flap" and r2["alert"] is False, \
        "20:36 坏台数 2→5（+3）落抖动窗口；CCTV-8 虽两轮都在但 gap 未变大，放行"


# ---------- 老逻辑不许回退 ----------

def test_alert_throttle_6h_still_applies():
    _, st = _step({}, "山东卫视:1", now=T0)
    r, st = _step(st, "山东卫视:1", now=T0 + H)
    assert r["alert"] is True
    st["alert_at"] = T0 + H
    r, _ = _step(st, "山东卫视:1", now=T0 + 2 * H)      # 1h 后再抖同缺口
    assert r["branch"] == "persist" and r["alert"] is False


def test_dispatch_throttle_4h_still_applies():
    """两个节流独立（老逻辑如此）：距上次报警/派单 4h 时，派单可以再发、报警还压着。"""
    _, st = _step({}, "山东卫视:1", now=T0)
    r, st = _step(st, "山东卫视:1", now=T0 + H)
    assert r["alert"] is True and r["dispatch"] is True
    st["alert_at"] = T0 + H
    st["dispatch_at"] = T0 + H
    r, _ = _step(st, "山东卫视:1", now=T0 + 5 * H)   # 距上次 4h
    assert r["branch"] == "persist"
    assert r["alert"] is False and r["dispatch"] is True, \
        "报警 6h 未到仍压着，派单 4h 已到该补发"


def test_persistent_gap_realerts_after_6h():
    """同一缺口一直不好：超过 6h 要再报一次（老逻辑，不能被确认状态吞掉）。"""
    _, st = _step({}, "山东卫视:1", now=T0)
    r, st = _step(st, "山东卫视:1", now=T0 + H)
    st["alert_at"] = T0 + H
    st["dispatch_at"] = T0 + H
    r, _ = _step(st, "山东卫视:1", now=T0 + 8 * H)
    assert r["branch"] == "persist" and r["alert"] is True and r["dispatch"] is True


def test_pass_is_silent_and_clears_state():
    _, st = _step({}, "山东卫视:1")
    r, st2 = _step(st, "")
    assert r["alert"] is False and r["branch"] == "pass"
    assert st2["pending"] == {} and st2["confirmed"] == {}


def test_force_alert_bypasses_everything():
    r, _ = _step({}, "山东卫视:1", force=True)
    assert r["alert"] is True and r["dispatch"] is True
