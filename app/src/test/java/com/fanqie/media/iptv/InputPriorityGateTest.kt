package com.fanqie.media.iptv

import com.fanqie.media.core.CoreConstants
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputPriorityGateTest {
    @Test
    fun capDropsDuringInputAndRecoversAfterQuiet() {
        var now = 1_000L
        val gate = InputPriorityGate(clock = { now }, quietMs = 500L, floor = 2)
        assertFalse(gate.isBusy())
        assertEquals(12, gate.concurrencyCap(12))

        gate.notifyInput()
        assertTrue(gate.isBusy())
        assertEquals(2, gate.concurrencyCap(12))
        assertEquals(2, gate.concurrencyCap(3))

        now += 499L
        assertTrue(gate.isBusy())
        now += 1L
        assertFalse(gate.isBusy())
        assertEquals(12, gate.concurrencyCap(12))
    }

    @Test
    fun queuedProbesParkDuringInputAndRunAfterwards() = runTest {
        var now = 1_000L
        val gate = InputPriorityGate(clock = { now }, quietMs = 500L, floor = 2)
        gate.notifyInput()
        val completed = mutableListOf<Int>()
        repeat(3) { index ->
            launch {
                gate.withProbeSlot(12) { completed += index }
            }
        }
        runCurrent()
        // Only the floor may hold a slot while input is active, and none of
        // those parked probes entered the network block yet.
        assertEquals(2, gate.activeProbes())
        assertTrue(completed.isEmpty())

        now += 501L
        advanceUntilIdle()
        assertEquals(3, completed.size)
        assertEquals(0, gate.activeProbes())
    }

    @Test
    fun permitQueueWaitDuringInputIsCounted() = runTest {
        // Fix2 defect: only awaitIdle() was counted, so a probe that lost the
        // reduced-cap race and sat in the permit polling loop reported 0.
        val gate = InputPriorityGate(
            clock = { testScheduler.currentTime },
            quietMs = 500L,
            floor = 1,
        )
        gate.notifyInput()
        launch {
            gate.withProbeSlot(1) {
                // Hold the only permit past the input quiet window so the
                // second probe has to queue for it.
                delay(1_000L)
            }
        }
        runCurrent()
        assertEquals(1, gate.activeProbes())
        launch { gate.withProbeSlot(1) { } }
        runCurrent()
        assertEquals(1, gate.activeProbes())
        advanceUntilIdle()
        assertTrue("permit-queue parking must be positive, got ${gate.parkedMs()}", gate.parkedMs() > 0L)
        assertTrue("permit segment must be positive", gate.parkedPermitMs() > 0L)
        assertTrue("idle segment must be positive", gate.parkedIdleMs() > 0L)
        assertEquals(gate.parkedPermitMs() + gate.parkedIdleMs(), gate.parkedMs())
    }

    @Test
    fun permitQueueWithoutInputCountsZero() = runTest {
        val gate = InputPriorityGate(
            clock = { testScheduler.currentTime },
            quietMs = 500L,
            floor = 1,
        )
        launch { gate.withProbeSlot(1) { delay(100L) } }
        runCurrent()
        launch { gate.withProbeSlot(1) { } }
        advanceUntilIdle()
        // The permit was queued, but no key/touch/scroll arrived.
        assertEquals(0L, gate.parkedMs())
        assertEquals(0L, gate.parkedPermitMs())
        assertEquals(0L, gate.parkedIdleMs())
    }

    @Test
    fun inputWithoutScanCountsZero() {
        var now = 1_000L
        val gate = InputPriorityGate(clock = { now }, quietMs = 500L, floor = 2)
        gate.notifyInput()
        now += 5_000L
        assertEquals(0L, gate.parkedMs())
        assertEquals(0L, gate.parkedPermitMs())
        assertEquals(0L, gate.parkedIdleMs())
    }

    @Test
    fun probeYieldConstantsMatchTaskbook() {
        assertEquals(500L, CoreConstants.INPUT_PRIORITY_QUIET_MS)
        assertEquals(2, CoreConstants.INPUT_PRIORITY_PROBE_FLOOR)
    }
}
