#!/usr/bin/env bash
# 浮光一键发版：版本号+1 → 中文更新日志 → commit+tag → GitHub Actions 出包挂 Release
#                 → 生成 update.json 传 VPS → App 冷启动能弹更新
#
# 用法：
#   bash scripts/release_update.sh                    # 全流程发一个补丁版（默认）
#   bash scripts/release_update.sh --bump minor       # 次版本号 +1（0.0.2 -> 0.1.0）
#   bash scripts/release_update.sh --dry-run          # 只试算：看版本号和日志，不写不推不传
#   bash scripts/release_update.sh --no-push          # 本地 commit+tag 完就停（先看看）
#   bash scripts/release_update.sh --local-apk dist/update/fuguang-0.0.2.apk   # 不等 CI，用本地包
#   bash scripts/release_update.sh --force            # update.json 里 force=true（强更）
#
# 需要的环境（仓里只放占位符，真值在机器上）：
#   FUGUANG_VPS        VPS 的 ssh 别名（默认 your-vps）
#   FUGUANG_VPS_HTTP   VPS 的 http 前缀（默认 https://api.example.com）
#   FUGUANG_GITHUB_REPO owner/repo（默认 overqaq/fuguang-media）
#   FUGUANG_PUSH_REF   推送到远端的分支 refspec（默认 HEAD:main）
#   gh 已登录（gh auth status）、ssh 别名可达
#
# 旧用法仍可用：bash scripts/release_update.sh <APK路径> [更新说明]（等价 --local-apk + 手写说明）
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
GRADLE_FILE="$ROOT/app/build.gradle.kts"
LIB="$ROOT/tools/release/release_lib.py"
OUT_DIR="$ROOT/dist/update"
GITHUB_REPO="${FUGUANG_GITHUB_REPO:-overqaq/fuguang-media}"
VPS="${FUGUANG_VPS:-your-vps}"
VPS_HTTP="${FUGUANG_VPS_HTTP:-https://api.example.com}"
VPS_UPDATE_PATH="${FUGUANG_UPDATE_PATH:-/opt/crowd-latency/data/app_update.json}"
PUSH_REF="${FUGUANG_PUSH_REF:-HEAD:main}"

# 正式签名：本机要出 release 包（--local-apk 或本地自验）就从密钥目录把钥匙挂上。
# 文件不存在就什么都不做，build.gradle.kts 会退回 debug 签名并打警告（雷873）。
SECRETS_DIR="${FUGUANG_SECRETS_DIR:-$HOME/.config/alma/secrets}"
if [ -z "${FUGUANG_KEYSTORE:-}" ] && [ -f "$SECRETS_DIR/fuguang-release.keystore" ]; then
    export FUGUANG_KEYSTORE="$SECRETS_DIR/fuguang-release.keystore"
    export FUGUANG_KEYSTORE_PASSWORD="$(cat "$SECRETS_DIR/fuguang-release.keystore.password")"
    export FUGUANG_KEY_ALIAS="$(cat "$SECRETS_DIR/fuguang-release.key.alias" 2>/dev/null || echo fuguang)"
    export FUGUANG_KEY_PASSWORD="$(cat "$SECRETS_DIR/fuguang-release.key.password")"
fi

BUMP="patch"
DRY="0"
NO_PUSH="0"
LOCAL_APK=""
NOTES_FILE=""
FORCE=""
MIRROR_ARGS=()

while [ $# -gt 0 ]; do
    case "$1" in
        --bump) BUMP="${2:-patch}"; shift 2 ;;
        --dry-run) DRY="1"; shift ;;
        --no-push) NO_PUSH="1"; shift ;;
        --local-apk) LOCAL_APK="${2:-}"; shift 2 ;;
        --notes-file) NOTES_FILE="${2:-}"; shift 2 ;;
        --force) FORCE="--force"; shift ;;
        --mirror) MIRROR_ARGS+=(--mirror "${2:-}"); shift 2 ;;
        --help|-h) sed -n '2,26p' "$0"; exit 0 ;;
        *)
            # 兼容旧用法：第一个位置参数是 APK，第二个是说明
            if [ -z "$LOCAL_APK" ] && [ -f "$1" ]; then LOCAL_APK="$1"
            elif [ -z "$NOTES_FILE" ]; then
                NOTES_FILE="$(mktemp)"; printf '%s\n' "$1" > "$NOTES_FILE"
            fi
            shift ;;
    esac
done

say() { printf '\n\033[1m== %s\033[0m\n' "$*"; }
run() { if [ "$DRY" = "1" ]; then printf '   (dry-run) %s\n' "$*"; else "$@"; fi; }

cd "$ROOT"

