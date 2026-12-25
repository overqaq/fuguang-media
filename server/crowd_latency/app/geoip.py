"""In-memory GeoIP inference using the free QQWry database.

Privacy: the client IP is used *only* for the synchronous lookup of the current
request.  It is never written to SQLite or to any application log, and the
nginx vhost keeps ``access_log off``.

The QQWry data file is not part of the repository; ``deploy/install.sh``
downloads a pinned release and verifies its sha256 on the VPS.
"""

from __future__ import annotations

import ipaddress
import json
import logging
import os
import re
import sys
import threading
from typing import Any, Dict, List, Optional, Tuple

try:  # pragma: no cover - exercised implicitly through lookup()
    from qqwry import QQwry
except ImportError:  # keep /healthz working even if the optional DB is absent
    QQwry = None  # type: ignore[assignment,misc]

LOG = logging.getLogger("crowd_latency.geoip")

UNKNOWN = "unknown"
MOBILE = "mobile"
TELECOM = "telecom"
UNION = "union"

DEFAULT_GEOIP_DB = "/var/lib/crowd-latency/qqwry.dat"
MAX_REGION_LEN = 64

_DASH_RE = re.compile(r"\s*[\u2013\u2014\u2015\-\uff0d]\s*")

_lock = threading.Lock()
_db = None
_loaded = False


def db_path() -> str:
    return os.environ.get("CROWD_GEOIP_DB", DEFAULT_GEOIP_DB)


def reset() -> None:
    """Drop the loaded database (used by tests / after replacing the file)."""
    global _db, _loaded
    with _lock:
        _db = None
        _loaded = False


def load() -> bool:
    """Load the QQWry file once. Returns True when a database is ready."""
    global _db, _loaded
    with _lock:
        if _loaded:
            return _db is not None
        _loaded = True
        if QQwry is None:
            LOG.warning("qqwry-py3 is not installed; GeoIP inference disabled")
            return False
        path = db_path()
        if not os.path.isfile(path):
            LOG.warning("GeoIP database missing at %s; inference falls back to unknown", path)
            return False
        try:
            database = QQwry()
            # loadindex=False keeps RSS ~28MB lower; QQWry still does >50k
            # lookups/s without the optional in-memory index, far beyond the
            # 60 req/min/IP limit of this service.
            if not database.load_file(path, loadindex=False):
                LOG.warning("GeoIP database at %s could not be parsed", path)
                return False
        except Exception as exc:  # pragma: no cover - defensive
            LOG.warning("GeoIP database load failed (%s); inference disabled", exc)
            return False
        _db = database
        LOG.warning("GeoIP database loaded from %s", path)
        return True


def _get_db():
    if not _loaded:
        load()
    return _db


def resolve_client_ip(xff: Optional[str], peer: Optional[str]) -> Optional[str]:
    """Return the public client IP, or None for loopback/private/invalid input.

    nginx overwrites ``X-Forwarded-For`` with ``$remote_addr`` so the first
    entry is the real client.  ``peer`` is the fallback for direct local
    requests (load tests / diagnostics).
    """
    candidates: List[str] = []
    if xff:
        candidates.append(xff.split(",")[0].strip())
    if peer:
        candidates.append(peer.strip())

    for candidate in candidates:
        if not candidate:
            continue
        try:
            address = ipaddress.ip_address(candidate)
        except ValueError:
            continue
        if address.version == 6:
            mapped = address.ipv4_mapped
            if mapped is None:
                # QQWry only ships IPv4 data.
                continue
            address = mapped
        if not address.is_global:
            continue
        return str(address)
    return None


def normalize_carrier(value: Any) -> str:
    """Map carrier names to mobile / telecom / union / unknown."""
    if not isinstance(value, str):
        return UNKNOWN
    text = value.strip().lower()
    if not text:
        return UNKNOWN
    if "移动" in text or "铁通" in text or "mobile" in text or "cmcc" in text:
        return MOBILE
    if (
        "联通" in text
        or "网通" in text
        or "union" in text
        or "unicom" in text
        or "cucc" in text
    ):
        return UNION
    if "电信" in text or "telecom" in text or "ctcc" in text:
        return TELECOM
    return UNKNOWN


def extract_province(country: Any) -> str:
    """Extract a province from a QQWry country string.

    QQWry stores values like ``中国–江苏–南京`` (en dash separated) for
    mainland China and ``美国–加利福尼亚州–…`` / ``澳大利亚`` abroad.
    Mainland records return the short province name (``江苏``, ``北京``,
    ``香港``); foreign records return the country name.
    """
    if not isinstance(country, str):
        return UNKNOWN
    text = country.strip()
    if not text:
        return UNKNOWN
    parts = [part.strip() for part in _DASH_RE.split(text) if part.strip()]
    if not parts:
        return UNKNOWN
    if len(parts) >= 2 and parts[0] in ("中国", "China"):
        province = parts[1]
    else:
        province = parts[0]
    province = province.strip()
    return province[:MAX_REGION_LEN] if province else UNKNOWN


def infer_region(country: Any, isp: Any) -> Tuple[str, str]:
    """Combine QQWry country + ISP fields into (province, carrier)."""
    province = extract_province(country)
    carrier = normalize_carrier(isp)
    if carrier == UNKNOWN:
        carrier = normalize_carrier(country)
    return province, carrier


def lookup_detail(ip: Optional[str]) -> Dict[str, Any]:
    """Look up one IP and return the raw + normalized result (no persistence)."""
    detail: Dict[str, Any] = {
        "ip": ip,
        "raw": None,
        "province": UNKNOWN,
        "carrier": UNKNOWN,
    }
    if not ip:
        return detail
    database = _get_db()
    if database is None:
        return detail
    try:
        raw = database.lookup(ip)
    except Exception:  # pragma: no cover - malformed address in old DB
        return detail
    if not raw:
        return detail
    country, isp = raw
    province, carrier = infer_region(country, isp)
    detail.update({"raw": [country, isp], "province": province, "carrier": carrier})
    return detail


def lookup(ip: Optional[str]) -> Tuple[str, str]:
    detail = lookup_detail(ip)
    return str(detail["province"]), str(detail["carrier"])


def _main(argv: List[str]) -> int:
    if len(argv) != 2:
        print("usage: python -m app.geoip <ip>", file=sys.stderr)
        return 2
    load()
    print(json.dumps(lookup_detail(argv[1]), ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(_main(sys.argv))
