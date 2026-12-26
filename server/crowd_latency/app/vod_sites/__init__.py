"""Registry of web-adapted VOD site parsers and FastAPI router export."""

from __future__ import annotations

from typing import Dict, List, Optional

from .base import WebVodSite
from .site_duboku import DubokuSite
from .site_keke import KekeSite
from .site_nnyy import NnyySite

_ALL_SITES: List[WebVodSite] = [
    DubokuSite(),
    KekeSite(),
    NnyySite(),
]

SITES: Dict[str, WebVodSite] = {s.site_slug: s for s in _ALL_SITES}


def get_site(slug: str) -> Optional[WebVodSite]:
    return SITES.get((slug or "").strip().lower())


try:
    from .router import router  # noqa: F401
except ImportError:  # pragma: no cover - allow importing pure parsers without FastAPI
    router = None  # type: ignore[assignment]
