#!/usr/bin/env python3
"""SLA 达标分母口径测试（老板 2026-12-23 14:25 收窄）。

口径：只算央视主频道 + 热门地方台；CCTV 付费子频道 / CGTN 多语种 / CETV1
不补源、不报警、不算缺口。名单正本在 `sla_scope_rules.json`。
本测试钉两件事：①该剔的变体一个都不能漏（马甲名直接接后缀，正则锚死就漏）；
②主频道和热门地方台不能被误剔（误剔等于把真缺口藏起来）。

跑法: python3 -m pytest tools/sources/test_sla_scope.py -q
"""
from __future__ import annotations

import collections

import os
import sys

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
sys.path.insert(0, os.path.join(REPO, "tools", "sources"))
import check_source_sla as sla  # noqa: E402
from prefilter_iptv import normalize_channel  # noqa: E402  走 SLA 脚本同一份归一

RULES = sla.load_scope(os.path.join(REPO, "tools", "sources", "sla_scope_rules.json"))

# 必须被剔除的（含马甲/后缀写法，实测线上都出现过）
MUST_EXCLUDE = [
    "CCTV第一剧场", "第一剧场", "CCTV风云音乐", "风云音乐 8M1080", "老故事8M",
    "CCTV世界地理", "世界地理", "CCTV兵器科技", "兵器科技", "CCTV央视台球",
    "央视台球", "CCTV高尔夫网球", "CCTV女性时尚", "CCTV怀旧剧场", "CCTV电视指南",
    "CCTV发现之旅", "CCTV文化精品", "央视文化精品", "CCTV央视购物", "卫生健康",
    "CHC动作电影", "CHC家庭影院", "CHC 高清电影",
    "CGTN", "CGTN 8M1080", "CGTN俄语", "CGTN法语 8M1080", "CGTN纪录",
    "CGTN西语", "CGTN阿拉伯语", "CGTN Global Biz (1080p)",
    "CETV1", "CETV1 8M1080", "CETV2", "CETV4",
]

# 必须留在分母里的：央视主频道 + 其清晰度/线路变体 + 热门地方台
MUST_KEEP = [
    "CCTV-1", "CCTV-2", "CCTV-3", "CCTV-4", "CCTV-5", "CCTV-5+", "CCTV-6",
    "CCTV-7", "CCTV-8", "CCTV-9", "CCTV-10", "CCTV-11", "CCTV-12", "CCTV-13",
    "CCTV-14", "CCTV-15", "CCTV-16", "CCTV-17", "CCTV4K",
    "浙江卫视", "北京卫视", "东方卫视", "湖南卫视",
]


def test_rules_loaded():
    assert RULES, "sla_scope_rules.json 读不出规则，分母会退回全央视系"
    assert {r[0] for r in RULES} == {"cctv_paid_subchannel", "cgtn", "cetv"}


def test_paid_and_cgtn_excluded():
    for name in MUST_EXCLUDE:
        rid, _ = sla.exclusion_id({"name": name}, RULES)
        assert rid, f"{name} 该被剔除但没命中（变体写法漏了，下一轮会当缺口冒出来）"


def test_main_and_hot_kept():
    for name in MUST_KEEP:
        rid, _ = sla.exclusion_id({"name": name}, RULES)
        assert not rid, f"{name} 被误剔了（主频道/热门台剔掉等于把真缺口藏起来）"


def test_main_channel_list_is_the_18():
    import json
    rules = json.load(open(os.path.join(REPO, "tools", "sources", "sla_scope_rules.json"),
                            encoding="utf-8"))
    main = rules["main_cctv_channels"]
    assert len(main) == 18, "主管验收口径是 18 台，逐台表行序变了表就对不上"
    assert "CCTV-15" in main and "CCTV-5+" in main
    for n in main:
        assert not sla.exclusion_id({"name": n}, RULES)[0], f"{n} 在主频道名单里却被剔除规则命中"


# ---- 马甲名归母台（主管 2026-12-23 15:2x 裁定，雷754 的正解）----

MERGES = {
    "CCTV-4": ["CCTV4欧洲咪咕", "CCTV4美洲", "CCTV4美洲 8M1080"],
    "CCTV-5+": ["CCTV5+ 8M1080"],
    "CCTV-16": ["CCTV-16 4K"],
}


def test_alias_file_maps_variants_to_parent():
    """别名表是单层查表（不做传递），所以指向 cctv4欧洲/cctv4美洲 的必须直接改指 cctv4。"""
    for parent, variants in MERGES.items():
        assert normalize_channel(parent), parent
        for v in variants:
            got = normalize_channel(v)
            assert got == normalize_channel(parent), f"{v} 归一成 {got}，没归进 {parent}"


