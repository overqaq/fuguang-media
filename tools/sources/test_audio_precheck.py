#!/usr/bin/env python3
"""音频预筛与 SLA 音频判定的口径测试（雷764 / 雷765）。

雷764：抽帧 OCR 之前先 ffprobe 音频，mp2 这类注定判死的线不该烧闸门预算；
雷765：SLA 的音频判定不能和可达共用并发，且「探测没跑成」不能当「源坏了」缓存 24h。
本测试钉住这几处，改回去就红。

跑法: python3 -m pytest tools/sources/test_audio_precheck.py -q
"""
from __future__ import annotations

import os
import sys

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
sys.path.insert(0, os.path.join(REPO, "tools", "sources"))
import audio_precheck  # noqa: E402
import check_source_sla as sla  # noqa: E402


def _write(tmp_path, text):
    p = os.path.join(str(tmp_path), "cand.m3u")
    open(p, "w", encoding="utf-8").write(text)
    return p


def test_parse_m3u_pairs_and_names(tmp_path):
    path = _write(tmp_path, "#EXTM3U\n"
                   '#EXTINF:-1 tvg-id="cctv15" tvg-name="CCTV-15" group-title="央视",CCTV-15\n'
                   "http://a.example/15.m3u8\n"
                   "#EXTINF:-1 无属性行,裸名\n"
                   "http://b.example/15.m3u8\n"
                   "#EXTINF:-1 x=1,只有头没有地址\n")
    got = audio_precheck.parse_m3u(path)
    assert got == [("CCTV-15", "http://a.example/15.m3u8"),
                   ("裸名", "http://b.example/15.m3u8")], "EXTINF/URL 成对解析错，预筛会漏线"


def test_deterministic_vs_transient_fail():
    # 确定性结论：编码不支持 / 没音轨 / 真静音 → 可缓存、不重探
    for note in ("bad_audio_codec:mp2", "no_audio", "silent_audio:-90.3dB"):
        assert sla._DETERMINISTIC_FAIL.match(note), f"{note} 该算确定性判死"
        assert not sla._TRANSIENT_FAIL.search(note), f"{note} 不该被重探"
    # 瞬时：探测本身没跑成 → 必须重探、不许进缓存（雷765 的假缺口来源）
    for note in ("ffprobe_fail", "volumedetect_fail", "exception:timeout", "timeout:timed out"):
        assert sla._TRANSIENT_FAIL.search(note), f"{note} 该重探，不能当源判死"
        assert not sla._DETERMINISTIC_FAIL.match(note)


def test_audio_concurrency_is_its_own_budget():
    src = open(os.path.join(REPO, "tools", "sources", "check_source_sla.py"),
               encoding="utf-8").read()
    assert "--audio-concurrency" in src, "音频探测又跟可达共用并发预算了（雷765）"
    assert "max(2, args.audio_concurrency or (args.concurrency // 3))" in src
    # 音频结果写缓存必须过确定性判断，不能整批 json.dump 进去
    assert 'if ok or _DETERMINISTIC_FAIL.match(note):' in src, "瞬时判死又被缓存 24h 了（雷765）"


def test_retry_before_final_verdict():
    src = open(os.path.join(REPO, "tools", "sources", "check_source_sla.py"),
               encoding="utf-8").read()
    assert "_TRANSIENT_FAIL.search(note)" in src, "并发阶段的瞬时失败没串行重探（雷765）"
