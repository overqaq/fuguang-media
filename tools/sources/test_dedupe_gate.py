#!/usr/bin/env python3
"""去重闸门单测（`python3 -m pytest tools/sources/test_dedupe_gate.py -q`）。

盯的是「推上去会不会出现重复频道行」这条老板硬线，以及规则可配置性。
"""
from __future__ import annotations

import copy
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import dedupe_gate as gate  # noqa: E402

# 内置默认（min_channels=1）做小 fixture 的底座；仓库里那份 dedupe_rules.json
# 单独用 test_repo_rules_file_is_valid 盯。
RULES = copy.deepcopy(gate.DEFAULT_RULES_DICT)


def _m3u(*lines: str) -> str:
    return "#EXTM3U\n# header\n" + "\n".join(lines) + "\n"


def _entry(name: str, url: str, group: str = "央视", tvg_id: str = "", rank: int = 1, source: str = "pool") -> str:
    return (f'#EXTINF:-1 tvg-id="{tvg_id}" tvg-name="{name}" group-title="{group}"'
            f' x-source="{source}" x-rank="{rank}",{name}\n{url}')


def _run(entries, rules=None):
    return gate.dedupe_live(entries, (rules or RULES)["live"])


# ------------------------------------------------------------------ 同名

def test_same_channel_different_quality_suffixes_merges_into_one():
    """CCTV-1 / CCTV1综合 / CCTV-1高清 是同一个台（口径同端上 ChannelNormalizer）。"""
    text = _m3u(
        _entry("CCTV-1", "http://a/1.m3u8", tvg_id="cctv1"),
        _entry("CCTV1综合", "http://b/1.m3u8", tvg_id="cctv1"),
        _entry("CCTV-1高清", "http://c/1.m3u8", tvg_id="cctv1"),
        _entry("湖南卫视", "http://d/hn.m3u8", group="卫视", tvg_id="hunantv"),
    )
    _, entries = gate.parse_m3u(text)
    merged, report = _run(entries)
    assert report["channels_in"] == 4
    assert report["channels_out"] == 2
    assert report["urls_out"] == 4, "合并要保住全部线，不能顺手丢掉"
    assert report["ok"]


def test_duplicate_names_across_groups_merge_not_drop():
    text = _m3u(
        _entry("凤凰卫视", "http://a/ph.m3u8", group="卫视", tvg_id=""),
        _entry("凤凰卫视", "http://b/ph2.m3u8", group="港澳台", tvg_id=""),
    )
    _, entries = gate.parse_m3u(text)
    merged, report = _run(entries)
    assert report["channels_out"] == 1
    assert len(merged[0].urls) == 2


# ------------------------------------------------------------ 同流地址

def test_same_url_under_two_names_merges():
    """同一个流挂两个台名 = 重复频道（跨源收家常形态）。"""
    text = _m3u(
        _entry("CCTV-2", "http://shared/x.m3u8", tvg_id="cctv2"),
        _entry("中央电视台二套", "http://shared/x.m3u8", tvg_id="cctv2b"),
    )
    _, entries = gate.parse_m3u(text)
    merged, report = _run(entries)
    assert report["channels_out"] == 1
    assert report["urls_out"] == 1


def test_url_normalisation_treats_default_port_and_trailing_slash_as_same():
    assert gate.normalize_url("http://H.COM:80/live/") == gate.normalize_url("http://h.com/live")
    assert gate.normalize_url("https://h.com:443/live") == gate.normalize_url("https://h.com/live")
    assert gate.normalize_url("http://h.com/live") != gate.normalize_url("http://h.com/live2")


def test_same_tvg_id_merges_even_with_different_names():
    text = _m3u(
        _entry("CCTV-4K", "http://a/4k.m3u8", tvg_id="cctv4"),
        _entry("CCTV4", "http://b/4.m3u8", tvg_id="cctv4"),
    )
    _, entries = gate.parse_m3u(text)
    merged, report = _run(entries)
    assert report["channels_out"] == 1


# ------------------------------------------------------------------ 坏线

