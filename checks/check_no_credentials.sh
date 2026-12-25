#!/bin/bash
# checks/check_no_credentials.sh — 上线闸门 L2-b：内置清单与构建产物凭证零命中校验
#
# 口径（任务书 work/taskbook_credential_strip.md，词表来源 work/launch_gate_check.md §4 逐参数清单）：
#   - 逐参数 grep，参数名前后必须紧跟 `=`，且前面是 `?` 或 `&`（URL query 参数形态）。
#   - 词表（14 个第三方凭证参数名，不许只查 key=）：
#       accesstoken token txSecret wsSecret BtxSecret key encrypt
#       ddCalcu authid sign SecurityKey userid msisdn assertID
#   - 超集模式（P0-1 收口追加，12-11）：参数名含 token/secret/key/auth 任意子串一律算凭证，
#       [?&][A-Za-z0-9_]*(token|secret|key|auth)[A-Za-z0-9_]*=
#     用于兜住 migutoken 这类 14 词表漏网参数；与 14 参数模式并联，两者都跑。
#   - 大小写不敏感（与 launch_gate_check.md §4 的 grep -iE 口径一致）。
#
# 扫描范围：
#   ① app/src/main/assets/iptv/**（内置清单等全部文件）
#   ② 构建产物 app/build/outputs/apk/<variant>/**/*.apk 解包后的 assets/**；
#      若无 APK 则先构建生成再扫。
#
# 升级（taskbook_cred_script_upgrade.md，12-12）：
#   1. mtime 防旧包：扫 APK 前比对 APK mtime 与源文件（app/src/main/assets/iptv/**、
#      app/src/main/java/**）最新 mtime；APK 早于任一新者 → 自动重建再扫；
#      重建失败 → FAIL（rc=1）并打印两侧 mtime，禁止静默扫旧包。
#   2. release 变体：`--variant release` 扫 release 包（assembleRelease，
#      走 -PfanqieSourcesBaseUrl=https://sources.example.com）；默认 debug，向后兼容。
#   3. 证据自证：输出头部打印 git HEAD、被扫 APK 路径+mtime、重建标记；
#      并打印扫的文件清单 + 每个文件 sha256 前 8 位。
#   4. 环境错误与凭证命中分开报：无 APK 且构建失败（缺 JDK/SDK/网络）→
#      退出码 3 + 明写「环境问题: <原因>」，绝不与凭证命中 FAIL（rc=1）混报。
#
# 升级（taskbook_cred_fix.md ①，12-11）：编码变体绕过收口
#   单次正则会被双重编码绕过：`&amp%3BtxSecret=`（HTML 实体再 URL 编码）
#   裸跑正则不命中，展开后才露出真凭证 `&txSecret=`。修法：匹配前对每个
#   URL 做**交替展开至稳定**——`urllib.parse.unquote` 与 `html.unescape`
#   交替迭代，直到候选集合不再增长（上限 6 轮），再对每个候选跑词表正则
#   （14 参数 + 超集，大小写不敏感）。展开算法与词表口径的单一实现见
#   `server/source_intake/cred_filter.py`（③ 同源），本脚本调用它扫描。
#   内置三条反例自测：`--selftest`（三条脏样本必须 3/3 命中，否则 exit 2）。
#
# 输出：命中行一律脱敏——参数值只保留前 2 字符，其余打码。
# 退出码：0 = PASS；1 = 凭证命中 FAIL（或旧包重建失败）；2 = 用法错/自测不过；3 = 环境问题。
#
# 用法: bash checks/check_no_credentials.sh [repo_root] [--variant debug|release] [--selftest]
# 验收员可独立复跑：只依赖 bash / grep / unzip（或 unzip 缺失时用 python3 zipfile）
# + python3（编码展开扫描）。

set -u

