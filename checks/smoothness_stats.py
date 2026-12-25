#!/usr/bin/env python3
"""Smoothness gate analyser for the fanqie Android app (smooth-A ⑫).

Inputs:
  * logcat lines produced by the app: SWITCH_FRAME (switch-to-picture latency)
    and PLAY_TIMEOUT (8s first-frame window that forced a source switch);
  * `dumpsys gfxinfo <pkg>` output for the jank percentage.

Outputs p50/p90/max of SWITCH_FRAME, the >=1500ms / >=3000ms shares, the jank
percentage, and -- for the box p90 budget -- how much of p90 is explained by
switches that contained a PLAY_TIMEOUT (the "probe says OK, player paints
nothing" sources). It also reports the preconnected subset so smooth-A ③ can
be judged against the same sample set.

Fix2 adds the dead-source switch-window group next to p50/p90/max/jank:
  dead_windows          = SWITCH_SOURCE reason=first_frame_timeout/error count
  dead_window_ms_total  = dead_windows * 8000 (one first-frame window each)
  dead_sources          = distinct from_url= values (falls back to from=host#rank
                          for pre-fix logcat files that did not log the URL)

Exit codes: 0 = PASS (or data printed when --no-fail), 1 = threshold fail /
insufficient samples, 2 = usage error.
"""

from __future__ import annotations

import argparse
import math
import re
import sys
from dataclasses import dataclass

SWITCH_RE = re.compile(r"SWITCH_FRAME\b.*?\belapsed_ms=(\d+)")
SWITCH_CHANNEL_RE = re.compile(r"SWITCH_FRAME\b.*?\bchannel=([^\s]+)")
SWITCH_PRECON_RE = re.compile(r"SWITCH_FRAME\b.*?\bpreconnected=(true|false)")
TIMEOUT_RE = re.compile(r"PLAY_TIMEOUT\b")
DEAD_SWITCH_RE = re.compile(r"SWITCH_SOURCE\b.*?\breason=first_frame_(timeout|error)\b")
DEAD_FROM_URL_RE = re.compile(r"\bfrom_url=(\S+)")
DEAD_FROM_RE = re.compile(r"\bfrom=(\S+)")
DEAD_CHANNEL_RE = re.compile(r"\bchannel=(\S+)")
TS_RE = re.compile(r"^(\d{2})-(\d{2})\s+(\d{2}):(\d{2}):(\d{2})\.(\d{3})")
TOTAL_FRAMES_RE = re.compile(r"Total frames rendered:\s*(\d+)")
JANKY_RE = re.compile(r"Janky frames(?: \(legacy\))?:\s*(\d+)\s*\(([\d.]+)%\)")

DEAD_WINDOW_MS = 8000


PROFILES = {
    # Owner acceptance lines (2026-12-09): p230 box hardware floor vs phone/AVD.
    "box": {"p90_ms": 3000, "jank_pct": 30.0},
    "phone": {"p90_ms": 1500, "jank_pct": 5.0},
}


@dataclass
class SwitchSample:
    elapsed_ms: int
    channel: str
    preconnected: bool | None
    timestamp: str | None
    timeout_in_window: bool = False


@dataclass
class DeadWindow:
    reason: str
    source: str
    channel: str | None
    timestamp: str | None


def nearest_rank(sorted_values: list[int], percentile: float) -> int | None:
    if not sorted_values:
        return None
    index = max(0, math.ceil(percentile * len(sorted_values)) - 1)
    return sorted_values[min(index, len(sorted_values) - 1)]


def parse_switch_samples(text: str) -> list[SwitchSample]:
    samples: list[SwitchSample] = []
    window_has_timeout = False
    for line in text.splitlines():
        timestamp_match = TS_RE.match(line)
        timestamp = timestamp_match.group(0) if timestamp_match else None
        if TIMEOUT_RE.search(line):
            window_has_timeout = True
        switch_match = SWITCH_RE.search(line)
        if switch_match:
            preconnect_match = SWITCH_PRECON_RE.search(line)
            channel_match = SWITCH_CHANNEL_RE.search(line)
            samples.append(
                SwitchSample(
                    elapsed_ms=int(switch_match.group(1)),
                    channel=channel_match.group(1) if channel_match else "?",
                    preconnected=(
                        preconnect_match.group(1) == "true" if preconnect_match else None
                    ),
                    timestamp=timestamp,
                    timeout_in_window=window_has_timeout,
                )
            )
            # A SWITCH_FRAME closes the attempt window; the next timeout belongs
            # to the next (possibly preempted) switch.
            window_has_timeout = False
    return samples


