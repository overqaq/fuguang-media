#!/usr/bin/env python3
"""死线自动退种子自测（第十轮验收线 1/2）。

跑法: python3 -m pytest tools/sources/test_seed_evict.py -q
不碰网络：台账喂构造数据，种子用临时文件。
"""
from __future__ import annotations

import json
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import seed_evict as se  # noqa: E402

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
TOOL = os.path.join(REPO, "tools", "sources", "seed_evict.py")


def _ledger(streaks: dict) -> dict:
    return {u: {"fail_streak": s, "last_round": f"r{s}", "last_reason": "http 404",
                "last_ok": s == 0} for u, s in streaks.items()}


def test_single_round_unreachable_is_not_dead():
    """雷785：单轮不可达是抖动，不能算死。"""
    led = se.update_ledger({}, {"http://a/1.m3u8": {"ok": False, "reason": "http 502"}}, "r1")
    assert led["http://a/1.m3u8"]["fail_streak"] == 1
    assert se.evictable(led, {"http://a/1.m3u8"}, threshold=5) == []


def test_evicts_only_at_threshold():
    led = {}
    for i in range(1, 5):
        led = se.update_ledger(led, {"http://a/1.m3u8": {"ok": False, "reason": "http 502"}}, f"r{i}")
    assert se.evictable(led, {"http://a/1.m3u8"}, threshold=5) == [], "4 轮还不算死"
    led = se.update_ledger(led, {"http://a/1.m3u8": {"ok": False, "reason": "http 502"}}, "r5")
    dead = se.evictable(led, {"http://a/1.m3u8"}, threshold=5)
    assert len(dead) == 1 and dead[0]["fail_streak"] == 5


def test_one_success_resets_the_streak():
    led = _ledger({"http://a/1.m3u8": 4})
    led = se.update_ledger(led, {"http://a/1.m3u8": {"ok": True}}, "r9")
    assert led["http://a/1.m3u8"]["fail_streak"] == 0
    assert se.evictable(led, {"http://a/1.m3u8"}, threshold=5) == []


def test_only_lines_on_the_seed_can_be_evicted():
    """不在种子上的线退了没意义（它本来没占名额）。"""
    led = _ledger({"http://a/1.m3u8": 9, "http://other/x.m3u8": 9})
    dead = se.evictable(led, {"http://a/1.m3u8"}, threshold=5)
    assert [d["url"] for d in dead] == ["http://a/1.m3u8"]


def test_unobserved_line_is_not_dead():
    """被同主机规则挤在池外、SLA 根本没测到的线，不能当死线退掉。"""
    assert se.evictable(_ledger({"http://a/1.m3u8": 9}), {"http://never/x.m3u8"}, 5) == []


def test_eviction_record_is_traceable():
    dead = se.evictable(_ledger({"http://a/1.m3u8": 7}), {"http://a/1.m3u8"}, 5)
    d = dead[0]
    assert d["fail_streak"] == 7 and d["last_round"] == "r7" and d["last_reason"] == "http 404"


def _seed(tmp: str) -> str:
    path = os.path.join(tmp, "sla_confirmed.m3u")
    open(path, "w", encoding="utf-8").write(
        "#EXTM3U\n"
        '#EXTINF:-1 tvg-id="cctv2" tvg-name="CCTV-2" group-title="央视",CCTV-2\n'
        "http://dead/a.m3u8\n"
        '#EXTINF:-1 tvg-id="cctv8" tvg-name="CCTV-8" group-title="央视",CCTV-8\n'
        "http://alive/b.m3u8\n")
    return path


def test_cli_dry_run_does_not_write(tmp_path):
    tmp = str(tmp_path)
    seed = _seed(tmp)
    led_path = os.path.join(tmp, "ledger.json")
    json.dump(_ledger({"http://dead/a.m3u8": 6}), open(led_path, "w"))
    before = open(seed, encoding="utf-8").read()
    p = subprocess.run([sys.executable, TOOL, "--ledger", led_path, "--seed", seed,
                        "--threshold", "5"], capture_output=True, text=True)
    assert p.returncode == 0 and "dry-run" in p.stdout
    assert open(seed, encoding="utf-8").read() == before, "dry-run 不许动种子"


