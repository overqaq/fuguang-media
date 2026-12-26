"""Item 18 + S2: channel-list delivery for `GET /v1/sources`.

The registry lives in the same SQLite file as the crowd reports (two extra
tables, `iptv_channels` / `iptv_streams`, plus import/probe audit tables).
The endpoint renders it into the client contract defined in the app's
`SourceContract` / `SourceParser`:

    {
      "version": <int>,
      "min_client_version": "0.4.3",
      "generatedAt": <unix seconds>,
      "region": {"province": ..., "carrier": ...},
      "categories": {"iptv": {"url", "mirrors", "epg", "channels": [
          {"id", "name", "group", "logo"?, "hot", "urls": [
              {"url", "source", "rank", "state", "retryAfterMs",
               "evidence"?: {"stage", "at", "fails"}}]}]}}
    }

S2 liveness contract (2026-12-09): fix pass 2026-12-09 14:50 UTC.

* Internal probe states are `alive`, `degraded`, `dead`, `frozen`.  Wire
  semantics (2026-12-09 evening revision): a single-view / single-round
  failure is emitted as the literal `degraded` (advice, never a hard skip)
  with `retryAfterMs <= 15 min`; only a >=2-view, M=2, 6 h-separated
  confirmation may emit `frozen` / `dead`.  The client hotfix
  (`overqaq/state-accept`, `SourceState.DEGRADED`) accepts the value and
  never consults `retryAfterMs` for DEGRADED; old strict clients must not be
  used against this payload until that hotfix is shipped.
* A probed stream carries a compact `evidence` object: the failure stage
  (`dns` / `tcp` / `http` / `playlist` / `segment` / `container`) or `ok`,
  the unix time of the last probe and the consecutive-failure count.  No
  free-form error text goes on the wire; the detail stays in SQLite.
* Within one channel `urls[]` is ordered alive first, then frozen, then
  dead, preserving the import rank order inside each bucket.  Dead sources
  stay in the payload (client-side skip via `retryAfterMs`), never deleted.
* `retryAfterMs` is the client-visible cool-down: 0 for alive, 5 min..6 h
  exponential for a degraded source, and 15 min..6 h for a confirmed
  dead/frozen entry.
* S2 fix state machine: success from any view -> `alive` immediately; a
  timeout/slow stage always -> `degraded`; a second hard failure must be at
  least 6 h after `first_fail_at` (rows store `first_fail_at` /
  `second_fail_at`); `dead`/`frozen` additionally need >=2 independent
  failing views (`dead_views` JSON).  The current single VPS view therefore
  never writes `dead`/`frozen`; legacy single-view rows are downgraded to
  `degraded` on the first run.
* `next_probe_at` is the server-side recheck deadline and is deliberately
  separate from the wire `retryAfterMs`: alive 6 h, degraded 5 min..3 h,
  dead 3 h (inside the 6 h SLA), frozen 2 h.
* `view_state_json` keeps per-view failure ledgers
  (`{"vps":{"first","second","fails","slow","lastProbe","nextProbe"}}`), so a
  vps probe and a future cn probe never share a failure clock or recheck
  deadline.  A success from any view still revives the row immediately.

Version strategy (see the delivery report for the full reasoning):
`version = 20260000 + crc32(canonical liveness projection) % 1231 + 1`.

* content-derived: any change to a channel/URL, `state`, `retryAfterMs` or
  evidence stage changes the number, so two fetches of an unchanged list
  always agree;
* the projection deliberately ignores `evidence.at` / `evidence.fails` so a
  quiet round that only refreshes timestamps does not churn the version;
* bounded: the client refuses `version > MAX_SUPPORTED_VERSION` (20261231 in
  the item 18 build), so the value must stay inside 20260001..20261231 until
  that ceiling is bumped with a client release;
* not used for ordering: `SourceVersionPolicy` only checks the 1..ceiling
  window, so the number does not have to increase monotonically.

Signing is the phase-two seam: when `CROWD_SOURCES_SIGN_KEY` is set the raw
body is signed with HMAC-SHA256 and returned as
`X-Fuguang-Signature: hmac-sha256=<hex>`, the header the client verifier
already understands.  With the key unset no header is emitted and the client
(empty key today) reports NOT_CONFIGURED instead of failing.
"""

from __future__ import annotations

import hashlib
import hmac
import json
import os
import sqlite3
import sys
import time
import zlib
from typing import Any, Callable, Dict, List, Optional, Tuple

from . import s4_regions, store

SIGNATURE_HEADER = "X-Fuguang-Signature"
SIGNATURE_PREFIX = "hmac-sha256="

