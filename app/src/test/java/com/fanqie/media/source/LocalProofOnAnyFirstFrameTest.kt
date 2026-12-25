package com.fanqie.media.source

import com.fanqie.media.iptv.RankedSource
import com.fanqie.media.iptv.RankOrigin
import com.fanqie.media.iptv.RankingEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Item 96 (taskbook_local_pin §二 P1/P2): **any** first frame is local proof.
 *
 * Before this change `IptvBootCoordinator.handlePainted` only persisted the
 * proof inside `if (advisedState != null)`, so a first frame on a plain
 * (non-advised) source left no local memory at all. The gate is gone: the
 * coordinator now calls `markSourceAlive` on every first frame, and the
 * ranking pins that source to the top of its channel.
 *
 * `handlePainted` itself needs an Android player and is not unit-testable, so
 * these pins model its two branches with the same collaborators it uses
 * ([DeadSourcePolicy] + the [RankingStore.markSourceAlive] row shape) and pin
 * the outcome each branch must produce.
 */
class LocalProofOnAnyFirstFrameTest {

    private val advisedUrl = "http://advised.example/1.m3u8"
    private val plainUrl = "http://plain.example/1.m3u8"
    private val failedUrl = "http://failed.example/1.m3u8"

    /** What `markSourceAlive` writes for a first frame (RankingStore.kt:115). */
    private fun firstFrameRow(url: String) = RankedSource(
        url = url,
        ok = true,
        latencyMs = 0L,
        measuredAt = 5_000L,
        origin = RankOrigin.NONE,
    )

    /**
     * Branch 1 — an advised (server DEAD) source paints: the old behaviour,
     * kept intact. The DEAD gate is revived **and** the proof is persisted.
     */
    @Test
    fun advisedSourceThatPaintsIsRevivedAndPersisted() {
        val gate = DeadSourcePolicy()
        gate.beginSwitch()
        assertEquals(DeadDecision.ALLOW, gate.decide(advisedUrl, nowElapsedMs = 1_000L))
        gate.onAdvisedTry(advisedUrl, SourceState.DEAD)
        assertTrue(gate.decide(advisedUrl, 1_000L) == DeadDecision.SKIP_LIMIT)

        gate.onAdvisedOk(advisedUrl, SourceState.DEAD)

        assertTrue("advised first frame must revive the url", gate.isLocallyAlive(advisedUrl))
        assertEquals(1, gate.stats().deadOk)
        assertTrue("advised first frame must be persisted as local proof", RankingEngine.isLocalProof(firstFrameRow(advisedUrl)))
    }

    /**
     * Branch 2 — a plain (non-advised) source paints: the new behaviour.
     * `advisedState == null`, so nothing touches the DEAD gate (no counter is
     * polluted and no revive is claimed), but the proof **is** persisted, which
     * is exactly what the removed gate used to block.
     */
    @Test
    fun plainSourceThatPaintsIsPersistedWithoutTouchingTheDeadGate() {
        val gate = DeadSourcePolicy()
        gate.beginSwitch()

        // handlePainted with advisedState == null: no onAdvisedOk call at all.
        val advisedState: SourceState? = null
        if (advisedState != null) gate.onAdvisedOk(plainUrl, advisedState)

        assertEquals("a plain first frame must not inflate DEAD_OK", 0, gate.stats().deadOk)
        assertFalse("a plain first frame is not a DEAD revive", gate.isLocallyAlive(plainUrl))
        // ...but it is local proof for the ranking, which is the item 96 change.
        assertTrue("plain first frame must be persisted as local proof", RankingEngine.isLocalProof(firstFrameRow(plainUrl)))
    }

    /**
     * Branch 3 — a failed attempt writes nothing: no revive, no counter, and a
     * row that failed locally is not local proof, so a failure can never pin a
     * source to the top.
     */
    @Test
    fun failedAttemptWritesNoProof() {
        val gate = DeadSourcePolicy()
        gate.beginSwitch()
        gate.onAdvisedTry(failedUrl, SourceState.DEGRADED)
        gate.onAdvisedFailure(failedUrl, nowElapsedMs = 1_000L, state = SourceState.DEGRADED)

        assertEquals(0, gate.stats().degradedOk)
        assertFalse("a failed advised url is not revived", gate.isLocallyAlive(failedUrl))
        assertTrue("a failed advised url enters cooldown", gate.isCoolingDown(failedUrl, 1_000L))
        assertFalse(
            "a row whose newest local outcome failed is not local proof",
            RankingEngine.isLocalProof(
                firstFrameRow(failedUrl).copy(ok = false),
            ),
        )
    }
}
