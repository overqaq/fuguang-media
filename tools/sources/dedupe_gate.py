#!/usr/bin/env python3
"""推送前验收去重闸门（2026-12-22 老板拍板：「必须验收去重，确保不要乱推到频道」）。

收源链自己产出的清单，推之前必须过这里。闸门只管**下发体**（要推到 VPS 的那份），
不改收源/探线本身：探线判活是 prefilter 的事，这里管「同一频道不许出现两次、
空频道/坏线不许进下发清单」。

三种模式：

  live-m3u        内置直播清单（app/src/main/assets/iptv/*.m3u）→ 去重后另存
  vod-doc         点播下发体（vod_sources.json）→ 去重后另存
  live-json-audit 推完之后回读 VPS 的 /v1/sources，确认线上那份没有重复

去重键（可配 `tools/sources/dedupe_rules.json`）：
  * 同名 —— 归一化口径直接复用 tools/prefilter/prefilter_iptv.normalize_channel，
    它就是端上 Kotlin ChannelNormalizer.normalize() 的镜像，所以「闸门认为的同一台」
    = 「app 认为的同一台」，不会出现「本地判重通过、端上还是两行」。
  * 同流地址 —— 同一个 url 挂在两个台名下（跨源/跨分组重复最常见形态）。
  * 同台标 —— tvg-id 相同（台标即频道身份）。
同名/同台标/同流地址一律**合并**成一个频道（线合并、按 x-rank 排序、超出上限截断），
而不是简单丢掉后面那条：合并既满足「不重复」，又不把唯一活线扔掉。

用法:
  python3 tools/sources/dedupe_gate.py --mode live-m3u \
      --in app/src/main/assets/iptv/cn_prefiltered.m3u --out /tmp/cn.m3u \
      --report /tmp/live_gate.json
  python3 tools/sources/dedupe_gate.py --mode live-json-audit --in /tmp/live.json
退出码 0 = 放行；非 0 = 闸门拦下（重复没清干净 / 频道数越界）。
"""
from __future__ import annotations

import argparse
import json
import os
import re
import sys
import unicodedata
from dataclasses import dataclass, field
from typing import Any, Dict, Iterable, List, Optional, Tuple
from urllib.parse import urlsplit

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DEFAULT_RULES = os.path.join(os.path.dirname(os.path.abspath(__file__)), "dedupe_rules.json")
# 归一化口径与端上 ChannelNormalizer 一致，别在这里另起一套。
PREFILTER_DIR = os.path.join(REPO_ROOT, "tools", "prefilter")

DEFAULT_RULES_DICT: Dict[str, Any] = {
    "live": {
        "dedupe_by": ["tvg_id", "name", "url"],
        "drop_url_regex": [],
        "max_urls_per_channel": 5,  # rules 缺键时的兜底，必须跟 dedupe_rules.json / content_rules.json 同值（雷742）
        "drop_empty_channels": True,
        "min_channels": 1,
        "max_channels": 460,
        "audit": {
            "fail_on_duplicates": True,
            "fail_on_dead_urls": False,
            "fail_on_no_alive": False,
            "fail_on_intra_channel_duplicates": False,
        },
    },
    "vod": {
        "dedupe_by": ["id", "api_base", "name"],
        "merge_same_name_urls": True,
        "max_urls_per_source": 5,
        "dedupe_home_sections_by": ["id"],
        "drop_dead_sources": False,
        "min_sources": 1,
    },
    "music": {
        "dedupe_by": ["id", "name"],
        "merge_same_name_urls": True,
        "max_urls_per_source": 5,
        "dedupe_charts_by": ["id"],
        "drop_dead_sources": False,
        "min_sources": 1,
        "min_scripts": 0,
    },
    "manga": {
        "dedupe_by": ["id", "api_base", "name"],
        "merge_same_name_urls": True,
        "max_urls_per_source": 5,
        "drop_dead_sources": False,
        "min_sources": 1,
    },
}


# --------------------------------------------------------------------- rules

def load_rules(path: Optional[str] = None) -> Dict[str, Any]:
    """配置文件浅合并到内置默认上：少写一项不会把规则整体清空。"""
    rules = json.loads(json.dumps(DEFAULT_RULES_DICT))
    src = path or DEFAULT_RULES
    if os.path.isfile(src):
        with open(src, encoding="utf-8") as fh:
            loaded = json.load(fh)
        for section, body in (loaded or {}).items():
            if isinstance(body, dict) and isinstance(rules.get(section), dict):
                rules[section].update(body)
            else:
                rules[section] = body
    return rules


_norm_cache: Dict[str, str] = {}
_norm_fn = None


def _load_normalizer():
    global _norm_fn
    if _norm_fn is None:
        if PREFILTER_DIR not in sys.path:
            sys.path.insert(0, PREFILTER_DIR)
        import prefilter_iptv  # noqa: PLC0415  (镜像端上 ChannelNormalizer)

        _norm_fn = prefilter_iptv.normalize_channel
    return _norm_fn


def normalize_name(name: str) -> str:
    key = name or ""
    if key not in _norm_cache:
        try:
            _norm_cache[key] = _load_normalizer()(key)
        except Exception:
            # 归一化模块导入不了也不能让闸门炸：退回最保守的 NFKC+小写。
            s = unicodedata.normalize("NFKC", key).lower()
            _norm_cache[key] = re.sub(r"[\s\-_./·、,，:：;；'\"“”‘’]+", "", s)
    return _norm_cache[key]


def normalize_url(url: str) -> str:
    """同一个流的写法差异（大小写、默认端口、尾斜杠、多余 slash）压平后再比。"""
    raw = (url or "").strip()
    if not raw:
        return ""
    try:
        parts = urlsplit(raw)
    except ValueError:
        return raw.lower()
    scheme = (parts.scheme or "").lower()
    host = (parts.hostname or "").lower()
    port = parts.port
    if (scheme == "http" and port == 80) or (scheme == "https" and port == 443):
        port = None
    netloc = host + (f":{port}" if port else "")
    path = parts.path.rstrip("/")
    query = (parts.query or "").lower()
    return f"{scheme}://{netloc}{path}" + (f"?{query}" if query else "")


# ---------------------------------------------------------------- live m3u

@dataclass
class LiveEntry:
    """一条 #EXTINF + 紧跟的 url。"""

    name: str
    group: str
    tvg_id: str
    urls: List[str] = field(default_factory=list)
    attrs_by_url: Dict[str, Dict[str, str]] = field(default_factory=dict)
    order: int = 0

    @property
    def norm_name(self) -> str:
        return normalize_name(self.name)

    def rank_of(self, url: str) -> int:
        try:
            return int(self.attrs_by_url.get(url, {}).get("x-rank", "99"))
        except ValueError:
            return 99

    def state_of(self, url: str) -> str:
        return (self.attrs_by_url.get(url, {}) or {}).get("x-state", "").lower()


ATTR_RE = re.compile(r'([\w-]+)="([^"]*)"')


def parse_m3u(text: str) -> Tuple[List[str], List[LiveEntry]]:
    """返回 (头部注释行, 条目列表)。

    一条 EXTINF = 一个条目，**不在解析阶段合并**：合并全部交给 dedupe_live，
    这样报告里的「去重前/后」是真实对比（554 条 EXTINF → 290 个频道），
    而不是「解析时已经悄悄合完了、闸门报个 0 改动」。
    """
    header: List[str] = []
    entries: List[LiveEntry] = []
    pending: Optional[Dict[str, str]] = None
    pending_title = ""
    order = 0
    for raw_line in text.splitlines():
        line = raw_line.strip()
        if not line:
            continue
        if line.startswith("#EXTINF"):
            comma = line.find(",")
            attrs = dict(ATTR_RE.findall(line))
            pending = attrs
            pending_title = (line[comma + 1:].strip() if comma >= 0 else "") or attrs.get("tvg-name", "")
            continue
        if line.startswith("#"):
            # 头部注释**全留**：以前只留第一条（`not header` 一旦有就不再收），
            # 把 prefilter 写的 `# generated_at=<UTC> channels=N` 弄丢了，
            # checks/check_iptv_pool.py 就是读这行校频道数的。
            if not entries:
                header.append(raw_line.rstrip())
            continue
        if pending is None:
            continue
        group = pending.get("group-title", "")
        name = pending_title or pending.get("tvg-name", "")
        tvg_id = (pending.get("tvg-id") or "").strip()
        entry = LiveEntry(name=name, group=group, tvg_id=tvg_id, order=order)
        order += 1
        entry.urls.append(line)
        entry.attrs_by_url[line] = dict(pending)
        entries.append(entry)
        pending = None
        pending_title = ""
    return header, entries


def _url_sort_key(entry: LiveEntry, url: str) -> Tuple[int, int]:
    alive_rank = 0 if entry.state_of(url) in ("", "alive", "ok") else 1
    return (alive_rank, entry.rank_of(url))


