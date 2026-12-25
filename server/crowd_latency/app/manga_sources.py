"""Manga remote delivery (`GET /v1/manga/sources`).

Same shape as `vod_sources.py`: a canonical JSON document, an opaque version in
its own namespace, optional HMAC signature. What is delivered is a **source
list** (api base + mirrors + headers + rate limit + health), not parsing code —
the client picks a parser by `protocol`, so adding a manga source, rotating a
domain or retuning the rate limit needs no client release.

Version namespace: 20280000 + crc32 % 990000 (live list 2026xxxx, VOD 2027xxxx,
music 2029xxxx). Editing `manga_sources.json` lands on the next cold start.
"""

from __future__ import annotations

import json
import os
import time
import zlib
from typing import Any, Dict, Tuple

from fastapi import APIRouter
from fastapi.responses import JSONResponse, Response

from . import sources

router = APIRouter()

CONFIG_PATH = os.environ.get(
    "CROWD_MANGA_SOURCES_PATH", "/opt/crowd-latency/data/manga_sources.json"
)
MIN_CLIENT_VERSION = os.environ.get("CROWD_MANGA_MIN_CLIENT", "0.5.0")
# Independent namespace; live=2026xxxx, vod=2027xxxx, music=2029xxxx.
_MANGA_VERSION_BASE = 20280000

_META_KEYS = frozenset(("manga_version", "min_client_version"))


def _load_config() -> Dict[str, Any]:
    with open(CONFIG_PATH, "r", encoding="utf-8") as handle:
        config = json.load(handle)
    if not isinstance(config, dict):
        raise ValueError("manga config must be an object")
    return config


def _manga_block(config: Dict[str, Any]) -> Dict[str, Any]:
    manga = config.get("manga")
    if manga is None:
        manga = {key: value for key, value in config.items() if key not in _META_KEYS}
    if not isinstance(manga, dict) or not manga.get("sources"):
        raise ValueError("manga sources missing")
    return manga


def manga_version_for(manga: Dict[str, Any], explicit: Any = None) -> int:
    """Independent namespace; an explicit override wins, else content hash."""
    if explicit is not None:
        return int(explicit)
    digest = zlib.crc32(sources.canonical_json(manga).encode("utf-8")) & 0x7FFFFFFF
    return _MANGA_VERSION_BASE + digest % 990000


def build_payload() -> Tuple[bytes, int, int]:
    """Return (body bytes, manga_version, source count)."""
    config = _load_config()
    manga = _manga_block(config)
    version = manga_version_for(manga, config.get("manga_version"))
    document: Dict[str, Any] = {
        "manga_version": version,
        "min_client_version": str(
            config.get("min_client_version") or MIN_CLIENT_VERSION
        ),
        "generatedAt": int(time.time()),
        "categories": {"manga": manga},
    }
    body = sources.canonical_json(document).encode("utf-8")
    return body, version, len(manga.get("sources") or [])


@router.get("/v1/manga/sources")
def get_manga_sources() -> Response:
    """Whole manga source pool in the client's MangaSubscription wire shape."""
    try:
        body, version, source_count = build_payload()
    except (OSError, ValueError) as error:
        return JSONResponse(
            {"detail": "manga sources unavailable: %s" % error}, status_code=503
        )
    headers = {
        "X-Fuguang-Version": str(version),
        "X-Fuguang-Manga-Version": str(version),
        "X-Fuguang-Manga-Sources": str(source_count),
        # A version bump must land on the next cold start, not after a TTL.
        "Cache-Control": "no-store",
    }
    signature = sources.sign_body(body)
    if signature:
        headers[sources.SIGNATURE_HEADER] = signature
    return Response(content=body, media_type="application/json", headers=headers)
