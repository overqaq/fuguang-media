#!/usr/bin/env bash
# 项目检查（tv 视觉常量机检）：ui/tv 的 .kt 里不许出现颜色 / 字号 / 间距的字面量。
#
# 规矩（主管 2026-12-09 新规）：TV 侧的视觉常量只能住进五个 token 文件——
#   TvPalette.kt / TvDimens.kt / TvTypography.kt / TvTimers.kt / TvShapes.kt
# 其余 app/src/main/java/**/ui/tv/**/*.kt 只许引用 token，不许自己写数。
#
# 检出的四类字面量：
#   color-literal      Color(0xFF...) / Color("#...") / Color.Black / parseColor("#...")  —— 颜色
#   font-size-literal  fontSize = <数字>                                 —— 字号
#   dp-literal         <数字>.dp / <数字>.sp                             —— 间距/尺寸/字阶
#   dp-constructor     Dp(<数字>[f])                                     —— 间距/尺寸/字阶
#
# 允许的例外：
#   - 0.dp / 0.sp（显式零，无语义数值）
#   - Color.Transparent（无颜色哨兵，语义等同 0.dp；其他地方仍只许引用 TvPalette）
#   - 注释里的示例（行注释 // 之后、块注释 * 开头行）
#   - 测试文件（*/src/test/*、*Test.kt）—— 本脚本只扫 main，防御性排除
#   - 五个 token 文件本身（按 basename 排除，放哪个目录都不检）
#
# 用法：
#   bash checks/check_tv_token_literals.sh [repo_root]
#   bash checks/check_tv_token_literals.sh --self-test   # 正反用例自检
# 退出码：0 PASS / 1 有新增违规 / 2 环境或参数错误
#
# ── 基线豁免（只减不增）──────────────────────────────────────────────────────
# 阶段一残留如命中，逐条写进下面的 BASELINE，格式：
#     "<相对 app/src/main/java 的路径>|<规则名>|<字面量文本>"
# 例：com/fanqie/media/ui/tv/TvLegacyHero.kt|dp-literal|24.dp
#
# 2026-12-09 合入 sa5-phase2（merge fac46e6b）后首次跑现状：ui/tv 五个文件 0 条违规，
# 唯二数字是 TvFocusFrame.kt / TvHomeSkeleton.kt 的 0.dp（允许）。故基线为空。
# 以后若确需豁免，只能向此表追加既有行；修掉后必须删行（脚本会提示失效条目）。
# 新增违规不在此表 → 直接红。禁止用 --update 之类的方式批量挪进基线。
# ─────────────────────────────────────────────────────────────────────────────

set -uo pipefail

FIVE="TvPalette.kt TvDimens.kt TvTypography.kt TvTimers.kt TvShapes.kt"
BASELINE=(
    # 目前为空：ui/tv 已无存量视觉字面量。
)

usage() {
    sed -n '2,40p' "$0" | sed 's/^# \{0,1\}//'
}

# add_violation <rel_path> <line_no> <rule> <literal>
add_violation() {
    local rel="$1" n="$2" rule="$3" literal="$4"
    local key="$rel|$rule|$literal"
    local b
    for b in "${BASELINE[@]:-}"; do
        [ -z "$b" ] && continue
        if [ "$b" = "$key" ]; then
            EXEMPTED+=("$rel:$n: [$rule] $literal")
            SEEN_BASELINE+=("$b")
            return
        fi
    done
    VIOLATIONS+=("$rel:$n: [$rule] $literal")
}

