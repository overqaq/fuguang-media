#!/usr/bin/env python3
"""pipeline 单测：版本递增 / 幂等 / 单源失败不崩 / epg 不动 / 不碰下发文件。

全部离线：用 :class:`FakeFetcher` 注入固定文本，不联网。
"""

import hashlib
import json
import tempfile
import unittest
from pathlib import Path

from server.source_intake.fetch import Attempt, FetchOutcome
from server.source_intake.pipeline import run_pipeline

BASELINE_M3U = """#EXTM3U
#EXTINF:-1 tvg-id="cctv1" tvg-name="CCTV-1" group-title="央视",CCTV-1
http://base.com/cctv1.m3u8
#EXTINF:-1 tvg-id="cctv2" tvg-name="CCTV-2" group-title="央视",CCTV-2
http://base.com/cctv2.m3u8
#EXTINF:-1 tvg-id="cctv3" tvg-name="CCTV-3" group-title="央视",CCTV-3
http://base.com/cctv3.m3u8
#EXTINF:-1 tvg-id="hunan" tvg-name="湖南卫视" group-title="卫视",湖南卫视
http://base.com/hunan.m3u8
#EXTINF:-1 tvg-id="zhejiang" tvg-name="浙江卫视" group-title="卫视",浙江卫视
http://base.com/zhejiang.m3u8
#EXTINF:-1 tvg-id="jiangsu" tvg-name="江苏卫视" group-title="卫视",江苏卫视
http://base.com/jiangsu.m3u8
#EXTINF:-1 tvg-id="nanjing" tvg-name="南京新闻" group-title="地方",南京新闻
http://base.com/nanjing.m3u8
#EXTINF:-1 tvg-id="suzhou" tvg-name="苏州新闻" group-title="地方",苏州新闻
http://base.com/suzhou.m3u8
#EXTINF:-1 tvg-id="wuxi" tvg-name="无锡新闻" group-title="地方",无锡新闻
http://base.com/wuxi.m3u8
#EXTINF:-1 tvg-id="changzhou" tvg-name="常州新闻" group-title="地方",常州新闻
http://base.com/changzhou.m3u8
#EXTINF:-1 tvg-id="tvb" tvg-name="TVB星河" group-title="港澳台",TVB星河
http://base.com/tvb.m3u8
#EXTINF:-1 tvg-id="phoenix" tvg-name="凤凰中文" group-title="港澳台",凤凰中文
http://base.com/phoenix.m3u8
#EXTINF:-1 tvg-id="chc" tvg-name="CHC动作电影" group-title="电影",CHC动作电影
http://base.com/chc.m3u8
"""

VBS_M3U = """#EXTM3U
#EXTINF:-1 tvg-id="CCTV1" group-title="央视频道", CCTV1
http://base.com/cctv1.m3u8
#EXTINF:-1 tvg-id="Wuhan" group-title="地方频道", 武汉新闻
http://new.com/wuhan.m3u8
#EXTINF:-1 tvg-id="Changsha" group-title="地方频道", 长沙新闻
http://new.com/changsha.m3u8
"""

GUOVIN_TXT = """🕘️更新时间,#genre#
2026-10-12 11:25:50,http://meta.example/x

☘️江苏频道,#genre#
扬州新闻,http://new.com/yangzhou.m3u8
☘️浙江频道,#genre#
温州新闻,http://new.com/wenzhou.m3u8
"""

BASELINE_SUB = {
    "version": 20261206,
    "min_client": "0.5.0",
    "categories": {
        "iptv": {
            "url": "asset://iptv/cn_prefiltered.m3u",
            "mirrors": [],
            "sources": [],
            "epg": "http://epg.51zmt.top:8000/e.xml",
            "max_channels_per_group": 60,
        }
    },
}


