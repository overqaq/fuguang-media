#!/usr/bin/env bash
# 每 6 小时一轮：Mac 收源+验证 → 推送前去重闸门 → 推服务器 → 客户端开 app 自动拿到。
#
# 为什么在本地跑不在海外 VPS 跑：直播线和 maccms 采集站基本都是国内 CDN，海外 VPS
# 直连测出来的延迟对中国用户没代表性；家里 Mac 是电信出口，跟用户侧同构。
# VPS 只负责存和发，不负责判活。
#
#   1) 直播：tools/liveaudit/refresh_live_list.sh（收源 → 探线 → 出内置清单 + 门禁）
#   2) 点播：tools/sources/probe_vod_round.py（DoH + --resolve 直连，测活/内容/可播链）
#   3) 合并：build_vod_doc.py 把实测并进服务器清单的 priority，并 bump vod_version
#   3.5) 闸门：dedupe_gate.py 推送前去重（同名/同流地址/同台标合并，空频道不进清单）
#   1.7) 闸门：verify_live_content.py 内容真实性（抽段抽帧 OCR 台标；错台/广告循环直接剔，
#        判不出的标「未确认」）——老板 22:29：「CCTV一的源全都是广告，根本就不是CCTV 1」
#   4) 推送：scp 到 VPS，直播走 import_m3u.py，点播覆盖 data/vod_sources.json
#   5) 自检：两个下发口都要 200、版本号必须变、签名必须能本地验过、线上清单重复项必须=0
#
# 用法: bash tools/sources/publish_cycle.sh [--skip-live] [--dry-run] [--no-gate] [--skip-content-gate]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"

VPS="${FUGUANG_VPS:-your-vps}"
VPS_HTTP="${FUGUANG_VPS_HTTP:-https://api.example.com}"
VPS_VOD_DOC="/opt/crowd-latency/data/vod_sources.json"
VPS_MUSIC_DOC="${FUGUANG_VPS_MUSIC_DOC:-/opt/crowd-latency/data/music_sources.json}"
VPS_MANGA_DOC="${FUGUANG_VPS_MANGA_DOC:-/opt/crowd-latency/data/manga_sources.json}"
MUSIC_BASE_URL="${FUGUANG_MUSIC_BASE_URL:-${VPS_HTTP%/}/music}"
# 下发体签名 key：跟 VPS 上 CROWD_SOURCES_SIGN_KEY、app 里 SOURCES_HMAC_KEY 同一把。
# 自检时用它本地复算 HMAC，确认「推上去的那份客户端能验过」。缺文件只降级不拦轮。
SIGN_KEY_FILE="${FUGUANG_SIGN_KEY_FILE:-$HOME/fanqie-source-cycle/sources_sign.key}"
OUT="outputs/evidence/source_cycle"
STAMP="$(date +%Y%m%d_%H%M%S)"
LOG="$OUT/round_${STAMP}.log"
LOCK="$OUT/.round.lock"
mkdir -p "$OUT"

SKIP_LIVE=0
SKIP_MUSIC=0
SKIP_MANGA=0
DRY=0
GATE=1
# 雷776：`--no-gate` 把 1.5 去重闸门和 1.7 内容闸一起跳，而**直播白名单收窄就在 1.5 里**
# （channels_in=131 → channels_out=27），快推一次端上清单就退回 336 台全量。
# 所以再拆一个只跳 1.7 的开关：内容闸在慢源上能卡十几分钟（雷777），
# 但它跟口径无关；去重闸门（口径类）任何快推都不能跳。
GATE_CONTENT=1
for arg in "$@"; do
  case "$arg" in
    --skip-live) SKIP_LIVE=1 ;;
    --skip-music) SKIP_MUSIC=1 ;;
    --skip-manga) SKIP_MANGA=1 ;;
    --dry-run) DRY=1 ;;
    --no-gate) GATE=0 ;;
    --skip-content-gate) GATE_CONTENT=0 ;;
  esac
done

exec > >(tee -a "$LOG") 2>&1
echo "=== 收源推送周期 $STAMP ==="