def merge_into(keep: LiveEntry, other: LiveEntry) -> None:
    for url in other.urls:
        if url not in keep.urls:
            keep.urls.append(url)
            keep.attrs_by_url[url] = other.attrs_by_url.get(url, {})
    if not keep.tvg_id and other.tvg_id:
        keep.tvg_id = other.tvg_id


class _Union:
    def __init__(self, n: int) -> None:
        self.parent = list(range(n))

    def find(self, i: int) -> int:
        while self.parent[i] != i:
            self.parent[i] = self.parent[self.parent[i]]
            i = self.parent[i]
        return i

    def union(self, a: int, b: int) -> None:
        ra, rb = self.find(a), self.find(b)
        if ra != rb:
            self.parent[max(ra, rb)] = min(ra, rb)


def dedupe_live(entries: List[LiveEntry], rules: Dict[str, Any]) -> Tuple[List[LiveEntry], Dict[str, Any]]:
    """去重主逻辑：坏线 → 合并（台标/同名/同流）→ 空频道 → 线数上限 → 越界。"""
    report: Dict[str, Any] = {
        "mode": "live",
        "extinf_in": len(entries),
        "channels_in": len(entries),
        "urls_in": sum(len(e.urls) for e in entries),
        "rules": rules.get("dedupe_by", []),
        "merges": [],
        "dropped_urls": [],
    }
    work: List[Optional[LiveEntry]] = list(entries)

    # 1) 坏线（正则可配：死线特征、本地地址、明显不是流的 url）
    drop_res = [re.compile(p) for p in rules.get("drop_url_regex", [])]
    if drop_res:
        for entry in work:
            if entry is None:
                continue
            for url in list(entry.urls):
                if any(r.search(url) for r in drop_res):
                    entry.urls.remove(url)
                    entry.attrs_by_url.pop(url, None)
                    report["dropped_urls"].append({"url": url, "reason": "drop_url_regex", "name": entry.name})

    # 2) 合并同一频道：台标 / 同名 / 共用流地址（并查集，一次搞定传递闭包）
    by_key: Dict[Tuple[str, str], int] = {}
    url_owner: Dict[str, int] = {}
    keys_enabled = set(rules.get("dedupe_by", ["tvg_id", "name", "url"]))
    uf = _Union(len(work))
    for idx, entry in enumerate(work):
        if entry is None:
            continue
        if "url" in keys_enabled:
            for url in entry.urls:
                norm = normalize_url(url)
                if norm in url_owner:
                    uf.union(idx, url_owner[norm])
                else:
                    url_owner[norm] = idx
        if "tvg_id" in keys_enabled and entry.tvg_id:
            key = ("id", entry.tvg_id.lower())
            if key in by_key:
                uf.union(idx, by_key[key])
            else:
                by_key[key] = idx
        if "name" in keys_enabled and entry.norm_name:
            key = ("name", entry.norm_name)
            if key in by_key:
                uf.union(idx, by_key[key])
            else:
                by_key[key] = idx

    groups: Dict[int, List[int]] = {}
    for idx, entry in enumerate(work):
        if entry is None:
            continue
        groups.setdefault(uf.find(idx), []).append(idx)

    merged: List[LiveEntry] = []
    for root, members in sorted(groups.items(), key=lambda kv: min(kv[1])):
        keeper_idx = min(members)
        keeper = work[keeper_idx]
        assert keeper is not None
        for other_idx in sorted(members):
            if other_idx == keeper_idx:
                continue
            other = work[other_idx]
            if other is None:
                continue
            report["merges"].append({
                "kept": keeper.name,
                "kept_group": keeper.group,
                "merged": other.name,
                "merged_group": other.group,
                "merged_urls": len(other.urls),
            })
            merge_into(keeper, other)
            work[other_idx] = None
        keeper.urls.sort(key=lambda u: _url_sort_key(keeper, u))
        merged.append(keeper)

    # 3) 每个频道线数上限（活线优先，超出截断）
    cap = int(rules.get("max_urls_per_channel", 0) or 0)
    if cap > 0:
        for entry in merged:
            while len(entry.urls) > cap:
                url = entry.urls.pop()
                entry.attrs_by_url.pop(url, None)
                report["dropped_urls"].append({"url": url, "reason": "max_urls_per_channel", "name": entry.name})

    # 3.5) 同一个频道里一台主机只留一条线（雷787）：这条硬线以前**只在检查端有**
    # （checks/check_iptv_pool.py 要求 distinct hosts），产出端按 tvg_id/name/url 去重
    # 根本不看主机，于是产出端永远产出会被检查端判 FAIL 的清单（实测 cctv4 5 条 4 主机）。
    # 口径归一处：开关写在 dedupe_rules.json，产出端自己执行，检查端只核不猜。
    if rules.get("one_url_per_host_per_channel", False):
        for entry in merged:
            seen_hosts: set = set()
            kept_urls: List[str] = []
            for url in entry.urls:   # 已按活线优先排过序，同主机取第一条（最好的那条）
                host = (urlsplit(url).hostname or "").lower()
                if host and host in seen_hosts:
                    entry.attrs_by_url.pop(url, None)
                    report["dropped_urls"].append({"url": url, "reason": "same_host",
                                                  "name": entry.name})
                    continue
                if host:
                    seen_hosts.add(host)
                kept_urls.append(url)
            entry.urls = kept_urls

    # 4) 空频道（一条线都没有 = 死源/未验证源，不进下发清单）
    if rules.get("drop_empty_channels", True):
        keep_list = []
        for entry in merged:
            if entry.urls:
                keep_list.append(entry)
            else:
                report.setdefault("dropped_channels", []).append(
                    {"name": entry.name, "reason": "no_urls", "group": entry.group}
                )
        merged = keep_list

    report.update({
        "channels_out": len(merged),
        "urls_out": sum(len(e.urls) for e in merged),
        "merged_groups": len(report["merges"]),
        "duplicate_entries_removed": report["extinf_in"] - len(merged),
        "dropped_url_count": len(report["dropped_urls"]),
        "dropped_channel_count": len(report.get("dropped_channels", [])),
    })
    problems = []
    lo, hi = int(rules.get("min_channels", 1)), int(rules.get("max_channels", 10 ** 6))
    if len(merged) < lo:
        problems.append(f"channels_below_min:{len(merged)}<{lo}")
    if len(merged) > hi:
        problems.append(f"channels_above_max:{len(merged)}>{hi}")
    report["problems"] = problems
    report["ok"] = not problems
    return merged, report


def render_m3u(header: List[str], entries: List[LiveEntry], note: str = "") -> str:
    out = list(header)
    if note:
        out.append(f"# {note}")
    for entry in entries:
        for rank, url in enumerate(entry.urls, start=1):
            attrs = entry.attrs_by_url.get(url, {})
            tvg_id = entry.tvg_id or attrs.get("tvg-id", "")
            parts = [f'#EXTINF:-1 tvg-id="{tvg_id}" tvg-name="{entry.name or tvg_id}" group-title="{entry.group}"']
            if attrs.get("x-source"):
                parts[0] += f' x-source="{attrs["x-source"]}"'
            parts[0] += f' x-rank="{rank}",{entry.name or tvg_id}'
            out.append(parts[0])
            out.append(url)
    return "\n".join(out) + "\n"


# -------------------------------------------------------------- VOD 下发体

def _load_vod_identity():
    here = os.path.dirname(os.path.abspath(__file__))
    if here not in sys.path:
        sys.path.insert(0, here)
    import vod_identity  # noqa: PLC0415

    return vod_identity


def _vod_source_is_dead(src: Dict[str, Any]) -> bool:
    """判定一条点播源是否判死：显式 state=dead / alive=False / priority<=0 / 全部 urls 皆死。"""
    state = str(src.get("state") or "").strip().lower()
    if state == "dead":
        return True
    if src.get("alive") is False:
        return True
    urls = src.get("urls")
    if isinstance(urls, list) and urls:
        if all(str(u.get("state") or "").strip().lower() == "dead" for u in urls if isinstance(u, dict)):
            return True
    priority = src.get("priority")
    if priority is not None and int(priority) <= 0:
        return True
    return False


