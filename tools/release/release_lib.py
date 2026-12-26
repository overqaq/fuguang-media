#!/usr/bin/env python3
"""发版流水线纯逻辑：版本号递增 + 从 git log 生成中文更新日志 + update.json 组装。

被 `scripts/release_update.sh` 调用，也可单独跑：

  python3 tools/release/release_lib.py show --gradle app/build.gradle.kts
  python3 tools/release/release_lib.py bump --gradle app/build.gradle.kts --bump patch
  python3 tools/release/release_lib.py changelog --commits-file /tmp/log.txt
  python3 tools/release/release_lib.py manifest --apk fuguang.apk --version-name 0.0.2 \
      --version-code 2 --notes-file /tmp/notes.md --out dist/update/update.json
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import sys
from typing import Dict, List, Tuple

# ---------------- 版本号 ----------------

_VERSION_CODE_RE = re.compile(r"(versionCode\s*=\s*)(\d+)")
_VERSION_NAME_RE = re.compile(r'(versionName\s*=\s*")(\d+\.\d+\.\d+)(")')


def read_versions(gradle_text: str) -> Tuple[int, str]:
    code = _VERSION_CODE_RE.search(gradle_text)
    name = _VERSION_NAME_RE.search(gradle_text)
    if not code or not name:
        raise ValueError("build.gradle.kts 里找不到 versionCode / versionName")
    return int(code.group(2)), name.group(2)


def next_version_name(version_name: str, bump: str = "patch") -> str:
    parts = [int(p) for p in version_name.split(".")]
    while len(parts) < 3:
        parts.append(0)
    major, minor, patch = parts[0], parts[1], parts[2]
    if bump == "major":
        major, minor, patch = major + 1, 0, 0
    elif bump == "minor":
        minor, patch = minor + 1, 0
    else:
        patch += 1
    return f"{major}.{minor}.{patch}"


def bump_versions(gradle_text: str, bump: str = "patch") -> Tuple[str, Dict[str, object]]:
    code, name = read_versions(gradle_text)
    new_code, new_name = code + 1, next_version_name(name, bump)
    text = _VERSION_CODE_RE.sub(lambda m: m.group(1) + str(new_code), gradle_text, count=1)
    text = _VERSION_NAME_RE.sub(lambda m: m.group(1) + new_name + m.group(3), text, count=1)
    return text, {"oldCode": code, "oldName": name, "newCode": new_code, "newName": new_name}


# ---------------- 更新日志 ----------------

# 输出顺序（老板口径：新增/修复/优化）
OUTPUT_ORDER: List[str] = ["新增", "修复", "优化"]
OTHER = "其他"
# 判定关键词。判定优先级另说（见 classify_commit）：「修复新增的 bug」这类先归修复。
CATEGORY_KEYS: Dict[str, Tuple[str, ...]] = {
    "修复": ("修复", "修好", "误判", "漏判", "判死", "崩", "闪退", "回滚", "兜底", "校验",
              "fix", "bug", "hotfix", "误杀", "漏装", "越权", "串台"),
    "新增": ("新增", "接入", "加上", "支持", "上线", "一期", "二期", "流水线", "新站",
              "feat", "add", "implement", "补源", "补线"),
    "优化": ("优化", "提速", "性能", "重构", "调整", "体验", "稳定性", "手感", "排序",
              "perf", "refactor", "polish", "tune", "改进"),
}
_CLASSIFY_PRIORITY: Tuple[str, ...] = ("修复", "新增", "优化")

_CONVENTIONAL_RE = re.compile(r"^\s*(feat|fix|perf|refactor|chore|docs|test|style|build)\s*(\([^)]*\))?\s*[:：]\s*", re.I)
_PIT_RE = re.compile(r"[（(]?\s*雷\s*\d+(?:\s*[-~至]\s*\d+)?\s*[)）]?")
_NOISE_RE = re.compile(r"\s{2,}")


def classify_commit(subject: str) -> str:
    low = subject.lower()
    for name in _CLASSIFY_PRIORITY:
        if any(k in low for k in CATEGORY_KEYS[name]):
            return name
    return OTHER


def clean_subject(subject: str) -> str:
    s = _CONVENTIONAL_RE.sub("", subject.strip())
    s = _PIT_RE.sub("", s)
    s = _NOISE_RE.sub(" ", s).strip(" -·:：,，")
    return s


def build_changelog(subjects: List[str], limit_per_group: int = 12) -> str:
    """git log 主题行 -> 中文更新日志（新增/修复/优化/其他）。"""
    buckets: Dict[str, List[str]] = {name: [] for name in OUTPUT_ORDER}
    buckets[OTHER] = []
    seen = set()
    for subject in subjects:
        text = clean_subject(subject)
        if not text or text.lower() in seen:
            continue
        seen.add(text.lower())
        buckets[classify_commit(subject)].append(text)
    lines: List[str] = []
    for name in OUTPUT_ORDER + [OTHER]:
        items = buckets[name][:limit_per_group]
        if not items:
            continue
        lines.append(f"【{name}】")
        lines.extend(f"- {it}" for it in items)
        left = len(buckets[name]) - len(items)
        if left > 0:
            lines.append(f"- （另有 {left} 条同类改动）")
    return "\n".join(lines) if lines else "- 稳定性与体验优化"


def changelog_from_git(repo: str, since: str = "", limit_per_group: int = 12) -> Tuple[str, List[str]]:
    import subprocess
    rev = f"{since}..HEAD" if since else "HEAD"
    out = subprocess.run(
        ["git", "-C", repo, "log", rev, "--pretty=format:%s"],
        capture_output=True, text=True,
    ).stdout
    subjects = [l for l in out.splitlines() if l.strip()]
    return build_changelog(subjects, limit_per_group), subjects


# ---------------- update.json ----------------

def sha256_file(path: str) -> str:
    digest = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def build_manifest(apk_path: str, version_code: int, version_name: str, notes: str,
                   download_url: str, mirrors: List[str] | None = None,
                   force: bool = False, published_at: str = "") -> Dict[str, object]:
    import datetime as dt
    size = os.path.getsize(apk_path)
    return {
        "versionCode": int(version_code),
        "versionName": version_name,
        "downloadUrl": download_url,
        "mirrors": mirrors if mirrors is not None else [],
        "sha256": sha256_file(apk_path),
        "sizeBytes": size,
        "force": bool(force),
        "releaseNotes": notes,
        "publishedAt": published_at or dt.date.today().isoformat(),
    }


def main() -> int:
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("show")
    p.add_argument("--gradle", required=True)

    p = sub.add_parser("bump")
    p.add_argument("--gradle", required=True)
    p.add_argument("--bump", default="patch", choices=["patch", "minor", "major"])
    p.add_argument("--write", action="store_true")

    p = sub.add_parser("changelog")
    p.add_argument("--repo", default=".")
    p.add_argument("--since", default="")
    p.add_argument("--commits-file", default="")
    p.add_argument("--out", default="")

    p = sub.add_parser("manifest")
    for name in ("--apk", "--version-code", "--version-name", "--notes-file", "--out"):
        p.add_argument(name)
    p.add_argument("--download-url", default="")
    p.add_argument("--mirror", action="append", default=[])
    p.add_argument("--force", action="store_true")

    args = ap.parse_args()
    if args.cmd == "show":
        code, name = read_versions(open(args.gradle, encoding="utf-8").read())
        print(f"{code} {name}")
    elif args.cmd == "bump":
        text = open(args.gradle, encoding="utf-8").read()
        new_text, info = bump_versions(text, args.bump)
        print(f"{info['oldName']}({info['oldCode']}) -> {info['newName']}({info['newCode']})")
        if args.write:
            open(args.gradle, "w", encoding="utf-8").write(new_text)
        else:
            print("(没加 --write，只试算没写盘)")
    elif args.cmd == "changelog":
        if args.commits_file:
            subjects = [l.strip() for l in open(args.commits_file, encoding="utf-8") if l.strip()]
            text = build_changelog(subjects)
        else:
            text, _ = changelog_from_git(args.repo, args.since)
        if args.out:
            open(args.out, "w", encoding="utf-8").write(text + "\n")
        print(text)
    elif args.cmd == "manifest":
        notes = open(args.notes_file, encoding="utf-8").read().strip() if args.notes_file else ""
        manifest = build_manifest(args.apk, int(args.version_code), args.version_name,
                                  notes, args.download_url, args.mirror, args.force)
        with open(args.out, "w", encoding="utf-8") as fh:
            json.dump(manifest, fh, ensure_ascii=False, indent=2)
            fh.write("\n")
        print(json.dumps(manifest, ensure_ascii=False)[:200])
    return 0


if __name__ == "__main__":
    sys.exit(main())
