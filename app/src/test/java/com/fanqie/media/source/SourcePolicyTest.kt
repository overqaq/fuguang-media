package com.fanqie.media.source

import com.fanqie.media.iptv.StreamUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Freeze semantics from the 2026-12-07 contract: relative elapsedRealtime only,
 * missing fields mean alive, and the manual path must never be blocked.
 */
class SourcePolicyTest {

    private val fetchedAt = 100_000L
    private val hour = 3_600_000L

    private fun stream(url: String) = StreamUrl(url = url, source = "test")

    private fun entry(
        url: String,
        state: SourceState,
        retryAfterMs: Long = 0L,
        retryAt: Long = 0L,
        sourceId: String = "src-" + url.hashCode(),
        median: Long = 0L,
        samples: Int = 0,
    ) = SourceEntry(
        sourceId = sourceId,
        url = url,
        state = state,
        retryAfterMs = retryAfterMs,
        retryAt = retryAt,
        regionMedianMs = median,
        sampleCount = samples,
    )

    private fun policy(vararg entries: SourceEntry) = SourcePolicy("20261209", fetchedAt, entries.toList())

    @Test
    fun activeFrozenIsSkippedInAutoSelection() {
        val frozen = "http://frozen.example/1.m3u8"
        val alive = "http://alive.example/1.m3u8"
        val p = policy(
            entry(frozen, SourceState.FROZEN, retryAfterMs = hour),
            entry(alive, SourceState.ALIVE),
        )
        val ordered = p.autoCandidates(listOf(stream(frozen), stream(alive)), fetchedAt + 1_000L)

        assertEquals(listOf(alive), ordered.map { it.url })
        assertTrue(p.isActivelyFrozen(frozen, fetchedAt + 1_000L))
        assertFalse(p.isActivelyFrozen(alive, fetchedAt + 1_000L))
    }

    @Test
    fun freezeExpiresExactlyAtRetryAfter() {
        val url = "http://frozen.example/1.m3u8"
        val p = policy(entry(url, SourceState.FROZEN, retryAfterMs = hour))

        assertTrue(p.isActivelyFrozen(url, fetchedAt + hour - 1))
        assertEquals(SourceState.ALIVE, p.stateOf(url, fetchedAt + hour))
        assertEquals(SourceState.ALIVE, p.stateOf(url, fetchedAt + hour + 5_000L))
    }

    @Test
    fun retryAtIsIgnoredForTheDecision() {
        val url = "http://frozen.example/1.m3u8"
        // retryAt is far in the future, but retryAfterMs says 1s: elapsed wins.
        val farFuture = policy(
            entry(url, SourceState.FROZEN, retryAfterMs = 1_000L, retryAt = Long.MAX_VALUE / 2),
        )
        assertEquals(SourceState.ALIVE, farFuture.stateOf(url, fetchedAt + 1_000L))

        // retryAt in the past does not thaw an active relative freeze.
        val past = policy(
            entry(url, SourceState.FROZEN, retryAfterMs = hour, retryAt = 1L),
        )
        assertEquals(SourceState.FROZEN, past.stateOf(url, fetchedAt + 1_000L))
    }

    @Test
    fun hugeRetryAfterIsClampedToSixHours() {
        val url = "http://frozen.example/1.m3u8"
        val p = policy(entry(url, SourceState.FROZEN, retryAfterMs = Long.MAX_VALUE))
        val cap = SourceContract.MAX_FREEZE_MS

        assertTrue(p.isActivelyFrozen(url, fetchedAt + cap - 1))
        assertEquals(SourceState.ALIVE, p.stateOf(url, fetchedAt + cap))
    }

    @Test
    fun negativeRetryAfterIsTreatedAsAlive() {
        val url = "http://frozen.example/1.m3u8"
        val p = policy(entry(url, SourceState.FROZEN, retryAfterMs = -4_000L))
        assertEquals(SourceState.ALIVE, p.stateOf(url, fetchedAt + 1_000L))
    }

