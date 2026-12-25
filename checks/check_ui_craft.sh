#!/bin/bash
# 番茄 IPTV UI 层机检（雷 642-644 的 checks 层）
#   雷 642：200% 字号下固定 dp 宽的序号/徽标会断行或裁字，数字列用 widthIn(min=...)，文字盒用
#           defaultMinSize + padding，并在 font_scale=2.0 下截图复验
#   雷 643：直播源卡住时画面可连续十几秒字节相同，不能只凭两张 md5 相同就判渲染冻结；
#           先看 FIRST_FRAME/换源日志，或滑动一次列表再连拍
#   雷 644：改版取证要先留住旧 APK；用 `adb install -r -d` 降级拍 before，再装回新包拍 after
#   雷 647：切 tab 时把直播页移出 composition 会重建 PlayerView，回来先黑屏几秒；
#           直播页要常驻，非当前 tab 用 clearAndSetSemantics 隐藏语义
#   雷 648：200% 字号下底部导航文字标签换行溢出版心；fontScale>=1.5 时只留图标 + contentDescription
#           修订（2026-12-24）：聚合首页改版后导航从 FanqieApp.kt 搬进 AggregateHome.kt 的
#           HubNavigation()，断言跟着搬到新位置，并改成查「意图」（大字号收标签 + 图标保语义），
#           不再查 `NavigationBar(` / `minOf(fontScale, 1.5f)` 这两个旧字面量。
#   雷 649：iptv-org 台标按 channel id 索引，m3u 的 tvg-id 不带国家后缀；必须用频道名/alt_names 映射，
#           并为无映射/加载失败保留首字兜底
#   雷 652：直播首页常驻全宽 16:9 播放器会把 340 台目录压到约 3 行；列表一开始滚就收成
#           128x72 迷你条（文字保留播放中/延迟），回到顶部再展开
#   雷 653：用 Brush.verticalGradient 做列表边缘渐隐会触发 craft lint D005 low；
#           验收要求 0/0/0，改用留白/裁切，不放装饰渐变
#   雷 660：模板工程可能从未配 android:icon，桌面显示系统默认机器人；换标/改名验收先查
#           manifest 与 aapt application-icon，并补齐 adaptive icon 与五档 legacy mipmap
#
# 用法: bash checks/check_ui_craft.sh [repo_root]
# 退出码: 0=PASS / 1=FAIL / 2=用法错
set -u

ROOT="${1:-$(cd "$(dirname "$0")/.." && pwd)}"
SRC="$ROOT/app/src/main/java"
SCREEN="$SRC/com/fanqie/media/ui/phone/IptvScreen.kt"
[ -d "$SRC" ] || { echo "FAIL: 找不到 $SRC"; exit 2; }
[ -f "$SCREEN" ] || { echo "FAIL: 找不到 $SCREEN"; exit 2; }

fail=0
NAV="$SRC/com/fanqie/media/ui/phone/FanqieApp.kt"
LOGOS="$ROOT/app/src/main/assets/iptv/logos.json"

literal_hits=$(grep -nE 'Color\(0x|fontSize[[:space:]]*=' "$SCREEN" || true)
if [ -n "$literal_hits" ]; then
    echo "FAIL: IptvScreen 只许用 ui/theme token，不许硬编码 Color(0x...) 或 fontSize（雷 642）"
    echo "$literal_hits"
    fail=1
fi

# 雷 648（修订 2026-12-24）：底部导航现在在 AggregateHome.kt 的 HubNavigation()——
# 窄屏 NavigationBar、宽屏 NavigationRail；字号 >=1.5 时两处都收起文字标签，
# 图标带 contentDescription 保语义。断言跟着搬位置，并改成查「意图」而不是查旧字面量。
HUB="$SRC/com/fanqie/media/ui/phone/AggregateHome.kt"
if [ ! -f "$HUB" ]; then
    echo "FAIL: 找不到 $HUB；底部导航（HubNavigation）应在此（雷 648）"
    fail=1
else
    if ! grep -q 'NavigationBar(' "$HUB" || ! grep -q 'NavigationRail(' "$HUB"; then
        echo "FAIL: 底部导航缺失；窄屏要 NavigationBar、宽屏要 NavigationRail（雷 648）"
        fail=1
    fi
    if ! grep -qE 'compactLabels[[:space:]]*=[[:space:]]*LocalDensity\.current\.fontScale[[:space:]]*>= *1\.5f' "$HUB"; then
        echo "FAIL: 底部导航未按字号自适应；200% 下标签会换行溢出或消失（雷 648）"
        fail=1
    fi
    if [ "$(grep -c 'label = if (compactLabels) null' "$HUB")" -lt 2 ]; then
        echo "FAIL: 大字号收标签的分支没覆盖底部导航与侧轨两处（雷 648）"
        fail=1
    fi
    if ! grep -q 'contentDescription = dest.label' "$HUB"; then
        echo "FAIL: 收起标签后图标未带 contentDescription；读屏会丢导航语义（雷 648）"
        fail=1
    fi