def test_cli_apply_removes_line_and_keeps_the_rest(tmp_path):
    tmp = str(tmp_path)
    seed = _seed(tmp)
    led_path = os.path.join(tmp, "ledger.json")
    ev_path = os.path.join(tmp, "evictions.json")
    json.dump(_ledger({"http://dead/a.m3u8": 6}), open(led_path, "w"))
    p = subprocess.run([sys.executable, TOOL, "--ledger", led_path, "--seed", seed,
                        "--threshold", "5", "--apply", "--evidence", ev_path],
                       capture_output=True, text=True)
    assert p.returncode == 0, p.stderr
    text = open(seed, encoding="utf-8").read()
    assert "http://dead/a.m3u8" not in text
    assert "http://alive/b.m3u8" in text
    assert text.count("#EXTINF") == 1, "被剔那条的 #EXTINF 要一起走，不能留空壳"
    doc = json.load(open(ev_path, encoding="utf-8"))
    item = doc["evictions"][-1]["items"][0]
    assert item["url"] == "http://dead/a.m3u8" and item["fail_streak"] == 6
    assert "CCTV-2" in item["extinf"], "证据要能看出这条挂在哪个台"
    assert doc["evictions"][-1]["applied"] is True


def test_cli_survives_missing_ledger(tmp_path):
    """台账还没攒出来（第一次装）不能把推送带崩。"""
    tmp = str(tmp_path)
    seed = _seed(tmp)
    p = subprocess.run([sys.executable, TOOL, "--ledger", os.path.join(tmp, "nope.json"),
                        "--seed", seed, "--apply"], capture_output=True, text=True)
    assert p.returncode == 1 and "台账读不到" in p.stderr


def _pool(tmp: str, urls: list, chan: str = "CCTV-9") -> str:
    path = os.path.join(tmp, "pool.m3u")
    with open(path, "w", encoding="utf-8") as f:
        f.write("#EXTM3U\n")
        for u in urls:
            f.write(f'#EXTINF:-1 tvg-id="cctv9" tvg-name="{chan}" group-title="央视",{chan}\n{u}\n')
    return path


def test_freed_slot_is_refilled_by_new_candidate(tmp_path):
    """验收线 3：退死线 -> 名额释放 -> 新候选补得上（cap=5 之前把它挡在外面）。"""
    tmp = str(tmp_path)
    dead = "http://dead/x5.m3u8"
    pool = _pool(tmp, [f"http://ok/i{i}.m3u8" for i in range(4)] + [dead])   # 满 5 条
    seed = os.path.join(tmp, "seed.m3u")
    open(seed, "w", encoding="utf-8").write(
        "#EXTM3U\n"
        '#EXTINF:-1 tvg-id="cctv9" tvg-name="CCTV-9",CCTV-9\n' + dead + "\n"
        '#EXTINF:-1 tvg-id="cctv9" tvg-name="CCTV-9",CCTV-9\n' + "http://new/fresh.m3u8\n")
    led = os.path.join(tmp, "ledger.json")
    json.dump(_ledger({dead: 6}), open(led, "w"))
    merge = os.path.join(REPO, "tools", "sources", "merge_confirmed_seed.py")

    # 退之前：池子满 5 条，新候选被 cap 挡在门外
    subprocess.run([sys.executable, TOOL, "--ledger", led, "--seed", seed, "--pool", pool,
                    "--threshold", "5", "--apply"], capture_output=True, text=True, check=True)
    text = open(pool, encoding="utf-8").read()
    assert dead not in text, "死线该被剔出池子"
    assert text.count("#EXTINF") == 4
    p = subprocess.run([sys.executable, merge, "--pool", pool, "--seed", seed],
                       capture_output=True, text=True)
    assert "http://new/fresh.m3u8" in open(pool, encoding="utf-8").read(), \
        f"腾出的名额必须能被新候选补上：{p.stdout}"


def test_header_comments_are_preserved_and_count_refreshed():
    """雷786：改写器不能丢头部注释；条数变了 channels= 必须跟着刷新（下游拿它核清单）。"""
    text = ("#EXTM3U\n# generated_at=2026-12-23T13:30:39Z channels=2\n"
            "# dedupe_gate: extinf=724 -> channels=336 dropped_urls=7\n"
            "# scope_pool: kept 123 lines for whitelist\n"
            '#EXTINF:-1 tvg-id="c" tvg-name="CCTV-9",CCTV-9\nhttp://ok/a.m3u8\n'
            '#EXTINF:-1 tvg-id="c" tvg-name="CCTV-8",CCTV-8\nhttp://dead/b.m3u8\n')
    new, removed = se.remove_from_seed(text, ["http://dead/b.m3u8"])
    assert len(removed) == 1
    assert "# dedupe_gate:" in new and "# scope_pool:" in new, "头部注释是下游输入，不能丢"
    assert "channels=1" in new and "channels=2" not in new, "channels= 要按剔完后的台数刷新"
    assert new.startswith("#EXTM3U\n# generated_at=")
