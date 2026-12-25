package com.fanqie.media.iptv

import com.fanqie.media.core.CoreConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fix3 gates: hot-only targeted probing, measurement TTL, and the per-viewing
 * stall switch cap.
 */
class HotChannelSpeedTest {
    private val now = 10_000_000_000L
    private val hour = 60L * 60L * 1_000L

    private fun channel(
        id: String,
        vararg urls: String,
        name: String = id,
        hot: Boolean? = null,
    ): IptvChannel = IptvChannel(
        id = id,
        name = name,
        group = "央视",
        urls = urls.mapIndexed { index, url ->
            StreamUrl(url = url, source = "test${index + 1}", rank = index + 1)
        },
        hot = hot,
    )

    private fun snapshotOf(vararg rankings: ChannelRanking): RankingSnapshot =
        RankingSnapshot(channels = rankings.associateBy { it.channelId })

    private fun ranking(
        channelId: String,
        vararg sources: RankedSource,
    ): ChannelRanking = ChannelRanking(
        channelId = channelId,
        channelName = channelId,
        sources = sources.toList(),
        updatedAt = now,
    )

    @Test
    fun builtInHotListCoversCctvAndMainstreamSatellites() {
        assertTrue(HotChannels.BUILTIN_IDS.size in 20..30)
        listOf("cctv1", "cctv5+", "cctv13", "湖南卫视", "东方卫视", "浙江卫视")
            .forEach { assertTrue("$it should be hot", HotChannels.isHot(channel(it))) }
        assertTrue(HotChannels.isHot(channel("cctv16")))
        assertFalse(HotChannels.isHot(channel("靖江新闻综合")))
        println("HOT_LIST size=${HotChannels.BUILTIN_IDS.size} ids=${HotChannels.BUILTIN_IDS}")
    }

    @Test
    fun sourceHotFlagOverridesBuiltInList() {
        assertFalse(HotChannels.isHot(channel("cctv1", hot = false)))
        assertTrue(HotChannels.isHot(channel("某地方台", hot = true)))
        assertTrue(HotChannels.isHot(channel("cctv1", hot = null)))
        println("HOT_OVERRIDE builtin=cctv1 explicit_false=false custom_true=true")
    }

    @Test
    fun m3uHotMarkerFeedsChannelOverride() {
        val text = """
            #EXTM3U
            #EXTINF:-1 tvg-name="CCTV1" x-hot="1",CCTV-1
            http://a.example/1.m3u8
            #EXTINF:-1 tvg-name="地方台" x-hot="0",地方台
            http://b.example/2.m3u8
            #EXTINF:-1 tvg-name="CCTV2",CCTV-2
            http://c.example/3.m3u8
        """.trimIndent()
        val entries = IptvParser.parse(text, "test")
        assertEquals(true, entries[0].hot)
        assertEquals(false, entries[1].hot)
        assertEquals(null, entries[2].hot)
    }

    @Test
    fun ttlBoundaryDecidesReprobe() {
        val ttl = CoreConstants.RANK_PROBE_TTL_MS
        assertTrue(RankingPolicy.needsProbe(0L, now))
        assertTrue(RankingPolicy.needsProbe(-1L, now))
        assertFalse(RankingPolicy.needsProbe(now - hour, now))
        assertFalse(RankingPolicy.needsProbe(now - (ttl - 1), now))
        assertTrue(RankingPolicy.needsProbe(now - ttl, now))
        assertTrue(RankingPolicy.needsProbe(now - 2 * ttl, now))
        assertTrue(RankingPolicy.needsProbe(now + hour, now))
        assertTrue(RankingPolicy.isFresh(now - hour, now))
        assertFalse(RankingPolicy.isFresh(now - ttl, now))
        println("TTL_BOUNDARY ttl_ms=$ttl fresh_1h=false stale_exact_ttl=true")
    }

    @Test
    fun plannerProbesOnlyStaleHotSources() {
        val hot = channel(
            "cctv1",
            *arrayOf("http://a/1.m3u8", "http://b/1.m3u8", "http://c/1.m3u8"),
        )
        val cold = channel(
            "地方台",
            *arrayOf("http://x/1.m3u8", "http://y/1.m3u8"),
        )
        val snapshot = snapshotOf(
            ranking(
                "cctv1",
                RankedSource("http://a/1.m3u8", ok = true, latencyMs = 20L, measuredAt = now - hour),
                RankedSource("http://b/1.m3u8", ok = true, latencyMs = 30L, measuredAt = now - 24 * hour),
                // c was never measured
            ),
        )
        val plan = RankScanPlanner.plan(listOf(hot, cold), snapshot, now)
        assertEquals(1, plan.hotChannels)
        assertEquals(1, plan.coldChannels)
        assertEquals(1, plan.skippedFresh)
        assertEquals(
            listOf("http://b/1.m3u8", "http://c/1.m3u8"),
            plan.targets.map { it.second.url },
        )
        assertTrue(plan.targets.none { it.first.id == "地方台" })
        println("RANK_PLAN hot=${plan.hotChannels} cold=${plan.coldChannels} " +
            "targets=${plan.targets.map { it.second.url }} skipped_fresh=${plan.skippedFresh}")
    }