class FakeFetcher:
    def __init__(self, payloads, statuses=None):
        self.cache_dir = Path(tempfile.mkdtemp(prefix="fake-cache-"))
        self.payloads = dict(payloads)
        self.statuses = dict(statuses or {})
        self.calls = []

    def fetch(self, spec):
        self.calls.append(spec.source_id)
        status = self.statuses.get(spec.source_id, "ok")
        outcome = FetchOutcome(
            source_id=spec.source_id,
            role=spec.role,
            primary_url=spec.primary_url,
            fetched_at="2026-12-09T00:00:00Z",
        )
        if status == "failed":
            outcome.ok = False
            outcome.error = "simulated http 404"
            outcome.attempts = [Attempt(url=spec.primary_url, http_code=404, error="http 404")]
            return outcome
        text = self.payloads[spec.source_id]
        data = text.encode("utf-8")
        outcome.ok = True
        outcome.used_url = spec.primary_url
        outcome.http_code = 200
        outcome.nbytes = len(data)
        outcome.sha256 = hashlib.sha256(data).hexdigest()
        outcome.text = text
        outcome.degraded = status == "degraded"
        outcome.stale = status == "stale"
        outcome.last_modified = "Wed, 09 Dec 2026 00:00:00 GMT"
        return outcome


class PipelineTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory(prefix="s1-pipe-")
        self.root = Path(self._tmp.name)
        (self.root / "app/src/main/assets/iptv").mkdir(parents=True)
        (self.root / "app/src/main/assets/subscription.json").write_text(
            json.dumps(BASELINE_SUB, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
        )
        self.baseline_path = self.root / "app/src/main/assets/iptv/cn_prefiltered.m3u"
        self.baseline_path.write_text(BASELINE_M3U, encoding="utf-8")
        self.baseline_bytes = self.baseline_path.read_bytes()

        self.config_path = self.root / "sources.json"
        self.config_path.write_text(
            json.dumps(
                {
                    "baseline": {
                        "id": "baseline",
                        "role": "baseline",
                        "path": "app/src/main/assets/iptv/cn_prefiltered.m3u",
                        "subscription": "app/src/main/assets/subscription.json",
                        "enabled": True,
                    },
                    "manual_dir": "manual",
                    "sources": [
                        {
                            "id": "vbskycn",
                            "name": "vbskycn",
                            "role": "primary",
                            "format": "m3u",
                            "url": "https://example.invalid/vbs.m3u",
                            "min_bytes": 10,
                        },
                        {
                            "id": "guovin",
                            "name": "guovin",
                            "role": "secondary",
                            "format": "tvbox",
                            "url": "https://example.invalid/g4.txt",
                            "min_bytes": 10,
                            "stale_warn_days": 30,
                        },
                    ],
                },
                ensure_ascii=False,
                indent=2,
            ),
            encoding="utf-8",
        )
        self.params_path = self.root / "params.json"
        self.params_path.write_text(
            json.dumps(
                {
                    "soft_cap": 1600,
                    "hard_cap": 2000,
                    "core_classes": ["央视", "卫视"],
                    "non_core_keep_ratio": {"地方": 0.9, "港澳台": 0.9},
                    "class_floors": {"央视": 20, "卫视": 20, "地方": 60, "港澳台": 20, "其他": 20},
                    "baseline_floor_classes": ["地方", "港澳台"],
                }
            ),
            encoding="utf-8",
        )
        self.whitelist_path = self.root / "whitelist.txt"
        self.whitelist_path.write_text("http://base.com/nanjing.m3u8\n", encoding="utf-8")
        self.out = self.root / "out"

    def tearDown(self):
        self._tmp.cleanup()

    def _run(self, fetcher, cap=None):
        return run_pipeline(
            repo_root=self.root,
            out_dir=self.out,
            config_path=self.config_path,
            params_path=self.params_path,
            whitelist_path=self.whitelist_path,
            manual_dir=self.root / "manual",
            fetcher=fetcher,
            soft_cap_override=cap,
        )

    def test_version_increment_and_idempotency(self):
        fetcher = FakeFetcher({"vbskycn": VBS_M3U, "guovin": GUOVIN_TXT})
        first = self._run(fetcher)
        m3u_1 = (self.out / "sources.m3u").read_bytes()
        sub_1 = json.loads((self.out / "subscription.json").read_text(encoding="utf-8"))
        self.assertEqual(first.exit_code, 0)
        self.assertEqual(first.version, 20261207)

        second = self._run(fetcher)
        m3u_2 = (self.out / "sources.m3u").read_bytes()
        sub_2 = json.loads((self.out / "subscription.json").read_text(encoding="utf-8"))

        self.assertEqual(second.version, 20261208)
        self.assertEqual(m3u_1, m3u_2, "sources.m3u 必须逐字节相同")
        # subscription 除 version/generatedAt 外必须完全一致
        for payload in (sub_1, sub_2):
            payload.pop("version")
            payload.pop("generatedAt")
        self.assertEqual(sub_1, sub_2)

    def test_single_source_failure_still_produces_and_exits_nonzero(self):
        fetcher = FakeFetcher(
            {"vbskycn": VBS_M3U, "guovin": GUOVIN_TXT}, statuses={"vbskycn": "failed"}
        )
        result = self._run(fetcher)
        self.assertEqual(result.exit_code, 3)
        self.assertTrue((self.out / "sources.m3u").is_file())
        self.assertTrue((self.out / "subscription.json").is_file())
        statuses = {s.source_id: s.status for s in result.sources}
        self.assertEqual(statuses["vbskycn"], "failed")
        self.assertEqual(statuses["guovin"], "ok")
        report = result.report_path.read_text(encoding="utf-8")
        self.assertIn("vbskycn", report)
        self.assertIn("失败", report)

    def test_degraded_primary_exits_nonzero(self):
        fetcher = FakeFetcher(
            {"vbskycn": VBS_M3U, "guovin": GUOVIN_TXT}, statuses={"vbskycn": "degraded"}
        )
        result = self._run(fetcher)
        self.assertEqual(result.exit_code, 3)
        self.assertEqual({s.source_id: s.status for s in result.sources}["vbskycn"], "degraded")

    def test_epg_and_baseline_assets_untouched(self):
        fetcher = FakeFetcher({"vbskycn": VBS_M3U, "guovin": GUOVIN_TXT})
        self._run(fetcher)
        sub = json.loads((self.out / "subscription.json").read_text(encoding="utf-8"))
        self.assertEqual(sub["categories"]["iptv"]["epg"], "http://epg.51zmt.top:8000/e.xml")
        self.assertEqual(
            sub["categories"]["iptv"]["max_channels_per_group"],
            BASELINE_SUB["categories"]["iptv"]["max_channels_per_group"],
        )
        self.assertNotEqual(sub["categories"]["iptv"]["url"], "asset://iptv/cn_prefiltered.m3u")
        # 端上 asset 一个字节都不许动
        self.assertEqual(self.baseline_path.read_bytes(), self.baseline_bytes)

    def test_trim_hits_cap_and_keeps_whitelist(self):
        fetcher = FakeFetcher({"vbskycn": VBS_M3U, "guovin": GUOVIN_TXT})
        # 先算出合并条数，再把软上限压到合并-2，强制真裁 2 条
        dry = self._run(FakeFetcher({"vbskycn": VBS_M3U, "guovin": GUOVIN_TXT}))
        cap = dry.trim_result.total_merged - 2
        result = self._run(fetcher, cap=cap)
        self.assertEqual(result.trim_result.total_kept, cap)
        self.assertEqual(result.trim_result.cut, 2)
        kept = {e.url_key for e in result.trim_result.kept}
        # 白名单 URL 命中即保留（且在裁剪类里）
        self.assertIn("base.com/nanjing.m3u8", kept)
        # 地方台没有被整类清空
        self.assertGreater(result.trim_result.stats["地方"].kept, 0)

    def test_manual_feed_is_forced_kept(self):
        manual = self.root / "manual"
        manual.mkdir()
        (manual / "owner.txt").write_text(
            "洛阳新闻,http://owner.com/luoyang.m3u8\n", encoding="utf-8"
        )
        fetcher = FakeFetcher({"vbskycn": VBS_M3U, "guovin": GUOVIN_TXT})
        dry = self._run(fetcher)
        cap = dry.trim_result.total_merged - 3
        result = self._run(FakeFetcher({"vbskycn": VBS_M3U, "guovin": GUOVIN_TXT}), cap=cap)
        kept = {e.url_key for e in result.trim_result.kept}
        self.assertIn("owner.com/luoyang.m3u8", kept)
        owners = [e for e in result.trim_result.kept if e.source_id == "manual"]
        self.assertEqual(len(owners), 1)
        self.assertEqual(result.trim_result.forced_kept, 2)  # 1 白名单 + 1 手投
        self.assertEqual(result.exit_code, 0)

    def test_report_contains_evidence_fields(self):
        fetcher = FakeFetcher({"vbskycn": VBS_M3U, "guovin": GUOVIN_TXT})
        result = self._run(fetcher)
        report = result.report_path.read_text(encoding="utf-8")
        for needle in ("--noproxy", "裁前", "裁后", "epg", "version", "幂等"):
            self.assertIn(needle, report)


if __name__ == "__main__":
    unittest.main()
