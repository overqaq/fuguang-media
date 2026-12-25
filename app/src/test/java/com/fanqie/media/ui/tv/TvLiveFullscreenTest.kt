package com.fanqie.media.ui.tv

import com.fanqie.media.iptv.StreamUrl
import com.fanqie.media.vod.LiveMemoryStation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * livfull_ 段2（四格 `945a2f47…` 目标①②）：全屏直播面 + 电视家式叠层的**可测内核**单测。
 *
 * 覆盖四组语义（派工单「单测覆盖」清单逐条对应）：
 * 1. **叠层焦点**：OK 浮出叠层、当前台高亮位（含当前台不在清单的钳制）；
 * 2. **换台语义**：上下键即时换台、一步生效（禁确认层 = 转移产物直接带出新台）、到边钳制；
 * 3. **BACK 分层**：叠层开着先关叠层 → 全屏面开着退全屏 → 不一步退 app；
 * 4. **数字键输入**：台号累积/超长重开/超时清除口径、批B 号列（1 基序号）直达、越界作废；
 * 5. **记忆台读取口径**：[TvLiveFullscreenLogic.startupChannel] 只吃段1
 *    [com.fanqie.media.vod.LiveMemoryStore.lastChannel] 的产物（[LiveMemoryStation] 键面），
 *    无记忆兜底 CCTV-1（含 CCTV1/CCTV1高清 等价键）→ 清单第一台。
 */
class TvLiveFullscreenTest {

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

    // ---- 1. 叠层焦点 ----

    @Test
    fun okOpensOverlayHighlightedOnCurrentChannel() {
        val list = channels("CCTV-1", "CCTV-2", "湖南卫视")
        val state = TvLiveFullscreenState(fullscreenOpen = true, currentChannelId = "id1")
        val opened = TvLiveFullscreenFlow.openOverlay(state, list)
        assertTrue(opened.overlayOpen)
        assertEquals(1, opened.overlayCursor)
    }

    @Test
    fun openOverlayClampsToFirstWhenCurrentUnknown() {
        val list = channels("CCTV-1", "CCTV-2")
        assertEquals(0, TvLiveFullscreenLogic.openOverlay(list, "missing"))
        assertEquals(0, TvLiveFullscreenLogic.openOverlay(list, null))
    }

    @Test
    fun openOverlayOnEmptyListHasNoFakeHighlight() {
        assertEquals(-1, TvLiveFullscreenLogic.openOverlay(emptyList(), "id0"))
        val state = TvLiveFullscreenState(fullscreenOpen = true)
        val opened = TvLiveFullscreenFlow.openOverlay(state, emptyList())
        assertTrue(opened.overlayOpen)
        assertEquals(0, opened.overlayCursor)
    }

    // ---- 2. 上下键即时换台（禁确认层） ----

    @Test
    fun downKeySwitchesInstantlyWithoutConfirmation() {
        val list = channels("CCTV-1", "CCTV-2", "湖南卫视")
        val state = TvLiveFullscreenState(
            fullscreenOpen = true,
            overlayOpen = true,
            currentChannelId = "id0",
            overlayCursor = 0,
        )
        val (next, switched) = TvLiveFullscreenFlow.switchBy(state, 1, list)
        // 换台即生效：转移产物直接带出新台（没有中间「确认播放」态）。
        assertNotNull(switched)
        assertEquals("id1", switched!!.id)
        assertEquals("id1", next.currentChannelId)
        assertEquals(1, next.overlayCursor)
    }

    @Test
    fun upKeySwitchesBackwards() {
        val list = channels("CCTV-1", "CCTV-2", "湖南卫视")
        val state = TvLiveFullscreenState(
            fullscreenOpen = true,
            overlayOpen = true,
            currentChannelId = "id2",
            overlayCursor = 2,
        )
        val (next, switched) = TvLiveFullscreenFlow.switchBy(state, -1, list)
        assertEquals("id1", switched?.id)
        assertEquals(1, next.overlayCursor)
    }

    @Test
    fun edgeKeysClampAndDoNotSwitch() {
        val list = channels("CCTV-1", "CCTV-2")
        val top = TvLiveFullscreenState(fullscreenOpen = true, overlayOpen = true, overlayCursor = 0)
        val (sameTop, noneTop) = TvLiveFullscreenFlow.switchBy(top, -1, list)
        assertNull(noneTop)
        assertSame(top, sameTop)

        val bottom = TvLiveFullscreenState(fullscreenOpen = true, overlayOpen = true, overlayCursor = 1)
        val (_, noneBottom) = TvLiveFullscreenFlow.switchBy(bottom, 1, list)
        assertNull(noneBottom)
    }

