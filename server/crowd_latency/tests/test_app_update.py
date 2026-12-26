"""`GET /v1/app/update.json`（自动发版清单端点）回归测试。"""

from __future__ import annotations

import json

from app import app_update

MANIFEST = {
    "versionCode": 2,
    "versionName": "0.0.2",
    "downloadUrl": "https://github.com/overqaq/fuguang-media/releases/download/v0.0.2/fuguang-0.0.2.apk",
    "mirrors": ["https://ghfast.top/"],
    "sha256": "a" * 64,
    "sizeBytes": 12345678,
    "force": False,
    "releaseNotes": "【新增】\n- 测试",
    "publishedAt": "2026-12-26",
}


def _point_to(client, monkeypatch, path):
    monkeypatch.setattr(app_update, "CONFIG_PATH", str(path))


def test_没有清单返回_404(client, tmp_path, monkeypatch):
    _point_to(client, monkeypatch, tmp_path / "missing.json")
    resp = client.get("/v1/app/update.json")
    assert resp.status_code == 404
    # 客户端把「没清单」当「没更新」，不能报成 5xx 让监控误判
    assert "detail" in resp.json()


def test_清单正常下发并带禁缓存头(client, tmp_path, monkeypatch):
    path = tmp_path / "app_update.json"
    path.write_text(json.dumps(MANIFEST, ensure_ascii=False), encoding="utf-8")
    _point_to(client, monkeypatch, path)
    resp = client.get("/v1/app/update.json")
    assert resp.status_code == 200
    assert resp.headers["cache-control"] == "no-store"
    assert resp.headers["x-fuguang-update-version"] == "2"
    body = resp.json()
    assert body["versionCode"] == 2 and body["versionName"] == "0.0.2"
    assert body["downloadUrl"].startswith("https://github.com/")
    assert body["mirrors"] == ["https://ghfast.top/"]


def test_清单坏了返回_503_而不是当成没更新(client, tmp_path, monkeypatch):
    path = tmp_path / "app_update.json"
    path.write_text('{"versionCode": 2}', encoding="utf-8")  # 缺 downloadUrl
    _point_to(client, monkeypatch, path)
    assert client.get("/v1/app/update.json").status_code == 503

    path.write_text("{不是 json", encoding="utf-8")
    assert client.get("/v1/app/update.json").status_code == 503


def test_发布新包不用重启服务(client, tmp_path, monkeypatch):
    """文件是每次请求现读的：换文件内容立刻生效（发版只 scp，不 restart）。"""
    path = tmp_path / "app_update.json"
    _point_to(client, monkeypatch, path)
    path.write_text(json.dumps({**MANIFEST, "versionCode": 3, "versionName": "0.0.3"}), encoding="utf-8")
    assert client.get("/v1/app/update.json").json()["versionName"] == "0.0.3"
