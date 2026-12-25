#!/bin/bash
# 项目检查（fanqie-nas-media-server）：已拍板数值在「派生规格」里必须与「正本」逐字一致
# 起因：雷 210（盯工凭笔记把止损线 90min 抄成 45min）+ 本次任务书明列的雷（凭笔记转述数字）。
#       本线有三份正本（AvPlay 逆向、v1.0 旧规格、生态调研）和一份派生规格（客户端路线 v2.0），
#       数字在文档间搬运最容易漂，靠自觉回读不如一条命令。
# 用法：bash checks/check_spec_values.sh        （在项目根目录跑）
#       SPEC=<path> PINS=<path> bash checks/check_spec_values.sh   （覆盖路径）
# 退出码：0 PASS / 1 FAIL（有数值漂移或正本缺串）
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SPEC="${SPEC:-$ROOT/docs/MVP规格_客户端路线_20261204.md}"
PINS="${PINS:-$ROOT/outputs/evidence/avplay_reverse.md}"
V1="${V1:-$ROOT/docs/MVP规格_20261204.md}"
ECO="${ECO:-$ROOT/docs/调研_一站式聚合生态_20261204.md}"
VOD="${VOD:-$ROOT/docs/影视板块规格_20261206.md}"
fail=0

chk() { # chk <口径名> <期望串(BRE，已转义)> <正本文件> <派生规格>
  local name="$1" want="$2" src="$3" dst="$4"
  if [ ! -f "$src" ]; then echo "FAIL: 正本不存在 $src"; fail=1; return; fi
  local a b
  a=$(grep -c -- "$want" "$src" 2>/dev/null)
  b=$(grep -c -- "$want" "$dst" 2>/dev/null)
  if [ "${a:-0}" = "0" ]; then echo "FAIL: [$name] 正本里找不到「$want」($src) —— 期望串写错了或正本被改"; fail=1
  elif [ "${b:-0}" = "0" ]; then echo "FAIL: [$name] 派生规格里找不到「$want」($dst) —— 数值漂移"; fail=1
  else echo "ok:   [$name] 正本 ${a} 处 / 派生 ${b} 处"; fi
}

chk_re() { # chk_re <口径名> <正本正则> <正本文件> <派生正则> <派生规格>
  local name="$1" src_re="$2" src="$3" dst_re="$4" dst="$5"
  if [ ! -f "$src" ]; then echo "FAIL: 正本不存在 $src"; fail=1; return; fi
  if [ ! -f "$dst" ]; then echo "FAIL: 派生规格不存在 $dst"; fail=1; return; fi
  if ! grep -Eq -- "$src_re" "$src" 2>/dev/null; then
    echo "FAIL: [$name] 正本里找不到 /$src_re/ ($src) —— 期望式写错了或正本被改"; fail=1
  elif ! grep -Eq -- "$dst_re" "$dst" 2>/dev/null; then
    echo "FAIL: [$name] 派生规格里找不到 /$dst_re/ ($dst) —— 数值漂移"; fail=1
  else echo "ok:   [$name] 正本 /$src_re/ / 派生 /$dst_re/"; fi
}

[ -f "$SPEC" ] || { echo "FAIL: 派生规格不存在 $SPEC"; exit 1; }

echo "== [1] 熔断 / 竞速  正本=$PINS =="
chk "熔断 failure_threshold=3"  'FAILURE_THRESHOLD = 3'                 "$PINS" "$SPEC"
chk "熔断 cooldown=600000ms"    'COOLDOWN_MILLIS   = 600000'            "$PINS" "$SPEC"
chk "竞速 concurrency=3"        'concurrency = 3,'                                        "$PINS" "$SPEC"
chk "竞速 单目标15s/总30s"      'targetTimeoutMillis = 15000, totalTimeoutMillis = 30000' "$PINS" "$SPEC"

echo "== [2] 健康分公式  正本=$V1 =="
chk "health_score 权重 0.5/0.3/0.2" '0\.5\*hit_rate + 0\.3\*latency_score + 0\.2\*success_rate_24h' "$V1" "$SPEC"
chk "latency_score clamp 口径"      'latency_score = clamp(1 - (p95_ms - 500)/4500, 0, 1)'          "$V1" "$SPEC"

echo "== [3] IPTV 实测数字  正本=$ECO =="
chk "iptv-org 频道数 11466"   '#EXTINF 计数 = 11466'   "$ECO" "$SPEC"
chk "iptv 通过率 55.8%"       '通过 10029 = 55.8%'     "$ECO" "$SPEC"
chk "XTE-IPTV 归并口径 876/119/572" '876 频道归并成 119 组多源' "$ECO" "$SPEC"

echo "== [4] 影视板块规格 派生检查  派生=$VOD =="
if [ ! -f "$VOD" ]; then
  echo "FAIL: 派生规格不存在 $VOD"
  fail=1
else
  # 本规格附录 A 要求把自身加入派生清单；写法与旧派生规格不同，故按正则双向核对。
  chk_re "熔断 failure_threshold=3" 'FAILURE_THRESHOLD = 3' "$PINS" 'FAILURE_THRESHOLD=3' "$VOD"
  chk_re "熔断 cooldown=600000ms" 'COOLDOWN_MILLIS[[:space:]]*=[[:space:]]*600000' "$PINS" 'COOLDOWN_MILLIS=600000' "$VOD"
  chk_re "health_score 公式" \
    '0\.5\*hit_rate \+ 0\.3\*latency_score \+ 0\.2\*success_rate_24h' "$V1" \
    '0\.5\*hit_rate \+ 0\.3\*latency_score \+ 0\.2\*success_rate_24h' "$VOD"
  chk_re "取址竞速 concurrency=3" 'concurrency = 3,' "$PINS" 'concurrency=3 / 15s / 30s' "$VOD"
  chk_re "取址竞速 15s/30s" \
    'targetTimeoutMillis = 15000, totalTimeoutMillis = 30000' "$PINS" \
    'concurrency=3 / 15s / 30s' "$VOD"
  chk_re "流探测 3/3s/8s" '流探测（concurrency=3 / 3s / 8s）' "$SPEC" 'concurrency=3 / 3s / 8s' "$VOD"
fi

echo "== 反向检查：派生规格里不许出现的历史漂值 =="
for bad in 'cooldown=45' 'cooldown: 45' 'failure_threshold=5' 'concurrency=5' '90min 抄'; do
  for doc in "$SPEC" "$VOD"; do
    if [ -f "$doc" ] && grep -q -- "$bad" "$doc"; then
      echo "FAIL: 出现可疑旧值「$bad」($doc)"; fail=1
    fi
  done
done

if [ "$fail" = "0" ]; then echo "PASS: 派生规格与正本数值逐字一致"; exit 0; fi
echo "→ 修法：正本为准（雷 210：数字错了不报错，只会让阈值形同虚设）。改派生规格，不改正本。"
exit 1