# scan_tree <app/src/main/java path>
scan_tree() {
    local app="$1"
    local file base rel line n code trimmed m rule
    CHECKED=0
    EXCLUDED=0
    VIOLATIONS=()
    EXEMPTED=()
    SEEN_BASELINE=()

    if [ ! -d "$app" ]; then
        printf 'ERROR: source tree not found: %s\n' "$app" >&2
        return 2
    fi

    while IFS= read -r file; do
        base="${file##*/}"
        rel="${file#"$app"/}"
        case " $FIVE " in
            *" $base "*) EXCLUDED=$((EXCLUDED + 1)); continue ;;
        esac
        case "$rel" in
            */src/test/*|*Test.kt) EXCLUDED=$((EXCLUDED + 1)); continue ;;
        esac
        CHECKED=$((CHECKED + 1))

        while IFS= read -r line; do
            n="${line%%:*}"
            code="${line#*:}"
            code="${code%%//*}"                       # 去掉行注释
            trimmed="${code#"${code%%[![:space:]]*}"}" # 去前导空白
            case "$trimmed" in
                '*'*|'/*'*) continue ;;               # 块注释行
            esac

            # --- color-literal -------------------------------------------------
            for m in $(printf '%s' "$code" \
                | grep -oE 'Color[[:space:]]*\([[:space:]]*(0x[0-9A-Fa-f]+|"#[0-9A-Fa-f]+")\)|Color\.(Black|DarkGray|Gray|LightGray|White|Red|Green|Blue|Yellow|Cyan|Magenta)|parseColor[[:space:]]*\([[:space:]]*"#[0-9A-Fa-f]+"[[:space:]]*\)' \
                | tr -d '[:space:]' | sort -u); do
                add_violation "$rel" "$n" "color-literal" "$m"
            done

            # --- font-size-literal ---------------------------------------------
            local has_font=0
            if printf '%s' "$code" | grep -qE 'fontSize[[:space:]]*=[[:space:]]*[0-9]'; then
                has_font=1
                for m in $(printf '%s' "$code" \
                    | grep -oE 'fontSize[[:space:]]*=[[:space:]]*[0-9]+(\.[0-9]+)?(\.sp|\.dp)?' \
                    | tr -d '[:space:]' | sort -u); do
                    add_violation "$rel" "$n" "font-size-literal" "$m"
                done
            fi

            # --- dp-literal（0.dp / 0.sp 例外；fontSize 已报的不重复报 .sp）---
            for m in $(printf '%s' "$code" \
                | grep -oE '[0-9]+(\.[0-9]+)?\.(dp|sp)([^A-Za-z0-9_]|$)' \
                | grep -oE '[0-9]+(\.[0-9]+)?\.(dp|sp)' | sort -u); do
                case "$m" in
                    0.dp|0.sp|0.0.dp|0.0.sp) continue ;;
                esac
                if [ "$has_font" = 1 ]; then
                    case "$m" in
                        *.sp) continue ;;
                    esac
                fi
                add_violation "$rel" "$n" "dp-literal" "$m"
            done

            # --- dp-constructor -------------------------------------------------
            for m in $(printf '%s' "$code" \
                | grep -oE 'Dp[[:space:]]*\([[:space:]]*[0-9]+(\.[0-9]+)?f?[[:space:]]*\)' \
                | tr -d '[:space:]' | sort -u); do
                add_violation "$rel" "$n" "dp-constructor" "$m"
            done
        done < <(grep -nE \
            'Color[[:space:]]*\([[:space:]]*(0x[0-9A-Fa-f]+|"#[0-9A-Fa-f]+")\)|Color\.(Black|DarkGray|Gray|LightGray|White|Red|Green|Blue|Yellow|Cyan|Magenta)|parseColor[[:space:]]*\([[:space:]]*"#[0-9A-Fa-f]+"[[:space:]]*\)|fontSize[[:space:]]*=[[:space:]]*[0-9]|[0-9]+(\.[0-9]+)?\.(dp|sp)([^A-Za-z0-9_]|$)|Dp[[:space:]]*\([[:space:]]*[0-9]' \
            "$file" 2>/dev/null)
    done < <(find "$app" -path '*/ui/tv/*' -name '*.kt' -print 2>/dev/null | sort)

    if [ "$CHECKED" -eq 0 ]; then
        printf 'ERROR: no .kt files found under %s/**/ui/tv/ (检查口径失效)\n' "$app" >&2
        return 2
    fi
    return 0
}

print_report() {
    printf 'checked %d file(s) under ui/tv (%d token/test file(s) excluded); baseline %d entry(ies)\n' \
        "$CHECKED" "$EXCLUDED" "${#BASELINE[@]}"
    local v
    for v in "${VIOLATIONS[@]:-}"; do
        [ -n "$v" ] && printf 'FAIL: %s\n' "$v"
    done
    for v in "${EXEMPTED[@]:-}"; do
        [ -n "$v" ] && printf 'exempt: %s\n' "$v"
    done
    # 基线只能减：修掉的条目提示删行，不算失败
    if [ "${#BASELINE[@]}" -gt 0 ]; then
        local b found
        for b in "${BASELINE[@]}"; do
            [ -z "$b" ] && continue
            found=0
            for v in "${SEEN_BASELINE[@]:-}"; do
                [ "$v" = "$b" ] && found=1 && break
            done
            [ "$found" -eq 0 ] && printf 'note: baseline entry no longer hit, delete it: %s\n' "$b"
        done
    fi
}

