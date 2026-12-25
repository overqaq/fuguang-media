"""VOD remote delivery (taskbook_vod_prelaunch V2).

`GET /v1/vod/sources` serves the VOD source pool the same way item 18 serves
live: a canonical JSON document plus an opaque version, optionally HMAC signed.

The version lives in the independent ``vod_version`` namespace (2027xxxx) and
is never the manifest/list version (2026xxxx): a VPS list import bumps the
list version and must not invalidate the VOD cache, and a VOD pool edit must
not perturb the live one. The document is editable without a client release:
change ``vod_sources.json`` (or point ``CROWD_VOD_SOURCES_PATH`` at it) and the
next client cold start picks it up.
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
    "CROWD_VOD_SOURCES_PATH", "/opt/crowd-latency/data/vod_sources.json"
)
MIN_CLIENT_VERSION = os.environ.get("CROWD_VOD_MIN_CLIENT", "0.4.3")
# Independent namespace; the live list uses 20260000 + crc32 % 1231.
_VOD_VERSION_BASE = 20270000

_META_KEYS = frozenset(("vod_version", "min_client_version"))


def _load_config() -> Dict[str, Any]:
    with open(CONFIG_PATH, "r", encoding="utf-8") as handle:
        config = json.load(handle)
    if not isinstance(config, dict):
        raise ValueError("vod config must be an object")
    return config


def _vod_block(config: Dict[str, Any]) -> Dict[str, Any]:
    vod = config.get("vod")
    if vod is None:
        vod = {key: value for key, value in config.items() if key not in _META_KEYS}
    if not isinstance(vod, dict) or not vod.get("sources"):
        raise ValueError("vod sources missing")
    return vod


def vod_version_for(vod: Dict[str, Any], explicit: Any = None) -> int:
    """Independent namespace; an explicit override wins, else content hash."""
    if explicit is not None:
        return int(explicit)
    digest = zlib.crc32(sources.canonical_json(vod).encode("utf-8")) & 0x7FFFFFFF
    return _VOD_VERSION_BASE + digest % 990000


def build_payload() -> Tuple[bytes, int, int]:
    """Return (body bytes, vod_version, source count)."""
    config = _load_config()
    vod = _vod_block(config)
    version = vod_version_for(vod, config.get("vod_version"))
    document: Dict[str, Any] = {
        "vod_version": version,
        "min_client_version": str(
            config.get("min_client_version") or MIN_CLIENT_VERSION
        ),
        "generatedAt": int(time.time()),
        "categories": {"vod": vod},
    }
    body = sources.canonical_json(document).encode("utf-8")
    return body, version, len(vod.get("sources") or [])


@router.get("/v1/vod/sources")
def get_vod_sources() -> Response:
    """Whole VOD pool in the client's VodSubscription wire shape."""
    try:
        body, version, source_count = build_payload()
    except (OSError, ValueError) as error:
        return JSONResponse(
            {"detail": "vod sources unavailable: %s" % error}, status_code=503
        )
    headers = {
        "X-Fuguang-Version": str(version),
        "X-Fuguang-Vod-Version": str(version),
        "X-Fuguang-Vod-Sources": str(source_count),
        # A version bump must land on the next cold start, not after a TTL.
        "Cache-Control": "no-store",
    }
    signature = sources.sign_body(body)
    if signature:
        headers[sources.SIGNATURE_HEADER] = signature
    return Response(content=body, media_type="application/json", headers=headers)