# Unified multi-category source pipeline (Phase 2, 2026-12-26):
# Parallel category slots under top-level `categories`:
#   - iptv:  required base category (SQLite registry)
#   - vod:   active since Phase 1 (CROWD_VOD_SOURCES_PATH)
#   - music: active since Phase 2 (CROWD_MUSIC_SOURCES_PATH)
#   - manga: active since Phase 2 (CROWD_MANGA_SOURCES_PATH)
CATEGORY_SLOTS: Tuple[str, ...] = ("iptv", "vod", "music", "manga")
ENABLED_EXTRA_CATEGORIES: Tuple[str, ...] = ("vod", "music", "manga")
VOD_SOURCES_PATH_DEFAULT = "/opt/crowd-latency/data/vod_sources.json"
MUSIC_SOURCES_PATH_DEFAULT = "/opt/crowd-latency/data/music_sources.json"
MANGA_SOURCES_PATH_DEFAULT = "/opt/crowd-latency/data/manga_sources.json"
_VOD_META_KEYS = frozenset(("vod_version", "min_client_version", "generated_at"))
_MUSIC_META_KEYS = frozenset(("music_version", "min_client_version", "generated_at", "generatedAt"))
_MANGA_META_KEYS = frozenset(("manga_version", "min_client_version", "generated_at"))

# Client build that ships the item 18 loader.  The gate compares dotted
# versions, so a build with 0.4.3 accepts this document.
MIN_CLIENT_VERSION = os.environ.get("CROWD_SOURCES_MIN_CLIENT", "0.4.3")

# Empty means "phase two not delivered yet": no signature header.
SIGN_KEY = os.environ.get("CROWD_SOURCES_SIGN_KEY", "")

# The bundled M3U keeps being the payload for playback; the server only owns
# the channel/URL registry (item 18 scope).
DEFAULT_M3U = "asset://iptv/cn_prefiltered.m3u"
DEFAULT_EPG = os.environ.get("CROWD_DEFAULT_EPG", "https://api.example.com/epg/index.json")

# version ceiling window: MAX_SUPPORTED_VERSION (20261231) - 20260000.
_VERSION_BASE = 20260000
_VERSION_SPAN = 1231

# Wire semantics (2026-12-09 evening): degraded is a first-class wire state.
# It is advice (deprioritised, never a hard skip); only dual-view M=2 6h
# confirmation may become frozen/dead.  The client hotfix accepts it.
_WIRE_STATE = {
    "alive": "alive",
    "degraded": "degraded",
    "frozen": "frozen",
    "dead": "dead",
}
_STATE_ORDER = {"alive": 0, "degraded": 1, "frozen": 2, "dead": 3}
# Single-view / single-round advice must never look like a 2 h/6 h ban.
DEGRADED_MAX_RETRY_MS = 15 * 60 * 1000
WIRE_STATES = frozenset(("alive", "degraded", "frozen", "dead"))