def test_drop_url_regex_removes_non_stream_urls():
    text = _m3u(
        _entry("某台", "http://127.0.0.1/x.m3u8"),
        _entry("另一个台", "http://ok/y.m3u8"),
    )
    _, entries = gate.parse_m3u(text)
    rules = copy.deepcopy(RULES)
    rules["live"]["drop_url_regex"] = [r"^https?://(127\.0\.0\.1|localhost|0\.0\.0\.0)"]
    merged, report = _run(entries, rules)
    assert report["dropped_url_count"] == 1
    assert report["channels_out"] == 1, "本地地址那条被压掉后没线了 = 空频道不进清单"


def test_channel_with_no_urls_is_dropped():
    text = _m3u(
        _entry("好台", "http://ok/y.m3u8"),
        _entry("坏台", "http://localhost/z.m3u8"),
    )
    _, entries = gate.parse_m3u(text)
    rules = copy.deepcopy(RULES)
    rules["live"]["drop_url_regex"] = [r"^https?://(127\.0\.0\.1|localhost|0\.0\.0\.0)"]
    merged, report = _run(entries, rules)
    assert [e.name for e in merged] == ["好台"]
    assert report["dropped_channel_count"] == 1


def test_max_urls_per_channel_caps_and_keeps_alive_first():
    lines = []
    for i in range(1, 6):
        lines.append(_entry("堆线台", f"http://u/{i}.m3u8", tvg_id="dup", rank=i))
    _, entries = gate.parse_m3u(_m3u(*lines))
    rules = copy.deepcopy(RULES)
    rules["live"]["max_urls_per_channel"] = 2
    merged, report = _run(entries, rules)
    assert report["channels_out"] == 1
    assert len(merged[0].urls) == 2
    assert report["dropped_url_count"] == 3


# -------------------------------------------------------------- 边界与配置

def test_min_channels_below_bound_fails_the_gate():
    text = _m3u(_entry("只有一台", "http://a/1.m3u8"))
    _, entries = gate.parse_m3u(text)
    rules = copy.deepcopy(RULES)
    rules["live"]["min_channels"] = 5
    _, report = _run(entries, rules)
    assert report["ok"] is False
    assert any("channels_below_min" in p for p in report["problems"])


def test_rules_are_configurable_dedupe_by_can_be_narrowed():
    """关掉台标/同名规则后，同台标不同名的两个条目不再被合并（规则可配，不是写死）。"""
    text = _m3u(
        _entry("CCTV-4K", "http://a/4k.m3u8", tvg_id="cctv4"),
        _entry("CCTV4", "http://b/4.m3u8", tvg_id="cctv4"),
    )
    _, entries = gate.parse_m3u(text)
    rules = copy.deepcopy(RULES)
    rules["live"]["dedupe_by"] = ["url"]
    _, report = _run(entries, rules)
    assert report["channels_out"] == 2
    rules["live"]["dedupe_by"] = ["tvg_id", "name", "url"]
    _, report = _run(entries, rules)
    assert report["channels_out"] == 1


def test_rules_file_is_loaded_and_overrides_defaults(tmp_path):
    rules_path = tmp_path / "rules.json"
    rules_path.write_text('{"live": {"min_channels": 999}}', encoding="utf-8")
    rules = gate.load_rules(str(rules_path))
    assert rules["live"]["min_channels"] == 999
    assert rules["live"]["dedupe_by"] == ["tvg_id", "name", "url"], "没写的键要保留默认"


def test_repo_rules_file_is_valid():
    """仓库里那份规则文件是线上周期真正读的，写环了必须在这里红。"""
    rules = gate.load_rules(gate.DEFAULT_RULES)
    assert rules["live"]["dedupe_by"] == ["tvg_id", "name", "url"]
    assert rules["live"]["audit"]["fail_on_duplicates"] is True
    assert rules["live"]["min_channels"] >= 1
    assert rules["vod"]["dedupe_by"] == ["id", "api_base", "name"]