    @Test
    fun plannerSkipsScanWhenAllHotSourcesFresh() {
        val hot = channel("cctv5", *arrayOf("http://a/5.m3u8", "http://b/5.m3u8"))
        val cold = channel("冷门台", *arrayOf("http://x/5.m3u8"))
        val snapshot = snapshotOf(
            ranking(
                "cctv5",
                RankedSource("http://a/5.m3u8", ok = true, latencyMs = 20L, measuredAt = now - hour),
                RankedSource("http://b/5.m3u8", ok = false, latencyMs = 0L, measuredAt = now - hour),
            ),
        )
        val plan = RankScanPlanner.plan(listOf(hot, cold), snapshot, now)
        assertTrue(plan.isEmpty)
        assertEquals(2, plan.skippedFresh)
        println("RANK_PLAN_SKIP targets=0 skipped_fresh=${plan.skippedFresh} cold=${plan.coldChannels}")
    }

    @Test
    fun rankMeasuredKeepsFreshMeasurementAndStampsProbedOne() {
        val ch = channel("cctv1", *arrayOf("http://a/1.m3u8", "http://b/1.m3u8"))
        val previous = ranking(
            "cctv1",
            RankedSource("http://a/1.m3u8", ok = true, latencyMs = 40L, measuredAt = now - hour),
            RankedSource("http://b/1.m3u8", ok = true, latencyMs = 90L, measuredAt = now - hour),
        )
        val outcomes = mapOf(
            "http://b/1.m3u8" to ProbeOutcome(false, 0, "", -1, 12L, "timeout"),
        )
        val updated = RankingEngine.rankMeasured(ch, previous, outcomes, now)
        val a = updated.sources.first { it.url == "http://a/1.m3u8" }
        val b = updated.sources.first { it.url == "http://b/1.m3u8" }
        assertTrue(a.ok)
        assertEquals(40L, a.latencyMs)
        assertEquals(now - hour, a.measuredAt)
        assertFalse(b.ok)
        assertEquals(12L, b.latencyMs)
        assertEquals(now, b.measuredAt)
        assertEquals("http://a/1.m3u8", updated.sources.first().url)
        println("RANK_INCREMENTAL fresh_measured_at=${a.measuredAt} probed_measured_at=${b.measuredAt}")
    }

    @Test
    fun stallBudgetAllowsExactlyThreeSwitchesThenStops() {
        val budget = StallSwitchBudget()
        assertEquals(CoreConstants.STALL_SWITCH_MAX, budget.max)
        repeat(3) { index ->
            assertTrue("switch ${index + 1} should be allowed", budget.tryConsume())
        }
        assertEquals(3, budget.used)
        assertTrue(budget.exhausted)
        assertFalse("fourth switch must be rejected", budget.tryConsume())
        assertEquals(3, budget.used)
        budget.reset()
        assertFalse(budget.exhausted)
        assertTrue(budget.tryConsume())
        println("STALL_BUDGET max=${budget.max} used_after_reset=${budget.used}")
    }

    @Test
    fun bufferingDetectorTripsAtEightSecondsAndResets() {
        val detector = BufferingStallDetector()
        repeat(15) {
            assertFalse("7.5s must not trip", detector.onSample(true, 500L))
        }
        assertEquals(7_500L, detector.bufferingMs)
        assertTrue("8.0s must trip", detector.onSample(true, 500L))
        assertEquals(CoreConstants.STALL_BUFFERING_TIMEOUT_MS, detector.bufferingMs)
        detector.reset()
        assertEquals(0L, detector.bufferingMs)
        detector.onSample(true, 500L)
        assertFalse("a healthy sample resets the streak", detector.onSample(false, 500L))
        assertEquals(0L, detector.bufferingMs)
        println("STALL_DETECTOR timeout_ms=${CoreConstants.STALL_BUFFERING_TIMEOUT_MS} trips_at_8s=true")
    }
}
