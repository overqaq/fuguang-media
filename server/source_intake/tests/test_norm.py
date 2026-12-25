#!/usr/bin/env python3
"""通用规范化层单测：URL 指纹 / 频道名归一 / 分类 / tvg-id 对齐。"""

import unittest

from server.source_intake import norm


class UrlKeyTest(unittest.TestCase):
    def test_http_https_fold(self):
        self.assertEqual(
            norm.url_key("http://a.com:8080/live/x.m3u8?token=AbC"),
            norm.url_key("https://a.com:8080/live/x.m3u8?token=AbC"),
        )

    def test_query_and_token_kept_verbatim(self):
        key = norm.url_key("https://a.com/live.m3u8?streamid=AbC&livekey=xyz")
        self.assertEqual(key, "a.com/live.m3u8?streamid=AbC&livekey=xyz")
        # 大小写敏感：不能把小写化当去重
        self.assertNotEqual(
            norm.url_key("http://a.com/X.m3u8"), norm.url_key("http://a.com/x.m3u8")
        )

    def test_non_http_scheme_kept(self):
        self.assertEqual(norm.url_key("rtmp://a.com/live/x"), "rtmp://a.com/live/x")
        self.assertNotEqual(
            norm.url_key("rtmp://a.com/live/x"), norm.url_key("http://a.com/live/x")
        )

    def test_placeholder_token_untouched(self):
        self.assertEqual(
            norm.url_key("http://a.com/{{TOKEN_ab12}}/x.m3u8"), "a.com/{{TOKEN_ab12}}/x.m3u8"
        )


class InternalTest(unittest.TestCase):
    def test_rtp_udp_multicast_private(self):
        self.assertTrue(norm.is_internal_only("rtp://239.1.2.3:4120"))
        self.assertTrue(norm.is_internal_only("udp://239.1.2.3:4120"))
        self.assertTrue(norm.is_internal_only("http://192.168.2.1:10000/udp/225.1.8.193:4120"))
        self.assertTrue(norm.is_internal_only("http://10.0.0.5/live.m3u8"))
        self.assertTrue(norm.is_internal_only("http://239.1.2.3/live.m3u8"))
        self.assertFalse(norm.is_internal_only("http://115.231.230.30:9901/hls/x.m3u8"))
        self.assertFalse(norm.is_internal_only("https://live.zbds.top/tv/iptv4.m3u"))


class ChannelKeyTest(unittest.TestCase):
    def test_cctv_variants_share_key(self):
        keys = {
            norm.channel_key("CCTV-1"),
            norm.channel_key("CCTV1"),
            norm.channel_key("cctv1高清"),
            norm.channel_key("CCTV-1综合"),
            norm.channel_key("cctv1 综合频道"),
        }
        self.assertEqual(keys, {"cctv1"})

    def test_cctv5plus_stays_distinct(self):
        self.assertEqual(norm.channel_key("CCTV-5+"), "cctv5+")
        self.assertEqual(norm.channel_key("CCTV-5"), "cctv5")

    def test_cctv4k_is_channel_not_quality(self):
        self.assertEqual(norm.channel_key("CCTV-4K"), "cctv4k")
        self.assertEqual(norm.channel_key("CCTV8K超高清"), "cctv8k")

    def test_traditional_and_width(self):
        self.assertEqual(norm.channel_key("鳳凰衛視"), "凤凰卫视")
        self.assertEqual(norm.channel_key("ＣＣＴＶ－１"), "cctv1")

    def test_display_name_key_for_epg(self):
        self.assertEqual(norm.display_name_key("CCTV-1 综合频道"), "cctv1综合")
        self.assertEqual(norm.display_name_key("鳳凰衛視中文台"), "凤凰卫视中文")
        self.assertEqual(
            norm.display_name_key("CCTV1综合"), norm.display_name_key("CCTV-1综合")
        )


class ClassifyTest(unittest.TestCase):
    def test_core_classes(self):
        self.assertEqual(norm.classify("CCTV-1", "央视频道"), "央视")
        self.assertEqual(norm.classify("CGTN", ""), "央视")
        self.assertEqual(norm.classify("湖南卫视", ""), "卫视")
        self.assertEqual(norm.classify("东方卫视", "📡卫视频道"), "卫视")

    def test_hmt_before_satellite(self):
        self.assertEqual(norm.classify("凤凰卫视", "卫视频道"), "港澳台")
        self.assertEqual(norm.classify("香港卫视", "卫视"), "港澳台")
        self.assertEqual(norm.classify("TVB星河", ""), "港澳台")

    def test_local(self):
        self.assertEqual(norm.classify("江苏城市", "☘️江苏频道"), "地方")
        self.assertEqual(norm.classify("北京新闻", "北京频道"), "地方")
        self.assertEqual(norm.classify("黑龙江都市", ""), "地方")

    def test_other(self):
        self.assertEqual(norm.classify("CNN", "News"), "其他")
        self.assertEqual(norm.classify("CHC动作电影", "🎬电影频道"), "其他")
        self.assertEqual(norm.classify("NewTV炫舞未来", "NewTV"), "其他")


class AlignTest(unittest.TestCase):
    def setUp(self):
        self.table = norm.build_channel_table(
            [("cctv1", "CCTV-1"), ("广东体育", "广东体育"), ("凤凰中文", "凤凰中文")]
        )

    def test_align_by_id_and_name(self):
        self.assertEqual(norm.align_tvg_id("CCTV-1综合", "", self.table), "cctv1")
        self.assertEqual(norm.align_tvg_id("CCTV1", "CCTV1", self.table), "cctv1")
        self.assertEqual(norm.align_tvg_id("广东体育", "", self.table), "广东体育")
        self.assertEqual(norm.align_tvg_id("Phoenix Chinese", "凤凰中文", self.table), "凤凰中文")

    def test_no_guess_returns_empty(self):
        self.assertEqual(norm.align_tvg_id("某个不存在的台", "unknown.id", self.table), "")
        self.assertEqual(norm.align_tvg_id("", "", self.table), "")


if __name__ == "__main__":
    unittest.main()
