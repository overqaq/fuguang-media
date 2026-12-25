#!/usr/bin/env python3
"""S1 收源命令行。

用法::

    python3 -m server.source_intake run --repo-root . --out server/source_intake/out
    python3 -m server.source_intake run --offline            # 只用上次快照
    python3 -m server.source_intake run --override-url vbskycn=https://example.invalid/404

退出码：0 全绿 / 3 有源失败或降级（仍产出，报警）/ 4 致命 / 2 用法错误。
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path
from typing import Dict, List, Optional

from .pipeline import (
    DEFAULT_CONFIG,
    DEFAULT_PARAMS,
    DEFAULT_WHITELIST,
    RunResult,
    run_pipeline,
)


def _parse_overrides(values: Optional[List[str]]) -> Dict[str, str]:
    out: Dict[str, str] = {}
    for item in values or []:
        if "=" not in item:
            raise SystemExit(f"--override-url 需要 id=url 形式：{item}")
        key, value = item.split("=", 1)
        key = key.strip()
        if not key or not value.strip():
            raise SystemExit(f"--override-url 需要 id=url 形式：{item}")
        out[key] = value.strip()
    return out


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="source_intake", description="浮光 S1 收源脚本")
    sub = parser.add_subparsers(dest="command", required=True)

    run = sub.add_parser("run", help="完整跑一轮：抓取 -> 规范化 -> 裁剪 -> 产出")
    run.add_argument("--repo-root", default=".", help="仓库根（默认当前目录）")
    run.add_argument(
        "--out",
        default="server/source_intake/out",
        help="产出目录（默认 server/source_intake/out）",
    )
    run.add_argument("--config", default=DEFAULT_CONFIG, help="源配置 JSON")
    run.add_argument("--params", default=DEFAULT_PARAMS, help="裁池参数 JSON")
    run.add_argument("--whitelist", default=DEFAULT_WHITELIST, help="人工白名单")
    run.add_argument("--manual-dir", default=None, help="主人手投目录（默认取配置）")
    run.add_argument("--playability", default=None, help="S2 判活历史 JSON（可选）")
    run.add_argument("--offline", action="store_true", help="不联网，只用上次快照")
    run.add_argument(
        "--replay-dir",
        default=None,
        help="重放本地冻结输入（<source_id>.m3u/.txt），用于同输入两次跑的幂等复现",
    )
    run.add_argument("--soft-cap", type=int, default=None, help="临时改软上限（调试用）")
    run.add_argument("--gate-file", default=None,
                     help="闸门判定 JSON（check_source_sla.py --gate-out 产物），默认取 params.json 里的 gate.file")
    run.add_argument(
        "--override-url",
        action="append",
        metavar="ID=URL",
        help="把某个源的**主地址**换成给定 URL（演练单源 404 用，可重复）",
    )
    run.add_argument("--json", action="store_true", help="末尾打印机器可读摘要")
    return parser


def _apply_overrides(config_path: Path, overrides: Dict[str, str], out_dir: Path) -> Optional[Path]:
    """把 --override-url 写进一份临时配置，避免改动仓库内配置。"""
    if not overrides:
        return None
    data = json.loads(Path(config_path).read_text(encoding="utf-8"))
    changed = False
    for src in data.get("sources", []) or []:
        sid = str(src.get("id") or "")
        if sid in overrides:
            src["url"] = overrides[sid]
            changed = True
    if not changed:
        raise SystemExit("--override-url 指定的源 id 不存在：" + ", ".join(sorted(overrides)))
    out_dir.mkdir(parents=True, exist_ok=True)
    tmp = out_dir / "state" / "config.override.json"
    tmp.parent.mkdir(parents=True, exist_ok=True)
    tmp.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return tmp


def _print_result(result: RunResult) -> None:
    trim = result.trim_result
    print(f"report: {result.report_path}")
    print(f"version: {result.version}  generatedAt: {result.generated_at}")
    if trim is not None:
        print(
            f"merged: {trim.total_merged}  kept: {trim.total_kept}  cut: {trim.cut} "
            f"({trim.cut_ratio:.1%})"
        )
        for cat in ("央视", "卫视", "地方", "港澳台", "其他"):
            stat = trim.stats.get(cat)
            if stat is None:
                continue
            print(
                f"  {cat}: merged={stat.merged} quota={trim.quotas.get(cat, 0)} "
                f"kept={stat.kept} cut={stat.cut}"
            )
    for src in result.sources:
        print(f"  source {src.source_id}: {src.status} http={src.http_code or '-'} entries={src.entries}")
    for warning in result.warnings:
        print(f"WARN: {warning}")
    print(f"exit: {result.exit_code}")


def main(argv: Optional[List[str]] = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    if args.command != "run":
        parser.print_help()
        return 2

    repo_root = Path(args.repo_root).resolve()
    out_dir = Path(args.out)
    if not out_dir.is_absolute():
        out_dir = repo_root / out_dir
    overrides = _parse_overrides(args.override_url)
    config_path = Path(args.config)
    if not config_path.is_absolute():
        config_path = repo_root / config_path
    config_path = _apply_overrides(config_path, overrides, out_dir) or config_path

    params_path = Path(args.params)
    if not params_path.is_absolute():
        params_path = repo_root / params_path
    whitelist_path = Path(args.whitelist)
    if not whitelist_path.is_absolute():
        whitelist_path = repo_root / whitelist_path
    manual_dir = Path(args.manual_dir) if args.manual_dir else None
    playability = Path(args.playability) if args.playability else None

    try:
        result = run_pipeline(
            repo_root=repo_root,
            out_dir=out_dir,
            config_path=config_path,
            params_path=params_path,
            whitelist_path=whitelist_path,
            manual_dir=manual_dir,
            playability_path=playability,
            offline=bool(args.offline),
            replay_dir=Path(args.replay_dir) if args.replay_dir else None,
            soft_cap_override=args.soft_cap,
            gate_file=Path(args.gate_file) if args.gate_file else None,
        )
    except Exception as exc:  # noqa: BLE001 - 顶层兜底：绝不半途崩在产出前
        print(f"FATAL: {exc}", file=sys.stderr)
        return 4

    _print_result(result)
    if args.json:
        payload = {
            "exit": result.exit_code,
            "version": result.version,
            "generatedAt": result.generated_at,
            "report": str(result.report_path),
            "merged": result.trim_result.total_merged if result.trim_result else 0,
            "kept": result.trim_result.total_kept if result.trim_result else 0,
            "sources": {s.source_id: s.status for s in result.sources},
        }
        print(json.dumps(payload, ensure_ascii=False))
    return result.exit_code


if __name__ == "__main__":
    sys.exit(main())