def test_merge_unions_urls_and_never_loses_any():
    """归一后母台 URL 只增不减（主管硬条件：不能把母台已达标的 3 条搞掉）。"""
    chans = [
        {"id": "cctv4", "name": "CCTV-4", "urls": [{"url": "http://a"}, {"url": "http://b"}]},
        {"id": "cctv4欧洲", "name": "CCTV4欧洲咪咕", "urls": [{"url": "http://c"}, {"url": "http://a"}]},
        {"id": "cctv4美洲", "name": "CCTV4美洲", "urls": [{"url": "http://d"}]},
    ]
    merged, merges = sla.merge_alias_channels(chans)
    assert len(merged) == 1 and len(merges) == 1
    base = merged[0]
    assert base["name"] == "CCTV-4", "母台必须是 CCTV-4，不能拿马甲当母台"
    urls = [u["url"] for u in base["urls"]]
    assert len(urls) == len(set(urls)), "并集里 URL 重复了"
    assert {"http://a", "http://b"} <= set(urls), "母台原有的线丢了"
    assert set(urls) == {"http://a", "http://b", "http://c", "http://d"}
    assert base["merged_from"] == ["CCTV4欧洲咪咕", "CCTV4美洲"]


def test_merge_keeps_unrelated_channels_alone():
    chans = [{"id": "cctv1", "name": "CCTV-1", "urls": [{"url": "http://1"}]},
             {"id": "zj", "name": "浙江卫视", "urls": [{"url": "http://2"}]},
             {"id": "cctv4k", "name": "CCTV4K", "urls": [{"url": "http://3"}]}]
    merged, merges = sla.merge_alias_channels(chans)
    assert len(merged) == 3 and not merges, "不相干的台被误并了"


def test_paid_subchannel_variant_does_not_leak_into_parent():
    """先剔后并：付费子频道就算归一得跟主频道近，也不能把自己的线灌进母台。"""
    chans = [{"id": "cctv4", "name": "CCTV-4", "urls": [{"url": "http://a"}]},
             {"id": "dyjc", "name": "CCTV第一剧场", "urls": [{"url": "http://paid"}]}]
    kept = [c for c in chans if not sla.exclusion_id(c, RULES)[0]]
    merged, _ = sla.merge_alias_channels(kept)
    assert len(merged) == 1 and len(merged[0]["urls"]) == 1


# ---- 2026-12-23 口径再收窄：只要央视主频道 + 热门卫视，其他小电视台不再维护/显示 ----

import json


def test_hot_satellite_list_is_the_9():
    rules = json.load(open(os.path.join(REPO, "tools", "sources", "sla_scope_rules.json"),
                           encoding="utf-8"))
    sats = rules["hot_satellite_channels"]
    assert len(sats) == 9
    assert set(sats) == {
        "湖南卫视", "浙江卫视", "江苏卫视", "东方卫视", "北京卫视",
        "广东卫视", "深圳卫视", "安徽卫视", "山东卫视",
    }


def test_allowlist_is_18_cctv_plus_9_satellites():
    rules_path = os.path.join(REPO, "tools", "sources", "sla_scope_rules.json")
    allowed = sla.load_allowed_channels(rules_path)
    assert len(allowed) == 27
    for name in ("CCTV-1", "CCTV-5+", "CCTV-16", "CCTV-17", "湖南卫视", "山东卫视"):
        assert sla.normalize_channel(name) in allowed, name
    for name in ("靖江新闻综合", "CCTV4K", "CCTV第一剧场", "CGTN", "CETV1", "凤凰卫视"):
        assert sla.normalize_channel(name) not in allowed, name


def test_apply_allowlist_drops_small_and_marks_allowed_hot():
    rules_path = os.path.join(REPO, "tools", "sources", "sla_scope_rules.json")
    allowed = sla.load_allowed_channels(rules_path)
    chans = [
        {"name": "CCTV-1", "urls": []},
        {"name": "CCTV-16", "urls": []},
        {"name": "CCTV-5+", "urls": []},
        {"name": "湖南卫视", "urls": [], "hot": False},
        {"name": "浙江卫视", "urls": []},
        {"name": "靖江新闻综合", "urls": []},
        {"name": "CCTV第一剧场", "urls": []},
        {"name": "凤凰卫视", "urls": []},
    ]
    kept, dropped = sla.apply_scope_allowlist(chans, allowed)
    assert dropped == 3, f"应只保留 5 个口径内台，实际 kept={[c['name'] for c in kept]}"
    assert [c["name"] for c in kept] == ["CCTV-1", "CCTV-16", "CCTV-5+", "湖南卫视", "浙江卫视"]
    assert all(c["hot"] is True for c in kept)