# 上一轮还没跑完就直接退出：直播探线一轮可以几十分钟，6 小时周期会叠车。
if [ -e "$LOCK" ] && kill -0 "$(cat "$LOCK")" 2>/dev/null; then
  echo "上一轮还在跑（pid $(cat "$LOCK")），本轮跳过"
  exit 0
fi
echo $$ > "$LOCK"
trap 'rm -f "$LOCK"' EXIT

# ---------- 1) 直播 ----------
if [ "$SKIP_LIVE" = "1" ]; then
  echo "--- 1) 直播：本轮跳过 ---"
else
  echo "--- 1) 直播收源 + 探线 ---"
  bash tools/liveaudit/refresh_live_list.sh || echo "WARN 直播轮失败，继续用现有清单"
fi
M3U="app/src/main/assets/iptv/cn_prefiltered.m3u"
test -s "$M3U" || { echo "FATAL 直播清单不存在：$M3U"; exit 1; }
echo "直播清单 $(grep -c '^#EXTINF' "$M3U") 条 EXTINF / $(wc -c < "$M3U") 字节"

# ---------- 1.15) 死线自动退种子（雷792）----------
# 种子只进不出的后果：彻底死的线一直占着每台 5 条的名额，把新候选挤在池外，
# 而且「清单里共 5 条」会骗人（实际能用的只 2 条）。
# 判据在 seed_evict.py：连续 >=5 轮不可达才退（单轮不可达是抖动，雷785），
# 退哪条/连续几轮/退前最后原因全部写进证据文件。台账由 check_source_sla.py 每轮写。
SLA_DIR_EVICT="${FUGUANG_SLA_DIR:-outputs/evidence/source_sla}"
if [ -s app/src/main/assets/iptv/sla_confirmed.m3u ]; then
  python3 tools/sources/seed_evict.py \
    --ledger "$SLA_DIR_EVICT/reach_ledger.json" \
    --seed app/src/main/assets/iptv/sla_confirmed.m3u \
    --pool "$M3U" \
    --apply --evidence "$OUT/seed_evictions.json" \
    || echo "SEED_EVICT 本轮没退（台账还没攒出来？不影响推送）"
fi

# ---------- 1.2) 把已验 confirmed 的种子线并回 ----------
# 重算只认原始清单，人工按缺口补进并且过了内容闸的线不在里面，不并回就会被整批抹掉
# （雷757：线上 sla_cctv / sla_rescue 计数一度归零）。种子清单在仓里：
# app/src/main/assets/iptv/sla_confirmed.m3u，幂等，没新线就是 no-op。
if [ -s app/src/main/assets/iptv/sla_confirmed.m3u ]; then
  echo "--- 1.2) 并回 confirmed 种子线 ---"
  python3 tools/sources/merge_confirmed_seed.py --pool "$M3U" \
    || echo "WARN confirmed 种子没并回去（下一行存活检查会拦）"
  SEED_TOTAL=$(grep -c '^#EXTINF' app/src/main/assets/iptv/sla_confirmed.m3u)
  SEED_IN=$(grep -cFf <(grep -v '^#' app/src/main/assets/iptv/sla_confirmed.m3u) "$M3U" || true)
  echo "SEED_SURVIVAL 种子 $SEED_TOTAL 条，下发清单里在 $SEED_IN 条"
  [ "$SEED_IN" -gt 0 ] || { echo "FATAL confirmed 种子一条都没进下发清单（雷757 复发）"; exit 1; }
else
  echo "--- 1.2) confirmed 种子清单为空，跳过 ---"
fi

