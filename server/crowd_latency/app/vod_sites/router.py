"""FastAPI MacCMS-v10-compatible gateway for web-adapted VOD websites.

Routes:
  GET /v1/vod/sites                List all registered web-adapted VOD sites
  GET /v1/vod/site/{slug}          MacCMS v10 JSON adapter (ac=list / ac=detail)
  GET /v1/vod/site/{slug}/         Trailing-slash alias (no 307 redirect for probe_vod_round.py)
"""

from __future__ import annotations

from typing import Any, Dict, List, Optional

from fastapi import APIRouter, Query
from fastapi.responses import JSONResponse

from . import SITES, get_site
from .base import (
    VodDetail,
    to_maccms_detail_response,
    to_maccms_list_response,
)

router = APIRouter()


@router.get("/v1/vod/sites")
def list_vod_sites() -> Dict[str, Any]:
    return {
        "count": len(SITES),
        "sites": [
            {
                "slug": s.site_slug,
                "id": s.source_id,
                "name": s.site_name,
                "base_url": s.base_url,
                "type_map": s.type_map,
                "categories": s.categories,
                "endpoint": f"/v1/vod/site/{s.site_slug}/",
            }
            for s in SITES.values()
        ],
    }


def _handle_site_request(
    slug: str,
    ac: str,
    t: Optional[int],
    pg: int,
    wd: Optional[str],
    ids: Optional[str],
) -> JSONResponse:
    site = get_site(slug)
    if site is None:
        return JSONResponse({"code": 0, "msg": f"unknown vod site: {slug}", "list": []}, status_code=404)

    action = (ac or "list").strip().lower()
    page_num = max(1, pg)

    try:
        # 1) Exact item detail lookup: ?ac=detail&ids=id1,id2
        if ids and ids.strip():
            id_list = [x.strip() for x in ids.split(",") if x.strip()][:8]
            details: List[VodDetail] = []
            for vid in id_list:
                det = site.detail(vid, max_episodes=16)
                if det is not None:
                    details.append(det)
            return JSONResponse(
                to_maccms_detail_response(details, site, page=1, pagecount=1, total=len(details))
            )

        # 2) Keyword search: ?ac=list|detail&wd=keyword
        if wd and wd.strip():
            res = site.search(wd.strip(), page=page_num)
            if action == "list":
                return JSONResponse(to_maccms_list_response(res, site))
            details = site.resolve_many(res.items, resolve_limit=3, max_episodes=6, workers=3)
            head = details[:3]
            head.sort(key=lambda d: 0 if d.lines else 1)
            details = head + details[3:]
            return JSONResponse(
                to_maccms_detail_response(
                    details, site, page=res.page, pagecount=res.pagecount, total=res.total
                )
            )

        # 3) Category browse: ?ac=list|detail&t=1&pg=1
        type_id = t if (t is not None and t > 0) else int(site.categories[0]["type_id"])
        res = site.list_by_type(type_id, page=page_num)
        if action == "list":
            return JSONResponse(to_maccms_list_response(res, site))
        # For ac=detail browse (home rows + probe_vod_round.py): resolve top 2 items fast
        details = site.resolve_many(res.items, resolve_limit=2, max_episodes=2, workers=2)
        # Keep playable items first so unreleased placeholders never sit at index 0
        head = details[:2]
        head.sort(key=lambda d: 0 if d.lines else 1)
        details = head + details[2:]
        return JSONResponse(
            to_maccms_detail_response(
                details, site, page=res.page, pagecount=res.pagecount, total=res.total
            )
        )
    except Exception as exc:  # noqa: BLE001
        return JSONResponse(
            {"code": 0, "msg": f"upstream error: {type(exc).__name__}: {exc}", "list": []},
            status_code=502,
        )


@router.get("/v1/vod/site/{slug}")
def vod_site_no_slash(
    slug: str,
    ac: str = Query(default="list"),
    t: Optional[int] = Query(default=None),
    pg: int = Query(default=1),
    wd: Optional[str] = Query(default=None),
    ids: Optional[str] = Query(default=None),
) -> JSONResponse:
    return _handle_site_request(slug, ac, t, pg, wd, ids)


@router.get("/v1/vod/site/{slug}/")
def vod_site_with_slash(
    slug: str,
    ac: str = Query(default="list"),
    t: Optional[int] = Query(default=None),
    pg: int = Query(default=1),
    wd: Optional[str] = Query(default=None),
    ids: Optional[str] = Query(default=None),
) -> JSONResponse:
    return _handle_site_request(slug, ac, t, pg, wd, ids)