def _extract_vod_urls(src: Dict[str, Any]) -> List[Dict[str, Any]]:
    """从一条点播源抽出统一 urls[] 结构（兼容仅带 api_base/mirrors 的老格式）。"""
    src_state = "dead" if _vod_source_is_dead(src) else str(src.get("state") or "alive").strip().lower() or "alive"
    src_name = str(src.get("name") or src.get("id") or "")
    measured_ms = src.get("measured_ms")
    measured_at = src.get("measured_at")
    raw_entries: List[Dict[str, Any]] = []

    if isinstance(src.get("urls"), list) and src["urls"]:
        for idx, item in enumerate(src["urls"], start=1):
            if isinstance(item, dict) and item.get("url"):
                entry = dict(item)
                entry["url"] = str(entry["url"]).strip()
                entry.setdefault("state", src_state)
                entry.setdefault("rank", idx)
                entry.setdefault("source", src_name)
                if measured_ms is not None and "latencyMs" not in entry:
                    entry["latencyMs"] = measured_ms
                raw_entries.append(entry)
            elif isinstance(item, str) and item.strip():
                raw_entries.append({
                    "url": item.strip(),
                    "rank": idx,
                    "state": src_state,
                    "source": src_name,
                })

    api_base = str(src.get("api_base") or src.get("api") or "").strip()
    if api_base:
        e: Dict[str, Any] = {
            "url": api_base,
            "rank": 1,
            "state": src_state,
            "source": src_name,
        }
        if measured_ms is not None:
            e["latencyMs"] = measured_ms
        if measured_at:
            e["evidence"] = {
                "at": int(measured_at),
                "stage": "ok" if src_state == "alive" else "dead",
            }
        raw_entries.insert(0, e)

    for idx, mirror in enumerate(src.get("mirrors") or [], start=2):
        m = str(mirror or "").strip()
        if m:
            raw_entries.append({
                "url": m,
                "rank": idx,
                "state": src_state,
                "source": src_name,
            })

    # 按归一化 URL 去重：活优先、低延迟优先、带 evidence 优先
    by_norm: Dict[str, Dict[str, Any]] = {}
    for entry in raw_entries:
        u = str(entry.get("url") or "").strip()
        if not u:
            continue
        norm = normalize_url(u)
        prev = by_norm.get(norm)
        if prev is None:
            by_norm[norm] = entry
        else:
            if _vod_url_sort_key(entry) < _vod_url_sort_key(prev):
                by_norm[norm] = entry
    return list(by_norm.values())


def _vod_url_sort_key(entry: Dict[str, Any]) -> Tuple[int, int, int, int]:
    state = str(entry.get("state") or "alive").strip().lower()
    state_ord = {"alive": 0, "ok": 0, "": 0, "degraded": 1, "frozen": 2, "dead": 3}.get(state, 1)
    lat = entry.get("latencyMs")
    lat_val = int(lat) if isinstance(lat, (int, float)) and lat > 0 else 10 ** 9
    try:
        rank_val = int(entry.get("rank") or 99)
    except (TypeError, ValueError):
        rank_val = 99
    has_evidence = 0 if entry.get("evidence") else 1
    return (state_ord, lat_val, rank_val, has_evidence)


def _vod_keeper_sort_key(idx: int, src: Dict[str, Any]) -> Tuple[int, int, int, int]:
    dead_ord = 1 if _vod_source_is_dead(src) else 0
    prio = int(src.get("priority") or 0)
    ms = src.get("measured_ms")
    ms_val = int(ms) if isinstance(ms, (int, float)) and ms > 0 else 10 ** 9
    return (dead_ord, -prio, ms_val, idx)


def dedupe_vod(doc: Dict[str, Any], rules: Dict[str, Any]) -> Tuple[Dict[str, Any], Dict[str, Any]]:
    """点播去重与多站合并闸门：
    1. 稳定 ID 归一化（不绑 URL/域名）；
    2. 同名/同 id/同 api_base 站点通过并查集合并 urls[]（不新建重复条目）；
    3. 按配置剔除死站（drop_dead_sources）；
    4. 自愈 home.sections 悬空引用（合并重映射 + 死站改绑同品类最高优活站）并去重。
    """
    vi = _load_vod_identity()
    vod = doc.get("vod") or (doc.get("categories") or {}).get("vod") or {}
    sources = list(vod.get("sources") or [])
    keys_enabled = [k for k in rules.get("dedupe_by", ["id", "api_base", "name"]) if k]
    merge_urls = bool(rules.get("merge_same_name_urls", True))
    max_urls = int(rules.get("max_urls_per_source", 5) or 5)
    drop_dead = bool(rules.get("drop_dead_sources", False))

    report: Dict[str, Any] = {
        "mode": "vod",
        "sources_in": len(sources),
        "rules": keys_enabled,
        "merge_same_name_urls": merge_urls,
        "drop_dead_sources": drop_dead,
        "merges": [],
        "dropped_sources": [],
        "dropped_dead_sources": [],
        "repaired_home_sections": [],
    }

    # 1) 并查集归组（同 id / 同归一化站名 / 共用任一接口 URL）
    uf = _Union(len(sources))
    by_key: Dict[Tuple[str, str], int] = {}
    extracted_urls: List[List[Dict[str, Any]]] = []
    orig_ids: List[str] = []

    for idx, src in enumerate(sources):
        orig_id = str(src.get("id") or "").strip()
        orig_ids.append(orig_id)
        stable_id = vi.stable_vod_source_id(str(src.get("name") or orig_id), orig_id)
        urls = _extract_vod_urls(src)
        extracted_urls.append(urls)

        if "id" in keys_enabled and stable_id:
            k = ("id", stable_id.lower())
            if k in by_key:
                uf.union(idx, by_key[k])
            else:
                by_key[k] = idx
        if "name" in keys_enabled:
            norm_name = vi.normalize_vod_source_name(str(src.get("name") or ""))
            if norm_name:
                k = ("name", norm_name)
                if k in by_key:
                    uf.union(idx, by_key[k])
                else:
                    by_key[k] = idx
        if "api_base" in keys_enabled:
            for u in urls:
                nu = normalize_url(str(u.get("url") or ""))
                if not nu:
                    continue
                k = ("api_base", nu)
                if k in by_key:
                    uf.union(idx, by_key[k])
                else:
                    by_key[k] = idx

    groups: Dict[int, List[int]] = {}
    for idx in range(len(sources)):
        groups.setdefault(uf.find(idx), []).append(idx)

    # 2) 组内合并：保最优主条目，同名多站合并 urls[]/mirrors[]，不新建条目
    kept: List[Dict[str, Any]] = []
    id_remap: Dict[str, str] = {}

    for _root, members in sorted(groups.items(), key=lambda kv: min(kv[1])):
        members_sorted = sorted(members, key=lambda i: _vod_keeper_sort_key(i, sources[i]))
        keeper_idx = members_sorted[0]
        keeper = json.loads(json.dumps(sources[keeper_idx]))
        keeper_orig_id = orig_ids[keeper_idx]
        keeper_stable_id = vi.stable_vod_source_id(
            str(keeper.get("name") or keeper_orig_id), keeper_orig_id
        )
        keeper["id"] = keeper_stable_id
        if keeper_orig_id:
            id_remap[keeper_orig_id] = keeper_stable_id

        url_by_norm: Dict[str, Dict[str, Any]] = {}
        for u in extracted_urls[keeper_idx]:
            nu = normalize_url(str(u.get("url") or ""))
            if nu and (nu not in url_by_norm or _vod_url_sort_key(u) < _vod_url_sort_key(url_by_norm[nu])):
                url_by_norm[nu] = dict(u)

        for other_idx in members_sorted[1:]:
            other = sources[other_idx]
            other_id = orig_ids[other_idx]
            if other_id:
                id_remap[other_id] = keeper_stable_id
            added_urls = 0
            if merge_urls:
                for u in extracted_urls[other_idx]:
                    nu = normalize_url(str(u.get("url") or ""))
                    if not nu:
                        continue
                    if nu not in url_by_norm:
                        url_by_norm[nu] = dict(u)
                        added_urls += 1
                    elif _vod_url_sort_key(u) < _vod_url_sort_key(url_by_norm[nu]):
                        url_by_norm[nu] = dict(u)
                # 保守补齐 type_map 与 shortdrama_types 缺项
                if isinstance(other.get("type_map"), dict):
                    km = keeper.setdefault("type_map", {})
                    for tk, tv in other["type_map"].items():
                        if tk not in km and tv:
                            km[tk] = tv
                if isinstance(other.get("shortdrama_types"), list) and not keeper.get("shortdrama_types"):
                    keeper["shortdrama_types"] = list(other["shortdrama_types"])
            report["merges"].append({
                "kept_id": keeper_stable_id,
                "kept_name": keeper.get("name"),
                "merged_id": other_id or other.get("id"),
                "merged_name": other.get("name"),
                "added_urls": added_urls,
            })
            report["dropped_sources"].append({
                "id": other_id or other.get("id"),
                "name": other.get("name"),
                "reason": f"merged_into:{keeper_stable_id}",
            })

        merged_urls = sorted(url_by_norm.values(), key=_vod_url_sort_key)
        if drop_dead:
            alive_only = [
                u for u in merged_urls
                if str(u.get("state") or "alive").strip().lower() != "dead"
            ]
            if alive_only:
                merged_urls = alive_only
        if max_urls > 0:
            merged_urls = merged_urls[:max_urls]
        for rank_i, u in enumerate(merged_urls, start=1):
            u["rank"] = rank_i

        if merged_urls:
            keeper["urls"] = merged_urls
            keeper["api_base"] = merged_urls[0]["url"]
            keeper["mirrors"] = [u["url"] for u in merged_urls[1:]]
            any_alive = any(
                str(u.get("state") or "alive").strip().lower() != "dead"
                for u in merged_urls
            )
            keeper["state"] = "alive" if any_alive else "dead"
            if any_alive and merged_urls[0].get("latencyMs") is not None:
                keeper["measured_ms"] = merged_urls[0]["latencyMs"]
        kept.append(keeper)

    # 3) 死站剔除（drop_dead_sources=True）
    if drop_dead:
        alive_kept: List[Dict[str, Any]] = []
        for s in kept:
            if _vod_source_is_dead(s):
                item = {
                    "id": s.get("id"),
                    "name": s.get("name"),
                    "api_base": s.get("api_base"),
                    "reason": "dead",
                }
                report["dropped_dead_sources"].append(item)
                report["dropped_sources"].append(item)
            else:
                alive_kept.append(s)
        kept = alive_kept

    # 按 priority 降序稳定输出
    kept.sort(key=lambda s: (-(int(s.get("priority") or 0)), str(s.get("id") or "")))
    vod["sources"] = kept

    # 4) 首页栏目自愈与去重
    kept_ids = [str(s.get("id") or "") for s in kept]
    kept_set = set(kept_ids)
    kept_by_id = {str(s.get("id") or ""): s for s in kept}
    home_sections = (vod.get("home") or {}).get("sections") or []
    section_keys = rules.get("dedupe_home_sections_by", ["id"])
    report["home_sections_in"] = len(home_sections)

    used_cat_source: Dict[str, set] = {}
    repaired_sections: List[Dict[str, Any]] = []
    for sec in home_sections:
        sec_copy = dict(sec)
        src_ref = str(sec_copy.get("source") or "").strip()
        if src_ref in id_remap and id_remap[src_ref] != src_ref:
            sec_copy["source"] = id_remap[src_ref]
            report["repaired_home_sections"].append({
                "section_id": sec_copy.get("id"),
                "from": src_ref,
                "to": sec_copy["source"],
                "reason": "merged_id_remap",
            })
            src_ref = sec_copy["source"]
        if src_ref and kept_set and src_ref not in kept_set:
            cat = str(sec_copy.get("category") or "").strip()
            candidates = [
                sid for sid in kept_ids
                if not cat or (kept_by_id[sid].get("type_map") or {}).get(cat)
            ] or kept_ids
            unused = [sid for sid in candidates if sid not in used_cat_source.get(cat, set())]
            replacement = (unused or candidates)[0]
            report["repaired_home_sections"].append({
                "section_id": sec_copy.get("id"),
                "from": src_ref,
                "to": replacement,
                "reason": "dead_source_rebind",
            })
            sec_copy["source"] = replacement
            src_ref = replacement
        if src_ref:
            used_cat_source.setdefault(str(sec_copy.get("category") or ""), set()).add(src_ref)
        repaired_sections.append(sec_copy)

    if section_keys:
        seen_sec: set = set()
        kept_sections: List[Dict[str, Any]] = []
        for sec in repaired_sections:
            key = tuple(str(sec.get(k, "")) for k in section_keys)
            if key in seen_sec:
                report.setdefault("dropped_home_sections", []).append(
                    {"id": sec.get("id"), "title": sec.get("title")}
                )
                continue
            seen_sec.add(key)
            kept_sections.append(sec)
        if vod.get("home") is not None:
            vod["home"]["sections"] = kept_sections
    elif vod.get("home") is not None:
        vod["home"]["sections"] = repaired_sections

    report["home_sections_out"] = len((vod.get("home") or {}).get("sections") or [])
    report["merged_groups"] = len(report["merges"])
    report["sources_out"] = len(kept)
    report["ok"] = len(kept) >= int(rules.get("min_sources", 1))
    if not report["ok"]:
        report["problems"] = [f"sources_below_min:{len(kept)}"]
    return doc, report


