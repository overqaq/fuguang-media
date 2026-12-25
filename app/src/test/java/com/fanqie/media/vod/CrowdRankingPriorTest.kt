package com.fanqie.media.vod

import com.fanqie.media.core.BreakerState
import com.fanqie.media.crowd.CrowdPayload
import com.fanqie.media.crowd.CrowdRanking
import com.fanqie.media.crowd.CrowdRankingItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Item 12 ordering contract: the crowd board is a **prior only**. A source this
 * device has measured keeps its own number and therefore its own order; the
 * board value is consulted only for sources with no local measurement; no board
 * (offline / empty) must reproduce the pre-existing local-only order exactly.
 */
class CrowdRankingPriorTest {

    @Before
    fun setUp() {
        VodLatencyRegistry.clear()
    }

    @After
    fun tearDown() {
        VodLatencyRegistry.clear()
    }

    private fun source(id: String) = VodSourceConfig(
        id = id,
        name = id,
        apiBase = "https://$id.example.com/api.php/provide/vod/",
    )

    private fun row(id: String, startsOk: Int = 0, probes: Int = 0) = VodSourceRow(
        id = id,
        name = id,
        host = id,
        enabled = true,
        latencyMs = 0L,
        mediaLatencyMs = 0L,
        healthScore = 0.7,
        hitRate = 1.0,
        hits = probes,
        probes = probes,
        startsOk = startsOk,
        starts = startsOk,
        breakerState = BreakerState.CLOSED,
    )

    // --- ranking payload ----------------------------------------------------

    @Test
    fun rankingPayloadKeepsMedianAndSampleCount() {
        val body = """
            {"region":{"province":"江苏","carrier":"telecom"},"generatedAt":1796600000,
             "items":[{"sourceId":"src-modu","medianMs":138.5,"sampleCount":17},
                      {"sourceId":"src-jinying","medianMs":420,"samples":6}]}
        """.trimIndent()
        val ranking = CrowdPayload.parseRanking(body)
        assertNotNull(ranking)
        ranking!!
        assertEquals("江苏", ranking.province)
        assertEquals("telecom", ranking.carrier)
        assertEquals(1_796_600_000L, ranking.generatedAt)
        assertEquals(2, ranking.items.size)
        // 138.5 rounds to the nearest millisecond; both count spellings parse.
        assertEquals(139L, ranking.medianMs("src-modu"))
        assertEquals(17, ranking.items[0].samples)
        assertEquals(420L, ranking.medianMs("src-jinying"))
        assertEquals(6, ranking.items[1].samples)
        assertNull(ranking.medianMs("src-unknown"))
    }

    @Test
    fun emptyBoardIsAValidAnswerAndUnparseableBodyIsNot() {
        val empty = CrowdPayload.parseRanking(
            """{"region":{"province":"unknown","carrier":"unknown"},"generatedAt":1,"items":[]}""",
        )
        assertNotNull(empty)
        assertTrue(empty!!.items.isEmpty())
        assertNull(CrowdPayload.parseRanking("<html>502 Bad Gateway</html>"))
        assertNull(CrowdPayload.parseRanking(""))
    }

    @Test
    fun cachedRankingRoundTrips() {
        val ranking = CrowdRanking(
            generatedAt = 1_796_600_000L,
            province = "江苏",
            carrier = "telecom",
            items = listOf(CrowdRankingItem("src-modu", 138, 7)),
        )
        val restored = CrowdPayload.parseRanking(CrowdPayload.encodeRanking(ranking))
        assertEquals(ranking, restored)
    }

    // --- ordering -----------------------------------------------------------

    @Test
    fun boardPriorOrdersOnlySourcesWithoutALocalMeasurement() {
        val sources = listOf(source("src-a"), source("src-b"), source("src-c"))
        val rows = mapOf(
            "src-a" to row("src-a", startsOk = 1),
            "src-b" to row("src-b", startsOk = 9),
            "src-c" to row("src-c", startsOk = 0),
        )
        val candidates = VodCandidates.build(
            sources = sources,
            rows = rows,
            isEnabled = { true },
            breakerState = { BreakerState.CLOSED },
            prior = { id -> mapOf("src-a" to 200L, "src-b" to 500L)[id] },
        )
        val ordered = VodPlaybackResolver.rank(candidates).map { it.id }
        // Nothing measured locally: the board median decides, not startsOk.
        assertEquals(listOf("src-a", "src-b", "src-c"), ordered)
    }

