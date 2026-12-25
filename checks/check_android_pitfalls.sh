#!/bin/bash
# 番茄 IPTV 项目坑机检（三层的 checks 层）：
#   雷 592：API 34 的 execSQL("PRAGMA ...") 会抛 SQLiteException，必须走 query()
#   雷 593：ExoPlayer 的 isPlaying()/positionMs() 只能在主线程上下文读
#   雷 692：withTimeoutOrNull 取消不了阻塞的 OkHttp execute()，点播目录必须走可取消的异步请求
# 用法: bash checks/check_android_pitfalls.sh [repo_root]
# 退出码: 0=PASS / 1=FAIL / 2=用法错
set -u

ROOT="${1:-$(cd "$(dirname "$0")/.." && pwd)}"
[ -d "$ROOT/app/src/main" ] || { echo "FAIL: 找不到 $ROOT/app/src/main"; exit 2; }

fail=0

pragma_hits=$(grep -rnE 'execSQL\([[:space:]]*"PRAGMA' "$ROOT/app/src/main" || true)
if [ -n "$pragma_hits" ]; then
    echo "FAIL: PRAGMA 不得走 execSQL，改用 db.query(\"PRAGMA ...\").use { it.moveToFirst() }（雷 592）"
    echo "$pragma_hits"
    fail=1
fi

thread_hits=$(grep -rn -e 'player\.isPlaying()' -e 'player\.positionMs()' "$ROOT/app/src/main" \
    | grep -v 'withContext(Dispatchers\.Main)' || true)
if [ -n "$thread_hits" ]; then
    echo "FAIL: player 状态读取必须包在 withContext(Dispatchers.Main) 内（雷 593）"
    echo "$thread_hits"
    fail=1
fi

# 雷 593 补口：同步调用方走 FanqiePlayer.isPlayingOnMain()，那个入口必须真的在
# 自证主线程——只把方法改个名字不算修坑。
if grep -rq 'isPlayingOnMain()' "$ROOT/app/src/main"; then
    wrapper="$ROOT/app/src/main/java/com/fanqie/media/player/FanqiePlayer.kt"
    if ! grep -q 'Looper.myLooper() == Looper.getMainLooper()' "$wrapper" 2>/dev/null; then
        echo "FAIL: isPlayingOnMain() 没有主线程断言（Looper.myLooper 比对），等于空壳（雷 593）"
        fail=1
    fi
fi

# 雷 692：目录请求一旦用阻塞 execute()，withTimeoutOrNull 只能等 callTimeout 跑完。
catalog="$ROOT/app/src/main/java/com/fanqie/media/vod/VodCatalogRepository.kt"
if [ -f "$catalog" ]; then
    if grep -q '\.execute()' "$catalog"; then
        echo "FAIL: VodCatalogRepository 不得用阻塞 execute()，改 enqueue + suspendCancellableCoroutine + call.cancel()（雷 692）"
        fail=1
    fi
    if ! grep -q 'suspendCancellableCoroutine' "$catalog" || ! grep -q 'invokeOnCancellation' "$catalog"; then
        echo "FAIL: VodCatalogRepository 的网络请求必须支持协程取消（雷 692）"
        fail=1
    fi
fi

# 雷696：详情页整页（含滚动列表）必须自己吃状态栏 inset，否则滚动后正文钻到时钟下面。
detail="$ROOT/app/src/main/java/com/fanqie/media/ui/phone/VodDetailScreen.kt"
if [ -f "$detail" ] && ! grep -q 'statusBarsPadding' "$detail"; then
    echo "FAIL: 详情页根容器必须 statusBarsPadding（雷 696）"
    fail=1
fi

# Fix2 STALL 注入：只允许 debug 变体，且不得写入生产 assets 清单。
stall="$ROOT/app/src/main/java/com/fanqie/media/iptv/StallTestInjection.kt"
if [ -f "$stall" ]; then
    if ! grep -q 'BuildConfig.DEBUG' "$stall"; then
        echo "FAIL: StallTestInjection 必须以 BuildConfig.DEBUG 为唯一开关"
        fail=1
    fi
    if ! grep -q 'BuildConfig.DEBUG' "$ROOT/app/src/main/java/com/fanqie/media/ui/phone/MainActivity.kt"; then
        echo "FAIL: MainActivity 读取 stall_test_urls 必须包在 BuildConfig.DEBUG 内"
        fail=1
    fi
    asset_hits=$(grep -RniE 'stall[-_]test|stall_test_urls' "$ROOT/app/src/main/assets" || true)
    if [ -n "$asset_hits" ]; then
        echo "FAIL: STALL 测试频道不得写入生产 assets 清单"
        echo "$asset_hits"
        fail=1
    fi
fi

# 雷697：起播没到首帧的失败尝试不得 flush 点位（position=0 会覆盖上次的有效进度）。
play="$ROOT/app/src/main/java/com/fanqie/media/vod/VodPlayCoordinator.kt"
if [ -f "$play" ]; then
    if ! grep -q 'firstFrameReached' "$play" || ! grep -q 'HISTORY_SKIP' "$play"; then
        echo "FAIL: 首帧未到达的尝试不得写 history 点位（雷 697）"
        fail=1
    fi
fi

[ "$fail" -eq 0 ] && echo "PASS: 无 execSQL(PRAGMA)；player 状态读取均在主线程上下文；点播目录请求可取消；详情页吃状态栏 inset；失败尝试不写点位；STALL 注入仅 debug（雷 592/593/692/696/697 + fix2）"
exit "$fail"
