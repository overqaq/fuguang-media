package com.fanqie.media.iptv

import com.fanqie.media.core.CoreConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fix3 supplement gate: one first-frame window per source, so a probe-pass /
 * play-fail candidate costs 8s, not 3x8s before the next source is tried.
 */
class FirstFrameFailoverPolicyTest {
    @Test
    fun oneEightSecondWindowPerSource() {
        assertEquals(1, FirstFrameFailoverPolicy.attemptsPerSource())
        assertEquals(8_000L, FirstFrameFailoverPolicy.timeoutMs)
        assertEquals(
            CoreConstants.PLAYBACK_FIRST_FRAME_TIMEOUT_MS,
            FirstFrameFailoverPolicy.timeoutMs,
        )
        // Same 8s口径 as the mid-play stall guard.
        assertEquals(FirstFrameFailoverPolicy.timeoutMs, CoreConstants.STALL_BUFFERING_TIMEOUT_MS)
        println(
            "FIRST_FRAME_POLICY attempts_per_source=${FirstFrameFailoverPolicy.attemptsPerSource()} " +
                "timeout_ms=${FirstFrameFailoverPolicy.timeoutMs}",
        )
    }

    @Test
    fun timeoutAfterOneAttemptSwitchesSource() {
        assertTrue(FirstFrameFailoverPolicy.shouldSwitchSource(FirstFrameOutcome.TIMEOUT, 1))
        assertTrue(FirstFrameFailoverPolicy.shouldSwitchSource(FirstFrameOutcome.ERROR, 1))
        assertFalse(FirstFrameFailoverPolicy.shouldSwitchSource(FirstFrameOutcome.PAINTED, 1))
        assertFalse("a pending first attempt is not a failover yet", FirstFrameFailoverPolicy.shouldSwitchSource(FirstFrameOutcome.TIMEOUT, 0))
        println("FIRST_FRAME_DECISION timeout_1=failover painted=keep")
    }

    @Test
    fun worstCaseWaitIsEightSecondsPerSourceNotTwentyFour() {
        // Old loop: FAILURE_THRESHOLD attempts per source, 8s each.
        val legacyThreeSources = 3L * CoreConstants.FAILURE_THRESHOLD *
            CoreConstants.PLAYBACK_FIRST_FRAME_TIMEOUT_MS
        assertEquals(72_000L, legacyThreeSources)
        assertEquals(24_000L, FirstFrameFailoverPolicy.worstCaseWaitMs(3))
        assertEquals(8_000L, FirstFrameFailoverPolicy.worstCaseWaitMs(1))
        assertEquals(0L, FirstFrameFailoverPolicy.worstCaseWaitMs(0))
        println(
            "FIRST_FRAME_BUDGET new_3_sources_ms=${FirstFrameFailoverPolicy.worstCaseWaitMs(3)} " +
                "legacy_3_sources_ms=$legacyThreeSources",
        )
    }
}
