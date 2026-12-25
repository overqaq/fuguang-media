from __future__ import annotations

import time

from app import geoip, store


def _report(source_id: str, latency: int, ts: int, **fields):
    item = {"sourceId": source_id, "latencyMs": latency, "ts": ts}
    item.update(fields)
    return item


def _post(client, items, headers=None):
    return client.post(
        "/v1/reports", json=items, headers=headers or {"Content-Type": "application/json"}
    )


def test_normalize_carrier_aliases():
    assert geoip.normalize_carrier("移动") == "mobile"
    assert geoip.normalize_carrier("中国移动") == "mobile"
    assert geoip.normalize_carrier("CMCC") == "mobile"
    assert geoip.normalize_carrier("铁通") == "mobile"
    assert geoip.normalize_carrier("联通") == "union"
    assert geoip.normalize_carrier("中国联通") == "union"
    assert geoip.normalize_carrier("unicom") == "union"
    assert geoip.normalize_carrier("网通") == "union"
    assert geoip.normalize_carrier("电信") == "telecom"
    assert geoip.normalize_carrier("中国电信") == "telecom"
    assert geoip.normalize_carrier("CTCC") == "telecom"
    assert geoip.normalize_carrier("HKT") == "unknown"
    assert geoip.normalize_carrier("") == "unknown"
    assert geoip.normalize_carrier(None) == "unknown"
    assert geoip.normalize_carrier(123) == "unknown"


def test_extract_province_from_qqwry_strings():
    assert geoip.extract_province("中国–江苏–南京") == "江苏"
    assert geoip.extract_province("中国–北京–北京") == "北京"
    assert geoip.extract_province("中国–香港–新界–荃湾区") == "香港"
    assert geoip.extract_province("中国–广东–广州") == "广东"
    assert geoip.extract_province("美国–加利福尼亚州–圣克拉拉–山景城") == "美国"
    assert geoip.extract_province("澳大利亚") == "澳大利亚"
    assert geoip.extract_province("") == "unknown"
    assert geoip.extract_province(None) == "unknown"


def test_infer_region_pairs_province_and_carrier():
    assert geoip.infer_region("中国–广东–广州", "移动") == ("广东", "mobile")
    assert geoip.infer_region("中国–上海–上海", "联通") == ("上海", "union")
    assert geoip.infer_region("中国–江苏–南京", "电信") == ("江苏", "telecom")
    assert geoip.infer_region("中国–江苏–南京", "南京信风网络") == ("江苏", "unknown")
    assert geoip.infer_region("澳大利亚", "CZ88.NET") == ("澳大利亚", "unknown")


def test_resolve_client_ip_prefers_xff_and_rejects_non_public():
    assert geoip.resolve_client_ip("120.196.0.1", "127.0.0.1") == "120.196.0.1"
    assert geoip.resolve_client_ip("120.196.0.1, 10.0.0.1", None) == "120.196.0.1"
    assert geoip.resolve_client_ip("::ffff:120.196.0.1", None) == "120.196.0.1"
    assert geoip.resolve_client_ip(None, "127.0.0.1") is None
    assert geoip.resolve_client_ip("10.0.0.1", None) is None
    assert geoip.resolve_client_ip("192.168.1.1", None) is None
    assert geoip.resolve_client_ip("not-an-ip", None) is None
    assert geoip.resolve_client_ip("2001:4860:4860::8888", None) is None


def test_lookup_without_database_is_unknown():
    geoip.reset()
    assert geoip.lookup("120.196.0.1") == ("unknown", "unknown")
    assert geoip.lookup(None) == ("unknown", "unknown")


