package com.fanqie.media.crowd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Item 12 upload gates. The consent check is absolute (it must beat every other
 * trigger), and the three flush triggers are measured exactly as written in the
 * task book: queue >= 20 / >= 30 min since the last success with a backlog /
 * app background. Pure JVM, no Android and no clock.
 */
class CrowdFlushPolicyTest {

    private val now = 1_796_600_000_000L
    private val minute = 60_000L

    @Test
    fun noConsentBlocksAnUploadEvenWithAFullQueue() {
        val decision = CrowdFlushPolicy.decide(
            allowed = false,
            pending = 100,
            lastSuccessAtMs = null,
            nowMs = now,
            background = true,
        )
        assertTrue(decision is CrowdFlushDecision.Skip)
        assertEquals(
            CrowdFlushPolicy.REASON_GATE,
            (decision as CrowdFlushDecision.Skip).reason,
        )
    }

    @Test
    fun emptyQueueNeverSends() {
        val decision = CrowdFlushPolicy.decide(
            allowed = true,
            pending = 0,
            lastSuccessAtMs = null,
            nowMs = now,
            background = true,
        )
        assertEquals(
            CrowdFlushDecision.Skip(CrowdFlushPolicy.REASON_EMPTY),
            decision,
        )
    }

    @Test
    fun twentySamplesFlushImmediately() {
        val decision = CrowdFlushPolicy.decide(
            allowed = true,
            pending = CrowdFlushPolicy.BATCH_TARGET,
            lastSuccessAtMs = now - minute,
            nowMs = now,
            background = false,
        )
        assertEquals(CrowdFlushDecision.Send(20), decision)
    }

    @Test
    fun nineteenSamplesInsideThirtyMinutesWait() {
        val decision = CrowdFlushPolicy.decide(
            allowed = true,
            pending = 19,
            lastSuccessAtMs = now - 29 * minute,
            nowMs = now,
            background = false,
        )
        assertEquals(
            CrowdFlushDecision.Skip(CrowdFlushPolicy.REASON_NOT_DUE),
            decision,
        )
    }

    @Test
    fun thirtyMinutesWithABacklogFlushes() {
        val decision = CrowdFlushPolicy.decide(
            allowed = true,
            pending = 3,
            lastSuccessAtMs = now - 30 * minute,
            nowMs = now,
            background = false,
        )
        assertEquals(CrowdFlushDecision.Send(3), decision)
    }

    @Test
    fun neverUploadedCountsAsLongOverdue() {
        val decision = CrowdFlushPolicy.decide(
            allowed = true,
            pending = 1,
            lastSuccessAtMs = null,
            nowMs = now,
            background = false,
        )
        assertEquals(CrowdFlushDecision.Send(1), decision)
    }

    @Test
    fun backgroundFlushesWhateverIsQueued() {
        val decision = CrowdFlushPolicy.decide(
            allowed = true,
            pending = 2,
            lastSuccessAtMs = now - minute,
            nowMs = now,
            background = true,
        )
        assertEquals(CrowdFlushDecision.Send(2), decision)
    }

    @Test
    fun batchIsCappedAtTheServerLimit() {
        val decision = CrowdFlushPolicy.decide(
            allowed = true,
            pending = 350,
            lastSuccessAtMs = null,
            nowMs = now,
            background = false,
        )
        assertEquals(CrowdFlushDecision.Send(CrowdFlushPolicy.MAX_BATCH), decision)
        // The rest stays queued for the next trigger.
        assertEquals(100, CrowdFlushPolicy.batchSize(350))
    }
}