def test_gate_is_idempotent_second_run_changes_nothing():
    text = _m3u(
        _entry("CCTV-1", "http://a/1.m3u8", tvg_id="cctv1"),
        _entry("CCTV1综合", "http://b/1.m3u8", tvg_id="cctv1"),
        _entry("湖南卫视", "http://d/hn.m3u8", group="卫视", tvg_id="hunantv"),
    )
    _, entries = gate.parse_m3u(text)
    once, first = _run(entries)
    again_text = gate.render_m3u(["#EXTM3U"], once)
    _, again_entries = gate.parse_m3u(again_text)
    twice, second = _run(again_entries)
    assert first["channels_out"] == second["channels_out"]
    assert first["urls_out"] == second["urls_out"]
    assert second["dropped_url_count"] == 0, "第二遍不该再掉线"
    assert gate.render_m3u(["#EXTM3U"], twice).splitlines()[1:] == again_text.splitlines()[1:]


# -------------------------------------------------------------------- 点播

def test_vod_duplicate_source_by_api_base_is_dropped():
    doc = {"vod": {"sources": [
        {"id": "src-a", "name": "魔都资源", "api_base": "https://md/api.php/provide/vod/", "priority": 100},
        {"id": "src-b", "name": "魔都采集", "api_base": "https://md/api.php/provide/vod", "priority": 90},
        {"id": "src-c", "name": "红牛资源", "api_base": "https://hn/api.php/provide/vod/", "priority": 80},
        {"id": "src-d", "name": "无尽资源", "api_base": "https://wj/api.php/provide/vod/", "priority": 70},
    ], "home": {"sections": [{"id": "latest"}, {"id": "latest"}, {"id": "hot"}]}}}
    _, report = gate.dedupe_vod(doc, RULES["vod"])
    assert report["sources_in"] == 4
    assert report["sources_out"] == 3
    assert report["home_sections_out"] == 2
    assert report["ok"]


def test_vod_keeps_dead_sources_by_default():
    """死源由 build_vod_doc 压 priority，闸门不删（源站临时抽会自己回来）。"""
    doc = {"vod": {"sources": [
        {"id": "src-a", "name": "A", "api_base": "https://a/api", "priority": 10},
    ]}}
    _, report = gate.dedupe_vod(doc, RULES["vod"])
    assert report["sources_out"] == 1


# ------------------------------------------------------------------ 审计

def _live_doc(channels):
    return {"version": "1", "categories": {"iptv": {"channels": channels}}}


def test_audit_flags_duplicate_names_and_urls():
    doc = _live_doc([
        {"id": "a", "name": "CCTV-1", "urls": [{"url": "http://x/1", "state": "alive"}]},
        {"id": "b", "name": "CCTV1综合", "urls": [{"url": "http://y/2", "state": "alive"}]},
        {"id": "c", "name": "湖南卫视", "urls": [{"url": "http://x/1", "state": "alive"}]},
    ])
    report = gate.audit_live_json(doc, RULES["live"])
    assert report["duplicate_names"] == 1
    assert report["duplicate_urls"] == 1
    assert report["ok"] is False


def test_audit_passes_clean_doc_and_counts_no_alive():
    doc = _live_doc([
        {"id": "a", "name": "CCTV-1", "urls": [{"url": "http://x/1", "state": "alive"}]},
        {"id": "b", "name": "湖南卫视", "urls": [{"url": "http://y/2", "state": "dead"}]},
    ])
    report = gate.audit_live_json(doc, RULES["live"])
    assert report["ok"] is True, "dead/no-alive 默认只报不拦（判活口径在 Mac 侧）"
    assert report["channels_without_alive"] == 1
    assert report["dead_urls"] == 1


def test_audit_same_url_twice_inside_one_channel_is_not_a_duplicate_channel():
    """服务器会在同一个频道里把同一条线记两次（状态/证据不同），这不是重复频道。"""
    doc = _live_doc([
        {"id": "a", "name": "嘉兴新闻综合", "urls": [
            {"url": "http://x/jx.m3u8", "state": "alive"},
            {"url": "http://x/jx.m3u8", "state": "alive"},
        ]},
    ])
    report = gate.audit_live_json(doc, RULES["live"])
    assert report["duplicate_urls"] == 0
    assert report["intra_channel_duplicate_urls"] == 1
    assert report["ok"] is True


