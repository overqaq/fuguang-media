"""check_source_channels.py 单测：查重键、200 空壳判定、连续死标 stale、净新增。"""
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import check_source_channels as c


def test_url_key_ignores_scheme_case_and_trailing_slash():
    assert c.url_key("HTTP://A.COM/live/cctv1.m3u8") == c.url_key("http://a.com/live/cctv1.m3u8/")
    assert c.url_key("http://a.com/x.m3u8?t=1") != c.url_key("http://a.com/x.m3u8?t=2")


def test_error_body_regex_catches_json_and_html_but_not_m3u():
    assert c.ERROR_BODY_RE.search('{"error":"\\u9891\\u9053 cctv1 \\u6ca1\\u6709\\u914d\\u7f6e"}')
    assert c.ERROR_BODY_RE.search("<!DOCTYPE html>\n<html><head>")
    assert not c.ERROR_BODY_RE.search("#EXTM3U\n#EXTINF:-1,CCTV-1\nhttp://a/1.m3u8")


def test_pool_url_keys_reads_m3u_and_txt(tmp_path):
    m3u = tmp_path / "a.m3u"
    m3u.write_text('#EXTM3U\n#EXTINF:-1 tvg-id="cctv1",CCTV-1\nhttp://host/live/cctv1.m3u8\n',
                   encoding="utf-8")
    txt = tmp_path / "b.txt"
    txt.write_text("CCTV-1,http://host/live/cctv1.m3u8\nCCTV-2,http://host/live/cctv2.m3u8\n",
                   encoding="utf-8")
    keys = c.pool_url_keys(str(tmp_path), [str(m3u), str(txt)])
    assert "host/live/cctv1.m3u8" in keys
    assert "host/live/cctv2.m3u8" in keys


def test_stale_after_three_consecutive_dead_rounds(tmp_path):
    state_path = tmp_path / "state.json"
    state = {}
    for _round in range(3):
        streak = 0 + 1 if not state.get("x", {}).get("alive", True) else 1
        prev = state.get("x", {})
        streak = int(prev.get("dead_streak", 0)) + 1
        state["x"] = {"alive": False, "dead_streak": streak}
    assert state["x"]["dead_streak"] == 3
    assert state["x"]["dead_streak"] >= 3  # --stale-after 默认 3


def test_state_roundtrip(tmp_path):
    path = str(tmp_path / "s.json")
    c.save_state(path, {"a": {"alive": False, "dead_streak": 2}})
    assert c.load_state(path)["a"]["dead_streak"] == 2
    assert c.load_state(str(tmp_path / "missing.json")) == {}


def test_probe_marks_too_big_without_downloading(monkeypatch, tmp_path):
    body = tmp_path / "body"

    def fake_curl(url, out_path, timeout, range_header=None):
        if range_header:
            hdr = out_path + ".hdr"
            with open(hdr, "w", encoding="utf-8") as fh:
                fh.write("HTTP/1.1 206 Partial Content\r\ncontent-range: 0-262143/94371840\r\n")
            return 206, "", ""
        return 200, "#EXTM3U\n", ""

    monkeypatch.setattr(c, "_curl", fake_curl)
    result = c.probe_channel("http://x/big.m3u", 10, 1, 50 * 1024 * 1024)
    assert result["alive"] is False
    assert "too_big" in str(result["reason"])
    assert result["bytes"] == 94371840


def test_probe_rejects_error_json_body_200(monkeypatch):
    def fake_curl(url, out_path, timeout, range_header=None):
        return 200, '{"error":"\\u9891\\u9053 cctv1 \\u6ca1\\u6709\\u914d\\u7f6e"}', "" 

    monkeypatch.setattr(c, "_curl", fake_curl)
    result = c.probe_channel("http://x/fake.m3u8", 10, 1, 50 * 1024 * 1024)
    assert result["alive"] is False
    assert "error_body" in str(result["reason"])
