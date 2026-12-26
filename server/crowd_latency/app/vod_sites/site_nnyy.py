"""努努影院 (https://nnyy.in) 网站解析器 -> 标准 MacCMS v10 源 (src-nnyy).

页面结构（实测 2026-12-26）：
  - 分类页：/dianying/?page={pg}、/dianshiju/?page={pg}、/zongyi/?page={pg}、/dongman/?page={pg}
  - 搜索页：/so?q={keyword}（与分类页共享同一套 lists-content 卡片结构）
  - 详情页：/{cat}/{num}.html（#eps-ul 提取全部 ep_slug 列表）
  - 播放接口：GET /_gp/{num}/{ep_slug} 返回纯 JSON `{"video_plays": [{"play_data": "https://...m3u8", "src_site": "..."}]}`
"""

from __future__ import annotations

import concurrent.futures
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
    fetch_json,
    fetch_text,
)

_CAT_SLUGS: Dict[int, str] = {
    1: "dianying",
    2: "dianshiju",
    3: "zongyi",
    4: "dongman",
}
_SLUG_TO_TID: Dict[str, int] = {v: k for k, v in _CAT_SLUGS.items()}
_SLUG_TO_TID["jilupian"] = 1


class NnyySite(WebVodSite):
    site_slug = "nnyy"
    source_id = "src-nnyy"
    site_name = "努努影院"
    base_url = "https://nnyy.in"
    has_ad = False
    categories = [
        {"type_id": 1, "type_name": "电影"},
        {"type_id": 2, "type_name": "电视剧"},
        {"type_id": 3, "type_name": "综艺"},
        {"type_id": 4, "type_name": "动漫"},
        {"type_id": 6, "type_name": "短剧"},
    ]
    type_map = {"movie": 1, "tv": 2, "anime": 4, "shortdrama": 6}

    def _parse_cards(self, page_html: str) -> List[VodSummary]:
        items: List[VodSummary] = []
        seen: set[str] = set()
        # Match each <li> inside lists-content
        for li_m in re.finditer(r"<li>(.*?)</li>", page_html, re.S | re.I):
            block = li_m.group(1)
            link_m = re.search(
                r'href=["\']/(dianying|dianshiju|zongyi|dongman|jilupian)/(\d+)\.html["\']',
                block,
                re.I,
            )
            if not link_m:
                continue
            cat_slug = link_m.group(1).lower()
            num_id = link_m.group(2)
            vid = f"{cat_slug}_{num_id}"
            if vid in seen:
                continue

            alt_m = re.search(r'alt=["\']([^"\']+)["\']', block)
            h2_m = re.search(r"<h2[^>]*>.*?<a[^>]*>(.*?)</a>", block, re.S | re.I)
            title = clean_html_text(h2_m.group(1)) if h2_m else (
                clean_html_text(alt_m.group(1)) if alt_m else ""
            )
            if not title:
                continue

            img_m = re.search(
                r'(?:data-src|src)=["\'](/nnimg[^"\']+|https?://[^"\']+)["\']',
                block,
                re.I,
            )
            pic = img_m.group(1).strip() if img_m else ""
            if pic.startswith("/"):
                pic = urllib.parse.urljoin(self.base_url, pic)

            note_m = re.search(r'class=["\']note["\'][^>]*>.*?<span[^>]*>(.*?)</span>', block, re.S | re.I)
            remarks = clean_html_text(note_m.group(1)) if note_m else ""

            year = ""
            area = ""
            ct_m = re.search(r'class=["\']countrie["\'][^>]*>(.*?)</div>', block, re.S | re.I)
            if ct_m:
                spans = [clean_html_text(s) for s in re.findall(r"<span[^>]*>(.*?)</span>", ct_m.group(1), re.S)]
                for sp in spans:
                    if re.fullmatch(r"(?:19|20)\d{2}", sp) and not year:
                        year = sp
                    elif sp and not area:
                        area = sp

            tid = _SLUG_TO_TID.get(cat_slug, 1)
            seen.add(vid)
            items.append(
                VodSummary(
                    vod_id=vid,
                    vod_name=title,
                    type_id=tid,
                    type_name=self.category_name(tid),
                    vod_pic=pic,
                    vod_year=year,
                    vod_area=area,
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
        tid = type_id if type_id in _CAT_SLUGS else 1
        slug = _CAT_SLUGS[tid]
        pg = max(1, page)
        url = (
            f"{self.base_url}/{slug}/"
            if pg == 1
            else f"{self.base_url}/{slug}/?page={pg}"
        )
        html = fetch_text(url, referer=self.base_url + "/", timeout=10.0, cache_ttl=300.0)
        items = self._parse_cards(html)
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
        url = f"{self.base_url}/so?q={urllib.parse.quote(kw)}"
        html = fetch_text(url, referer=self.base_url + "/", timeout=10.0, cache_ttl=180.0)
        items = self._parse_cards(html)
        return VodPage(
            items=items[:20],
            page=max(1, page),
            pagecount=1,
            total=len(items),
        )

    def _fetch_ep_plays(self, num_id: str, ep_slug: str, detail_url: str) -> List[Tuple[str, str]]:
        gp_url = f"{self.base_url}/_gp/{num_id}/{urllib.parse.quote(ep_slug)}"
        try:
            data = fetch_json(gp_url, referer=detail_url, timeout=8.0, cache_ttl=600.0)
        except Exception:  # noqa: BLE001
            return []
        plays = data.get("video_plays") if isinstance(data, dict) else (data if isinstance(data, list) else [])
        out: List[Tuple[str, str]] = []
        for entry in plays or []:
            if not isinstance(entry, dict):
                continue
            raw_u = urllib.parse.unquote(str(entry.get("play_data") or "").strip())
            if not raw_u.startswith("http"):
                continue
            src = str(entry.get("src_site") or "nnyy").strip() or "nnyy"
            out.append((src, raw_u))
        return out

    def detail(self, vod_id: str, max_episodes: int = 12) -> Optional[VodDetail]:
        raw_id = str(vod_id or "").strip()
        if "_" in raw_id:
            cat_slug, num_id = raw_id.split("_", 1)
        else:
            cat_slug, num_id = "dianying", raw_id
        if cat_slug not in ("dianying", "dianshiju", "zongyi", "dongman", "jilupian"):
            cat_slug = "dianying"
        num_id = re.sub(r"[^0-9]", "", num_id)
        if not num_id:
            return None

        detail_url = f"{self.base_url}/{cat_slug}/{num_id}.html"
        dhtml = fetch_text(detail_url, referer=self.base_url + "/", timeout=10.0, cache_ttl=600.0)

        h1_m = re.search(r"<h1[^>]*>(.*?)</h1>", dhtml, re.S | re.I)
        title = clean_html_text(h1_m.group(1)) if h1_m else ""
        if not title:
            t_m = re.search(r"<title[^>]*>(.*?)</title>", dhtml, re.S | re.I)
            title = clean_html_text(t_m.group(1)) if t_m else ""
            title = re.sub(r"[-_—|].*$", "", title).strip()
        if not title:
            return None

        img_m = re.search(r'(?:data-src|src)=["\'](/nnimg[^"\']+)["\']', dhtml, re.I)
        pic = urllib.parse.urljoin(self.base_url, img_m.group(1)) if img_m else ""
        intro = extract_meta_description(dhtml)
        year_m = re.search(r"年份[：:]\s*[^0-9]*((?:19|20)\d{2})", dhtml)
        year = year_m.group(1) if year_m else ""

        ep_ul_m = re.search(r'id=["\']eps-ul["\'][^>]*>(.*?)</ul>', dhtml, re.S | re.I)
        raw_eps: List[Tuple[str, str]] = []
        seen_slugs: set[str] = set()
        if ep_ul_m:
            for em in re.finditer(
                r'ep_slug=["\']([^"\']+)["\'][^>]*>.*?<a[^>]*>(.*?)</a>',
                ep_ul_m.group(1),
                re.S | re.I,
            ):
                slug = em.group(1).strip()
                ep_name = clean_html_text(em.group(2)) or slug
                if slug and slug not in seen_slugs:
                    seen_slugs.add(slug)
                    raw_eps.append((ep_name, slug))
        if not raw_eps:
            for slug in re.findall(r'ep_slug=["\']([^"\']+)["\']', dhtml):
                if slug and slug not in seen_slugs:
                    seen_slugs.add(slug)
                    raw_eps.append((slug, slug))

        chosen = raw_eps[: max(1, max_episodes)]
        # Group returned lines by src_site, preserving episode order
        line_map: Dict[str, List[VodEpisode]] = {}
        line_order: List[str] = []

        if chosen:
            with concurrent.futures.ThreadPoolExecutor(
                max_workers=min(6, len(chosen))
            ) as pool:
                futs = [
                    (ep_name, pool.submit(self._fetch_ep_plays, num_id, ep_slug, detail_url))
                    for ep_name, ep_slug in chosen
                ]
                for ep_name, fut in futs:
                    plays = fut.result()
                    seen_src_for_ep: set[str] = set()
                    for src, stream_url in plays:
                        if src in seen_src_for_ep:
                            continue
                        seen_src_for_ep.add(src)
                        if src not in line_map:
                            line_map[src] = []
                            line_order.append(src)
                        line_map[src].append(VodEpisode(name=ep_name, url=stream_url))

        lines = [
            VodPlayLine(line_name=f"努努-{src}", episodes=line_map[src])
            for src in line_order[:4]
            if line_map[src]
        ]

        tid = _SLUG_TO_TID.get(cat_slug, 1)
        summary = VodSummary(
            vod_id=f"{cat_slug}_{num_id}",
            vod_name=title,
            type_id=tid,
            type_name=self.category_name(tid),
            vod_pic=pic,
            vod_year=year,
            vod_remarks=f"共{len(raw_eps)}集" if len(raw_eps) > 1 else ("HD" if lines else ""),
            vod_content=intro,
        )
        return VodDetail(summary=summary, lines=lines)
