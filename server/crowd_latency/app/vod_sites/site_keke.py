"""可可影视 (https://www.keke1.app) 网站解析器 -> 标准 MacCMS v10 源 (src-keke).

页面结构（实测 2026-12-26）：
  - 分类页：/channel/{type_id}.html（1=电影 / 2=剧集 / 3=综艺 / 4=动漫 / 6=短剧）
  - 搜索页：从首页表单读取隐藏令牌 `t`，请求 /search?k={keyword}&t={t}
  - 详情页：/detail/{vod_id}.html（.episode-list 内含 /play/{id}-{sid}-{nid}.html）
  - 播放页：/play/{id}-{sid}-{nid}.html 页面脚本直接暴露 1080P m3u8 直链
"""

from __future__ import annotations

import concurrent.futures
import re
import urllib.parse
from typing import List, Optional, Tuple

from .base import (
    VodDetail,
    VodEpisode,
    VodPage,
    VodPlayLine,
    VodSummary,
    WebVodSite,
    clean_html_text,
    extract_meta_description,
    fetch_text,
)

_M3U8_RE = re.compile(r"https?://[^\s\"'<>\\]+\.m3u8[^\s\"'<>\\]*", re.I)


def _extract_keke_m3u8(page_html: str) -> Optional[str]:
    """Extract the playable HLS stream URL embedded in keke play page HTML."""
    for url in _M3U8_RE.findall(page_html):
        cleaned = url.replace("\\/", "/").strip()
        if any(bad in cleaned.lower() for bad in ("placeholder", "logo", "test.m3u8")):
            continue
        return cleaned
    return None


