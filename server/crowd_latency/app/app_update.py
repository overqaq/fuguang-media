"""App OTA update manifest (auto-release pipeline, 2026-12-26).

`GET /v1/app/update.json` serves the small (<1KB) update manifest the client's
`AppUpdateManager` polls on cold start (`SOURCES_BASE_URL + /v1/app/update.json`,
see `AppUpdateParser.parseServerManifest`).  The APK itself lives on GitHub
Releases; this endpoint only points at it, so the VPS never carries APK traffic.

The manifest is produced by `scripts/release_update.sh` (versionCode/versionName/
sha256/sizeBytes/中文 releaseNotes) and scp'd to
`CROWD_APP_UPDATE_PATH` (default `/opt/crowd-latency/data/app_update.json`).
The file is read per request, so publishing a new version needs no restart.

Failure policy: a missing manifest is `404` (client treats "no manifest" as
"no update", never as an error), a malformed one is `503` so a broken publish
shows up in monitoring instead of silently meaning "up to date".
"""

from __future__ import annotations

import json
import os
from typing import Any, Dict

from fastapi import APIRouter
from fastapi.responses import JSONResponse, Response

router = APIRouter()

CONFIG_PATH = os.environ.get(
    "CROWD_APP_UPDATE_PATH", "/opt/crowd-latency/data/app_update.json"
)
REQUIRED_KEYS = ("versionCode", "versionName", "downloadUrl")


def load_manifest(path: str = "") -> Dict[str, Any]:
    """Read and validate the published manifest (raises on unreadable/malformed)."""
    target = path or CONFIG_PATH
    with open(target, "r", encoding="utf-8") as handle:
        payload = json.load(handle)
    if not isinstance(payload, dict):
        raise ValueError("update manifest must be a JSON object")
    missing = [key for key in REQUIRED_KEYS if not payload.get(key)]
    if missing:
        raise ValueError("update manifest missing keys: %s" % ",".join(missing))
    return payload


@router.get("/v1/app/update.json")
def get_update_manifest() -> Response:
    try:
        payload = load_manifest()
    except FileNotFoundError:
        return JSONResponse({"detail": "no published update yet"}, status_code=404)
    except (OSError, ValueError) as error:
        return JSONResponse(
            {"detail": "update manifest unavailable: %s" % error}, status_code=503
        )
    body = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    return Response(
        content=body,
        media_type="application/json",
        headers={
            # A new release must land on the next cold start, not after a CDN TTL.
            "Cache-Control": "no-store",
            "X-Fuguang-Update-Version": str(payload.get("versionCode")),
            "X-Fuguang-Update-Name": str(payload.get("versionName")),
        },
    )
