"""独播库 (https://www.dbku.tv) 网站解析器 -> 标准 MacCMS v10 源 (src-duboku).

页面结构（实测 2026-12-26）：
  - 分类页：/vodshow/{type_id}--------{page}---.html（1=电影 / 2=连续剧 / 3=综艺 / 4=动漫）
  - 搜索页：/vodsearch/-------------.html?wd={keyword}
  - 详情页：/voddetail/{vod_id}.html（myui-content__list 提取 /vodplay/{id}-{sid}-{nid}.html）
  - 播放页：/vodplay/{id}-{sid}-{nid}.html 内嵌 `var player_data = {...}`，
            encrypt=2 时 base64 + unquote 得到真实 m3u8 直链。
"""

from __future__ import annotations

import base64
import concurrent.futures
import json
import re
import urllib.parse
from typing import Dict, List, Optional, Tuple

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


def _decode_player_data(page_html: str) -> Optional[Tuple[str, str]]:
    """Extract (line_name, direct_url) from `var player_data` / `player_aaaa`."""
    m = re.search(
        r"var\s+player_(?:data|aaaa)\s*=\s*(\{.*?\})\s*(?:;|</script>)",
        page_html,
        re.S,
    )
    if not m:
        return None
    try:
        obj = json.loads(m.group(1))
    except Exception:  # noqa: BLE001
        return None
    raw_url = str(obj.get("url") or "").strip()
    enc = str(obj.get("encrypt") or "0")
    decoded = raw_url
    if enc == "2":
        try:
            decoded = urllib.parse.unquote(
                base64.b64decode(raw_url).decode("utf-8", errors="ignore")
            )
        except Exception:  # noqa: BLE001
            decoded = raw_url
    elif enc == "1":
        decoded = urllib.parse.unquote(raw_url)
    if not decoded.startswith("http"):
        return None
    line_name = str(obj.get("from") or "duboku").strip() or "duboku"
    return line_name, decoded


