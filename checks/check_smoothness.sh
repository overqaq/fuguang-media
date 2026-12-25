#!/bin/bash
# 流畅A 性能门禁（smooth-A ⑫）：切台出画延迟 + jank 的可复跑机检。
#
# 采数口径：
#   - adb logcat 里的 `SWITCH_FRAME elapsed_ms`：一次用户切台的点击/OK → 首帧；
#   - `PLAY_TIMEOUT`：8s 首帧窗口超时（会拉高 p90 的死源窗口）；
#   - `dumpsys gfxinfo <pkg>`：窗口内 Total frames / Janky frames。
#
# 输出：p50/p75/p90/p95/max、≥1500ms 与 ≥3000ms 占比、jank%、
#       含 PLAY_TIMEOUT 的切台占比，以及剔除这些窗口后的 p90 对比；
#       fix2 并列输出死源换源窗：dead_windows / dead_window_ms_total /
#       dead_sources（SWITCH_SOURCE reason=first_frame_timeout|error）。
#
# 用法:
#   bash checks/check_smoothness.sh [选项]
#     -s, --serial <串号>      adb 设备串号（如 192.168.1.208:5555），默认取第一台 device
#     -n, --samples <N>        需要的 SWITCH_FRAME 样本数，整数且 >=1，默认 30
#     --profile phone|box      达标线：phone p90≤1500/jank≤5，box p90≤3000/jank≤30
#     --timeout <秒>           等待样本的上限，默认 max(120, N*30)
#     --logcat <文件>          离线模式：直接分析已有 logcat
#     --gfxinfo <文件>         离线模式：直接分析已有 gfxinfo 输出
#     --reset-gfx              采数前 reset gfxinfo 窗口（默认不 reset）
#     --out <目录>             保存原始 logcat/gfxinfo 与 device 信息
#     --no-fail                只出数字，不因未达标返回 1（证据采集用）
#     --self-test              用内置夹具自检解析/分位数，不需要设备
#
# 退出码：0=PASS（或 SKIP 无设备）/1=未达标或样本不足/2=用法错
set -u

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ANALYZER="$ROOT/checks/smoothness_stats.py"
ADB="${ADB:-adb}"
PKG="${PKG:-com.fanqie.media}"
SERIAL=""
SAMPLES=30
PROFILE="phone"
TIMEOUT=0
LOGCAT_IN=""
GFXINFO_IN=""
RESET_GFX=0
OUT_DIR=""
STRICT=1

usage() {
    sed -n '2,30p' "$0"
}

while [ $# -gt 0 ]; do
    case "$1" in
        -s|--serial) SERIAL="${2:-}"; shift 2 ;;
        -n|--samples) SAMPLES="${2:-30}"; shift 2 ;;
        --profile) PROFILE="${2:-phone}"; shift 2 ;;
        --timeout) TIMEOUT="${2:-0}"; shift 2 ;;
        --logcat) LOGCAT_IN="${2:-}"; shift 2 ;;
        --gfxinfo) GFXINFO_IN="${2:-}"; shift 2 ;;
        --reset-gfx) RESET_GFX=1; shift ;;
        --out) OUT_DIR="${2:-}"; shift 2 ;;
        --no-fail) STRICT=0; shift ;;
        --self-test) python3 "$ANALYZER" --self-test; exit $? ;;
        -h|--help) usage; exit 0 ;;
        *) echo "ERROR: unknown argument: $1"; usage; exit 2 ;;
    esac
done

# Validate every numeric/choice argument BEFORE any device command. In
# particular this must run before `adb logcat -c`, otherwise a typo such as
# `-n 0` would erase the evidence buffer and only then fail.
case "$SAMPLES" in
    ''|*[!0-9]*)
        echo "ERROR: --samples must be an integer >= 1 (got '$SAMPLES')"
        exit 2
        ;;
esac
if [ "$SAMPLES" -lt 1 ]; then
    echo "ERROR: --samples must be >= 1 (0 is not a valid sample count)"
    exit 2
fi
case "$TIMEOUT" in
    ''|*[!0-9]*)
        echo "ERROR: --timeout must be an integer >= 0 (got '$TIMEOUT')"
        exit 2
        ;;
esac
case "$PROFILE" in
    phone|box) ;;
    *)
        echo "ERROR: --profile must be phone or box (got '$PROFILE')"
        exit 2
        ;;
esac

[ -f "$ANALYZER" ] || { echo "ERROR: missing $ANALYZER"; exit 2; }
if ! command -v python3 >/dev/null 2>&1; then
    echo "ERROR: python3 is required"
    exit 2
fi
TMP_DIR=""
cleanup() {
    [ -n "$TMP_DIR" ] && [ -d "$TMP_DIR" ] && rm -rf "$TMP_DIR"
}
trap cleanup EXIT

run_analysis() {
    local logcat_file="$1"
    local gfxinfo_file="${2:-}"
    local strict_flag=""
    [ "$STRICT" -eq 1 ] && strict_flag="--strict"
    if [ -n "$gfxinfo_file" ] && [ -f "$gfxinfo_file" ]; then
        # shellcheck disable=SC2086
        python3 "$ANALYZER" --logcat "$logcat_file" --gfxinfo "$gfxinfo_file" \
            --samples "$SAMPLES" --profile "$PROFILE" $strict_flag
    else
        # shellcheck disable=SC2086
        python3 "$ANALYZER" --logcat "$logcat_file" \
            --samples "$SAMPLES" --profile "$PROFILE" $strict_flag
    fi
}