    @Test
    fun crossBootAnchorIsInvalidEvenWhenNowIsGreaterThanFetched() {
        val url = "http://frozen.example/1.m3u8"
        val p = SourcePolicy(
            version = "20261209",
            fetchedElapsedMs = 10_000L,
            entries = listOf(entry(url, SourceState.FROZEN, retryAfterMs = 6 * hour)),
            bootMarker = "boot-A",
            currentBootMarker = "boot-B",
        )
        // Same numeric relationship as the old-boot anchor: now (20s) > fetched
        // (10s), which used to look like a valid same-boot countdown.
        assertEquals(SourceState.ALIVE, p.stateOf(url, 20_000L))

        val sameBoot = SourcePolicy(
            version = "20261209",
            fetchedElapsedMs = 10_000L,
            entries = listOf(entry(url, SourceState.FROZEN, retryAfterMs = 6 * hour)),
            bootMarker = "boot-A",
            currentBootMarker = "boot-A",
        )
        assertEquals(SourceState.FROZEN, sameBoot.stateOf(url, 20_000L))
    }

    @Test
    fun frozenWithoutRetryAfterIsAliveForDefensiveCompatibility() {
        val url = "http://frozen.example/1.m3u8"
        val p = policy(entry(url, SourceState.FROZEN, retryAfterMs = 0L))
        assertEquals(SourceState.ALIVE, p.stateOf(url, fetchedAt + 1_000L))
    }

    @Test
    fun cachedAnchorFromAnotherBootExpiresInsteadOfFreezingForever() {
        val url = "http://frozen.example/1.m3u8"
        val p = policy(entry(url, SourceState.FROZEN, retryAfterMs = 6 * hour))
        // Reboot: elapsedRealtime restarted, now < fetch anchor.
        assertEquals(SourceState.ALIVE, p.stateOf(url, 5_000L))
    }

    @Test
    fun deadStaysAtTailWhenAnAliveAlternativeExists() {
        val dead = "http://dead.example/1.m3u8"
        val alive = "http://alive.example/1.m3u8"
        val p = policy(
            entry(dead, SourceState.DEAD),
            entry(alive, SourceState.ALIVE),
        )
        // Owner ruling 2026-12-09: DEAD is advice. It is never dropped while a
        // URL exists; it is only ordered after the alive row.
        assertEquals(
            listOf(alive, dead),
            p.autoCandidates(listOf(stream(dead), stream(alive)), fetchedAt).map { it.url },
        )
    }

    @Test
    fun deadIsTriedBeforeAnActiveFrozenWhenNeitherIsAlive() {
        val dead = "http://dead.example/1.m3u8"
        val frozen = "http://frozen.example/1.m3u8"
        val p = policy(
            entry(dead, SourceState.DEAD),
            entry(frozen, SourceState.FROZEN, retryAfterMs = hour),
        )
        // Frozen is a hard skip while active; DEAD is still attemptable, so it
        // must not inherit the old "no candidate" behavior.
        assertEquals(
            listOf(dead),
            p.autoCandidates(listOf(stream(dead), stream(frozen)), fetchedAt + 1_000L)
                .map { it.url },
        )
    }

    @Test
    fun frozenExpiryReentersTheAliveGroup() {
        val frozen = "http://frozen.example/1.m3u8"
        val alive = "http://alive.example/1.m3u8"
        val p = policy(
            entry(frozen, SourceState.FROZEN, retryAfterMs = hour),
            entry(alive, SourceState.ALIVE),
        )
        // Before expiry: frozen is skipped, alive only.
        assertEquals(
            listOf(alive),
            p.autoCandidates(listOf(stream(frozen), stream(alive)), fetchedAt + hour - 1)
                .map { it.url },
        )
        // Exactly at retryAfterMs: frozen is automatically eligible again.
        assertEquals(
            listOf(frozen, alive),
            p.autoCandidates(listOf(stream(frozen), stream(alive)), fetchedAt + hour)
                .map { it.url },
        )
    }