def parse_dead_windows(text: str) -> list[DeadWindow]:
    """Counts dead-rank1 switch windows in the supplied run log.

    New logs carry ``from_url=``; older evidence only has ``from=host#rank``.
    The fallback keeps the triage replay comparable without inventing a URL.
    """
    windows: list[DeadWindow] = []
    for line in text.splitlines():
        match = DEAD_SWITCH_RE.search(line)
        if not match:
            continue
        url_match = DEAD_FROM_URL_RE.search(line)
        tag_match = DEAD_FROM_RE.search(line)
        channel_match = DEAD_CHANNEL_RE.search(line)
        timestamp_match = TS_RE.match(line)
        windows.append(
            DeadWindow(
                reason=match.group(1),
                source=(
                    url_match.group(1)
                    if url_match
                    else (tag_match.group(1) if tag_match else "?")
                ),
                channel=channel_match.group(1) if channel_match else None,
                timestamp=timestamp_match.group(0) if timestamp_match else None,
            )
        )
    return windows


def summarize(values: list[int]) -> dict[str, int | None]:
    ordered = sorted(values)
    return {
        "n": len(ordered),
        "p50": nearest_rank(ordered, 0.50),
        "p75": nearest_rank(ordered, 0.75),
        "p90": nearest_rank(ordered, 0.90),
        "p95": nearest_rank(ordered, 0.95),
        "max": ordered[-1] if ordered else None,
    }


def parse_gfxinfo(text: str) -> dict[str, float | int | None]:
    total_match = TOTAL_FRAMES_RE.search(text)
    janky_match = JANKY_RE.search(text)
    total = int(total_match.group(1)) if total_match else None
    janky = int(janky_match.group(1)) if janky_match else None
    jank_pct = float(janky_match.group(2)) if janky_match else None
    if jank_pct is None and total and janky is not None:
        jank_pct = janky * 100.0 / total
    return {"total_frames": total, "janky_frames": janky, "jank_pct": jank_pct}


def fmt(value: int | float | None, suffix: str = "") -> str:
    if value is None:
        return "n/a"
    if isinstance(value, float):
        return f"{value:.1f}{suffix}"
    return f"{value}{suffix}"