# ---------- offline mode -------------------------------------------------
if [ -n "$LOGCAT_IN" ]; then
    [ -f "$LOGCAT_IN" ] || { echo "ERROR: logcat not found: $LOGCAT_IN"; exit 2; }
    if [ -n "$GFXINFO_IN" ] && [ ! -f "$GFXINFO_IN" ]; then
        echo "ERROR: gfxinfo not found: $GFXINFO_IN"
        exit 2
    fi
    run_analysis "$LOGCAT_IN" "$GFXINFO_IN"
    exit $?
fi

# ---------- device mode --------------------------------------------------
if ! command -v "$ADB" >/dev/null 2>&1; then
    echo "SKIP: adb not found; smoothness gate is device-gated (CI stays green)."
    exit 0
fi
if [ -z "$SERIAL" ]; then
    SERIAL="$("$ADB" devices 2>/dev/null | awk 'NR>1 && $2=="device" {print $1; exit}')"
fi
if [ -z "$SERIAL" ]; then
    echo "SKIP: no adb device connected; smoothness gate is device-gated (CI stays green)."
    echo "      Connect a device or pass --logcat <file> for offline analysis."
    exit 0
fi
STATE="$("$ADB" -s "$SERIAL" get-state 2>/dev/null | tr -d '\r')"
if [ "$STATE" != "device" ]; then
    echo "SKIP: device $SERIAL is not ready (state=${STATE:-none}); gate is device-gated."
    exit 0
fi

TMP_DIR="$(mktemp -d)"
LOG_FILE="$TMP_DIR/logcat.txt"
GFX_FILE="$TMP_DIR/gfxinfo.txt"
INFO_FILE="$TMP_DIR/device.txt"

if [ -n "$OUT_DIR" ]; then
    mkdir -p "$OUT_DIR"
    LOG_FILE="$OUT_DIR/logcat.txt"
    GFX_FILE="$OUT_DIR/gfxinfo.txt"
    INFO_FILE="$OUT_DIR/device.txt"
fi

{
    echo "serial=$SERIAL"
    echo "model=$("$ADB" -s "$SERIAL" shell getprop ro.product.model 2>/dev/null | tr -d '\r')"
    echo "sdk=$("$ADB" -s "$SERIAL" shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r')"
    echo "wm_size=$("$ADB" -s "$SERIAL" shell wm size 2>/dev/null | tr -d '\r')"
    echo "wm_density=$("$ADB" -s "$SERIAL" shell wm density 2>/dev/null | tr -d '\r')"
    echo "user_rotation=$("$ADB" -s "$SERIAL" shell settings get system user_rotation 2>/dev/null | tr -d '\r')"
    echo "app_version=$("$ADB" -s "$SERIAL" shell dumpsys package "$PKG" 2>/dev/null | grep -m1 versionName | tr -d '\r')"
} | tee "$INFO_FILE"

if [ "$RESET_GFX" -eq 1 ]; then
    "$ADB" -s "$SERIAL" shell dumpsys gfxinfo "$PKG" reset >/dev/null 2>&1 || true
    echo "gfxinfo window reset"
fi
"$ADB" -s "$SERIAL" logcat -c >/dev/null 2>&1 || true
echo "logcat buffer cleared"

if [ "$SAMPLES" -gt 0 ]; then
    if [ "$TIMEOUT" -le 0 ]; then
        TIMEOUT=$((SAMPLES * 30 + 120))
    fi
    echo "等待 $SAMPLES 个 SWITCH_FRAME 样本（最多 ${TIMEOUT}s）；请现在开始切台..."
    START_EPOCH=$(date +%s)
    COUNT=0
    while :; do
        COUNT="$("$ADB" -s "$SERIAL" logcat -d -v threadtime -s FanqieBoot:I FanqieRoute:I 2>/dev/null \
            | grep -c 'SWITCH_FRAME' || true)"
        NOW=$(date +%s)
        printf "\r  SWITCH_FRAME %s/%s  (%ss)" "$COUNT" "$SAMPLES" "$((NOW - START_EPOCH))"
        if [ "$COUNT" -ge "$SAMPLES" ]; then
            echo
            break
        fi
        if [ $((NOW - START_EPOCH)) -ge "$TIMEOUT" ]; then
            echo
            echo "WARN: timeout after ${TIMEOUT}s with $COUNT/$SAMPLES samples"
            break
        fi
        sleep 1
    done
fi

"$ADB" -s "$SERIAL" logcat -d -v threadtime -s FanqieBoot:I FanqieRoute:I > "$LOG_FILE" 2>/dev/null || true
"$ADB" -s "$SERIAL" shell dumpsys gfxinfo "$PKG" > "$GFX_FILE" 2>/dev/null || true

echo "raw: $LOG_FILE"
echo "raw: $GFX_FILE"
run_analysis "$LOG_FILE" "$GFX_FILE"
exit $?
