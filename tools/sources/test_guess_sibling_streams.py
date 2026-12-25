"""guess_sibling_streams.py 单测：命名模板抽取 + slug 变体 + 去重。"""
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import guess_sibling_streams as g


def test_slug_variants_covers_hd_and_md():
    variants = g.slug_variants("cctv1", "CCTV-1")
    assert "cctv1" in variants and "cctv1hd" in variants and "cctv1md" in variants


def test_channel_slug_strips_punctuation():
    assert g.channel_slug("CCTV-1") == "cctv1"
    assert g.channel_slug("cctv-13") == "cctv13"


def test_templates_from_path_and_query():
    urls = [
        "http://107.150.60.122/live/cctv9hd.m3u8",
        "http://63.141.230.178:82/gslb/zbdq5.m3u8?id=cctv9hd",
    ]
    templates = [t for t, _ in g.templates_from_urls(urls)]
    assert "http://107.150.60.122/live/{slug}.m3u8" in templates
    assert "http://63.141.230.178:82/gslb/zbdq5.m3u8?id={slug}" in templates


def test_quality_and_entry_stems_are_not_templates():
    """`1080p.m3u8` / `index.m3u8` 是清晰度或入口名，换 slug 只会猜出垃圾。"""
    urls = ["http://ali-m-l.cztv.com/channels/lantian/channel21/1080p.m3u8",
            "http://x.example.com/hls/index.m3u8"]
    assert g.templates_from_urls(urls) == []


def test_guess_skips_urls_already_in_the_channel():
    templates = [("http://h/live/{slug}.m3u8", "路径末段 cctv9hd")]
    existing = {"cctv1": {"http://h/live/cctv1hd.m3u8"}}
    guessed = g.guess(templates, [("cctv1", "CCTV-1")], existing)
    urls = [x["url"] for x in guessed]
    assert "http://h/live/cctv1hd.m3u8" not in urls
    assert "http://h/live/cctv1md.m3u8" in urls


def test_load_confirmed_urls_only_takes_confirmed(tmp_path):
    cache = tmp_path / "cache.json"
    cache.write_text(json.dumps({
        "cctv9|CCTV-9|http://a/live/cctv9hd.m3u8": {"verdict": "confirmed", "url": "http://a/live/cctv9hd.m3u8"},
        "cctv4|CCTV-4|http://a/live/cctv4hd.m3u8": {"verdict": "bad_audio_codec", "url": "http://a/live/cctv4hd.m3u8"},
    }), encoding="utf-8")
    assert g.load_confirmed_urls(str(cache)) == ["http://a/live/cctv9hd.m3u8"]
