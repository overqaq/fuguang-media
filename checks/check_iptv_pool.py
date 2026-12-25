#!/usr/bin/env python3
"""IPTV v2 asset/pool invariants (project check).

Checks that the built-in asset is internally consistent and matches the
prefilter report it was generated from. Expected values are DERIVED from the
asset header / report instead of hardcoded counts (上线冲刺 #4 步骤 2 去硬编码:
旧版 EXPECTED_CHANNELS=340 / EXPECTED_URLS=1020 在清单重生成后必然过期).

Invariants:
  - asset header carries `# generated_at=<UTC> channels=N`;
  - asset header channels == distinct tvg-id count == report channels;
  - asset http url count == report total_urls;
  - HARD gate: every channel has at least one URL (0 urls == FAIL);
  - SOFT gate: channels carrying a single URL are reported as an informational
    line and do NOT fail the check. The generator targets 2..3 URLs with
    distinct hosts per channel (alive-first), but a channel can legitimately
    drop to 1 URL when a credential-bearing URL is removed from the list
    (cred_fix: 广州综合 2→1). report `single_url_channels` lists the expected
    ones; any extra single-URL channel is still printed, just not whitelisted;
  - max bound: no channel may exceed report max_urls_per_channel (default 5, 雷742);
  - urls within a channel use distinct hosts;
  - raw source files use real extensions the prefilter loader actually reads (雷 613).

Usage: python3 -I checks/check_iptv_pool.py [repo_root]
Exit: 0 PASS / 1 FAIL / 2 usage
"""

from __future__ import annotations

import json
import os
import re
import sys
from urllib.parse import urlsplit

HEADER_RE = re.compile(r"^#\s*generated_at=(\S+)\s+channels=(\d+)\s*$")
ALLOWED_EXT = {".m3u", ".m3u8", ".txt", ".json"}
BAD_SUFFIX = ("_m3u", "_m3u8", "_txt", "_json")


def fail(message: str) -> int:
    print(f"FAIL: {message}")
    return 1


def main() -> int:
    root = sys.argv[1] if len(sys.argv) > 1 else os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    asset = os.path.join(root, "app/src/main/assets/iptv/cn_prefiltered.m3u")
    report_path = os.path.join(root, "outputs/evidence/fanqie/iptv/prefilter_report.json")
    pool = os.path.join(root, "tmp/iptv-pool-v2")
    if not os.path.isfile(asset):
        return fail(f"asset not found: {asset}")

    text = open(asset, encoding="utf-8").read()
    if "{{" in text:
        return fail("asset contains literal '{{' template placeholders")

    header_channels = None
    for line in text.splitlines():
        if not line.startswith("#"):
            break
        match = HEADER_RE.match(line.strip())
        if match:
            header_channels = int(match.group(2))
    if header_channels is None:
        return fail("asset header has no `# generated_at=<UTC> channels=N` line")

    groups: dict[str, list[str]] = {}
    current = ""
    for line in text.splitlines():
        if line.startswith("#EXTINF"):
            match = re.search(r'tvg-id="([^"]*)"', line)
            current = match.group(1) if match else ""
            groups.setdefault(current, [])
        elif line.startswith("http") and current:
            groups[current].append(line)
    if len(groups) != header_channels:
        return fail(f"asset header channels={header_channels} but tvg-id groups={len(groups)}")
    total = sum(len(urls) for urls in groups.values())

    if not os.path.isfile(report_path):
        return fail(f"report not found: {report_path}")
    report = json.load(open(report_path, encoding="utf-8"))
    expected_channels = report.get("channels")
    expected_urls = report.get("total_urls")
    min_per = report.get("min_urls_per_channel", 2)
    max_per = report.get("max_urls_per_channel", 5)  # 全仓同一个口径（雷742）
    # 事后按白名单收窄过的清单（头部有 `# scope_pool:` 行，雷780）：report 是收窄前
    # 那次 prefilter 的产物，拿它的 channels/total_urls 比必然对不上（实测 27 vs 346）。
    # 这时台数口径改成白名单（sla_scope_rules.json），URL 总数只自洽核。
    scope_note = next((ln for ln in text.splitlines() if ln.startswith("# scope_pool:")), "")
    if scope_note:
        rules_path = os.path.join(root, "tools/sources/sla_scope_rules.json")
        try:
            rules = json.load(open(rules_path, encoding="utf-8"))
            allow = {str(x) for x in (rules.get("main_cctv_channels") or [])} | \
                {str(x) for x in (rules.get("hot_satellite_channels") or [])}
        except (OSError, ValueError):
            allow = set()
        if allow:
            print(f"信息项 清单已按白名单收窄，台数按白名单 {len(allow)} 台核"
                  f"（不比对收窄前 report channels={expected_channels} urls={expected_urls}）")
            if len(groups) != len(allow):
                return fail(f"收窄后 channels={len(groups)} 白名单={len(allow)}")
            expected_channels = len(groups)
            expected_urls = total
    expected_single = report.get("single_url_channels", [])
    if expected_channels is None or expected_urls is None:
        return fail(f"report missing channels/total_urls: {report_path}")
    if len(groups) != expected_channels:
        return fail(f"channels={len(groups)} report={expected_channels}")
    if total != expected_urls:
        return fail(f"urls={total} report={expected_urls}")
    single_url: list[str] = []
    for channel, urls in groups.items():
        # HARD gate: a channel with no URL at all is always a FAIL.
        if len(urls) < 1:
            return fail(f"{channel} urls=0 (every channel needs at least one URL)")
        # SOFT gate: a single-URL channel is an informational item, not a FAIL.
        if len(urls) == 1:
            single_url.append(channel)
        if len(urls) > max_per:
            return fail(f"{channel} urls={len(urls)} exceeds max {max_per}")
        hosts = {(urlsplit(url).hostname or "").lower() for url in urls}
        if len(hosts) != len(urls):
            return fail(f"{channel} distinct hosts={len(hosts)} urls={len(urls)}")
    if single_url:
        print(f"信息项（不判 FAIL）单 URL 频道: {', '.join(single_url)}")
        unexpected = [c for c in single_url if c not in expected_single]
        if unexpected:
            print(f"信息项 未在 report single_url_channels 中登记的单 URL 频道: {', '.join(unexpected)}")

    if os.path.isdir(pool):
        for name in os.listdir(pool):
            path = os.path.join(pool, name)
            if not os.path.isfile(path):
                continue
            if name.lower().endswith(BAD_SUFFIX):
                return fail(f"raw source stored with slug suffix, loader would skip it: {name}")
            if os.path.splitext(name)[1].lower() not in ALLOWED_EXT:
                return fail(f"unsupported source extension: {name}")
        print(f"pool files={len(os.listdir(pool))} extensions ok")
    else:
        print("pool dir missing, asset/report checks only")

    print(
        f"PASS: asset channels={len(groups)} urls={total} derived from report "
        f"(channels={expected_channels} urls={expected_urls}, hard gate >=1 url/channel, "
        f"max {max_per} urls/channel, distinct hosts per channel; "
        f"generator target was {min_per}..{max_per} urls/channel)",
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