# ---- 雷778：usable 必须台标/台名对得上频道（cctv8k 冒充 CCTV-8 不算可用）----

def test_uhd_suffix_line_does_not_count_for_main_channel():
    """cctv8k 是 CCTV-8K 超高清，不是 CCTV-8：可达+有声也不能计入 CCTV-8 可用。"""
    assert sla.content_reject("http://107.150.60.122/live/cctv8k.m3u8", "CCTV-8", {})
    assert sla.content_reject("http://38.75.136.137:98/gslb/dsdqpub/cctv8k.m3u8?auth=x", "CCTV-8", {})
    assert sla.content_reject("http://h/cctv4k.m3u8", "CCTV-4", {})


def test_quality_suffix_still_counts():
    """hd/清晰度后缀是同一台的不同码率，不能误剔（误剔等于把真可用线踢掉）。"""
    assert not sla.content_reject("http://38.75.136.137:98/gslb/dsdqpub/cctv8hd.m3u8?auth=x", "CCTV-8", {})
    assert not sla.content_reject("http://h/720p/cctv8.m3u8", "CCTV-8", {})
    assert not sla.content_reject("http://h/live/cctv15hd.m3u8", "CCTV-15", {})
    assert not sla.content_reject("https://x/gitv_live/G_CCTV-8-HQ/G_CCTV-8-HQ.m3u8", "CCTV-8", {})


def test_plus_spelling_not_false_positive():
    """CCTV-5+ 的常见写法 cctv5plus 不能被当不同台（误剔会让达标数假摔）。"""
    assert not sla.content_reject("http://h/live/cctv5plus.m3u8", "CCTV-5+", {})


def test_wrong_number_line_rejected_and_tokenless_line_kept():
    assert sla.content_reject("http://h/720p/cctv6.m3u8", "CCTV-8", {})
    # tsfile 号位线 URL 里没台名，没判定过就不误剔
    assert not sla.content_reject("http://221.13.234.42:9901/tsfile/live/0008_1.m3u8?key=x", "CCTV-8", {})


def test_verdict_evidence_overrides():
    v = {"http://a": {"verdict": "wrong_channel", "channel": "CCTV-8"},
         "http://b": {"verdict": "confirmed", "channel": "CCTV-8"},
         "http://c": {"verdict": "ad_loop", "channel": "CCTV-8"}}
    assert sla.content_reject("http://a", "CCTV-8", v).startswith("content:wrong_channel")
    assert sla.content_reject("http://c", "CCTV-8", v).startswith("content:ad_loop")
    # confirmed 放行，哪怕 URL 写法可疑
    assert not sla.content_reject("http://b", "CCTV-8", v)


# ---- 雷819：判定缓存是 `id|name|url` 复合键，按整键查会一条也查不中 ----

def test_composite_cache_key_maps_to_url(tmp_path):
    """verify_live_content 的缓存键是 `id|name|url`；SLA 必须按 URL 查到判定。
    查不中就退回 token 猜台名，已验明台标的 cctv8k 会被当冒充台踢掉（假缺口）。"""
    import json
    cache = {"cctv8|CCTV-8|http://h/live/cctv8k.m3u8": {"verdict": "confirmed", "reason": "台标 CCTV8", "at": 1},
             "cctv9|CCTV-9|http://h/live/cctv9hd.m3u8": {"verdict": "ad_loop", "reason": "x", "at": 1}}
    p = str(tmp_path / "content_cache.json")
    with open(p, "w", encoding="utf-8") as fh:
        json.dump(cache, fh)
    v = sla.load_content_verdicts([p])
    assert v["http://h/live/cctv8k.m3u8"]["verdict"] == "confirmed"
    assert v["http://h/live/cctv9hd.m3u8"]["verdict"] == "ad_loop"
    assert not sla.content_reject("http://h/live/cctv8k.m3u8", "CCTV-8", v)
    assert sla.content_reject("http://h/live/cctv9hd.m3u8", "CCTV-9", v).startswith("content:ad_loop")



# ---- 雷831：no_audio 不是确定性结论，24h 照抄会把好线冻成一整天假缺口 ----