SCHEMA = """
CREATE TABLE IF NOT EXISTS iptv_channels (
    id          TEXT PRIMARY KEY,
    name        TEXT NOT NULL,
    group_name  TEXT NOT NULL DEFAULT '',
    logo        TEXT,
    hot         INTEGER NOT NULL DEFAULT 0,
    ord         INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS iptv_streams (
    channel_id     TEXT NOT NULL,
    url            TEXT NOT NULL,
    source         TEXT NOT NULL DEFAULT 'iptv',
    rank           INTEGER NOT NULL DEFAULT 1,
    state          TEXT NOT NULL DEFAULT 'alive',
    retry_after_ms INTEGER NOT NULL DEFAULT 0,
    headers_json   TEXT,
    ord            INTEGER NOT NULL,
    fail_count     INTEGER NOT NULL DEFAULT 0,
    last_probe_at  INTEGER NOT NULL DEFAULT 0,
    last_ok_at     INTEGER NOT NULL DEFAULT 0,
    evidence_stage TEXT,
    evidence_detail TEXT,
    evidence_at    INTEGER NOT NULL DEFAULT 0,
    -- S2 fix: M=2 needs a wall-clock separation, not just a round counter.
    first_fail_at  INTEGER NOT NULL DEFAULT 0,
    second_fail_at INTEGER NOT NULL DEFAULT 0,
    -- JSON array of independent view ids that observed a hard failure.
    dead_views     TEXT NOT NULL DEFAULT '[]',
    -- Server-side recheck deadline (independent of the wire retryAfterMs).
    next_probe_at  INTEGER NOT NULL DEFAULT 0,
    -- Per-view failure/recheck ledger:
    -- {"vps": {"first","second","fails","slow","lastProbe","nextProbe"}}
    view_state_json TEXT NOT NULL DEFAULT '{}',
    PRIMARY KEY (channel_id, url)
);
CREATE INDEX IF NOT EXISTS idx_iptv_streams_channel
    ON iptv_streams (channel_id, ord);
-- Audit trail: one row per M3U import (sha256 keeps re-runs idempotent).
CREATE TABLE IF NOT EXISTS source_lists (
    m3u_sha256    TEXT PRIMARY KEY,
    version       INTEGER NOT NULL,
    imported_at   INTEGER NOT NULL,
    channel_count INTEGER NOT NULL,
    stream_count  INTEGER NOT NULL
);
-- S2: one row per completed probe round (the probe tool writes here).
CREATE TABLE IF NOT EXISTS probe_rounds (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    started_at  INTEGER NOT NULL,
    finished_at INTEGER NOT NULL,
    duration_ms INTEGER NOT NULL,
    probed      INTEGER NOT NULL DEFAULT 0,
    alive       INTEGER NOT NULL DEFAULT 0,
    degraded    INTEGER NOT NULL DEFAULT 0,
    dead        INTEGER NOT NULL DEFAULT 0,
    frozen      INTEGER NOT NULL DEFAULT 0,
    failed      INTEGER NOT NULL DEFAULT 0,
    peak_rss_kb INTEGER NOT NULL DEFAULT 0,
    budget_hit  INTEGER NOT NULL DEFAULT 0,
    version     INTEGER NOT NULL DEFAULT 0,
    payload_sha256 TEXT NOT NULL DEFAULT '',
    payload_bytes  INTEGER NOT NULL DEFAULT 0,
    timeout_count  INTEGER NOT NULL DEFAULT 0,
    revived        INTEGER NOT NULL DEFAULT 0,
    downgraded     INTEGER NOT NULL DEFAULT 0,
    dead_written   INTEGER NOT NULL DEFAULT 0,
    version_before INTEGER NOT NULL DEFAULT 0,
    hosts          INTEGER NOT NULL DEFAULT 0,
    host_max_inflight INTEGER NOT NULL DEFAULT 0,
    min_host_gap_ms INTEGER NOT NULL DEFAULT 0,
    note        TEXT
);
-- S2 mainland probe: per-view raw result audit (one row per POSTed result).
-- The authoritative per-view state remains iptv_streams.view_state_json.
CREATE TABLE IF NOT EXISTS probe_view_results (
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    view         TEXT NOT NULL,
    channel_id   TEXT NOT NULL,
    url          TEXT NOT NULL,
    ok           INTEGER NOT NULL,
    stage        TEXT NOT NULL,
    slow         INTEGER NOT NULL DEFAULT 0,
    elapsed_ms   INTEGER NOT NULL,
    playlist_ms  INTEGER NOT NULL DEFAULT 0,
    segment_ms   INTEGER NOT NULL DEFAULT 0,
    container_ms INTEGER NOT NULL DEFAULT 0,
    error        TEXT,
    created_at   INTEGER NOT NULL,
    -- Evidence-only first-segment bitrate fields (task book 2026-12-11).
    -- NULL means "not measured" (no segment fetched / no EXTINF); never 0.
    seg_duration_s REAL,
    bitrate_kbps   INTEGER
);
CREATE INDEX IF NOT EXISTS idx_probe_view_results_view_created
    ON probe_view_results (view, created_at);
"""

# Columns added by S2.  Existing deployments are migrated in place; the
# importer preserves these values across a forced re-import.
PROBE_COLUMNS = (
    ("fail_count", "INTEGER NOT NULL DEFAULT 0"),
    ("last_probe_at", "INTEGER NOT NULL DEFAULT 0"),
    ("last_ok_at", "INTEGER NOT NULL DEFAULT 0"),
    ("evidence_stage", "TEXT"),
    ("evidence_detail", "TEXT"),
    ("evidence_at", "INTEGER NOT NULL DEFAULT 0"),
    # S2 fix: time separation + independent views + server recheck deadline.
    ("first_fail_at", "INTEGER NOT NULL DEFAULT 0"),
    ("second_fail_at", "INTEGER NOT NULL DEFAULT 0"),
    ("dead_views", "TEXT NOT NULL DEFAULT '[]'"),
    ("next_probe_at", "INTEGER NOT NULL DEFAULT 0"),
    ("view_state_json", "TEXT NOT NULL DEFAULT '{}'"),
)
PROBE_VIEW_RESULT_COLUMNS = (
    # Evidence-only first-segment bitrate fields (task book 2026-12-11):
    # additive ALTER on an existing DB; NULL = not measured, never 0.
    ("seg_duration_s", "REAL"),
    ("bitrate_kbps", "INTEGER"),
)
PROBE_ROUND_COLUMNS = (
    ("version", "INTEGER NOT NULL DEFAULT 0"),
    ("payload_sha256", "TEXT NOT NULL DEFAULT ''"),
    ("payload_bytes", "INTEGER NOT NULL DEFAULT 0"),
    # S2 fix audit counters: prove timeouts, revivals and the single-view
    # dead guard round by round.
    ("timeout_count", "INTEGER NOT NULL DEFAULT 0"),
    ("revived", "INTEGER NOT NULL DEFAULT 0"),
    ("downgraded", "INTEGER NOT NULL DEFAULT 0"),
    ("dead_written", "INTEGER NOT NULL DEFAULT 0"),
    ("version_before", "INTEGER NOT NULL DEFAULT 0"),
    ("hosts", "INTEGER NOT NULL DEFAULT 0"),
    ("host_max_inflight", "INTEGER NOT NULL DEFAULT 0"),
    ("min_host_gap_ms", "INTEGER NOT NULL DEFAULT 0"),
)

