package com.fanqie.media.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * §4.4 resolution after the 2026-12-07 ruling: availability gate
 * (`enabled` / breaker / `health_score`), then **user-side measured media
 * latency** ascending, then `startsOk`, then `sourceId`. `priority` must never
 * influence the order again. Pure JVM tests, no network.
 */
class VodPlaybackResolverTest {

    private fun candidate(
        id: String,
        health: Double = 0.7,
        healthMeasured: Boolean = true,
        priority: Int = 0,
        enabled: Boolean = true,
        open: Boolean = false,
        startsOk: Int = 0,
        mediaLatencyMs: Long = Long.MAX_VALUE,
        proxy: Boolean = false,
    ) = PlaybackCandidate(
        id = id,
        name = id,
        priority = priority,
        enabled = enabled,
        breakerOpen = open,
        healthScore = health,
        healthMeasured = healthMeasured,
        startsOk = startsOk,
        mediaLatencyMs = mediaLatencyMs,
        proxyDefault = proxy,
    )

    private fun summary() = MediaSummary(
        stableKey = "stable-1",
        mergeKey = "流浪地球:2019",
        title = "流浪地球",
        year = 2019,
        mediaType = MediaType.MOVIE,
        cover = null,
        rating = null,
        region = null,
        remarks = null,
        sourceCount = 1,
        bestLine = null,
        genres = emptyList(),
    )

    private fun episode(url: String = "https://cdn.example/index.m3u8") = Episode(
        stableKey = "ep-1",
        index = 1,
        name = "HD中字",
        playUrl = url,
        lineRef = LineRef("src-a", "线路1"),
    )

    private fun line(name: String = "线路1") = Line(
        sourceId = "src-a",
        lineName = name,
        episodes = listOf(episode()),
    )

    @Test
    fun openBreakerAndDisabledSourcesNeverEnterThePool() {
        val plan = VodPlaybackResolver.plan(
            listOf(
                candidate("ok", mediaLatencyMs = 300),
                candidate("disabled", enabled = false, mediaLatencyMs = 10),
                candidate("open", open = true, mediaLatencyMs = 20),
            ),
        )
        assertEquals(listOf("ok"), plan.ordered.map { it.id })
    }

    @Test
    fun healthBelowTheAvailabilityGateIsDroppedEvenWhenItIsTheFastest() {
        // hit_rate 0 => health tops out at 0.2, below the 0.30 gate.
        val plan = VodPlaybackResolver.plan(
            listOf(
                candidate("dead-but-fast", health = 0.2, mediaLatencyMs = 50),
                candidate("healthy-slow", health = 0.7, mediaLatencyMs = 900),
            ),
        )
        assertEquals(listOf("healthy-slow"), plan.ordered.map { it.id })
    }

    @Test
    fun anUnprobedSourcePassesTheGateBecauseItHasNoHealthYet() {
        // Before T1 finishes health is 0.0 but nothing was measured: the gate
        // must not empty the page, it only demotes it by unmeasured latency.
        val ranked = VodPlaybackResolver.rank(
            listOf(
                candidate("unprobed", health = 0.0, healthMeasured = false),
                candidate("measured", health = 0.7, mediaLatencyMs = 900),
            ),
        )
        assertEquals(listOf("measured", "unprobed"), ranked.map { it.id })
    }

    @Test
    fun orderingIsMeasuredMediaLatencyFirstNotPriorityOrHealth() {
        // The exact S-A4 failure: modu is priority 100 / healthy but its media
        // latency is the worst in the pool; hongniu is 0.2s and must be rank1.
        val ranked = VodPlaybackResolver.rank(
            listOf(
                candidate("src-modu", health = 0.7, priority = 100, mediaLatencyMs = 7_133),
                candidate("src-jinying", health = 0.7, priority = 95, mediaLatencyMs = 6_828),
                candidate("src-wujin", health = 0.7, priority = 85, mediaLatencyMs = 6_362),
                candidate("src-hongniu", health = 0.5, priority = 90, mediaLatencyMs = 198),
            ),
        )
        assertEquals(
            listOf("src-hongniu", "src-wujin", "src-jinying", "src-modu"),
            ranked.map { it.id },
        )
        assertEquals("src-hongniu", VodPlaybackResolver.plan(ranked).primary?.id)
    }

