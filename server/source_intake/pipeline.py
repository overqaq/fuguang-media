#!/usr/bin/env python3
"""S1 收源流水线：三层收源 -> 规范化去重 -> 分类配额裁剪 -> 产出与报告。

一条命令跑完（VPS 上由 cron 每天触发一次）::

    python3 -m server.source_intake run --repo-root . --out server/source_intake/out

产出（**入库不下发**，下发归 S6/S7；本模块绝不改 ``app/`` 下任何文件）：

* ``sources.m3u`` —— 规范化后的直播源清单（5 类 group-title）；
* ``subscription.json`` —— 从现网 ``app/src/main/assets/subscription.json``
  派生：``version`` +1、写 ``generatedAt``、``categories.iptv.url`` 指向库内
  产物；**``epg`` 字段原样不动**（归 S9 换自建地址）；
* ``runs/run-<UTC>.md`` —— 运行报告（抓取/去重/裁剪/失败源/断言）；
* ``logs/fetch-<UTC>.json`` —— 逐源抓取日志（含 ``--noproxy '*'`` 命令行）；
* ``state/`` —— 上次快照、版本、运行摘要（幂等与回落用）。

退出码：``0`` 全绿 / ``3`` 有源失败或降级（已产出，报警）/ ``4`` 致命（无法
产出）/ ``2`` 用法错误。单源失败绝不中断其它源，也绝不阻止产出。
"""

from __future__ import annotations

import hashlib
import json
import time
from email.utils import parsedate_to_datetime
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Dict, Iterable, List, Mapping, Optional, Sequence, Tuple

from . import norm
from . import parse as parse_mod
from . import cred_filter
from .fetch import Fetcher, SourceSpec, _atomic_write_text, sha256_bytes, utcnow_iso
from .gate import apply_gate, load_gate
from .models import ClassStat, Entry, SourceResult
from .norm import CATEGORIES
from .trim import (
    TrimParams,
    TrimResult,
    load_history,
    load_whitelist,
    stable_hash,
    trim,
)

# ---------------------------------------------------------------- 参考口径

#: 输入指纹（任务书钉死；报告里原样列出，跑出来对不上就是输入被动过）。
REFERENCE = {
    "research_report": "113,502B / ecc6148c628dbc78dc5040b0458d62d6d5fbe1d21767658c0f8c1a2873ceddd5",
    "acceptance": "6,143B / 0a92763b67715f19d0c55dba40f8fb15b8812c672af1ab422f3a1b253fe8884a",
    "baseline_extinf": 1020,
    "baseline_uniq": 1011,
    "baseline_version": 20261206,
    "merged_reference": 1693,
    "net_new_reference": 682,
}

CATEGORY_ORDER = {name: idx for idx, name in enumerate(CATEGORIES)}

DEFAULT_CONFIG = "server/source_intake/config/sources.json"
DEFAULT_PARAMS = "server/source_intake/config/params.json"
DEFAULT_WHITELIST = "server/source_intake/config/whitelist.txt"


@dataclass
class BaselineInfo:
    path: Path
    subscription_path: Path
    text_bytes: int
    sha256: str
    entries_raw: List[Entry]
    subscription: Dict[str, object]
    version: int


@dataclass
class RunResult:
    exit_code: int
    report_path: Optional[Path]
    out_dir: Path
    version: int = 0
    generated_at: str = ""
    sources: List[SourceResult] = field(default_factory=list)
    trim_result: Optional[TrimResult] = None
    warnings: List[str] = field(default_factory=list)
    fatal: str = ""

    @property
    def products(self) -> Dict[str, Path]:
        return {
            "sources.m3u": self.out_dir / "sources.m3u",
            "subscription.json": self.out_dir / "subscription.json",
        }


# ---------------------------------------------------------------- 配置


def load_json(path: Path) -> Dict[str, object]:
    with open(path, encoding="utf-8") as handle:
        data = json.load(handle)
    if not isinstance(data, dict):
        raise ValueError(f"{path} 顶层必须是对象")
    return data


def build_specs(config: Mapping[str, object]) -> List[SourceSpec]:
    specs: List[SourceSpec] = []
    for raw in config.get("sources", []) or []:
        if not isinstance(raw, dict):
            continue
        urls: List[str] = []
        primary = str(raw.get("url") or "").strip()
        if primary:
            urls.append(primary)
        for alt in raw.get("fallbacks", []) or []:
            alt = str(alt).strip()
            if alt:
                urls.append(alt)
        specs.append(
            SourceSpec(
                source_id=str(raw.get("id") or ""),
                name=str(raw.get("name") or raw.get("id") or ""),
                role=str(raw.get("role") or "supplement"),
                urls=urls,
                fmt=str(raw.get("format") or ""),
                min_bytes=int(raw.get("min_bytes") or 2000),
                stale_warn_days=int(raw.get("stale_warn_days") or 0),
                enabled=bool(raw.get("enabled", True)),
                notes=[str(n) for n in (raw.get("notes") or [])],
            )
        )
    return specs


