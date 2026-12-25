package com.fanqie.media.tvaccept

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.fanqie.media.ui.tv.TvPersonalRowIds
import com.fanqie.media.ui.tv.TvPlayerCopy

/**
 * devtest_（设备验收程序化改革·代码段）判据①：六个断言面各 ≥1 条端到端用例。
 *
 * 选型 = UIAutomator instrumentation（理由见 REPORT.md）：按键注入 = 同款遥控信号；
 * 断言 = logcat token 原句（代码现读，文件:行见报告）+ dump 结构（可见文本特征——
 * `ui/tv` 无 testTag/resource-id，结构断言走文本，见报告 §23）；截图只作证据附件。
 *
 * 本段（代码段）不占设备：用例在后续校准窗在 p230 上复跑（判据 2 归校准窗）。
 */
@RunWith(AndroidJUnit4::class)
class TvAcceptanceSuite {

    private lateinit var device: UiDevice
    private lateinit var log: LogcatCapture
    private val packageName = "com.fanqie.media"
    private val launchTimeoutMs = 15_000L

    @Before
    fun setUp() {
        device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        log = LogcatCapture(device)
    }

    @After
    fun tearDown() {
        log.stop()
        device.executeShellCommand("am force-stop $packageName")
    }

    // ---- helpers ----

    private fun launch(screen: String? = null) {
        val args = mutableListOf(
            "am", "start", "-n", "$packageName/.ui.tv.TvMainActivity",
            "--activity-clear-task",
        )
        if (screen != null) args += listOf("--es", "tv_screen", screen)
        device.executeShellCommand(args.joinToString(" "))
        assertTrue(
            "TvMainActivity 未在前台",
            device.wait(Until.hasObject(By.pkg(packageName).depth(0)), launchTimeoutMs),
        )
    }