    @Test
    fun aLocalMeasurementOverridesTheBoardEvenWhenItIsSlower() {
        val sources = listOf(source("src-a"), source("src-b"))
        val rows = mapOf("src-a" to row("src-a"), "src-b" to row("src-b"))
        // This device measured src-b at 1.2s, while the board says src-b is 90ms
        // and src-a is 400ms (the prior for src-a still applies).
        VodLatencyRegistry.record("src-b", 1_200L)
        val candidates = VodCandidates.build(
            sources = sources,
            rows = rows,
            isEnabled = { true },
            breakerState = { BreakerState.CLOSED },
            prior = { id -> mapOf("src-a" to 400L, "src-b" to 90L)[id] },
        )
        val byId = candidates.associateBy { it.id }
        assertEquals(400L, byId["src-a"]!!.priorLatencyMs)
        assertNull("a measured source must not keep a board prior", byId["src-b"]!!.priorLatencyMs)
        assertEquals(1_200L, byId["src-b"]!!.mediaLatencyMs)
        // Tier 0 (measured here) still sorts ahead of tier 1 (prior only).
        assertEquals(
            listOf("src-b", "src-a"),
            VodPlaybackResolver.rank(candidates).map { it.id },
        )
    }

    @Test
    fun withoutABoardTheOrderIsTheOldLocalOnlyOrder() {
        val sources = listOf(source("src-a"), source("src-b"), source("src-c"))
        val rows = mapOf(
            "src-a" to row("src-a", startsOk = 2),
            "src-b" to row("src-b", startsOk = 7),
            "src-c" to row("src-c", startsOk = 0),
        )
        val candidates = VodCandidates.build(
            sources = sources,
            rows = rows,
            isEnabled = { true },
            breakerState = { BreakerState.CLOSED },
            prior = { null },
        )
        // Same chain as before the crowd client: latency (all unknown) ->
        // startsOk desc -> sourceId. Identical to the pre-item-12 behaviour.
        assertEquals(
            listOf("src-b", "src-a", "src-c"),
            VodPlaybackResolver.rank(candidates).map { it.id },
        )
    }

    @Test
    fun anExplicitPickStillBeatsTheBoardButNotALocalMeasurement() {
        val measured = PlaybackCandidate(
            id = "src-measured",
            name = "src-measured",
            enabled = true,
            breakerOpen = false,
            healthScore = 0.7,
            mediaLatencyMs = 900L,
        )
        val priorOnly = PlaybackCandidate(
            id = "src-prior",
            name = "src-prior",
            enabled = true,
            breakerOpen = false,
            healthScore = 0.7,
            priorLatencyMs = 120L,
        )
        val plan = VodPlaybackResolver.rank(listOf(priorOnly, measured))
        assertEquals(listOf("src-measured", "src-prior"), plan.map { it.id })
        // A remembered default that only has a board prior does not displace the
        // locally measured rank1.
        assertEquals(
            listOf("src-measured", "src-prior"),
            VodPlaybackResolver.preferredFirst(plan, priorOnly, explicit = false).map { it.id },
        )
        // A tap on a specific source is still the user's call.
        assertEquals(
            listOf("src-prior", "src-measured"),
            VodPlaybackResolver.preferredFirst(plan, priorOnly, explicit = true).map { it.id },
        )
    }

    @Test
    fun detailFactsUseThePriorOnlyWhileUnmeasured() {
        val sources = listOf(source("src-a"), source("src-b"), source("src-c"))
        val rows = mapOf(
            "src-a" to row("src-a"),
            "src-b" to row("src-b"),
            "src-c" to row("src-c"),
        )
        // src-c is the slowest thing on the board, but this device measured it.
        VodLatencyRegistry.record("src-c", 2_400L)
        val facts = VodCandidates.facts(
            sources = sources,
            rows = rows,
            breakerState = { BreakerState.CLOSED },
            isEnabled = { true },
            prior = { id -> mapOf("src-a" to 300L, "src-b" to 80L)[id] },
        ).sortedWith(VodSourceOrder.FACT_ORDER)
        assertEquals(listOf("src-c", "src-b", "src-a"), facts.map { it.sourceId })
        assertNull(facts[0].priorLatencyMs)
        assertEquals(80L, facts[1].priorLatencyMs)
        assertNull(facts[1].latencyMs)
    }
}
