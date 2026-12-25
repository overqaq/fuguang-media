#!/bin/bash
# epg_deploy.sh — 把当日/次日 EPG 产物推到远端服务器（通过环境变量 FUGUANG_VPS 配置 SSH 主机）
# 通道策略：直连优先；如配置了 FUGUANG_JUMP_HOST 则在直连失败时尝试跳板。
set -u
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# launchd 运行时（/Users/Shared/epg）产物在本地；仓库运行回退到仓库路径
if [ -d "/Users/Shared/epg/epg/data/exchange" ] && [ "$(dirname "$0")" = "/Users/Shared/epg" ]; then
  SRC="/Users/Shared/epg/epg/data/exchange"
else
  SRC="$ROOT/epg/data/exchange"
fi
VPS_HOST="${FUGUANG_VPS:-your-vps-host}"
JUMP_HOST="${FUGUANG_JUMP_HOST:-}"
DEST_DIR="${FUGUANG_EPG_DEST:-/opt/fuguang/epg}"
LOG=/tmp/epg-deploy.log
say(){ echo "[$(/bin/date -Iseconds)] $*" >>"$LOG"; }
TODAY=$(TZ=Asia/Shanghai date +%F)
TOMORROW=$(TZ=Asia/Shanghai date -v+1d +%F)
FILES=("$SRC/index.json" "$SRC"/*."$TODAY".json "$SRC"/*."$TOMORROW".json)
EXIST=()
for f in "${FILES[@]}"; do [ -f "$f" ] && EXIST+=("$f"); done
[ ${#EXIST[@]} -eq 0 ] && { say "no files to deploy"; exit 1; }
CM="-o ControlPath=none"   # 沙箱/多进程环境下禁用 ControlMaster socket（~/.ssh 下建 socket 可能被拦）
try_ssh(){
  local extra="$1"
  /usr/bin/ssh $CM -o ConnectTimeout=10 -o ServerAliveInterval=5 $extra "$VPS_HOST" "mkdir -p $DEST_DIR" 2>>"$LOG"
}
if try_ssh ""; then
  say "direct ssh ok"
elif [ -n "$JUMP_HOST" ] && try_ssh "-J $JUMP_HOST"; then
  say "jump ssh ok ($JUMP_HOST)"
else
  say "FAIL: ssh unreachable"
  exit 1
fi
/usr/bin/rsync -avz -e "ssh $CM -o ConnectTimeout=10" "${EXIST[@]}" "$VPS_HOST:$DEST_DIR/" >>"$LOG" 2>&1
RC=$?
say "rsync rc=$RC files=${#EXIST[@]}"
exit $RC