# Migration defaults, kept in sync with tools/liveness_probe.py.  They are
# only used to backfill rows created by the pre-fix deployment.
_BACKFILL_RECHECK = {
    "alive": 6 * 3600,
    "degraded": 5 * 60,
    "dead": 3 * 3600,
    "frozen": 2 * 3600,
}


def connect() -> sqlite3.Connection:
    return store.connect()


def _add_columns(
    conn: sqlite3.Connection,
    table: str,
    columns: Tuple[Tuple[str, str], ...],
) -> None:
    existing = {
        str(row[1])
        for row in conn.execute(f"PRAGMA table_info({table})").fetchall()
    }
    for name, ddl in columns:
        if name not in existing:
            conn.execute(f"ALTER TABLE {table} ADD COLUMN {name} {ddl}")


def _backfill_schedule(conn: sqlite3.Connection) -> None:
    """Backfill the S2-fix columns for a database created before the fix.

    `next_probe_at` is the server's own recheck deadline; it is deliberately
    separate from the wire `retryAfterMs` so a 15 min client cool-down does
    not turn into a probe storm.  For legacy rows the deadline is derived
    from the last probe and the per-state interval.  Rows never probed stay
    at 0 (= due now).  The updates are idempotent because a non-zero
    `next_probe_at` is never touched again.
    """
    # Only rows from the pre-view-ledger deployment are backfilled.  A row
    # with a non-empty view_state_json already has authoritative per-view
    # first/second/nextProbe values; touching them here would let a slow-only
    # failure inherit a hard-failure timestamp (and break "slow never starts
    # the 6 h clock").
    conn.execute(
        "UPDATE iptv_streams SET first_fail_at = last_probe_at"
        " WHERE fail_count > 0 AND first_fail_at = 0 AND last_probe_at > 0"
        " AND view_state_json = '{}'"
    )
    for state, seconds in _BACKFILL_RECHECK.items():
        conn.execute(
            "UPDATE iptv_streams SET next_probe_at = last_probe_at + ?"
            " WHERE next_probe_at = 0 AND last_probe_at > 0 AND state = ?"
            " AND view_state_json = '{}'",
            (seconds, state),
        )
    # Any unknown/legacy state that has been probed is due immediately.
    conn.execute(
        "UPDATE iptv_streams SET next_probe_at = last_probe_at"
        " WHERE next_probe_at = 0 AND last_probe_at > 0"
        " AND view_state_json = '{}'"
    )


def _migrate(conn: sqlite3.Connection) -> None:
    """Add the S2 columns to a database created by the item 18 build."""
    _add_columns(conn, "iptv_streams", PROBE_COLUMNS)
    _add_columns(conn, "probe_rounds", PROBE_ROUND_COLUMNS)
    _add_columns(conn, "probe_view_results", PROBE_VIEW_RESULT_COLUMNS)
    _backfill_schedule(conn)


def init_db() -> None:
    conn = connect()
    try:
        conn.executescript(SCHEMA)
        _migrate(conn)
        s4_regions.ensure_schema(conn)
    finally:
        conn.close()


def canonical_json(value: Any) -> str:
    """Stable serialisation: key order fixed, no stray whitespace."""
    return json.dumps(
        value, ensure_ascii=False, separators=(",", ":"), sort_keys=True
    )


def _version_projection(channels: List[Dict[str, Any]]) -> List[Dict[str, Any]]:
    """Deterministic, timestamp-free view used only for the version hash.

    The projection is byte-identical to the pre-S2 canonical channels JSON
    for streams that have never been probed, so deploying this code alone
    does not bump the version.  A probed stream contributes only its evidence
    *stage*: state / retry changes and a changed failure stage bump the
    version; the per-round evidence timestamp and failure counter do not.
    """
    projected: List[Dict[str, Any]] = []
    for channel in channels:
        base = {
            key: value for key, value in channel.items() if key != "urls"
        }
        urls = []
        for entry in channel.get("urls", []):
            item = {
                key: value for key, value in entry.items() if key != "evidence"
            }
            evidence = entry.get("evidence")
            if evidence:
                item["evidence"] = {"stage": evidence.get("stage", "")}
            urls.append(item)
        base["urls"] = urls
        projected.append(base)
    return projected


