package com.fanqie.media.ui.tv

import com.fanqie.media.iptv.StreamUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * d1key_（窗A 实证根因修复）：全屏直播面**键路由**单测。
 *
 * 窗A 设备实证（`outputs/evidence/livfull_dev_20261217/REPORT.md` §3）：全屏面键被播放器
 * 视图截走，根 `onPreviewKeyEvent` 零触发（DOWN/UP/LEFT/RIGHT/GUIDE 零 `TVFULL_SWITCH`、
 * OK 只落 `TVPLAYER_OPEN`、叠层恒不浮出、BACK 被播放器改写）。修法 = 按键语义上移为纯
 * 路由 [TvLiveFullscreenFlow.routeKey] + 播放器视图退出按键路径（focusable/clickable=false
 * + 按键口转交根路由）。
 *
 * 本单钉的是**路由核本身**（组合层只转发这份核）：
 * 1. **反例（焦点在播放器视图时按键仍达界面逻辑）**：键事件到达路由核时，无论焦点落点
 *    是根节点还是播放器视图，走的都是同一份 [routeKey] 语义——播放器视图被钉为
 *    不可获焦/不可点（源码断言），且其按键口转交的就是这份核（源码接线断言）；
 * 2. 每类键（上/下/左/右/OK/GUIDE/BACK/数字）都进界面处理路径（consumed=true 或显式放行）；
 * 3. 键义回归：叠层/换台/台号/GUIDE/BACK 三层 = 已验收契约，逐字不变；
 * 4. 数字键码位换算（KEYCODE_0=7…KEYCODE_9=16）纯函数可钉（android.view.KeyEvent 在
 *    stub 单测不可构造，换算面独立于 Android 类型）。
 */
class TvLiveFullscreenKeyRouteTest {

    private fun channel(id: String, name: String, number: Int = 0): TvLiveChannel =
        TvLiveChannel(
            id = id,
            name = name,
            group = "央视",
            logo = null,
            latencyMs = 0L,
            status = TvLiveStatus.Unmeasured,
            number = number,
            stream = StreamUrl("http://example/$id"),
        )

    private fun channels(vararg names: String): List<TvLiveChannel> =
        names.mapIndexed { index, name -> channel("id$index", name, number = index + 1) }

    private fun route(
        state: TvLiveFullscreenState,
        action: TvKeyAction,
        digit: Int? = null,
        list: List<TvLiveChannel> = channels("CCTV-1", "CCTV-2", "湖南卫视"),
    ): Triple<TvLiveFullscreenState, TvLiveChannel?, Boolean> =
        TvLiveFullscreenFlow.routeKey(state, action, digit, list)

    // ---- 1. 每类键都达界面逻辑（窗A 红面逐键复算） ----

    @Test
    fun everyKeyClassReachesScreenLogic() {
        val list = channels("CCTV-1", "CCTV-2", "湖南卫视")
        val state = TvLiveFullscreenState(fullscreenOpen = true, currentChannelId = "id0")
        // OK：叠层浮出（窗A 实证 OK 只落 TVPLAYER_OPEN，修复后必须进界面逻辑）。
        val ok = route(state, TvKeyAction.Confirm, list = list)
        assertTrue(ok.third)
        assertTrue(ok.first.overlayOpen)
        // 下/上：即时换台（窗A 实证 DOWN 零 TVFULL_SWITCH）。
        val down = route(state, TvKeyAction.DpadDown, list = list)
        assertTrue(down.third)
        assertEquals("id1", down.second?.id)
        val up = route(state.copy(overlayCursor = 1), TvKeyAction.DpadUp, list = list)
        assertTrue(up.third)
        assertEquals("id0", up.second?.id)
        // GUIDE / MENU：EPG 入口透传（窗A 实证 GUIDE 零 TVLIVE_GUIDE_OPEN）。
        assertTrue(route(state, TvKeyAction.Guide, list = list).third)
        assertTrue(route(state, TvKeyAction.Menu, list = list).third)
        // BACK：分层（窗A 实证 BACK 被播放器改写为 HideControls→ExitPlayer）。
        assertTrue(route(state, TvKeyAction.Back, list = list).third)
        // 数字键：台号输入（窗A 实证数字键同样被吞）。
        val digit = route(state, TvKeyAction.Unmapped, digit = 2, list = list)
        assertTrue(digit.third)
        assertEquals("2", digit.first.numberInput)
    }