    @Test
    fun locallyRevivedDeadLeavesTheTailWithoutHidingOtherDeadRows() {
        val revived = "http://dead-ok.example/1.m3u8"
        val stillDead = "http://dead-no.example/1.m3u8"
        val alive = "http://alive.example/1.m3u8"
        val base = policy(
            entry(revived, SourceState.DEAD),
            entry(stillDead, SourceState.DEAD),
            entry(alive, SourceState.ALIVE),
        )
        val p = base.withLocallyAlive(setOf(revived))
        assertEquals(
            listOf(revived, alive, stillDead),
            p.autoCandidates(
                listOf(stream(revived), stream(stillDead), stream(alive)),
                fetchedAt,
            ).map { it.url },
        )
        assertTrue(p.isLocallyRevived(revived))
        assertFalse(p.isLocallyRevived(stillDead))
    }

    @Test
    fun allFrozenFallsBackToFrozenInsteadOfNoCandidate() {
        val a = "http://a.example/1.m3u8"
        val b = "http://b.example/1.m3u8"
        val p = policy(
            entry(a, SourceState.FROZEN, retryAfterMs = hour),
            entry(b, SourceState.FROZEN, retryAfterMs = hour),
        )
        assertEquals(
            listOf(a, b),
            p.autoCandidates(listOf(stream(a), stream(b)), fetchedAt + 1_000L).map { it.url },
        )
    }

    @Test
    fun allDeadStillReturnsEveryCandidateForTheAttemptGate() {
        val a = "http://a.example/1.m3u8"
        val b = "http://b.example/1.m3u8"
        val p = policy(entry(a, SourceState.DEAD), entry(b, SourceState.DEAD))
        // The channel must never become "no source": the coordinator's
        // DeadSourcePolicy then spends at most one attempt per switch.
        assertEquals(
            listOf(a, b),
            p.autoCandidates(listOf(stream(a), stream(b)), fetchedAt).map { it.url },
        )
    }

    @Test
    fun manualBypassKeepsFrozenSourceFirst() {
        val frozen = "http://frozen.example/1.m3u8"
        val alive = "http://alive.example/1.m3u8"
        val p = policy(
            entry(frozen, SourceState.FROZEN, retryAfterMs = hour),
            entry(alive, SourceState.ALIVE),
        )
        val manual = SourceSelection.order(
            listOf(stream(frozen), stream(alive)),
            p,
            fetchedAt + 1_000L,
            bypass = SourceSelection.bypassesFreeze(
                requestGeneration = 1L,
                bypassGeneration = 1L,
                channelId = "cctv1",
                bypassChannelId = "cctv1",
            ),
        )
        assertEquals(listOf(frozen, alive), manual.map { it.url })
    }

    @Test
    fun manualChannelFailureThenAutoSwitchEatsFreeze() {
        assertFalse(
            SourceSelection.bypassesFreeze(
                requestGeneration = 7L,
                bypassGeneration = 7L,
                channelId = "cctv2",
                bypassChannelId = "cctv1",
            ),
        )
        assertFalse(
            SourceSelection.bypassesFreeze(
                requestGeneration = 8L,
                bypassGeneration = 7L,
                channelId = "cctv1",
                bypassChannelId = "cctv1",
            ),
        )
        assertFalse(
            SourceSelection.bypassesFreeze(
                requestGeneration = 7L,
                bypassGeneration = 7L,
                channelId = "cctv1",
                bypassChannelId = null,
            ),
        )
        assertTrue(
            SourceSelection.bypassesFreeze(
                requestGeneration = 7L,
                bypassGeneration = 7L,
                channelId = "cctv1",
                bypassChannelId = "cctv1",
            ),
        )
    }

    @Test
    fun unknownUrlAndEmptyPolicyStayAlive() {
        val url = "http://unknown.example/1.m3u8"
        assertEquals(SourceState.ALIVE, SourcePolicy.NONE.stateOf(url, 1L))
        assertEquals(SourceState.ALIVE, policy().stateOf(url, 1L))
        assertEquals(
            listOf(url),
            SourcePolicy.NONE.autoCandidates(listOf(stream(url)), 1L).map { it.url },
        )
    }