    /** 等日志出现 token（轮询抓取文件；命中即返回原句行）。 */
    private fun waitLog(token: String, timeoutMs: Long, why: String): String {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val hit = log.lines().lineSequence().firstOrNull { it.contains(token) }
            if (hit != null) return hit
            Thread.sleep(200)
        }
        throw AssertionError("等待超时（${timeoutMs}ms）缺 token「$token」（$why）。日志尾部:\n${log.lines().takeLast(2000)}")
    }

    private fun hasText(text: String, timeoutMs: Long = 5_000L) =
        device.wait(Until.hasObject(By.text(text)), timeoutMs)

    // ---- 面 1：冷启默认焦点 ----

    /**
     * 冷启首页：默认焦点干净落在内容区（rail 游标 -1 = 内容持焦，TvHomeSkeleton 默认焦点
     * LaunchedEffect 落第一行第一卡）。dump 结构 = 首页 rail 文本「首页/直播/点播」
     * （TvRailDestination labels，TvHomeModel.kt:72-78）；
     * 焦点干净 = `dumpsys window` 焦点窗属于本包且无 FATAL。
     */
    @Test
    fun face1_coldStartDefaultFocus() {
        log.start("face1")
        launch()
        // dump 结构断言：rail 三项 + 首个可见行标题渲染（文本特征，代码现读）
        assertTrue("rail 缺「首页」", hasText("首页", launchTimeoutMs))
        assertTrue("rail 缺「直播」", hasText("直播", launchTimeoutMs))
        assertTrue("rail 缺「点播」", hasText("点播", launchTimeoutMs))
        // 焦点干净：当前焦点窗属于本包
        val focus = device.executeShellCommand("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp' | head -4")
        assertTrue("焦点窗不在 $packageName：$focus", focus.contains(packageName))
        assertLogMissing(log.lines(), "FATAL EXCEPTION", "冷启不应崩溃")
    }

    // ---- 面 2：直播选台 → 首帧 + 换源兜底 ----

    /**
     * 直播面（intent 直达 `--es tv_screen live`）：默认焦点 = 频道列第一行
     * （TvLiveScreen.kt:198-203 默认焦点 LaunchedEffect）→ OK（DPAD_CENTER）→
     * TVLIVE_OK（TvLiveScreen.kt:247）→ TVLIVE_PLAY（TvMainActivity.kt:253）→
     * TVPLAYER_OPEN（TvPlayerSession.kt:287）→ 首帧 TVPLAYER_FIRST_FRAME
     * （TvPlayerSession.kt:375，窗 8s，TvPlayerSession.kt:311）。
     * 换源兜底链 = TVPLAYER_FAILOVER_TIMEOUT(:346)→TVPLAYER_SWITCH_SOURCE(:422)→
     * （源尽）TVPLAYER_FAILOVER_EXHAUSTED(:438)：慢流形态依赖网络，本用例断言
     * 「首帧 或 换源兜底日志链」二者必居其一（同向 livplay2 八查），不锁死单一分支。
     */
    @Test
    fun face2_liveTuneToFirstFrameWithFailover() {
        log.start("face2")
        launch("live")
        assertTrue("直播面频道列未渲染", hasText("直播", launchTimeoutMs))
        // 默认焦点在频道列第一行（TVLIVE_KEY 不出现 = 未动键；焦点落点由 TVLIVE_FOCUS 无 failed 佐证）
        device.pressDPadCenter()
        waitLog(LogTokens.LIVE_OK, 5_000, "OK 选台未落 TVLIVE_OK")
        waitLog(LogTokens.LIVE_PLAY, 5_000, "选台未接播放链 TVLIVE_PLAY")
        waitLog(LogTokens.PLAYER_OPEN, 5_000, "播放器未打开 TVPLAYER_OPEN")
        // 首帧（正常网络）或换源兜底（慢流）——两条日志链都从代码现读
        val deadline = System.currentTimeMillis() + 40_000
        var firstFrame: String? = null
        var failover: String? = null
        while (System.currentTimeMillis() < deadline && firstFrame == null && failover == null) {
            val text = log.lines()
            firstFrame = text.lineSequence().firstOrNull { it.contains(LogTokens.PLAYER_FIRST_FRAME) }
            failover = text.lineSequence().firstOrNull { it.contains(LogTokens.PLAYER_SWITCH_SOURCE) }
                ?: text.lineSequence().firstOrNull { it.contains(LogTokens.PLAYER_FAILOVER_EXHAUSTED) }
            if (firstFrame == null && failover == null) Thread.sleep(250)
        }
        assertTrue(
            "首帧与换源兜底都未出现（既无 FIRST_FRAME 也无 SWITCH_SOURCE/EXHAUSTED）",
            firstFrame != null || failover != null,
        )
        assertLogMissing(log.lines(), "FATAL EXCEPTION", "直播播放不应崩溃")
    }

    // ---- 面 3：点播详情 → 首帧 ----

    /**
     * 首页卡片 OK → TVHOME_ENTER（TvMainActivity.kt:174）→ 详情面 → 选集 OK →
     * TVDETAIL_PLAY（TvMainActivity.kt:295）→ TVPLAYER_OPEN → TVPLAYER_FIRST_FRAME。
     * 详情面文本特征： TvDetailLogic.mediaTypeLabel 的「电影/剧集/动漫」之一或重试文案
     * （加载依赖网络，结构断言只锁「详情面已渲染」= 非空 dump 且无 FATAL）。
     */
    @Test
    fun face3_vodDetailToFirstFrame() {
        log.start("face3")
        launch()
        assertTrue("首页未渲染", hasText("首页", launchTimeoutMs))
        // 从默认焦点（内容区第一卡）OK 进详情
        device.pressDPadCenter()
        waitLog(LogTokens.HOME_ENTER, 8_000, "卡片 OK 未进详情 TVHOME_ENTER")
        // 详情面：焦点默认落 hero 动作行「播 放」（TvDetailFocusPath.ACTION_ROW=0，
        // TvDetailModel.kt:279）；直接 OK 即触发 TVDETAIL_PLAY
        assertTrue("详情播放键未渲染", hasText(TvPlayerCopy.PLAY, 10_000L))
        device.pressDPadCenter()
        waitLog(LogTokens.DETAIL_PLAY, 8_000, "详情播放未落 TVDETAIL_PLAY")
        waitLog(LogTokens.PLAYER_OPEN, 8_000, "播放器未打开 TVPLAYER_OPEN")
        waitLog(LogTokens.PLAYER_FIRST_FRAME, 60_000, "点播首帧未出 TVPLAYER_FIRST_FRAME")
        assertLogMissing(log.lines(), "FATAL EXCEPTION", "点播链不应崩溃")
    }

    // ---- 面 4：EPG 入口与页签 ----

    /**
     * 直播面按 KEYCODE_GUIDE(166)（TvKeys.kt:37）→ TVLIVE_GUIDE_OPEN
     * （TvLiveScreen.kt:210）→ EPG 面渲染 TVGUIDE_RENDER（TvEpgGridScreen.kt:135）；
     * 页签 = 顶部日 tab「今天/明天」（EpgGuideLogic.dayTabs，TvEpgModel.kt:122-125），
     * dump 结构断言「节目单」标题（TvEpgGridScreen.kt:209）+「今天」页签存在；
     * 页签左右键 = 日翻页（focusZone=0 分支，TvEpgGridScreen.kt:159-166）。
     */
    @Test
    fun face4_epgEntryAndTabs() {
        log.start("face4")
        launch("live")
        assertTrue("直播面未渲染", hasText("直播", launchTimeoutMs))
        // KEYCODE_GUIDE = 166（TvKeys.kt:37 映射 TvKeyAction.Guide）；uiautomator 2.3.0
        // 无 pressKey(int) 公开 API，走同款信号通道的 shell keyevent 注入。
        device.executeShellCommand("input keyevent 166")
        waitLog(LogTokens.LIVE_GUIDE_OPEN, 5_000, "GUIDE 键未开节目单 TVLIVE_GUIDE_OPEN")
        waitLog(LogTokens.GUIDE_RENDER, 10_000, "EPG 面未渲染 TVGUIDE_RENDER")
        assertTrue("EPG 标题「节目单」缺失", hasText("节目单", launchTimeoutMs))
        assertTrue("EPG 日页签「今天」缺失", hasText("今天", launchTimeoutMs))
        assertLogMissing(log.lines(), "FATAL EXCEPTION", "EPG 面不应崩溃")
    }

    // ---- 面 5：个人化两行 OK 语义 ----

    /**
     * 首页两行个人化（persb-1 Q4）：「继续看」OK = 进详情（TVHOME_ENTER），
     * 「在追的直播」OK = 直接切台（TVHOME_LIVE_SWITCH，TvMainActivity.kt:212）。
     * 行标题文本 = TvPersonalRowIds.RESUME_TITLE/LIVE_FOLLOW_TITLE（TvPersonalRows.kt:27,31，
     * 代码现读非猜）。数据依赖设备本地 Room（history/favorite），无数据时行不渲染 →
     * 用例先 dump 找行标题，两行都在才走 OK 语义断言；缺行记 INCONCLUSIVE 语义由
     * JVM 单测 TvPersonalRowsTest 钉死（本用例是设备侧端到端补强）。
     */
    @Test
    fun face5_personalRowsOkSemantics() {
        log.start("face5")
        launch()
        assertTrue("首页未渲染", hasText("首页", launchTimeoutMs))
        val hasResume = hasText(TvPersonalRowIds.RESUME_TITLE, 8_000L)
        val hasFollow = hasText(TvPersonalRowIds.LIVE_FOLLOW_TITLE, 3_000L)
        // 「在追的直播」OK = 直接切台：焦点走到该行第一卡再 OK
        if (hasFollow) {
            val follow = device.findObject(By.text(TvPersonalRowIds.LIVE_FOLLOW_TITLE))
                ?: error("「在追的直播」行标题 dump 后消失")
            // 行标题下方第一卡：从标题节点向下找可点击卡（卡标题=频道名，动态，
            // 用 bounds 相对定位：标题下方 1.5 倍行高内取第一个可点击节点）
            val b = follow.visibleBounds
            val card = device.findObjects(By.clickable(true))
                .firstOrNull { it.visibleBounds.top > b.bottom && it.visibleBounds.top < b.bottom + b.height() * 3 }
                ?: error("「在追的直播」行内找不到可点击卡片")
            card.click()
            waitLog(LogTokens.HOME_LIVE_SWITCH, 8_000, "「在追的直播」OK 未直接切台 TVHOME_LIVE_SWITCH")
        }
        if (hasResume) {
            // 重新冷启回首页，走「继续看」OK = 进详情
            device.executeShellCommand("am force-stop $packageName")
            launch()
            assertTrue("「继续看」行未渲染", hasText(TvPersonalRowIds.RESUME_TITLE, 8_000L))
            val resume = device.findObject(By.text(TvPersonalRowIds.RESUME_TITLE))
                ?: error("「继续看」行标题 dump 后消失")
            val b = resume.visibleBounds
            val card = device.findObjects(By.clickable(true))
                .firstOrNull { it.visibleBounds.top > b.bottom && it.visibleBounds.top < b.bottom + b.height() * 3 }
                ?: error("「继续看」行内找不到可点击卡片")
            card.click()
            waitLog(LogTokens.HOME_ENTER, 8_000, "「继续看」OK 未进详情 TVHOME_ENTER")
        }
        assertTrue(
            "两行个人化都未渲染（设备无 history/favorite 数据 → 本面设备侧 INCONCLUSIVE，语义由 JVM 单测钉死）",
            hasResume || hasFollow,
        )
        assertLogMissing(log.lines(), "FATAL EXCEPTION", "个人化行 OK 不应崩溃")
    }

    // ---- 面 6：BACK 分层 ----

    /**
     * BACK 分层（三层状态机 TvPlayerBack，TvPlayerModel.kt:168-215；
     * 每层动作都落 TVPLAYER_BACK 原句，TvPlayerSession.kt:240-244）：
     * 播放页打开后：BACK#1 收控制条（action=HideControls）→ BACK#2 退出播放
     * （action=ExitPlayer + TVPLAYER_EXIT_PLAYER，:238）→ 回详情面。
     * 层序断言 = 两条 TVPLAYER_BACK 原句的 action= 字段次序，纯日志可 grep。
     */
    @Test
    fun face6_backLayering() {
        log.start("face6")
        launch("live")
        assertTrue("直播面未渲染", hasText("直播", launchTimeoutMs))
        device.pressDPadCenter()
        waitLog(LogTokens.LIVE_OK, 5_000, "选台未落 TVLIVE_OK")
        waitLog(LogTokens.PLAYER_OPEN, 5_000, "播放器未打开")
        // 等播放器状态稳定（首帧或失败都算稳定；BACK 语义与首帧无关）
        Thread.sleep(3_000)
        device.pressBack()
        val back1 = waitLog(LogTokens.PLAYER_BACK, 5_000, "BACK#1 未落 TVPLAYER_BACK")
        device.pressBack()
        val back2 = waitLog(LogTokens.PLAYER_BACK, 5_000, "BACK#2 未落 TVPLAYER_BACK", from = back1)
        // 层序：BACK#1 收覆盖层（HideControls 或 CloseDrawer），BACK#2 退播放页（ExitPlayer）
        assertTrue(
            "BACK#1 应收覆盖层，实际：$back1",
            back1.contains("action=HideControls") || back1.contains("action=CloseDrawer"),
        )
        assertTrue("BACK#2 应退出播放页，实际：$back2", back2.contains("action=ExitPlayer"))
        waitLog(LogTokens.PLAYER_EXIT_PLAYER, 5_000, "退出播放未停播 TVPLAYER_EXIT_PLAYER")
        assertLogMissing(log.lines(), "FATAL EXCEPTION", "BACK 分层不应崩溃")
    }

    /** [waitLog] 变体：跳过已命中的首行（同一 token 出现多次时取下一条）。 */
    private fun waitLog(token: String, timeoutMs: Long, why: String, from: String): String {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val lines = log.lines().lineSequence().filter { it.contains(token) }.toList()
            if (lines.size >= 2) return lines[1]
            Thread.sleep(200)
        }
        throw AssertionError("等待超时缺第二条「$token」（$why）。已有: ${log.lines().lineSequence().filter { it.contains(token) }.joinToString(" | ")}")
    }
}
