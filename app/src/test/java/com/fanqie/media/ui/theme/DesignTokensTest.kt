package com.fanqie.media.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Planner U2 final (2026-12-09): fixed motion scale with a hard 300ms cap. */
class DesignTokensTest {
    @Test
    fun motionScaleMatchesTheFinalisedTokens() {
        assertEquals(100, DesignTokens.Motion.SHORT_MS)
        assertEquals(150, DesignTokens.Motion.MEDIUM_MS)
        assertEquals(200, DesignTokens.Motion.LONG_MS)
        assertEquals(300, DesignTokens.Motion.MAX_MS)
    }

    @Test
    fun switchFadeUsesTheTwoHundredMillisecondToken() {
        assertEquals(DesignTokens.Motion.LONG_MS, DesignTokens.Motion.SWITCH_FADE_MS)
        assertTrue(DesignTokens.Motion.SWITCH_FADE_MS <= DesignTokens.Motion.MAX_MS)
    }

    @Test
    fun everyTokenStaysUnderTheHardCap() {
        val values = listOf(
            DesignTokens.Motion.SHORT_MS,
            DesignTokens.Motion.MEDIUM_MS,
            DesignTokens.Motion.LONG_MS,
            DesignTokens.Motion.DEFAULT_MS,
            DesignTokens.Motion.SWITCH_FADE_MS,
        )
        assertTrue(values.all { it <= DesignTokens.Motion.MAX_MS })
    }
}