# ---------- 0) 发车前检查 ----------
say "0) 发车前检查"
[ -f "$GRADLE_FILE" ] || { echo "找不到 $GRADLE_FILE" >&2; exit 1; }
git rev-parse --verify HEAD >/dev/null
if [ -n "$(git status --porcelain)" ] && [ "$DRY" = "0" ]; then
    echo "工作区不干净，先提交或 stash（发版提交必须只带版本号那一处改动）：" >&2
    git status --short | head -10 >&2
    exit 1
fi
command -v gh >/dev/null || { echo "没装 gh CLI（发版要它建 Release）" >&2; exit 1; }
gh auth status >/dev/null 2>&1 || { echo "gh 没登录：gh auth login" >&2; exit 1; }
BRANCH="$(git rev-parse --abbrev-ref HEAD)"
echo "   分支 $BRANCH @ $(git rev-parse --short HEAD)  远端 $GITHUB_REPO  推送 $PUSH_REF"
echo "   VPS $VPS ($VPS_HTTP)  清单落 $VPS_UPDATE_PATH"

# ---------- 1) 版本号 +1 ----------
say "1) 版本号 +1（--bump ${BUMP}）"
WRITE_FLAG=""
[ "$DRY" = "0" ] && WRITE_FLAG="--write"
BUMP_OUT="$(python3 "$LIB" bump --gradle "$GRADLE_FILE" --bump "$BUMP" $WRITE_FLAG | head -1)"
# release_lib 打印 "0.0.1(1) -> 0.0.2(2)"；dry-run 没写盘也能算出下一版
NEW_PART="${BUMP_OUT##*-> }"
VERSION_NAME="${NEW_PART%%(*}"
VERSION_CODE="${NEW_PART##*(}"
VERSION_CODE="${VERSION_CODE%%)*}"
TAG="v${VERSION_NAME}"
echo "   ${BUMP_OUT}  tag=${TAG}"
if git rev-parse -q --verify "refs/tags/${TAG}" >/dev/null; then
    echo "tag $TAG 已存在，先删掉或换个版本号" >&2; exit 1
fi

# ---------- 2) 中文更新日志（上次 tag 以来的提交，分新增/修复/优化） ----------
say "2) 生成中文更新日志"
LAST_TAG="$(git for-each-ref --sort=-creatordate --format='%(refname:lstrip=2)' refs/tags | head -1)"
echo "   上次 tag：${LAST_TAG:-（没有）}"
NOTES_OUT="${NOTES_FILE:-$(mktemp)}"
if [ -n "$NOTES_FILE" ]; then
    echo "   用外部说明文件 $NOTES_FILE"
else
    python3 "$LIB" changelog --repo "$ROOT" --since "${LAST_TAG:-}" --out "$NOTES_OUT" >/dev/null
fi
printf '   ---- 更新日志 ----\n'; sed 's/^/   /' "$NOTES_OUT"; printf '   ----------------\n'

if [ "$DRY" = "1" ]; then
    printf "\n(dry-run) 到此为止：没写版本号、没提交、没推、没传。"
    exit 0
fi

# ---------- 3) commit + tag ----------
say "3) 提交版本号并打 tag $TAG"
git add "$GRADLE_FILE"
git commit -q -m "chore(release): v${VERSION_NAME} (versionCode ${VERSION_CODE})

$(cat "$NOTES_OUT")"
git tag -a "$TAG" -F "$NOTES_OUT"
echo "   commit $(git rev-parse --short HEAD)  tag $TAG"

# ---------- 4) 推 main + tag（普通 push，历史已脱敏） ----------
if [ "$NO_PUSH" = "1" ]; then
    say "4) --no-push：不推远端，本地停在这"
else
    say "4) 推 $PUSH_REF + tag"
    # workflow 语法错会让 CI 秒挂且拿不到日志（雷881），推前自检一下
    python3 - "$ROOT/.github/workflows/release.yml" <<'PY'
import sys, yaml
path = sys.argv[1]
try:
    yaml.safe_load(open(path, encoding="utf-8"))
except Exception as exc:
    sys.exit(f"workflow YAML 解析失败（雷881）：{exc}")
PY
    run git push origin "$PUSH_REF"
    run git push origin "refs/tags/${TAG}"
fi

# ---------- 5) 拿到 APK（CI 出包，或 --local-apk 本地包） ----------
APK_NAME="fuguang-${VERSION_NAME}.apk"
mkdir -p "$OUT_DIR"
if [ -n "$LOCAL_APK" ]; then
    say "5) 用本地 APK：$LOCAL_APK"
    [ -f "$LOCAL_APK" ] || { echo "本地 APK 不存在：$LOCAL_APK" >&2; exit 1; }
    cp "$LOCAL_APK" "$OUT_DIR/$APK_NAME"