ROOT=""
VARIANT="debug"
SELFTEST=0
while [ $# -gt 0 ]; do
    case "$1" in
        --selftest)
            SELFTEST=1
            shift
            ;;
        --variant)
            if [ $# -lt 2 ]; then
                echo "用法错: --variant 需要参数 debug|release"
                exit 2
            fi
            VARIANT="$2"
            shift 2
            ;;
        --variant=*)
            VARIANT="${1#--variant=}"
            shift
            ;;
        -h|--help)
            echo "用法: bash checks/check_no_credentials.sh [repo_root] [--variant debug|release]"
            exit 0
            ;;
        -*)
            echo "用法错: 未知参数 $1"
            exit 2
            ;;
        *)
            if [ -z "$ROOT" ]; then
                ROOT="$1"
            else
                echo "用法错: 多余参数 $1"
                exit 2
            fi
            shift
            ;;
    esac
done
[ -n "$ROOT" ] || ROOT="$(cd "$(dirname "$0")/.." && pwd)"
case "$VARIANT" in
    debug|release) ;;
    *)
        echo "用法错: --variant 只支持 debug|release，收到: $VARIANT"
        exit 2
        ;;
esac

ASSETS_DIR="$ROOT/app/src/main/assets/iptv"
APK_DIR="$ROOT/app/build/outputs/apk/$VARIANT"
TASKBOOK="taskbook_cred_script_upgrade.md + taskbook_cred_fix.md"

# release 变体构建口径（任务书目标 2）
FANQIE_SOURCES_URL="${FANQIE_SOURCES_URL:-https://sources.example.com}"

# ---- 证据自证头部（目标 3） ----
git_head="$(cd "$ROOT" && git rev-parse HEAD 2>/dev/null || echo '<no-git>')"
echo "== 凭证闸门自证头 =="
echo "git HEAD: $git_head"
echo "variant: $VARIANT"
echo "任务书: $TASKBOOK"

# 凭证参数词表（逐参数，来自 launch_gate_check.md §4）
CRED_PARAMS=(accesstoken token txSecret wsSecret BtxSecret key encrypt ddCalcu authid sign SecurityKey userid msisdn assertID)

# 组合正则：URL query 中 (?|&)param= 形态，大小写不敏感
build_pattern() {
    local IFS='|'
    echo "[?&](${CRED_PARAMS[*]})="
}
PATTERN="$(build_pattern)"
# 超集模式（P0-1 收口）：参数名含 token/secret/key/auth 任意子串（大小写不敏感）
PATTERN_SUPSET='[?&][A-Za-z0-9_]*(token|secret|key|auth)[A-Za-z0-9_]*='

# ---- 编码展开扫描器（taskbook_cred_fix.md ①） ----
# 单一实现：server/source_intake/cred_filter.py（③ S1 产物侧同源）。
# 匹配前对每个 URL 交替展开 unquote/unescape/实体残骸剥离至稳定（上限 6 轮），再跑词表。
CRED_FILTER="$ROOT/server/source_intake/cred_filter.py"

# scan_dir_expanded <来源标签> <目录>：对目录下每个文件跑展开扫描器（14 词表 +
# 超集，大小写不敏感），汇总去重后一次性打印，命中即置 fail=1 并脱敏。
# 替代单次 grep（单次正则会双重编码绕过）。
# 注：展开扫描只判定 http(s) URL 行（cred_filter.scan_text 口径），非 URL 行
# 保留旧 grep 兜底，两种口径并联，任一命中即 FAIL。
scan_dir_expanded() {
    local label="$1" dir="$2"
    local f out rc hits=""
    while IFS= read -r f; do
        out="$(python3 "$CRED_FILTER" --file "$f" 2>&1)"; rc=$?
        if [ "$rc" -eq 1 ]; then
            hits="$(printf '%s\n%s\n%s' "$hits" "$out" | grep -v '^$' | sort -u || true)"
        elif [ "$rc" -ne 0 ]; then
            echo "FAIL: [$label] 展开扫描器执行失败（rc=$rc）：$out"
            exit 2
        fi
    done < <(find "$dir" -type f)
    if [ -n "$hits" ]; then
        fail=1
        echo "FAIL: [$label] 凭证命中（展开后）："
        printf '%s\n' "$hits" | grep -v '^文件:' | sed "s|$ROOT/||" | mask_line | sed 's/^/  /'
    fi
}