    @Test
    fun priorityIsIgnoredEvenWhenItIsTheOnlyDifference() {
        val ranked = VodPlaybackResolver.rank(
            listOf(
                candidate("src-high-priority", priority = 100, mediaLatencyMs = 800),
                candidate("src-low-priority", priority = 1, mediaLatencyMs = 800),
            ),
        )
        // Equal latency: startsOk then id decide, never priority.
        assertEquals(listOf("src-high-priority", "src-low-priority"), ranked.map { it.id })

        val byId = VodPlaybackResolver.rank(
            listOf(
                candidate("src-z", priority = 100, mediaLatencyMs = 800),
                candidate("src-a", priority = 1, mediaLatencyMs = 800),
            ),
        )
        assertEquals(listOf("src-a", "src-z"), byId.map { it.id })
    }

    @Test
    fun latencyTiesBreakOnStartsOkThenSourceIdDeterministically() {
        val byStarts = VodPlaybackResolver.rank(
            listOf(
                candidate("src-baidu", startsOk = 3, mediaLatencyMs = 900),
                candidate("src-wujin", startsOk = 10, mediaLatencyMs = 900),
            ),
        )
        assertEquals(listOf("src-wujin", "src-baidu"), byStarts.map { it.id })

        val fullTie = VodPlaybackResolver.rank(
            listOf(
                candidate("src-wujin", startsOk = 3, mediaLatencyMs = 900),
                candidate("src-baidu", startsOk = 3, mediaLatencyMs = 900),
            ),
        )
        assertEquals(listOf("src-baidu", "src-wujin"), fullTie.map { it.id })
    }

    @Test
    fun unmeasuredLatencySortsLast() {
        val ranked = VodPlaybackResolver.rank(
            listOf(
                candidate("unmeasured"),
                candidate("measured", mediaLatencyMs = 6_000),
            ),
        )
        assertEquals(listOf("measured", "unmeasured"), ranked.map { it.id })
    }

    @Test
    fun planTakesAtMostThreeCandidatesInLatencyOrder() {
        val plan = VodPlaybackResolver.plan(
            listOf(
                candidate("src-1", mediaLatencyMs = 500),
                candidate("src-2", mediaLatencyMs = 100),
                candidate("src-3", mediaLatencyMs = 300),
                candidate("src-4", mediaLatencyMs = 200),
                candidate("src-5", mediaLatencyMs = 400),
            ),
        )
        assertEquals(3, plan.size)
        assertEquals("src-2", plan.primary?.id)
        assertEquals(listOf("src-4", "src-3"), plan.alternates.map { it.id })
    }

    @Test
    fun ticketKeepsDirectUrlAndCarriesAlternates() {
        val plan = VodPlaybackResolver.plan(
            listOf(
                candidate("src-a", mediaLatencyMs = 100),
                candidate("src-b", mediaLatencyMs = 200),
            ),
        )
        val ticket = VodPlaybackResolver.buildTicket(
            summary = summary(),
            episode = episode(),
            line = line(),
            candidate = plan.primary!!,
            headers = mapOf("User-Agent" to "ua"),
            pickedAt = 1_000L,
            proxyBase = null,
            alternates = VodPlaybackResolver.alternates(plan.ordered, "src-a"),
        )
        assertEquals("https://cdn.example/index.m3u8", ticket.url)
        assertEquals(VodPlaybackResolver.VIA_DIRECT, ticket.via)
        assertEquals(VodPlaybackResolver.MIME_HLS, ticket.mimeType)
        assertEquals(listOf("src-b"), ticket.alternates.map { it.sourceId })
        assertFalse(ticket.expiredAt(ticket.pickedAt + 1))
        assertTrue(ticket.expiredAt(ticket.pickedAt + VodPlaybackResolver.TICKET_TTL_MS))
    }