def test_audit_same_url_shared_by_two_channels_is_a_duplicate():
    doc = _live_doc([
        {"id": "a", "name": "嘉兴新闻综合", "urls": [{"url": "http://x/jx.m3u8", "state": "alive"}]},
        {"id": "b", "name": "嘉兴一套", "urls": [{"url": "http://x/jx.m3u8", "state": "alive"}]},
    ])
    report = gate.audit_live_json(doc, RULES["live"])
    assert report["duplicate_urls"] == 1
    assert report["ok"] is False


# ---------------------------------------------------- 一台一主机（雷787，口径归一）

def test_one_url_per_host_per_channel_drops_same_host_second_line():
    """同一个频道里同主机的第二条线要剔掉——这条硬线以前只在检查端有，产出端不知道。"""
    rules = copy.deepcopy(RULES)
    rules["live"]["one_url_per_host_per_channel"] = True
    text = _m3u(
        _entry("CCTV-4", "http://h1/a.m3u8", tvg_id="cctv4"),
        _entry("CCTV-4", "http://h1/b.m3u8", tvg_id="cctv4"),   # 同主机第二条
        _entry("CCTV-4", "http://h2/c.m3u8", tvg_id="cctv4"),
    )
    _, entries = gate.parse_m3u(text)
    merged, report = _run(entries, rules)
    assert len(merged[0].urls) == 2, [e.urls for e in merged]
    assert any(d["reason"] == "same_host" for d in report["dropped_urls"])


def test_one_host_rule_off_by_default_keeps_both_lines():
    """开关关掉时保持老行为（同主机不同流都留），别偷偷改口径。"""
    text = _m3u(
        _entry("CCTV-4", "http://h1/a.m3u8", tvg_id="cctv4"),
        _entry("CCTV-4", "http://h1/b.m3u8", tvg_id="cctv4"),
    )
    _, entries = gate.parse_m3u(text)
    merged, _ = _run(entries)
    assert len(merged[0].urls) == 2


def test_repo_rules_file_turns_on_one_host_rule():
    """正本里必须真的打开这条：检查端和产出端读同一份口径（雷742/787）。"""
    import json
    path = os.path.join(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))),
                        "tools/sources/dedupe_rules.json")
    cfg = json.load(open(path, encoding="utf-8"))
    assert cfg["live"].get("one_url_per_host_per_channel") is True
    assert cfg["vod"].get("merge_same_name_urls") is True
    assert cfg["vod"].get("drop_dead_sources") is True
    assert cfg["vod"].get("max_urls_per_source") == 5


# ----------------------------------------- 影视源：同名多站合并 urls / 稳定 ID / 死站剔除

def test_vod_same_name_multi_site_merges_urls_without_duplicate_entry():
    """老板硬线：影视同名不刷行——同名多站合并进 urls[]/mirrors[]，不新建条目，稳定 ID 不变。"""
    doc = {"vod": {"sources": [
        {
            "id": "src-hongniu", "name": "红牛资源",
            "api_base": "https://www.hongniuzy2.com/api.php/provide/vod/",
            "priority": 90, "state": "alive", "measured_ms": 950,
            "type_map": {"movie": 6, "tv": 12},
        },
        {
            "id": "src-hn-alt", "name": "红牛采集(备用站)",
            "api_base": "https://www.hongniuzy3.com/api.php/provide/vod/",
            "priority": 80, "state": "alive", "measured_ms": 620,
            "type_map": {"movie": 6, "anime": 36},
        },
        {
            "id": "src-modu", "name": "魔都资源",
            "api_base": "https://www.mdzyapi.com/api.php/provide/vod/",
            "priority": 100, "state": "alive", "measured_ms": 800,
        },
    ], "home": {"sections": [
        {"id": "hot-movie", "category": "movie", "source": "src-hn-alt", "title": "热门电影"},
    ]}}}
    out, report = gate.dedupe_vod(doc, RULES["vod"])
    sources = out["vod"]["sources"]
    assert report["sources_in"] == 3
    assert report["sources_out"] == 2
    assert report["merged_groups"] == 1

    hn = next(s for s in sources if s["id"] == "src-hongniu")
    assert len(hn["urls"]) == 2
    # 低延迟（620ms）排到 rank 1 并成为主 api_base，另一条自动进入 mirrors
    assert hn["urls"][0]["url"] == "https://www.hongniuzy3.com/api.php/provide/vod/"
    assert hn["urls"][0]["rank"] == 1
    assert hn["urls"][1]["url"] == "https://www.hongniuzy2.com/api.php/provide/vod/"
    assert hn["urls"][1]["rank"] == 2
    assert hn["api_base"] == "https://www.hongniuzy3.com/api.php/provide/vod/"
    assert hn["mirrors"] == ["https://www.hongniuzy2.com/api.php/provide/vod/"]
    assert hn["type_map"]["anime"] == 36
    # home.sections 引用旧 id 被自动重映射到稳定 id
    assert out["vod"]["home"]["sections"][0]["source"] == "src-hongniu"