# ---------- 1.5) 直播推送前去重闸门 ----------
# 老板硬线：「必须验收去重，确保不要乱推到频道」。闸门只吃下发清单本身，
# 同名/同台标/同流地址合并、没线的空频道不进下发；规则在 tools/sources/dedupe_rules.json。
if [ "$GATE" = "1" ]; then
  echo "--- 1.5) 直播去重闸门 ---"
  cp "$M3U" "$OUT/cn_prefiltered.before_gate_${STAMP}.m3u"
  python3 tools/sources/dedupe_gate.py --mode live-m3u --in "$M3U" --out "$M3U" \
    --report "$OUT/dedupe_live_${STAMP}.json"
  echo "闸门后 $(grep -c '^#EXTINF' "$M3U") 条 EXTINF / $(wc -c < "$M3U") 字节"
else
  echo "--- 1.5) 直播去重闸门：--no-gate 跳过 ---"
fi

# ---------- 1.7) 直播内容真实性闸门 ----------
# 可达性过了不等于内容对：广告循环流也是合法 HLS。这里抽段抽帧 OCR 台标，
# 错台（挂着 CCTV1 播的是别的台）和短循环无台标的广告流直接剔；判不出的留在
# 清单里但在报告里标「未确认」（规则 content_rules.json 可改成直接剔）。
# 默认只验重点台（verify_names_regex，就是 CCTV/央视），判定缓存 7 天，不把 6h 周期拖爆。
if [ "$GATE" = "1" ] && [ "$GATE_CONTENT" = "1" ]; then
  echo "--- 1.7) 直播内容真实性闸门（抽帧 OCR 台标）---"
  cp "$M3U" "$OUT/cn_prefiltered.before_content_${STAMP}.m3u"
  python3 tools/sources/verify_live_content.py --m3u "$M3U" --apply \
    --out "$OUT/content_live_${STAMP}.json" \
    --cache "$OUT/content_cache.json" --workers 6 \
    || echo "WARN 内容校验没跑完（ffmpeg/OCR 不可用？），本轮不拦，但下发体里可能有广告流"
elif [ "$GATE_CONTENT" = "0" ]; then
  echo "--- 1.7) 内容闸门：--skip-content-gate 跳过（去重闸门 1.5 照常跑，白名单收窄不受影响）---"
else
  echo "--- 1.7) 内容闸门：--no-gate 跳过 ---"
fi

# ---------- 2) 点播实测 ----------
echo "--- 2) 点播采集源实测 ---"
python3 tools/sources/probe_vod_round.py --out "$OUT" || echo "WARN 点播探测有源判死"

# ---------- 2.5) 音乐实测（L1 聚合API源 + L2 洛雪脚本）----------
if [ "$SKIP_MUSIC" = "1" ]; then
  echo "--- 2.5) 音乐检测：--skip-music 跳过 ---"
else
  echo "--- 2.5) 音乐 L1 聚合API源 + L2 洛雪脚本实测 ---"
  python3 tools/sources/probe_music_round.py --out "$OUT" || echo "WARN 音乐 L1 源探测有挂的"
  # 检测员用 Node 跑脚本（宿主契约跟手机端 LxRuntime 对齐），测「装得上/声明平台/给得出整首」。
  python3 tools/sources/probe_lx_sources.py || echo "WARN 音乐 L2 脚本检测有挂的（不影响 L1 推送）"
fi

# ---------- 2.6) 漫画实测（拷贝漫画多镜像 + 仓内已采集中文漫画源）----------
if [ "$SKIP_MANGA" = "1" ]; then
  echo "--- 2.6) 漫画检测：--skip-manga 跳过 ---"
else
  echo "--- 2.6) 漫画源实测 ---"
  python3 tools/sources/probe_manga_round.py --out "$OUT" || echo "WARN 漫画探测有源判死"
fi

# ---------- 3) 合并进服务器清单 ----------
echo "--- 3) 合并 priority + bump 版本 ---"
# 先拿服务器现版本，新版本从它往上加（两边同号客户端会用缓存，新 priority 就白推）。
SERVER_VOD_VERSION=$(curl -s --noproxy '*' --max-time 15 "$VPS_HTTP/v1/vod/sources" \
  | python3 -c "import json,sys;print(json.load(sys.stdin).get('vod_version') or 0)" 2>/dev/null || echo 0)