class KekeSite(WebVodSite):
    site_slug = "keke"
    source_id = "src-keke"
    site_name = "可可影视"
    base_url = "https://www.keke1.app"
    has_ad = False
    categories = [
        {"type_id": 1, "type_name": "电影"},
        {"type_id": 2, "type_name": "剧集"},
        {"type_id": 3, "type_name": "综艺"},
        {"type_id": 4, "type_name": "动漫"},
        {"type_id": 6, "type_name": "短剧"},
    ]
    type_map = {"movie": 1, "tv": 2, "anime": 4, "shortdrama": 6}

    def _get_search_token(self, force_refresh: bool = False) -> str:
        html = fetch_text(
            self.base_url + "/",
            timeout=10.0,
            cache_ttl=0.0 if force_refresh else 900.0,
        )
        m = re.search(
            r'name=["\']t["\']\s+value=["\']([^"\']+)["\']',
            html,
            re.I,
        )
        return m.group(1).strip() if m else ""

    def _normalize_pic(self, raw: str) -> str:
        raw = (raw or "").strip()
        if not raw or "logo_placeholder" in raw:
            return ""
        if raw.startswith("http"):
            return raw
        if raw.startswith("/"):
            return urllib.parse.urljoin(self.base_url, raw)
        return ""

    def _parse_channel_cards(self, page_html: str, type_id: int) -> List[VodSummary]:
        items: List[VodSummary] = []
        seen: set[str] = set()
        for m in re.finditer(
            r'<a\s+href=["\']/detail/(\d+)\.html["\'][^>]*class=["\'][^"\']*v-item[^"\']*["\'][^>]*>(.*?)</a>',
            page_html,
            re.S | re.I,
        ):
            vid = m.group(1)
            if vid in seen:
                continue
            block = m.group(2)
            title = ""
            for tm in re.finditer(
                r'(<div[^>]*class=["\'][^"\']*v-item-title[^"\']*["\'][^>]*>)(.*?)</div>',
                block,
                re.S | re.I,
            ):
                if re.search(r"display\s*:\s*none|v-item-title-hidden", tm.group(1), re.I):
                    continue
                cand = clean_html_text(tm.group(2))
                if cand and "kekys.com" not in cand.lower() and "可可影视" not in cand:
                    title = cand
                    break
            if not title:
                alt_m = re.search(r'alt=["\']([^"\']+)["\']', block)
                title = clean_html_text(alt_m.group(1)) if alt_m else ""
            if not title or "kekys.com" in title.lower() or "可可影视" in title:
                continue

            pic = ""
            for pm in re.finditer(r'data-original=["\']([^"\']+)["\']', block):
                cand = self._normalize_pic(pm.group(1))
                if cand:
                    pic = cand
                    break

            rem_m = re.search(
                r'class=["\'][^"\']*v-item-bottom[^"\']*["\'][^>]*>(.*?)</div>',
                block,
                re.S | re.I,
            )
            remarks = clean_html_text(rem_m.group(1)) if rem_m else ""
            seen.add(vid)
            items.append(
                VodSummary(
                    vod_id=vid,
                    vod_name=title,
                    type_id=type_id,
                    type_name=self.category_name(type_id),
                    vod_pic=pic,
                    vod_remarks=remarks,
                )
            )
        return items

    def _parse_search_cards(self, page_html: str) -> List[VodSummary]:
        items: List[VodSummary] = []
        seen: set[str] = set()
        for m in re.finditer(
            r'<a\s+href=["\']/detail/(\d+)\.html["\'][^>]*class=["\'][^"\']*search-result-item[^"\']*["\'][^>]*>(.*?)</a>',
            page_html,
            re.S | re.I,
        ):
            vid = m.group(1)
            if vid in seen:
                continue
            block = m.group(2)
            title_m = re.search(
                r'class=["\'][^"\']*title[^"\']*["\'][^>]*>(.*?)</',
                block,
                re.S | re.I,
            )
            title = clean_html_text(title_m.group(1)) if title_m else ""
            if not title:
                alt_m = re.search(r'alt=["\']([^"\']+)["\']', block)
                title = clean_html_text(alt_m.group(1)) if alt_m else ""
            if not title or "kekys.com" in title.lower() or "可可影视" in title:
                continue

            pic = ""
            for pm in re.finditer(r'data-original=["\']([^"\']+)["\']', block):
                cand = self._normalize_pic(pm.group(1))
                if cand:
                    pic = cand
                    break

            cat_m = re.search(
                r'search-result-item-header[^>]*>.*?<div>(.*?)</div>',
                block,
                re.S | re.I,
            )
            cat_text = clean_html_text(cat_m.group(1)) if cat_m else ""
            tid = 1
            if "剧集" in cat_text or "连续剧" in cat_text:
                tid = 2
            elif "综艺" in cat_text:
                tid = 3
            elif "动漫" in cat_text:
                tid = 4
            elif "短剧" in cat_text:
                tid = 6

            seen.add(vid)
            items.append(
                VodSummary(
                    vod_id=vid,
                    vod_name=title,
                    type_id=tid,
                    type_name=self.category_name(tid),
                    vod_pic=pic,
                    vod_remarks=cat_text,
                )
            )
        return items

    def list_by_type(self, type_id: int, page: int = 1) -> VodPage:
        tid = type_id if type_id in (1, 2, 3, 4, 6) else 1
        pg = max(1, page)
        url = (
            f"{self.base_url}/channel/{tid}.html"
            if pg == 1
            else f"{self.base_url}/show/{tid}-----2-{pg}.html"
        )
        try:
            html = fetch_text(url, referer=self.base_url + "/", timeout=10.0, cache_ttl=300.0)
        except Exception:  # noqa: BLE001
            html = fetch_text(
                f"{self.base_url}/channel/{tid}.html",
                referer=self.base_url + "/",
                timeout=10.0,
                cache_ttl=300.0,
            )
        items = self._parse_channel_cards(html, tid)
        return VodPage(
            items=items[:24],
            page=pg,
            pagecount=20 if items else 1,
            total=max(len(items) * 10, len(items)),
        )

    def search(self, keyword: str, page: int = 1) -> VodPage:
        kw = keyword.strip()
        if not kw:
            return VodPage()
        tok = self._get_search_token(force_refresh=False)
        surl = (
            f"{self.base_url}/search?k={urllib.parse.quote(kw)}"
            f"&t={urllib.parse.quote(tok)}"
        )
        html = fetch_text(surl, referer=self.base_url + "/", timeout=10.0, cache_ttl=180.0)
        items = self._parse_search_cards(html)
        if not items and tok:
            # Token may have rotated; refresh homepage token once
            tok2 = self._get_search_token(force_refresh=True)
            if tok2 and tok2 != tok:
                surl2 = (
                    f"{self.base_url}/search?k={urllib.parse.quote(kw)}"
                    f"&t={urllib.parse.quote(tok2)}"
                )
                html = fetch_text(surl2, referer=self.base_url + "/", timeout=10.0, cache_ttl=180.0)
                items = self._parse_search_cards(html)
        return VodPage(
            items=items[:20],
            page=max(1, page),
            pagecount=1,
            total=len(items),
        )

    def _resolve_play_url(self, play_path: str, detail_url: str) -> Optional[str]:
        purl = urllib.parse.urljoin(self.base_url, play_path)
        try:
            phtml = fetch_text(purl, referer=detail_url, timeout=8.0, cache_ttl=300.0)
        except Exception:  # noqa: BLE001
            return None
        return _extract_keke_m3u8(phtml)

    def detail(self, vod_id: str, max_episodes: int = 12) -> Optional[VodDetail]:
        vid = re.sub(r"[^0-9]", "", str(vod_id or ""))
        if not vid:
            return None
        detail_url = f"{self.base_url}/detail/{vid}.html"
        dhtml = fetch_text(detail_url, referer=self.base_url + "/", timeout=10.0, cache_ttl=300.0)

        # Clean title from <title> (detail-title on keke has an anti-copy domain prefix)
        t_m = re.search(r"<title[^>]*>(.*?)</title>", dhtml, re.S | re.I)
        title = clean_html_text(t_m.group(1)) if t_m else ""
        title = re.sub(r"[-_—|]\s*(?:高清|免费|在线|可可影视).*$", "", title).strip()
        if not title:
            return None

        pic = ""
        for pm in re.finditer(r'data-original=["\']([^"\']+)["\']', dhtml):
            cand = self._normalize_pic(pm.group(1))
            if cand and "/cover/" in cand:
                pic = cand
                break

        intro = extract_meta_description(dhtml)
        year_m = re.search(r'detail-info-row-side[^>]*>年份[：:]?</div>.*?((?:19|20)\d{2})', dhtml, re.S)
        year = year_m.group(1) if year_m else ""

        # Parse episode-list blocks (each block = one play line)
        ep_blocks = re.findall(
            r'<div[^>]*class=["\'][^"\']*episode-list[^"\']*["\'][^>]*>(.*?)</div>',
            dhtml,
            re.S | re.I,
        )
        selected_blocks: List[List[Tuple[str, str]]] = []
        for blk in ep_blocks:
            eps: List[Tuple[str, str]] = []
            seen_p: set[str] = set()
            for em in re.finditer(
                r'<a[^>]*href=["\'](/play/\d+-\d+-\d+\.html)["\'][^>]*>(.*?)</a>',
                blk,
                re.S | re.I,
            ):
                ep_path = em.group(1)
                ep_name = clean_html_text(em.group(2)) or f"第{len(eps) + 1}集"
                if ep_path not in seen_p:
                    seen_p.add(ep_path)
                    eps.append((ep_name, ep_path))
            if eps:
                selected_blocks.append(eps)
            if len(selected_blocks) >= 2:
                break

        if not selected_blocks:
            # Fallback: find any /play/<vid>- link on page
            eps = []
            seen_p = set()
            for em in re.finditer(
                r'<a[^>]*href=["\'](/play/' + vid + r'-\d+-\d+\.html)["\'][^>]*>(.*?)</a>',
                dhtml,
                re.S | re.I,
            ):
                ep_path = em.group(1)
                if ep_path not in seen_p:
                    seen_p.add(ep_path)
                    eps.append((clean_html_text(em.group(2)) or "正片", ep_path))
            if eps:
                selected_blocks.append(eps[:max_episodes])

        lines: List[VodPlayLine] = []
        # Resolve primary line (and fallback to 2nd line if 1st fails)
        for idx, blk_eps in enumerate(selected_blocks):
            chosen = blk_eps[: max(1, max_episodes)]
            resolved_eps: List[VodEpisode] = []
            with concurrent.futures.ThreadPoolExecutor(
                max_workers=min(6, len(chosen))
            ) as pool:
                futs = [
                    (ep_name, pool.submit(self._resolve_play_url, ep_path, detail_url))
                    for ep_name, ep_path in chosen
                ]
                for ep_name, fut in futs:
                    stream = fut.result()
                    if stream:
                        resolved_eps.append(VodEpisode(name=ep_name, url=stream))
            if resolved_eps:
                lines.append(
                    VodPlayLine(
                        line_name=f"可可线路{idx + 1}",
                        episodes=resolved_eps,
                    )
                )
                break  # Primary playable line succeeded; avoid extra upstream load

        total_eps = len(selected_blocks[0]) if selected_blocks else 0
        summary = VodSummary(
            vod_id=vid,
            vod_name=title,
            type_id=2 if total_eps > 1 else 1,
            vod_pic=pic,
            vod_year=year,
            vod_remarks=f"共{total_eps}集" if total_eps > 1 else ("1080P" if lines else ""),
            vod_content=intro,
        )
        return VodDetail(summary=summary, lines=lines)
