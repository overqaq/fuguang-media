#!/usr/bin/env bash
# US-10 / 雷624 machine check: text coming from a collection site is data only.
#
# Rules checked inside the VOD surface (media/vod + any *Vod*.kt screen):
#   1. every raw upstream text field is wrapped by the sanitizer before it is
#      stored or shown (vod_content / vod_blurb / vod_remarks / vod_director /
#      vod_area / vod_actor)
#   2. nothing in that surface can turn a string into an action: no Intent,
#      no Runtime.exec/ProcessBuilder, no raw SQL, no evaluateJavascript/loadUrl,
#      no Html.fromHtml
#   3. the sanitizer itself strips tags and caps the stored intro at 600 chars
#   4. no upstream text field is wired into an onClick handler
#
# The script never hardcodes a project name (雷340): pass $1 or set APP_SRC.
set -uo pipefail

ROOT="${1:-${APP_SRC:-}}"
if [ -z "$ROOT" ]; then
    ROOT="$(git -C "$(dirname "$0")" rev-parse --show-toplevel 2>/dev/null || true)"
fi
if [ -z "$ROOT" ]; then
    ROOT="$(cd "$(dirname "$0")/.." && pwd)"
fi

APP="$ROOT/app/src/main/java"
VOD_DIR="$APP/com/fanqie/media/vod"
FAIL=0

fail() {
    printf 'FAIL: %s\n' "$1"
    FAIL=1
}

if [ ! -d "$APP" ]; then
    printf 'FAIL: source tree not found under %s\n' "$APP"
    exit 1
fi

# --- 1. raw upstream text must pass the sanitizer -----------------------------
RAW_FIELDS='vod_content|vod_blurb|vod_remarks|vod_director|vod_area|vod_actor'
while IFS=: read -r file line _rest; do
    start=$((line - 3))
    [ "$start" -lt 1 ] && start=1
    context="$(sed -n "${start},${line}p" "$file")"
    if ! printf '%s' "$context" | grep -qE 'VodTextSanitizer\.clean\(|parseStringList\('; then
        fail "$(basename "$file"):${line} 上游正文未清洗: ${_rest}"
    fi
done < <(grep -rnE "\"($RAW_FIELDS)\"" "$APP" 2>/dev/null)

# --- 2. no string-to-action sinks on the external-text render path ------------
SINKS='Intent\(|startActivity\(|Runtime\.getRuntime\(\)\.exec|ProcessBuilder\(|execSQL\(|rawQuery\(|evaluateJavascript\(|\.loadUrl\(|Html\.fromHtml|setJavaScriptEnabled'
SURFACE_LIST="$(mktemp)"
trap 'rm -f "$SURFACE_LIST"' EXIT
find "$APP" -name '*.kt' \( -path '*/media/vod/*' -o -name '*Vod*.kt' \) -print > "$SURFACE_LIST" 2>/dev/null
if [ ! -s "$SURFACE_LIST" ]; then
    fail "未找到外部正文渲染路径文件（media/vod 或 *Vod*.kt）"
fi
while IFS= read -r file; do
    [ -f "$file" ] || continue
    hit="$(grep -nE "$SINKS" "$file" | grep -v 'craft-lint' || true)"
    if [ -n "$hit" ]; then
        while IFS= read -r row; do
            fail "$(basename "$file"):$row 外部正文路径出现动作/执行入口"
        done <<< "$hit"
    fi
done < "$SURFACE_LIST"

# --- 3. sanitizer contract: strip tags, decode entities, cap at 600 chars -----
SANITIZER="$VOD_DIR/VodTextSanitizer.kt"
if [ ! -f "$SANITIZER" ]; then
    fail "缺少 VodTextSanitizer.kt"
else
    grep -q 'tagRegex.replace' "$SANITIZER" || fail "清洗器未去标签"
    grep -q 'maxChars: Int = 600' "$SANITIZER" || fail "清洗器默认截断不是 600 字"
    grep -q '&nbsp;' "$SANITIZER" || fail "清洗器未解实体"
fi
intro_limit=0
while IFS= read -r file; do
    [ -f "$file" ] || continue
    if awk '/VodTextSanitizer\.clean\(/{ window = 4 } window > 0 { if ($0 ~ /maxChars = 600/) hit = 1; window-- } END { exit(hit ? 0 : 1) }' "$file"; then
        intro_limit=1
    fi
done < <(find "$VOD_DIR" -name '*.kt' -print)
[ "$intro_limit" -eq 1 ] || fail "详情简介未按 600 字上限清洗" 

# --- 4. upstream text never wired into an onClick handler ---------------------
if grep -rn 'onClick' "$APP" 2>/dev/null | grep -qE "$RAW_FIELDS"; then
    fail "上游正文被接进 onClick：文案不得触发跳转"
fi

if [ "$FAIL" -ne 0 ]; then
    printf 'exit 1\n'
    exit 1
fi

printf 'ok: 外部正文渲染路径无 Intent/eval/SQL 拼接；vod_blurb/vod_content/vod_remarks 均经清洗\n'
exit 0