# ---- --selftest：三条脏样本反例（taskbook_cred_fix.md ①） ----
# 三条必须全部命中，否则 exit 2。
if [ "${SELFTEST:-0}" -eq 1 ]; then
    echo "== 凭证闸门 --selftest（三条脏样本反例）=="
    if [ ! -f "$CRED_FILTER" ]; then
        echo "FAIL: 找不到展开扫描器 $CRED_FILTER"
        exit 2
    fi
    ST_SAMPLES=(
        "https://example.com/live/a.m3u8?txSecret=deadbeefdeadbeefdeadbeefdeadbeef"
        "https://example.com/live/b.m3u8?amp%3BtxSecret=deadbeefdeadbeefdeadbeefdeadbeef"
        "https://example.com/live/c.m3u8?TXSECRET=deadbeefdeadbeefdeadbeefdeadbeef&x=1&amp%3bTxSeCrEt=deadbeefdeadbeefdeadbeefdeadbeef"
    )
    st_hit=0
    st_idx=0
    for s in "${ST_SAMPLES[@]}"; do
        st_idx=$((st_idx + 1))
        if python3 "$CRED_FILTER" --url "$s" >/dev/null 2>&1; then
            echo "  样本 $st_idx: 未命中（漏检）  $s"
        else
            echo "  样本 $st_idx: 命中  $s"
            st_hit=$((st_hit + 1))
        fi
    done
    echo "脏样本命中: $st_hit/3"
    if [ "$st_hit" -ne 3 ]; then
        echo "FAIL: 自测未全命中（$st_hit/3），exit 2"
        exit 2
    fi
    echo "脚本自测：脏样本 3/3 命中，exit 0"
    exit 0
fi


# 脱敏：把 `param=value` 的 value 只留前 2 字符
# 12-11 cred_fix ①：`&amp%3BtxSecret=` 这类实体残骸形态的 value 也要打码，
# 故把 `&amp%3B` / `&amp;` 前缀一并视为参数边界。
mask_line() {
    sed -E -e 's/([?&](amp(%3B|%3b|;))?)[A-Za-z0-9_]+=([^& ]{0,2})[^& ]*/\1\4***/g' \
           -e 's/([?&][A-Za-z0-9_]+=)([^& ]{0,2})[^& ]*/\1\2***/g'
}

# 跨平台 mtime（epoch 秒）
mtime_of() {
    stat -f %m "$1" 2>/dev/null || stat -c %Y "$1" 2>/dev/null
}
# 可读时间
fmt_time() {
    date -r "$1" '+%Y-%m-%d %H:%M:%S %z' 2>/dev/null || date -d "@$1" '+%Y-%m-%d %H:%M:%S %z' 2>/dev/null
}

fail=0
scanned=0
rebuild_done=0

# 源侧最新 mtime：assets/iptv/** 与 java/** 中任一新者（目标 1）
newest_source_mtime() {
    local newest=0 f m
    for f in $(find "$ROOT/app/src/main/assets/iptv" "$ROOT/app/src/main/java" -type f 2>/dev/null); do
        m="$(mtime_of "$f")"
        [ -n "$m" ] && [ "$m" -gt "$newest" ] && newest="$m"
    done
    echo "$newest"
}

# 构建（目标 2/4）：环境错与构建失败分开；这里只负责跑 gradle，调用方决定语义
run_build() {
    local task="$1"
    local -a cmd
    cmd=(./gradlew "$task")
    if [ "$VARIANT" = release ]; then
        cmd+=("-PfanqieSourcesBaseUrl=$FANQIE_SOURCES_URL")
    fi
    echo "INFO: 构建: (cd $ROOT && ${cmd[*]})"
    (cd "$ROOT" && "${cmd[@]}" -q)
}

# 构建失败原因诊断（目标 4）：区分环境问题 vs 构建本身失败
diagnose_build_failure() {
    if [ ! -x "$ROOT/gradlew" ]; then
        echo "gradlew 缺失或不可执行"
    elif [ "$VARIANT" = debug ] && [ ! -d "${JAVA_HOME:-/nonexistent}" ]; then
        echo "JAVA_HOME 未设置或目录不存在（当前 JAVA_HOME='${JAVA_HOME:-<unset>}'），构建环境缺 JDK"
    elif [ ! -d "${ANDROID_HOME:-/nonexistent}" ] && [ ! -f "$ROOT/local.properties" ]; then
        echo "ANDROID_HOME 未设置且无 local.properties，构建环境缺 Android SDK"
    else
        echo "构建失败（JAVA_HOME='${JAVA_HOME:-<unset>}' ANDROID_HOME='${ANDROID_HOME:-<unset>}'），详见上方 gradle 输出（可能缺 JDK/SDK 或网络问题）"
    fi
}

