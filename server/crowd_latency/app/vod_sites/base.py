"""Website-to-VOD-Source adapter base classes and MacCMS v10 wire serializer.

Turns ordinary public HTML video websites (no login, no captcha) into standard
MacCMS v10 JSON endpoints (`/v1/vod/site/<slug>`) consumable directly by the
Android app (`MaccmsAdapter.kt`) and the 6-hour probe pipeline
(`probe_vod_round.py`) without proxying any video media bytes through the VPS.
"""

from __future__ import annotations

import abc
import concurrent.futures
import html as html_lib
import http.client
import json
import re
import socket
import ssl
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass, field
from typing import Any, Dict, List, Optional, Tuple

DEFAULT_UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) "
    "Chrome/126.0.0.0 Safari/537.36"
)

_SSL_CTX = ssl.create_default_context()
_SSL_CTX.check_hostname = False
_SSL_CTX.verify_mode = ssl.CERT_NONE


@dataclass
class VodSummary:
    vod_id: str
    vod_name: str
    type_id: int = 1
    type_name: str = ""
    vod_pic: str = ""
    vod_year: str = ""
    vod_area: str = ""
    vod_remarks: str = ""
    vod_actor: str = ""
    vod_director: str = ""
    vod_content: str = ""


@dataclass
class VodEpisode:
    name: str
    url: str


@dataclass
class VodPlayLine:
    line_name: str
    episodes: List[VodEpisode] = field(default_factory=list)


@dataclass
class VodDetail:
    summary: VodSummary
    lines: List[VodPlayLine] = field(default_factory=list)


@dataclass
class VodPage:
    items: List[VodSummary] = field(default_factory=list)
    page: int = 1
    pagecount: int = 1
    total: int = 0


class _TTLCache:
    """Thread-safe bounded in-memory TTL cache for HTML/detail responses."""

    def __init__(self, max_entries: int = 512) -> None:
        self._max = max_entries
        self._lock = threading.Lock()
        self._data: Dict[str, Tuple[float, Any]] = {}

    def get(self, key: str) -> Any:
        now = time.monotonic()
        with self._lock:
            entry = self._data.get(key)
            if entry is None:
                return None
            expires, value = entry
            if now >= expires:
                self._data.pop(key, None)
                return None
            return value

    def set(self, key: str, value: Any, ttl_sec: float) -> None:
        now = time.monotonic()
        with self._lock:
            if len(self._data) >= self._max:
                expired = [k for k, (exp, _) in self._data.items() if now >= exp]
                for k in expired:
                    self._data.pop(k, None)
                if len(self._data) >= self._max:
                    oldest = min(self._data.items(), key=lambda kv: kv[1][0])[0]
                    self._data.pop(oldest, None)
            self._data[key] = (now + ttl_sec, value)


_SHARED_CACHE = _TTLCache(max_entries=1024)
_DNS_V4_CACHE = _TTLCache(max_entries=256)


def _resolve_ipv4(host: str, port: int) -> str:
    """Resolve IPv4 A record with short TTL cache (avoids 5s IPv6 AAAA/SYN stalls on VPS)."""
    cached = _DNS_V4_CACHE.get(host)
    if cached:
        return cached
    infos = socket.getaddrinfo(host, port, socket.AF_INET, socket.SOCK_STREAM)
    if not infos:
        raise OSError(f"No IPv4 address for {host}")
    ip = infos[0][4][0]
    _DNS_V4_CACHE.set(host, ip, 600.0)
    return ip


def _create_ipv4_connection(address: Tuple[str, int], timeout: float) -> socket.socket:
    host, port = address
    ip = _resolve_ipv4(host, port)
    sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    sock.settimeout(timeout)
    try:
        sock.connect((ip, port))
        return sock
    except Exception:
        sock.close()
        raise


class _IPv4HTTPConnection(http.client.HTTPConnection):
    def connect(self) -> None:
        self.sock = _create_ipv4_connection((self.host, self.port), self.timeout)


class _IPv4HTTPSConnection(http.client.HTTPSConnection):
    def connect(self) -> None:
        raw_sock = _create_ipv4_connection((self.host, self.port), self.timeout)
        self.sock = self._context.wrap_socket(raw_sock, server_hostname=self.host)


