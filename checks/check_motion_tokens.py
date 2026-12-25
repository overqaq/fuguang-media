#!/usr/bin/env python3
"""Motion-token gate (smooth-A, planner U2 final 2026-12-09; smooth-B widened).

Rules:
  * short 100ms / medium 150ms / long 200ms live in one place:
    app/src/main/java/com/fanqie/media/ui/theme/DesignTokens.kt
  * every animation duration is capped at 300ms;
  * no animation call in app/src/main may carry a literal duration. A call such
    as tween(200) or durationMillis = 200 fails; it must reference
    DesignTokens.Motion.* or a caller-supplied named token (TvMotionTokens.*);
  * smooth-B ⑨: the scan explicitly covers every Kotlin file under
    app/src/main/java/com/fanqie/media/ui/phone/** (the phone surface where the
    new focus/fling/expand animations live) and every XML resource, so a
    hard-coded duration can no longer hide in a phone-only file or an animator;
  * smooth-A TV plumbing: a tween(...) duration may be an identifier such as a
    TvMotionTokens.* value, but never a numeric literal; the three TV fill
    points are checked against MAX_MS when they are no longer null.

Exit codes: 0 = PASS, 1 = FAIL, 2 = usage/environment error.
Self-contained: no device, no Gradle.
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

EXPECTED = {
    "SHORT_MS": 100,
    "MEDIUM_MS": 150,
    "LONG_MS": 200,
    "MAX_MS": 300,
}

KOTLIN_LITERAL_PATTERNS = [
    (re.compile(r"durationMillis\s*=\s*(\d+)"), "durationMillis literal"),
    (re.compile(r"tween\s*(?:<[^<>]*>)?\s*\(\s*(\d+)"), "tween literal duration"),
    (re.compile(r"keyframes\s*\{[^}]*\b\d+"), "keyframes duration literal"),
    (re.compile(r"infiniteRepeatable\s*\("), "infinite animation (no 300ms cap)"),
    (re.compile(r"rememberInfiniteTransition\s*\("), "infinite transition (no 300ms cap)"),
    (re.compile(r"\bspring\s*\("), "spring spec without a bounded token"),
    (re.compile(r"\bsetDuration\s*\(\s*(\d+)"), "View/ValueAnimator duration literal"),
]

XML_LITERAL_PATTERNS = [
    (re.compile(r'android:duration\s*=\s*"(\d+)"'), "android:duration literal"),
    (re.compile(r'<item\s+name="android:duration"\s*>\s*(\d+)\s*<'), "android:duration item literal"),
]


def balanced_calls(text: str, func: str) -> list[tuple[str, int]]:
    """Return (argument text, start offset) of every `func(...)` call."""
    calls: list[tuple[str, int]] = []
    for match in re.finditer(rf"\b{re.escape(func)}\s*(?:<[^<>]*>)?\s*\(", text):
        start = match.end()
        depth = 1
        index = start
        while index < len(text) and depth > 0:
            char = text[index]
            if char == "(":
                depth += 1
            elif char == ")":
                depth -= 1
            index += 1
        if depth == 0:
            calls.append((text[start : index - 1], match.start()))
    return calls


def strip_comments(text: str) -> str:
    """Remove Kotlin comments while preserving line numbers."""
    text = re.sub(r"/\*.*?\*/", lambda m: "\n" * m.group(0).count("\n"), text, flags=re.S)
    return re.sub(r"//[^\n]*", "", text)


def main(argv: list[str]) -> int:
    root = Path(argv[1]).resolve() if len(argv) > 1 else Path(__file__).resolve().parent.parent
    src = root / "app/src/main/java"
    res = root / "app/src/main/res"
    phone = src / "com/fanqie/media/ui/phone"
    tokens = src / "com/fanqie/media/ui/theme/DesignTokens.kt"
    if not src.is_dir():
        print(f"ERROR: source tree not found: {src}")
        return 2
    if not phone.is_dir():
        print(f"ERROR: phone source tree not found: {phone}")
        return 2
    if not tokens.is_file():
        print(f"FAIL: missing motion token file: {tokens}")
        return 1

    failures: list[str] = []
    token_text = tokens.read_text(encoding="utf-8")
    values = {
        name: int(value)
        for name, value in re.findall(
            r"const\s+val\s+(SHORT_MS|MEDIUM_MS|LONG_MS|MAX_MS)\s*=\s*(\d+)",
            token_text,
        )
    }
    for name, expected in EXPECTED.items():
        actual = values.get(name)
        if actual != expected:
            failures.append(f"DesignTokens.Motion.{name} must be {expected}, found {actual}")
    hard_cap = values.get("MAX_MS")
    if hard_cap is not None:
        for name, value in values.items():
            if value > hard_cap:
                failures.append(f"DesignTokens.Motion.{name}={value} exceeds MAX_MS={hard_cap}")

    token_refs = 0
    kotlin_files = 0
    phone_files = 0
    for path in sorted(src.rglob("*.kt")):
        if path == tokens:
            continue
        kotlin_files += 1
        if phone in path.parents:
            phone_files += 1
        text = strip_comments(path.read_text(encoding="utf-8"))
        relative = path.relative_to(root)
        for pattern, label in KOTLIN_LITERAL_PATTERNS:
            for match in pattern.finditer(text):
                line = text.count("\n", 0, match.start()) + 1
                if label == "spring spec without a bounded token":
                    failures.append(f"{relative}:{line}: {label}")
                else:
                    failures.append(f"{relative}:{line}: {label} -> {match.group(0)!r}")
        for call, call_start in balanced_calls(text, "tween"):
            # A duration may be a named token reference or a caller-supplied
            # identifier (TV token plumbing), but never a hard-coded number.
            if re.search(r"\b\d+(?:\.\d+)?f?\b", call):
                line = text.count("\n", 0, call_start) + 1
                failures.append(f"{relative}:{line}: tween(...) contains a numeric duration literal: tween({call.strip()})")
            else:
                token_refs += 1
        token_refs += text.count("DesignTokens.Motion.")
        token_refs += text.count("TvMotionTokens.")

    xml_files = 0
    if res.is_dir():
        for path in sorted(res.rglob("*.xml")):
            xml_files += 1
            text = path.read_text(encoding="utf-8")
            relative = path.relative_to(root)
            for pattern, label in XML_LITERAL_PATTERNS:
                for match in pattern.finditer(text):
                    line = text.count("\n", 0, match.start()) + 1
                    failures.append(f"{relative}:{line}: {label} -> {match.group(0)!r}")

    # smooth-B ⑨: the phone surface must actually be part of the scan.
    if phone_files == 0:
        failures.append(f"phone surface was not scanned: {phone.relative_to(root)}")
    if token_refs == 0:
        failures.append("no animation in the app references DesignTokens.Motion or TvMotionTokens")

    # TV lane may still have its three fill points null until smoothness B lands;
    # any filled value must obey the same 300ms cap.
    tv_tokens = src / "com/fanqie/media/ui/theme/TvMotionTokens.kt"
    if tv_tokens.is_file() and hard_cap is not None:
        tv_text = strip_comments(tv_tokens.read_text(encoding="utf-8"))
        for name, value in re.findall(
            r"(?:const\s+)?val\s+(FOCUS_[A-Z_]+):\s*Int\?\s*=\s*(null|\d+)",
            tv_text,
        ):
            if value != "null" and int(value) > hard_cap:
                failures.append(f"TvMotionTokens.{name}={value} exceeds MAX_MS={hard_cap}")

    if failures:
        print("FAIL: motion token gate")
        for failure in failures:
            print(f"  - {failure}")
        return 1

    print(
        "PASS: motion tokens short=100/medium=150/long=200/cap=300 in "
        "DesignTokens.kt (TV fill points checked); no literal animation durations in "
        f"{kotlin_files} Kotlin files ({phone_files} under ui/phone) or "
        f"{xml_files} XML resources"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