def test_vod_drop_dead_sources_evicts_dead_and_rebinds_home_sections():
    """实测死站必须剔除，且引用死站的首页栏目自动改绑存活站，不悬空。"""
    rules = copy.deepcopy(RULES["vod"])
    rules["drop_dead_sources"] = True
    doc = {"vod": {"sources": [
        {
            "id": "src-modu", "name": "魔都资源",
            "api_base": "https://www.mdzyapi.com/api.php/provide/vod/",
            "priority": 100, "state": "alive", "measured_ms": 800,
            "type_map": {"movie": 10, "tv": 26, "shortdrama": 38},
        },
        {
            "id": "src-baidu", "name": "百度云资源",
            "api_base": "https://api.apibdzy.com/api.php/provide/vod/",
            "priority": 10, "state": "dead", "measured_ms": None,
            "type_map": {"movie": 11, "tv": 13, "shortdrama": 54},
        },
    ], "home": {"sections": [
        {"id": "latest-movie", "category": "movie", "source": "src-modu", "title": "最新电影"},
        {"id": "more-movie", "category": "movie", "source": "src-baidu", "title": "更多电影"},
    ]}}}
    out, report = gate.dedupe_vod(doc, rules)
    assert [s["id"] for s in out["vod"]["sources"]] == ["src-modu"]
    assert [d["id"] for d in report["dropped_dead_sources"]] == ["src-baidu"]
    assert out["vod"]["home"]["sections"][1]["source"] == "src-modu"
    assert any(r["reason"] == "dead_source_rebind" for r in report["repaired_home_sections"])


def test_vod_stable_id_invariant_across_domain_change_and_matches_client():
    """稳定 ID 不绑 URL/域名：域名换了 ID 不变；作品 stableKey 与客户端 TitleNormalizer 一致。"""
    import hashlib
    import vod_identity as vi

    # 站点换域名/加后缀，稳定 ID 不变
    id1 = vi.stable_vod_source_id("红牛资源", "https://www.hongniuzy2.com/api.php/provide/vod/")
    id2 = vi.stable_vod_source_id("红牛采集(线路2)", "https://hongniuzy9.net/api.php/provide/vod/")
    assert id1 == id2 == "src-hongniu"
    assert not vi.is_url_or_domain_bound_id(id1)

    # 未知新站同样由归一化站名确定性生成，不绑 URL/域名
    n1 = vi.stable_vod_source_id("星光资源站", "https://xg1.example.com/api")
    n2 = vi.stable_vod_source_id("星光采集(备)", "https://xg2.other.org/api")
    assert n1 == n2
    assert n1.startswith("vod-src-")
    assert not vi.is_url_or_domain_bound_id(n1)
    assert vi.is_url_or_domain_bound_id("https://foo.com/api")
    assert vi.is_url_or_domain_bound_id("src-foo.com")

    # 作品进度 stableKey 与 Kotlin TitleNormalizer.kt 逐字一致
    title, year, key = vi.parse_vod_title("庆余年 第二季 (2024)", category="tv")
    assert title == "庆余年"
    assert year is None or year == 2024
    # 注意括号 (2024) 会被 ChannelNormalizer.bracketRegex 剥离，再由 yearHint 传入年份
    title2, year2, key2 = vi.parse_vod_title("狂飙", year_hint="2023", category="tv")
    expect = hashlib.sha1("tv|狂飙|2023".encode("utf-8")).hexdigest()[:12]
    assert (title2, year2, key2) == ("狂飙", 2023, expect)


