#!/usr/bin/env python3
"""内容真实性校验单测（`python3 -m pytest tools/sources/test_verify_live_content.py -q`）。

全部离线：喂假播放列表、假 OCR 文本，盯判定口径本身，不碰网络。
"""
from __future__ import annotations

import copy
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import verify_live_content as v  # noqa: E402

RULES = copy.deepcopy(v.DEFAULT_RULES_DICT)
RULES["loop_recheck_gap_seconds"] = 0


def _live(n: int = 6, dur: float = 4.0, endlist: bool = False) -> str:
    lines = ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:6"]
    for i in range(n):
        lines.append(f"#EXTINF:{dur},\nseg{i}.ts")
    if endlist:
        lines.append("#EXT-X-ENDLIST")
    return "\n".join(lines)


def _vod(total: float = 120.0, n: int = 12) -> str:
    per = total / n
    lines = ["#EXTM3U", "#EXT-X-PLAYLIST-TYPE:VOD"]
    for i in range(n):
        lines.append(f"#EXTINF:{per:.3f},\nloop{i}.ts")
    lines.append("#EXT-X-ENDLIST")
    return "\n".join(lines)


# ------------------------------------------------------------- 播放列表判定


def test_http_get_bypasses_system_proxy():
    """雷833：macOS 上 urllib 会跟着**会话/系统代理**走（clash-verge 把系统代理指到
    127.0.0.1:7897，launchd 轮里实测拉播放列表全绕本地代理，整轮从 7 分钟拖到 38 分钟）。
    内容闸必须显式直连：opener 里不许带任何生效代理，且会话里塞了 http_proxy 也不受影响。"""
    import http.server
    import threading

    assert all(getattr(h, "proxies", {}) == {} for h in v._NO_PROXY_OPENER.handlers), \
        "内容闸的 opener 不能带生效代理（空 ProxyHandler 或干脆没装）"

    class _H(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            self.send_response(200)
            self.send_header("Content-Type", "application/x-mpegURL")
            self.end_headers()
            self.wfile.write(b"#EXTM3U\n")

        def log_message(self, *a):
            pass

    srv = http.server.HTTPServer(("127.0.0.1", 0), _H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    url = f"http://127.0.0.1:{srv.server_address[1]}/live.m3u8"
    saved = {k: os.environ.get(k) for k in ("http_proxy", "no_proxy", "NO_PROXY")}
    os.environ["http_proxy"] = "http://127.0.0.1:1"   # 没人监听的端口：走代理必挂
    os.environ.pop("no_proxy", None)                  # 不然 127.0.0.1 被豁免，测不出差别
    os.environ.pop("NO_PROXY", None)
    try:
        data, err = v.http_get(url, timeout=5)
        assert data and b"#EXTM3U" in data, f"内容闸被会话代理劫了：{err}"
    finally:
        for k, val in saved.items():
            if val is None:
                os.environ.pop(k, None)
            else:
                os.environ[k] = val
        srv.shutdown()
def test_live_playlist_advances_is_not_a_loop():
    pl = v.parse_playlist(_live())
    assert pl.ok and not pl.is_master
    assert abs(pl.total_seconds - 24.0) < 0.01
    # 隔几秒再拉，段号往前走了 → 不是循环
    later = v.parse_playlist(_live(n=6, dur=4.0))
    later.segments = ["new1.ts", "new2.ts"]
    assert v.decide(pl, later.loop_signature(), 4, 0.2, "CCTV1", {"cctv": 1, "satellite": "", "hints": []},
                    -22.0, RULES)[0] == "confirmed"


def test_master_playlist_is_detected_and_variant_picked():
    text = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2560000\nhttp://x/720p.m3u8\n"
    pl = v.parse_playlist(text)
    assert pl.is_master
    assert v.pick_variant(text, "http://host/live/index.m3u8") == "http://x/720p.m3u8"


def test_non_m3u8_body_is_unverified_not_alive():
    pl = v.parse_playlist("<html>502 Bad Gateway</html>")
    assert not pl.ok
    verdict, reason = v.decide(pl, "", 0, 0.0, "", {"cctv": 1, "satellite": "", "hints": []}, None, RULES)
    assert verdict == "unverified"
    assert "拉不通" in reason


# ---------------------------------------------------------------- 台标匹配

def test_logo_match_for_cctv():
    exp = v.channel_expectation("CCTV-1", "cctv1")
    assert exp["cctv"] == 1
    assert v.match_logo("CCTV 1 综合", exp)[0] == "match"
    assert v.match_logo("CCTV-1", exp)[0] == "match"


def test_logo_reads_a_different_cctv_is_wrong_channel():
    """老板实锤那种：挂着 CCTV1 的名字，画面台标是别的台。"""
    exp = v.channel_expectation("CCTV-1", "cctv1")
    verdict, reason = v.decide(
        v.parse_playlist(_live()), "seg7.ts|seg8.ts", 4, 0.1, "CCTV5 体育", exp, -25.0, RULES,
    )
    assert verdict == "wrong_channel"
    assert "CCTV5" in reason


def test_logo_none_is_unverified_not_alive():
    exp = v.channel_expectation("CCTV-1", "cctv1")
    verdict, _ = v.decide(v.parse_playlist(_live()), "", 4, 0.1, "", exp, -25.0, RULES)
    assert verdict == "unverified"


def test_satellite_logo_matches_and_other_satellite_is_wrong():
    exp = v.channel_expectation("湖南卫视", "")
    assert v.match_logo("湖南卫视 芒果", exp)[0] == "match"
    assert v.match_logo("浙江卫视", exp)[0] == "other"


def test_channel_hint_counts_as_match():
    exp = v.channel_expectation("CCTV-9", "cctv9")
    assert v.match_logo("纪录 高清", exp)[0] == "match"


# ------------------------------------------------------------------ 广告流

def test_short_loop_without_logo_is_ad_loop():
    """短循环 + 段不推进 + 读不出台标 = 广告循环流，直接剔。"""
    pl = v.parse_playlist(_vod(total=120.0))
    verdict, reason = v.decide(pl, pl.loop_signature(), 4, 0.99, "", {"cctv": 1, "satellite": "", "hints": []},
                               -20.0, RULES)
    assert verdict == "ad_loop"
    assert "短循环" in reason


def test_short_loop_but_with_logo_is_still_confirmed():
    pl = v.parse_playlist(_vod(total=120.0))
    verdict, _ = v.decide(pl, pl.loop_signature(), 4, 0.99, "CCTV1", {"cctv": 1, "satellite": "", "hints": []},
                          -20.0, RULES)
    assert verdict == "confirmed"


def test_long_loop_is_not_flagged_as_ad():
    pl = v.parse_playlist(_vod(total=3600.0, n=120))
    verdict, _ = v.decide(pl, pl.loop_signature(), 4, 0.99, "", {"cctv": 1, "satellite": "", "hints": []},
                          -20.0, RULES)
    assert verdict == "unverified"


def test_silence_is_reported_in_unverified_reason():
    pl = v.parse_playlist(_live())
    verdict, reason = v.decide(pl, "", 4, 0.1, "", {"cctv": 1, "satellite": "", "hints": []}, -80.0, RULES)
    assert verdict == "unverified"
    assert "静音" in reason


# ------------------------------------------------------------------- m3u 往返

def test_m3u_roundtrip_keeps_channels_and_urls(tmp_path):
    src = tmp_path / "a.m3u"
    src.write_text(
        "#EXTM3U\n# note\n"
        '#EXTINF:-1 tvg-id="cctv1" tvg-name="CCTV-1" group-title="央视" x-source="baseline" x-rank="1",CCTV-1\n'
        "http://a/1.m3u8\n"
        '#EXTINF:-1 tvg-id="cctv1" tvg-name="CCTV-1" group-title="央视" x-source="guovin" x-rank="2",CCTV-1\n'
        "http://b/1.m3u8\n",
        encoding="utf-8",
    )
    header, channels = v.load_m3u_channels(str(src))
    assert len(channels) == 1 and len(channels[0]["urls"]) == 2
    channels[0]["urls"] = channels[0]["urls"][:1]
    text = v.render_m3u(header, channels, note="gate")
    assert "http://a/1.m3u8" in text and "http://b/1.m3u8" not in text
    again_path = tmp_path / "b.m3u"
    again_path.write_text(text, encoding="utf-8")
    _, again = v.load_m3u_channels(str(again_path))
    assert len(again) == 1 and len(again[0]["urls"]) == 1
    assert again[0]["urls"][0]["source"] == "baseline"


# ------------------------------------------------------------ 音频（没声音）

def _audio(codecs=("aac",), mean=-22.0, has=True):
    return {"has_audio": has, "audio_codecs": list(codecs), "mean_volume_db": mean,
            "max_volume_db": -1.0}


def test_matching_logo_but_no_audio_track_is_dropped():
    """台标对得上但整条流没音轨 = 播放无声，不能算 confirmed。"""
    pl = v.parse_playlist(_live())
    verdict, reason = v.decide(pl, "", 4, 0.1, "CCTV4", {"cctv": 4, "satellite": "", "hints": []},
                               None, RULES, _audio(has=False))
    assert verdict == "no_audio"
    assert "音轨" in reason


def test_matching_logo_but_silent_audio_is_dropped():
    pl = v.parse_playlist(_live())
    verdict, reason = v.decide(pl, "", 4, 0.1, "CCTV4", {"cctv": 4, "satellite": "", "hints": []},
                               None, RULES, _audio(mean=-91.0))
    assert verdict == "silent_audio"
    assert "静音" in reason


def test_mp2_audio_is_flagged_because_android_cannot_guarantee_it():
    """老板实锤那种：CCTV-4 rank1/rank2 是 mp2，台标对但手机上没声音。"""
    pl = v.parse_playlist(_live())
    verdict, reason = v.decide(pl, "", 4, 0.1, "CCTV4", {"cctv": 4, "satellite": "", "hints": []},
                               None, RULES, _audio(codecs=("mp2",)))
    assert verdict == "bad_audio_codec"
    assert "mp2" in reason


def test_aac_audio_with_matching_logo_is_confirmed():
    pl = v.parse_playlist(_live())
    verdict, _ = v.decide(pl, "", 4, 0.1, "CCTV4", {"cctv": 4, "satellite": "", "hints": []},
                          None, RULES, _audio(codecs=("aac",)))
    assert verdict == "confirmed"


def test_wrong_channel_beats_audio_check():
    """错台是更根本的错，先报错台。"""
    pl = v.parse_playlist(_live())
    verdict, _ = v.decide(pl, "", 4, 0.1, "CCTV5", {"cctv": 4, "satellite": "", "hints": []},
                          None, RULES, _audio(has=False))
    assert verdict == "wrong_channel"


def test_audio_rules_are_configurable():
    """白名单可配：把 mp2 加进去就不算坏编码。"""
    rules = copy.deepcopy(RULES)
    rules["android_audio_codecs"] = list(rules["android_audio_codecs"]) + ["mp2"]
    pl = v.parse_playlist(_live())
    verdict, _ = v.decide(pl, "", 4, 0.1, "CCTV4", {"cctv": 4, "satellite": "", "hints": []},
                          None, rules, _audio(codecs=("mp2",)))
    assert verdict == "confirmed"


def test_repo_audio_rules_file_ships_the_new_verdicts():
    rules = v.load_rules(v.DEFAULT_RULES)
    for verdict in ("no_audio", "silent_audio", "bad_audio_codec"):
        assert verdict in rules["drop_verdicts"], verdict
    assert "aac" in rules["android_audio_codecs"] and "mp2" not in rules["android_audio_codecs"]


# ------------------------------------------- 误判回归：码率角标别当台标编号

# 闸门第一轮把付费频道误判成错台，OCR 原文长这样（角标是码率档，不是台标编号）
OVERLAY_OCR = "CCTV 1080/50I 第一剧场 CCTV 980 780 580 380 2.0 5.0 10.0"


def test_bitrate_overlay_is_not_read_as_channel_number():
    exp = v.channel_expectation("第一剧场", "diyijuchang")
    verdict, why = v.match_logo(OVERLAY_OCR, exp)
    assert verdict == "match", why          # 画面里就有「第一剧场」字样
    assert "CCTV10" not in why


def test_cctv1080_does_not_become_cctv10_for_a_cctv_channel():
    """CCTV-1 的流里 OCR 读到 `CCTV 1080/50I` 不能判成「台标是 CCTV10」。"""
    exp = v.channel_expectation("CCTV-1", "cctv1")
    verdict, _ = v.match_logo("CCTV 1080/50I 综合频道", exp)
    assert verdict == "match"               # 靠「综合」栏目字样对上，不是靠 1080


def test_real_cctv_number_still_detected():
    exp = v.channel_expectation("CCTV-13", "cctv13")
    assert v.match_logo("CCTV13 新闻", exp)[0] == "match"
    assert v.match_logo("CCTV13 新闻", v.channel_expectation("CCTV-1", "cctv1"))[0] == "other"


def test_fuzzy_name_match_tolerates_ocr_typos():
    """付费频道台标被 OCR 读错字（风→川）也要认出来，别误杀成错台。"""
    exp = v.channel_expectation("风云剧场", "fengyunjuchang")
    verdict, why = v.match_logo("CCTV 1080/50I 川云剧场 980 780", exp)
    assert verdict == "match", why


def test_paid_channel_with_bare_cctv_logo_is_not_wrong_channel():
    """付费频道挂着 CCTV 总标（没编号）不算错台，最多算读不出。"""
    exp = v.channel_expectation("兵器科技", "bjkj")
    verdict, _ = v.match_logo("CCTV 1080/50I 兵器科技", exp)
    assert verdict == "match"
