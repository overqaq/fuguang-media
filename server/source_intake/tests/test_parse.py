#!/usr/bin/env python3
"""解析层单测：M3U / TVBox TXT / 裸 name,url / BOM / #genre# / 更新时间伪条目。"""

import unittest

from server.source_intake import parse


M3U = """\ufeff#EXTM3U x-tvg-url="http://epg.51zmt.top:8000/e.xml"
#EXTINF:-1 tvg-id="CCTV1" tvg-name="CCTV1" group-title="央视频道", CCTV1
http://a.com/cctv1.m3u8
#EXTGRP:卫视频道
#EXTINF:-1 tvg-id="湖南卫视",湖南卫视
http://a.com/hunan.m3u8
#EXTINF:-1 tvg-id="更新时间" group-title="更新时间", 2026-12-09 18:14:03
http://a.com/ignored.m3u8
#EXTINF:-1,无分组台
http://a.com/nogroup.m3u8
"""

TXT = """\ufeff🕘️更新时间,#genre#
2026-10-12 11:25:50,http://a.com/meta.m3u8

📺央视频道,#genre#
CCTV-1,http://a.com/cctv1.m3u8#http://b.com/cctv1.m3u8
CCTV-2,http://a.com/cctv2.m3u8

☘️江苏频道,#genre#
江苏城市,http://a.com/js.m3u8
"""

BARE = """CCTV-1,http://a.com/cctv1.m3u8
湖南卫视,http://a.com/hunan.m3u8
not a channel line
"""


class ParseM3uTest(unittest.TestCase):
    def test_entries_and_extgrp(self):
        entries = parse.parse_m3u(M3U, "t", 2)
        names = [e.name for e in entries]
        self.assertEqual(names, ["CCTV1", "湖南卫视", "无分组台"])
        self.assertEqual(entries[0].tvg_id, "CCTV1")
        self.assertEqual(entries[0].group, "央视频道")
        # #EXTGRP 补充分组（前一条 EXTINF 未带 group-title 时）
        self.assertEqual(entries[1].group, "卫视频道")
        self.assertEqual(entries[2].group, "卫视频道")

    def test_update_time_pseudo_entry_skipped(self):
        entries = parse.parse_m3u(M3U, "t", 2)
        self.assertNotIn("2026-12-09 18:14:03", [e.name for e in entries])
        self.assertNotIn("http://a.com/ignored.m3u8", [e.url for e in entries])

    def test_seq_is_monotonic(self):
        entries = parse.parse_m3u(M3U, "t", 2)
        seqs = [e.seq for e in entries]
        self.assertEqual(seqs, sorted(seqs))
        self.assertEqual(len(set(seqs)), len(seqs))


class ParseTvboxTest(unittest.TestCase):
    def test_genre_groups_and_multi_url(self):
        entries = parse.parse_tvbox(TXT, "g", 3)
        self.assertEqual(len(entries), 4)
        self.assertEqual(entries[0].group, "📺央视频道")
        self.assertEqual([e.url for e in entries[:2]], ["http://a.com/cctv1.m3u8", "http://b.com/cctv1.m3u8"])
        self.assertEqual(entries[-1].name, "江苏城市")
        self.assertEqual(entries[-1].group, "☘️江苏频道")

    def test_meta_group_skipped(self):
        entries = parse.parse_tvbox(TXT, "g", 3)
        self.assertNotIn("2026-10-12 11:25:50", [e.name for e in entries])


class ParseBareTest(unittest.TestCase):
    def test_bare_list(self):
        entries = parse.parse_any(BARE, "manual", 0)
        self.assertEqual([e.name for e in entries], ["CCTV-1", "湖南卫视"])
        self.assertEqual(entries[0].source_rank, 0)

    def test_detect_format(self):
        self.assertEqual(parse.detect_format(M3U), "m3u")
        self.assertEqual(parse.detect_format(TXT), "tvbox")
        self.assertEqual(parse.detect_format(BARE), "tvbox")
        self.assertEqual(parse.detect_format("just some text"), "unknown")


class UpdateTimeTest(unittest.TestCase):
    def test_extract_from_m3u(self):
        text = '#EXTINF:-1 tvg-id="更新时间", 2026-12-09 18:14:03\nhttp://x\n'
        self.assertEqual(parse.extract_update_time(text), "2026-12-09 18:14:03")

    def test_extract_from_tvbox(self):
        self.assertEqual(parse.extract_update_time(TXT), "2026-10-12 11:25:50")

    def test_missing_returns_empty(self):
        self.assertEqual(parse.extract_update_time("#EXTM3U\nhttp://a.com/x"), "")


if __name__ == "__main__":
    unittest.main()