def _load_media_identity():
    here = os.path.dirname(os.path.abspath(__file__))
    if here not in sys.path:
        sys.path.insert(0, here)
    import media_identity  # noqa: PLC0415

    return media_identity


def _extract_generic_urls(
    src: Dict[str, Any], primary_field: str = "api_base", mirrors_are_hosts: bool = False
) -> List[Dict[str, Any]]:
    """抽取音乐/漫画源的统一 urls[]（兼容仅带 base/api_base + mirrors 的旧结构）。"""
    src_state = "dead" if _vod_source_is_dead(src) else str(src.get("state") or "alive").strip().lower() or "alive"
    src_name = str(src.get("name") or src.get("id") or "")
    measured_ms = src.get("measured_ms")
    measured_at = src.get("measured_at")
    raw_entries: List[Dict[str, Any]] = []

    explicit_norms: set = set()
    if isinstance(src.get("urls"), list) and src["urls"]:
        for idx, item in enumerate(src["urls"], start=1):
            if isinstance(item, dict) and item.get("url"):
                e = dict(item)
                e["url"] = str(e["url"]).strip()
                e.setdefault("state", src_state)
                e.setdefault("rank", idx)
                e.setdefault("source", src_name)
                if measured_ms is not None and "latencyMs" not in e:
                    e["latencyMs"] = measured_ms
                raw_entries.append(e)
                explicit_norms.add(normalize_url(e["url"]))
            elif isinstance(item, str) and item.strip():
                u_str = item.strip()
                raw_entries.append({"url": u_str, "rank": idx, "state": src_state, "source": src_name})
                explicit_norms.add(normalize_url(u_str))

    primary = str(src.get(primary_field) or src.get("api_base") or src.get("base") or "").strip()
    api_path = ""
    if primary:
        parts = urlsplit(primary)
        api_path = parts.path
        if normalize_url(primary) not in explicit_norms:
            e0: Dict[str, Any] = {"url": primary, "rank": 1, "state": src_state, "source": src_name}
            if measured_ms is not None:
                e0["latencyMs"] = measured_ms
            if measured_at:
                e0["evidence"] = {"at": int(measured_at), "stage": "ok" if src_state == "alive" else "dead"}
            raw_entries.insert(0, e0)

    for idx, mirror in enumerate(src.get("mirrors") or [], start=2):
        m = str(mirror or "").strip()
        if not m:
            continue
        if mirrors_are_hosts and "://" not in m:
            m_url = f"https://{m.rstrip('/')}{api_path}"
        else:
            m_url = m
        if normalize_url(m_url) not in explicit_norms:
            raw_entries.append({"url": m_url, "rank": idx, "state": src_state, "source": src_name})

    by_norm: Dict[str, Dict[str, Any]] = {}
    for entry in raw_entries:
        u = str(entry.get("url") or "").strip()
        if not u:
            continue
        nu = normalize_url(u)
        prev = by_norm.get(nu)
        if prev is None or _vod_url_sort_key(entry) < _vod_url_sort_key(prev):
            by_norm[nu] = entry
    return list(by_norm.values())


# ------------------------------------------------------------ 音乐下发体