class DubokuSite(WebVodSite):
    site_slug = "duboku"
    source_id = "src-duboku"
    site_name = "独播库"
    base_url = "https://www.dbku.tv"
    has_ad = False
    categories = [
        {"type_id": 1, "type_name": "电影"},
        {"type_id": 2, "type_name": "连续剧"},
        {"type_id": 3, "type_name": "综艺"},
        {"type_id": 4, "type_name": "动漫"},
        {"type_id": 6, "type_name": "短剧"},
    ]
    type_map = {"movie": 1, "tv": 2, "anime": 4, "shortdrama": 6}

    def _parse_cards(self, page_html: str, default_type_id: int) -> List[VodSummary]:
        items: List[VodSummary] = []
        seen: set[str] = set()
        # Both category list and search result use myui-vodlist__thumb anchors
        pattern = re.compile(
            r'<a[^>]*class=["\'][^"\']*myui-vodlist__thumb[^"\']*["\'][^>]*'
            r'href=["\']/voddetail/(\d+)\.html["\'][^>]*>(.*?)</a>',
            re.S | re.I,
        )
        for m in pattern.finditer(page_html):
            vod_id = m.group(1)
            if vod_id in seen:
                continue
            full_tag = m.group(0)
            inner = m.group(2)
            title_m = re.search(r'title=["\']([^"\']+)["\']', full_tag)
            title = clean_html_text(title_m.group(1)) if title_m else ""
            if not title:
                continue
            pic_m = re.search(r'data-original=["\']([^"\']+)["\']', full_tag)
            pic = pic_m.group(1).strip() if pic_m else ""
            if pic.startswith("/"):
                pic = urllib.parse.urljoin(self.base_url, pic)
            rem_m = re.search(
                r'<span[^>]*class=["\'][^"\']*pic-text[^"\']*["\'][^>]*>(.*?)</span>',
                inner,
                re.S | re.I,
            )
            remarks = clean_html_text(rem_m.group(1)) if rem_m else ""
            seen.add(vod_id)
            items.append(
                VodSummary(
                    vod_id=vod_id,
                    vod_name=title,
                    type_id=default_type_id,
                    type_name=self.category_name(default_type_id),
                    vod_pic=pic,
                    vod_remarks=remarks,
                )
            )
        return items

    def list_by_type(self, type_id: int, page: int = 1) -> VodPage:
        if type_id == 6:
            res = self.search("短剧", page=page)
            for it in res.items:
                it.type_id = 6
                it.type_name = "短剧"
            return res
        tid = type_id if type_id in (1, 2, 3, 4) else 1
        pg = max(1, page)
        url = (
            f"{self.base_url}/vodtype/{tid}.html"
            if pg == 1
            else f"{self.base_url}/vodshow/{tid}--------{pg}---.html"
        )
        html = fetch_text(url, referer=self.base_url + "/", timeout=10.0, cache_ttl=300.0)
        items = self._parse_cards(html, tid)
        if not items and pg == 1:
            html = fetch_text(
                f"{self.base_url}/vodshow/{tid}--------1---.html",
                referer=self.base_url + "/",
                timeout=10.0,
                cache_ttl=300.0,
            )
            items = self._parse_cards(html, tid)
        return VodPage(
            items=items[:24],
            page=pg,
            pagecount=50 if items else 1,
            total=max(len(items) * 20, len(items)),
        )

    def search(self, keyword: str, page: int = 1) -> VodPage:
        kw = keyword.strip()
        if not kw:
            return VodPage()
        url = f"{self.base_url}/vodsearch/-------------.html?wd={urllib.parse.quote(kw)}"
        html = fetch_text(url, referer=self.base_url + "/", timeout=10.0, cache_ttl=180.0)
        items = self._parse_cards(html, 1)
        return VodPage(
            items=items[:20],
            page=max(1, page),
            pagecount=1,
            total=len(items),
        )

    def _resolve_play_url(self, play_path: str, detail_url: str) -> Optional[Tuple[str, str]]:
        purl = urllib.parse.urljoin(self.base_url, play_path)
        try:
            phtml = fetch_text(purl, referer=detail_url, timeout=8.0, cache_ttl=600.0)
        except Exception:  # noqa: BLE001
            return None
        return _decode_player_data(phtml)

    def detail(self, vod_id: str, max_episodes: int = 12) -> Optional[VodDetail]:
        vid = re.sub(r"[^0-9]", "", str(vod_id or ""))
        if not vid:
            return None
        detail_url = f"{self.base_url}/voddetail/{vid}.html"
        dhtml = fetch_text(detail_url, referer=self.base_url + "/", timeout=10.0, cache_ttl=600.0)

        h1_m = re.search(r"<h1[^>]*>(.*?)</h1>", dhtml, re.S | re.I)
        title = clean_html_text(h1_m.group(1)) if h1_m else ""
        if not title:
            return None

        pic_m = re.search(
            r'myui-content__thumb.*?data-original=["\']([^"\']+)["\']',
            dhtml,
            re.S | re.I,
        )
        pic = pic_m.group(1).strip() if pic_m else ""
        if pic.startswith("/"):
            pic = urllib.parse.urljoin(self.base_url, pic)

        def _meta(label: str) -> str:
            m = re.search(
                rf"{label}[：:]\s*</span>(.*?)(?:</p>|</li>|<span)",
                dhtml,
                re.S,
            )
            return clean_html_text(m.group(1), max_chars=120) if m else ""

        actor = _meta("主演")
        director = _meta("导演")
        area = _meta("地区")
        year_m = re.search(r"年份[：:]\s*</span>\s*[^0-9]*((?:19|20)\d{2})", dhtml, re.S)
        year = year_m.group(1) if year_m else ""
        intro = extract_meta_description(dhtml)

        # Extract episode links grouped by sid (play source index)
        ep_lists = re.findall(
            r'<ul[^>]*myui-content__list[^>]*>(.*?)</ul>',
            dhtml,
            re.S | re.I,
        )
        raw_eps: List[Tuple[str, str]] = []
        seen_paths: set[str] = set()
        for ul in ep_lists[:1]:  # primary line first
            for em in re.finditer(
                r'<a[^>]*href=["\'](/vodplay/\d+-\d+-\d+\.html)["\'][^>]*>(.*?)</a>',
                ul,
                re.S | re.I,
            ):
                ep_path = em.group(1)
                ep_name = clean_html_text(em.group(2)) or f"第{len(raw_eps) + 1}集"
                if ep_path not in seen_paths:
                    seen_paths.add(ep_path)
                    raw_eps.append((ep_name, ep_path))
        if not raw_eps:
            for em in re.finditer(
                r'<a[^>]*href=["\'](/vodplay/' + vid + r'-\d+-\d+\.html)["\'][^>]*>(.*?)</a>',
                dhtml,
                re.S | re.I,
            ):
                ep_path = em.group(1)
                ep_name = clean_html_text(em.group(2)) or f"第{len(raw_eps) + 1}集"
                if ep_path not in seen_paths:
                    seen_paths.add(ep_path)
                    raw_eps.append((ep_name, ep_path))

        selected_eps = raw_eps[: max(1, max_episodes)]
        line_name = "独播库"
        resolved_eps: List[VodEpisode] = []

        if selected_eps:
            with concurrent.futures.ThreadPoolExecutor(
                max_workers=min(6, len(selected_eps))
            ) as pool:
                futs = [
                    (ep_name, pool.submit(self._resolve_play_url, ep_path, detail_url))
                    for ep_name, ep_path in selected_eps
                ]
                for ep_name, fut in futs:
                    res = fut.result()
                    if res:
                        ln, stream_url = res
                        if ln:
                            line_name = f"独播库-{ln}" if ln != "duboku" else "独播库"
                        resolved_eps.append(VodEpisode(name=ep_name, url=stream_url))

        remarks = f"共{len(raw_eps)}集" if len(raw_eps) > 1 else ("正片" if raw_eps else "")
        summary = VodSummary(
            vod_id=vid,
            vod_name=title,
            type_id=2 if len(raw_eps) > 1 else 1,
            vod_pic=pic,
            vod_year=year,
            vod_area=area,
            vod_remarks=remarks,
            vod_actor=actor,
            vod_director=director,
            vod_content=intro,
        )
        lines = [VodPlayLine(line_name=line_name, episodes=resolved_eps)] if resolved_eps else []
        return VodDetail(summary=summary, lines=lines)