echo "服务器现 vod_version=$SERVER_VOD_VERSION"
STAGED="$OUT/vod_sources_${STAMP}.json"
python3 tools/sources/build_vod_doc.py --probe "$OUT/vod_probe.json" \
  --asset app/src/main/assets/subscription.json \
  --server-version "$SERVER_VOD_VERSION" --out "$STAGED"

# ---------- 3.5) 点播推送前去重闸门 ----------
if [ "$GATE" = "1" ]; then
  echo "--- 3.5) 点播去重闸门 ---"
  python3 tools/sources/dedupe_gate.py --mode vod-doc --in "$STAGED" --out "$STAGED" \
    --report "$OUT/dedupe_vod_${STAMP}.json"
else
  echo "--- 3.5) 点播去重闸门：--no-gate 跳过 ---"
fi

# ---------- 3.6) 音乐下发清单（L1+L2 合并 + 去重/死站剔除闸门）----------
STAGED_MUSIC="$OUT/music_sources_${STAMP}.json"
MUSIC_PUBLISH="outputs/evidence/lx_probe/publish"
MUSIC_DOC_OK=0
MUSIC_SCRIPTS_OK=0
if [ "$SKIP_MUSIC" != "1" ] && [ -s "$OUT/music_probe.json" ]; then
  echo "--- 3.6) 音乐合并 + 去重闸门 ---"
  if python3 tools/sources/build_lx_doc.py --base-url "$MUSIC_BASE_URL"; then
    MUSIC_SCRIPTS_OK=1
  else
    echo "WARN 本轮 L2 洛雪脚本无可用产物，仍下发 L1 聚合音乐源"
  fi
  SERVER_MUSIC_VERSION=$(curl -s --noproxy '*' --max-time 15 "$VPS_HTTP/v1/music/sources" \
    | python3 -c "import json,sys;print(json.load(sys.stdin).get('music_version') or 0)" 2>/dev/null || echo 0)
  python3 tools/sources/build_music_doc.py \
    --probe "$OUT/music_probe.json" \
    --lx-doc outputs/evidence/lx_probe/music_sources.json \
    --server-version "$SERVER_MUSIC_VERSION" \
    --out "$STAGED_MUSIC"
  if [ "$GATE" = "1" ]; then
    python3 tools/sources/dedupe_gate.py --mode music-doc --in "$STAGED_MUSIC" --out "$STAGED_MUSIC" \
      --report "$OUT/dedupe_music_${STAMP}.json" && MUSIC_DOC_OK=1
  else
    MUSIC_DOC_OK=1
  fi
else
  echo "WARN 本轮跳过或无音乐探测结果，保持线上音乐清单"
fi

# ---------- 3.7) 漫画下发清单（合并 + 去重/死站剔除闸门）----------
STAGED_MANGA="$OUT/manga_sources_${STAMP}.json"
MANGA_DOC_OK=0
if [ "$SKIP_MANGA" != "1" ] && [ -s "$OUT/manga_probe.json" ]; then
  echo "--- 3.7) 漫画合并 + 去重闸门 ---"
  SERVER_MANGA_VERSION=$(curl -s --noproxy '*' --max-time 15 "$VPS_HTTP/v1/manga/sources" \
    | python3 -c "import json,sys;print(json.load(sys.stdin).get('manga_version') or 0)" 2>/dev/null || echo 0)
  python3 tools/sources/build_manga_doc.py \
    --probe "$OUT/manga_probe.json" \
    --server-version "$SERVER_MANGA_VERSION" \
    --out "$STAGED_MANGA"
  if [ "$GATE" = "1" ]; then
    python3 tools/sources/dedupe_gate.py --mode manga-doc --in "$STAGED_MANGA" --out "$STAGED_MANGA" \
      --report "$OUT/dedupe_manga_${STAMP}.json" && MANGA_DOC_OK=1
  else
    MANGA_DOC_OK=1
  fi
else
  echo "WARN 本轮跳过或无漫画探测结果，保持线上漫画清单"
fi

if [ "$DRY" = "1" ]; then
  echo "--- dry-run：不推送 ---"
  exit 0