report_hits() {
    # $1 = 来源标签, stdin = grep 命中（file:line 或纯行）
    local label="$1"
    local hits
    hits="$(cat)"
    if [ -n "$hits" ]; then
        fail=1
        echo "FAIL: [$label] 凭证命中："
        printf '%s\n' "$hits" | mask_line | sed 's/^/  /'
    fi
}

# ---- ① 内置 assets 目录 ----
if [ ! -d "$ASSETS_DIR" ]; then
    echo "FAIL: 找不到 $ASSETS_DIR"
    exit 2
fi
# 展开扫描（12-11 cred_fix ①）：交替展开至稳定后跑词表（URL 行口径）。
scan_dir_expanded "assets/iptv" "$ASSETS_DIR"
# 旧 grep 兜底（全文件任意行口径，向后兼容）：与展开扫描并联，任一命中即 FAIL。
hits_assets=$(grep -rinE "$PATTERN" "$ASSETS_DIR" 2>/dev/null || true)
hits_assets_sup=$(grep -rinE "$PATTERN_SUPSET" "$ASSETS_DIR" 2>/dev/null || true)
hits_assets="$(printf '%s\n%s' "$hits_assets" "$hits_assets_sup" | grep -v '^$' | sort -u || true)"
if [ -n "$hits_assets" ]; then
    fail=1
    echo "FAIL: [assets/iptv] 凭证命中（grep 兜底）："
    printf '%s\n' "$hits_assets" | sed "s|$ROOT/||" | mask_line | sed 's/^/  /'
fi
scanned=$((scanned + $(find "$ASSETS_DIR" -type f | wc -l | tr -d ' ')))

# ---- ② APK 产物（mtime 防旧包，目标 1） ----
# 枚举 APK（bash 3.2 无 globstar/mapfile，用换行分隔字符串兜底任意深度）
collect_apks() {
    find "$APK_DIR" -name '*.apk' -type f 2>/dev/null | sort
}
apks=()
while IFS= read -r line; do
    [ -n "$line" ] && apks+=("$line")
done < <(collect_apks)

need_build=0
if [ "${#apks[@]}" -eq 0 ]; then
    echo "INFO: 未找到 APK（$APK_DIR/**/*.apk），先构建"
    need_build=1
else
    src_newest="$(newest_source_mtime)"
    stale=0
    echo "== mtime 防旧包比对 =="
    echo "源侧最新 mtime (assets/iptv/** + java/**): $src_newest ($(fmt_time "$src_newest"))"
    for apk in "${apks[@]}"; do
        am="$(mtime_of "$apk")"
        echo "APK: $apk  mtime: $am ($(fmt_time "$am"))"
        if [ "$am" -lt "$src_newest" ]; then
            stale=1
        fi
    done
    if [ "$stale" -eq 1 ]; then
        echo "STALE: APK mtime 早于源文件最新 mtime → 自动重建再扫（禁止静默扫旧包）"
        need_build=1
    else
        echo "FRESH: APK mtime 不早于源文件，直接扫描"
    fi
fi

if [ "$need_build" -eq 1 ]; then
    build_task="assemble$(printf '%s' "$VARIANT" | awk '{print toupper(substr($0,1,1)) substr($0,2)}')"
    if ! run_build "$build_task"; then
        if [ "${#apks[@]}" -eq 0 ]; then
            # 无 APK 且构建失败 → 环境问题（目标 4），与凭证 FAIL 分开
            reason="$(diagnose_build_failure)"
            echo "环境问题: $reason"
            echo "退出码 3（环境问题，非凭证命中）"
            exit 3
        fi
        # 有旧 APK 但重建失败 → FAIL rc=1，打印两侧 mtime（目标 1）
        src_newest="${src_newest:-$(newest_source_mtime)}"
        echo "FAIL: 旧包重建失败，禁止静默扫旧包"
        echo "  源侧最新 mtime: $src_newest ($(fmt_time "$src_newest"))"
        for apk in "${apks[@]}"; do
            am="$(mtime_of "$apk")"
            echo "  旧 APK mtime: $apk → $am ($(fmt_time "$am"))"
        done
        exit 1
    fi
    rebuild_done=1
    echo "REBUILT: 构建完成，重新定位 APK"
    apks=()
    while IFS= read -r line; do
        [ -n "$line" ] && apks+=("$line")
    done < <(collect_apks)
    if [ "${#apks[@]}" -eq 0 ]; then
        echo "环境问题: 构建成功但 $APK_DIR 下仍无 APK"
        exit 3
    fi