def _age_days(stamp: str, now_iso: str) -> float:
    """把 Last-Modified / 更新时间 换成「距本次运行多少天」；解析不了返回 -1。"""
    if not stamp:
        return -1.0
    now = datetime.strptime(now_iso, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
    for fmt in ("%Y-%m-%d %H:%M:%S", "%a, %d %b %Y %H:%M:%S %Z"):
        try:
            when = datetime.strptime(stamp, fmt)
            if when.tzinfo is None:
                # 这类清单的「更新时间」是国内本地时间（UTC+8），不是 UTC。
                when = when.replace(tzinfo=timezone(timedelta(hours=8)))
            return (now - when).total_seconds() / 86400.0
        except ValueError:
            continue
    try:
        when = parsedate_to_datetime(stamp)
        if when.tzinfo is None:
            when = when.replace(tzinfo=timezone.utc)
        return (now - when).total_seconds() / 86400.0
    except (TypeError, ValueError):
        return -1.0


def source_rank(role: str) -> int:
    return {
        "manual": 0,
        "baseline": 1,
        "primary": 2,
        "secondary": 3,
        "supplement": 4,
    }.get(role, 9)


# ---------------------------------------------------------------- 输入


def read_baseline(repo_root: Path, baseline_cfg: Mapping[str, object]) -> BaselineInfo:
    m3u_path = repo_root / str(baseline_cfg.get("path") or "app/src/main/assets/iptv/cn_prefiltered.m3u")
    sub_path = repo_root / str(
        baseline_cfg.get("subscription") or "app/src/main/assets/subscription.json"
    )
    if not m3u_path.is_file():
        raise FileNotFoundError(f"现网清单不存在: {m3u_path}")
    if not sub_path.is_file():
        raise FileNotFoundError(f"现网 subscription.json 不存在: {sub_path}")
    raw = m3u_path.read_bytes()
    text = raw.decode("utf-8", errors="replace")
    entries = parse_mod.parse_m3u(text, "baseline", source_rank("baseline"))
    subscription = load_json(sub_path)
    version = int(subscription.get("version") or 0)
    return BaselineInfo(
        path=m3u_path,
        subscription_path=sub_path,
        text_bytes=len(raw),
        sha256=hashlib.sha256(raw).hexdigest(),
        entries_raw=entries,
        subscription=subscription,
        version=version,
    )


def load_manual(repo_root: Path, manual_dir: Optional[Path]) -> Tuple[List[Entry], List[str]]:
    """读主人手投目录（``*.m3u`` / ``*.txt``），返回条目与文件清单。"""
    if manual_dir is None:
        return [], []
    base = manual_dir if manual_dir.is_absolute() else repo_root / manual_dir
    if not base.is_dir():
        return [], []
    entries: List[Entry] = []
    used: List[str] = []
    seq = 0
    for path in sorted(base.iterdir()):
        if not path.is_file() or path.suffix.lower() not in (".m3u", ".m3u8", ".txt"):
            continue
        try:
            text = path.read_text(encoding="utf-8", errors="replace")
        except OSError:
            continue
        parsed = parse_mod.parse_any(text, "manual", source_rank("manual"), seq_start=seq)
        if not parsed:
            continue
        seq += len(parsed)
        entries.extend(parsed)
        used.append(path.name)
    return entries, used


# ---------------------------------------------------------------- 规范化 / 去重


def normalize_entries(
    entries: Iterable[Entry], table: Mapping[str, str]
) -> List[Entry]:
    out: List[Entry] = []
    for entry in entries:
        entry.url = (entry.url or "").strip()
        if not entry.url:
            continue
        entry.name = (entry.name or "").strip()
        entry.url_key = norm.url_key(entry.url)
        if not entry.url_key:
            continue
        entry.channel_key = norm.channel_key(entry.name or entry.tvg_id)
        entry.aligned_id = norm.align_tvg_id(entry.name, entry.tvg_id, table)
        entry.category = norm.classify(entry.name, entry.group, entry.tvg_id)
        entry.internal = norm.is_internal_only(entry.url)
        out.append(entry)
    return out


def dedupe(entries: Sequence[Entry]) -> List[Entry]:
    """按 ``url_key`` 去重：保留元信息最好的一条，并记下全部来源。"""
    groups: Dict[str, List[Entry]] = {}
    for entry in entries:
        groups.setdefault(entry.url_key, []).append(entry)

    merged: List[Entry] = []
    for key, bucket in groups.items():
        bucket.sort(
            key=lambda e: (
                0 if e.aligned_id else 1,
                e.source_rank,
                stable_hash(e.url_key),
            )
        )
        rep = bucket[0]
        rep.sources = tuple(sorted({e.source_id for e in bucket if e.source_id}))
        merged.append(rep)
    merged.sort(key=lambda e: (CATEGORY_ORDER.get(e.category, 9), e.url_key))
    return merged


def category_counts(entries: Sequence[Entry]) -> Dict[str, int]:
    counts = {cat: 0 for cat in CATEGORIES}
    for entry in entries:
        counts[entry.category] = counts.get(entry.category, 0) + 1
    return counts


# ---------------------------------------------------------------- 产出


def _quote(value: str) -> str:
    return (value or "").replace('"', "'").replace("\n", " ").strip()


def render_m3u(entries: Sequence[Entry]) -> str:
    """产出 M3U。**不含任何时间戳/版本号**，因此同输入两次逐字节相同。"""
    lines = [
        "#EXTM3U",
        "# Fuguang source-intake library product (server side; NOT a bundled asset).",
        "# normalized + deduped + trimmed by server/source_intake (S1).",
        "# group-title is normalized to 5 classes: 央视/卫视/地方/港澳台/其他.",
        "# x-rank = in-channel preference, x-internal = 1 means LAN/multicast only.",
    ]
    ordered = sorted(
        entries,
        key=lambda e: (
            CATEGORY_ORDER.get(e.category, 9),
            e.aligned_id or e.channel_key or e.display_name,
            e.url_key,
        ),
    )
    for entry in ordered:
        sources = "+".join(entry.sources) if entry.sources else entry.source_id
        attrs = [
            'tvg-id="%s"' % _quote(entry.aligned_id),
            'tvg-name="%s"' % _quote(entry.display_name or entry.channel_key),
            'group-title="%s"' % entry.category,
            'x-source="%s"' % _quote(sources),
            'x-rank="%d"' % entry.rank,
            'x-internal="%d"' % (1 if entry.internal else 0),
        ]
        lines.append("#EXTINF:-1 " + " ".join(attrs) + "," + (entry.display_name or entry.channel_key))
        lines.append(entry.url)
    return "\n".join(lines) + "\n"


def render_subscription(
    baseline_sub: Mapping[str, object],
    version: int,
    generated_at: str,
) -> str:
    """从现网 subscription.json 派生库内版本；只动 version/generatedAt/url。"""
    import copy

    sub = copy.deepcopy(baseline_sub)
    sub["version"] = int(version)
    sub["generatedAt"] = generated_at
    categories = sub.get("categories")
    if isinstance(categories, dict):
        iptv = categories.get("iptv")
        if isinstance(iptv, dict):
            iptv["url"] = "lib://source-intake/sources.m3u"
    return json.dumps(sub, ensure_ascii=False, indent=2) + "\n"


def next_version(out_dir: Path, baseline_version: int) -> int:
    """版本：优先读库内上一版；没有就用现网版本。每次成功产出必 +1。"""
    previous = out_dir / "subscription.json"
    base = int(baseline_version or 0)
    if previous.is_file():
        try:
            data = json.loads(previous.read_text(encoding="utf-8"))
            base = int(data.get("version") or base)
        except (OSError, ValueError):
            pass
    return base + 1


# ---------------------------------------------------------------- 主流程


def run_pipeline(
    repo_root: Path,
    out_dir: Path,
    config_path: Optional[Path] = None,
    params_path: Optional[Path] = None,
    whitelist_path: Optional[Path] = None,
    manual_dir: Optional[Path] = None,
    playability_path: Optional[Path] = None,
    offline: bool = False,
    fetcher: Optional[Fetcher] = None,
    replay_dir: Optional[Path] = None,
    clock=utcnow_iso,
    soft_cap_override: Optional[int] = None,
    gate_file: Optional[Path] = None,
) -> RunResult:
    repo_root = Path(repo_root).resolve()
    out_dir = Path(out_dir).resolve()
    started = time.time()
    now_iso = clock()
    run_stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")

    config_path = Path(config_path or repo_root / DEFAULT_CONFIG)
    params_path = Path(params_path or repo_root / DEFAULT_PARAMS)
    whitelist_path = Path(whitelist_path or repo_root / DEFAULT_WHITELIST)

    config = load_json(config_path)
    params_data = load_json(params_path) if params_path.is_file() else {}
    params = TrimParams.from_dict(params_data)
    if soft_cap_override:
        params.soft_cap = int(soft_cap_override)

    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "runs").mkdir(exist_ok=True)
    (out_dir / "logs").mkdir(exist_ok=True)
    state_dir = out_dir / "state"
    state_dir.mkdir(exist_ok=True)

    whitelist_urls, whitelist_ids = load_whitelist(
        whitelist_path.read_text(encoding="utf-8").splitlines()
        if whitelist_path.is_file() else []
    )
    history = load_history(str(playability_path)) if playability_path else {}

    # ---- 1. 现网基线（输入，不是抓取） ----
    baseline = read_baseline(repo_root, config.get("baseline", {}) or {})
    table = norm.build_channel_table((e.tvg_id, e.name) for e in baseline.entries_raw)
    baseline_norm = dedupe(normalize_entries(baseline.entries_raw, table))
    baseline_counts = category_counts(baseline_norm)
    baseline_keys = {e.url_key for e in baseline_norm}

    # ---- 2. 抓取层 ----
    fetcher = fetcher or Fetcher(state_dir / "cache", replay_dir=replay_dir)
    if fetcher.cache_dir != state_dir / "cache":
        fetcher.cache_dir = state_dir / "cache"
    specs = [s for s in build_specs(config) if s.enabled]
    source_results: List[SourceResult] = []
    fetched_entries: List[Entry] = []
    fetch_log: List[Dict[str, object]] = []
    warnings: List[str] = []

    for spec in specs:
        if offline:
            spec.urls, saved = [], spec.urls
            outcome = fetcher.fetch(spec)
            spec.urls = saved
        else:
            outcome = fetcher.fetch(spec)

        result = SourceResult(
            source_id=spec.source_id,
            name=spec.name,
            role=spec.role,
            primary_url=spec.primary_url,
            used_url=outcome.used_url,
            ok=outcome.ok,
            degraded=outcome.degraded,
            stale=outcome.stale,
            http_code=outcome.http_code,
            nbytes=outcome.nbytes,
            sha256=outcome.sha256,
            last_modified=outcome.last_modified,
            etag=outcome.etag,
            content_type=outcome.content_type,
            fetched_at=outcome.fetched_at,
            error=outcome.error,
        )
        result.error = outcome.error or ""
        if outcome.ok:
            parsed = parse_mod.parse_any(
                outcome.text,
                spec.source_id,
                source_rank(spec.role),
                fmt=spec.fmt or None,
            )
            parsed = normalize_entries(parsed, table)
            result.entries = len(parsed)
            result.uniq = len({e.url_key for e in parsed})
            result.update_time = parse_mod.extract_update_time(outcome.text)
            result.age_days = _age_days(result.update_time or result.last_modified, now_iso)
            fetched_entries.extend(parsed)
            if outcome.replay:
                result.notes.append("replay：输入取自本地冻结快照（同一批输入可复现）")
            if result.stale:
                result.notes.append("网络全失败，回落上次快照（陈旧）")
                warnings.append(f"{spec.name} 使用了上次快照，数据可能陈旧")
        else:
            result.error = outcome.error or "all urls failed"
            warnings.append(f"{spec.name} 抓取失败：{result.error}")
        if result.degraded:
            warnings.append(f"{spec.name} 主源失败，已回落备用地址")
        if (
            spec.stale_warn_days
            and result.ok
            and result.age_days > spec.stale_warn_days
        ):
            warnings.append(
                f"{spec.name} 清单已 {result.age_days:.0f} 天未更新"
                f"（阈值 {spec.stale_warn_days} 天，更新时间 {result.update_time or result.last_modified}）"
                "——按补充池处理，不得当主源活水"
            )
        source_results.append(result)
        fetch_log.append(
            {
                "source_id": spec.source_id,
                "role": spec.role,
                "primary_url": spec.primary_url,
                "used_url": outcome.used_url,
                "status": result.status,
                "http_code": outcome.http_code,
                "bytes": outcome.nbytes,
                "sha256": outcome.sha256,
                "last_modified": outcome.last_modified,
                "etag": outcome.etag,
                "fetched_at": outcome.fetched_at,
                "error": outcome.error,
                "replay": outcome.replay,
                "curl_cmds": [a.as_dict() for a in outcome.attempts],
            }
        )

    # ---- 3. 主人手动投喂 ----
    manual_cfg = manual_dir
    if manual_cfg is None:
        raw_manual = config.get("manual_dir")
        manual_cfg = Path(str(raw_manual)) if raw_manual else None
    manual_entries, manual_files = load_manual(repo_root, manual_cfg)
    manual_entries = normalize_entries(manual_entries, table)
    if manual_entries:
        fetched_entries.extend(manual_entries)

    # ---- 4. 合并去重 ----
    merged = dedupe(baseline_norm + fetched_entries)
    merged_counts = category_counts(merged)
    merged_keys = {e.url_key for e in merged}

    per_source_unique: Dict[str, set] = {}
    for entry in fetched_entries:
        per_source_unique.setdefault(entry.source_id, set()).add(entry.url_key)
    fetched_keys = set().union(*per_source_unique.values()) if per_source_unique else set()
    net_new_total = len(merged_keys - baseline_keys)
    # 与现网的「重叠」只算**新抓来的源**与现网同 URL 的条数（调研口径 99）
    overlap_total = len(fetched_keys & baseline_keys)
    network_union = len(fetched_keys)

    # ---- 4b. 闸门（B 条）----
    # 新渠道的线先过可达性 + 音频判定（判定来自 check_source_sla.py --gate-out，跟 SLA 同一套口径），
    # 再参与裁池：裁池看到的每类条数 = 过闸后的可用线数，不是原始候选数（雷751）。
    gate_cfg = dict(params_data.get("gate") or {})
    gate_path = Path(gate_file) if gate_file else repo_root / str(
        gate_cfg.get("file") or "server/source_intake/out/state/gate.json")
    gate_obj = load_gate(str(gate_path), float(gate_cfg.get("gate_max_age_hours", 30)))
    merged_counts_pre_gate = dict(merged_counts)
    if gate_obj is None:
        gate_stats: Dict[str, object] = {"enabled": False, "file": str(gate_path), "probed": 0,
                                         "usable": 0, "unreachable": 0, "unprobed": 0,
                                         "dropped": 0, "usable_by_class": {},
                                         "generated_at": "", "source": ""}
    else:
        merged, gate_wrap = apply_gate(merged, gate_obj, gate_cfg)
        gate_stats = {"enabled": True, "file": str(gate_path), **gate_wrap["gate"]}
        merged_counts = category_counts(merged)

    # ---- 5. 裁剪 ----
    # 主人手投 = 人工确认过的源，优先级最高：一律强制保留（R4 白名单同权）。
    manual_forced_urls = tuple(e.url for e in manual_entries)
    trim_result = trim(
        merged,
        params,
        baseline_counts,
        history=history,
        whitelist_urls=tuple(whitelist_urls) + manual_forced_urls,
        whitelist_ids=whitelist_ids,
    )

    # ---- 5b. 凭证过滤（taskbook_cred_fix.md ③）----
    # 与闸门同一套「交替展开至稳定+词表」（cred_filter 单一实现）：命中凭证的
    # URL 一律丢弃并计数落日志（warnings → 运行报告 §7）。放在裁剪之后，白名单
    # forced 也带不回凭证 URL，保证产物里不再出现 `&amp%3BtxSecret=` 这类编码变形凭证。
    # 改动最小化，不重构。
    cred_kept, cred_dropped, cred_hits_detail = cred_filter.filter_entries(trim_result.kept)
    if cred_dropped:
        dropped_keys = {norm.url_key(u) for u, _ in cred_hits_detail}
        for entry in trim_result.kept:
            if entry.url_key in dropped_keys:
                stat = trim_result.stats.get(entry.category)
                if stat is not None:
                    stat.kept = max(0, stat.kept - 1)
        trim_result.kept = cred_kept
        trim_result.total_kept = len(cred_kept)
        for _url, _modes in cred_hits_detail:
            warnings.append(
                "凭证过滤丢弃（%s）：%s" % ("+".join(_modes), _url[:120])
            )
        # 计数落日志（独立文件，便于 grep 复核）。
        _atomic_write_text(
            out_dir / "logs" / f"cred-filter-{run_stamp}.json",
            json.dumps(
                {
                    "run": run_stamp,
                    "dropped": cred_dropped,
                    "hits": [
                        {"url": u, "modes": m} for u, m in cred_hits_detail
                    ],
                },
                ensure_ascii=False,
                indent=2,
            )
            + "\n",
        )

    # ---- 6. 产出 ----
    version = next_version(out_dir, baseline.version)
    generated_at = now_iso
    m3u_text = render_m3u(trim_result.kept)
    sub_text = render_subscription(baseline.subscription, version, generated_at)

    m3u_path = out_dir / "sources.m3u"
    sub_path = out_dir / "subscription.json"
    _atomic_write_text(m3u_path, m3u_text)
    _atomic_write_text(sub_path, sub_text)

    product_info = {}
    for name, path in (("sources.m3u", m3u_path), ("subscription.json", sub_path)):
        data = path.read_bytes()
        product_info[name] = {
            "path": str(path),
            "bytes": len(data),
            "sha256": sha256_bytes(data),
        }

    # ---- 7. 退出码（先算，报告里要写） ----
    bad = [r for r in source_results if r.status != "ok"]
    code_placeholder = 0
    if bad:
        code_placeholder = 3
    if trim_result.total_kept > int(params.hard_cap):
        code_placeholder = 4

    # ---- 8. 报告 + 日志 ----
    ctx = {
        "started": started,
        "now": generated_at,
        "repo_root": repo_root,
        "out_dir": out_dir,
        "baseline": baseline,
        "baseline_norm": baseline_norm,
        "baseline_counts": baseline_counts,
        "baseline_keys": baseline_keys,
        "sources": source_results,
        "merged": merged,
        "merged_counts": merged_counts,
        "merged_counts_pre_gate": merged_counts_pre_gate,
        "gate_stats": gate_stats,
        "merged_keys": merged_keys,
        "per_source_unique": per_source_unique,
        "net_new_total": net_new_total,
        "overlap_total": overlap_total,
        "network_union": network_union,
        "exit_code": code_placeholder,
        "trim": trim_result,
        "params": params,
        "manual_files": manual_files,
        "whitelist_urls": whitelist_urls,
        "whitelist_ids": whitelist_ids,
        "product_info": product_info,
        "warnings": warnings,
        "version": version,
        "history_used": bool(history),
        "offline": offline,
        "replay_dir": str(replay_dir) if replay_dir else "",
    }
    report_text = render_report(ctx)
    report_path = out_dir / "runs" / f"run-{run_stamp}.md"
    _atomic_write_text(report_path, report_text)

    fetch_log_path = out_dir / "logs" / f"fetch-{run_stamp}.json"
    _atomic_write_text(
        fetch_log_path,
        json.dumps(
            {
                "run": run_stamp,
                "generatedAt": generated_at,
                "sources": fetch_log,
                "manual_files": manual_files,
            },
            ensure_ascii=False,
            indent=2,
        )
        + "\n",
    )

    # ---- 8. 版本/状态落盘（下一轮幂等的输入） ----
    _atomic_write_text(
        state_dir / "last_run.json",
        json.dumps(
            {
                "version": version,
                "generatedAt": generated_at,
                "merged": trim_result.total_merged,
                "kept": trim_result.total_kept,
                "sources": {r.source_id: r.status for r in source_results},
            },
            ensure_ascii=False,
            indent=2,
        )
        + "\n",
    )

    return RunResult(
        exit_code=code_placeholder,
        report_path=report_path,
        out_dir=out_dir,
        version=version,
        generated_at=generated_at,
        sources=source_results,
        trim_result=trim_result,
        warnings=warnings,
        fatal="",
    )


