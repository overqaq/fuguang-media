#!/usr/bin/env python3
"""可达粗筛自测（第十二轮验收线 3/5）。

跑法: python3 -m pytest tools/sources/test_coarse_screen.py -q
判据用桩函数喂，不碰网络。
"""
from __future__ import annotations

import json
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import coarse_screen as cs  # noqa: E402

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
TOOL = os.path.join(REPO, "tools", "sources", "coarse_screen.py")


def _stub(mapping):
    """按 url 返回固定判定。"""
    def probe(url):
        return mapping[url]
    return probe


def test_alive_lines_pass():
    m = {"http://a/1.m3u8": {"dead": False, "reason": "alive", "ms": 100, "tries": []}}
    kept, rej = cs.screen(list(m), probe=_stub(m))
    assert kept == ["http://a/1.m3u8"] and rej == []


def test_dns_failure_is_definitive_death():
    """DNS 解析失败两次 = 有定论的死。"""
    assert "6" in cs._CONNECT_FAIL and "7" in cs._CONNECT_FAIL
    assert "52" not in cs._CONNECT_FAIL, "空响应不能算有定论的死（雷732 抖动主机）"


def test_empty_reply_is_not_death():
    """实测误杀那条：空响应两次但全探第三次能过，粗筛必须放行。"""
    calls = []

    def fake(url, timeout):
        calls.append(timeout)
        return {"verdict": "empty_reply", "curl_exit": "52", "ms": 100}
    old = cs._curl_once
    cs._curl_once = fake
    try:
        r = cs.coarse_probe("http://flaky/1.m3u8")
    finally:
        cs._curl_once = old
    assert r["dead"] is False, "空响应不能判死"
    assert len(calls) == 1, "第一次就看出拿不准，不该再花第二次预算"


def test_timeout_gets_double_grace_then_may_die():
    """两次都超时才算死，且第二次必须给更长宽限（慢但活着的线放行）。"""
    seen = []

    def fake(url, timeout):
        seen.append(timeout)
        return {"verdict": "timeout", "ms": int(timeout * 1000)}
    old = cs._curl_once
    cs._curl_once = fake
    try:
        r = cs.coarse_probe("http://slow/1.m3u8", t1=3.0, t2=6.0)
    finally:
        cs._curl_once = old
    assert r["dead"] is True and r["reason"] == "timeout_twice"
    assert seen[1] > seen[0], "第二次宽限必须更长"


def test_slow_then_alive_is_not_killed():
    def fake(url, timeout):
        return {"verdict": "timeout", "ms": 3000} if timeout < 5 else {"verdict": "alive", "http": "200", "ms": 4000}
    old = cs._curl_once
    cs._curl_once = fake
    try:
        r = cs.coarse_probe("http://slowbutalive/1.m3u8", t1=3.0, t2=6.0)
    finally:
        cs._curl_once = old
    assert r["dead"] is False


def test_http_4xx_twice_is_death():
    def fake(url, timeout):
        return {"verdict": "http_error", "http": "404", "ms": 50}
    old = cs._curl_once
    cs._curl_once = fake
    try:
        r = cs.coarse_probe("http://gone/1.m3u8")
    finally:
        cs._curl_once = old
    assert r["dead"] is True and "404" in r["reason"]


def test_non_http_urls_are_passed_through():
    """rtsp/其他协议粗筛不会判，直接放行去全探。"""
    r = cs.coarse_probe("rtsp://x/y")
    assert r["dead"] is False and r["reason"] == "not_http"


def test_disable_keeps_everything():
    urls = [f"http://h/{i}.m3u8" for i in range(5)]
    kept, rej = cs.screen(urls, enabled=False)
    assert kept == urls and rej == []


def test_rejections_are_traceable():
    m = {"http://dead/1.m3u8": {"dead": True, "reason": "connect_fail_twice", "ms": 8000,
                                 "tries": [{"verdict": "connect", "curl_exit": "7", "ms": 4000}]}}
    _kept, rej = cs.screen(list(m), probe=_stub(m))
    assert rej[0]["url"] == "http://dead/1.m3u8"
    assert rej[0]["reason"] == "connect_fail_twice" and rej[0]["ms"] == 8000
    assert rej[0]["tries"], "拒收要留下每次尝试的原始结果"


def test_cli_writes_evidence(tmp_path):
    tmp = str(tmp_path)
    cand = os.path.join(tmp, "cand.json")
    ev = os.path.join(tmp, "ev.json")
    out = os.path.join(tmp, "kept.json")
    json.dump([{"channel": "CCTV-2", "url": "rtsp://only/rtsp.m3u8"}, "http://b/2.m3u8"],
              open(cand, "w"))
    p = subprocess.run([sys.executable, TOOL, "--candidates", cand, "--out", out,
                        "--evidence", ev, "--disable"], capture_output=True, text=True)
    assert p.returncode == 0, p.stderr
    doc = json.load(open(ev, encoding="utf-8"))
    assert doc["candidates"] == 2 and doc["rejected_count"] == 0
    assert doc["to_full_probe"] == 2 and doc["enabled"] is False