def _load_vod_category() -> Tuple[Optional[Dict[str, Any]], int]:
    """Load the `categories.vod` block from the shared VOD source manifest.

    Uses the same `CROWD_VOD_SOURCES_PATH` file as `/v1/vod/sources` (single
    source of truth).  Gracefully returns (None, 0) when missing or unreadable
    so an absent VOD file never takes down IPTV delivery.
    """
    path = os.environ.get("CROWD_VOD_SOURCES_PATH", VOD_SOURCES_PATH_DEFAULT)
    if not path or not os.path.isfile(path):
        return None, 0
    try:
        with open(path, "r", encoding="utf-8") as handle:
            config = json.load(handle)
        if not isinstance(config, dict):
            raise ValueError("vod config must be a JSON object")
        raw_vod = config.get("vod")
        if raw_vod is None:
            raw_vod = {
                key: value
                for key, value in config.items()
                if key not in _VOD_META_KEYS
            }
        if not isinstance(raw_vod, dict) or not raw_vod.get("sources"):
            raise ValueError("vod sources missing or empty")
        vod = json.loads(json.dumps(raw_vod))
        if config.get("vod_version") is not None:
            vod["vod_version"] = int(config["vod_version"])
        gen_raw = config.get("generated_at")
        if isinstance(gen_raw, (int, float)) and gen_raw > 0:
            generated_at = int(gen_raw)
        else:
            generated_at = int(os.path.getmtime(path))
        return vod, generated_at
    except Exception as exc:  # noqa: BLE001 - degrade gracefully, never break iptv
        print(
            f"VOD_CATEGORY_SKIP path={path} err={exc.__class__.__name__}: {exc}",
            file=sys.stderr,
            flush=True,
        )
        return None, 0


def _load_music_category() -> Tuple[Optional[Dict[str, Any]], int]:
    """Load the `categories.music` block from the shared music manifest."""
    path = os.environ.get("CROWD_MUSIC_SOURCES_PATH", MUSIC_SOURCES_PATH_DEFAULT)
    if not path or not os.path.isfile(path):
        return None, 0
    try:
        with open(path, "r", encoding="utf-8") as handle:
            config = json.load(handle)
        if not isinstance(config, dict):
            raise ValueError("music config must be a JSON object")
        raw_music = config.get("music")
        if raw_music is None:
            raw_music = (config.get("categories") or {}).get("music")
        if raw_music is None:
            raw_music = {
                key: value for key, value in config.items() if key not in _MUSIC_META_KEYS
            }
        if not isinstance(raw_music, dict) or not raw_music.get("sources"):
            raise ValueError("music sources missing or empty")
        music = json.loads(json.dumps(raw_music))
        if config.get("music_version") is not None:
            try:
                music["music_version"] = int(config["music_version"])
            except (TypeError, ValueError):
                music["music_version"] = str(config["music_version"])
        gen_raw = config.get("generated_at") or config.get("generatedAt")
        if isinstance(gen_raw, (int, float)) and gen_raw > 0:
            generated_at = int(gen_raw)
        else:
            generated_at = int(os.path.getmtime(path))
        return music, generated_at
    except Exception as exc:  # noqa: BLE001 - degrade gracefully, never break iptv/vod
        print(
            f"MUSIC_CATEGORY_SKIP path={path} err={exc.__class__.__name__}: {exc}",
            file=sys.stderr,
            flush=True,
        )
        return None, 0


def _load_manga_category() -> Tuple[Optional[Dict[str, Any]], int]:
    """Load the `categories.manga` block from the shared manga manifest."""
    path = os.environ.get("CROWD_MANGA_SOURCES_PATH", MANGA_SOURCES_PATH_DEFAULT)
    if not path or not os.path.isfile(path):
        return None, 0
    try:
        with open(path, "r", encoding="utf-8") as handle:
            config = json.load(handle)
        if not isinstance(config, dict):
            raise ValueError("manga config must be a JSON object")
        raw_manga = config.get("manga")
        if raw_manga is None:
            raw_manga = (config.get("categories") or {}).get("manga")
        if raw_manga is None:
            raw_manga = {
                key: value for key, value in config.items() if key not in _MANGA_META_KEYS
            }
        if not isinstance(raw_manga, dict) or not raw_manga.get("sources"):
            raise ValueError("manga sources missing or empty")
        manga = json.loads(json.dumps(raw_manga))
        if config.get("manga_version") is not None:
            try:
                manga["manga_version"] = int(config["manga_version"])
            except (TypeError, ValueError):
                manga["manga_version"] = str(config["manga_version"])
        gen_raw = config.get("generated_at") or config.get("generatedAt")
        if isinstance(gen_raw, (int, float)) and gen_raw > 0:
            generated_at = int(gen_raw)
        else:
            generated_at = int(os.path.getmtime(path))
        return manga, generated_at
    except Exception as exc:  # noqa: BLE001 - degrade gracefully, never break iptv/vod
        print(
            f"MANGA_CATEGORY_SKIP path={path} err={exc.__class__.__name__}: {exc}",
            file=sys.stderr,
            flush=True,
        )
        return None, 0