# ---------------------------------------------------------------- 报告


def _fmt_bytes(value: int) -> str:
    return f"{int(value):,}B"


def _md_table(headers: Sequence[str], rows: Sequence[Sequence[object]]) -> List[str]:
    out = ["| " + " | ".join(headers) + " |", "|" + "|".join(["---"] * len(headers)) + "|"]
    for row in rows:
        out.append("| " + " | ".join("" if cell is None else str(cell) for cell in row) + " |")
    return out


def render_report(ctx: Mapping[str, object]) -> str:
    baseline: BaselineInfo = ctx["baseline"]  # type: ignore[assignment]
    baseline_norm: List[Entry] = ctx["baseline_norm"]  # type: ignore[assignment]
    baseline_counts: Dict[str, int] = ctx["baseline_counts"]  # type: ignore[assignment]
    trim_result: TrimResult = ctx["trim"]  # type: ignore[assignment]
    params: TrimParams = ctx["params"]  # type: ignore[assignment]
    sources: List[SourceResult] = ctx["sources"]  # type: ignore[assignment]
    warnings: List[str] = ctx["warnings"]  # type: ignore[assignment]
    products: Dict[str, Dict[str, object]] = ctx["product_info"]  # type: ignore[assignment]
    merged_counts: Dict[str, int] = ctx["merged_counts"]  # type: ignore[assignment]
    version = int(ctx["version"])  # type: ignore[arg-type]
    elapsed = time.time() - float(ctx["started"])  # type: ignore[arg-type]
    baseline_extinf = sum(1 for e in baseline.entries_raw)
    baseline_uniq = len(baseline_norm)

    lines: List[str] = []
    lines.append(f"# S1 收源运行报告 · {ctx['now']}")
    lines.append("")
    lines.append(
        f"- 仓库：`{ctx['repo_root']}`；产出目录：`{ctx['out_dir']}`"
    )
    lines.append(
        f"- 版本：`{version}`（现网基线 `{baseline.version}` 起 +1）；"
        f"generatedAt：`{ctx['now']}`；耗时：{elapsed:.1f}s"
    )
    lines.append(
        "- 口径：软上限 %d（告警/本轮目标）、硬上限 %d；分类 = 央视/卫视/地方/港澳台/其他。"
        % (params.soft_cap, params.hard_cap)
    )
    lines.append(
        "- 退出码：`%d`（0 全绿 / 3 有源失败或降级但已产出 / 4 致命）。"
        % int(ctx["exit_code"])  # type: ignore[arg-type]
    )
    lines.append(
        "- 输入指纹（任务书钉死）：报告 v1.1 = %s；验收口径 = %s；现网清单 = %d EXTINF / %d uniq。"
        % (
            REFERENCE["research_report"],
            REFERENCE["acceptance"],
            REFERENCE["baseline_extinf"],
            REFERENCE["baseline_uniq"],
        )
    )
    lines.append("")

    # ---- 输入 ----
    lines.append("## 1. 输入（现网基线，本地读取，不联网）")
    lines.append("")
    lines.extend(
        _md_table(
            ["文件", "字节数", "SHA-256", "EXTINF", "去重后", "频道(tvg-id)", "version"],
            [
                [
                    str(baseline.path),
                    _fmt_bytes(baseline.text_bytes),
                    baseline.sha256,
                    baseline_extinf,
                    baseline_uniq,
                    len({e.tvg_id for e in baseline.entries_raw if e.tvg_id}),
                    baseline.version,
                ]
            ],
        )
    )
    lines.append("")
    if baseline_uniq != int(REFERENCE["baseline_uniq"]):
        lines.append(
            f"> 注意：现网去重后 {baseline_uniq} 条 ≠ 任务书写死的 "
            f"{REFERENCE['baseline_uniq']} 条，输入可能已变化。"
        )
        lines.append("")

    # ---- 抓取 ----
    lines.append("## 2. 抓取层（curl --noproxy '*' -L，逐源记录）")
    lines.append("")
    rows = []
    for src in sources:
        age = f"{src.age_days:.1f}天" if src.age_days >= 0 else "-"
        rows.append(
            [
                src.source_id,
                src.role,
                src.status,
                src.http_code or "-",
                _fmt_bytes(src.nbytes) if src.nbytes else "-",
                (src.sha256[:16] + "…") if src.sha256 else "-",
                src.last_modified or "-",
                src.update_time or "-",
                age,
                src.fetched_at or "-",
                src.entries,
                src.uniq,
                src.error or "-",
            ]
        )
    lines.extend(
        _md_table(
            [
                "源", "角色", "状态", "HTTP", "字节数", "sha256(前16)",
                "Last-Modified", "清单内更新时间", "陈旧", "抓取时刻", "条目", "去重", "错误",
            ],
            rows,
        )
    )
    lines.append("")
    lines.append("网络要求：每一条抓取都带 `curl -sS --noproxy '*' -L`（雷556 / 雷554 / 雷589）；"
                 "命令行原文见同批 `logs/fetch-*.json` 的 `curl_cmd`。")
    lines.append("")
    for src in sources:
        if src.used_url and src.primary_url and src.used_url != src.primary_url:
            lines.append(
                f"- `{src.source_id}` 实际取数地址：`{src.used_url}`"
                f"（主地址 `{src.primary_url}` {src.status}）"
            )
    for src in sources:
        if src.notes:
            lines.append(f"- `{src.source_id}`：" + "；".join(src.notes))
    if any(src.status != "ok" for src in sources):
        lines.append("")
        lines.append("**失败/降级源**：")
        for src in sources:
            if src.status != "ok":
                lines.append(
                    f"- `{src.source_id}`（{src.status}）：{src.error or '已用备用地址/上次快照'}"
                )
    lines.append("")

    # ---- 去重 ----
    lines.append("## 3. 规范化与去重（URL 去 `http(s)://` 前缀，http/https 同 URL 折叠）")
    lines.append("")
    rows = []
    for src in sources:
        uniq = ctx["per_source_unique"].get(src.source_id, set())  # type: ignore[union-attr]
        rows.append([src.source_id, src.entries, len(uniq)])
    rows.append(["现网基线", baseline_extinf, baseline_uniq])
    rows.append(
        ["合并去重", "-", trim_result.total_merged]
    )
    lines.extend(_md_table(["来源", "解析条目", "去重 URL"], rows))
    lines.append("")
    lines.append(
        f"- 网络源（vbskycn + Guovin + iptv-org cn/zho）去重后：**{ctx['network_union']}** 条"
        f"（调研推荐组合基准 781，±5% 内）"
    )
    lines.append(
        f"- 新抓源与现网重叠：**{ctx['overlap_total']}** 条（调研基准 ≈99）；"
        f"净新增：**{ctx['net_new_total']}** 条（调研基准 {REFERENCE['net_new_reference']}）；"
        f"现网 + 净新增 = 合并去重：**{trim_result.total_merged}** 条"
        f"（调研基准 {REFERENCE['merged_reference']}）。"
    )
    lines.append(
        "- 跨次比较只比量级不比逐条：vbskycn 每 6h 重建、清单滚动（任务书风险 2），"
        "本报告的数字是**本次抓取时刻**的快照。"
    )
    lines.append("")

    # ---- 裁剪 ----
    gate_stats: Dict[str, object] = ctx.get("gate_stats") or {}  # type: ignore[assignment]
    pre_gate: Dict[str, int] = ctx.get("merged_counts_pre_gate") or {}  # type: ignore[assignment]
    if gate_stats.get("enabled"):
        ubc = gate_stats.get("usable_by_class") or {}
        lines.append("## 3b. 闸门（可达性 + 音频；判定来自 check_source_sla.py --gate-out，同口径）")
        lines.append("")
        lines.append(f"- 判定文件：`{gate_stats.get('file')}`（生成于 {gate_stats.get('generated_at')}，"
                     f"探测集 `{gate_stats.get('source')}`）")
        lines.append(f"- 探过 {gate_stats.get('probed')} 条：过闸可用 **{gate_stats.get('usable')}**、"
                     f"不可达 {gate_stats.get('unreachable')}、未探/音频没过 {gate_stats.get('unprobed')}；"
                     f"闸门删掉 {gate_stats.get('dropped')} 条冗余/死线")
        lines.append("- 每类过闸可用线数（裁池配额按这个算，不按原始候选数）："
                     + "、".join(f"{k} {v}" for k, v in sorted(ubc.items())))
        lines.append("- 闸门前候选条数：" + "、".join(f"{k} {v}" for k, v in sorted(pre_gate.items()))
                     + " → 闸门后裁前条数：" + "、".join(f"{k} {v}" for k, v in sorted(merged_counts.items())))
        lines.append("")
    lines.append("## 4. 裁池（分类配额 -> 类内可播率/冷启动均衡 -> 白名单）")
    lines.append("")
    lines.append(
        "- 本次裁法：%s"
        % (
            "有 S2 历史可播率输入，类内按可播率降序"
            if trim_result.history_used
            else "**无历史可播率（S2 未上线），按冷启动规则裁**：类内按频道轮转均衡、"
            "频次序由（能对上现网 tvg-id、非内网专用、源优先级、稳定散列）决定；"
            "**不是字典序、不是文件顺序**"
        )
    )
    lines.append(
        "- 白名单/主人手投：命中即保留（本次强制保留 %d 条）；强制条数占用配额，"
        "配额不够时以人工意图优先。" % trim_result.forced_kept
    )
    lines.append("")
    rows = []
    for cat in CATEGORIES:
        stat: ClassStat = trim_result.stats.get(cat) or ClassStat(category=cat)
        rows.append(
            [
                cat,
                stat.merged,
                stat.baseline,
                trim_result.quotas.get(cat, 0),
                stat.kept,
                stat.cut,
                f"{stat.cut_ratio:.1%}",
                f"{stat.merged_channels}→{stat.kept_channels}",
                stat.forced,
            ]
        )
    rows.append(
        [
            "**合计**",
            trim_result.total_merged,
            sum(baseline_counts.values()),
            sum(trim_result.quotas.values()),
            trim_result.total_kept,
            trim_result.cut,
            f"{trim_result.cut_ratio:.1%}",
            "-",
            trim_result.forced_kept,
        ]
    )
    lines.extend(
        _md_table(
            ["分类", "裁前(条)", "现网(条)", "配额", "裁后(条)", "裁掉", "裁掉%", "频道前→后", "白名单"],
            rows,
        )
    )
    lines.append("")
    for cat in CATEGORIES:
        stat = trim_result.stats.get(cat)
        if stat and stat.reason:
            lines.append(f"- **{cat} 类被裁超 50% 的书面理由**：{stat.reason}")
    if any((trim_result.stats.get(c) or ClassStat(category=c)).reason for c in CATEGORIES):
        lines.append("")

    # ---- 白名单验证明细 ----
    lines.append("## 5. 人工白名单 / 手投（命中即不裁）")
    lines.append("")
    wl_urls = list(ctx["whitelist_urls"])  # type: ignore[arg-type]
    wl_ids = list(ctx["whitelist_ids"])  # type: ignore[arg-type]
    lines.append(
        f"- 白名单条目：{len(wl_urls)} 条 URL + {len(wl_ids)} 条 tvg-id；"
        f"手投文件：{', '.join(ctx['manual_files']) or '无'}。"
    )
    if wl_urls or wl_ids:
        kept_keys = {e.url_key for e in trim_result.kept}
        kept_ids = {e.aligned_id for e in trim_result.kept}
        for value in wl_ids:
            hit = value in kept_ids or value in {norm.channel_key(x) for x in kept_ids if x}
            lines.append(f"- tvg-id `{value}`：{'✅ 保留' if hit else '❌ 未保留'}")
        for value in wl_urls:
            key = norm.url_key(value)
            lines.append(f"- url `{value}`：{'✅ 保留' if key in kept_keys else '❌ 未保留'}")
    lines.append("")

    # ---- 断言 ----
    lines.append("## 6. 硬约束断言")
    lines.append("")
    checks = []
    checks.append(
        ("合并后 ≤ 硬上限 %d" % params.hard_cap, trim_result.total_merged <= params.hard_cap)
    )
    checks.append(
        ("裁后 ≤ 软上限 %d" % params.soft_cap, trim_result.total_kept <= params.soft_cap)
    )
    local_kept = (trim_result.stats.get("地方") or ClassStat(category="地方")).kept
    checks.append(("地方台未被整类清空（裁后 > 0）", local_kept > 0))
    core_kept = sum(
        (trim_result.stats.get(c) or ClassStat(category=c)).kept for c in ("央视", "卫视")
    )
    core_base = sum(baseline_counts.get(c, 0) for c in ("央视", "卫视"))
    checks.append(("央视+卫视 不少于现网（%d）" % core_base, core_kept >= core_base))
    checks.append(
        (
            "裁后合计恰好到软上限（合并超线时）"
            if trim_result.total_merged > params.soft_cap
            else "合并未超软上限（无需裁）",
            (trim_result.total_kept == params.soft_cap)
            if trim_result.total_merged > params.soft_cap
            else True,
        )
    )
    quota_ok = True
    for cat in CATEGORIES:
        stat = trim_result.stats.get(cat) or ClassStat(category=cat)
        # 白名单/手投强制保留可以超出配额（人工意图优先），其余不得超过配额。
        if stat.kept > max(stat.quota, stat.forced):
            quota_ok = False
    checks.append(("按分类配额裁（各类裁后条数不超过配额）", quota_ok))
    checks.append(
        (
            "推荐组合 4 源去重与调研 781 同量级（±5%）",
            abs(int(ctx["network_union"]) - 781) <= int(781 * 0.05),  # type: ignore[arg-type]
        )
    )
    checks.append(
        (
            "新抓源与现网重叠与调研 99 同量级（±20%）",
            abs(int(ctx["overlap_total"]) - 99) <= int(99 * 0.20),  # type: ignore[arg-type]
        )
    )
    for label, ok in checks:
        lines.append(f"- {'PASS' if ok else 'FAIL'}：{label}")
    lines.append("")

    # ---- 失败源 / 告警 ----
    lines.append("## 7. 失败源与告警")
    lines.append("")
    if not warnings:
        lines.append("- 无。全部源正常。")
    else:
        for warning in warnings:
            lines.append(f"- ⚠️ {warning}")
    lines.append("")
    # Guovin 断更单独核
    for src in sources:
        if src.source_id == "guovin" and src.last_modified:
            lines.append(
                f"- Guovin 成品 `Last-Modified`：`{src.last_modified}`（补充池定位，**不得当主源活水**；"
                "按口径断更 >30 天在报告升级为告警）。"
            )
    lines.append("")

    # ---- 产出 ----
    lines.append("## 8. 产出（入库不下发；S1 不写 app/ 下发文件）")
    lines.append("")
    rows = [[name, info["path"], _fmt_bytes(int(info["bytes"])), info["sha256"]] for name, info in products.items()]
    lines.extend(_md_table(["文件", "路径", "字节数", "SHA-256"], rows))
    lines.append("")
    lines.append(
        "- `subscription.json`：`version` = %d（每次成功产出必 +1，内容相同也递增），"
        "`generatedAt` 已写；`categories.iptv.url` 指向库内 `lib://source-intake/sources.m3u`。" % version
    )
    lines.append(
        "- **epg 字段未改动**（仍为现网 `%s`）：该字段将由 S9 换成自建地址，S1 不碰。"
        % _read_epg(baseline.subscription)
    )
    lines.append(
        "- 幂等：同一批输入连跑两次，`sources.m3u` 逐字节相同；`subscription.json` "
        "只有 `version`/`generatedAt` 两行不同。"
    )
    lines.append(
        "- 契约提醒：`subscription.json` 的 `max_channels_per_group=60` **原样未动**；"
        "库内清单按 5 类分组后单类条数远超 60，S6 下发前需决定端上按「类」还是"
        "「细分分组」截断 —— S1 不擅自改端上契约。"
    )
    lines.append("")

    # ---- 被裁明细 ----
    lines.append("## 9. 被裁明细（抽样，证明不是字典序/顺序裁）")
    lines.append("")
    kept_keys = {e.url_key for e in trim_result.kept}
    merged: List[Entry] = ctx["merged"]  # type: ignore[assignment]
    for cat in CATEGORIES:
        cut = [e for e in merged if e.category == cat and e.url_key not in kept_keys]
        if not cut:
            continue
        sample = sorted(cut, key=lambda e: stable_hash(e.url_key))[:8]
        lines.append(
            f"- **{cat}** 被裁 {len(cut)} 条，首字母/文本顺序均不敏感，抽样："
            + "；".join(f"`{e.display_name or '?'}`（{e.url_key[:36]}…）" for e in sample)
        )
    lines.append("")

    # ---- 复现 ----
    lines.append("## 10. 复现命令")
    lines.append("")
    lines.append("```sh")
    lines.append(
        "python3 -m server.source_intake run --repo-root . --out server/source_intake/out"
    )
    lines.append("```")
    lines.append("")
    lines.append(f"- 离线模式（改用上次快照）：`--offline`；单源 404 演练：`--override-url <源id>=<坏地址>`。")
    lines.append("")
    return "\n".join(lines) + "\n"


def _read_epg(subscription: Mapping[str, object]) -> str:
    categories = subscription.get("categories")
    if isinstance(categories, dict):
        iptv = categories.get("iptv")
        if isinstance(iptv, dict):
            return str(iptv.get("epg") or "")
    return ""


__all__ = [
    "BaselineInfo",
    "REFERENCE",
    "RunResult",
    "build_specs",
    "dedupe",
    "load_json",
    "normalize_entries",
    "render_m3u",
    "render_report",
    "render_subscription",
    "run_pipeline",
]
