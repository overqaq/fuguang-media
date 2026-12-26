#!/usr/bin/env bash
# 装 / 卸 Mac 侧 6 小时收源推送定时器（launchd）。
#
#   bash tools/sources/install_cycle.sh          # 装（或重装）
#   bash tools/sources/install_cycle.sh status   # 看状态 + 最近一轮日志
#   bash tools/sources/install_cycle.sh run      # 立刻手动跑一轮
#   bash tools/sources/install_cycle.sh uninstall
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
LABEL="com.fanqie.sourcecycle"
# 第二个定时器：SLA 看门狗（老板 2026-12-23 硬性指标：央视/热门 >=3 条可用活源、其他 >=1）。
# 跟收源周期同一个镜像、同一个安装入口，免得两套 rsync 各同步一半（雷720）。
LABEL2="com.fanqie.sourcela"
LABEL3="com.fanqie.slaalive"   # 看门狗的看门狗（第九轮）：SLA 看门狗自己死了得有人报
PLIST_SRC="$ROOT/tools/sources/$LABEL.plist"
PLIST_DST="$HOME/Library/LaunchAgents/$LABEL.plist"
PLIST_SRC2="$ROOT/tools/sources/$LABEL2.plist"
PLIST_DST2="$HOME/Library/LaunchAgents/$LABEL2.plist"
PLIST_SRC3="$ROOT/tools/sources/$LABEL3.plist"
PLIST_DST3="$HOME/Library/LaunchAgents/$LABEL3.plist"
UID_NUM="$(id -u)"

# macOS TCC 把 ~/Documents 当受保护目录：launchd 起的进程读不进去（EPERM），
# 脚本放哪儿都没用——它拦的是路径。所以定时轮不在仓库里跑，而是把要用的
# 脚本+数据 rsync 到 Documents 外面（跟现有 com.fanqie.cnprobe 同一个思路）。
# 装的时候这一同步从 Terminal 跑（Terminal 有权限），仓库改了代码就重跑 install。
MIRROR="$HOME/fanqie-source-cycle"
sync_out() {
  mkdir -p "$MIRROR"
  # tools/prefilter 必须一起同步：refresh_live_list.sh 靠它探线，dedupe_gate.py 也
  # import 它的 normalize_channel（跟端上 ChannelNormalizer 同一口径）。少了它
  # 直播轮会默默 WARN 后继续用旧清单（set -e 被 `|| echo WARN` 吃了）。
  # app/src/main/assets/lx 必须一起同步（雷850）：否则镜像里 probe_lx_sources.py
  # 8/8 全部报「取不到脚本正文」，音乐脚本周期永远产不出新清单。
  for path in tools/sources tools/liveaudit tools/vod tools/prefilter server/source_intake server/crowd_latency/app checks app/src/main/assets/iptv app/src/main/assets/lx app/src/main/assets/subscription.json; do
    [ -e "$ROOT/$path" ] || continue
    mkdir -p "$MIRROR/$(dirname "$path")"
    rsync -a --delete --exclude '__pycache__' --exclude '*.pyc' --exclude 'out/' \
      "$ROOT/$path" "$MIRROR/$(dirname "$path")/"
  done
  # 定时器跑出来的产物不回写仓库，免得两边互相盖；日志单独一个目录。
  mkdir -p "$MIRROR/outputs/evidence"
  SIZE=$(du -sk "$MIRROR" | cut -f1)
  echo "已同步到 $MIRROR （${SIZE} KB）"
}

# bootout 后立刻 bootstrap 会撞 Bootstrap failed: 5（Input/output error）——
# 上一轮任务还没退干净就重装必踩。所以 bootout 后等一轮真的没了再装，失败重试 3 次。
reload_job() {  # $1=plist源 $2=plist目标 $3=label
  sed "s|@MIRROR@|$MIRROR|g" "$1" > "$2"
  launchctl bootout "gui/$UID_NUM/$3" 2>/dev/null || true
  for i in 1 2 3; do
    launchctl bootstrap "gui/$UID_NUM" "$2" 2>/dev/null && break
    sleep 3
  done
  launchctl print "gui/$UID_NUM/$3" 2>/dev/null | grep -E "state|program|run interval" | head -4
}

case "${1:-install}" in
  install)
    sync_out
    reload_job "$PLIST_SRC" "$PLIST_DST" "$LABEL"
    echo "已装：${PLIST_DST}（收源推送，6 小时一轮）"
    if [ -f "$PLIST_SRC2" ]; then
      reload_job "$PLIST_SRC2" "$PLIST_DST2" "$LABEL2"
      echo "已装：${PLIST_DST2}（SLA 看门狗，2 小时一轮）"
    fi
    if [ -f "$PLIST_SRC3" ]; then
      reload_job "$PLIST_SRC3" "$PLIST_DST3" "$LABEL3"
      echo "已装：${PLIST_DST3}（看门狗的看门狗，1 小时查一次它活没活）"
    fi
    ;;
  run)
    launchctl kickstart -k "gui/$UID_NUM/$LABEL" && echo "已触发一轮，看 $MIRROR/outputs/evidence/source_cycle/round_*.log"
    ;;
  runsla)
    launchctl kickstart -k "gui/$UID_NUM/$LABEL2" && echo "已触发 SLA 一轮，看 $MIRROR/outputs/evidence/source_sla/watch.log"
    ;;
  status)
    launchctl print "gui/$UID_NUM/$LABEL" 2>/dev/null | grep -E "state|last exit|runs|run interval" | head -6
    echo "--- 最近三轮 ---"
    ls -t "$MIRROR/outputs/evidence/source_cycle/"round_*.log 2>/dev/null | head -3 | while read -r f; do
      echo "[$(basename "$f")] $(tail -1 "$f")"
    done
    echo "--- SLA 看门狗 ---"
    launchctl print "gui/$UID_NUM/$LABEL2" 2>/dev/null | grep -E "state|last exit|runs|run interval" | head -6
    tail -5 "$MIRROR/outputs/evidence/source_sla/watch.log" 2>/dev/null
    ;;
  uninstall)
    launchctl bootout "gui/$UID_NUM/$LABEL" 2>/dev/null || true
    rm -f "$PLIST_DST"
    launchctl bootout "gui/$UID_NUM/$LABEL2" 2>/dev/null || true
    rm -f "$PLIST_DST2"
    echo "已卸载"
    ;;
  *)
    echo "用法: $0 [install|run|runsla|status|uninstall]"; exit 1 ;;
esac
