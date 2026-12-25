package com.fanqie.media.ui.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Smooth-B ⑩: the fling gate has an explicit velocity threshold and stays in
 * FLINGING until the scroll stops (hysteresis), so the item entrance animation
 * is dropped for the whole fling and restored afterwards. Slow drags/tiny
 * flings keep the animation. These are the reproducible cases the taskbook asks
 * for.
 */
class SmoothBMotionTest {
    @Test
    fun idleKeepsEntranceAnimation() {
        val gate = FlingMotionGate()

        assertEquals(FlingMotionGate.Phase.IDLE, gate.phase)
        assertTrue(gate.shouldAnimateEnter)
    }

    @Test
    fun slowGestureBelowThresholdKeepsEntranceAnimation() {
        val gate = FlingMotionGate(minVelocityPxPerSec = 1_200f)

        val phase = gate.onGestureEnd(velocityPxPerSec = 1_199f)

        assertEquals(FlingMotionGate.Phase.IDLE, phase)
        assertTrue(gate.shouldAnimateEnter)
    }

    @Test
    fun fastFlingAboveThresholdSuppressesEntranceAnimation() {
        val gate = FlingMotionGate(minVelocityPxPerSec = 1_200f)

        val phase = gate.onGestureEnd(velocityPxPerSec = 4_800f)

        assertEquals(FlingMotionGate.Phase.FLINGING, phase)
        assertFalse(gate.shouldAnimateEnter)
    }

    @Test
    fun exactlyAtThresholdSuppressesEntranceAnimation() {
        val gate = FlingMotionGate(minVelocityPxPerSec = 1_200f)

        gate.onGestureEnd(velocityPxPerSec = 1_200f)

        assertEquals(FlingMotionGate.Phase.FLINGING, gate.phase)
        assertFalse(gate.shouldAnimateEnter)
    }

    @Test
    fun upwardFlingAlsoSuppressesEntranceAnimation() {
        val gate = FlingMotionGate(minVelocityPxPerSec = 1_200f)

        gate.onGestureEnd(velocityPxPerSec = -3_000f)

        assertFalse(gate.shouldAnimateEnter)
    }

    @Test
    fun suppressionPersistsUntilScrollStops() {
        val gate = FlingMotionGate(minVelocityPxPerSec = 1_200f)
        gate.onGestureEnd(velocityPxPerSec = 4_000f)

        // More gesture samples must not clear the fling state; only a stop does.
        gate.onGestureEnd(velocityPxPerSec = 100f)

        assertEquals(FlingMotionGate.Phase.FLINGING, gate.phase)
        assertFalse(gate.shouldAnimateEnter)
    }

    @Test
    fun scrollStopRestoresEntranceAnimation() {
        val gate = FlingMotionGate(minVelocityPxPerSec = 1_200f)
        gate.onGestureEnd(velocityPxPerSec = 4_000f)

        val phase = gate.onScrollStopped()

        assertEquals(FlingMotionGate.Phase.IDLE, phase)
        assertTrue(gate.shouldAnimateEnter)
    }

    @Test
    fun velocityTrackerMeasuresRealLiftSpeed() {
        val tracker = LiftVelocityTracker()
        tracker.addPosition(y = 2_000f, timeMillis = 1_000L)
        tracker.addPosition(y = 1_800f, timeMillis = 1_100L)

        assertEquals(-2_000f, tracker.velocityPxPerSec(), 0.01f)
    }

    @Test
    fun velocityTrackerSmoothsMultipleSamples() {
        val tracker = LiftVelocityTracker()
        tracker.addPosition(y = 2_000f, timeMillis = 1_000L)
        tracker.addPosition(y = 1_800f, timeMillis = 1_100L)
        tracker.addPosition(y = 1_700f, timeMillis = 1_150L)

        // -2000 px/s then -2000 px/s: the smoothed value stays around -2000.
        assertEquals(-2_000f, tracker.velocityPxPerSec(), 1f)
    }

    @Test
    fun velocityTrackerIgnoresStalledSampleGap() {
        val tracker = LiftVelocityTracker()
        tracker.addPosition(y = 2_000f, timeMillis = 1_000L)
        tracker.addPosition(y = 1_000f, timeMillis = 1_500L)

        assertEquals(0f, tracker.velocityPxPerSec(), 0.01f)
    }
}