self_test() {
    local tmp rc
    tmp="$(mktemp -d)"
    trap 'rm -rf "$tmp"' RETURN

    local root="$tmp/app/src/main/java"
    local tv="$root/com/fanqie/media/ui/tv"
    local testdir="$tmp/app/src/test/java/com/fanqie/media/ui/tv"
    mkdir -p "$tv" "$testdir"

    cat > "$tv/GoodScreen.kt" <<'KT'
package com.fanqie.media.ui.tv

import androidx.compose.ui.unit.dp

// 反例注释：padding(16.dp) 不该命中
/* fontSize = 14.sp 也不该命中 */
val zero = 0.dp
val bg = TvPalette.Bg
val style = TextStyle(fontSize = TvType.Body.fontSize)
val shape = TvShapes.Card
KT

    cat > "$tv/TvPalette.kt" <<'KT'
package com.fanqie.media.ui.tv
val Bg = Color(0xFF0B0B0C)
val Pad = 8.dp
KT

    cat > "$testdir/TvScreenTest.kt" <<'KT'
package com.fanqie.media.ui.tv
val expected = 12.dp
KT

    cat > "$tv/BadScreen.kt" <<'KT'
package com.fanqie.media.ui.tv
val bg = Color(0xFF0B0B0C)
val tally = Color("#AABBCC")
val pad = Modifier.padding(16.dp)
val tall = Modifier.height(24.dp)
val style = TextStyle(fontSize = 14.sp)
val fixed = Dp(24f)
val named = Color.Black
val parsed = android.graphics.Color.parseColor("#AABBCC")
KT

    scan_tree "$root" || { printf 'SELF-TEST ERROR: scan failed\n'; return 2; }
    local want=8 got="${#VIOLATIONS[@]}"
    printf 'self-test: %d file(s) checked, %d violation(s) (want %d)\n' "$CHECKED" "$got" "$want"
    local v
    for v in "${VIOLATIONS[@]:-}"; do
        [ -n "$v" ] && printf '  self-test hit: %s\n' "$v"
    done
    rc=0
    if [ "$got" -ne "$want" ]; then
        printf 'SELF-TEST FAIL: expected %d violations, got %d\n' "$want" "$got"
        rc=1
    fi
    if printf '%s\n' "${VIOLATIONS[@]:-}" | grep -qE 'GoodScreen|TvPalette|TvScreenTest|comment'; then
        printf 'SELF-TEST FAIL: allowed/ignored file or comment was flagged\n'
        rc=1
    fi

    # 基线豁免机制：豁免 1 条 → 6 变 5，exempt 1 条
    BASELINE=("com/fanqie/media/ui/tv/BadScreen.kt|color-literal|Color(0xFF0B0B0C)")
    scan_tree "$root" >/dev/null || true
    if [ "${#VIOLATIONS[@]}" -ne 7 ] || [ "${#EXEMPTED[@]}" -ne 1 ]; then
        printf 'SELF-TEST FAIL: baseline mechanism broken (want 7 viol / 1 exempt, got %d / %d)\n' \
            "${#VIOLATIONS[@]}" "${#EXEMPTED[@]}"
        rc=1
    fi
    BASELINE=()

    if [ "$rc" -eq 0 ]; then
        printf 'SELF-TEST PASS\n'
    fi
    return "$rc"
}

main() {
    local arg1="${1:-}"
    if [ "$arg1" = "--self-test" ]; then
        self_test
        exit $?
    fi
    if [ "$arg1" = "-h" ] || [ "$arg1" = "--help" ]; then
        usage
        exit 0
    fi

    local root app
    if [ -n "$arg1" ]; then
        root="$(cd "$arg1" 2>/dev/null && pwd)" || { printf 'ERROR: not a directory: %s\n' "$arg1"; exit 2; }
    else
        root="$(git -C "$(dirname "$0")" rev-parse --show-toplevel 2>/dev/null || true)"
        [ -z "$root" ] && root="$(cd "$(dirname "$0")/.." && pwd)"
    fi
    app="$root/app/src/main/java"

    scan_tree "$app" || exit 2
    print_report

    if [ "${#VIOLATIONS[@]}" -gt 0 ]; then
        printf 'FAIL: %d new visual literal(s) in ui/tv; move them into TvPalette/TvDimens/TvTypography/TvTimers/TvShapes\n' \
            "${#VIOLATIONS[@]}"
        exit 1
    fi
    printf 'PASS: no visual literals outside token files under ui/tv\n'
    exit 0
}

main "$@"