else
    say "5) 等 GitHub Actions 出包（release.yml）"
    SHA_COMMIT="$(git rev-parse HEAD)"
    for i in $(seq 1 60); do
        STATUS="$(gh run list --repo "$GITHUB_REPO" --workflow release.yml --commit "$SHA_COMMIT" \
                  --json status,conclusion --jq '.[0] | "\(.status) \(.conclusion)"' 2>/dev/null || true)"
        case "$STATUS" in
            *success*) echo "   CI 出包完成（第 ${i} 次轮询）"; break ;;
            *failure*) echo "   CI 失败：gh run view --log 看细节" >&2; exit 1 ;;
            *) printf '   等 CI... %s (%s/60)\n' "${STATUS:-排队中}" "$i" ;;
        esac
        [ "$i" = "60" ] && { echo "等 CI 超时（20 分钟）" >&2; exit 1; }
        sleep 20
    done
    run gh release download "$TAG" --repo "$GITHUB_REPO" -p "$APK_NAME" -D "$OUT_DIR" --clobber
fi

APK_PATH="$OUT_DIR/$APK_NAME"
[ -f "$APK_PATH" ] || { echo "拿不到 APK：$APK_PATH" >&2; exit 1; }

# ---------- 5.5) Release 正文以本地日志为准 ----------
# CI 那边 tag 注释可能被 checkout 过程 peel 掉（实测 v0.0.2 正文变成了提交信息），
# 所以这里用本地生成的更新日志 + 本地算出的 sha256 权威覆盖一次。
if [ "$NO_PUSH" = "0" ] && [ -z "$LOCAL_APK" ]; then
    say "5.5) 回写 Release 正文（中文日志 + 本地校验的 sha256）"
    SHA256="$(shasum -a 256 "$APK_PATH" | awk '{print $1}')"
    SIZE_BYTES="$(wc -c < "$APK_PATH" | tr -d ' ')"
    FINAL_NOTES="$(mktemp)"
    {
        cat "$NOTES_OUT"
        echo
        echo "---"
        echo "- 文件：\`$APK_NAME\`（$SIZE_BYTES 字节）"
        echo "- SHA-256：\`$SHA256\`"
    } > "$FINAL_NOTES"
    run gh release edit "$TAG" --repo "$GITHUB_REPO" --notes-file "$FINAL_NOTES"
    rm -f "$FINAL_NOTES"
fi

# ---------- 6) update.json ----------
say "6) 生成 update.json"
DOWNLOAD_URL="https://github.com/${GITHUB_REPO}/releases/download/${TAG}/${APK_NAME}"
python3 "$LIB" manifest \
    --apk "$APK_PATH" --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
    --notes-file "$NOTES_OUT" --download-url "$DOWNLOAD_URL" \
    --mirror "https://ghfast.top/" --mirror "https://gh-proxy.com/" --mirror "https://ghproxy.net/" \
    ${FORCE:+$FORCE} --out "$OUT_DIR/update.json"
cat "$OUT_DIR/update.json"

# ---------- 7) 传 VPS + 线上验证 ----------
if [ "$NO_PUSH" = "1" ]; then
    say "7) --no-push：跳过上传 VPS"
    exit 0
fi
say "7) 上传 VPS 并验证 App 能拉到"
STAMP="$(date +%Y%m%d_%H%M%S)"
run scp -q "$OUT_DIR/update.json" "${VPS}:/tmp/app_update_${STAMP}.json"
run ssh "$VPS" "if [ -f '$VPS_UPDATE_PATH' ]; then cp -a '$VPS_UPDATE_PATH' '${VPS_UPDATE_PATH}.bak_${STAMP}'; fi \
  && install -o crowdlatency -g crowdlatency -m 0644 /tmp/app_update_${STAMP}.json '$VPS_UPDATE_PATH' \
  && rm -f /tmp/app_update_${STAMP}.json"
for URL in "${VPS_HTTP}/v1/app/update.json" "https://api.fuguang.tv/v1/app/update.json"; do
    echo "   curl $URL"
    curl -s --noproxy '*' --max-time 20 "$URL" | head -c 400; echo
done

say "发版完成"
echo "  版本   v${VERSION_NAME} (versionCode ${VERSION_CODE})"
echo "  Release https://github.com/${GITHUB_REPO}/releases/tag/${TAG}"
echo "  APK     $APK_PATH"
echo "  清单    $OUT_DIR/update.json -> ${VPS}:${VPS_UPDATE_PATH}"
echo "  App 端  冷启动或「设置-检查更新」应弹 v${VERSION_NAME}"