    @Test
    fun switchOnEmptyListIsNoOp() {
        assertNull(TvLiveFullscreenLogic.moveAndSwitch(0, 1, 0))
    }

    // ---- 3. BACK 分层 ----

    @Test
    fun backClosesOverlayFirstThenFullscreenThenHandsToHost() {
        val open = TvLiveFullscreenState(
            fullscreenOpen = true,
            overlayOpen = true,
            currentChannelId = "id0",
        )
        // 第一层：叠层开着 → 只关叠层，全屏面还在（不一步退 app）。
        val (afterOverlayClosed, layer1) = TvLiveFullscreenFlow.back(open)
        assertEquals(TvLiveFullscreenLogic.LAYER_OVERLAY, layer1)
        assertFalse(afterOverlayClosed.overlayOpen)
        assertTrue(afterOverlayClosed.fullscreenOpen)
        assertEquals("id0", afterOverlayClosed.currentChannelId)

        // 第二层：叠层已关 → 退全屏。
        val (afterFullClosed, layer2) = TvLiveFullscreenFlow.back(afterOverlayClosed)
        assertEquals(TvLiveFullscreenLogic.LAYER_FULLSCREEN, layer2)
        assertFalse(afterFullClosed.fullscreenOpen)

        // 第三层：全屏也关 → 交宿主（PAGE_EXIT，全屏面自己不许退 app）。
        val (_, layer3) = TvLiveFullscreenFlow.back(afterFullClosed)
        assertEquals(TvBackDispatcher.PAGE_EXIT, layer3)
    }

    @Test
    fun backLayerTableMatchesDispatcherLayering() {
        assertEquals(
            TvLiveFullscreenLogic.LAYER_OVERLAY,
            TvLiveFullscreenLogic.backLayerOf(overlayOpen = true, fullscreenOpen = true),
        )
        assertEquals(
            TvLiveFullscreenLogic.LAYER_FULLSCREEN,
            TvLiveFullscreenLogic.backLayerOf(overlayOpen = false, fullscreenOpen = true),
        )
        assertEquals(
            TvBackDispatcher.PAGE_EXIT,
            TvLiveFullscreenLogic.backLayerOf(overlayOpen = false, fullscreenOpen = false),
        )
    }

    @Test
    fun backFromOverlayClearsPendingNumberInput() {
        val state = TvLiveFullscreenState(
            fullscreenOpen = true,
            overlayOpen = true,
            numberInput = "12",
        )
        val (next, layer) = TvLiveFullscreenFlow.back(state)
        assertEquals(TvLiveFullscreenLogic.LAYER_OVERLAY, layer)
        assertEquals("", next.numberInput)
    }

    // ---- 4. 数字键台号输入（批B 号列口径） ----

    @Test
    fun digitsAccumulateAndCapAtMaxDigits() {
        assertEquals("1", TvLiveFullscreenLogic.pushDigit(null, 1))
        assertEquals("12", TvLiveFullscreenLogic.pushDigit("1", 2))
        assertEquals("123", TvLiveFullscreenLogic.pushDigit("12", 3))
        // 超长重开一段（电视家：长串视为重新输入）。
        assertEquals("4", TvLiveFullscreenLogic.pushDigit("123", 4))
    }

    @Test
    fun numberInputTimeoutClearsBuffer() {
        assertTrue(TvLiveFullscreenLogic.numberInputTimeoutMs > 0L)
        val state = TvLiveFullscreenState(fullscreenOpen = true, numberInput = "5")
        assertEquals("", TvLiveFullscreenFlow.clearNumberInput(state).numberInput)
    }

