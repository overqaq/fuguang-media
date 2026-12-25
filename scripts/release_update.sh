#!/usr/bin/env bash
# 一键生成「浮光」OTA 更新清单（默认指向 GitHub Releases 大文件 + VPS 仅托管 <1KB update.json）
#
# 用法：
#   bash scripts/release_update.sh [APK路径] [更新说明] [--force] [--mirror https://dl.example.com/]
#
# 示例：
#   bash scripts/release_update.sh app/build/outputs/apk/release/app-release.apk "1. 新增画中画小窗\n2. 新增私密建议回复"
#
# 生成产物（位于 dist/update/）：
#   - fuguang-<versionName>.apk  （上传到 GitHub Releases，不占 VPS 流量！）
#   - update.json                （不到 1KB，上传到 VPS /v1/app/update.json，附带 SHA-256 与动态加速镜像列表）

set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
GRADLE_FILE="$ROOT/app/build.gradle.kts"
GITHUB_REPO="${FUGUANG_GITHUB_REPO:-overqaq/fuguang-media}"

APK_PATH=""
NOTES="优化播放体验与稳定性，建议更新至最新版本。"
FORCE="false"
CUSTOM_MIRROR=""

while [ $# -gt 0 ]; do
    case "$1" in
        --force)
            FORCE="true"
            shift
            ;;
        --mirror)
            CUSTOM_MIRROR="${2:-}"
            shift 2
            ;;
        *)
            if [ -z "$APK_PATH" ]; then
                APK_PATH="$1"
            else
                NOTES="$1"
            fi
            shift
            ;;
    esac
done

if [ -z "$APK_PATH" ]; then
    if [ -f "$ROOT/app/build/outputs/apk/release/app-release.apk" ]; then
        APK_PATH="$ROOT/app/build/outputs/apk/release/app-release.apk"
    elif [ -f "$ROOT/app/build/outputs/apk/debug/app-debug.apk" ]; then
        APK_PATH="$ROOT/app/build/outputs/apk/debug/app-debug.apk"
    else
        echo "错误：未找到 APK，请先构建或在第一个参数传入 APK 路径。" >&2
        exit 1
    fi
fi

if [ ! -f "$APK_PATH" ]; then
    echo "错误：APK 文件不存在：$APK_PATH" >&2
    exit 1
fi

VERSION_CODE=$(grep -E 'versionCode\s*=' "$GRADLE_FILE" | head -n 1 | sed -E 's/.*=[[:space:]]*([0-9]+).*/\1/')
VERSION_NAME=$(grep -E 'versionName\s*=' "$GRADLE_FILE" | head -n 1 | sed -E 's/.*"(.*)".*/\1/')

if [ -z "$VERSION_CODE" ] || [ -z "$VERSION_NAME" ]; then
    echo "错误：无法从 $GRADLE_FILE 读取 versionCode / versionName" >&2
    exit 1
fi

OUT_DIR="$ROOT/dist/update"
mkdir -p "$OUT_DIR"

APK_NAME="fuguang-${VERSION_NAME}.apk"
OUT_APK="$OUT_DIR/$APK_NAME"
cp "$APK_PATH" "$OUT_APK"

SHA256=$(shasum -a 256 "$OUT_APK" | awk '{print $1}')
SIZE_BYTES=$(wc -c < "$OUT_APK" | tr -d ' ')
PUBLISHED_AT=$(date +%Y-%m-%d)
TAG_NAME="v${VERSION_NAME}+${VERSION_CODE}"
GITHUB_DOWNLOAD_URL="https://github.com/${GITHUB_REPO}/releases/download/${TAG_NAME}/${APK_NAME}"

python3 - "$OUT_DIR/update.json" "$VERSION_CODE" "$VERSION_NAME" "$GITHUB_DOWNLOAD_URL" "$SHA256" "$SIZE_BYTES" "$FORCE" "$NOTES" "$PUBLISHED_AT" "$CUSTOM_MIRROR" <<'PY'
import json, sys
out_path, code, name, url, sha, size, force, notes, published, custom_mirror = sys.argv[1:]
mirrors = []
if custom_mirror:
    mirrors.append(custom_mirror)
mirrors.extend([
    "https://ghfast.top/",
    "https://gh-proxy.com/",
    "https://ghproxy.net/",
])
payload = {
    "versionCode": int(code),
    "versionName": name,
    "downloadUrl": url,
    "mirrors": mirrors,
    "sha256": sha,
    "sizeBytes": int(size),
    "force": force == "true",
    "releaseNotes": notes.replace("\\n", "\n"),
    "publishedAt": published,
}
with open(out_path, "w", encoding="utf-8") as f:
    json.dump(payload, f, ensure_ascii=False, indent=2)
    f.write("\n")
PY

echo "=========================================="
echo "已生成 GitHub 加速版 OTA 更新包："
echo "  1) 上传 APK 到 GitHub Release (Tag: ${TAG_NAME}):"
echo "     $OUT_APK"
echo "     （可在 Release 说明中附带：SHA256: ${SHA256}）"
echo "  2) 仅上传 <1KB 的 update.json 到你的 VPS（不消耗 APK 下载流量）："
echo "     scp \"$OUT_DIR/update.json\" root@your-server:/var/www/v1/app/update.json"
echo "=========================================="
echo "  版本: v${VERSION_NAME} (versionCode=${VERSION_CODE})"
echo "  大小: ${SIZE_BYTES} bytes"
echo "  SHA : ${SHA256}"
