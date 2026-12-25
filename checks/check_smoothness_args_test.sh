#!/bin/bash
# 回归测试（smooth-A 验收必修 4）：check_smoothness.sh 必须在任何 adb 操作之前
# 校验参数，尤其不能在 `-n 0`/非法值上报错前执行 `adb logcat -c` 清掉证据。
# 用法: bash checks/check_smoothness_args_test.sh [repo_root]
# 退出码: 0=PASS / 1=FAIL
set -u

ROOT="${1:-$(cd "$(dirname "$0")/.." && pwd)}"
SCRIPT="$ROOT/checks/check_smoothness.sh"
[ -f "$SCRIPT" ] || { echo "FAIL: missing $SCRIPT"; exit 1; }

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
CALLS="$TMP/adb_calls.log"
FAKE="$TMP/fake_adb.sh"
cat > "$FAKE" <<'EOF'
#!/bin/bash
echo "adb $*" >> "$FAKE_ADB_CALLS"
case "$*" in
  "devices") printf 'List of devices attached\nfake123\tdevice\n'; exit 0;;
  "-s fake123 get-state") echo device; exit 0;;
esac
exit 0
EOF
chmod +x "$FAKE"
export FAKE_ADB_CALLS="$CALLS"

fail=0
run_expect_error() {
    local label="$1"; shift
    : > "$CALLS"
    ADB="$FAKE" bash "$SCRIPT" "$@" >/dev/null 2>&1
    local code=$?
    if [ "$code" -ne 2 ]; then
        echo "FAIL: $label expected exit 2, got $code"
        fail=1
    fi
    if grep -q "logcat -c" "$CALLS" 2>/dev/null; then
        echo "FAIL: $label reached 'adb logcat -c' before argument validation"
        fail=1
    fi
    if [ -s "$CALLS" ]; then
        echo "FAIL: $label issued adb commands before argument validation:"
        sed 's/^/  /' "$CALLS"
        fail=1
    fi
}

run_expect_error "-n 0" -n 0
run_expect_error "-n abc" -n abc
run_expect_error "-n -2" -n -2
run_expect_error "--profile foo" --profile foo
run_expect_error "--timeout x" --timeout x

if [ "$fail" -eq 0 ]; then
    echo "PASS: check_smoothness.sh rejects -n 0 / invalid numeric / bad profile before any adb call"
fi
exit "$fail"
