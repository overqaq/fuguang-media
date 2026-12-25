#!/bin/bash
# epg_sync_runtime.sh — 把仓库里的 EPG 抓取器同步到 launchd 运行时目录 /Users/Shared/epg
# （家目录 Documents 受 macOS TCC 保护，launchd 直跑工程目录会被拒；/Users/Shared 无此限制）
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DST=/Users/Shared/epg
mkdir -p "$DST/epg"
cp "$ROOT/scripts/epg_fetch.py" "$DST/epg_fetch.py"
sed 's|ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))|ROOT = "/Users/Shared/epg"|' \
  "$ROOT/scripts/epg_fetch.py" > "$DST/epg_fetch_run.py"
cp "$ROOT/epg/channels.json" "$DST/epg/channels.json"
cp "$ROOT/scripts/epg_deploy.sh" "$DST/epg_deploy.sh"
chmod 755 "$DST/epg_fetch.py" "$DST/epg_fetch_run.py" "$DST/epg_deploy.sh"
echo "synced to $DST"