def analyse(logcat_text: str, gfxinfo_text: str, requested_samples: int, profile: str) -> tuple[str, bool]:
    profile_cfg = PROFILES[profile]
    all_samples = parse_switch_samples(logcat_text)
    samples = all_samples[-requested_samples:] if requested_samples > 0 and all_samples else all_samples
    values = [sample.elapsed_ms for sample in samples]
    stats = summarize(values)
    gfx = parse_gfxinfo(gfxinfo_text)

    ge_1500 = sum(1 for value in values if value >= 1500)
    ge_3000 = sum(1 for value in values if value >= 3000)
    timed_out = [sample for sample in samples if sample.timeout_in_window]
    clean_values = [sample.elapsed_ms for sample in samples if not sample.timeout_in_window]
    clean_stats = summarize(clean_values)
    preconnected_values = [sample.elapsed_ms for sample in samples if sample.preconnected is True]
    preconnected_stats = summarize(preconnected_values)
    dead_windows = parse_dead_windows(logcat_text)
    dead_sources = {window.source for window in dead_windows if window.source != "?"}
    dead_by_reason = {
        reason: sum(1 for window in dead_windows if window.reason == reason)
        for reason in ("timeout", "error")
    }

    p90 = stats["p90"]
    jank_pct = gfx["jank_pct"]
    sample_ok = requested_samples <= 0 or len(samples) >= requested_samples
    p90_ok = p90 is not None and p90 <= profile_cfg["p90_ms"]
    jank_ok = jank_pct is not None and jank_pct <= profile_cfg["jank_pct"]
    if samples:
        first_ts = next((sample.timestamp for sample in samples if sample.timestamp), None)
        last_ts = next((sample.timestamp for sample in reversed(samples) if sample.timestamp), None)
        window_line = f"window={first_ts or '?'} .. {last_ts or '?'}"
    else:
        window_line = "window=n/a"

    lines = [
        f"== smoothness gate ({profile}) ==",
        f"samples={stats['n']}/{requested_samples if requested_samples > 0 else 'all'} {window_line}",
        (
            f"SWITCH_FRAME p50={fmt(stats['p50'])} p75={fmt(stats['p75'])} "
            f"p90={fmt(stats['p90'])} p95={fmt(stats['p95'])} max={fmt(stats['max'])} ms"
        ),
        (
            f"buckets: <1500={len(values) - ge_1500} "
            f">=1500={ge_1500} ({ge_1500 * 100.0 / len(values):.1f}%) "
            f">=3000={ge_3000} ({ge_3000 * 100.0 / len(values):.1f}%)"
            if values
            else "buckets: n/a"
        ),
        (
            f"PLAY_TIMEOUT switches={len(timed_out)} ({len(timed_out) * 100.0 / len(values):.1f}%) "
            f"p90(all)={fmt(p90)} p90(no-timeout)={fmt(clean_stats['p90'])} "
            f"n(no-timeout)={clean_stats['n']}"
            if values
            else "PLAY_TIMEOUT switches=n/a"
        ),
        (
            f"preconnected: n={preconnected_stats['n']} p50={fmt(preconnected_stats['p50'])} "
            f"p90={fmt(preconnected_stats['p90'])} max={fmt(preconnected_stats['max'])} ms"
            if preconnected_stats["n"]
            else "preconnected: n=0 (no focus-dwell sample in this run)"
        ),
        (
            f"dead_windows={len(dead_windows)} "
            f"dead_window_ms_total={len(dead_windows) * DEAD_WINDOW_MS} "
            f"dead_sources={len(dead_sources)} window_ms={DEAD_WINDOW_MS} "
            f"reasons=timeout:{dead_by_reason['timeout']},error:{dead_by_reason['error']}"
        ),
        (
            f"gfxinfo: frames={fmt(gfx['total_frames'])} janky={fmt(gfx['janky_frames'])} "
            f"jank={fmt(jank_pct, '%')}"
            if gfx["jank_pct"] is not None
            else "gfxinfo: n/a (no Janky frames line)"
        ),
        (
            f"verdict: samples={'PASS' if sample_ok else 'FAIL'} "
            f"p90<={profile_cfg['p90_ms']}ms={'PASS' if p90_ok else 'FAIL'} "
            f"jank<={profile_cfg['jank_pct']:.0f}%={'PASS' if jank_ok else 'FAIL'} "
            f"OVERALL={'PASS' if sample_ok and p90_ok and jank_ok else 'FAIL'}"
        ),
    ]
    return "\n".join(lines), bool(sample_ok and p90_ok and jank_ok)


