#!/bin/bash
# checks 汇总门禁：一条命令跑完全部 grep 级机检，逐条一行 PASS/FAIL 汇总。
#
# 口径（主管 2026-12-09 拍板）：
#   - 只挂 grep 级快检，新增耗时应秒级；gradle 单测/lint 不在本入口（另跑）。
#   - 各子脚本断言逻辑一个字不改，本脚本只负责挂接入与汇总输出。
#   - 任一子检查红 → 本脚本 exit 1；汇总每行形如「<检查名>: PASS/FAIL」。
#   - tv-token 子检查 FAIL 时额外打印前 10 处 file:line。
#
# 用法: bash checks/run_all_checks.sh [repo_root]
# 退出码: 0=全绿 / 1=有 FAIL / 2=用法错（子脚本缺失）
set -u

ROOT="${1:-$(cd "$(dirname "$0")/.." && pwd)}"
[ -d "$ROOT/checks" ] || { echo "FAIL: 找不到 $ROOT/checks"; exit 2; }

fail=0

# run_check <汇总名> <脚本相对路径> [参数...]
# 子脚本退出码 0=PASS，非 0=FAIL（含 2=环境错，一律算红）。
# .py 后缀脚本用 python3 执行，其余用 bash。
run_check() {
    local name="$1" script="$2"
    shift 2
    if [ ! -f "$ROOT/$script" ]; then
        echo "$name: FAIL"
        echo "  脚本缺失: $script"
        fail=1
        return
    fi
    local out rc
    case "$script" in
        *.py) out=$(python3 "$ROOT/$script" "$@" 2>&1); rc=$? ;;
        *)    out=$(bash "$ROOT/$script" "$@" 2>&1); rc=$? ;;
    esac
    if [ "$rc" -eq 0 ]; then
        echo "$name: PASS"
    else
        echo "$name: FAIL"
        echo "$out" | sed 's/^/  /'
        fail=1
    fi
}

# run_tv_token_check <汇总名>
# tv-token 字面量门禁：FAIL 时打印前 10 处 file:line（脚本输出里
# 「FAIL: <相对路径>:<行号>: [规则] 字面量」逐条列出违规）。
run_tv_token_check() {
    local name="tv-token 字面量"
    local script="checks/check_tv_token_literals.sh"
    if [ ! -f "$ROOT/$script" ]; then
        echo "$name: FAIL"
        echo "  脚本缺失: $script"
        fail=1
        return
    fi
    local out rc
    out=$(bash "$ROOT/$script" "$ROOT" 2>&1); rc=$?
    if [ "$rc" -eq 0 ]; then
        echo "$name: PASS"
    else
        echo "$name: FAIL"
        echo "$out" | sed 's/^/  /'
        local hits
        hits=$(printf '%s\n' "$out" | grep -E '^FAIL: [^:]+:[0-9]+:' | head -10)
        if [ -n "$hits" ]; then
            echo "  前 10 处 file:line:"
            printf '%s\n' "$hits" | sed -E 's/^FAIL: ([^:]+:[0-9]+):.*/  \1/'
        fi
        fail=1
    fi
}

# cred_fix⑤（计划员令）：聚合检查开头先自测凭证闸门（防闸门工具退化），成本约 1 秒。
# 这里刻意不走 run_check：run_check 只在 FAIL 时回显输出，而本步要求输出透传，
# 汇总里必须看得见「脚本自测：脏样本 3/3 命中，exit 0」这一行，FAIL/环境错时也照原样打印。
echo "== 凭证闸门自测（check_no_credentials.sh --selftest）=="
bash "$ROOT/checks/check_no_credentials.sh" --selftest || exit 1
echo

run_check "android-pitfalls 坑机检" checks/check_android_pitfalls.sh "$ROOT"
run_check "iptv 池一致性" checks/check_iptv_pool.py "$ROOT"
run_check "裁池口径一致性" checks/check_trim_params.py
run_check "confirmed 种子存活（雷757）" checks/check_confirmed_seed.py "$ROOT"
# 凭证闸门升级（taskbook_cred_script_upgrade.md）：退出码 3 = 环境问题（缺 JDK/SDK/网络），
# 与凭证命中 FAIL（rc=1）分开标注；本门禁仍算红，但汇总里明写「环境问题」避免误读成凭证命中。
run_credential_check() {
    local name="凭证零命中"
    local script="checks/check_no_credentials.sh"
    if [ ! -f "$ROOT/$script" ]; then
        echo "$name: FAIL"
        echo "  脚本缺失: $script"
        fail=1
        return
    fi
    local out rc
    out=$(bash "$ROOT/$script" "$ROOT" 2>&1); rc=$?
    case "$rc" in
        0) echo "$name: PASS" ;;
        3)
            echo "$name: FAIL（环境问题，非凭证命中）"
            echo "$out" | sed 's/^/  /'
            fail=1
            ;;
        *)
            echo "$name: FAIL"
            echo "$out" | sed 's/^/  /'
            fail=1
            ;;
    esac
}
run_credential_check
run_check "vod 文本安全" checks/check_vod_text_safety.sh "$ROOT"
# duanju_：远程下发清单必须覆盖内置订阅的短剧映射。远程是**整份盖掉**内置的，
# 内置加了短剧而远程没跟，老用户联网后短剧页直接空白（雷 693 同源）。
run_check "远程清单短剧覆盖" tools/sources/apply_shortdrama_to_vod_doc.py --check
# music_：音乐板块资产/接线机检（静态半，不联网；活源半另跑 --live）。
run_check "音乐板块机检" checks/check_music_sources.py "$ROOT"
# manga_：漫画板块接线机检（静态半，不联网；活源半另跑 --live）。
run_check "漫画板块机检" checks/check_manga_sources.py "$ROOT"
run_check "spec 数值一致" checks/check_spec_values.sh
# 黑边门禁自检（2026-12-20 改严后挂上）：拿已提交实拍当样本，钉死「改前红 / 改后绿 /
# 暗色海报不误报」三条口径；不连设备、秒级。
run_check "黑边门禁自检" checks/check_no_black_bands.py --selftest
run_check "ui-craft 机检" checks/check_ui_craft.sh "$ROOT"
run_tv_token_check

[ "$fail" -eq 0 ] && echo "汇总: 全部 PASS"
exit "$fail"