def dedupe_music(doc: Dict[str, Any], rules: Dict[str, Any]) -> Tuple[Dict[str, Any], Dict[str, Any]]:
    """音乐去重闸门：
    1) L1 sources[] 稳定 ID（src-music-*），同名多站合并 urls[]，剔死站；
    2) charts[] 跟随合并重映射，若指向死站则改绑支持 chart 的最高优活源；
    3) L2 scripts[] 稳定 ID（src-lx-*），同名去重并剔除死脚本/低健康度脚本。
    """
    mi = _load_media_identity()
    music = doc.get("music") or (doc.get("categories") or {}).get("music") or doc
    sources = list(music.get("sources") or [])
    scripts = list(music.get("scripts") or [])
    keys_enabled = [k for k in rules.get("dedupe_by", ["id", "name"]) if k]
    merge_urls = bool(rules.get("merge_same_name_urls", True))
    max_urls = int(rules.get("max_urls_per_source", 5) or 5)
    drop_dead = bool(rules.get("drop_dead_sources", False))

    report: Dict[str, Any] = {
        "mode": "music",
        "sources_in": len(sources),
        "scripts_in": len(scripts),
        "rules": keys_enabled,
        "merge_same_name_urls": merge_urls,
        "drop_dead_sources": drop_dead,
        "merges": [],
        "dropped_sources": [],
        "dropped_dead_sources": [],
        "dropped_scripts": [],
        "repaired_charts": [],
    }

    # 1) L1 sources 并查集去重合并
    uf = _Union(len(sources))
    by_key: Dict[Tuple[str, str], int] = {}
    extracted_urls: List[List[Dict[str, Any]]] = []
    orig_ids: List[str] = []

    for idx, src in enumerate(sources):
        orig_id = str(src.get("id") or "").strip()
        orig_ids.append(orig_id)
        stable_id = mi.stable_music_source_id(str(src.get("name") or orig_id), orig_id)
        urls = _extract_generic_urls(src, primary_field="base")
        extracted_urls.append(urls)
        if "id" in keys_enabled and stable_id:
            k = ("id", stable_id.lower())
            if k in by_key:
                uf.union(idx, by_key[k])
            else:
                by_key[k] = idx
        if "name" in keys_enabled:
            norm_name = mi.normalize_music_source_name(str(src.get("name") or ""))
            if norm_name:
                k = ("name", norm_name)
                if k in by_key:
                    uf.union(idx, by_key[k])
                else:
                    by_key[k] = idx
        if "base" in keys_enabled:
            for u in urls:
                nu = normalize_url(str(u.get("url") or ""))
                if nu:
                    k = ("base", nu)
                    if k in by_key:
                        uf.union(idx, by_key[k])
                    else:
                        by_key[k] = idx

    groups: Dict[int, List[int]] = {}
    for idx in range(len(sources)):
        groups.setdefault(uf.find(idx), []).append(idx)

    kept: List[Dict[str, Any]] = []
    id_remap: Dict[str, str] = {}

    for _root, members in sorted(groups.items(), key=lambda kv: min(kv[1])):
        members_sorted = sorted(members, key=lambda i: _vod_keeper_sort_key(i, sources[i]))
        keeper_idx = members_sorted[0]
        keeper = json.loads(json.dumps(sources[keeper_idx]))
        keeper_orig_id = orig_ids[keeper_idx]
        keeper_stable_id = mi.stable_music_source_id(
            str(keeper.get("name") or keeper_orig_id), keeper_orig_id
        )
        keeper["id"] = keeper_stable_id
        if keeper_orig_id:
            id_remap[keeper_orig_id] = keeper_stable_id

        url_by_norm: Dict[str, Dict[str, Any]] = {}
        for u in extracted_urls[keeper_idx]:
            nu = normalize_url(str(u.get("url") or ""))
            if nu and (nu not in url_by_norm or _vod_url_sort_key(u) < _vod_url_sort_key(url_by_norm[nu])):
                url_by_norm[nu] = dict(u)

        for other_idx in members_sorted[1:]:
            other = sources[other_idx]
            other_id = orig_ids[other_idx]
            if other_id:
                id_remap[other_id] = keeper_stable_id
            added_urls = 0
            if merge_urls:
                for u in extracted_urls[other_idx]:
                    nu = normalize_url(str(u.get("url") or ""))
                    if not nu:
                        continue
                    if nu not in url_by_norm:
                        url_by_norm[nu] = dict(u)
                        added_urls += 1
                    elif _vod_url_sort_key(u) < _vod_url_sort_key(url_by_norm[nu]):
                        url_by_norm[nu] = dict(u)
            report["merges"].append({
                "kept_id": keeper_stable_id,
                "kept_name": keeper.get("name"),
                "merged_id": other_id or other.get("id"),
                "merged_name": other.get("name"),
                "added_urls": added_urls,
            })
            report["dropped_sources"].append({
                "id": other_id or other.get("id"),
                "name": other.get("name"),
                "reason": f"merged_into:{keeper_stable_id}",
            })

        merged_urls = sorted(url_by_norm.values(), key=_vod_url_sort_key)
        if drop_dead:
            alive_only = [u for u in merged_urls if str(u.get("state") or "alive").strip().lower() != "dead"]
            if alive_only:
                merged_urls = alive_only
        if max_urls > 0:
            merged_urls = merged_urls[:max_urls]
        for rank_i, u in enumerate(merged_urls, start=1):
            u["rank"] = rank_i

        if merged_urls:
            keeper["urls"] = merged_urls
            keeper["base"] = merged_urls[0]["url"]
            keeper["mirrors"] = [u["url"] for u in merged_urls[1:]]
            any_alive = any(str(u.get("state") or "alive").strip().lower() != "dead" for u in merged_urls)
            keeper["state"] = "alive" if any_alive else "dead"
            if any_alive and merged_urls[0].get("latencyMs") is not None:
                keeper["measured_ms"] = merged_urls[0]["latencyMs"]
        kept.append(keeper)

    if drop_dead:
        alive_kept: List[Dict[str, Any]] = []
        for s in kept:
            if _vod_source_is_dead(s):
                item = {"id": s.get("id"), "name": s.get("name"), "base": s.get("base"), "reason": "dead"}
                report["dropped_dead_sources"].append(item)
                report["dropped_sources"].append(item)
            else:
                alive_kept.append(s)
        kept = alive_kept

    kept.sort(key=lambda s: (-(int(s.get("priority") or 0)), str(s.get("id") or "")))
    music["sources"] = kept

    # 2) charts[] 随合并/剔除自愈 + 去重
    kept_ids = [str(s.get("id") or "") for s in kept]
    kept_set = set(kept_ids)
    kept_by_id = {str(s.get("id") or ""): s for s in kept}
    charts = list(music.get("charts") or [])
    report["charts_in"] = len(charts)
    repaired_charts: List[Dict[str, Any]] = []
    for ch in charts:
        c = dict(ch)
        ref = str(c.get("source") or "").strip()
        if ref in id_remap and id_remap[ref] != ref:
            c["source"] = id_remap[ref]
            report["repaired_charts"].append({"chart_id": c.get("id"), "from": ref, "to": c["source"], "reason": "id_remap"})
            ref = c["source"]
        elif ref and ref not in kept_set:
            mapped = mi.LEGACY_MUSIC_ID_MAP.get(ref.lower())
            if mapped and mapped in kept_set:
                c["source"] = mapped
                report["repaired_charts"].append({"chart_id": c.get("id"), "from": ref, "to": mapped, "reason": "legacy_id_remap"})
                ref = mapped
        if ref and kept_set and ref not in kept_set:
            chart_capable = [sid for sid in kept_ids if "chart" in (kept_by_id[sid].get("caps") or [])] or kept_ids
            c["source"] = chart_capable[0]
            report["repaired_charts"].append({"chart_id": c.get("id"), "from": ref, "to": c["source"], "reason": "dead_source_rebind"})
        repaired_charts.append(c)

    chart_keys = rules.get("dedupe_charts_by", ["id"])
    if chart_keys:
        seen_c: set = set()
        kept_charts: List[Dict[str, Any]] = []
        for c in repaired_charts:
            k = tuple(str(c.get(ck, "")) for ck in chart_keys)
            if k in seen_c:
                continue
            seen_c.add(k)
            kept_charts.append(c)
        music["charts"] = kept_charts
    else:
        music["charts"] = repaired_charts
    report["charts_out"] = len(music.get("charts") or [])

    # 3) L2 scripts[] 稳定 ID + 同名去重 + 剔除死脚本
    seen_scripts: Dict[str, Dict[str, Any]] = {}
    script_order: List[str] = []
    for sc in scripts:
        s_copy = dict(sc)
        sid = mi.stable_lx_script_id(str(s_copy.get("name") or s_copy.get("id") or ""), s_copy.get("id"))
        s_copy["id"] = sid
        dead_script = (
            str(s_copy.get("state") or "").lower() == "dead"
            or s_copy.get("alive") is False
            or (s_copy.get("health") is not None and float(s_copy.get("health") or 0) <= 0.0)
        )
        if drop_dead and dead_script:
            report["dropped_scripts"].append({"id": sid, "name": s_copy.get("name"), "reason": "dead"})
            continue
        if sid in seen_scripts:
            prev = seen_scripts[sid]
            if float(s_copy.get("health") or 0) > float(prev.get("health") or 0):
                seen_scripts[sid] = s_copy
            report["dropped_scripts"].append({"id": sid, "name": s_copy.get("name"), "reason": "duplicate_script"})
            continue
        seen_scripts[sid] = s_copy
        script_order.append(sid)

    kept_scripts = [seen_scripts[sid] for sid in script_order]
    kept_scripts.sort(key=lambda x: (-float(x.get("health") or 0.0), str(x.get("id") or "")))
    if "scripts" in music or kept_scripts:
        music["scripts"] = kept_scripts

    report["merged_groups"] = len(report["merges"])
    report["sources_out"] = len(kept)
    report["scripts_out"] = len(kept_scripts)
    problems = []
    if len(kept) < int(rules.get("min_sources", 1)):
        problems.append(f"music_sources_below_min:{len(kept)}")
    if len(kept_scripts) < int(rules.get("min_scripts", 0)):
        problems.append(f"music_scripts_below_min:{len(kept_scripts)}")
    report["problems"] = problems
    report["ok"] = not problems
    return doc, report


# ------------------------------------------------------------ 漫画下发体