    @Test
    fun proxyDefaultRewritesTheUrlOnlyWhenAServerBaseExists() {
        val proxyCandidate = candidate("src-p", health = 0.9, proxy = true)
        val withBase = VodPlaybackResolver.buildTicket(
            summary = summary(),
            episode = episode("https://cdn.example/a.m3u8?token=***"),
            line = line(),
            candidate = proxyCandidate,
            headers = emptyMap(),
            pickedAt = 0L,
            proxyBase = "http://192.168.1.2:8080/",
        )
        assertEquals(VodPlaybackResolver.VIA_PROXIED, withBase.via)
        assertTrue(withBase.url.startsWith("http://192.168.1.2:8080/api/v1/stream?url="))
        assertTrue(withBase.url.contains("proxy=1"))
        assertFalse(withBase.proxySkipped)

        val withoutBase = VodPlaybackResolver.buildTicket(
            summary = summary(),
            episode = episode(),
            line = line(),
            candidate = proxyCandidate,
            headers = emptyMap(),
            pickedAt = 0L,
            proxyBase = null,
        )
        assertEquals(VodPlaybackResolver.VIA_DIRECT, withoutBase.via)
        assertTrue(withoutBase.proxySkipped)
    }

    @Test
    fun switchPlanWalksRank2Rank3ThenStopsAtThreeTries() {
        val plan = (1..3).map { candidate("src-$it", mediaLatencyMs = it * 100L) }
        val first = VodSwitchPlan.next(plan, listOf("src-1"), VodSwitchPlan.REASON_TIMEOUT)!!
        assertEquals("src-1", first.from)
        assertEquals("src-2", first.to)
        assertEquals(2, first.tried)
        assertEquals(
            "SWITCH category=movie from=src-1 to=src-2 reason=startup_timeout tried=2",
            VodSwitchPlan.line("movie", first),
        )

        val second = VodSwitchPlan.next(plan, listOf("src-1", "src-2"), VodSwitchPlan.REASON_ERROR)!!
        assertEquals("src-3", second.to)
        assertEquals(3, second.tried)

        assertNull(VodSwitchPlan.next(plan, listOf("src-1", "src-2", "src-3"), "startup_timeout"))
    }

    @Test
    fun preferredPlanNeverLiftsASlowerSourceOverRank1() {
        val fast = candidate("src-hongniu", mediaLatencyMs = 198)
        val slow = candidate("src-modu", mediaLatencyMs = 7_133)
        val plan = listOf(fast, slow)

        // A remembered/slow P5 default must stay where latency put it.
        assertEquals(
            listOf("src-hongniu", "src-modu"),
            VodPlaybackResolver.preferredFirst(plan, slow).map { it.id },
        )

        // Only an explicit user pick may lead.
        assertEquals(
            listOf("src-modu", "src-hongniu"),
            VodPlaybackResolver.preferredFirst(plan, slow, explicit = true).map { it.id },
        )

        // A source outside the top-3 can lead only with a lower measured latency.
        val faster = candidate("src-faster", mediaLatencyMs = 50)
        assertEquals(
            listOf("src-faster", "src-hongniu", "src-modu"),
            VodPlaybackResolver.preferredFirst(plan, faster).map { it.id },
        )

        // No preference keeps the plan untouched.
        assertEquals(plan, VodPlaybackResolver.preferredFirst(plan, null))
    }

    @Test
    fun mimeTypeMatchesTheSpecMapping() {
        assertEquals(VodPlaybackResolver.MIME_HLS, VodPlaybackResolver.mimeTypeFor("https://x/a.m3u8?k=1"))
        assertEquals(VodPlaybackResolver.MIME_MP4, VodPlaybackResolver.mimeTypeFor("https://x/a.mp4"))
        assertNull(VodPlaybackResolver.mimeTypeFor("https://x/play/123.html"))
    }
}
