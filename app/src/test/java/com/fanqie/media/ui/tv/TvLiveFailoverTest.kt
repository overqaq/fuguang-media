package com.fanqie.media.ui.tv

import com.fanqie.media.core.CoreConstants
import com.fanqie.media.iptv.ChannelRanking
import com.fanqie.media.iptv.FirstFrameFailoverPolicy
import com.fanqie.media.iptv.FirstFrameOutcome
import com.fanqie.media.iptv.IptvChannel
import com.fanqie.media.iptv.RankedSource
import com.fanqie.media.iptv.StreamUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * livplay2_（TV 直播慢流兜底，四格 941bad46… 判据③）：换源状态机可测内核单测。
 *
 * 钉死四件事（四格判据③逐条）：
 * 1. **首帧超时 → 切下一源**（窗尽 = [FirstFrameOutcome.TIMEOUT] → [Step.SwitchNext]）；
 * 2. **同源不重试**（attempts 恒到 [FirstFrameFailoverPolicy.attemptsPerSource] = 1 即前进）；
 * 3. **全源用尽 → 失败态**（最后一个源窗尽 = [Step.Exhausted]，不落回黑屏转圈）；
 * 4. **单源频道不越界**（一窗用尽即 Exhausted，不会切到不存在的第二源）。
 *
 * 复用断言（判据①）同步钉死：超时值与换源判定都来自正典 [FirstFrameFailoverPolicy]，
 * 本内核不新造超时常量、不写第二套换源逻辑；换源顺序 = 列表既有下标序，不自造排序。
 */
class TvLiveFailoverTest {

    // ---- 复用断言（判据①）：正典常量逐字节同源 ----

    @Test
    fun windowAndSwitchDecisionsComeFromTheCanonicalPolicy() {
        // 首帧窗 = 正典 timeoutMs = PLAYBACK_FIRST_FRAME_TIMEOUT_MS（8s），没有第二个数字。
        assertEquals(8_000L, FirstFrameFailoverPolicy.timeoutMs)
        assertEquals(CoreConstants.PLAYBACK_FIRST_FRAME_TIMEOUT_MS, FirstFrameFailoverPolicy.timeoutMs)
        // 同源窗数 = 1（同源不重试的正典来源）。
        assertEquals(1, FirstFrameFailoverPolicy.attemptsPerSource())
        // 内核的窗尽判定与正典 shouldSwitchSource 同结果（TIMEOUT/ERROR 满 1 窗即换源）。
        assertTrue(FirstFrameFailoverPolicy.shouldSwitchSource(FirstFrameOutcome.TIMEOUT, 1))
        assertTrue(FirstFrameFailoverPolicy.shouldSwitchSource(FirstFrameOutcome.ERROR, 1))
    }

    // ---- 判据③-1：首帧超时 → 切下一源 ----

    @Test
    fun windowTimeoutOnFirstSourceSwitchesToTheNextOne() {
        val step = TvLiveFailoverLogic.onWindowEnd(
            cursor = TvLiveFailoverLogic.Cursor(index = 0, attemptsOnSource = 0),
            outcome = FirstFrameOutcome.TIMEOUT,
            sourceCount = 3,
        )
        assertEquals(TvLiveFailoverLogic.Step.SwitchNext(1), step)
    }

    @Test
    fun windowErrorAlsoSwitchesToTheNextSource() {
        val step = TvLiveFailoverLogic.onWindowEnd(
            cursor = TvLiveFailoverLogic.Cursor(index = 1, attemptsOnSource = 0),
            outcome = FirstFrameOutcome.ERROR,
            sourceCount = 3,
        )
        assertEquals(TvLiveFailoverLogic.Step.SwitchNext(2), step)
    }

    @Test
    fun paintedFrameStopsTheFailover() {
        val step = TvLiveFailoverLogic.onWindowEnd(
            cursor = TvLiveFailoverLogic.Cursor(index = 0, attemptsOnSource = 0),
            outcome = FirstFrameOutcome.PAINTED,
            sourceCount = 3,
        )
        assertEquals(TvLiveFailoverLogic.Step.Painted, step)
    }

    // ---- 判据③-2：同源不重试 ----

    @Test
    fun advancingResetsThePerSourceAttemptWindow() {
        val advanced = TvLiveFailoverLogic.advanced(nextIndex = 1)
        assertEquals(1, advanced.index)
        // 该源窗数清零：下一窗是 1 号源的第一窗（也是唯一一窗）。
        assertEquals(0, advanced.attemptsOnSource)
        // 满一窗后正典判定 = 必须前进（>= ATTEMPTS_PER_SOURCE=1），同源永远没有第二窗。
        val step = TvLiveFailoverLogic.onWindowEnd(advanced, FirstFrameOutcome.TIMEOUT, sourceCount = 3)
        assertEquals(TvLiveFailoverLogic.Step.SwitchNext(2), step)
    }