# Extensible registry of non-IPTV parallel category loaders.
_EXTRA_CATEGORY_LOADERS: Dict[
    str, Callable[[], Tuple[Optional[Dict[str, Any]], int]]
] = {
    "vod": _load_vod_category,
    "music": _load_music_category,
    "manga": _load_manga_category,
}


def _load_extra_categories() -> Tuple[Dict[str, Dict[str, Any]], int]:
    """Load all enabled extra categories under `categories`."""
    extra: Dict[str, Dict[str, Any]] = {}
    max_generated_at = 0
    for name in ENABLED_EXTRA_CATEGORIES:
        loader = _EXTRA_CATEGORY_LOADERS.get(name)
        if loader is None:
            continue
        block, gen_at = loader()
        if block is not None:
            extra[name] = block
            if gen_at > max_generated_at:
                max_generated_at = gen_at
    return extra, max_generated_at


def _version_projection_category(block: Dict[str, Any]) -> Dict[str, Any]:
    """Timestamp-free projection for vod/music/manga so quiet refreshes do not churn version."""
    projected = json.loads(json.dumps(block))
    projected.pop("generated_at", None)
    projected.pop("generatedAt", None)
    projected.pop("probed_at", None)
    for src in projected.get("sources") or []:
        if not isinstance(src, dict):
            continue
        src.pop("measured_at", None)
        for u in src.get("urls") or []:
            if isinstance(u, dict) and isinstance(u.get("evidence"), dict):
                u["evidence"].pop("at", None)
    return projected


def version_for_channels(
    channels: List[Dict[str, Any]],
    extra_categories: Optional[Dict[str, Dict[str, Any]]] = None,
) -> int:
    if extra_categories:
        proj: Dict[str, Any] = {"iptv": _version_projection(channels)}
        for cat_name in sorted(extra_categories):
            proj[cat_name] = _version_projection_category(extra_categories[cat_name])
        raw = canonical_json(proj).encode("utf-8")
    else:
        raw = canonical_json(_version_projection(channels)).encode("utf-8")
    digest = zlib.crc32(raw) & 0xFFFFFFFF
    return _VERSION_BASE + (digest % _VERSION_SPAN) + 1


def registry_version(conn: sqlite3.Connection) -> int:
    """Version of the registry currently stored (same input the endpoint uses)."""
    extra, _ = _load_extra_categories()
    return version_for_channels(_load_channels(conn), extra or None)


def _evidence_for(row: Tuple[Any, ...]) -> Optional[Dict[str, Any]]:
    """Build the compact wire evidence object for one stream row.

    Row order (see `_load_channels`): state, fail_count, last_probe_at,
    evidence_stage, evidence_at are at offsets 4, 8, 9, 11, 12.
    """
    last_probe_at = int(row[9] or 0)
    if last_probe_at <= 0:
        return None
    state = str(row[4] or "alive")
    stage = str(row[11] or ("ok" if state == "alive" else "unknown"))
    return {
        "stage": stage,
        "at": int(row[12] or last_probe_at),
        "fails": int(row[8] or 0),
    }


