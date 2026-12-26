#!/usr/bin/env python3
"""统一清单 `GET /v1/sources`（categories.iptv + categories.vod）服务端单测。

验证：
  1) `categories` 下并列输出 `iptv` 与 `vod`，且为 `music`/`manga` 留好架构位（一期不输出）；
  2) `build_payload` 保持 3-tuple 返回值向后兼容 `liveness_probe.py`；
  3) `version` 仍在 `20260001..20261231` 合法窗口内，VOD 变化会触发 version 变化，仅时间戳变化不抖动；
  4) `generatedAt` 取 `max(iptv_imported_at, vod_generated_at)` 单调不回退；
  5) `sign_body` 对含 `vod` 的整包计算 HMAC-SHA256；
  6) VOD 文件缺失时优雅降级只下发 `iptv`，不拖垮直播。

跑法: python3 -m pytest tools/sources/test_unified_sources_payload.py -q
"""
from __future__ import annotations

import hashlib
import hmac
import importlib
import json
import os
import sqlite3
import sys
import types

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SERVER_ROOT = os.path.join(REPO_ROOT, "server", "crowd_latency")


def _load_sources_module(monkeypatch, db_path: str):
    """在本地（无需 VPS 的 s4_regions.py）导入 `server/crowd_latency/app/sources.py`。"""
    if SERVER_ROOT not in sys.path:
        sys.path.insert(0, SERVER_ROOT)

    fake_s4 = types.ModuleType("app.s4_regions")
    fake_s4.current_mode = lambda: "off"
    fake_s4.ensure_schema = lambda conn: None
    fake_s4.render_state = lambda *a, **kw: ("alive", 0)
    monkeypatch.setitem(sys.modules, "app.s4_regions", fake_s4)
    monkeypatch.setenv("CROWD_DB", db_path)

    for name in ("app.sources", "app.store"):
        if name in sys.modules:
            del sys.modules[name]

    import app.store as store_mod
    import app.sources as sources_mod

    store_mod.DB_PATH = db_path
    sources_mod.init_db()
    conn = sqlite3.connect(db_path)
    conn.execute(
        "INSERT INTO iptv_channels(id, name, group_name, logo, hot, ord) VALUES (?, ?, ?, ?, ?, ?)",
        ("cctv1", "CCTV-1", "央视", None, 1, 1),
    )
    conn.execute(
        "INSERT INTO iptv_streams(channel_id, url, source, rank, state, retry_after_ms, ord) "
        "VALUES (?, ?, ?, ?, ?, ?, ?)",
        ("cctv1", "https://live.example/cctv1.m3u8", "pool", 1, "alive", 0, 1),
    )
    conn.execute(
        "INSERT INTO source_lists(m3u_sha256, version, imported_at, channel_count, stream_count) "
        "VALUES (?, ?, ?, ?, ?)",
        ("abc", 20260001, 1798100000, 1, 1),
    )
    conn.commit()
    conn.close()
    return sources_mod


def _write_vod_json(path, sources_list, vod_version=20270044, generated_at=1798200000):
    doc = {
        "vod_version": vod_version,
        "generated_at": generated_at,
        "min_client_version": "0.4.3",
        "vod": {
            "protocol": "maccms",
            "cache_hours": 6,
            "search_fanout": "all_enabled",
            "sources": sources_list,
            "home": {
                "sections": [
                    {"id": "latest-movie", "category": "movie", "source": sources_list[0]["id"], "title": "最新电影"}
                ]
            },
        },
    }
    path.write_text(json.dumps(doc, ensure_ascii=False), encoding="utf-8")


