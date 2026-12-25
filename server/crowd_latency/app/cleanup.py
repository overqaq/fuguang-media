"""Daily retention job: drop reports older than the retention window."""

from __future__ import annotations

import os
import time

from . import store

RETENTION_DAYS = int(os.environ.get("CROWD_RETENTION_DAYS", "30"))


def main() -> int:
    store.init_db()
    cutoff = int(time.time()) - RETENTION_DAYS * 24 * 3600
    deleted = store.purge_before(cutoff)
    print(f"retention: deleted {deleted} rows with ts < {cutoff}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