def _load_channels(
    conn: sqlite3.Connection,
    province: str = "",
    carrier: str = "",
    mode: str = "off",
) -> List[Dict[str, Any]]:
    """Rebuild the wire channel list from the two registry tables.

    Under `S4_TWO_VIEW=on` the existing `state`/`retryAfterMs` pair is replaced
    by the two-dimensional consensus (dead global / frozen only in the
    example province x telecom cell / degraded elsewhere).  No field is added or removed;
    `off` and `shadow` keep the legacy values byte-for-byte.
    """
    channel_rows = conn.execute(
        "SELECT id, name, group_name, logo, hot, ord FROM iptv_channels"
        " ORDER BY ord"
    ).fetchall()
    stream_rows = conn.execute(
        "SELECT channel_id, url, source, rank, state, retry_after_ms,"
        " headers_json, ord, fail_count, last_probe_at, last_ok_at,"
        " evidence_stage, evidence_at, last_ok_at, view_state_json"
        " FROM iptv_streams"
        " ORDER BY channel_id, ord"
    ).fetchall()
    by_channel: Dict[str, List[Tuple[int, Dict[str, Any]]]] = {}
    for row in stream_rows:
        raw_state = str(row[4] or "alive")
        wire_state = _WIRE_STATE.get(raw_state, "alive")
        retry_after_ms = int(row[5] or 0)
        if mode == "on":
            wire_state, retry_after_ms = s4_regions.render_state(
                conn,
                str(row[0]),
                str(row[1]),
                province,
                carrier,
                raw_state,
                retry_after_ms,
                int(row[13] or 0),
                row[14],
            )
        if wire_state == "degraded":
            # Advice only: keep the client-side cool-down short even if an
            # older row still carries a 30 min/2 h degraded value.
            retry_after_ms = min(retry_after_ms, DEGRADED_MAX_RETRY_MS)
        entry: Dict[str, Any] = {
            "url": row[1],
            "source": row[2] or "iptv",
            "rank": int(row[3]) if row[3] else 1,
            "state": wire_state,
            "retryAfterMs": retry_after_ms,
        }
        headers = None
        if row[6]:
            try:
                loaded = json.loads(row[6])
                if isinstance(loaded, dict) and loaded:
                    headers = loaded
            except (TypeError, ValueError):
                headers = None
        if headers:
            entry["headers"] = headers
        evidence = _evidence_for(row)
        if evidence:
            entry["evidence"] = evidence
        order = (int(row[7]), entry)
        by_channel.setdefault(row[0], []).append(order)

    channels: List[Dict[str, Any]] = []
    for row in channel_rows:
        ordered = by_channel.get(row[0])
        if not ordered:
            # A channel with no URL would be rejected by the client's strict
            # parser (all-or-nothing), so it must not reach the wire.
            continue
        # S2 wire order: alive -> degraded -> frozen -> dead.  Degraded is
        # deprioritised advice; frozen/dead are the only states that can be a
        # hard skip, and they stay last in the same channel.
        ordered.sort(
            key=lambda item: (
                _STATE_ORDER.get(str(item[1].get("state")), 9),
                item[0],
            )
        )
        urls = [entry for _, entry in ordered]
        channel: Dict[str, Any] = {
            "id": row[0],
            "name": row[1],
            "group": row[2] or "",
            "hot": bool(row[4]),
            "urls": urls,
        }
        if row[3]:
            channel["logo"] = row[3]
        channels.append(channel)
    return channels


def _last_import_at(conn: sqlite3.Connection) -> int:
    row = conn.execute("SELECT MAX(imported_at) FROM source_lists").fetchone()
    return int(row[0]) if row and row[0] else 0


