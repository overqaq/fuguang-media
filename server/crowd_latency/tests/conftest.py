from __future__ import annotations

import os
import tempfile

# Must be set before app.store / app.main are imported.
_TEST_DIR = tempfile.mkdtemp(prefix="crowd-latency-test-")
os.environ["CROWD_DB"] = os.path.join(_TEST_DIR, "reports.db")
# Keep tests hermetic: never load the real 27MB QQWry file from the host.
os.environ["CROWD_GEOIP_DB"] = os.path.join(_TEST_DIR, "missing-qqwry.dat")

import pytest  # noqa: E402
from fastapi.testclient import TestClient  # noqa: E402

from app import store  # noqa: E402
from app.main import app  # noqa: E402


@pytest.fixture()
def client():
    store.init_db()
    conn = store.connect()
    try:
        conn.execute("DELETE FROM reports")
    finally:
        conn.close()
    with TestClient(app) as test_client:
        yield test_client
