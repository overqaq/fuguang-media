"""Music remote delivery (`GET /v1/music/sources` + `GET /music/{filename}`).

Single source of truth with `GET /v1/sources` (`categories.music`): reads the
same `CROWD_MUSIC_SOURCES_PATH` JSON file, signs the canonical response with
HMAC-SHA256, and exposes both `categories.music` and top-level `scripts` so
both unified clients and legacy `MusicWireParser` builds work seamlessly.
"""

from __future__ import annotations

import json
import os
import re
import time
import zlib
from typing import Any, Dict, Tuple

from fastapi import APIRouter
from fastapi.responses import JSONResponse, PlainTextResponse, Response

from . import sources

router = APIRouter()

CONFIG_PATH = os.environ.get(
    "CROWD_MUSIC_SOURCES_PATH", "/opt/crowd-latency/data/music_sources.json"
)
STATIC_DIR = os.environ.get("CROWD_MUSIC_STATIC_DIR", "/var/www/html/music")
MIN_CLIENT_VERSION = os.environ.get("CROWD_MUSIC_MIN_CLIENT", "0.5.0")
_MUSIC_VERSION_BASE = 20290000
_SAFE_JS_RE = re.compile(r"^[A-Za-z0-9_.-]+\.js$")
_META_KEYS = frozenset(("music_version", "min_client_version", "generated_at", "generatedAt"))


def _load_config() -> Dict[str, Any]:
    path = os.environ.get("CROWD_MUSIC_SOURCES_PATH", CONFIG_PATH)
    with open(path, "r", encoding="utf-8") as handle:
        config = json.load(handle)
    if not isinstance(config, dict):
        raise ValueError("music config must be an object")
    return config


def _music_block(config: Dict[str, Any]) -> Dict[str, Any]:
    music = config.get("music")
    if music is None:
        music = (config.get("categories") or {}).get("music")
    if music is None:
        music = {key: value for key, value in config.items() if key not in _META_KEYS}
    if not isinstance(music, dict) or (not music.get("sources") and not music.get("scripts")):
        raise ValueError("music sources/scripts missing")
    return music


def music_version_for(music: Dict[str, Any], explicit: Any = None) -> int:
    if explicit is not None:
        return int(explicit)
    digest = zlib.crc32(sources.canonical_json(music).encode("utf-8")) & 0x7FFFFFFF
    return _MUSIC_VERSION_BASE + digest % 990000


def build_payload() -> Tuple[bytes, int, int, int]:
    """Return (body bytes, music_version, source count, script count)."""
    config = _load_config()
    music = _music_block(config)
    version = music_version_for(music, config.get("music_version"))
    scripts = music.get("scripts") or config.get("scripts") or []
    document: Dict[str, Any] = {
        "music_version": version,
        "min_client_version": str(
            config.get("min_client_version") or MIN_CLIENT_VERSION
        ),
        "generatedAt": int(config.get("generated_at") or time.time()),
        "categories": {"music": music},
        "scripts": scripts,
    }
    body = sources.canonical_json(document).encode("utf-8")
    return body, version, len(music.get("sources") or []), len(scripts)


@router.get("/v1/music/sources")
def get_music_sources() -> Response:
    """Whole music source pool (L1 APIs + L2 LX scripts)."""
    try:
        body, version, source_count, script_count = build_payload()
    except (OSError, ValueError) as error:
        return JSONResponse(
            {"detail": "music sources unavailable: %s" % error}, status_code=503
        )
    headers = {
        "X-Fuguang-Version": str(version),
        "X-Fuguang-Music-Version": str(version),
        "X-Fuguang-Music-Sources": str(source_count),
        "X-Fuguang-Music-Scripts": str(script_count),
        "Cache-Control": "no-store",
    }
    signature = sources.sign_body(body)
    if signature:
        headers[sources.SIGNATURE_HEADER] = signature
    return Response(content=body, media_type="application/json", headers=headers)


@router.get("/music/{filename}")
def get_music_script(filename: str) -> Response:
    """Serve verified LX script files published by publish_cycle."""
    if not _SAFE_JS_RE.match(filename) or ".." in filename:
        return PlainTextResponse("not found", status_code=404)
    static_dir = os.environ.get("CROWD_MUSIC_STATIC_DIR", STATIC_DIR)
    full = os.path.join(static_dir, filename)
    if not os.path.isfile(full):
        return PlainTextResponse("not found", status_code=404)
    with open(full, "rb") as handle:
        data = handle.read()
    return Response(
        content=data,
        media_type="application/javascript; charset=utf-8",
        headers={"Cache-Control": "public, max-age=3600"},
    )