def dedupe_manga(doc: Dict[str, Any], rules: Dict[str, Any]) -> Tuple[Dict[str, Any], Dict[str, Any]]:
    """漫画去重闸门：
    1) 稳定 ID 归一化（src-manga-*，不绑 URL/域名）；
    2) 同名/同 id/同 api_base 站点并查集合并 urls[] 与 mirrors[]（不新建重复条目）；
    3) 剔除死站及失效镜像，保证主 api_base 与 mirrors[0] 为最快存活地址。
    """
    mi = _load_media_identity()
    manga = doc.get("manga") or (doc.get("categories") or {}).get("manga") or doc
    sources = list(manga.get("sources") or [])
    keys_enabled = [k for k in rules.get("dedupe_by", ["id", "api_base", "name"]) if k]
    merge_urls = bool(rules.get("merge_same_name_urls", True))
    max_urls = int(rules.get("max_urls_per_source", 5) or 5)
    drop_dead = bool(rules.get("drop_dead_sources", False))

    report: Dict[str, Any] = {
        "mode": "manga",
        "sources_in": len(sources),
        "rules": keys_enabled,
        "merge_same_name_urls": merge_urls,
        "drop_dead_sources": drop_dead,
        "merges": [],
        "dropped_sources": [],
        "dropped_dead_sources": [],
    }

    uf = _Union(len(sources))
    by_key: Dict[Tuple[str, str], int] = {}
    extracted_urls: List[List[Dict[str, Any]]] = []
    orig_ids: List[str] = []

    for idx, src in enumerate(sources):
        orig_id = str(src.get("id") or "").strip()
        orig_ids.append(orig_id)
        stable_id = mi.stable_manga_source_id(str(src.get("name") or orig_id), orig_id)
        urls = _extract_generic_urls(src, primary_field="api_base", mirrors_are_hosts=True)
        extracted_urls.append(urls)
        if "id" in keys_enabled and stable_id:
            k = ("id", stable_id.lower())
            if k in by_key:
                uf.union(idx, by_key[k])
            else:
                by_key[k] = idx
        if "name" in keys_enabled:
            norm_name = mi.normalize_manga_source_name(str(src.get("name") or ""))
            if norm_name:
                k = ("name", norm_name)
                if k in by_key:
                    uf.union(idx, by_key[k])
                else:
                    by_key[k] = idx
        if "api_base" in keys_enabled:
            for u in urls:
                nu = normalize_url(str(u.get("url") or ""))
                if nu:
                    k = ("api_base", nu)
                    if k in by_key:
                        uf.union(idx, by_key[k])
                    else:
                        by_key[k] = idx

    groups: Dict[int, List[int]] = {}
    for idx in range(len(sources)):
        groups.setdefault(uf.find(idx), []).append(idx)

    kept: List[Dict[str, Any]] = []
    for _root, members in sorted(groups.items(), key=lambda kv: min(kv[1])):
        members_sorted = sorted(members, key=lambda i: _vod_keeper_sort_key(i, sources[i]))
        keeper_idx = members_sorted[0]
        keeper = json.loads(json.dumps(sources[keeper_idx]))
        keeper_orig_id = orig_ids[keeper_idx]
        keeper_stable_id = mi.stable_manga_source_id(
            str(keeper.get("name") or keeper_orig_id), keeper_orig_id
        )
        keeper["id"] = keeper_stable_id

        url_by_norm: Dict[str, Dict[str, Any]] = {}
        for u in extracted_urls[keeper_idx]:
            nu = normalize_url(str(u.get("url") or ""))
            if nu and (nu not in url_by_norm or _vod_url_sort_key(u) < _vod_url_sort_key(url_by_norm[nu])):
                url_by_norm[nu] = dict(u)

        for other_idx in members_sorted[1:]:
            other = sources[other_idx]
            other_id = orig_ids[other_idx]
            added_urls = 0
            if merge_urls:
                for u in extracted_urls[other_idx]:
                    nu = normalize_url(str(u.get("url") or ""))
                    if not nu:
                        continue
                    if nu not in url_by_norm:
                        url_by_norm[nu] = dict(u)
                        added_urls += 1
                    elif _vod_url_sort_key(u) < _vod_url_sort_key(url_by_norm[nu]):
                        url_by_norm[nu] = dict(u)
            report["merges"].append({
                "kept_id": keeper_stable_id,
                "kept_name": keeper.get("name"),
                "merged_id": other_id or other.get("id"),
                "merged_name": other.get("name"),
                "added_urls": added_urls,
            })
            report["dropped_sources"].append({
                "id": other_id or other.get("id"),
                "name": other.get("name"),
                "reason": f"merged_into:{keeper_stable_id}",
            })

        merged_urls = sorted(url_by_norm.values(), key=_vod_url_sort_key)
        if drop_dead:
            alive_only = [u for u in merged_urls if str(u.get("state") or "alive").strip().lower() != "dead"]
            if alive_only:
                merged_urls = alive_only
        if max_urls > 0:
            merged_urls = merged_urls[:max_urls]
        for rank_i, u in enumerate(merged_urls, start=1):
            u["rank"] = rank_i

        if merged_urls:
            keeper["urls"] = merged_urls
            keeper["api_base"] = merged_urls[0]["url"]
            # MangaSourceConfig.mirrors 存裸域名列表（去重保序）
            hosts: List[str] = []
            for u in merged_urls:
                h = (urlsplit(str(u["url"])).hostname or "").lower()
                if h and h not in hosts:
                    hosts.append(h)
            keeper["mirrors"] = hosts
            any_alive = any(str(u.get("state") or "alive").strip().lower() != "dead" for u in merged_urls)
            keeper["state"] = "alive" if any_alive else "dead"
            if any_alive and merged_urls[0].get("latencyMs") is not None:
                keeper["measured_ms"] = merged_urls[0]["latencyMs"]
        kept.append(keeper)

    if drop_dead:
        alive_kept: List[Dict[str, Any]] = []
        for s in kept:
            if _vod_source_is_dead(s):
                item = {"id": s.get("id"), "name": s.get("name"), "api_base": s.get("api_base"), "reason": "dead"}
                report["dropped_dead_sources"].append(item)
                report["dropped_sources"].append(item)
            else:
                alive_kept.append(s)
        kept = alive_kept

    kept.sort(key=lambda s: (-(int(s.get("priority") or 0)), str(s.get("id") or "")))
    manga["sources"] = kept

    report["merged_groups"] = len(report["merges"])
    report["sources_out"] = len(kept)
    report["ok"] = len(kept) >= int(rules.get("min_sources", 1))
    if not report["ok"]:
        report["problems"] = [f"manga_sources_below_min:{len(kept)}"]
    return doc, report


# ------------------------------------------------- 推完之后的线上回读审计

def audit_vod_json(doc: Dict[str, Any], rules: Dict[str, Any]) -> Dict[str, Any]:
    """线上回读审计：核对 categories.vod 存在、无重复站点、稳定 ID 不绑 URL/域名、无死站残留。"""
    vi = _load_vod_identity()
    vod = (doc.get("categories") or {}).get("vod")
    if vod is None:
        vod = doc.get("vod")
    if not isinstance(vod, dict):
        return {
            "mode": "vod-json-audit",
            "present": False,
            "sources": 0,
            "problems": ["categories.vod missing"],
            "ok": False,
        }

    sources = vod.get("sources") or []
    ids: Dict[str, List[str]] = {}
    names: Dict[str, List[str]] = {}
    url_owners: Dict[str, set] = {}
    url_bound_ids: List[str] = []
    dead_sources: List[str] = []

    for src in sources:
        sid = str(src.get("id") or "").strip()
        name = str(src.get("name") or "").strip()
        ids.setdefault(sid.lower(), []).append(name or sid)
        norm_name = vi.normalize_vod_source_name(name)
        if norm_name:
            names.setdefault(norm_name, []).append(name)
        if vi.is_url_or_domain_bound_id(sid):
            url_bound_ids.append(sid)
        if _vod_source_is_dead(src):
            dead_sources.append(sid)
        for u in _extract_vod_urls(src):
            nu = normalize_url(str(u.get("url") or ""))
            if nu:
                url_owners.setdefault(nu, set()).add(sid)

    dup_ids = {k: v for k, v in ids.items() if len(v) > 1}
    dup_names = {k: v for k, v in names.items() if len(v) > 1}
    dup_urls = {k: sorted(v) for k, v in url_owners.items() if len(v) > 1}

    valid_ids = set(ids.keys())
    sections = (vod.get("home") or {}).get("sections") or []
    sec_ids: Dict[str, int] = {}
    dangling_sections: List[str] = []
    for sec in sections:
        sec_id = str(sec.get("id") or "")
        sec_ids[sec_id] = sec_ids.get(sec_id, 0) + 1
        ref = str(sec.get("source") or "").strip().lower()
        if ref and ref not in valid_ids:
            dangling_sections.append(f"{sec_id}->{ref}")
    dup_sections = [k for k, c in sec_ids.items() if c > 1]

    problems: List[str] = []
    min_sources = int(rules.get("min_sources", 1))
    if len(sources) < min_sources:
        problems.append(f"vod_sources_below_min:{len(sources)}<{min_sources}")
    if dup_ids or dup_names or dup_urls:
        problems.append(
            f"vod_duplicates ids={len(dup_ids)} names={len(dup_names)} urls={len(dup_urls)}"
        )
    if url_bound_ids:
        problems.append(f"vod_url_bound_ids={url_bound_ids}")
    if rules.get("drop_dead_sources", False) and dead_sources:
        problems.append(f"vod_dead_sources_present={dead_sources}")
    if dup_sections:
        problems.append(f"vod_dup_home_sections={dup_sections}")
    if dangling_sections:
        problems.append(f"vod_dangling_home_sections={dangling_sections}")

    return {
        "mode": "vod-json-audit",
        "present": True,
        "vod_sources": len(sources),
        "vod_duplicate_ids": len(dup_ids),
        "vod_duplicate_names": len(dup_names),
        "vod_duplicate_urls": len(dup_urls),
        "vod_url_bound_ids": len(url_bound_ids),
        "vod_dead_sources": len(dead_sources),
        "vod_home_sections": len(sections),
        "vod_dangling_sections": len(dangling_sections),
        "problems": problems,
        "ok": not problems,
    }