def test_unified_payload_includes_iptv_and_vod_and_reserves_music_manga(tmp_path, monkeypatch):
    sources_mod = _load_sources_module(monkeypatch, str(tmp_path / "reports.db"))
    vod_file = tmp_path / "vod_sources.json"
    _write_vod_json(
        vod_file,
        [
            {
                "id": "src-modu",
                "name": "魔都资源",
                "api_base": "https://www.mdzyapi.com/api.php/provide/vod/",
                "mirrors": ["https://md2.example/api.php/provide/vod/"],
                "urls": [
                    {"url": "https://www.mdzyapi.com/api.php/provide/vod/", "rank": 1, "state": "alive", "latencyMs": 800, "evidence": {"at": 1798200000, "stage": "ok"}},
                    {"url": "https://md2.example/api.php/provide/vod/", "rank": 2, "state": "alive", "latencyMs": 900, "evidence": {"at": 1798200000, "stage": "ok"}},
                ],
                "priority": 100,
                "state": "alive",
                "measured_at": 1798200000,
            }
        ],
    )
    monkeypatch.setenv("CROWD_VOD_SOURCES_PATH", str(vod_file))
    monkeypatch.setenv("CROWD_MUSIC_SOURCES_PATH", str(tmp_path / "no_music.json"))
    monkeypatch.setenv("CROWD_MANGA_SOURCES_PATH", str(tmp_path / "no_manga.json"))
    sources_mod.SIGN_KEY = "test-secret-key"

    # build_payload 保持 3-tuple 向后兼容
    body, version, ch_count = sources_mod.build_payload("unknown", "unknown")
    body2, version2, ch_count2, meta = sources_mod.build_payload_with_meta("unknown", "unknown")
    assert body == body2
    assert version == version2
    assert ch_count == ch_count2 == 1
    assert 20260001 <= version <= 20261231
    assert meta["categories"] == ["iptv", "vod"]
    assert meta["vod_sources"] == 1

    # 架构位声明含四类，二期全部启用
    assert sources_mod.CATEGORY_SLOTS == ("iptv", "vod", "music", "manga")
    assert sources_mod.ENABLED_EXTRA_CATEGORIES == ("vod", "music", "manga")

    doc = json.loads(body.decode("utf-8"))
    assert list(doc["categories"].keys()) == ["iptv", "vod"]
    assert "music" not in doc["categories"]
    assert "manga" not in doc["categories"]
    assert doc["generatedAt"] == 1798200000
    assert doc["categories"]["vod"]["vod_version"] == 20270044
    assert doc["categories"]["vod"]["sources"][0]["id"] == "src-modu"
    assert len(doc["categories"]["vod"]["sources"][0]["urls"]) == 2

    # HMAC-SHA256 签名覆盖含 vod 的整包
    sig = sources_mod.sign_body(body)
    expect = "hmac-sha256=" + hmac.new(b"test-secret-key", body, hashlib.sha256).hexdigest()
    assert sig == expect

    # 仅时间戳变化不抖动 version；源内容变化则改变 version
    _write_vod_json(
        vod_file,
        [
            {
                "id": "src-modu",
                "name": "魔都资源",
                "api_base": "https://www.mdzyapi.com/api.php/provide/vod/",
                "mirrors": ["https://md2.example/api.php/provide/vod/"],
                "urls": [
                    {"url": "https://www.mdzyapi.com/api.php/provide/vod/", "rank": 1, "state": "alive", "latencyMs": 800, "evidence": {"at": 1798299999, "stage": "ok"}},
                    {"url": "https://md2.example/api.php/provide/vod/", "rank": 2, "state": "alive", "latencyMs": 900, "evidence": {"at": 1798299999, "stage": "ok"}},
                ],
                "priority": 100,
                "state": "alive",
                "measured_at": 1798299999,
            }
        ],
        vod_version=20270044,
        generated_at=1798299999,
    )
    _, version_same, _ = sources_mod.build_payload("unknown", "unknown")
    assert version_same == version

    _write_vod_json(
        vod_file,
        [
            {
                "id": "src-hongniu",
                "name": "红牛资源",
                "api_base": "https://www.hongniuzy2.com/api.php/provide/vod/",
                "urls": [{"url": "https://www.hongniuzy2.com/api.php/provide/vod/", "rank": 1, "state": "alive"}],
                "priority": 100,
                "state": "alive",
            }
        ],
        vod_version=20270045,
        generated_at=1798300000,
    )
    _, version_changed, _ = sources_mod.build_payload("unknown", "unknown")
    assert version_changed != version