def test_audit_unified_json_checks_both_iptv_and_vod():
    rules = copy.deepcopy(RULES)
    rules["vod"]["drop_dead_sources"] = True
    clean_doc = {
        "version": 20260123,
        "categories": {
            "iptv": {"channels": [
                {"id": "cctv1", "name": "CCTV-1", "urls": [{"url": "http://x/1.m3u8", "state": "alive"}]},
            ]},
            "vod": {
                "sources": [
                    {
                        "id": "src-modu", "name": "魔都资源", "state": "alive",
                        "api_base": "https://md/api",
                        "urls": [{"url": "https://md/api", "rank": 1, "state": "alive"}],
                    },
                ],
                "home": {"sections": [{"id": "latest-movie", "source": "src-modu"}]},
            },
        },
    }
    rep = gate.audit_unified_json(clean_doc, rules)
    assert rep["ok"] is True
    assert rep["vod_sources"] == 1

    # 注入死站或同名重复站 -> 审计必须拦下
    bad_doc = copy.deepcopy(clean_doc)
    bad_doc["categories"]["vod"]["sources"].append({
        "id": "src-baidu", "name": "百度云资源", "state": "dead",
        "api_base": "https://bd/api",
        "urls": [{"url": "https://bd/api", "rank": 1, "state": "dead"}],
    })
    bad_rep = gate.audit_unified_json(bad_doc, rules)
    assert bad_rep["ok"] is False
    assert bad_rep["vod_dead_sources"] == 1


# ------------------------------------ 二期：音乐 + 漫画去重/合并/死站剔除/稳定ID

def test_music_same_name_merges_urls_evicts_dead_and_rebinds_charts():
    rules = copy.deepcopy(RULES["music"])
    rules["drop_dead_sources"] = True
    doc = {"music": {
        "sources": [
            {"id": "m-kugou", "name": "酷狗音乐直连", "base": "https://m.kugou.com", "priority": 110, "state": "alive", "measured_ms": 200, "caps": ["search", "url"]},
            {"id": "m-kugou-bak", "name": "酷狗音乐(备用)", "base": "https://m2.kugou.com", "priority": 90, "state": "alive", "measured_ms": 120, "caps": ["search", "url"]},
            {"id": "m-netease", "name": "网易云直连", "base": "https://music.163.com", "priority": 105, "state": "dead", "measured_ms": None, "caps": ["search", "chart"]},
            {"id": "m-gdstudio", "name": "GD音乐台", "base": "https://music-api.gdstudio.xyz/api.php", "priority": 95, "state": "alive", "measured_ms": 800, "caps": ["search", "url", "chart"]},
        ],
        "charts": [{"id": "hot", "name": "热歌榜", "source": "m-netease", "chart_id": "3778678"}],
        "scripts": [
            {"id": "doubao", "name": "豆包定制[聚合音源]", "url": "https://a/doubao.js", "health": 0.85},
            {"id": "doubao-dup", "name": "豆包定制", "url": "https://b/doubao.js", "health": 0.40},
            {"id": "juhe", "name": "聚合API接口 (CF)", "url": "https://a/juhe.js", "health": 0.0, "state": "dead"},
        ],
    }}
    out, rep = gate.dedupe_music(doc, rules)
    srcs = out["music"]["sources"]
    assert rep["ok"] is True
    assert rep["sources_in"] == 4
    assert rep["sources_out"] == 2
    assert [d["id"] for d in rep["dropped_dead_sources"]] == ["src-music-netease"]
    kg = next(s for s in srcs if s["id"] == "src-music-kugou")
    assert len(kg["urls"]) == 2
    assert kg["base"] == "https://m2.kugou.com"
    assert kg["mirrors"] == ["https://m.kugou.com"]
    # 死站网易云绑定的榜单自动改绑到支持 chart 的存活源 src-music-gdstudio
    assert out["music"]["charts"][0]["source"] == "src-music-gdstudio"
    # 脚本同名去重 + 剔死脚本
    assert [sc["id"] for sc in out["music"]["scripts"]] == ["src-lx-doubao"]


