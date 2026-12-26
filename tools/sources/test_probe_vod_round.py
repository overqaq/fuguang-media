#!/usr/bin/env python3
"""probe_vod_round 的补探逻辑回归测试（雷860：瞬时挂一轮就把好站判死）。"""
from __future__ import annotations

import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import probe_vod_round as m  # noqa: E402


def _rows(ok_first: bool, second: bool):
    state = {"n": 0}

    def fake(source, timeout):
        state["n"] += 1
        alive = ok_first if state["n"] == 1 else second
        return {
            "alive": alive,
            "http_code": 200 if alive else 0,
            "note": "" if alive else "列表接口 HTTP 0",
        }

    return fake, state


def test_瞬时挂一轮后补探救回(monkeypatch):
    fake, state = _rows(False, True)
    monkeypatch.setattr(m, "probe_source", fake)
    monkeypatch.setattr(m.time, "sleep", lambda *_: None)
    row = m.probe_with_rescue({"id": "src-x"}, 8, retries=1)
    assert row["alive"] is True
    assert row["retries"] == 1
    assert row["first_note"] == "列表接口 HTTP 0"
    assert state["n"] == 2, "首轮判死必须补探一次"


def test_本来就活的源不多花时间(monkeypatch):
    fake, state = _rows(True, True)
    monkeypatch.setattr(m, "probe_source", fake)
    monkeypatch.setattr(m.time, "sleep", lambda *_: None)
    row = m.probe_with_rescue({"id": "src-x"}, 8, retries=2)
    assert row["alive"] is True
    assert "retries" not in row
    assert state["n"] == 1, "活源不该重试"


def test_补探还是死就保留两轮记录(monkeypatch):
    fake, state = _rows(False, False)
    monkeypatch.setattr(m, "probe_source", fake)
    monkeypatch.setattr(m.time, "sleep", lambda *_: None)
    row = m.probe_with_rescue({"id": "src-x"}, 8, retries=1)
    assert row["alive"] is False
    assert row["retries"] == 1
    assert row["first_note"] == "列表接口 HTTP 0"
    assert state["n"] == 2


def test_GSLB死节点不会误杀好站(monkeypatch):
    """360zy.com 这类站 DoH 同时回好 IP 和死 IP，只取第一条会误判整站死。"""
    monkeypatch.setattr(m, "doh_ips", lambda host, limit=3: ["1.1.1.1", "2.2.2.2"])

    def fake_curl(url, ip, timeout):
        if ip == "1.1.1.1":
            return 0, 8000, ""
        if "ac=detail" in url:
            return 200, 300, '{"list":[{"vod_play_url":"正片$https://x/1.m3u8"}]}'
        return 200, 400, '{"total": 123}'

    monkeypatch.setattr(m, "curl_json", fake_curl)
    row = m.probe_source(
        {"id": "src-360", "name": "360资源", "api_base": "https://360zy.com/api.php/provide/vod/",
         "type_map": {"movie": 6}}, 8)
    assert row["ip"] == "2.2.2.2", "第一个 IP 不通必须换下一个"
    assert row["alive"] is True
    assert row["ips_seen"] == 2