def test_missing_vod_file_degrades_gracefully_without_breaking_iptv(tmp_path, monkeypatch):
    sources_mod = _load_sources_module(monkeypatch, str(tmp_path / "reports.db"))
    monkeypatch.setenv("CROWD_VOD_SOURCES_PATH", str(tmp_path / "nonexistent.json"))
    monkeypatch.setenv("CROWD_MUSIC_SOURCES_PATH", str(tmp_path / "nonexistent_music.json"))
    monkeypatch.setenv("CROWD_MANGA_SOURCES_PATH", str(tmp_path / "nonexistent_manga.json"))
    body, version, ch_count, meta = sources_mod.build_payload_with_meta("unknown", "unknown")
    doc = json.loads(body.decode("utf-8"))
    assert ch_count == 1
    assert 20260001 <= version <= 20261231
    assert list(doc["categories"].keys()) == ["iptv"]
    assert meta["categories"] == ["iptv"]
    assert meta["vod_sources"] == 0


def test_four_categories_unified_payload_and_hmac(tmp_path, monkeypatch):
    """二期验收：categories 四并列（iptv/vod/music/manga）+ HMAC 覆盖整包 + version 在合法窗口。"""
    sources_mod = _load_sources_module(monkeypatch, str(tmp_path / "reports.db"))
    vod_file = tmp_path / "vod_sources.json"
    music_file = tmp_path / "music_sources.json"
    manga_file = tmp_path / "manga_sources.json"
    _write_vod_json(
        vod_file,
        [{"id": "src-modu", "name": "魔都资源", "api_base": "https://md.example/vod/", "priority": 100, "state": "alive"}],
        generated_at=1798200000,
    )
    music_file.write_text(json.dumps({
        "music_version": 20290001,
        "generated_at": 1798250000,
        "music": {
            "protocol": "fanqie_music_v1",
            "version": 20290001,
            "sources": [
                {"id": "src-music-kugou", "name": "酷狗音乐直连", "base": "https://m.kugou.com", "priority": 110, "state": "alive"},
                {"id": "src-music-netease", "name": "网易云直连", "base": "https://music.163.com", "priority": 105, "state": "alive"},
            ],
            "scripts": [{"id": "src-lx-doubao", "name": "豆包定制", "url": "https://api.fuguang.tv/music/doubao.js", "health": 0.85}],
        },
    }, ensure_ascii=False), encoding="utf-8")
    manga_file.write_text(json.dumps({
        "manga_version": 20280001,
        "generated_at": 1798260000,
        "manga": {
            "protocol": "fanqie_manga_v1",
            "version": 20280001,
            "sources": [
                {"id": "src-manga-copymanga", "name": "拷贝漫画", "protocol": "copymanga_v3", "api_base": "https://api.mangacopy.com/api/v3", "mirrors": ["api.mangacopy.com"], "priority": 100, "state": "alive"},
                {"id": "src-manga-zaimanhua", "name": "再漫画", "protocol": "mihon_web", "api_base": "https://manhua.zaimanhua.com", "mirrors": ["manhua.zaimanhua.com"], "priority": 95, "state": "alive"},
            ],
        },
    }, ensure_ascii=False), encoding="utf-8")
    monkeypatch.setenv("CROWD_VOD_SOURCES_PATH", str(vod_file))
    monkeypatch.setenv("CROWD_MUSIC_SOURCES_PATH", str(music_file))
    monkeypatch.setenv("CROWD_MANGA_SOURCES_PATH", str(manga_file))
    sources_mod.SIGN_KEY = "phase2-secret"

    body, version, ch_count, meta = sources_mod.build_payload_with_meta("unknown", "unknown")
    assert ch_count == 1
    assert 20260001 <= version <= 20261231
    assert meta["categories"] == ["iptv", "vod", "music", "manga"]
    assert meta["music_sources"] == 2
    assert meta["music_scripts"] == 1
    assert meta["manga_sources"] == 2
    doc = json.loads(body.decode("utf-8"))
    assert sorted(doc["categories"].keys()) == ["iptv", "manga", "music", "vod"]
    assert doc["generatedAt"] == 1798260000
    sig = sources_mod.sign_body(body)
    assert sig == "hmac-sha256=" + hmac.new(b"phase2-secret", body, hashlib.sha256).hexdigest()