class _IPv4HTTPHandler(urllib.request.HTTPHandler):
    def http_open(self, req):  # type: ignore[override]
        return self.do_open(_IPv4HTTPConnection, req)


class _IPv4HTTPSHandler(urllib.request.HTTPSHandler):
    def __init__(self, context: ssl.SSLContext) -> None:
        super().__init__(context=context)

    def https_open(self, req):  # type: ignore[override]
        return self.do_open(_IPv4HTTPSConnection, req, context=self._context)


_IPV4_OPENER = urllib.request.build_opener(
    _IPv4HTTPHandler(),
    _IPv4HTTPSHandler(_SSL_CTX),
)


def clean_html_text(raw: str, max_chars: int = 0) -> str:
    """Strip HTML tags, unescape entities, and collapse whitespace."""
    if not raw:
        return ""
    text = re.sub(r"<[^>]+>", " ", raw)
    text = html_lib.unescape(text)
    text = re.sub(r"\s+", " ", text).strip()
    if max_chars > 0 and len(text) > max_chars:
        return text[:max_chars]
    return text


def fetch_text(
    url: str,
    *,
    referer: Optional[str] = None,
    headers: Optional[Dict[str, str]] = None,
    timeout: float = 10.0,
    max_bytes: int = 512_000,
    cache_ttl: float = 0.0,
) -> str:
    """Fetch UTF-8 text from an upstream website with optional TTL caching."""
    cache_key = f"text:{url}|{referer or ''}"
    if cache_ttl > 0:
        cached = _SHARED_CACHE.get(cache_key)
        if cached is not None:
            return cached

    req_headers = {
        "User-Agent": DEFAULT_UA,
        "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language": "zh-CN,zh;q=0.9,en;q=0.8",
    }
    if referer:
        req_headers["Referer"] = referer
    if headers:
        req_headers.update(headers)

    req = urllib.request.Request(url, headers=req_headers)
    with _IPV4_OPENER.open(req, timeout=timeout) as resp:
        raw = resp.read(max_bytes)
    text = raw.decode("utf-8", errors="ignore")
    if cache_ttl > 0 and text:
        _SHARED_CACHE.set(cache_key, text, cache_ttl)
    return text


def fetch_json(
    url: str,
    *,
    referer: Optional[str] = None,
    headers: Optional[Dict[str, str]] = None,
    timeout: float = 10.0,
    cache_ttl: float = 0.0,
) -> Any:
    text = fetch_text(
        url,
        referer=referer,
        headers=headers,
        timeout=timeout,
        cache_ttl=cache_ttl,
    )
    return json.loads(text)


def extract_meta_description(page_html: str) -> str:
    m = re.search(
        r'<meta\s+[^>]*name=["\']description["\'][^>]*content=["\']([^"\']+)["\']',
        page_html,
        re.I,
    )
    if not m:
        m = re.search(
            r'<meta\s+[^>]*content=["\']([^"\']+)["\'][^>]*name=["\']description["\']',
            page_html,
            re.I,
        )
    return clean_html_text(m.group(1), max_chars=500) if m else ""


