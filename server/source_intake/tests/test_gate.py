"""闸门（gate.py）单测：可用线优先、备胎限额、判定过期退回、配额按可用线数。"""
import json
import os
import sys
from datetime import datetime, timedelta, timezone

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))

from server.source_intake.gate import apply_gate, load_gate  # noqa: E402
from server.source_intake.models import Entry  # noqa: E402


def _entry(name, url, category="央视", key=None):
    e = Entry(name=name, url=url, group=category, source_id="t")
    e.category = category
    e.channel_key = key or name
    return e


def _gate(lines, generated_at=None):
    return {"generated_at": generated_at or datetime.now(timezone.utc).isoformat(),
            "source": "test", "lines": lines}


def test_usable_lines_win_over_unreachable(tmp_path):
    gate = _gate({
        "http://a/1.m3u8": {"reachable": True, "usable": True, "audio": "aac"},
        "http://a/2.m3u8": {"reachable": False, "usable": False, "audio": "skip"},
    })
    entries = [_entry("CCTV-1", "http://a/2.m3u8"), _entry("CCTV-1", "http://a/1.m3u8")]
    kept, stats = apply_gate(entries, gate)
    urls = [e.url for e in kept]
    assert urls[0] == "http://a/1.m3u8"          # 可用线排前面
    assert stats["gate"]["usable"] == 1
    assert stats["gate"]["usable_by_class"]["央视"] == 1


def test_unreachable_beyond_spare_is_dropped():
    gate = _gate({f"http://a/{i}.m3u8": {"reachable": False, "usable": False} for i in range(5)})
    entries = [_entry("CCTV-1", f"http://a/{i}.m3u8") for i in range(5)]
    kept, stats = apply_gate(entries, gate, {"spare_unreachable": 1})
    assert len(kept) == 1
    assert stats["gate"]["dropped"] == 4


def test_unprobed_lines_capped_per_channel():
    gate = _gate({"http://a/ok.m3u8": {"reachable": True, "usable": True}})
    entries = [_entry("CCTV-1", "http://a/ok.m3u8")] + \
              [_entry("CCTV-1", f"http://a/new{i}.m3u8") for i in range(6)]
    kept, stats = apply_gate(entries, gate, {"spare_unprobed": 2})
    assert len(kept) == 3                          # 1 可用 + 2 未探备胎
    assert stats["gate"]["unprobed"] == 6


def test_reachable_but_audio_failed_counts_as_not_usable():
    gate = _gate({"http://a/mute.m3u8": {"reachable": True, "usable": False, "audio": "unprobed"}})
    kept, stats = apply_gate([_entry("CCTV-1", "http://a/mute.m3u8")], gate)
    assert stats["gate"]["usable"] == 0            # 可达但没声音不算可用
    assert len(kept) == 1                          # 但作为备胎留着


def test_stale_gate_file_is_ignored(tmp_path):
    path = tmp_path / "gate.json"
    old = (datetime.now(timezone.utc) - timedelta(hours=40)).isoformat()
    path.write_text(json.dumps({"generated_at": old, "lines": {}}), encoding="utf-8")
    assert load_gate(str(path), 30) is None        # 太旧 → 不采信
    path.write_text(json.dumps({"generated_at": datetime.now(timezone.utc).isoformat(),
                                "lines": {}}), encoding="utf-8")
    assert load_gate(str(path), 30) is not None
    assert load_gate(str(tmp_path / "missing.json"), 30) is None


def test_gate_quota_basis_is_usable_not_raw():
    """裁池看到的每类条数必须是过闸后的（B 条核心断言）。"""
    lines = {}
    entries = []
    for i in range(10):                            # CCTV-1 有 10 条候选，只有 2 条能播
        url = f"http://a/c1_{i}.m3u8"
        lines[url] = {"reachable": i < 2, "usable": i < 2}
        entries.append(_entry("CCTV-1", url))
    for i in range(10):                            # CCTV-2 一条都播不了
        url = f"http://a/c2_{i}.m3u8"
        lines[url] = {"reachable": False, "usable": False}
        entries.append(_entry("CCTV-2", url))
    kept, stats = apply_gate(entries, _gate(lines), {"spare_unreachable": 1, "usable_keep": 4})
    assert stats["gate"]["usable_by_class"]["央视"] == 2
    assert sum(1 for e in kept if e.channel_key == "CCTV-2") == 1   # 只留 1 条备胎
    # CCTV-1: 2 条可用 + 1 条死线备胎（其余 8 条死线丢掉）；CCTV-2: 只留 1 条死线备胎
    assert len(kept) == 4
