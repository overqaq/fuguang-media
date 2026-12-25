#!/usr/bin/env python3
"""裁池单测：分类配额 / 地板 / 白名单 / 类内均衡 / 输入顺序无关。"""

import random
import unittest

from server.source_intake import norm
from server.source_intake.models import Entry
from server.source_intake.norm import CATEGORIES
from server.source_intake.trim import (
    TrimParams,
    balanced_rank,
    compute_quotas,
    trim,
)


def make(
    category: str,
    name: str,
    url: str,
    source_id: str = "baseline",
    rank: int = 1,
    aligned: str = "",
    internal: bool = False,
    seq: int = 0,
) -> Entry:
    return Entry(
        name=name,
        url=url,
        tvg_id=aligned,
        source_id=source_id,
        source_rank=rank,
        seq=seq,
        url_key=norm.url_key(url),
        channel_key=norm.channel_key(name),
        aligned_id=aligned,
        category=category,
        internal=internal,
        sources=(source_id,),
    )


def build_pool(counts, baseline=None):
    entries = []
    seq = 0
    for cat, count in counts.items():
        for i in range(count):
            entries.append(
                make(
                    cat,
                    f"{cat}频道{i}",
                    f"http://example.com/{cat}/{i}.m3u8",
                    seq=seq,
                )
            )
            seq += 1
    return entries


class QuotaTest(unittest.TestCase):
    def test_below_cap_keeps_everything(self):
        counts = {"央视": 10, "卫视": 10, "地方": 20, "港澳台": 5, "其他": 20}
        quotas = compute_quotas(counts, counts, TrimParams(soft_cap=1600))
        self.assertEqual(quotas, counts)

    def test_over_cap_hits_target_and_protects_core(self):
        counts = {"央视": 200, "卫视": 200, "地方": 600, "港澳台": 100, "其他": 600}
        baseline = {"央视": 100, "卫视": 100, "地方": 300, "港澳台": 50, "其他": 100}
        params = TrimParams(soft_cap=1600, hard_cap=2000)
        quotas = compute_quotas(counts, baseline, params)
        self.assertEqual(sum(quotas.values()), 1600)
        # 核心类不裁
        self.assertEqual(quotas["央视"], counts["央视"])
        self.assertEqual(quotas["卫视"], counts["卫视"])
        # 地方不被整类清空，且不低于现网地板
        self.assertGreater(quotas["地方"], 0)
        self.assertGreaterEqual(quotas["地方"], baseline["地方"])
        self.assertLessEqual(quotas["地方"], counts["地方"])

    def test_tiny_cap_never_wipes_a_class(self):
        counts = {"央视": 20, "卫视": 20, "地方": 20, "港澳台": 20, "其他": 20}
        quotas = compute_quotas(counts, counts, TrimParams(soft_cap=10, hard_cap=2000))
        self.assertLessEqual(sum(quotas.values()), 10)
        for cat in CATEGORIES:
            self.assertGreaterEqual(quotas[cat], 1, f"{cat} 被整类清空")


class BalancedRankTest(unittest.TestCase):
    def test_round_robin_across_channels(self):
        entries = [
            make("地方", "A台", "http://a.com/1.m3u8"),
            make("地方", "A台", "http://a.com/2.m3u8"),
            make("地方", "A台", "http://a.com/3.m3u8"),
            make("地方", "B台", "http://b.com/1.m3u8"),
            make("地方", "C台", "http://c.com/1.m3u8"),
            make("地方", "C台", "http://c.com/2.m3u8"),
        ]
        ranked = balanced_rank(entries, {})
        first_round = ranked[:3]
        self.assertEqual({e.channel_key for e in first_round}, {"a台", "b台", "c台"})


class TrimTest(unittest.TestCase):
    def test_selection_independent_of_input_order(self):
        entries = build_pool(
            {"央视": 60, "卫视": 60, "地方": 200, "港澳台": 40, "其他": 200}
        )
        params = TrimParams(soft_cap=400, hard_cap=2000)
        baseline = {"央视": 20, "卫视": 20, "地方": 60, "港澳台": 10, "其他": 40}
        kept_sets = []
        for seed in (1, 7, 42):
            shuffled = list(entries)
            random.Random(seed).shuffle(shuffled)
            result = trim(shuffled, params, baseline)
            kept_sets.append({e.url_key for e in result.kept})
        self.assertEqual(kept_sets[0], kept_sets[1])
        self.assertEqual(kept_sets[1], kept_sets[2])

    def test_whitelist_url_and_id_forced(self):
        entries = build_pool({"地方": 100})
        saved_url = entries[0].url
        saved_id = entries[1].aligned_id
        entries[0].aligned_id = "keepme"
        entries[1].aligned_id = "keepme2"
        params = TrimParams(soft_cap=5, hard_cap=2000)
        result = trim(
            entries,
            params,
            {"地方": 0},
            whitelist_urls=[saved_url],
            whitelist_ids=["keepme2"],
        )
        kept_keys = {e.url_key for e in result.kept}
        self.assertIn(norm.url_key(saved_url), kept_keys)
        self.assertIn("keepme2", {e.aligned_id for e in result.kept})
        self.assertGreaterEqual(result.forced_kept, 2)

    def test_balanced_cold_start_keeps_every_channel_at_least_once(self):
        # 单频道多条 URL 不能把整类名额吃光
        entries = []
        for i in range(50):
            entries.append(make("地方", "大台", f"http://big.com/{i}.m3u8", seq=i))
        for i in range(5):
            entries.append(make("地方", f"小台{i}", f"http://small.com/{i}.m3u8", seq=100 + i))
        params = TrimParams(soft_cap=20, hard_cap=2000)
        result = trim(entries, params, {"地方": 0})
        kept_channels = {e.aligned_id or e.channel_key for e in result.kept}
        self.assertEqual(kept_channels, {f"小台{i}" for i in range(5)} | {"大台"})

    def test_cut_over_half_gets_written_reason(self):
        entries = build_pool({"其他": 200})
        params = TrimParams(soft_cap=20, hard_cap=2000)
        result = trim(entries, params, {"其他": 0})
        stat = result.stats["其他"]
        self.assertGreater(stat.cut_ratio, 0.5)
        self.assertTrue(stat.reason)

    def test_hard_cap_guard(self):
        entries = build_pool({"地方": 50})
        params = TrimParams(soft_cap=10, hard_cap=3)
        with self.assertRaises(Exception):
            trim(entries, params, {"地方": 0})


if __name__ == "__main__":
    unittest.main()
