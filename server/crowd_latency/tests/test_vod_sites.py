"""Unit tests for website-to-VOD-source adapters (`app/vod_sites/`)."""

from __future__ import annotations

import base64
import urllib.parse

from fastapi.testclient import TestClient

from app import main as app_main
from app.vod_sites import SITES, get_site
from app.vod_sites.base import (
    VodDetail,
    VodEpisode,
    VodPage,
    VodPlayLine,
    VodSummary,
    to_maccms_detail_response,
    to_maccms_list_response,
)
from app.vod_sites.site_duboku import DubokuSite, _decode_player_data
from app.vod_sites.site_keke import KekeSite, _extract_keke_m3u8
from app.vod_sites.site_nnyy import NnyySite


def test_registry_contains_three_initial_web_sites() -> None:
    assert {"duboku", "keke", "nnyy"}.issubset(SITES.keys())
    assert get_site("duboku").source_id == "src-duboku"
    assert get_site("keke").source_id == "src-keke"
    assert get_site("nnyy").source_id == "src-nnyy"


def test_duboku_player_data_encrypt2_decode() -> None:
    raw = "https://vid.example.com/2026/abc/index.m3u8"
    enc = base64.b64encode(urllib.parse.quote(raw, safe="").encode()).decode()
    html = f'<script>var player_data = {{"flag":"play","encrypt":2,"from":"vidjs25","url":"{enc}"}};</script>'
    res = _decode_player_data(html)
    assert res == ("vidjs25", raw)


def test_duboku_card_parsing() -> None:
    html = (
        '<a class="myui-vodlist__thumb lazyload" href="/voddetail/3379.html" '
        'title="狂飙" data-original="https://img.example.com/kb.jpg">'
        '<span class="pic-text text-right">全39集</span></a>'
    )
    items = DubokuSite()._parse_cards(html, 2)
    assert len(items) == 1
    assert items[0].vod_id == "3379"
    assert items[0].vod_name == "狂飙"
    assert items[0].vod_remarks == "全39集"
    assert items[0].vod_pic == "https://img.example.com/kb.jpg"


def test_keke_m3u8_and_card_parsing() -> None:
    play_html = '<script>const src = "https://cdn.example.com/1080/index.m3u8?sign=abc";</script>'
    assert _extract_keke_m3u8(play_html) == "https://cdn.example.com/1080/index.m3u8?sign=abc"

    search_html = (
        '<a href="/detail/32154.html" class="search-result-item">'
        '<div class="search-result-item-header"><div>剧集</div></div>'
        '<img data-original="/vod1/cover/a.jpg" alt="狂飙2023"/></a>'
    )
    items = KekeSite()._parse_search_cards(search_html)
    assert len(items) == 1
    assert items[0].vod_id == "32154"
    assert items[0].vod_name == "狂飙2023"
    assert items[0].type_id == 2


def test_nnyy_card_parsing() -> None:
    html = (
        '<ul><li><a href="/dianying/20199981.html" class="thumbnail">'
        '<img src="/nnimg2/20199981.jpg" alt="流浪地球">'
        '<div class="note"><span>720P</span></div>'
        '<div class="countrie"><span class="orange">2019</span><span class="orange">大陆</span></div>'
        '</a><h2><a href="/dianying/20199981.html">流浪地球</a></h2></li></ul>'
    )
    items = NnyySite()._parse_cards(html)
    assert len(items) == 1
    assert items[0].vod_id == "dianying_20199981"
    assert items[0].vod_name == "流浪地球"
    assert items[0].vod_year == "2019"
    assert items[0].vod_area == "大陆"
    assert items[0].vod_remarks == "720P"
    assert items[0].vod_pic == "https://nnyy.in/nnimg2/20199981.jpg"


def test_maccms_wire_serialization_and_router_endpoints(monkeypatch) -> None:
    site = get_site("duboku")
    assert site is not None
    sample_summary = VodSummary(
        vod_id="3379",
        vod_name="狂飙",
        type_id=2,
        vod_year="2023",
        vod_pic="https://img.example.com/kb.jpg",
    )
    sample_detail = VodDetail(
        summary=sample_summary,
        lines=[
            VodPlayLine(
                line_name="独播库",
                episodes=[
                    VodEpisode("第1集", "https://vid.example.com/1.m3u8"),
                    VodEpisode("第2集", "https://vid.example.com/2.m3u8"),
                ],
            )
        ],
    )
    list_wire = to_maccms_list_response(VodPage(items=[sample_summary], total=10), site)
    assert list_wire["code"] == 1 and list_wire["total"] == 10 and list_wire["list"][0]["vod_name"] == "狂飙"

    detail_wire = to_maccms_detail_response([sample_detail], site)
    assert detail_wire["list"][0]["vod_play_from"] == "独播库"
    assert detail_wire["list"][0]["vod_play_url"] == "第1集$https://vid.example.com/1.m3u8#第2集$https://vid.example.com/2.m3u8"

    monkeypatch.setattr(site, "list_by_type", lambda tid, page=1: VodPage(items=[sample_summary], total=42))
    monkeypatch.setattr(site, "search", lambda kw, page=1: VodPage(items=[sample_summary], total=1))
    monkeypatch.setattr(site, "detail", lambda vid, max_episodes=12: sample_detail)

    client = TestClient(app_main.app)
    r_sites = client.get("/v1/vod/sites")
    assert r_sites.status_code == 200
    assert r_sites.json()["count"] >= 3

    # Both with and without trailing slash must return 200 (no 307 redirect for probe_vod_round.py)
    for path in ("/v1/vod/site/duboku?ac=list&t=1&pg=1", "/v1/vod/site/duboku/?ac=list&t=1&pg=1"):
        r = client.get(path)
        assert r.status_code == 200
        assert r.json()["total"] == 42

    r_search = client.get("/v1/vod/site/duboku/?ac=detail&wd=%E7%8B%82%E9%A3%99")
    assert r_search.status_code == 200
    assert "https://vid.example.com/1.m3u8" in r_search.json()["list"][0]["vod_play_url"]

    r_404 = client.get("/v1/vod/site/nonexistent/?ac=list")
    assert r_404.status_code == 404
