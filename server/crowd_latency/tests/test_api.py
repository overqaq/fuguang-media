from __future__ import annotations

import time

from app import store

HEADERS = {"Content-Type": "application/json"}


def report(source_id: str, latency: int, ts: int, **extra):
    item = {
        "province": "guangdong",
        "carrier": "mobile",
        "sourceId": source_id,
        "latencyMs": latency,
        "ts": ts,
    }
    item.update(extra)
    return item


def post(client, items):
    return client.post("/v1/reports", json=items, headers=HEADERS)


def test_healthz(client):
    response = client.get("/healthz")
    assert response.status_code == 200
    assert response.text == "ok"


def test_post_and_ranking_odd_even_medians(client):
    now = int(time.time())
    items = [report("odd", v, now) for v in (120, 100, 160, 140, 300)]
    items += [report("even", v, now) for v in (100, 120, 140, 160, 180, 200)]
    response = post(client, items)
    assert response.status_code == 200
    assert response.json() == {"accepted": 11, "rejected": 0}

    ranking = client.get("/v1/ranking?province=guangdong&carrier=mobile").json()
    assert ranking["region"] == {"province": "guangdong", "carrier": "mobile"}
    assert isinstance(ranking["generatedAt"], int)
    by_source = {item["sourceId"]: item for item in ranking["items"]}
    assert by_source["odd"]["medianMs"] == 140
    assert by_source["odd"]["sampleCount"] == 5
    assert by_source["even"]["medianMs"] == 150
    assert by_source["even"]["sampleCount"] == 6
    # sorted by median ascending
    assert [i["sourceId"] for i in ranking["items"]] == ["odd", "even"]


def test_source_with_fewer_than_five_samples_absent(client):
    now = int(time.time())
    post(client, [report("thin", v, now) for v in (100, 110, 120, 130)])
    ranking = client.get("/v1/ranking?province=guangdong&carrier=mobile").json()
    assert ranking["items"] == []


def test_source_stale_beyond_72h_absent(client):
    now = int(time.time())
    old = now - 73 * 3600
    post(client, [report("stale", v, old) for v in (100, 110, 120, 130, 140)])
    ranking = client.get("/v1/ranking?province=guangdong&carrier=mobile").json()
    assert ranking["items"] == []


def test_unknown_bucket_for_missing_and_blank_regions(client):
    now = int(time.time())
    batch = [
        # province / carrier omitted entirely
        {"sourceId": "a", "latencyMs": 50, "ts": now},
        # explicit unknown and blank
        {"province": "", "carrier": "unknown", "sourceId": "a", "latencyMs": 60, "ts": now},
        {"province": "unknown", "carrier": None, "sourceId": "a", "latencyMs": 70, "ts": now},
        {"province": "  ", "carrier": " UNKNOWN ", "sourceId": "a", "latencyMs": 80, "ts": now},
        {"province": "unknown", "carrier": "unknown", "sourceId": "a", "latencyMs": 90, "ts": now},
    ]
    assert post(client, batch).status_code == 200

    # no query params at all -> unknown bucket
    ranking = client.get("/v1/ranking").json()
    assert ranking["region"] == {"province": "unknown", "carrier": "unknown"}
    assert ranking["items"] == [
        {"sourceId": "a", "medianMs": 70, "sampleCount": 5}
    ]


def test_latency_bounds_and_types(client):
    now = int(time.time())
    batch = [
        report("zero", 0, now),
        report("too-big", 60001, now),
        report("string", "100", now),
        report("bool", True, now),
        report("float", 100.5, now),
        report("null", None, now),
        report("min", 1, now),
        report("max", 60000, now),
    ]
    response = post(client, batch)
    assert response.status_code == 200
    assert response.json() == {"accepted": 2, "rejected": 6}


def test_ts_must_be_sane_epoch(client):
    now = int(time.time())
    batch = [
        report("old", 100, 0),
        report("future", 100, now + 2 * 24 * 3600),
        report("string-ts", 100, "1700000000"),
        report("ok", 100, now),
    ]
    response = post(client, batch)
    assert response.json() == {"accepted": 1, "rejected": 3}


def test_extra_fields_are_dropped(client):
    now = int(time.time())
    item = report("a", 100, now, ip="1.2.3.4", userId="u-1", deviceId="d-1", headers={"x": "y"})
    items = [dict(item, latencyMs=100 + i) for i in range(5)]
    assert post(client, items).json() == {"accepted": 5, "rejected": 0}

    conn = store.connect()
    try:
        columns = [row[1] for row in conn.execute("PRAGMA table_info(reports)")]
        assert columns == ["province", "carrier", "source_id", "latency_ms", "ts"]
        row = conn.execute(
            "SELECT province, carrier, source_id, latency_ms, ts FROM reports LIMIT 1"
        ).fetchone()
        assert row[0] == "guangdong" and row[1] == "mobile" and row[2] == "a"
        dump = "\n".join(conn.iterdump())
        assert "1.2.3.4" not in dump
        assert "u-1" not in dump and "d-1" not in dump
    finally:
        conn.close()


def test_batch_limit_413(client):
    now = int(time.time())
    assert post(client, [report("a", 100, now)] * 100).status_code == 200
    response = post(client, [report("a", 100, now)] * 101)
    assert response.status_code == 413
    assert response.json()["max"] == 100


def test_non_array_body_rejected(client):
    response = client.post("/v1/reports", json={"sourceId": "a", "latencyMs": 1, "ts": 1})
    assert response.status_code == 400
    response = client.post(
        "/v1/reports", content=b"not json", headers=HEADERS
    )
    assert response.status_code == 400


def test_empty_batch_ok(client):
    response = post(client, [])
    assert response.status_code == 200
    assert response.json() == {"accepted": 0, "rejected": 0}


def test_database_has_only_five_columns(client):
    conn = store.connect()
    try:
        columns = [row[1] for row in conn.execute("PRAGMA table_info(reports)")]
    finally:
        conn.close()
    assert columns == ["province", "carrier", "source_id", "latency_ms", "ts"]


def test_wal_mode_enabled(client):
    conn = store.connect()
    try:
        mode = conn.execute("PRAGMA journal_mode").fetchone()[0]
    finally:
        conn.close()
    assert mode.lower() == "wal"


def test_ranking_is_empty_when_no_samples(client):
    ranking = client.get("/v1/ranking?province=nowhere&carrier=none").json()
    assert ranking["items"] == []
