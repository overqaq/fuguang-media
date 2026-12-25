#!/usr/bin/env bash
# 看门狗的看门狗（第九轮改进项 1）：确认 SLA 看门狗自己还活着。
#
# 为什么需要：`source_sla_watch.sh` 是 launchd 定时拉的，它**安静地死掉**没人知道——
# 任务没加载、TCC 读不了 Documents、脚本中途报错退出，表现都一样：什么都不报。
# 「不报警」本身就是最大的报警，可老逻辑里没人盯这件事。
#
# 判据：watch.log 的 mtime 距今超过 --max-age-hours（默认 6 小时）就报警。
# 看门狗正常节奏是 2 小时一轮，6 小时等于连跳三轮没跑，不可能是「都达标所以没写」——
# 达标那轮也会写一行 PASS，所以日志没动 = 根本没跑。
#
# 用法: bash tools/sources/source_sla_heartbeat.sh [--max-age-hours 6] [--dry-run]
# 退出码: 0=正常 1=失联（已报警）2=日志压根不存在
set -uo pipefail

DIR="${FUGUANG_SLA_DIR:-$HOME/fanqie-source-cycle/outputs/evidence/source_sla}"
LOG="$DIR/watch.log"
NOTIFY="${ALMA_BIN:-alma}"
THREAD="${FUGUANG_SLA_THREAD:-mxyz52audoosub2hia1}"
MAX_AGE=6
DRY=0
while [ $# -gt 0 ]; do
  case "$1" in
    --max-age-hours) MAX_AGE="$2"; shift 2 ;;
    --dry-run) DRY=1; shift ;;
    *) echo "未知参数 $1" >&2; exit 2 ;;
  esac
done

if [ ! -f "$LOG" ]; then
  echo "ALIVE 看门狗日志不存在：$LOG（任务从没跑过？）"
  [ "$DRY" = "1" ] || "$NOTIFY" thread notify "$THREAD" "【源SLA看门狗】日志文件都不存在（$LOG），launchd 任务大概从没跑过" 2>/dev/null || true
  exit 2
fi

AGE_H=$(python3 - "$LOG" <<'PY'
import os, sys, time
print(round((time.time() - os.path.getmtime(sys.argv[1])) / 3600.0, 1))
PY
)
echo "看门狗日志 $LOG 距今 ${AGE_H}h（阈值 ${MAX_AGE}h）"
python3 -c "import sys;sys.exit(0 if float('$AGE_H') <= float('$MAX_AGE') else 1)" && { echo "ALIVE ok 看门狗在跑"; exit 0; }

MSG="【源SLA看门狗失联】watch.log 已 ${AGE_H} 小时没新记录（阈值 ${MAX_AGE}h），launchd 任务可能没起来：查 launchctl list | grep fanqie.sourcela、TCC 权限、以及 $LOG 末尾报错"
echo "ALERT $MSG"
if [ "$DRY" = "1" ]; then
  echo "dry-run 不投递"
else
  "$NOTIFY" thread notify "$THREAD" "$MSG" 2>/dev/null || echo "WARN notify 没投出去（下轮还会报）"
fi
exit 1