    // ---- 判据③-3：全源用尽 → 失败态 ----

    @Test
    fun lastSourceWindowEndIsExhaustedNotAnotherSwitch() {
        val step = TvLiveFailoverLogic.onWindowEnd(
            cursor = TvLiveFailoverLogic.Cursor(index = 2, attemptsOnSource = 0),
            outcome = FirstFrameOutcome.TIMEOUT,
            sourceCount = 3,
        )
        assertEquals(TvLiveFailoverLogic.Step.Exhausted, step)
    }

    @Test
    fun threeSourceChannelWalksEveryWindowThenFails() {
        // 完整走一遍三源频道：0→1→2→源尽，每源恰好一窗（worstCase = 3×8s 正典预算）。
        var cursor = TvLiveFailoverLogic.Cursor()
        val seen = mutableListOf<TvLiveFailoverLogic.Step>()
        repeat(3) {
            val step = TvLiveFailoverLogic.onWindowEnd(cursor, FirstFrameOutcome.TIMEOUT, sourceCount = 3)
            seen += step
            when (step) {
                is TvLiveFailoverLogic.Step.SwitchNext -> cursor = TvLiveFailoverLogic.advanced(step.nextIndex)
                else -> Unit
            }
        }
        assertEquals(
            listOf(
                TvLiveFailoverLogic.Step.SwitchNext(1),
                TvLiveFailoverLogic.Step.SwitchNext(2),
                TvLiveFailoverLogic.Step.Exhausted,
            ),
            seen,
        )
        // 正典预算对账：三源最坏 24s = 3 × 8s，与 FirstFrameFailoverPolicy.worstCaseWaitMs 同值。
        assertEquals(24_000L, FirstFrameFailoverPolicy.worstCaseWaitMs(3))
    }

    // ---- 判据③-4：单源频道不越界 ----

    @Test
    fun singleSourceChannelFailsAfterOneWindowWithoutGoingOutOfBounds() {
        val step = TvLiveFailoverLogic.onWindowEnd(
            cursor = TvLiveFailoverLogic.Cursor(index = 0, attemptsOnSource = 0),
            outcome = FirstFrameOutcome.TIMEOUT,
            sourceCount = 1,
        )
        assertEquals(TvLiveFailoverLogic.Step.Exhausted, step)
    }

    @Test
    fun emptySourceListEndsExhaustedImmediately() {
        // 防御：空列表（异常入参）不许切到 -1/1 之类的越界下标。
        val step = TvLiveFailoverLogic.onWindowEnd(
            cursor = TvLiveFailoverLogic.Cursor(),
            outcome = FirstFrameOutcome.ERROR,
            sourceCount = 0,
        )
        assertEquals(TvLiveFailoverLogic.Step.Exhausted, step)
    }

    // ---- 判据①：换源顺序 = 频道 urls 既有排序，不自造 ----

    @Test
    fun playableStreamsKeepsTheExistingChannelOrder() {
        val raw = IptvChannel(
            id = "multi",
            name = "多源台",
            group = "央视",
            urls = listOf(
                StreamUrl(url = "http://live.test/slow.ts", rank = 1),
                StreamUrl(url = "http://live.test/fast.ts", rank = 2),
                StreamUrl(url = "  ", rank = 3),
            ),
        )
        val channel = TvLiveCatalogLogic.build(listOf(raw)).channels.single()
        val playable = TvLiveFailoverLogic.playableStreams(channel.streams)
        // 顺序 = urls 既有排序（ranking 层已排好，这里只剔空串，不再排）。
        assertEquals(
            listOf("http://live.test/slow.ts", "http://live.test/fast.ts"),
            playable.map { it.url },
        )
        // 首个可播源与 livplay_ 的取址口径（firstUrl/playUrl）逐字节一致。
        assertEquals(channel.playUrl, playable.first().url)
    }

    @Test
    fun requestCarriesTheWholeOrderedSourceList() {
        val raw = IptvChannel(
            id = "multi",
            name = "多源台",
            group = "央视",
            urls = listOf(
                StreamUrl(url = "http://live.test/a.ts", rank = 1, headers = mapOf("User-Agent" to "ua-a")),
                StreamUrl(url = "http://live.test/b.ts", rank = 2, headers = mapOf("User-Agent" to "ua-b")),
            ),
        )
        val channel = TvLiveCatalogLogic.build(listOf(raw)).channels.single()
        val request = TvLivePlayAdapter.requestOf(channel)
        // 换源列表 = 全部可播源，保序；首个 = stream（旧口径不变）。
        assertEquals(listOf("http://live.test/a.ts", "http://live.test/b.ts"), request.streams.map { it.url })
        assertEquals(channel.stream, request.streams.first())
        // 每个源的请求头随源走（换源换头的入参基础）。
        assertEquals("ua-a", request.streams[0].headers["User-Agent"])
        assertEquals("ua-b", request.streams[1].headers["User-Agent"])
    }