    @Test
    fun degradedStaysAfterAliveAndBeforeDead() {
        val alive = "http://alive.example/a.m3u8"
        val degraded = "http://degraded.example/b.m3u8"
        val dead = "http://dead.example/c.m3u8"
        val p = policy(
            entry(dead, SourceState.DEAD),
            entry(degraded, SourceState.DEGRADED),
            entry(alive, SourceState.ALIVE),
        )
        val ordered = p.autoCandidates(
            listOf(stream(dead), stream(degraded), stream(alive)),
            fetchedAt + 1_000L,
        )

        assertEquals(listOf(alive, degraded, dead), ordered.map { it.url })
    }

    @Test
    fun degradedIsCandidateEvenWhenNoAliveRowAndFrozenIsStillSkipped() {
        val degraded = "http://degraded.example/a.m3u8"
        val dead = "http://dead.example/b.m3u8"
        val frozen = "http://frozen.example/c.m3u8"
        val p = policy(
            entry(frozen, SourceState.FROZEN, retryAfterMs = hour),
            entry(dead, SourceState.DEAD),
            entry(degraded, SourceState.DEGRADED, retryAfterMs = 3 * hour),
        )
        val ordered = p.autoCandidates(
            listOf(stream(frozen), stream(dead), stream(degraded)),
            fetchedAt + 1_000L,
        )

        // DEGRADED never freezes even with retryAfterMs; it joins the tail.
        assertEquals(listOf(degraded, dead), ordered.map { it.url })
        assertEquals(SourceState.DEGRADED, p.stateOf(degraded, fetchedAt + 1_000L))
        assertEquals(listOf(degraded), p.degradedUrls(ordered, fetchedAt + 1_000L))
        assertFalse(p.isActivelyFrozen(degraded, fetchedAt + 1_000L))
    }

    @Test
    fun locallyRevivedDegradedLeavesTheTail() {
        val degraded = "http://degraded.example/a.m3u8"
        val dead = "http://dead.example/b.m3u8"
        val p = policy(
            entry(degraded, SourceState.DEGRADED),
            entry(dead, SourceState.DEAD),
        ).withLocallyAlive(setOf(degraded))

        assertTrue(p.isLocallyRevived(degraded))
        assertNull(p.advisedState(degraded, fetchedAt))
        val ordered = p.autoCandidates(
            listOf(stream(degraded), stream(dead)),
            fetchedAt,
        )
        // Local proof promotes DEGRADED above the still-advised DEAD row.
        assertEquals(listOf(degraded, dead), ordered.map { it.url })
        assertEquals(SourceState.DEAD, p.advisedState(dead, fetchedAt))
    }

    @Test
    fun advisedStateOnlyExposesDeadOrDegraded() {
        val alive = "http://alive.example/a.m3u8"
        val frozen = "http://frozen.example/b.m3u8"
        val degraded = "http://degraded.example/c.m3u8"
        val dead = "http://dead.example/d.m3u8"
        val p = policy(
            entry(alive, SourceState.ALIVE),
            entry(frozen, SourceState.FROZEN, retryAfterMs = hour),
            entry(degraded, SourceState.DEGRADED),
            entry(dead, SourceState.DEAD),
        )

        assertNull(p.advisedState(alive, fetchedAt))
        assertNull(p.advisedState(frozen, fetchedAt))
        assertEquals(SourceState.DEGRADED, p.advisedState(degraded, fetchedAt))
        assertEquals(SourceState.DEAD, p.advisedState(dead, fetchedAt))
        assertNull(p.advisedState("http://unknown.example/x.m3u8", fetchedAt))
    }

    @Test
    fun mappingAndMetadataKeepServerMedianOutOfLatency() {
        val url = "http://a.example/1.m3u8"
        val p = policy(
            entry(
                url,
                SourceState.ALIVE,
                sourceId = "src-a",
                median = 138L,
                samples = 17,
            ),
        )
        assertEquals("src-a", p.sourceId(url))
        val meta = p.metaByUrl().getValue(url)
        assertEquals("src-a", meta.sourceId)
        assertEquals(138L, meta.regionMedianMs)
        assertEquals(17, meta.samples)
        // The registry row carries no local latency at all.
        assertEquals(138L, p.entry(url)?.regionMedianMs)
    }
}
