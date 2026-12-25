package com.fanqie.media.ui.tv

import com.fanqie.media.iptv.IptvChannel
import com.fanqie.media.iptv.StreamUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvLiveSourceFlowTest {

    private fun stream(url: String, source: String = "iptv", latency: Long = 0L): StreamUrl =
        StreamUrl(url = url, source = source, latencyMs = latency)

    private fun liveChannel(
        id: String = "c1",
        name: String = "CCTV-1综合",
        urls: List<StreamUrl> = listOf(
            stream("http://a/1.m3u8", latency = 80L),
            stream("http://b/1.m3u8", latency = 300L),
        ),
        manual: String? = null,
    ): TvLiveChannel = TvLiveChannel(
        id = id,
        name = name,
        group = "央视",
        logo = null,
        latencyMs = 0L,
        status = TvLiveStatus.Unmeasured,
        streams = urls,
        stream = urls.firstOrNull(),
        manualSourceUrl = manual,
    )

    // ---- Manual source priority ----

    @Test
    fun prioritizeManualMovesPinnedUrlFirstAndKeepsOtherStreams() {
        val urls = listOf(stream("http://a"), stream("http://b"), stream("http://c"))
        val ordered = TvLiveFailoverLogic.prioritizeManual(urls, "http://b")
        assertEquals(listOf("http://b", "http://a", "http://c"), ordered.map { it.url })
        // Auto mode and unknown/stale URLs leave the order untouched.
        assertEquals(urls, TvLiveFailoverLogic.prioritizeManual(urls, null))
        assertEquals(urls, TvLiveFailoverLogic.prioritizeManual(urls, " "))
        assertEquals(urls, TvLiveFailoverLogic.prioritizeManual(urls, "http://gone"))
    }

    @Test
    fun catalogDropsStaleManualUrlAndAdapterCarriesValidOne() {
        val raw = IptvChannel(
            id = "c1",
            name = "CCTV-1综合",
            group = "央视",
            urls = listOf(stream("http://a"), stream("http://b")),
        )
        val valid = TvLiveCatalogLogic.build(
            channels = listOf(raw),
            manualSourceUrls = mapOf("c1" to "http://b"),
        ).channels.single()
        assertEquals("http://b", valid.manualSourceUrl)
        assertEquals("http://b", TvLivePlayAdapter.requestOf(valid).manualSourceUrl)

        val stale = TvLiveCatalogLogic.build(
            channels = listOf(raw),
            manualSourceUrls = mapOf("c1" to "http://gone"),
        ).channels.single()
        assertNull(stale.manualSourceUrl)
        assertNull(TvLivePlayAdapter.requestOf(stale).manualSourceUrl)
    }

    // ---- Source overlay state machine ----

    @Test
    fun optionsAreAutomaticThenDistinctPlayableUrls() {
        val channel = liveChannel(
            urls = listOf(
                stream("http://a"),
                stream("http://a"),
                stream(""),
                stream("http://b"),
            ),
        )
        assertEquals(listOf(null, "http://a", "http://b"), TvLiveSourceFlow.options(channel))
        assertEquals(listOf(null), TvLiveSourceFlow.options(null))
    }

    @Test
    fun initialCursorTracksPlayingThenManualThenAuto() {
        val channel = liveChannel()
        assertEquals(1, TvLiveSourceFlow.initialCursor(channel, "http://a/1.m3u8", null))
        assertEquals(2, TvLiveSourceFlow.initialCursor(channel, "http://b/1.m3u8", null))
        // No known playing URL: fall back to the pinned manual URL.
        assertEquals(2, TvLiveSourceFlow.initialCursor(channel, "http://gone", "http://b/1.m3u8"))
        assertEquals(0, TvLiveSourceFlow.initialCursor(channel, null, null))
        assertEquals(0, TvLiveSourceFlow.initialCursor(null, "http://a/1.m3u8", null))
    }

    @Test
    fun cursorMovementClampsAtEnds() {
        assertEquals(2, TvLiveSourceFlow.moveCursor(1, 1, 3))
        assertEquals(0, TvLiveSourceFlow.moveCursor(1, -1, 3))
        // Null = edge reached, cursor stays where it was (no wrap-around).
        assertNull(TvLiveSourceFlow.moveCursor(2, 1, 3))
        assertNull(TvLiveSourceFlow.moveCursor(0, -1, 3))
        assertNull(TvLiveSourceFlow.moveCursor(0, 1, 1))
        assertNull(TvLiveSourceFlow.moveCursor(0, 1, 0))
    }

    @Test
    fun routeKeyMovesSelectsAndBackClosesOnlySourceLayer() {
        val options = listOf(null, "http://a", "http://b")
        val closed = TvLiveFullscreenState(
            fullscreenOpen = true,
            overlayOpen = true,
            currentChannelId = "c1",
            sourceOverlayOpen = false,
        )
        // Not open: no key ownership here.
        assertFalse(TvLiveSourceFlow.routeKey(closed, TvKeyAction.Confirm, null, options).consumed)

        val open = closed.copy(sourceOverlayOpen = true, sourceCursor = 1)
        val down = TvLiveSourceFlow.routeKey(open, TvKeyAction.DpadDown, null, options)
        assertEquals(2, down.state.sourceCursor)
        assertNull(down.pickedIndex)
        val up = TvLiveSourceFlow.routeKey(open, TvKeyAction.DpadUp, null, options)
        assertEquals(0, up.state.sourceCursor)
        // Digits and horizontal keys are swallowed (never zap channels underneath).
        val digit = TvLiveSourceFlow.routeKey(open, TvKeyAction.Unmapped, 3, options)
        assertTrue(digit.consumed)
        assertEquals(open, digit.state)
        assertNull(digit.pickedIndex)

        val pick = TvLiveSourceFlow.routeKey(
            open.copy(sourceCursor = 2),
            TvKeyAction.Confirm,
            null,
            options,
        )
        assertEquals(2, pick.pickedIndex)
        assertFalse(pick.state.sourceOverlayOpen)
        assertFalse(pick.state.overlayOpen)
        assertTrue(pick.consumed)

        val back = TvLiveSourceFlow.routeKey(open, TvKeyAction.Back, null, options)
        assertNull(back.pickedIndex)
        assertFalse(back.state.sourceOverlayOpen)
        assertTrue("BACK closes source layer only, channel overlay stays", back.state.overlayOpen)
        assertEquals(0, back.state.sourceCursor)
    }

    @Test
    fun fullscreenFlowOpensSourceFromOverlayAndBackLayersStayOrdered() {
        val list = listOf(liveChannel())
        val overlay = TvLiveFullscreenState(
            fullscreenOpen = true,
            overlayOpen = true,
            currentChannelId = "c1",
            overlayCursor = 0,
        )
        val opened = TvLiveFullscreenFlow.routeKey(overlay, TvKeyAction.Confirm, null, list).first
        assertTrue(opened.sourceOverlayOpen)
        assertTrue(opened.overlayOpen)

        val (afterBack, layer) = TvLiveFullscreenFlow.back(opened)
        assertEquals(TvLiveSourceFlow.LAYER_SOURCE, layer)
        assertFalse(afterBack.sourceOverlayOpen)
        assertTrue(afterBack.overlayOpen)
        assertEquals(overlay.copy(sourceOverlayOpen = false), afterBack)

        // Number input still takes priority over opening the source picker.
        val numbered = overlay.copy(numberInput = "1")
        val direct = TvLiveFullscreenFlow.routeKey(numbered, TvKeyAction.Confirm, null, list)
        assertFalse(direct.first.sourceOverlayOpen)
        assertEquals("c1", direct.second?.id)
    }

    // ---- Rows rendered by the shared selector overlay ----

    @Test
    fun liveSourceRowsExposeAutoThenStreamsWithPlayingAndCursorFlags() {
        val channel = liveChannel(
            urls = listOf(
                stream("http://a/1.m3u8", source = "移动", latency = 80L),
                stream("http://a/1.m3u8", source = "dup", latency = 90L),
                stream("http://b/1.m3u8", source = "电信", latency = 0L),
            ),
        )
        val autoMode = TvSelectorOverlayLogic.liveSourceRows(
            channel = channel,
            manualUrl = null,
            playingUrl = "http://a/1.m3u8",
            highlightIndex = 0,
        )
        assertEquals(3, autoMode.size)
        assertEquals("sel-live-auto", autoMode[0].key)
        assertEquals("A", autoMode[0].badge)
        assertTrue(autoMode[0].highlighted)
        assertTrue(autoMode[0].playing)
        assertEquals("sel-live-http://a/1.m3u8", autoMode[1].key)
        assertEquals("1", autoMode[1].badge)
        assertTrue(autoMode[1].playing)
        assertEquals(5, autoMode[1].signalBars)
        assertEquals("线路 1 · 移动", autoMode[1].secondary)
        assertEquals("2", autoMode[2].badge)
        assertFalse(autoMode[2].playing)
        assertNull(autoMode[2].signalBars)

        val manualRows = TvSelectorOverlayLogic.liveSourceRows(
            channel = channel,
            manualUrl = "http://b/1.m3u8",
            playingUrl = null,
            highlightIndex = 2,
        )
        assertFalse(manualRows[0].playing)
        assertTrue(manualRows[2].playing)
        assertTrue(manualRows[2].highlighted)

        // Stale manual URL is ignored: automatic row is the active mode again.
        val stale = TvSelectorOverlayLogic.liveSourceRows(
            channel = channel,
            manualUrl = "http://gone",
            playingUrl = null,
            highlightIndex = 0,
        )
        assertTrue(stale[0].playing)
        assertFalse(stale[1].playing)
        assertFalse(stale[2].playing)
    }
}