SELF_TEST_LOGCAT = """\
12-09 16:00:01.000 I/FanqieBoot( 100): SWITCH_FRAME channel=cctv1 elapsed_ms=500 source=1 preconnected=true
12-09 16:00:03.000 I/FanqieBoot( 100): SWITCH_FRAME channel=cctv2 elapsed_ms=800 source=2 preconnected=false
12-09 16:00:04.000 I/FanqieBoot( 100): SWITCH_FRAME channel=cctv3 elapsed_ms=900 source=1 preconnected=false
12-09 16:00:05.000 I/FanqieBoot( 100): SWITCH_FRAME channel=cctv4 elapsed_ms=1200 source=1 preconnected=false
12-09 16:00:06.000 I/FanqieBoot( 100): SWITCH_FRAME channel=cctv5 elapsed_ms=1500 source=1 preconnected=false
12-09 16:00:07.000 I/FanqieBoot( 100): SWITCH_FRAME channel=cctv6 elapsed_ms=1800 source=1 preconnected=false
12-09 16:00:08.000 I/FanqieBoot( 100): SWITCH_FRAME channel=cctv7 elapsed_ms=2500 source=1 preconnected=false
12-09 16:00:09.000 I/FanqieBoot( 100): SWITCH_FRAME channel=cctv8 elapsed_ms=3200 source=1 preconnected=false
12-09 16:00:10.000 I/FanqieBoot( 100): SWITCH_FRAME channel=cctv9 elapsed_ms=4000 source=1 preconnected=false
12-09 16:00:10.200 I/FanqieRoute( 100): SWITCH_SOURCE reason=first_frame_timeout channel=cctv10 from=dead.example.com#1 from_url=http://dead.example.com/a.m3u8 to=alive.example.com#2 from_rank=1 to_rank=2 waited_ms=8000 breaker=CLOSED
12-09 16:00:10.300 I/FanqieRoute( 100): SWITCH_SOURCE reason=first_frame_error channel=cctv11 from=err.example.com#1 from_url=http://err.example.com/b.m3u8 to=alive.example.com#2 from_rank=1 to_rank=2 attempts=1 breaker=CLOSED
12-09 16:00:10.400 I/FanqieRoute( 100): SWITCH_SOURCE reason=first_frame_timeout channel=cctv12 from=dead.example.com#1 from_url=http://dead.example.com/a.m3u8 to=alive.example.com#2 from_rank=1 to_rank=2 waited_ms=8000 breaker=CLOSED
12-09 16:00:10.500 I/FanqieRoute( 100): PLAY_TIMEOUT category=iptv url=dead#1
12-09 16:00:11.000 I/FanqieBoot( 100): SWITCH_FRAME channel=cctv10 elapsed_ms=6000 source=1 preconnected=false
"""

SELF_TEST_GFX = """\
Total frames rendered: 100
Janky frames: 25 (25.00%)
"""


def self_test() -> int:
    report, passed = analyse(SELF_TEST_LOGCAT, SELF_TEST_GFX, 10, "phone")
    checks = {
        "p50=1500": "p50=1500" in report,
        "p90=4000": "p90=4000" in report,
        "max=6000": "max=6000" in report,
        ">=1500=6": ">=1500=6" in report,
        ">=3000=3": ">=3000=3" in report,
        "timeout switches=1": "PLAY_TIMEOUT switches=1" in report,
        "p90(no-timeout)=4000": "p90(no-timeout)=4000" in report,
        "preconnected n=1": "preconnected: n=1" in report,
        "dead_windows=3": "dead_windows=3" in report,
        "dead_window_ms_total=24000": "dead_window_ms_total=24000" in report,
        "dead_sources=2": "dead_sources=2" in report,
        "jank=25.0%": "jank=25.0%" in report,
        "verdict sample PASS": "samples=PASS" in report,
    }
    failed = [name for name, ok in checks.items() if not ok]
    print("== self-test ==")
    for name, ok in checks.items():
        print(f"  {'PASS' if ok else 'FAIL'} {name}")
    print("self-test:", "PASS" if not failed else "FAIL")
    if failed:
        print(report)
        return 1
    # The fixture deliberately exceeds the phone line (p90 4000ms): the gate
    # verdict is FAIL, which proves threshold evaluation works.
    print(f"fixture gate verdict: {'PASS' if passed else 'FAIL (expected: p90 4000ms > 1500ms)'}")
    return 0


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(add_help=True)
    parser.add_argument("--logcat")
    parser.add_argument("--gfxinfo")
    parser.add_argument("--samples", type=int, default=30)
    parser.add_argument("--profile", choices=sorted(PROFILES), default="phone")
    parser.add_argument("--strict", action="store_true")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args(argv[1:])

    if args.self_test:
        return self_test()
    if not args.logcat:
        print("ERROR: --logcat is required (or use --self-test)")
        return 2
    try:
        with open(args.logcat, encoding="utf-8", errors="replace") as handle:
            logcat_text = handle.read()
    except OSError as error:
        print(f"ERROR: cannot read logcat: {error}")
        return 2
    gfxinfo_text = ""
    if args.gfxinfo:
        try:
            with open(args.gfxinfo, encoding="utf-8", errors="replace") as handle:
                gfxinfo_text = handle.read()
        except OSError as error:
            print(f"ERROR: cannot read gfxinfo: {error}")
            return 2

    report, passed = analyse(logcat_text, gfxinfo_text, args.samples, args.profile)
    print(report)
    if args.strict and not passed:
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