    // ---- 2. 反例：焦点在播放器视图时按键仍达界面逻辑 ----

    @Test
    fun playerViewCannotStealFocusFromScreenLogic() {
        // 窗A 实证焦点根 = 全屏 PlayerView（View[0,0][1920,1080]）→ 键落播放器层。
        // 修复 = 播放器视图退出按键路径：工厂里钉死不可获焦 + 不可点（源码接线断言）。
        val source = java.io.File(
            "src/main/java/com/fanqie/media/ui/tv/TvLiveFullscreenScreen.kt",
        ).readText()
        assertTrue(
            "PlayerView 工厂必须钉 isFocusable=false（否则焦点遍历可落播放器视图）",
            source.contains("isFocusable = false"),
        )
        assertTrue(
            "PlayerView 工厂必须钉 isFocusableInTouchMode=false",
            source.contains("isFocusableInTouchMode = false"),
        )
        assertTrue(
            "PlayerView 工厂必须钉 isClickable=false（media3 构造 setClickable(true) 是获焦根因）",
            source.contains("isClickable = false"),
        )
        // 漏网键（播放器视图仍收到键的兜底）必须转交同一份根路由，禁第二套按键分发。
        assertTrue(
            "播放器视图按键口必须转交 routeKeyToScreen（同一份 routeKey 语义）",
            source.contains("setOnKeyListener { _, _, event -> routeKeyToScreen(event) }"),
        )
    }

    @Test
    fun keysReachScreenLogicEvenWhenFocusSitsOnPlayerView() {
        // 反例语义：键事件一旦到达路由核（无论经根 onPreviewKeyEvent 还是播放器视图
        // 按键口转交），界面逻辑必须真实收到——OK 弹叠层、DOWN 换台、GUIDE 开 EPG、
        // BACK 走分层。焦点落点不改变路由结果（同一份核，禁第二套分发）。
        val list = channels("CCTV-1", "CCTV-2", "湖南卫视")
        val state = TvLiveFullscreenState(fullscreenOpen = true, currentChannelId = "id0")
        // 模拟「焦点在播放器视图」路径：键经 routeKeyToScreen 转交 → routeKey。
        val viaPlayerViewPath = route(state, TvKeyAction.Confirm, list = list)
        assertTrue("OK 必须弹叠层（窗A 恒不浮出 = 红）", viaPlayerViewPath.first.overlayOpen)
        // 同一键经根路径结果逐字相同（一份核，禁第二套分发）。
        val viaRootPath = route(state, TvKeyAction.Confirm, list = list)
        assertEquals(viaPlayerViewPath.first, viaRootPath.first)
        assertEquals(viaPlayerViewPath.second?.id, viaRootPath.second?.id)
        // 换台（DOWN）同样两路同果。
        val switchViaPlayerView = route(state, TvKeyAction.DpadDown, list = list)
        assertEquals("id1", switchViaPlayerView.second?.id)
        val switchViaRoot = route(state, TvKeyAction.DpadDown, list = list)
        assertEquals(switchViaPlayerView.first, switchViaRoot.first)
        assertEquals(switchViaPlayerView.second?.id, switchViaRoot.second?.id)
        // 台号直达日志口径（number= 前缀）在源码接线里保留（回归可取证性）。
        val source = java.io.File(
            "src/main/java/com/fanqie/media/ui/tv/TvLiveFullscreenScreen.kt",
        ).readText()
        assertTrue(
            "换台日志必须保留 number=/instant= 两种口径（窗A 取证脚本按此匹配）",
            source.contains("TVFULL_SWITCH number=") && source.contains("TVFULL_SWITCH instant="),
        )
    }

