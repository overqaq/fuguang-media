#!/bin/bash
# 动效 token 机检（流畅A，计划员 U2 2026-12-09 定稿口径）：
#   短 100ms / 中 150ms / 长 200ms，任何动画时长上限 300ms；
#   时长只许定义在 ui/theme/DesignTokens.kt，源码里出现动画时长字面量即失败。
# 用法: bash checks/check_motion_tokens.sh [repo_root]
# 退出码: 0=PASS / 1=FAIL / 2=用法错
set -u

ROOT="${1:-$(cd "$(dirname "$0")/.." && pwd)}"
SCRIPT="$ROOT/checks/check_motion_tokens.py"
[ -d "$ROOT/app/src/main" ] || { echo "FAIL: 找不到 $ROOT/app/src/main"; exit 2; }
[ -f "$SCRIPT" ] || { echo "FAIL: 找不到 $SCRIPT"; exit 2; }
if ! command -v python3 >/dev/null 2>&1; then
    echo "FAIL: 需要 python3 运行动效 token 扫描"
    exit 2
fi

python3 "$SCRIPT" "$ROOT"
