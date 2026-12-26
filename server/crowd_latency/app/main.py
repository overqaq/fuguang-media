"""Crowd-sourced playback latency reporting service.

Endpoints (deliberately only these three):
  POST /v1/reports    batch upload, JSON array, at most 100 items
  GET  /v1/ranking    region ranking aggregated over the last 7 days
  GET  /healthz       liveness probe

Region resolution priority: explicit client province/carrier > GeoIP inference
from the request IP > unknown bucket.  The IP is only used for the in-memory
lookup and is never persisted or logged.
"""

from __future__ import annotations

import json
import os
import time
from contextlib import asynccontextmanager
from typing import Any, Dict, Optional, Tuple

from fastapi import FastAPI, Query, Request
from fastapi.responses import JSONResponse, PlainTextResponse

from . import aggregate, app_update, geoip, store, vod_sites, vod_sources

MAX_BATCH = int(os.environ.get("CROWD_MAX_BATCH", "100"))
MIN_LATENCY_MS = 1
MAX_LATENCY_MS = 60000
MAX_SOURCE_ID_LEN = 128
MAX_REGION_LEN = 64
# Tolerate a client clock running up to one day ahead, reject nonsensical ts.
MAX_TS_SKEW_SECONDS = 24 * 3600

UNKNOWN = "unknown"
_UNKNOWN_ALIASES = {"", "unknown", "null", "none", "未知"}


@asynccontextmanager
async def lifespan(_: FastAPI):
    store.init_db()
    geoip.load()
    yield


app = FastAPI(
    title="crowd-latency",
    docs_url=None,
    redoc_url=None,
    openapi_url=None,
    lifespan=lifespan,
)


def normalize_region(value: Any) -> str:
    """Missing / blank / 'unknown' province goes to the GeoIP fallback."""
    if not isinstance(value, str):
        return UNKNOWN
    text = value.strip()
    if text.lower() in _UNKNOWN_ALIASES:
        return UNKNOWN
    return text[:MAX_REGION_LEN]


def _as_int(value: Any) -> Optional[int]:
    if isinstance(value, bool):
        return None
    if isinstance(value, int):
        return value
    if isinstance(value, float) and value.is_integer():
        return int(value)
    return None


def infer_request_region(request: Request) -> Tuple[str, str]:
    """Infer (province, carrier) from the request IP; never stores the IP."""
    ip = geoip.resolve_client_ip(
        request.headers.get("x-forwarded-for"),
        request.client.host if request.client else None,
    )
    return geoip.lookup(ip)


def parse_report(
    item: Any,
    now: int,
    fallback_province: str = UNKNOWN,
    fallback_carrier: str = UNKNOWN,
) -> Optional[Tuple[str, str, str, int, int]]:
    """Validate one report item. Returns None when the item must be dropped."""
    if not isinstance(item, dict):
        return None

    source_id = item.get("sourceId")
    if not isinstance(source_id, str):
        return None
    source_id = source_id.strip()
    if not source_id or len(source_id) > MAX_SOURCE_ID_LEN:
        return None

    latency_ms = _as_int(item.get("latencyMs"))
    if latency_ms is None or not (MIN_LATENCY_MS <= latency_ms <= MAX_LATENCY_MS):
        return None

    ts = _as_int(item.get("ts"))
    if ts is None or ts < 1 or ts > now + MAX_TS_SKEW_SECONDS:
        return None

    province = normalize_region(item.get("province"))
    if province == UNKNOWN:
        province = fallback_province or UNKNOWN

    carrier = geoip.normalize_carrier(item.get("carrier"))
    if carrier == UNKNOWN:
        carrier = fallback_carrier or UNKNOWN

    return (province, carrier, source_id, latency_ms, ts)


@app.get("/healthz")
def healthz() -> PlainTextResponse:
    return PlainTextResponse("ok")


@app.post("/v1/reports")
async def post_reports(request: Request) -> JSONResponse:
    try:
        payload = await request.json()
    except (json.JSONDecodeError, UnicodeDecodeError):
        return JSONResponse({"detail": "invalid JSON"}, status_code=400)

    if not isinstance(payload, list):
        return JSONResponse({"detail": "expected a JSON array"}, status_code=400)
    if len(payload) > MAX_BATCH:
        return JSONResponse(
            {"detail": "batch too large", "max": MAX_BATCH},
            status_code=413,
        )

    now = int(time.time())
    fallback_province, fallback_carrier = infer_request_region(request)
    rows = [
        parsed
        for item in payload
        if (parsed := parse_report(item, now, fallback_province, fallback_carrier))
    ]
    # Only the five report fields survive; unknown keys are ignored above.
    store.insert_reports(rows)
    return JSONResponse(
        {
            "accepted": len(rows),
            "rejected": len(payload) - len(rows),
        }
    )


@app.get("/v1/ranking")
def get_ranking(
    request: Request,
    province: Optional[str] = Query(default=None),
    carrier: Optional[str] = Query(default=None),
) -> Dict[str, object]:
    region_province = normalize_region(province)
    region_carrier = geoip.normalize_carrier(carrier)

    if region_province == UNKNOWN or region_carrier == UNKNOWN:
        inferred_province, inferred_carrier = infer_request_region(request)
        if region_province == UNKNOWN:
            region_province = inferred_province
        if region_carrier == UNKNOWN:
            region_carrier = inferred_carrier

    now = int(time.time())
    since = now - aggregate.DEFAULT_WINDOW_SECONDS
    rows = store.fetch_region_rows(region_province, region_carrier, since)
    items = aggregate.build_ranking(rows, now)
    return {
        "region": {"province": region_province, "carrier": region_carrier},
        "generatedAt": now,
        "items": items,
    }

app.include_router(vod_sources.router)
app.include_router(vod_sites.router)
app.include_router(app_update.router)
