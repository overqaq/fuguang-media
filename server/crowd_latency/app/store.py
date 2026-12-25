"""SQLite storage for crowd latency reports.

Privacy red line: the only persisted columns are the five report fields
(province, carrier, source_id, latency_ms, ts).  No IP, no user agent, no
device id, no headers are ever written.
"""

from __future__ import annotations

import os
import sqlite3
import time
from typing import Iterable, List, Optional, Sequence, Tuple

DEFAULT_DB = os.path.join(
    os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "data", "reports.db"
)

SCHEMA = """
CREATE TABLE IF NOT EXISTS reports (
    province   TEXT    NOT NULL,
    carrier    TEXT    NOT NULL,
    source_id  TEXT    NOT NULL,
    latency_ms INTEGER NOT NULL,
    ts         INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_reports_region_ts
    ON reports (province, carrier, ts);
"""

_row_type = Tuple[str, int, int]


def db_path() -> str:
    """Resolve the DB path at call time so tests / systemd env can override it."""
    return os.environ.get("CROWD_DB", DEFAULT_DB)


def connect() -> sqlite3.Connection:
    path = db_path()
    os.makedirs(os.path.dirname(path), exist_ok=True)
    conn = sqlite3.connect(path, timeout=10.0, isolation_level=None)
    conn.execute("PRAGMA busy_timeout = 10000")
    conn.execute("PRAGMA synchronous = NORMAL")
    return conn


def init_db() -> None:
    conn = connect()
    try:
        # WAL is persisted in the database file, set it once here.
        conn.execute("PRAGMA journal_mode = WAL")
        conn.executescript(SCHEMA)
    finally:
        conn.close()


def insert_reports(rows: Iterable[Sequence[object]], retries: int = 5) -> None:
    """Insert a validated batch in one transaction, retrying on write lock."""
    rows = list(rows)
    if not rows:
        return
    last_error: Optional[sqlite3.OperationalError] = None
    for attempt in range(retries):
        conn = connect()
        try:
            conn.execute("BEGIN IMMEDIATE")
            conn.executemany(
                "INSERT INTO reports "
                "(province, carrier, source_id, latency_ms, ts) "
                "VALUES (?, ?, ?, ?, ?)",
                rows,
            )
            conn.execute("COMMIT")
            return
        except sqlite3.OperationalError as exc:  # database is locked / busy
            last_error = exc
            try:
                conn.execute("ROLLBACK")
            except sqlite3.Error:
                pass
            if "locked" not in str(exc).lower() and "busy" not in str(exc).lower():
                raise
            time.sleep(0.05 * (attempt + 1))
        finally:
            conn.close()
    if last_error is not None:
        raise last_error


def fetch_region_rows(
    province: str, carrier: str, since_ts: int
) -> List[_row_type]:
    """Return (source_id, latency_ms, ts) for one region since a cutoff."""
    conn = connect()
    try:
        cursor = conn.execute(
            "SELECT source_id, latency_ms, ts FROM reports "
            "WHERE province = ? AND carrier = ? AND ts >= ?",
            (province, carrier, since_ts),
        )
        return [(r[0], int(r[1]), int(r[2])) for r in cursor.fetchall()]
    finally:
        conn.close()


def purge_before(cutoff_ts: int) -> int:
    conn = connect()
    try:
        conn.execute("BEGIN IMMEDIATE")
        cursor = conn.execute("DELETE FROM reports WHERE ts < ?", (cutoff_ts,))
        conn.execute("COMMIT")
        return cursor.rowcount
    except BaseException:
        try:
            conn.execute("ROLLBACK")
        except sqlite3.Error:
            pass
        raise
    finally:
        conn.close()
