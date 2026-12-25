package com.fanqie.media.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CircuitBreakerTest {
    private var now = 1_000_000L
    private lateinit var breaker: CircuitBreaker

    @Before
    fun setUp() {
        now = 1_000_000L
        breaker = CircuitBreaker(clock = { now })
    }

    @Test
    fun twoFailuresKeepBreakerClosed() {
        breaker.onFailure()
        breaker.onFailure()
        assertEquals(BreakerState.CLOSED, breaker.state)
        assertEquals(2, breaker.consecutiveFailures)
        assertTrue(breaker.isAvailable())
    }

    @Test
    fun threeConsecutiveFailuresOpenTheBreaker() {
        repeat(2) { breaker.onFailure() }
        assertEquals(BreakerState.CLOSED, breaker.state)
        breaker.onFailure()
        assertEquals(BreakerState.OPEN, breaker.state)
        assertTrue(breaker.isOpen())
        assertFalse(breaker.isAvailable())
        assertEquals(3, breaker.consecutiveFailures)
    }

    @Test
    fun cooldownIsExactlySixHundredThousandMillis() {
        repeat(3) { breaker.onFailure() }
        assertEquals(CoreConstants.COOLDOWN_MILLIS, breaker.openUntilMs - now)
        assertEquals(600_000L, breaker.openUntilMs - now)
        assertEquals(600_000L, CoreConstants.COOLDOWN_MILLIS)
    }

    @Test
    fun halfOpenAdmitsExactlyOneProbe() {
        repeat(3) { breaker.onFailure() }
        now += CoreConstants.COOLDOWN_MILLIS - 1
        assertEquals(BreakerState.OPEN, breaker.state)
        assertFalse(breaker.tryAcquireProbe())

        now += 1
        assertEquals(BreakerState.HALF_OPEN, breaker.state)
        assertTrue(breaker.tryAcquireProbe())
        assertFalse(breaker.tryAcquireProbe())
        assertTrue(breaker.hasProbeInFlight())
    }

    @Test
    fun successfulProbeClosesTheBreaker() {
        repeat(3) { breaker.onFailure() }
        now += CoreConstants.COOLDOWN_MILLIS
        assertTrue(breaker.tryAcquireProbe())
        breaker.onSuccess()
        assertEquals(BreakerState.CLOSED, breaker.state)
        assertEquals(0, breaker.consecutiveFailures)
        assertEquals(0L, breaker.openUntilMs)
        assertFalse(breaker.hasProbeInFlight())
    }

    @Test
    fun failedProbeReopensTheBreaker() {
        repeat(3) { breaker.onFailure() }
        now += CoreConstants.COOLDOWN_MILLIS
        assertTrue(breaker.tryAcquireProbe())
        val reopenedAt = now
        val state = breaker.onFailure()
        assertEquals(BreakerState.OPEN, state)
        assertEquals(BreakerState.OPEN, breaker.state)
        assertEquals(reopenedAt + CoreConstants.COOLDOWN_MILLIS, breaker.openUntilMs)
        assertEquals(3, breaker.consecutiveFailures)
    }

    @Test
    fun decidedConstantsArePrintedVerbatim() {
        val line = CoreConstants.breakerParamsLine()
        println(line)
        assertEquals("breaker_params failure_threshold=3 cooldown_millis=600000 half_open_probes=1", line)
        assertEquals(3, CoreConstants.FAILURE_THRESHOLD)
        assertEquals(600_000L, CoreConstants.COOLDOWN_MILLIS)
        assertEquals(1, CoreConstants.HALF_OPEN_PROBES)
    }
}
