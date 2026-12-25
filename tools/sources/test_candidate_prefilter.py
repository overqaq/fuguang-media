#!/usr/bin/env python3
"""挖掘端同主机预筛自测（第十一轮验收线 1/2）。

跑法: python3 -m pytest tools/sources/test_candidate_prefilter.py -q
不碰网络：候选和池子都用临时数据。
"""
from __future__ import annotations

import json
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import candidate_prefilter as cp  # noqa: E402

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
TOOL = os.path.join(REPO, "tools", "sources", "candidate_prefilter.py")

POOL = (
    "#EXTM3U\n"
    '#EXTINF:-1 tvg-id="cctv2" tvg-name="CCTV-2" group-title="央视",CCTV-2\n'
    "https://shangyan-livod-cdn.cmsrict.com/gitv_live/G_CCTV-2-HQ/G_CCTV-2-HQ.m3u8\n"
    '#EXTINF:-1 tvg-id="cctv2" tvg-name="CCTV-2" group-title="央视",CCTV-2\n'
    "http://116.77.33.98:44330/tsfile/live/0002_1.m3u8\n"
    '#EXTINF:-1 tvg-id="cctv4" tvg-name="CCTV-4" group-title="央视",CCTV-4\n'
    "http://other-host.example/live/cctv4.m3u8\n"
)


def _hosts():
    return cp.pool_hosts(POOL)


def test_scheme_variant_of_existing_line_is_dropped():
    """雷797 实锤那条：同 host 的 http 变体不该再花内容闸预算。"""
    cands = [("CCTV-2", "http://shangyan-livod-cdn.cmsrict.com/gitv_live/G_CCTV-2-HQ/G_CCTV-2-HQ.m3u8")]
    kept, dropped = cp.prefilter(cands, _hosts(), True)
    assert kept == []
    assert dropped[0]["reason"] == "same_host_in_pool"
    assert dropped[0]["clash_with"].startswith("https://shangyan-livod-cdn.cmsrict.com")


def test_different_host_candidate_is_untouched():
    cands = [("CCTV-2", "http://brand-new-host/live/cctv2.m3u8")]
    kept, dropped = cp.prefilter(cands, _hosts(), True)
    assert kept == cands and dropped == []


def test_host_rule_is_per_channel_not_global():
    """同主机用在**别的台**不算撞车——池子里 CCTV-4 用过的 host 不挡 CCTV-2 的候选。"""
    cands = [("CCTV-2", "http://other-host.example/live/cctv2.m3u8")]
    kept, dropped = cp.prefilter(cands, _hosts(), True)
    assert kept == cands and dropped == []


def test_port_and_case_do_not_make_a_new_host():
    """host 口径和 dedupe_gate 一致：hostname 小写、不含端口。"""
    assert cp.host_of("HTTP://Host.Example:8080/a.m3u8") == "host.example"
    cands = [("CCTV-2", "http://116.77.33.98:9999/tsfile/live/0002_1.m3u8")]
    kept, dropped = cp.prefilter(cands, _hosts(), True)
    assert kept == [] and dropped[0]["host"] == "116.77.33.98"


def test_channel_name_variants_match_the_pool():
    """候选写 CCTV2 / cctv-2 都要能撞上池子里的 CCTV-2（归一口径同 SLA/端上）。"""
    for name in ("CCTV2", "cctv-2", "CCTV-2"):
        cands = [(name, "http://shangyan-livod-cdn.cmsrict.com/other/x.m3u8")]
        kept, _dropped = cp.prefilter(cands, _hosts(), True)
        assert kept == [], f"{name} 没归一到 CCTV-2"


def test_switch_off_keeps_everything():
    """开关关掉 = 老行为，不偷偷改口径。"""
    cands = [("CCTV-2", "http://shangyan-livod-cdn.cmsrict.com/x/y.m3u8")]
    kept, dropped = cp.prefilter(cands, _hosts(), enabled=False)
    assert kept == cands and dropped == []


def test_reads_the_same_switch_as_the_producer():
    """雷742：口径只有一份——预筛读的是 dedupe_rules.json 里产出端那个键。"""
    live = json.load(open(os.path.join(REPO, "tools/sources/dedupe_rules.json"),
                           encoding="utf-8"))["live"]
    assert live.get("one_url_per_host_per_channel") is True
    assert cp.load_one_host_rule() is True
    assert cp.load_one_host_rule("/nonexistent/rules.json") is False


def test_cli_writes_traceable_evidence(tmp_path):
    tmp = str(tmp_path)
    cand = os.path.join(tmp, "cand.json")
    pool = os.path.join(tmp, "pool.m3u")
    out = os.path.join(tmp, "kept.json")
    ev = os.path.join(tmp, "ev.json")
    json.dump([{"channel": "CCTV-2",
                "url": "http://shangyan-livod-cdn.cmsrict.com/gitv_live/G_CCTV-2-HQ/G_CCTV-2-HQ.m3u8"},
               {"channel": "CCTV-2", "url": "http://fresh.example/a.m3u8"}],
              open(cand, "w"))
    open(pool, "w", encoding="utf-8").write(POOL)
    p = subprocess.run([sys.executable, TOOL, "--candidates", cand, "--pool", pool,
                        "--out", out, "--evidence", ev], capture_output=True, text=True)
    assert p.returncode == 0, p.stderr
    assert "候选 2 条 → 预筛掉 1 条" in p.stdout and "送内容闸 1 条" in p.stdout
    doc = json.load(open(ev, encoding="utf-8"))
    assert doc["candidates"] == 2 and doc["dropped_count"] == 1 and doc["to_content_gate"] == 1
    assert doc["rule"] == "live.one_url_per_host_per_channel" and doc["enabled"] is True
    assert doc["dropped"][0]["host"] == "shangyan-livod-cdn.cmsrict.com"
    assert json.load(open(out, encoding="utf-8"))[0]["url"] == "http://fresh.example/a.m3u8"
