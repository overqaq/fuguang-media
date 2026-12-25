#!/usr/bin/env bash
# 直播清单刷新（livsrc_20261221）：收源 → 探线 → 出内置清单 + 报告 + 门禁
#
# 一条命令把「电视直播很多台打不开」治在数据侧：
#   1) S1 收源（server/source_intake，7 个公开池 + 现网基线）
#   2) 探线（与端上 StreamProbe 同 UA、直连绕代理）
#   3) 出清单：只保留至少有一条活线的频道（核心央视/卫视全死也保留，排尾部）；
#      2026-12-23 口径收窄：白名单只留央视主频道 18 + 热门卫视 9（sla_scope_rules.json），
#      其他小电视台/地方台/港澳台/付费子频道不再维护、不进清单（--scope-rules）；
#      公开池里的轮播/回放垃圾台仍用分组限额压掉（--cap 地方/其他）
#   4) 跑 checks/check_iptv_pool.py 门禁
#
# 用法: bash tools/liveaudit/refresh_live_list.sh [暂存目录]
# 产物: app/src/main/assets/iptv/cn_prefiltered.m3u
#       outputs/evidence/fanqie/iptv/prefilter_report.json
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"

# 与 app/src/main/java/com/fanqie/media/iptv/StreamProbe.kt DEFAULT_UA 保持一致：
# 探测口径必须等于端上口径，否则会把「UA 403 但播放器能播」的线误判成死线。
UA='Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36'
STAGE="${1:-tmp/iptv-refresh}"
ASSET="app/src/main/assets/iptv/cn_prefiltered.m3u"
REPORT="outputs/evidence/fanqie/iptv/prefilter_report.json"

mkdir -p "$STAGE/src"

echo "== 1/4 收源 =="
python3 -m server.source_intake run --repo-root . --out server/source_intake/out --json \
  2>/dev/null | tail -1 | tee "$STAGE/intake.json"
cp server/source_intake/out/sources.m3u "$STAGE/src/sources.m3u"

VERSION="$(python3 -c "import json;print(json.load(open('server/source_intake/out/subscription.json'))['version'])")"
COLLECTED="$(python3 -c "import json;print(json.load(open('$STAGE/intake.json'))['generatedAt'])")"

echo "== 2/4 探线 + 出清单 =="
python3 -I tools/prefilter/prefilter_iptv.py \
  --input-dir "$STAGE/src" \
  --out "$STAGE/cn_new.m3u" \
  --report "$STAGE/report.json" \
  --ua "$UA" --timeout 4 --concurrency 12 \
  --retries 2 --retry-delay 3 --segment-timeout 6 --segment-min-bytes 50000 --reprobe-dead 1 \
  --min-urls 1 --max-urls 5 --min-channels 1 --max-channels 460 \
  --scope-rules tools/sources/sla_scope_rules.json \
  --cap "地方=100" --cap "其他=60" \
  --drop-name-regex '\[(Geo-blocked|Not 24/7)\]' \
  --drop-name-regex '^[0-9]{4}年春晚$' \
  --only-alive --keep-core-dead \
  --note "Source: S1 source_intake product (server/source_intake/out/sources.m3u), subscription version ${VERSION}, collected ${COLLECTED}." \
  --note "Policy: whitelist only CCTV main 18 + hot satellite 9 (tools/sources/sla_scope_rules.json); other small/local channels are no longer maintained. Only channels with >=1 alive URL; core CCTV/卫视 kept even when dead (tail). Pool = 7 public playlists + baseline." \
  --note "Probe: each line tried twice (live lines flap); segment-level check fetches the first segment and requires >=50KB, verified lines rank first."

echo "== 3/4 落库 =="
cp "$ASSET" "$STAGE/cn_prefiltered.before.m3u"
cp "$STAGE/cn_new.m3u" "$ASSET"
mkdir -p "$(dirname "$REPORT")"
[ -f "$REPORT" ] && cp "$REPORT" "$STAGE/prefilter_report.before.json"
cp "$STAGE/report.json" "$REPORT"
echo "旧清单已备份: $STAGE/cn_prefiltered.before.m3u"

echo "== 4/4 门禁 =="
python3 -I checks/check_iptv_pool.py "$ROOT"