def audit_music_json(doc: Dict[str, Any], rules: Dict[str, Any]) -> Dict[str, Any]:
    """线上回读审计：核对 categories.music 存在、多源、稳定 ID、无重复、无死站、榜单无悬空。"""
    mi = _load_media_identity()
    music = (doc.get("categories") or {}).get("music")
    if music is None:
        music = doc.get("music")
    if not isinstance(music, dict):
        return {
            "mode": "music-json-audit",
            "present": False,
            "music_sources": 0,
            "problems": ["categories.music missing"],
            "ok": False,
        }
    sources = music.get("sources") or []
    scripts = music.get("scripts") or []
    ids: Dict[str, List[str]] = {}
    names: Dict[str, List[str]] = {}
    url_bound_ids: List[str] = []
    dead_sources: List[str] = []
    for src in sources:
        sid = str(src.get("id") or "").strip()
        name = str(src.get("name") or "").strip()
        ids.setdefault(sid.lower(), []).append(name or sid)
        norm_name = mi.normalize_music_source_name(name)
        if norm_name:
            names.setdefault(norm_name, []).append(name)
        if mi.is_url_or_domain_bound_id(sid):
            url_bound_ids.append(sid)
        if _vod_source_is_dead(src):
            dead_sources.append(sid)

    script_ids: Dict[str, int] = {}
    for sc in scripts:
        scid = str(sc.get("id") or "").strip().lower()
        if scid:
            script_ids[scid] = script_ids.get(scid, 0) + 1
            if mi.is_url_or_domain_bound_id(scid):
                url_bound_ids.append(scid)

    dup_ids = {k: v for k, v in ids.items() if len(v) > 1}
    dup_names = {k: v for k, v in names.items() if len(v) > 1}
    dup_scripts = [k for k, c in script_ids.items() if c > 1]

    valid_ids = set(ids.keys())
    dangling_charts = []
    for ch in music.get("charts") or []:
        ref = str(ch.get("source") or "").strip().lower()
        if ref and ref not in valid_ids:
            dangling_charts.append(f"{ch.get('id')}->{ref}")

    problems: List[str] = []
    min_sources = int(rules.get("min_sources", 1))
    if len(sources) < min_sources:
        problems.append(f"music_sources_below_min:{len(sources)}<{min_sources}")
    if dup_ids or dup_names or dup_scripts:
        problems.append(
            f"music_duplicates ids={len(dup_ids)} names={len(dup_names)} scripts={len(dup_scripts)}"
        )
    if url_bound_ids:
        problems.append(f"music_url_bound_ids={url_bound_ids}")
    if rules.get("drop_dead_sources", False) and dead_sources:
        problems.append(f"music_dead_sources_present={dead_sources}")
    if dangling_charts:
        problems.append(f"music_dangling_charts={dangling_charts}")

    return {
        "mode": "music-json-audit",
        "present": True,
        "music_sources": len(sources),
        "music_scripts": len(scripts),
        "music_duplicate_ids": len(dup_ids),
        "music_duplicate_names": len(dup_names),
        "music_url_bound_ids": len(url_bound_ids),
        "music_dead_sources": len(dead_sources),
        "music_dangling_charts": len(dangling_charts),
        "problems": problems,
        "ok": not problems,
    }


def audit_manga_json(doc: Dict[str, Any], rules: Dict[str, Any]) -> Dict[str, Any]:
    """线上回读审计：核对 categories.manga 存在、多源、稳定 ID、无重复、无死站。"""
    mi = _load_media_identity()
    manga = (doc.get("categories") or {}).get("manga")
    if manga is None:
        manga = doc.get("manga")
    if not isinstance(manga, dict):
        return {
            "mode": "manga-json-audit",
            "present": False,
            "manga_sources": 0,
            "problems": ["categories.manga missing"],
            "ok": False,
        }
    sources = manga.get("sources") or []
    ids: Dict[str, List[str]] = {}
    names: Dict[str, List[str]] = {}
    url_owners: Dict[str, set] = {}
    url_bound_ids: List[str] = []
    dead_sources: List[str] = []
    for src in sources:
        sid = str(src.get("id") or "").strip()
        name = str(src.get("name") or "").strip()
        ids.setdefault(sid.lower(), []).append(name or sid)
        norm_name = mi.normalize_manga_source_name(name)
        if norm_name:
            names.setdefault(norm_name, []).append(name)
        if mi.is_url_or_domain_bound_id(sid):
            url_bound_ids.append(sid)
        if _vod_source_is_dead(src):
            dead_sources.append(sid)
        for u in _extract_generic_urls(src, primary_field="api_base", mirrors_are_hosts=True):
            nu = normalize_url(str(u.get("url") or ""))
            if nu:
                url_owners.setdefault(nu, set()).add(sid)

    dup_ids = {k: v for k, v in ids.items() if len(v) > 1}
    dup_names = {k: v for k, v in names.items() if len(v) > 1}
    dup_urls = {k: sorted(v) for k, v in url_owners.items() if len(v) > 1}

    problems: List[str] = []
    min_sources = int(rules.get("min_sources", 1))
    if len(sources) < min_sources:
        problems.append(f"manga_sources_below_min:{len(sources)}<{min_sources}")
    if dup_ids or dup_names or dup_urls:
        problems.append(
            f"manga_duplicates ids={len(dup_ids)} names={len(dup_names)} urls={len(dup_urls)}"
        )
    if url_bound_ids:
        problems.append(f"manga_url_bound_ids={url_bound_ids}")
    if rules.get("drop_dead_sources", False) and dead_sources:
        problems.append(f"manga_dead_sources_present={dead_sources}")

    return {
        "mode": "manga-json-audit",
        "present": True,
        "manga_sources": len(sources),
        "manga_duplicate_ids": len(dup_ids),
        "manga_duplicate_names": len(dup_names),
        "manga_duplicate_urls": len(dup_urls),
        "manga_url_bound_ids": len(url_bound_ids),
        "manga_dead_sources": len(dead_sources),
        "problems": problems,
        "ok": not problems,
    }


def audit_unified_json(
    doc: Dict[str, Any],
    rules: Dict[str, Any],
    require_categories: Optional[Iterable[str]] = None,
) -> Dict[str, Any]:
    """统一清单 `/v1/sources` 审计：核对 categories.iptv / vod / music / manga。"""
    cats = doc.get("categories") or {}
    req = set(require_categories or ())
    live_report = audit_live_json(doc, rules.get("live", {}))
    vod_report = audit_vod_json(doc, rules.get("vod", {}))
    problems = list(live_report.get("problems") or []) + list(vod_report.get("problems") or [])
    ok = bool(live_report.get("ok")) and bool(vod_report.get("ok"))

    out: Dict[str, Any] = {
        "mode": "unified-json-audit",
        "categories": sorted(cats.keys()),
        "channels": live_report.get("channels", 0),
        "duplicate_names": live_report.get("duplicate_names", 0),
        "duplicate_tvg_ids": live_report.get("duplicate_tvg_ids", 0),
        "duplicate_urls": live_report.get("duplicate_urls", 0),
        "vod_sources": vod_report.get("vod_sources", 0),
        "vod_duplicate_names": vod_report.get("vod_duplicate_names", 0),
        "vod_duplicate_ids": vod_report.get("vod_duplicate_ids", 0),
        "vod_dead_sources": vod_report.get("vod_dead_sources", 0),
        "vod_url_bound_ids": vod_report.get("vod_url_bound_ids", 0),
        "live": live_report,
        "vod": vod_report,
    }

    if "music" in cats or "music" in req:
        music_report = audit_music_json(doc, rules.get("music", {}))
        out["music"] = music_report
        out["music_sources"] = music_report.get("music_sources", 0)
        out["music_scripts"] = music_report.get("music_scripts", 0)
        out["music_duplicate_names"] = music_report.get("music_duplicate_names", 0)
        out["music_dead_sources"] = music_report.get("music_dead_sources", 0)
        out["music_url_bound_ids"] = music_report.get("music_url_bound_ids", 0)
        problems += list(music_report.get("problems") or [])
        ok = ok and bool(music_report.get("ok"))

    if "manga" in cats or "manga" in req:
        manga_report = audit_manga_json(doc, rules.get("manga", {}))
        out["manga"] = manga_report
        out["manga_sources"] = manga_report.get("manga_sources", 0)
        out["manga_duplicate_names"] = manga_report.get("manga_duplicate_names", 0)
        out["manga_dead_sources"] = manga_report.get("manga_dead_sources", 0)
        out["manga_url_bound_ids"] = manga_report.get("manga_url_bound_ids", 0)
        problems += list(manga_report.get("problems") or [])
        ok = ok and bool(manga_report.get("ok"))

    out["problems"] = problems
    out["ok"] = ok
    return out

