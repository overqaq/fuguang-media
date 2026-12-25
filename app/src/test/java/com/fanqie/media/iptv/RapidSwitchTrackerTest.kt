package com.fanqie.media.iptv

import com.fanqie.media.core.ColdStartConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RapidSwitchTrackerTest {
    @Test
    fun firstSwitchIsNeverAggressive() {
        val tracker = RapidSwitchTracker(enabled = true)
        val first = tracker.onUserSwitch(1_000L)
        assertFalse(first.rapid)
        assertEquals(-1L, first.gapMs)
    }

    @Test
    fun hundredMillisecondBurstMarksTapsTwoThroughFive() {
        val tracker = RapidSwitchTracker(enabled = true)
        assertFalse(tracker.onUserSwitch(0L).rapid)
        listOf(100L, 200L, 300L, 400L).forEach { now ->
            val event = tracker.onUserSwitch(now)
            assertTrue("tap at $now must be rapid", event.rapid)
            assertEquals(100L, event.gapMs)
        }
    }

    @Test
    fun windowBoundaryIsInclusiveAndOneMillisecondLaterIsNormal() {
        val tracker = RapidSwitchTracker(
            enabled = true,
            windowMs = ColdStartConfig.RAPID_SWITCH_WINDOW_MS,
        )
        tracker.onUserSwitch(0L)
        val atBoundary = tracker.onUserSwitch(1_500L)
        assertTrue(atBoundary.rapid)
        assertEquals(1_500L, atBoundary.gapMs)

        val outside = tracker.onUserSwitch(3_001L)
        assertFalse(outside.rapid)
        assertEquals(1_501L, outside.gapMs)
    }

    @Test
    fun quietSwitchAfterABurstClearsTheRapidMarker() {
        val tracker = RapidSwitchTracker(enabled = true)
        tracker.onUserSwitch(0L)
        assertTrue(tracker.onUserSwitch(100L).rapid)
        // 1.4s after the previous tap is still inside the 1.5s window.
        assertTrue(tracker.onUserSwitch(1_500L).rapid)
        // 1.6s after the previous tap is a normal single switch again.
        assertFalse(tracker.onUserSwitch(3_100L).rapid)
    }

    @Test
    fun disabledSwitchNeverRunsTheAggressivePath() {
        val tracker = RapidSwitchTracker(enabled = false)
        assertFalse(tracker.onUserSwitch(0L).rapid)
        assertFalse(tracker.onUserSwitch(100L).rapid)
        assertFalse(tracker.onUserSwitch(200L).rapid)
    }

    @Test
    fun disablingAtRuntimeClearsThePreviousSwitch() {
        val tracker = RapidSwitchTracker(enabled = true)
        tracker.onUserSwitch(0L)
        tracker.configure(enabled = false, windowMs = 1_500L)
        assertFalse(tracker.onUserSwitch(100L).rapid)
        tracker.configure(enabled = true, windowMs = 1_500L)
        // First switch after re-enabling has no previous sample.
        assertFalse(tracker.onUserSwitch(200L).rapid)
    }

    @Test
    fun configurableWindowChangesTheDecision() {
        val tracker = RapidSwitchTracker(enabled = true, windowMs = 500L)
        tracker.onUserSwitch(0L)
        assertFalse(tracker.onUserSwitch(600L).rapid)
        tracker.configure(enabled = true, windowMs = 1_000L)
        assertTrue(tracker.onUserSwitch(1_500L).rapid)
    }

    @Test
    fun resetForgetsThePreviousSwitchAcrossSessions() {
        val tracker = RapidSwitchTracker(enabled = true)
        tracker.onUserSwitch(0L)
        assertTrue(tracker.onUserSwitch(100L).rapid)
        tracker.reset()
        assertFalse(tracker.onUserSwitch(200L).rapid)
    }

    @Test
    fun nonMonotonicClockCannotFakeARapidWindow() {
        val tracker = RapidSwitchTracker(enabled = true)
        tracker.onUserSwitch(5_000L)
        val backwards = tracker.onUserSwitch(4_000L)
        assertFalse(backwards.rapid)
        assertEquals(-1L, backwards.gapMs)
    }
}
