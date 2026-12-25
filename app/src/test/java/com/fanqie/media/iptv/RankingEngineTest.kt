package com.fanqie.media.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RankingEngineTest {
    private fun channel(vararg urls: String): IptvChannel = IptvChannel(
        id = "cctv1",
        name = "CCTV-1",
        group = "央视",
        urls = urls.mapIndexed { index, url ->
            StreamUrl(url = url, source = "test${index + 1}", rank = index + 1)
        },
    )

    @Test
    fun rankPutsAliveBeforeDeadAndOrdersByLatency() {
        val ch = channel(
            "http://c.example/1.m3u8",
            "http://a.example/1.m3u8",
            "http://b.example/1.m3u8",
        )
        val outcomes = mapOf(
            "http://a.example/1.m3u8" to ProbeOutcome(true, 200, "application/vnd.apple.mpegurl", 0, 30L),
            "http://b.example/1.m3u8" to ProbeOutcome(true, 206, "video/mp2t", 2_000_000, 80L),
            "http://c.example/1.m3u8" to ProbeOutcome(false, 0, "", -1, 5L, "timeout"),
        )
        val ranking = RankingEngine.rank(ch, outcomes, 1234L)
        ranking.sources.forEach { row ->
            if (row.ok) assertTrue("probe-verified row must be local proof", RankingEngine.isLocalProof(row))
        }
        assertEquals(
            listOf(
                "http://a.example/1.m3u8",
                "http://b.example/1.m3u8",
                "http://c.example/1.m3u8",
            ),
            ranking.sources.map { it.url },
        )
        assertTrue(ranking.sources[0].ok)
        assertEquals(30L, ranking.sources[0].latencyMs)

        val applied = RankingEngine.applyChannel(ch, ranking)
        assertEquals(1, applied.urls[0].rank)
        assertEquals(30L, applied.urls[0].latencyMs)
        assertEquals(2, applied.urls[1].rank)
        assertEquals(3, applied.urls[2].rank)
        println(RankingEngine.rankLine(applied))
    }

    @Test
    fun applyKeepsUnrankedUrlsAfterMeasuredOnes() {
        val ch = channel(
            "http://old.example/1.m3u8",
            "http://new.example/1.m3u8",
        )
        val ranking = ChannelRanking(
            channelId = ch.id,
            channelName = ch.name,
            sources = listOf(
                RankedSource(
                    "http://new.example/1.m3u8",
                    ok = true,
                    latencyMs = 44L,
                    measuredAt = 9L,
                    origin = RankOrigin.LOCAL,
                ),
            ),
            updatedAt = 9L,
        )
        val applied = RankingEngine.applyChannel(ch, ranking)
        assertEquals("http://new.example/1.m3u8", applied.urls[0].url)
        assertEquals("http://old.example/1.m3u8", applied.urls[1].url)
        assertEquals(44L, applied.urls[0].latencyMs)
        assertEquals(0L, applied.urls[1].latencyMs)
        println("RANK_APPLY order=${applied.urls.map { it.url }} ranks=${applied.urls.map { it.rank }}")
    }

    // ---- item 96: local first-frame proof pins its source to the top ----

    private fun row(
        url: String,
        ok: Boolean,
        latencyMs: Long,
        measuredAt: Long,
        origin: String = RankOrigin.NONE,
    ) = RankedSource(
        url = url,
        ok = ok,
        latencyMs = latencyMs,
        measuredAt = measuredAt,
        origin = origin,
    )

    private fun rankingOf(vararg rows: RankedSource): ChannelRanking = ChannelRanking(
        channelId = "cctv1",
        channelName = "CCTV-1",
        sources = rows.toList(),
        updatedAt = 1_000L,
    )

    private fun appliedUrls(ranking: ChannelRanking): List<String> =
        RankingEngine.applyChannel(channel(*ranking.sources.map { it.url }.toTypedArray()), ranking)
            .urls
            .map { it.url }

    @Test
    fun localProofWinsOverLowerLatency() {
        // The locally proven source is the *slower* one: it must still be rank1.
        val ranking = rankingOf(
            row("http://fast.example/1.m3u8", ok = true, latencyMs = 30L, measuredAt = 900L, origin = RankOrigin.LOCAL),
            row("http://slow.example/1.m3u8", ok = true, latencyMs = 900L, measuredAt = 900L, origin = RankOrigin.LOCAL),
            row("http://region.example/1.m3u8", ok = true, latencyMs = 10L, measuredAt = 900L, origin = RankOrigin.REGION),
        )
        assertEquals(
            listOf(
                "http://fast.example/1.m3u8",
                "http://slow.example/1.m3u8",
                "http://region.example/1.m3u8",
            ),
            appliedUrls(ranking),
        )
    }

    @Test
    fun firstFrameProofWithoutLatencyBeatsAFasterRegionPrior() {
        // markSourceAlive writes ok=true + measured_at with no latency sample
        // (RankingStore.kt:115). That proof must outrank a faster region prior.
        val proof = row("http://proved.example/1.m3u8", ok = true, latencyMs = 0L, measuredAt = 5_000L)
        val ranking = rankingOf(
            row("http://region.example/1.m3u8", ok = true, latencyMs = 12L, measuredAt = 900L, origin = RankOrigin.REGION),
            proof,
        )
        assertTrue(RankingEngine.isLocalProof(proof))
        assertEquals(
            listOf("http://proved.example/1.m3u8", "http://region.example/1.m3u8"),
            appliedUrls(ranking),
        )
    }

    @Test
    fun twoLocalProofsKeepTheirOriginalOrder() {
        // Tie-break = incoming order, never lexicographic: the alphabetically
        // later URL comes first because it was listed first.
        val ranking = rankingOf(
            row("http://z.example/1.m3u8", ok = true, latencyMs = 0L, measuredAt = 5_000L),
            row("http://a.example/1.m3u8", ok = true, latencyMs = 0L, measuredAt = 5_000L),
        )
        assertEquals(
            listOf("http://z.example/1.m3u8", "http://a.example/1.m3u8"),
            appliedUrls(ranking),
        )
    }

    @Test
    fun threeKeyCombinationAndTiesAreDeterministic() {
        val rows = listOf(
            row("http://unranked.example/1.m3u8", ok = false, latencyMs = 0L, measuredAt = 0L),
            row("http://proof-slow.example/1.m3u8", ok = true, latencyMs = 700L, measuredAt = 800L, origin = RankOrigin.LOCAL),
            row("http://alive-slow.example/1.m3u8", ok = true, latencyMs = 200L, measuredAt = 800L, origin = RankOrigin.REGION),
            row("http://proof-fast.example/1.m3u8", ok = true, latencyMs = 100L, measuredAt = 800L, origin = RankOrigin.LOCAL),
            row("http://alive-fast.example/1.m3u8", ok = true, latencyMs = 50L, measuredAt = 800L, origin = RankOrigin.REGION),
            row("http://dead.example/1.m3u8", ok = false, latencyMs = 5L, measuredAt = 800L, origin = RankOrigin.LOCAL),
        )
        val expected = listOf(
            "http://proof-fast.example/1.m3u8",
            "http://proof-slow.example/1.m3u8",
            "http://alive-fast.example/1.m3u8",
            "http://alive-slow.example/1.m3u8",
            "http://dead.example/1.m3u8",
            "http://unranked.example/1.m3u8",
        )
        val ch = channel(*rows.map { it.url }.toTypedArray())
        val ranking = rankingOf(*rows.toTypedArray())
        repeat(3) {
            assertEquals(expected, appliedUrls(ranking))
        }
        // Input order must not matter: the comparator is total, not stable-only.
        val shuffled = channel(*rows.reversed().map { it.url }.toTypedArray())
        assertEquals(
            expected,
            RankingEngine.applyChannel(shuffled, rankingOf(*rows.reversed().toTypedArray()))
                .urls.map { it.url },
        )
        assertEquals(1, RankingEngine.applyChannel(ch, ranking).urls.first().rank)
    }

    @Test
    fun regionPriorIsNeverLocalProof() {
        assertFalse(
            RankingEngine.isLocalProof(
                row("http://r.example/1.m3u8", ok = true, latencyMs = 10L, measuredAt = 9L, origin = RankOrigin.REGION),
            ),
        )
        assertFalse(RankingEngine.isLocalProof(null))
        // A failed probe clears the proof even when the row keeps an old local
        // latency sample: the newest local outcome says "not playable".
        assertFalse(
            RankingEngine.isLocalProof(
                row("http://l.example/1.m3u8", ok = false, latencyMs = 10L, measuredAt = 9L, origin = RankOrigin.LOCAL),
            ),
        )
        assertTrue(
            RankingEngine.isLocalProof(
                row("http://l.example/1.m3u8", ok = true, latencyMs = 10L, measuredAt = 9L, origin = RankOrigin.NONE),
            ),
        )
    }
}
