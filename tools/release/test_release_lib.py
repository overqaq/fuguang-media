#!/usr/bin/env python3
"""发版流水线纯逻辑回归测试（版本号 / 中文更新日志 / update.json）。"""
from __future__ import annotations

import hashlib
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import release_lib as r  # noqa: E402

GRADLE = """
        versionCode = 1
        versionName = "0.0.1"
"""


def test_读版本号():
    assert r.read_versions(GRADLE) == (1, "0.0.1")


def test_patch_递增_code_加一_name_进一位():
    text, info = r.bump_versions(GRADLE, "patch")
    assert info == {"oldCode": 1, "oldName": "0.0.1", "newCode": 2, "newName": "0.0.2"}
    assert "versionCode = 2" in text and 'versionName = "0.0.2"' in text
    # 只动这两行，别把文件里别的 versionCode 字样带进去
    assert text.count("versionCode") == GRADLE.count("versionCode")


def test_minor_归零_patch():
    _, info = r.bump_versions('versionCode = 7\nversionName = "1.2.9"', "minor")
    assert info["newName"] == "1.3.0" and info["newCode"] == 8


def test_提交分类():
    assert r.classify_commit("修复 CCTV-8 音频判死误杀") == "修复"
    assert r.classify_commit("网站打包成源一期：接入 360/非凡/量子") == "新增"
    assert r.classify_commit("优化首页首屏加载与切台手感") == "优化"
    assert r.classify_commit("fix: 播放器切源崩溃") == "修复"
    assert r.classify_commit("整理一批文档") == "其他"


def test_日志清洗掉内部黑话():
    assert r.clean_subject("fix(update): 修好 OTA 拉不到清单（雷872）") == "修好 OTA 拉不到清单"
    assert r.clean_subject("源线更新（雷860-863）") == "源线更新"


def test_日志按三段分组并去重():
    subjects = [
        "网站打包成源一期：接入 360/非凡/量子三路影视站",
        "修复 CCTV-2/CCTV-4 补源与音频判死（雷831）",
        "优化首页首屏加载",
        "优化切台手感",
        "优化切台手感",          # 重复
        "整理文档",
    ]
    text = r.build_changelog(subjects)
    assert "【新增】" in text and "【修复】" in text and "【优化】" in text and "【其他】" in text
    assert text.index("【新增】") < text.index("【修复】") < text.index("【优化】")
    assert text.count("优化切台手感") == 1
    assert "雷831" not in text


def test_空日志有兜底():
    assert r.build_changelog([]) == "- 稳定性与体验优化"


def test_manifest_字段齐_sha256_真算(tmp_path):
    apk = tmp_path / "fuguang-0.0.2.apk"
    apk.write_bytes(b"PK\x03\x04fakeapk")
    m = r.build_manifest(str(apk), 2, "0.0.2", "【新增】\n- 测试", "https://x/f.apk",
                         mirrors=["https://ghfast.top/"])
    assert m["versionCode"] == 2 and m["versionName"] == "0.0.2"
    assert m["sha256"] == hashlib.sha256(b"PK\x03\x04fakeapk").hexdigest()
    assert m["sizeBytes"] == len(b"PK\x03\x04fakeapk")
    assert m["downloadUrl"] == "https://x/f.apk"
    assert m["mirrors"] == ["https://ghfast.top/"]
    assert m["releaseNotes"].startswith("【新增】")
    assert m["force"] is False and m["publishedAt"]
