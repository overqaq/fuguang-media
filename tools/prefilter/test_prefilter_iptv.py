"""prefilter_iptv 的新增纯函数测试：流地址指纹、分片 URI、别名表。

跑法：python3 -m pytest tools/prefilter -q
"""

import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import prefilter_iptv as pf  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))


def test_轮换token不影响流指纹():
    a = "https://cdn.example.com/live/cctv1.m3u8?ts=1700000000&sign=abc123"
    b = "https://cdn.example.com/live/cctv1.m3u8?ts=1700999999&sign=zzz999"
    assert pf.canonical_stream_key(a) == pf.canonical_stream_key(b)


def test_不同路径不同主机算不同流():
    assert pf.canonical_stream_key("https://a.com/live/cctv1.m3u8") != \
        pf.canonical_stream_key("https://a.com/live/cctv1_720.m3u8")
    assert pf.canonical_stream_key("https://a.com/live/cctv1.m3u8") != \
        pf.canonical_stream_key("https://b.com/live/cctv1.m3u8")


def test_稳定参数要保留():
    # 清晰度是真实区别，不能当 token 丢掉
    assert pf.canonical_stream_key("https://a.com/l.m3u8?br=720") != \
        pf.canonical_stream_key("https://a.com/l.m3u8?br=1080")


def test_大小写和尾斜杠归一():
    assert pf.canonical_stream_key("https://A.COM/live/CCTV1.m3u8/") == \
        pf.canonical_stream_key("https://a.com/live/cctv1.m3u8")


def test_相对分片地址按playlist解析():
    assert pf.resolve_uri("https://a.com/live/x/m3u8", "seg1.ts") == "https://a.com/live/x/seg1.ts"
    assert pf.resolve_uri("https://a.com/live/x/m3u8", "/abs/seg1.ts") == "https://a.com/abs/seg1.ts"
    assert pf.resolve_uri("https://a.com/x.m3u8", "https://cdn.b.com/s.ts") == "https://cdn.b.com/s.ts"
    assert pf.resolve_uri("https://a.com/x.m3u8", "") == ""


def test_取第一个分片():
    media = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4.0,\nseg-101.ts\n#EXTINF:4.0,\nseg-102.ts\n"
    assert pf.first_stream_uri(media) == "seg-101.ts"


def test_主列表先取变体():
    master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2000000\n720.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=800000\n480.m3u8\n"
    assert pf.first_stream_uri(master) == "720.m3u8"


def test_空正文取不到分片():
    assert pf.first_stream_uri("") == ""
    assert pf.first_stream_uri("#EXTM3U\n#EXT-X-ENDLIST\n") == ""


def test_别名表格式合法():
    path = os.path.join(HERE, "channel_aliases.json")
    assert os.path.isfile(path), "缺 channel_aliases.json"
    data = json.load(open(path, encoding="utf-8"))
    assert isinstance(data, dict) and data
    for key, value in data.items():
        assert key == key.strip().lower(), f"键必须是规范化小写: {key}"
        assert value == value.strip().lower(), f"值必须是规范化小写: {value}"
        assert key != value, f"别名指向自己: {key}"


def test_别名真的生效():
    assert pf.normalize_channel("CCTV-1 综合") == pf.normalize_channel("CCTV综合")
    assert pf.normalize_channel("CCTV-1综合") == pf.normalize_channel("cctv1")


def test_分片验真至少要拿到字节():
    # 正文里没有分片行 → 直接判不能出帧，不发请求
    ok, size, _ms, err = pf.verify_frames(
        "https://a.com/x.m3u8", b"#EXTM3U\n#EXT-X-ENDLIST\n", {}, 1.0, "", 50_000
    )
    assert ok is False
    assert err == "no_segment_in_playlist"


def test_tvbox显示名不能当URL_雷747():
    # 公开清单常见 `url$IPV4•线路1`：$ 后面是显示名不是 header，必须切掉
    url, headers = pf._split_url_headers("http://a.com/cctv1.m3u8$IPV4•线路1")
    assert url == "http://a.com/cctv1.m3u8"
    assert headers == {}


def test_tvbox_header_仍然解析():
    url, headers = pf._split_url_headers(
        "http://a.com/x.m3u8$User-Agent=Lib/1.0&Referer=http://r.com")
    assert url == "http://a.com/x.m3u8"
    assert headers.get("User-Agent") == "Lib/1.0"


def test_咪咕与码率马甲名归一_雷748():
    # 咪咕零填充命名、山东移动 8M 码率后缀，都是同一台的马甲
    for alias in ("CCTV-01咪咕", "CCTV-1咪咕", "CCTV-18"):
        assert pf.normalize_channel(alias) == pf.normalize_channel("CCTV-1"), alias
    assert pf.normalize_channel("CCTV-108") == pf.normalize_channel("CCTV-10")
    assert pf.normalize_channel("CCTV-5+咪咕") == pf.normalize_channel("CCTV-5+")
    assert pf.normalize_channel("CCTV4欧洲 8M1080") == pf.normalize_channel("CCTV4欧洲")