def test_post_without_region_uses_geoip_and_get_without_params_agrees(client, monkeypatch):
    seen = []

    def fake_lookup(ip):
        seen.append(ip)
        return ("广东", "mobile")

    monkeypatch.setattr(geoip, "lookup", fake_lookup)
    headers = {"X-Forwarded-For": "120.196.0.1"}
    now = int(time.time())
    values = [100, 120, 140, 160, 180]

    response = _post(
        client,
        [_report("geo-src", v, now) for v in values],
        headers={**headers, "Content-Type": "application/json"},
    )
    assert response.status_code == 200
    assert response.json() == {"accepted": 5, "rejected": 0}
    assert seen and seen[0] == "120.196.0.1"

    ranking = client.get("/v1/ranking", headers=headers).json()
    assert ranking["region"] == {"province": "广东", "carrier": "mobile"}
    assert ranking["items"] == [{"sourceId": "geo-src", "medianMs": 140, "sampleCount": 5}]


def test_explicit_client_region_beats_geoip(client, monkeypatch):
    monkeypatch.setattr(geoip, "lookup", lambda ip: ("广东", "mobile"))
    now = int(time.time())
    values = [200, 220, 240, 260, 280]

    response = _post(
        client,
        [
            _report("explicit-src", v, now, province="江苏", carrier="telecom")
            for v in values
        ],
    )
    assert response.json() == {"accepted": 5, "rejected": 0}

    explicit = client.get("/v1/ranking?province=江苏&carrier=telecom").json()
    assert explicit["region"] == {"province": "江苏", "carrier": "telecom"}
    assert explicit["items"] == [
        {"sourceId": "explicit-src", "medianMs": 240, "sampleCount": 5}
    ]

    inferred = client.get("/v1/ranking").json()
    assert inferred["region"] == {"province": "广东", "carrier": "mobile"}
    assert inferred["items"] == []


def test_missing_carrier_only_falls_back_to_geoip(client, monkeypatch):
    monkeypatch.setattr(geoip, "lookup", lambda ip: ("广东", "mobile"))
    now = int(time.time())
    _post(client, [_report("partial", v, now, province="江苏") for v in (10, 20, 30, 40, 50)])

    ranking = client.get("/v1/ranking?province=江苏").json()
    assert ranking["region"] == {"province": "江苏", "carrier": "mobile"}
    assert ranking["items"][0]["medianMs"] == 30


def test_explicit_carrier_is_normalized(client):
    now = int(time.time())
    _post(
        client,
        [
            _report("normalized", v, now, province="江苏", carrier="中国联通")
            for v in (60, 70, 80, 90, 100)
        ],
    )
    ranking = client.get("/v1/ranking?province=江苏&carrier=union").json()
    assert ranking["region"] == {"province": "江苏", "carrier": "union"}
    assert ranking["items"][0]["sourceId"] == "normalized"


def test_geoip_failure_falls_back_to_unknown_bucket(client, monkeypatch):
    monkeypatch.setattr(geoip, "lookup", lambda ip: ("unknown", "unknown"))
    now = int(time.time())
    _post(client, [_report("fallback", v, now) for v in (5, 6, 7, 8, 9)])

    ranking = client.get("/v1/ranking").json()
    assert ranking["region"] == {"province": "unknown", "carrier": "unknown"}
    assert ranking["items"] == [{"sourceId": "fallback", "medianMs": 7, "sampleCount": 5}]


def test_private_client_ip_never_reaches_geoip(client, monkeypatch):
    seen = []
    monkeypatch.setattr(geoip, "lookup", lambda ip: seen.append(ip) or ("unknown", "unknown"))
    now = int(time.time())
    _post(
        client,
        [_report("private", v, now) for v in (10, 20, 30, 40, 50)],
        headers={"X-Forwarded-For": "10.1.2.3", "Content-Type": "application/json"},
    )
    assert seen == [None]


def test_geoip_ip_is_not_persisted(client, monkeypatch):
    monkeypatch.setattr(geoip, "lookup", lambda ip: ("广东", "mobile"))
    now = int(time.time())
    _post(
        client,
        [_report("no-ip", v, now) for v in (10, 20, 30, 40, 50)],
        headers={"X-Forwarded-For": "120.196.0.1", "Content-Type": "application/json"},
    )
    conn = store.connect()
    try:
        dump = "\n".join(conn.iterdump())
    finally:
        conn.close()
    assert "120.196.0.1" not in dump
    assert "x-forwarded-for" not in dump.lower()