def test_no_audio_cache_expires_fast(tmp_path):
    """no_audio 一半是「当时那次没取到流」，缓存寿命必须短；
    编码不支持（mp2）和可用结论仍按默认 24h，别把音频预算烧光。"""
    import json
    import time
    now = time.time()
    cache = {
        "http://flip/live.m3u8": {"ok": False, "note": "no_audio", "at": now - 3 * 3600},
        "http://fresh/live.m3u8": {"ok": False, "note": "no_audio", "at": now - 60},
        "http://mp2/live.m3u8": {"ok": False, "note": "bad_audio_codec:mp2", "at": now - 3 * 3600},
        "http://ok/live.m3u8": {"ok": True, "note": "audio_ok:aac", "at": now - 3 * 3600},
    }
    p = str(tmp_path / "audio_cache.json")
    with open(p, "w", encoding="utf-8") as fh:
        json.dump(cache, fh)
    got = sla.load_cache(p, 24.0)
    assert "http://flip/live.m3u8" not in got, "no_audio 过期必须重探，不能照抄旧判死"
    assert "http://fresh/live.m3u8" in got, "短寿命内还是复用，别每条都重探"
    assert "http://mp2/live.m3u8" in got, "编码不在白名单是确定性结论，照旧 24h"
    assert "http://ok/live.m3u8" in got


def test_repo_verdict_file_is_loadable():
    """种子位的判定文件必须能被 SLA 读到，否则雷778 这层形同虚设。"""
    paths = sla.default_verdict_paths()
    assert paths, "找不到任何内容判定文件"
    v = sla.load_content_verdicts(paths)
    assert v, "判定文件读不出条目"
    conf = [u for u, r in v.items() if r.get("verdict") == "confirmed"]
    assert conf, "没有一条 confirmed 判定"


# ---- 雷785：可达只一轮会把 GSLB 族活线判死，失败线必须补第二轮 ----

def _fake_probe(fail_urls):
    """`fail_urls` 里的线**第一次**探失败、之后再探成功（模拟 GSLB 一次连不上，雷732）。"""
    attempts = collections.Counter()

    def probe(url, timeout=6.0):
        attempts[url] += 1
        if url in fail_urls and attempts[url] == 1:
            return {"ok": False, "why": "http 502"}
        return {"ok": True}
    probe.attempts = attempts
    return probe


def test_round2_rescues_line_that_failed_round1():
    """一轮失败 → 二轮成功 → 可达置真（这样才会进音频探测、才可能计入可用）。"""
    probe = _fake_probe({"http://gslb/flap.m3u8"})
    assert probe("http://gslb/flap.m3u8")["ok"] is False, "第一轮这条线是失败的"
    jobs = [(0, 0, "http://good/live.m3u8"), (0, 1, "http://gslb/flap.m3u8")]
    reach = {(0, 0): True, (0, 1): False}
    slept = []
    rescued = sla.second_reach_round(jobs, reach, probe, delay=15.0,
                                     sleeper=lambda s: slept.append(s))
    assert rescued == [(0, 1)], rescued
    assert reach[(0, 1)] is True
    assert slept == [15.0], f"必须真等 15s 再探（雷732 间隔），实际 {slept}"


def test_round2_only_probes_failed_lines():
    """全量不重跑：一轮已可达的线不能再探（否则时长翻倍，验收线要求 secs 不翻倍）。"""
    jobs = [(0, 0, "http://good/a.m3u8"), (0, 1, "http://good/b.m3u8"),
            (0, 2, "http://bad/c.m3u8")]
    reach = {(0, 0): True, (0, 1): True, (0, 2): False}
    probe = _fake_probe({"http://bad/c.m3u8"})
    sla.second_reach_round(jobs, reach, probe, delay=0, sleeper=lambda s: None)
    total = sum(probe.attempts.values())
    assert total == 1, f"只该探失败那 1 条，实际探了 {total} 次"
    assert probe.attempts.get("http://good/a.m3u8", 0) == 0


def test_round2_keeps_dead_line_dead():
    """两轮都不通才算死：二轮仍失败不能翻案。"""
    jobs = [(0, 0, "http://dead/x.m3u8")]
    reach = {(0, 0): False}
    rescued = sla.second_reach_round(jobs, reach, lambda u, t=6.0: {"ok": False},
                                     delay=0, sleeper=lambda s: None)
    assert rescued == [] and reach[(0, 0)] is False


def test_round2_disabled_by_negative_delay():
    """--reach-retry-delay 负数关掉二轮（快速自检用），不能真去 sleep 负数。"""
    jobs = [(0, 0, "http://gslb/flap.m3u8")]
    reach = {(0, 0): False}
    probe = _fake_probe({"http://gslb/flap.m3u8"})
    out = sla.second_reach_round(jobs, reach, probe, delay=-1, sleeper=lambda s: None)
    assert out == [] and sum(probe.attempts.values()) == 0


def test_round2_no_failed_lines_no_sleep():
    """全可达时不该白等 15s（否则每轮白加半分钟）。"""
    jobs = [(0, 0, "http://good/a.m3u8")]
    reach = {(0, 0): True}
    slept = []
    out = sla.second_reach_round(jobs, reach, lambda u, t=6.0: {"ok": True},
                                 delay=15.0, sleeper=lambda s: slept.append(s))
    assert out == [] and slept == []