    @Test
    fun singleUrlChannelStillGetsAOneSourceList() {
        val raw = IptvChannel(
            id = "single",
            name = "单源台",
            group = "央视",
            urls = listOf(StreamUrl(url = "http://live.test/only.ts", rank = 1)),
        )
        val channel = TvLiveCatalogLogic.build(listOf(raw)).channels.single()
        val request = TvLivePlayAdapter.requestOf(channel)
        assertEquals(1, request.streams.size)
        // 单源频道：一窗用尽即源尽（不越界），与判据③-4 同一条内核路径。
        val step = TvLiveFailoverLogic.onWindowEnd(
            TvLiveFailoverLogic.Cursor(),
            FirstFrameOutcome.TIMEOUT,
            sourceCount = request.streams.size,
        )
        assertEquals(TvLiveFailoverLogic.Step.Exhausted, step)
    }

    // ---- 判据②：遮罩单一份 —— 窗尽切源遮罩保持并带下一源名 ----

    @Test
    fun switchingToNextSourceKeepsTheSingleCoverWithTheTargetName() {
        val loading = TvSwitchCoverFlow.onStart(
            state = TvPlayerUiState(visible = true, phase = TvPlayerPhase.Loading, channelName = "CCTV-1"),
            target = null,
            episodeLabel = "CCTV-1",
            episodeIndex = 1,
            withCover = false,
        )
        val switching = TvSwitchCoverFlow.onSwitchToNext(loading, target = "livehwc4.example.com")
        assertTrue("窗尽切源遮罩必须保持（不黑屏）", switching.switching)
        assertEquals("livehwc4.example.com", switching.switchingTo)
        assertEquals(TvPlayerPhase.Loading, switching.phase)
        assertFalse(switching.emptyVisible)
    }

    @Test
    fun exhaustedSourcesLandOnTheExplicitFailureCopyNotABlackSpinner() {
        val switching = TvSwitchCoverFlow.onSwitchToNext(
            state = TvPlayerUiState(visible = true, phase = TvPlayerPhase.Loading, channelName = "CCTV-1"),
            target = "host-b",
        )
        val failed = TvSwitchCoverFlow.onFailure(switching, TvPlayerCopy.LIVE_SOURCES_EXHAUSTED)
        assertFalse("源尽必须结束遮罩，不许无限转圈", failed.switching)
        assertEquals(TvPlayerPhase.Error, failed.phase)
        assertTrue("源尽必须露出 G22 空态行", failed.emptyVisible)
        // 明确失败文案落屏（dump 可追原句）。
        assertEquals(TvPlayerCopy.LIVE_SOURCES_EXHAUSTED, failed.error)
        assertEquals(
            TvPlayerCopy.LIVE_SOURCES_EXHAUSTED,
            TvPlayerCopy.emptyDetail(TvPlayerPhase.Error, failed.error),
        )
    }

    // ---- rankfix_：起播那一刻按本地证据重排换源列表 ----

    private fun stream(url: String, rank: Int) = StreamUrl(url = url, source = "s$rank", rank = rank)

    private fun rankingOf(vararg rows: Pair<String, Boolean>): ChannelRanking = ChannelRanking(
        channelId = "cctv1",
        channelName = "CCTV-1",
        sources = rows.mapIndexed { index, (url, ok) ->
            RankedSource(
                url = url,
                ok = ok,
                latencyMs = 0L,
                measuredAt = 1_000L + index,
                origin = if (ok) RankOriginTest.LOCAL else RankOriginTest.NONE,
            )
        },
        updatedAt = 2_000L,
    )

    private object RankOriginTest {
        const val LOCAL = "local"
        const val NONE = "none"
    }

    @Test
    fun locallyDeadLineGoesLastInFailoverOrder() {
        val streams = listOf(
            stream("http://dead.example/1.m3u8", 1),
            stream("http://alive.example/1.m3u8", 2),
        )
        val ranking = rankingOf(
            "http://dead.example/1.m3u8" to false,
            "http://alive.example/1.m3u8" to true,
        )
        // 刚被记死的线不再排第一：下一台直接先试可用线，不再白烧 8s 窗
        assertEquals(
            listOf("http://alive.example/1.m3u8", "http://dead.example/1.m3u8"),
            TvLiveFailoverLogic.orderedStreams(streams, ranking).map { it.url },
        )
    }

    @Test
    fun orderedStreamsWithoutEvidenceKeepsListOrderAndDropsBlanks() {
        val streams = listOf(
            stream("http://a.example/1.m3u8", 1),
            stream("", 2),
            stream("http://b.example/1.m3u8", 3),
        )
        // 无快照（没测过）= 原序，与改动前逐字节一致；空白地址依旧被滤掉
        assertEquals(
            listOf("http://a.example/1.m3u8", "http://b.example/1.m3u8"),
            TvLiveFailoverLogic.orderedStreams(streams, ranking = null).map { it.url },
        )
    }
}
