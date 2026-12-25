"""Ranking aggregation rules (pure functions, easy to unit test).

Rules from the task book:
- only samples from the last 7 days count;
- median latency per source;
- a source needs at least 5 samples;
- a source whose newest sample is older than 72h is dropped;
- ranking is ordered by median latency ascending (local measurement is the
  final correction on the client, priority/health_score are not used here).
"""

from __future__ import annotations

import statistics
from typing import Dict, Iterable, List, Sequence, Tuple

DEFAULT_MIN_SAMPLES = 5
DEFAULT_WINDOW_SECONDS = 7 * 24 * 3600
DEFAULT_STALE_SECONDS = 72 * 3600


def _median_as_number(values: List[int]):
    """Exact median: int when it is whole, float (.5) for even-sized sets."""
    value = statistics.median(values)
    if isinstance(value, float) and value.is_integer():
        return int(value)
    return value


def build_ranking(
    rows: Iterable[Tuple[str, int, int]],
    now: int,
    min_samples: int = DEFAULT_MIN_SAMPLES,
    window_seconds: int = DEFAULT_WINDOW_SECONDS,
    stale_seconds: int = DEFAULT_STALE_SECONDS,
) -> List[Dict[str, object]]:
    """Aggregate (source_id, latency_ms, ts) rows into ranking items."""
    since = now - window_seconds
    groups: Dict[str, Dict[str, object]] = {}
    for source_id, latency_ms, ts in rows:
        if ts < since:
            continue
        group = groups.get(source_id)
        if group is None:
            group = {"latencies": [], "last_ts": ts}
            groups[source_id] = group
        latencies = group["latencies"]
        assert isinstance(latencies, list)
        latencies.append(int(latency_ms))
        if ts > group["last_ts"]:  # type: ignore[operator]
            group["last_ts"] = ts

    items: List[Dict[str, object]] = []
    for source_id, group in groups.items():
        latencies = group["latencies"]
        assert isinstance(latencies, list)
        last_ts = group["last_ts"]
        assert isinstance(last_ts, int)
        if len(latencies) < min_samples:
            continue
        if now - last_ts > stale_seconds:
            continue
        items.append(
            {
                "sourceId": source_id,
                "medianMs": _median_as_number(latencies),
                "sampleCount": len(latencies),
            }
        )

    items.sort(
        key=lambda item: (
            item["medianMs"],
            -int(item["sampleCount"]),  # type: ignore[arg-type]
            str(item["sourceId"]),
        )
    )
    return items