class WebVodSite(abc.ABC):
    """Standard 3-interface contract for wrapping a public video website."""

    site_slug: str
    source_id: str
    site_name: str
    base_url: str
    categories: List[Dict[str, Any]]
    type_map: Dict[str, int]
    has_ad: bool = False

    def category_name(self, type_id: int) -> str:
        for cat in self.categories:
            if int(cat["type_id"]) == int(type_id):
                return str(cat["type_name"])
        return ""

    @abc.abstractmethod
    def list_by_type(self, type_id: int, page: int = 1) -> VodPage:
        """Browse one category page."""

    @abc.abstractmethod
    def search(self, keyword: str, page: int = 1) -> VodPage:
        """Search items by keyword."""

    @abc.abstractmethod
    def detail(self, vod_id: str, max_episodes: int = 12) -> Optional[VodDetail]:
        """Resolve item metadata + episodes with direct playable stream URLs."""

    def resolve_many(
        self,
        summaries: List[VodSummary],
        *,
        resolve_limit: int = 4,
        max_episodes: int = 8,
        workers: int = 4,
    ) -> List[VodDetail]:
        """Resolve playable detail concurrently for top items; keep rest as summary."""
        head = summaries[:resolve_limit]
        tail = summaries[resolve_limit:]
        resolved: Dict[str, VodDetail] = {}

        def _one(s: VodSummary) -> Tuple[str, VodDetail]:
            cache_key = f"detail:{self.site_slug}:{s.vod_id}:{max_episodes}"
            cached = _SHARED_CACHE.get(cache_key)
            if cached is not None:
                return s.vod_id, cached
            try:
                det = self.detail(s.vod_id, max_episodes=max_episodes)
                if det is not None:
                    # Backfill summary fields if detail page missed them
                    if not det.summary.vod_pic and s.vod_pic:
                        det.summary.vod_pic = s.vod_pic
                    if not det.summary.vod_remarks and s.vod_remarks:
                        det.summary.vod_remarks = s.vod_remarks
                    if not det.summary.vod_year and s.vod_year:
                        det.summary.vod_year = s.vod_year
                    if not det.summary.vod_area and s.vod_area:
                        det.summary.vod_area = s.vod_area
                    if det.summary.type_id <= 0 and s.type_id > 0:
                        det.summary.type_id = s.type_id
                    if det.lines:
                        _SHARED_CACHE.set(cache_key, det, 600.0)
                    return s.vod_id, det
            except Exception:  # noqa: BLE001
                pass
            return s.vod_id, VodDetail(summary=s, lines=[])

        if head:
            with concurrent.futures.ThreadPoolExecutor(
                max_workers=min(workers, len(head))
            ) as pool:
                for vid, det in pool.map(_one, head):
                    resolved[vid] = det

        out: List[VodDetail] = []
        for s in head:
            out.append(resolved.get(s.vod_id, VodDetail(summary=s, lines=[])))
        for s in tail:
            out.append(VodDetail(summary=s, lines=[]))
        return out


def _serialize_play_lines(lines: List[VodPlayLine]) -> Tuple[str, str]:
    valid_lines = [ln for ln in lines if ln.episodes]
    if not valid_lines:
        return "", ""
    play_from = "$$$".join(ln.line_name for ln in valid_lines)
    play_url = "$$$".join(
        "#".join(f"{ep.name}${ep.url}" for ep in ln.episodes)
        for ln in valid_lines
    )
    return play_from, play_url


def summary_to_maccms(item: VodSummary, site: WebVodSite) -> Dict[str, Any]:
    return {
        "vod_id": item.vod_id,
        "vod_name": item.vod_name,
        "type_id": item.type_id,
        "type_name": item.type_name or site.category_name(item.type_id),
        "vod_pic": item.vod_pic,
        "vod_year": item.vod_year,
        "vod_area": item.vod_area,
        "vod_remarks": item.vod_remarks,
        "vod_actor": item.vod_actor,
        "vod_director": item.vod_director,
        "vod_content": item.vod_content,
        "vod_play_from": "",
        "vod_play_url": "",
    }


def detail_to_maccms(det: VodDetail, site: WebVodSite) -> Dict[str, Any]:
    obj = summary_to_maccms(det.summary, site)
    play_from, play_url = _serialize_play_lines(det.lines)
    obj["vod_play_from"] = play_from
    obj["vod_play_url"] = play_url
    return obj


def to_maccms_list_response(page: VodPage, site: WebVodSite) -> Dict[str, Any]:
    items = [summary_to_maccms(it, site) for it in page.items]
    total = page.total or len(items)
    return {
        "code": 1,
        "msg": "数据列表",
        "page": page.page,
        "pagecount": max(1, page.pagecount),
        "limit": str(len(items) or 20),
        "total": total,
        "class": site.categories,
        "list": items,
    }


def to_maccms_detail_response(
    details: List[VodDetail],
    site: WebVodSite,
    *,
    page: int = 1,
    pagecount: int = 1,
    total: Optional[int] = None,
) -> Dict[str, Any]:
    items = [detail_to_maccms(d, site) for d in details]
    return {
        "code": 1,
        "msg": "数据列表",
        "page": page,
        "pagecount": max(1, pagecount),
        "limit": str(len(items) or 20),
        "total": total if total is not None else len(items),
        "class": site.categories,
        "list": items,
    }