    @Test
    fun numberDirectHitsTheBatchBOneBasedRow() {
        val list = TvLiveFullscreenLogic.numberedChannels(channels("CCTV-1", "CCTV-2", "湖南卫视"))
        // 批B 口径：号 = withNumbers 的 1 基序号，输入「2」直达列表第 2 行。
        val hit = TvLiveFullscreenLogic.resolveNumberTarget(list, "2")
        assertEquals("id1", hit?.id)
        assertEquals(2, hit?.number)
        val state = TvLiveFullscreenState(fullscreenOpen = true, numberInput = "2")
        val (next, switched) = TvLiveFullscreenFlow.switchByNumber(state, list)
        assertEquals("id1", switched?.id)
        assertEquals(1, next.overlayCursor)
        assertEquals("id1", next.currentChannelId)
        assertEquals("", next.numberInput)
    }

    @Test
    fun numberOutOfBoundsInvalidatesWithoutSwitch() {
        val list = channels("CCTV-1", "CCTV-2")
        assertNull(TvLiveFullscreenLogic.resolveNumberTarget(list, "3"))
        assertNull(TvLiveFullscreenLogic.resolveNumberTarget(list, "0"))
        assertNull(TvLiveFullscreenLogic.resolveNumberTarget(list, ""))
        assertNull(TvLiveFullscreenLogic.resolveNumberTarget(list, null))
        assertNull(TvLiveFullscreenLogic.resolveNumberTarget(list, "1a"))
        val state = TvLiveFullscreenState(
            fullscreenOpen = true,
            currentChannelId = "id0",
            numberInput = "9",
        )
        val (next, switched) = TvLiveFullscreenFlow.switchByNumber(state, list)
        assertNull(switched)
        assertEquals("id0", next.currentChannelId)
        assertEquals("", next.numberInput)
    }

    @Test
    fun numberedChannelsReuseBatchBColumn() {
        val raw = channels("CCTV-1", "CCTV-2", "湖南卫视")
        val numbered = TvLiveFullscreenLogic.numberedChannels(raw)
        // 与 TvLiveCatalogLogic.withNumbers 同一份编号（1 基、保序），不新造第二套。
        val canonical = TvLiveCatalogLogic.withNumbers(raw)
        assertEquals(canonical.map { it.number }, numbered.map { it.number })
        assertEquals(canonical.map { it.id }, numbered.map { it.id })
    }

    // ---- 5. 记忆台读取口径（复用段1 LiveMemoryStore/LiveMemoryStation） ----

    @Test
    fun startupPlaysMemoryStationWhenPresent() {
        val list = channels("CCTV-1", "CCTV-2", "湖南卫视")
        // lastChannel 的产物 = 记忆台显示名（段1 已做现清单校验）。
        val hit = TvLiveFullscreenLogic.startupChannel(list, memoryTitle = "湖南卫视")
        assertEquals("id2", hit?.id)
    }

    @Test
    fun startupFallsBackToCctv1EquivalentWithoutMemory() {
        // 清单里没有字面「CCTV-1」，只有等价键「CCTV1高清」——与段1 stableKey 键面同源。
        val list = channels("CCTV1高清", "湖南卫视")
        val hit = TvLiveFullscreenLogic.startupChannel(list, memoryTitle = null)
        assertEquals("id0", hit?.id)
        // 键面同源断言：兜底查找键 = LiveMemoryStation.stableKey 口径。
        assertEquals(
            LiveMemoryStation.stableKey("CCTV-1"),
            LiveMemoryStation.stableKey("CCTV1高清"),
        )
    }

    @Test
    fun startupWithoutCctv1EquivalentFallsBackToFirstChannel() {
        val list = channels("湖南卫视", "北京卫视")
        assertEquals("id0", TvLiveFullscreenLogic.startupChannel(list, null)?.id)
        assertEquals("id0", TvLiveFullscreenLogic.startupChannel(list, "已下架台")?.id)
    }

    @Test
    fun startupOnEmptyListIsNull() {
        assertNull(TvLiveFullscreenLogic.startupChannel(emptyList(), null))
    }

    @Test
    fun memoryTitleKeyMatchesLiveMemoryStationCaliber() {
        // 记忆台显示名与清单名经同一 normalize 键面命中（段1 resolve 的口径，这里不新造）。
        val list = channels("CCTV1高清")
        val memoryTitle = "CCTV-1"
        val resolved = LiveMemoryStation.resolve(
            LiveMemoryStation.entity(displayName = memoryTitle, updatedAt = 1L),
            list.map { it.name },
        )
        assertEquals(memoryTitle, resolved)
        assertEquals("id0", TvLiveFullscreenLogic.startupChannel(list, resolved)?.id)
    }
}
