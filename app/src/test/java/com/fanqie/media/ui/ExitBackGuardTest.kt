package com.fanqie.media.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExitBackGuardTest {
    @Test
    fun exitsOnlyWhenSecondPressLandsWithinWindow() {
        val guard = ExitBackGuard(windowMs = 2_000L)
        assertFalse(guard.onBackPressed(nowMs = 1_000L))
        assertTrue(guard.onBackPressed(nowMs = 2_500L))
        // After an exit fires, the guard resets for any future invocation.
        assertFalse(guard.onBackPressed(nowMs = 2_600L))
    }

    @Test
    fun doesNotExitWhenWindowExpires() {
        val guard = ExitBackGuard(windowMs = 2_000L)
        assertFalse(guard.onBackPressed(nowMs = 1_000L))
        assertFalse(guard.onBackPressed(nowMs = 3_001L))
        assertTrue(guard.onBackPressed(nowMs = 4_500L))
    }

    @Test
    fun resetClearsPreviousPress() {
        val guard = ExitBackGuard(windowMs = 2_000L)
        assertFalse(guard.onBackPressed(nowMs = 1_000L))
        guard.reset()
        assertFalse(guard.onBackPressed(nowMs = 1_500L))
    }
}