fi

echo "== 被扫 APK =="
echo "rebuild: $([ "$rebuild_done" -eq 1 ] && echo yes || echo no)"
for apk in "${apks[@]}"; do
    am="$(mtime_of "$apk")"
    echo "APK: $apk  mtime: $am ($(fmt_time "$am"))"
done

workdir="$(mktemp -d)"
trap 'rm -rf "$workdir"' EXIT

# 证据自证清单（目标 3）：扫的文件清单 + 每个文件 sha256 前 8 位
scan_manifest="$workdir/scan_manifest.txt"
: > "$scan_manifest"
sha8() {
    if command -v shasum >/dev/null 2>&1; then
        shasum -a 256 "$1" | cut -c1-8
    else
        sha256sum "$1" | cut -c1-8
    fi
}

for apk in "${apks[@]}"; do
    name="$(basename "$apk" .apk)"
    dest="$workdir/$name"
    mkdir -p "$dest"
    if command -v unzip >/dev/null 2>&1; then
        if ! unzip -oq "$apk" 'assets/*' -d "$dest" 2>/dev/null; then
            echo "FAIL: 解包失败 $apk"
            exit 2
        fi
    else
        python3 - "$apk" "$dest" <<'PYEOF'
import sys, zipfile
apk, dest = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk) as z:
    for n in z.namelist():
        if n.startswith('assets/'):
            z.extract(n, dest)
PYEOF
        if [ $? -ne 0 ]; then
            echo "FAIL: 解包失败 $apk"
            exit 2
        fi
    fi
    if [ -d "$dest/assets" ]; then
        # 展开扫描（12-11 cred_fix ①）：与 assets 侧同一套展开+词表。
        scan_dir_expanded "APK $name assets" "$dest/assets"
        # 旧 grep 兜底（全文件任意行口径，向后兼容），与展开扫描并联。
        hits_apk=$(grep -rinE "$PATTERN" "$dest/assets" 2>/dev/null || true)
        hits_apk_sup=$(grep -rinE "$PATTERN_SUPSET" "$dest/assets" 2>/dev/null || true)
        hits_apk="$(printf '%s\n%s' "$hits_apk" "$hits_apk_sup" | grep -v '^$' | sort -u || true)"
        if [ -n "$hits_apk" ]; then
            fail=1
            echo "FAIL: [APK $name assets] 凭证命中（grep 兜底）："
            printf '%s\n' "$hits_apk" | sed "s|$dest/||" | mask_line | sed 's/^/  /'
        fi
        while IFS= read -r f; do
            scanned=$((scanned + 1))
            printf 'APK[%s] %s sha256:%s\n' "$name" "${f#"$dest"/}" "$(sha8 "$f")" >> "$scan_manifest"
        done < <(find "$dest/assets" -type f)
    fi
done
while IFS= read -r f; do
    printf 'assets/iptv %s sha256:%s\n' "${f#"$ROOT"/}" "$(sha8 "$f")" >> "$scan_manifest"
done < <(find "$ASSETS_DIR" -type f)

echo "== 扫描文件清单（sha256 前 8 位）=="
sort "$scan_manifest" | sed 's/^/  /'

if [ "$fail" -eq 0 ]; then
    echo "PASS: 凭证零命中（扫描 ${scanned} 个文件：assets/iptv/** + ${#apks[@]} 个 APK 的 assets/**）"
    echo "词表（14 参数，逐参数 [?&]param= 大小写不敏感）: ${CRED_PARAMS[*]}"
    echo "超集模式（P0-1 收口）: ${PATTERN_SUPSET}"
    exit 0
fi
exit 1
