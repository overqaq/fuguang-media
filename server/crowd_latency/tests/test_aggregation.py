from __future__ import annotations

from app import aggregate

NOW = 1_700_000_000
HOUR = 3600
DAY = 24 * HOUR


def sample(source_id: str, latency: int, age_seconds: int = 0):
    return (source_id, latency, NOW - age_seconds)


def test_odd_sample_median_int():
    rows = [
        sample("a", 300),
        sample("a", 100),
        sample("a", 160),
        sample("a", 120),
        sample("a", 140),
    ]
    items = aggregate.build_ranking(rows, NOW)
    assert items == [{"sourceId": "a", "medianMs": 140, "sampleCount": 5}]


def test_even_sample_median_is_exact_average():
    rows = [sample("even", v) for v in (100, 120, 140, 160, 180, 200)]
    items = aggregate.build_ranking(rows, NOW)
    assert items[0]["medianMs"] == 150
    assert isinstance(items[0]["medianMs"], int)


def test_even_sample_fractional_median_kept_exact():
    # sorted: 100 120 141 160 181 202 -> (141 + 160) / 2 = 150.5
    rows = [sample("frac", v) for v in (100, 120, 141, 160, 181, 202)]
    items = aggregate.build_ranking(rows, NOW)
    assert items[0]["medianMs"] == 150.5


def test_fewer_than_five_samples_excluded():
    rows = [sample("a", 100), sample("a", 110), sample("a", 120), sample("a", 130)]
    assert aggregate.build_ranking(rows, NOW) == []


def test_stale_source_older_than_72h_excluded():
    fresh = [sample("fresh", v) for v in (100, 110, 120, 130, 140)]
    stale = [sample("stale", v, age_seconds=73 * HOUR) for v in (100, 110, 120, 130, 140)]
    items = aggregate.build_ranking(fresh + stale, NOW)
    assert [item["sourceId"] for item in items] == ["fresh"]


def test_source_exactly_72h_old_still_included():
    rows = [sample("edge", v, age_seconds=72 * HOUR) for v in (100, 110, 120, 130, 140)]
    items = aggregate.build_ranking(rows, NOW)
    assert [item["sourceId"] for item in items] == ["edge"]


def test_samples_older_than_seven_days_excluded():
    # 5 fresh + 2 old; only the 5 fresh count.
    rows = [sample("a", v) for v in (100, 110, 120, 130, 140)]
    rows += [sample("a", 999, age_seconds=7 * DAY + 1), sample("a", 999, age_seconds=8 * DAY)]
    items = aggregate.build_ranking(rows, NOW)
    assert items[0]["sampleCount"] == 5


def test_sorted_by_median_ascending():
    fast = [sample("fast", v) for v in (40, 50, 60, 70, 80)]
    slow = [sample("slow", v) for v in (200, 210, 220, 230, 240)]
    items = aggregate.build_ranking(fast + slow, NOW)
    assert [i["sourceId"] for i in items] == ["fast", "slow"]


def test_median_is_per_source_not_global():
    rows = [sample("a", 1000)] * 5 + [sample("b", 10)] * 5
    items = aggregate.build_ranking(rows, NOW)
    assert [(i["sourceId"], i["medianMs"]) for i in items] == [("b", 10), ("a", 1000)]