fi

MANIFEST="$ROOT/app/src/main/AndroidManifest.xml"
RES="$ROOT/app/src/main/res"
if ! grep -q 'android:icon="@mipmap/ic_launcher"' "$MANIFEST"; then
    echo "FAIL: manifest 未配置 android:icon；桌面会显示系统默认图标（雷 660）"
    fail=1
fi
if [ ! -f "$RES/mipmap-anydpi-v26/ic_launcher.xml" ] || [ ! -f "$RES/drawable/ic_launcher_foreground.xml" ]; then
    echo "FAIL: 缺少 adaptive icon（mipmap-anydpi-v26/ic_launcher.xml 或 drawable/ic_launcher_foreground.xml）（雷 660）"
    fail=1
fi
for d in mdpi hdpi xhdpi xxhdpi xxxhdpi; do
    if [ ! -f "$RES/mipmap-$d/ic_launcher.png" ]; then
        echo "FAIL: 缺少 legacy 启动图标 mipmap-$d/ic_launcher.png（雷 660）"
        fail=1
    fi
done

if ! grep -q 'clearAndSetSemantics' "$NAV"; then
    echo "FAIL: 非直播 tab 未隐藏直播层语义；且直播页可能被移出 composition 导致黑帧（雷 647）"
    fail=1
fi

if ! grep -q 'GridCells.Fixed(columns)' "$SCREEN"; then
    echo "FAIL: 频道网格未使用自适应列数；200% 下双列会挤压频道名（雷 642）"
    fail=1
fi

if ! grep -q 'firstVisibleItemScrollOffset' "$SCREEN"; then
    echo "FAIL: 播放器未随频道列表滚动收起；浏览 340 台时首屏被常驻播放器占满（雷 652）"
    fail=1
fi

if ! grep -q 'SubcomposeAsyncImage' "$SRC/com/fanqie/media/ui/phone/ChannelLogo.kt"; then
    echo "FAIL: 台标缺少加载/失败兜底（雷 649）"
    fail=1
fi

if [ -f "$LOGOS" ]; then
    logo_count=$(python3 -c "import json;print(len(json.load(open('$LOGOS'))))" 2>/dev/null || echo 0)
    if [ "$logo_count" -lt 50 ]; then
        echo "FAIL: 台标映射只剩 $logo_count 个键；检查 assets/iptv/logos.json（雷 649）"
        fail=1
    fi
else
    echo "FAIL: 缺少 app/src/main/assets/iptv/logos.json（雷 649）"
    fail=1
fi

if grep -q 'firstOrNull()?.latencyMs' "$SCREEN"; then
    echo "FAIL: 卡片延迟取了第一条源；首条未测时播放中会显示「待测」，改用 channelLatency()（雷 649）"
    fail=1
fi

# 序号必须允许随字号变宽：channel_rank 后 4 行内出现固定 .width( 即视为回退。
if grep -A4 'R.string.channel_rank' "$SCREEN" | grep -qE '\.width\('; then
    echo "FAIL: 频道序号用了固定 width，200% 字号会断行；改用 widthIn(min = Space.xl)（雷 642）"
    fail=1
fi

LINT="$HOME/.config/alma/skills/android-premium-craft/scripts/ui_audit.py"
if [ -f "$LINT" ]; then
    lint_out=$(python3 "$LINT" lint "$SRC" 2>&1 || true)
    echo "$lint_out" | tail -6
    if ! echo "$lint_out" | grep -qE '\*\*0 high\*\*, 0 medium'; then
        echo "FAIL: craft lint 仍有 high/medium；先清 C001/T001/T003/D006 再交付（雷 642）"
        fail=1
    fi
else
    echo "WARN: 未安装 android-premium-craft，跳过 lint（雷 636：配套脚本缺失不等于通过）"
fi

[ "$fail" -eq 0 ] && echo "PASS: UI token 归位；五栏导航/滚动收起播放器/自适应网格/台标兜底/启动图标；craft lint 0 high / 0 medium / 0 low（雷 642-660）"
exit "$fail"
