#!/usr/bin/env bash
# 坑号段机检（主管 12-23 16:3x 派单点名要这个脚本，之前仓库里根本没有）。
# 查三件事：①号重复（两个人同时占同一个号，合并时谁都不知道）——FAIL；
# ②正文引用了本文件没入册的雷号——WARN（账本有两套，引全局号不算错，见下）；
# ③最大号打出来，新坑入册前照一眼，别插到中间去（雷742 同族：同一个值多处定义必漂）。
set -uo pipefail
REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PITS="$REPO/docs/pits.md"
[ -f "$PITS" ] || { echo "PITNUM ok=0 找不到 $PITS"; exit 2; }
DUP=$(grep -o '^## 雷[0-9]\+' "$PITS" | awk '{print $3}' | sort | uniq -d)
MAX=$(grep -o '^## 雷[0-9]\+' "$PITS" | grep -o '[0-9]\+' | sort -n | tail -1)
# 正文引用的雷号（雷765 这种），必须都在标题里存在
REFS=$(grep -o '雷[0-9]\{3,4\}' "$PITS" | sed 's/雷//' | sort -un)
HEADS=$(grep -o '^## 雷[0-9]\+' "$PITS" | grep -o '[0-9]\+' | sort -un)
MISSING=$(comm -23 <(echo "$REFS") <(echo "$HEADS"))

rc=0
if [ -n "$DUP" ]; then echo "PITNUM FAIL 号重复：$(echo $DUP)"; rc=1; fi

# 全局前沿：雷号有两套账（本文件 + 全局账本），全局账本不在本机，靠盯工/老板
# 把已占到的最大号写进 docs/pit_global_max 这一行。本轮就踩过：本地入册 雷772 时
# 全局已占到 772，事后改成 773-775（雷742 同族：同一个值必须一处定义）。
GLOBAL=""
if [ -f "$REPO/docs/pit_global_max" ]; then
  GLOBAL=$(tr -dc '0-9' < "$REPO/docs/pit_global_max")
fi
NEXT=$(( MAX > ${GLOBAL:-0} ? MAX : ${GLOBAL:-0} ))
NEXT=$(( NEXT + 1 ))
if [ -n "$GLOBAL" ] && [ "$MAX" -lt "$GLOBAL" ]; then
  echo "PITNUM WARN 本地最大号 雷$MAX 落后全局前沿 雷${GLOBAL}，新坑要从 雷${NEXT} 起，别用 雷$((MAX+1))"
fi

# 悬空引用只算 WARN：雷号账本有两套——本文件（2026-12-21 起）和更早的全局账本，
# 正文引全局号（雷556/589/624）或写撞号说明（雷728）都是正常的，FAIL 会天天误报。
if [ -n "$MISSING" ]; then echo "PITNUM WARN 正文引了本文件没入册的雷号（可能是全局账本的号）：$(echo $MISSING)"; fi
if [ "$rc" = 0 ]; then
  echo "PITNUM ok=1 共 $(echo "$HEADS" | wc -l | tr -d ' ') 条，本地最大号 雷${MAX}，全局前沿 雷${GLOBAL:-未知}，下次入册 雷${NEXT}"
fi
exit $rc