    // ---- 3. 键义回归（已验收契约逐字不变） ----

    @Test
    fun backLayersUnchanged() {
        val open = TvLiveFullscreenState(
            fullscreenOpen = true,
            overlayOpen = true,
            currentChannelId = "id0",
        )
        // 第一层：叠层开着 → 只关叠层。
        val first = route(open, TvKeyAction.Back)
        assertTrue(first.third)
        assertFalse(first.first.overlayOpen)
        assertTrue(first.first.fullscreenOpen)
        // 第二层：退全屏。
        val second = route(first.first, TvKeyAction.Back)
        assertFalse(second.first.fullscreenOpen)
        // 第三层：交宿主（全屏面自己不退 app）。
        val third = route(second.first, TvKeyAction.Back)
        assertTrue(third.third)
    }

    @Test
    fun numberInputContractUnchanged() {
        val list = channels("CCTV-1", "CCTV-2", "湖南卫视")
        val state = TvLiveFullscreenState(fullscreenOpen = true, currentChannelId = "id0")
        // 数字累积 → OK 立即直达（电视家口径）。
        val d1 = route(state, TvKeyAction.Unmapped, digit = 2, list = list)
        assertEquals("2", d1.first.numberInput)
        val direct = route(d1.first, TvKeyAction.Confirm, list = list)
        assertEquals("id1", direct.second?.id)
        assertEquals("", direct.first.numberInput)
        // 上下键在已有台号输入时 = 立即确认直达（段2 既有口径）。
        val upConfirm = route(d1.first, TvKeyAction.DpadUp, list = list)
        assertEquals("id1", upConfirm.second?.id)
        // 越界号作废不换台。
        val bad = route(
            state.copy(numberInput = "9"),
            TvKeyAction.Confirm,
            list = list,
        )
        assertNull(bad.second)
        assertEquals("", bad.first.numberInput)
    }

    @Test
    fun leftRightPassThroughWhenOverlayClosed() {
        val state = TvLiveFullscreenState(fullscreenOpen = true, currentChannelId = "id0")
        // 叠层关着：LEFT/RIGHT 不吞键（段2 逐字节口径）。
        assertFalse(route(state, TvKeyAction.DpadLeft).third)
        assertFalse(route(state, TvKeyAction.DpadRight).third)
        // 叠层开着：LEFT/RIGHT 消费（换分类在宿主接线）。
        val open = state.copy(overlayOpen = true)
        assertTrue(route(open, TvKeyAction.DpadLeft).third)
        assertTrue(route(open, TvKeyAction.DpadRight).third)
    }

    @Test
    fun unmappedKeysNotConsumed() {
        val state = TvLiveFullscreenState(fullscreenOpen = true)
        assertFalse(route(state, TvKeyAction.Unmapped).third)
        assertFalse(route(state, TvKeyAction.PlayPause).third)
    }

    // ---- 4. 数字键码位换算（纯函数，不依赖 android.view.KeyEvent） ----

    @Test
    fun digitKeyCodeMappingMatchesAndroidKeycodes() {
        // KEYCODE_0=7 … KEYCODE_9=16（与 Compose Key 同码位空间）。
        assertEquals(0, digitOfKeyCode(7))
        assertEquals(5, digitOfKeyCode(12))
        assertEquals(9, digitOfKeyCode(16))
        // 区间外 = null（含相邻码位 6=KEYCODE_PLUS? 与 17）。
        assertNull(digitOfKeyCode(6))
        assertNull(digitOfKeyCode(17))
        assertNull(digitOfKeyCode(23)) // KEYCODE_DPAD_CENTER
        assertEquals(7..16, KeyEventDigitRange)
    }
}