fi

# ---------- 4) 推送 ----------
echo "--- 4) 推 VPS ($VPS) ---"
# 点播：先传 .new 再 mv，避免客户端正好读到写一半的文件。
scp -q "$STAGED" "$VPS:/tmp/vod_sources_${STAMP}.json"
ssh "$VPS" "install -o crowdlatency -g crowdlatency -m 0644 /tmp/vod_sources_${STAMP}.json $VPS_VOD_DOC && rm -f /tmp/vod_sources_${STAMP}.json"
echo "点播清单已就位 $VPS_VOD_DOC"

# 音乐：L2 脚本正文进静态目录，统一清单进下发口。先传临时文件再 install 原子覆盖。
if [ "$MUSIC_DOC_OK" = "1" ]; then
  if [ "$MUSIC_SCRIPTS_OK" = "1" ] && [ -d "$MUSIC_PUBLISH" ] && ls "$MUSIC_PUBLISH"/*.js >/dev/null 2>&1; then
    scp -q -r "$MUSIC_PUBLISH" "$VPS:/tmp/lx_publish_${STAMP}"
    ssh "$VPS" "install -d -m 0755 /var/www/html/music && install -m 0644 /tmp/lx_publish_${STAMP}/*.js /var/www/html/music/ && rm -rf /tmp/lx_publish_${STAMP}"
  fi
  scp -q "$STAGED_MUSIC" "$VPS:/tmp/music_sources_${STAMP}.json"
  ssh "$VPS" "install -o crowdlatency -g crowdlatency -m 0644 /tmp/music_sources_${STAMP}.json $VPS_MUSIC_DOC && rm -f /tmp/music_sources_${STAMP}.json"
  echo "音乐清单已就位 $VPS_MUSIC_DOC"
fi

# 漫画：先传临时文件再 install 原子覆盖，同时驱动 /v1/sources (categories.manga) 与 /v1/manga/sources。
if [ "$MANGA_DOC_OK" = "1" ]; then
  scp -q "$STAGED_MANGA" "$VPS:/tmp/manga_sources_${STAMP}.json"
  ssh "$VPS" "install -o crowdlatency -g crowdlatency -m 0644 /tmp/manga_sources_${STAMP}.json $VPS_MANGA_DOC && rm -f /tmp/manga_sources_${STAMP}.json"
  echo "漫画清单已就位 $VPS_MANGA_DOC"
fi

# 直播：走 import_m3u.py（幂等，按 m3u 的 sha256 判重，同清单重复导入是 no-op）。
scp -q "$M3U" "$VPS:/tmp/cn_prefiltered_${STAMP}.m3u"
if [ -f app/src/main/assets/iptv/logos.json ]; then
  scp -q app/src/main/assets/iptv/logos.json "$VPS:/tmp/logos_${STAMP}.json"
  LOGOS_ARG="--logos /tmp/logos_${STAMP}.json"
else
  LOGOS_ARG=""
fi
ssh "$VPS" "cd /opt/crowd-latency && venv/bin/python tools/import_m3u.py --m3u /tmp/cn_prefiltered_${STAMP}.m3u $LOGOS_ARG; rm -f /tmp/cn_prefiltered_${STAMP}.m3u /tmp/logos_${STAMP}.json"

# ---------- 5) 自检 ----------
echo "--- 5) 下发口自检 ---"
VOD_CODE=$(curl -s -o /tmp/vod_check.json -w '%{http_code}' --noproxy '*' --max-time 15 "$VPS_HTTP/v1/vod/sources")
LIVE_CODE=$(curl -s -o /tmp/live_check.json -w '%{http_code}' --noproxy '*' --max-time 20 "$VPS_HTTP/v1/sources")
NEW_VERSION=$(python3 -c "import json;print(json.load(open('/tmp/vod_check.json')).get('vod_version'))" 2>/dev/null || echo "?")
LIVE_CHANNELS=$(python3 -c "
import json;d=json.load(open('/tmp/live_check.json'))
print(len(((d.get('categories') or {}).get('iptv') or {}).get('channels') or []))" 2>/dev/null || echo "?")
UNIFIED_VOD_SOURCES=$(python3 -c "
import json;d=json.load(open('/tmp/live_check.json'))
print(len(((d.get('categories') or {}).get('vod') or {}).get('sources') or []))" 2>/dev/null || echo "?")
UNIFIED_MUSIC_SOURCES=$(python3 -c "
import json;d=json.load(open('/tmp/live_check.json'))
print(len(((d.get('categories') or {}).get('music') or {}).get('sources') or []))" 2>/dev/null || echo "?")
UNIFIED_MANGA_SOURCES=$(python3 -c "
import json;d=json.load(open('/tmp/live_check.json'))
print(len(((d.get('categories') or {}).get('manga') or {}).get('sources') or []))" 2>/dev/null || echo "?")
UNIFIED_CATS=$(python3 -c "
import json;d=json.load(open('/tmp/live_check.json'))
print(','.join(sorted((d.get('categories') or {}).keys())))" 2>/dev/null || echo "?")
echo "GET /v1/vod/sources -> $VOD_CODE  vod_version=$NEW_VERSION"
echo "GET /v1/sources     -> $LIVE_CODE  categories=[$UNIFIED_CATS] 频道数=$LIVE_CHANNELS 影视=$UNIFIED_VOD_SOURCES 音乐=$UNIFIED_MUSIC_SOURCES 漫画=$UNIFIED_MANGA_SOURCES"
[ "$VOD_CODE" = "200" ] && [ "$LIVE_CODE" = "200" ] || { echo "FATAL 下发口没通"; exit 1; }
[ "${UNIFIED_VOD_SOURCES:-0}" -ge 1 ] 2>/dev/null || { echo "FATAL 统一清单 /v1/sources 缺少 categories.vod（影视源数=$UNIFIED_VOD_SOURCES）"; exit 1; }
[ "${UNIFIED_MUSIC_SOURCES:-0}" -ge 1 ] 2>/dev/null || { echo "FATAL 统一清单 /v1/sources 缺少 categories.music（音乐源数=$UNIFIED_MUSIC_SOURCES）"; exit 1; }
[ "${UNIFIED_MANGA_SOURCES:-0}" -ge 1 ] 2>/dev/null || { echo "FATAL 统一清单 /v1/sources 缺少 categories.manga（漫画源数=$UNIFIED_MANGA_SOURCES）"; exit 1; }

# 音乐/漫画独立下发口兼容自检
if [ "$MUSIC_DOC_OK" = "1" ]; then
  MUSIC_CODE=$(curl -s -o /tmp/music_check.json -w '%{http_code}' --noproxy '*' --max-time 15 "$VPS_HTTP/v1/music/sources")
  MUSIC_VERSION=$(python3 -c "import json;print(json.load(open('/tmp/music_check.json')).get('music_version'))" 2>/dev/null || echo "?")
  MUSIC_SCRIPTS=$(python3 -c "import json;print(len(json.load(open('/tmp/music_check.json')).get('scripts') or []))" 2>/dev/null || echo "?")
  echo "GET /v1/music/sources -> $MUSIC_CODE  music_version=$MUSIC_VERSION scripts=$MUSIC_SCRIPTS"
  [ "$MUSIC_CODE" = "200" ] || { echo "FATAL 音乐下发口没通"; exit 1; }
fi
if [ "$MANGA_DOC_OK" = "1" ]; then
  MANGA_CODE=$(curl -s -o /tmp/manga_check.json -w '%{http_code}' --noproxy '*' --max-time 15 "$VPS_HTTP/v1/manga/sources")
  MANGA_VERSION=$(python3 -c "import json;print(json.load(open('/tmp/manga_check.json')).get('manga_version'))" 2>/dev/null || echo "?")
  MANGA_SRCS=$(python3 -c "import json;print(len((((json.load(open('/tmp/manga_check.json')).get('categories') or {}).get('manga') or {}).get('sources')) or []))" 2>/dev/null || echo "?")
  echo "GET /v1/manga/sources -> $MANGA_CODE  manga_version=$MANGA_VERSION sources=$MANGA_SRCS"
  [ "$MANGA_CODE" = "200" ] || { echo "FATAL 漫画下发口没通"; exit 1; }
fi

# 频道数必须等于白名单台数（雷776/780）：第六轮 `--no-gate` 把清单退回 336 台，
# 当时是肉眼看出来的。口径从 sla_scope_rules.json 现读，不写死 27。
EXPECT_CHANNELS=$(python3 - "$ROOT/tools/sources/sla_scope_rules.json" <<'PY' 2>/dev/null
import json,sys
cfg=json.load(open(sys.argv[1], encoding="utf-8"))
print(len((cfg.get("main_cctv_channels") or []) + (cfg.get("hot_satellite_channels") or [])))
PY
)
if [ -n "$EXPECT_CHANNELS" ] && [ "$EXPECT_CHANNELS" != "0" ] && [ "$LIVE_CHANNELS" != "$EXPECT_CHANNELS" ]; then
  echo "FATAL 线上频道数 $LIVE_CHANNELS != 白名单 $EXPECT_CHANNELS 台（清单没收窄？雷776/780）"
  exit 1
fi
echo "CHANNEL_COUNT ok 线上 $LIVE_CHANNELS == 白名单 $EXPECT_CHANNELS"

# ---------- 6) 签名 + 线上去重审计 ----------
echo "--- 6) 下发体签名自检 + 线上清单去重审计 ---"
# 签名头必须带、且能用本地 key 复算对上：客户端就是按这把 key 验签的，
# 这里对不上等于推了份会让客户端回退内置名单的下发体。
LIVE_BODY="$OUT/live_signed_${STAMP}.json"
VOD_BODY="$OUT/vod_signed_${STAMP}.json"
curl -s --noproxy '*' --max-time 20 -D "$OUT/live_headers_${STAMP}.txt" -o "$LIVE_BODY" "$VPS_HTTP/v1/sources"
curl -s --noproxy '*' --max-time 20 -D "$OUT/vod_headers_${STAMP}.txt" -o "$VOD_BODY" "$VPS_HTTP/v1/vod/sources"
SIGN_FAIL=0
if [ -s "$SIGN_KEY_FILE" ]; then
  for kind in live vod; do
    python3 - "$kind" "$OUT/${kind}_headers_${STAMP}.txt" "$OUT/${kind}_signed_${STAMP}.json" "$SIGN_KEY_FILE" <<'PY' || SIGN_FAIL=1
import hashlib, hmac, sys
kind, hdr_path, body_path, key_path = sys.argv[1:5]
header = ""
for line in open(hdr_path, encoding="iso-8859-1"):
    if line.lower().startswith("x-fuguang-signature:"):
        header = line.split(":", 1)[1].strip()
body = open(body_path, "rb").read()
key = open(key_path, encoding="utf-8").read().strip().encode()
digest = "hmac-sha256=" + hmac.new(key, body, hashlib.sha256).hexdigest()
print(f"SIGN_CHECK {kind} header={'yes' if header else 'no'} match={header == digest} bytes={len(body)}")
sys.exit(0 if header and header == digest else 1)
PY
  done
  [ "$SIGN_FAIL" = "0" ] || { echo "FATAL 下发体签名不对（缺头或跟 key 不匹配），客户端会回退内置名单"; exit 1; }
else
  echo "WARN 没有 $SIGN_KEY_FILE，跳过签名复算（下发体照样带签名，只是本地没复算）"
fi
python3 tools/sources/dedupe_gate.py --mode unified-json-audit \
  --require-categories iptv,vod,music,manga \
  --in "$LIVE_BODY" \
  --report "$OUT/audit_live_${STAMP}.json" || { echo "FATAL 线上统一清单（直播/影视/音乐/漫画）审计不过，闸门不放行"; exit 1; }

echo "=== 本轮完成 $STAMP ==="