def test_manga_same_name_merges_mirrors_and_evicts_dead_sites_and_dead_mirrors():
    rules = copy.deepcopy(RULES["manga"])
    rules["drop_dead_sources"] = True
    doc = {"manga": {"sources": [
        {
            "id": "manga-copymanga", "name": "拷贝漫画", "protocol": "copymanga_v3",
            "api_base": "https://api.mangacopy.com/api/v3", "priority": 100, "state": "alive",
            "urls": [
                {"url": "https://api.mangacopy.com/api/v3", "rank": 1, "state": "dead"},
                {"url": "https://mapi.copy20.com/api/v3", "rank": 2, "state": "alive", "latencyMs": 500},
            ],
        },
        {
            "id": "src-copy-alt", "name": "拷貝漫畫(备用)", "protocol": "copymanga_v3",
            "api_base": "https://api.copy3000.com/api/v3", "priority": 90, "state": "alive", "measured_ms": 300,
        },
        {
            "id": "src-manga-dead", "name": "测试死漫画站", "protocol": "mihon_web",
            "api_base": "https://dead-manga.invalid", "priority": 10, "state": "dead",
        },
    ]}}
    out, rep = gate.dedupe_manga(doc, rules)
    assert rep["ok"] is True
    assert rep["sources_in"] == 3
    assert rep["sources_out"] == 1
    assert [d["id"] for d in rep["dropped_dead_sources"]] == ["src-manga-dead"]
    cm = out["manga"]["sources"][0]
    assert cm["id"] == "src-manga-copymanga"
    # 失效镜像 api.mangacopy.com 已剔除，最快存活镜像 api.copy3000.com 升为 rank 1
    assert cm["api_base"] == "https://api.copy3000.com/api/v3"
    assert cm["mirrors"] == ["api.copy3000.com", "mapi.copy20.com"]


def test_music_and_manga_stable_ids_and_progress_invariant_under_domain_rotation():
    import media_identity as mi

    # 音乐：换域名/加后缀，源稳定 ID 不变；歌曲进度键不绑任何源 ID 或 URL
    assert mi.stable_music_source_id("酷狗音乐直连", "https://m.kugou.com") == "src-music-kugou"
    assert mi.stable_music_source_id("酷狗音乐(备用)", "https://m9.kugou.net") == "src-music-kugou"
    assert mi.music_track_stable_key("晴天", "周杰伦") == mi.music_track_stable_key(" 晴天 ", "周杰伦")
    assert "kugou" not in mi.music_track_stable_key("晴天", "周杰伦")

    # 漫画：繁简/换域名，源稳定 ID 不变；进度存储 ID 兼容存量 manga-copymanga <-> src-manga-copymanga
    assert mi.stable_manga_source_id("拷贝漫画", "https://api.mangacopy.com/api/v3") == "src-manga-copymanga"
    assert mi.stable_manga_source_id("拷貝漫畫(镜像2)", "https://mapi.copy20.com/api/v3") == "src-manga-copymanga"
    assert mi.manga_storage_source_id("src-manga-copymanga") == mi.manga_storage_source_id("manga-copymanga")

    # 4 类统一审计全绿
    rules = copy.deepcopy(RULES)
    for k in ("vod", "music", "manga"):
        rules[k]["drop_dead_sources"] = True
    full_doc = {
        "version": 20260400,
        "categories": {
            "iptv": {"channels": [{"id": "cctv1", "name": "CCTV-1", "urls": [{"url": "http://x/1.m3u8", "state": "alive"}]}]},
            "vod": {"sources": [{"id": "src-modu", "name": "魔都资源", "state": "alive", "api_base": "https://md/api"}]},
            "music": {
                "sources": [{"id": "src-music-kugou", "name": "酷狗音乐直连", "state": "alive", "base": "https://m.kugou.com"}],
                "charts": [{"id": "hot", "source": "src-music-kugou"}],
                "scripts": [{"id": "src-lx-doubao", "name": "豆包定制", "health": 0.8}],
            },
            "manga": {"sources": [{"id": "src-manga-copymanga", "name": "拷贝漫画", "state": "alive", "api_base": "https://api.mangacopy.com/api/v3"}]},
        },
    }
    rep = gate.audit_unified_json(full_doc, rules, require_categories=("iptv", "vod", "music", "manga"))
    assert rep["ok"] is True
    assert rep["categories"] == ["iptv", "manga", "music", "vod"]