def validate_wire_document(document: Dict[str, Any]) -> None:
    """Hard schema guard before a payload is serialized.

    This is the authoritative wire cap, not just a serializer convenience:
    a degraded entry with retryAfterMs > 15 min is a schema violation and
    raises instead of reaching a client.  The same guard checks the state
    enum, non-negative retry values, alive retry=0, and the version window.
    """
    version = document.get("version")
    if not isinstance(version, int) or not (1 <= version <= 20261231):
        raise ValueError(f"wire version out of range: {version!r}")
    categories = document.get("categories")
    if not isinstance(categories, dict):
        raise ValueError("wire document missing categories object")
    unknown_cats = [k for k in categories if k not in CATEGORY_SLOTS]
    if unknown_cats:
        raise ValueError(f"wire document has unsupported categories: {unknown_cats!r}")
    try:
        channels = categories["iptv"]["channels"]
    except (KeyError, TypeError):
        raise ValueError("wire document missing categories.iptv.channels")
    if not isinstance(channels, list) or not channels:
        raise ValueError("wire channels must be a non-empty list")
    for channel in channels:
        if not isinstance(channel, dict):
            raise ValueError("wire channel is not an object")
        for entry in channel.get("urls") or []:
            state = entry.get("state")
            if state not in WIRE_STATES:
                raise ValueError(f"wire state invalid: {state!r}")
            retry = entry.get("retryAfterMs")
            if not isinstance(retry, int) or retry < 0:
                raise ValueError(f"wire retryAfterMs invalid: {retry!r}")
            if state == "alive" and retry != 0:
                raise ValueError("alive wire entry must have retryAfterMs=0")
            if state == "degraded" and retry > DEGRADED_MAX_RETRY_MS:
                raise ValueError(
                    "degraded wire retryAfterMs exceeds 900000: "
                    f"{retry}"
                )
    if "vod" in categories:
        vod = categories["vod"]
        if not isinstance(vod, dict):
            raise ValueError("wire categories.vod must be an object")
        vod_sources = vod.get("sources")
        if not isinstance(vod_sources, list) or not vod_sources:
            raise ValueError("wire categories.vod.sources must be a non-empty list")
        seen_vod_ids: set = set()
        for src in vod_sources:
            if not isinstance(src, dict):
                raise ValueError("wire vod source is not an object")
            sid = str(src.get("id") or "").strip()
            if not sid:
                raise ValueError("wire vod source missing id")
            if sid.lower() in seen_vod_ids:
                raise ValueError(f"wire vod duplicate source id: {sid!r}")
            seen_vod_ids.add(sid.lower())
            api_base = str(src.get("api_base") or "").strip()
            urls = src.get("urls")
            if not api_base and not (isinstance(urls, list) and urls):
                raise ValueError(f"wire vod source {sid!r} missing api_base/urls")
    if "music" in categories:
        music = categories["music"]
        if not isinstance(music, dict):
            raise ValueError("wire categories.music must be an object")
        music_sources = music.get("sources")
        if not isinstance(music_sources, list) or not music_sources:
            raise ValueError("wire categories.music.sources must be a non-empty list")
        seen_music_ids: set = set()
        for src in music_sources:
            if not isinstance(src, dict):
                raise ValueError("wire music source is not an object")
            sid = str(src.get("id") or "").strip()
            if not sid:
                raise ValueError("wire music source missing id")
            if sid.lower() in seen_music_ids:
                raise ValueError(f"wire music duplicate source id: {sid!r}")
            seen_music_ids.add(sid.lower())
            base = str(src.get("base") or "").strip()
            urls = src.get("urls")
            if not base and not (isinstance(urls, list) and urls):
                raise ValueError(f"wire music source {sid!r} missing base/urls")
    if "manga" in categories:
        manga = categories["manga"]
        if not isinstance(manga, dict):
            raise ValueError("wire categories.manga must be an object")
        manga_sources = manga.get("sources")
        if not isinstance(manga_sources, list) or not manga_sources:
            raise ValueError("wire categories.manga.sources must be a non-empty list")
        seen_manga_ids: set = set()
        for src in manga_sources:
            if not isinstance(src, dict):
                raise ValueError("wire manga source is not an object")
            sid = str(src.get("id") or "").strip()
            if not sid:
                raise ValueError("wire manga source missing id")
            if sid.lower() in seen_manga_ids:
                raise ValueError(f"wire manga duplicate source id: {sid!r}")
            seen_manga_ids.add(sid.lower())
            api_base = str(src.get("api_base") or "").strip()
            urls = src.get("urls")
            if not api_base and not (isinstance(urls, list) and urls):
                raise ValueError(f"wire manga source {sid!r} missing api_base/urls")


def build_payload_with_meta(
    province: str, carrier: str
) -> Tuple[bytes, int, int, Dict[str, Any]]:
    """Return (body bytes, version, channel count, meta) for one region view."""
    mode = s4_regions.current_mode()
    conn = connect()
    try:
        channels = _load_channels(conn, province, carrier, mode)
        generated_at = _last_import_at(conn)
    finally:
        conn.close()
    if not channels:
        raise LookupError("source registry is empty")

    extra_categories, extra_generated_at = _load_extra_categories()
    if extra_generated_at > generated_at:
        generated_at = extra_generated_at

    version = version_for_channels(channels, extra_categories or None)
    categories: Dict[str, Any] = {
        "iptv": {
            "url": DEFAULT_M3U,
            "mirrors": [],
            "epg": DEFAULT_EPG,
            "channels": channels,
        }
    }
    for cat_name in CATEGORY_SLOTS:
        if cat_name != "iptv" and cat_name in extra_categories:
            categories[cat_name] = extra_categories[cat_name]

    document: Dict[str, Any] = {
        "version": version,
        "min_client_version": MIN_CLIENT_VERSION,
        "generatedAt": generated_at,
        "region": {"province": province, "carrier": carrier},
        "categories": categories,
    }
    validate_wire_document(document)
    body = canonical_json(document).encode("utf-8")
    meta: Dict[str, Any] = {
        "categories": list(categories.keys()),
        "vod_sources": len((categories.get("vod") or {}).get("sources") or []),
        "music_sources": len((categories.get("music") or {}).get("sources") or []),
        "music_scripts": len((categories.get("music") or {}).get("scripts") or []),
        "manga_sources": len((categories.get("manga") or {}).get("sources") or []),
    }
    return body, version, len(channels), meta


def build_payload(province: str, carrier: str) -> Tuple[bytes, int, int]:
    """Return (body bytes, version, channel count) for one region view."""
    body, version, channel_count, _ = build_payload_with_meta(province, carrier)
    return body, version, channel_count


def sign_body(body: bytes) -> Optional[str]:
    """Phase-two signature header; None while no shared key is configured."""
    if not SIGN_KEY:
        return None
    digest = hmac.new(SIGN_KEY.encode("utf-8"), body, hashlib.sha256).hexdigest()
    return SIGNATURE_PREFIX + digest
