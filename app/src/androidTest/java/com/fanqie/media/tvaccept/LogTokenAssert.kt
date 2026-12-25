package com.fanqie.media.tvaccept

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.io.File

/**
 * devtest_（设备验收程序化改革·代码段）：断言基建。
 *
 * 断言 = logcat token 原句（从代码现读，禁猜）+ dump 结构；截图只作证据附件不算断言。
 * token 全部来自 `ui/tv` 现读（文件:行见 REPORT.md 对照表），TAG 统一 `FanqieTv`。
 */
object LogTokens {
    // TvPlayerSession.kt（现读）
    const val TAG = "FanqieTv"
    const val PLAYER_OPEN = "TVPLAYER_OPEN"
    const val PLAYER_FIRST_FRAME = "TVPLAYER_FIRST_FRAME"
    const val PLAYER_FAILOVER_TIMEOUT = "TVPLAYER_FAILOVER_TIMEOUT"
    const val PLAYER_SWITCH_SOURCE = "TVPLAYER_SWITCH_SOURCE"
    const val PLAYER_FAILOVER_EXHAUSTED = "TVPLAYER_FAILOVER_EXHAUSTED"
    const val PLAYER_BACK = "TVPLAYER_BACK"
    const val PLAYER_EXIT_PLAYER = "TVPLAYER_EXIT_PLAYER"
    const val PLAYER_NO_SOURCE = "TVPLAYER_NO_SOURCE"

    // TvMainActivity.kt（现读）
    const val HOME_ENTER = "TVHOME_ENTER"
    const val HOME_LIVE_SWITCH = "TVHOME_LIVE_SWITCH"
    const val LIVE_PLAY = "TVLIVE_PLAY"
    const val DETAIL_PLAY = "TVDETAIL_PLAY"

    // TvLiveScreen.kt（现读）
    const val LIVE_OK = "TVLIVE_OK"
    const val LIVE_GUIDE_OPEN = "TVLIVE_GUIDE_OPEN"
    const val LIVE_BACK = "TVLIVE_BACK"
    const val LIVE_KEY = "TVLIVE_KEY"

    // TvEpgGridScreen.kt（现读）
    const val GUIDE_RENDER = "TVGUIDE_RENDER"
    const val GUIDE_PAGE = "TVGUIDE_PAGE"
    const val GUIDE_BACK = "TVGUIDE_BACK"
}

/**
 * logcat 抓取器：用例开始前 [start]（清缓冲 + 后台 `logcat` 落文件），
 * 用例结束时 [lines] 读回。断言只做字符串包含，可 grep、可复跑。
 */
class LogcatCapture(private val device: UiDevice) {

    private var file: File? = null
    private var process: Process? = null

    fun start(tag: String) {
        stop()
        device.executeShellCommand("logcat -c")
        val out = File(
            InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "logcat_$tag.txt",
        )
        if (out.exists() && !out.delete()) {
            throw AssertionError("临时日志文件删除失败: $out")
        }
        val p = ProcessBuilder("logcat", "-v", "brief", "-s", LogTokens.TAG)
            .redirectErrorStream(true)
            .start()
        process = p
        Thread {
            p.inputStream.use { input ->
                out.outputStream().buffered().use { os -> input.copyTo(os) }
            }
        }.apply { isDaemon = true; start() }
        file = out
    }

    fun lines(): String = file?.readText().orEmpty()

    fun stop() {
        process?.destroy()
        process = null
    }
}

/** 断言：日志里出现包含 [token] 的原句（返回首条命中行，供报告贴原句）。 */
fun assertLogContains(log: String, token: String, why: String): String {
    val hit = log.lineSequence().firstOrNull { it.contains(token) }
        ?: throw AssertionError("日志缺 token「$token」（$why）。日志尾部:\n${log.takeLast(2000)}")
    return hit
}

/** 断言：日志里不出现 [token]（负向断言，如「不该出现 FATAL」）。 */
fun assertLogMissing(log: String, token: String, why: String) {
    val hit = log.lineSequence().firstOrNull { it.contains(token) }
    if (hit != null) throw AssertionError("日志不应出现「$token」（$why）：$hit")
}