def audit_live_json(doc: Dict[str, Any], rules: Dict[str, Any]) -> Dict[str, Any]:
    """线上 /v1/sources 那份必须没有重复频道（同名/同台标/同流地址）。"""
    channels = ((doc.get("categories") or {}).get("iptv") or {}).get("channels") or []
    audit_rules = rules.get("audit", {})
    names: Dict[str, List[str]] = {}
    tvg_ids: Dict[str, List[str]] = {}
    # url -> 拥有它的**频道**集合（同一个频道内部重复不算「重复频道」，另报）。
    url_owners: Dict[str, set] = {}
    intra_channel_repeats = 0
    no_alive = 0
    dead_urls = 0
    for ch in channels:
        name = str(ch.get("name", ""))
        cid = str(ch.get("id") or name)
        norm = normalize_name(name)
        names.setdefault(norm, []).append(name)
        if cid:
            tvg_ids.setdefault(cid.lower(), []).append(name)
        alive_here = 0
        seen_in_channel: set = set()
        for entry in ch.get("urls") or []:
            state = str(entry.get("state", "")).lower()
            url = str(entry.get("url", ""))
            norm_url = normalize_url(url)
            owners = url_owners.setdefault(norm_url, set())
            if cid not in owners:
                owners.add(cid)
            elif norm_url in seen_in_channel:
                intra_channel_repeats += 1
            seen_in_channel.add(norm_url)
            if state == "dead":
                dead_urls += 1
            elif state in ("alive", "degraded", ""):
                alive_here += 1
        if alive_here == 0:
            no_alive += 1
    dup_names = {k: v for k, v in names.items() if len(v) > 1}
    dup_ids = {k: v for k, v in tvg_ids.items() if len(v) > 1}
    # 同一条流被两个频道共用 = 清单里同一个台出现两次（老板说的「乱推到频道」）。
    # 同一个频道 urls[] 里同一条线出现两次是服务器端状态叠加，不是重复频道。
    dup_urls = {k: sorted(v) for k, v in url_owners.items() if len(v) > 1}
    report = {
        "mode": "live-json-audit",
        "channels": len(channels),
        "duplicate_names": len(dup_names),
        "duplicate_tvg_ids": len(dup_ids),
        "duplicate_urls": len(dup_urls),
        "intra_channel_duplicate_urls": intra_channel_repeats,
        "duplicate_name_samples": [v for v in list(dup_names.values())[:5]],
        "duplicate_url_samples": [v for v in list(dup_urls.values())[:5]],
        "channels_without_alive": no_alive,
        "dead_urls": dead_urls,
    }
    problems = []
    if audit_rules.get("fail_on_duplicates", True) and (dup_names or dup_ids or dup_urls):
        problems.append(
            f"duplicates names={len(dup_names)} tvg_ids={len(dup_ids)} urls={len(dup_urls)}"
        )
    if audit_rules.get("fail_on_dead_urls", False) and dead_urls:
        problems.append(f"dead_urls={dead_urls}")
    if audit_rules.get("fail_on_no_alive", False) and no_alive:
        problems.append(f"channels_without_alive={no_alive}")
    if audit_rules.get("fail_on_intra_channel_duplicates", False) and intra_channel_repeats:
        problems.append(f"intra_channel_duplicate_urls={intra_channel_repeats}")
    report["problems"] = problems
    report["ok"] = not problems
    return report


# --------------------------------------------------------------------- main

def _dump_report(report: Dict[str, Any], path: Optional[str]) -> None:
    text = json.dumps(report, ensure_ascii=False, indent=2)
    if path:
        os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
        with open(path, "w", encoding="utf-8") as fh:
            fh.write(text + "\n")
    print(f"GATE mode={report.get('mode')} ok={report.get('ok')} "
          + " ".join(f"{k}={report[k]}" for k in
                     ("extinf_in", "channels_in", "channels_out", "urls_in", "urls_out",
                      "duplicate_entries_removed", "merged_groups",
                      "dropped_url_count", "dropped_channel_count", "sources_in", "sources_out",
                      "scripts_in", "scripts_out", "charts_in", "charts_out",
                      "home_sections_in", "home_sections_out", "duplicate_names",
                      "duplicate_tvg_ids", "duplicate_urls", "channels_without_alive", "dead_urls",
                      "vod_sources", "vod_duplicate_names", "vod_duplicate_ids",
                      "vod_dead_sources", "vod_url_bound_ids",
                      "music_sources", "music_scripts", "music_duplicate_names",
                      "music_dead_sources", "music_url_bound_ids",
                      "manga_sources", "manga_duplicate_names",
                      "manga_dead_sources", "manga_url_bound_ids")
                     if k in report))
    if report.get("problems"):
        print(f"GATE_PROBLEMS {report['problems']}")
    if path:
        print(f"GATE_REPORT -> {path}")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument(
        "--mode",
        required=True,
        choices=[
            "live-m3u", "vod-doc", "music-doc", "manga-doc",
            "live-json-audit", "vod-json-audit", "music-json-audit",
            "manga-json-audit", "unified-json-audit",
        ],
    )
    ap.add_argument("--in", dest="src", required=True)
    ap.add_argument("--out", default="", help="去重后的产物（live-m3u / *-doc 必填）")
    ap.add_argument("--rules", default=DEFAULT_RULES)
    ap.add_argument("--report", default="", help="把报告写成 json")
    ap.add_argument("--require-categories", default="", help="unified-json-audit 必检类别，逗号分隔")
    args = ap.parse_args()

    rules = load_rules(args.rules)
    with open(args.src, encoding="utf-8") as fh:
        raw = fh.read()

    if args.mode == "live-m3u":
        header, entries = parse_m3u(raw)
        merged, report = dedupe_live(entries, rules["live"])
        out = args.out or args.src
        with open(out, "w", encoding="utf-8") as fh:
            fh.write(render_m3u(
                header, merged,
                note=("dedupe_gate: extinf=%d -> channels=%d merges=%d dropped_urls=%d "
                      "(tools/sources/dedupe_gate.py)"
                      % (report["extinf_in"], report["channels_out"],
                         report["merged_groups"], report["dropped_url_count"])),
            ))
        print(f"GATE_OUT -> {out}")
    elif args.mode in ("vod-doc", "music-doc", "manga-doc"):
        doc = json.loads(raw)
        if args.mode == "vod-doc":
            doc, report = dedupe_vod(doc, rules["vod"])
        elif args.mode == "music-doc":
            doc, report = dedupe_music(doc, rules["music"])
        else:
            doc, report = dedupe_manga(doc, rules["manga"])
        out = args.out or args.src
        os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
        with open(out, "w", encoding="utf-8") as fh:
            json.dump(doc, fh, ensure_ascii=False, indent=2)
            fh.write("\n")
        print(f"GATE_OUT -> {out}")
    elif args.mode == "vod-json-audit":
        doc = json.loads(raw)
        report = audit_vod_json(doc, rules["vod"])
    elif args.mode == "music-json-audit":
        doc = json.loads(raw)
        report = audit_music_json(doc, rules["music"])
    elif args.mode == "manga-json-audit":
        doc = json.loads(raw)
        report = audit_manga_json(doc, rules["manga"])
    elif args.mode == "unified-json-audit":
        doc = json.loads(raw)
        req = [x.strip() for x in args.require_categories.split(",") if x.strip()]
        report = audit_unified_json(doc, rules, require_categories=req or None)
    else:
        doc = json.loads(raw)
        _, report = None, audit_live_json(doc, rules["live"])

    _dump_report(report, args.report or None)
    return 0 if report.get("ok") else 1


if __name__ == "__main__":
    sys.exit(main())
