package com.fanqie.media.iptv

import com.fanqie.media.ui.theme.DesignTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Smooth-A ②⑧ regression tests: the switch cover is visible for the whole
 * PLAYER_SWAP, fades with the finalised 200ms token, and the player keeps the
 * last frame instead of being rebuilt.
 */
class SwitchCoverPolicyTest {
    @Test
    fun beginShowsTheCoverWithTheTargetChannel() {
        val cover = SwitchCoverPolicy.begin("CCTV-1")
        assertTrue(cover.switching)
        assertEquals("CCTV-1", cover.switchingTo)
    }

    @Test
    fun firstFrameOrFailureHidesTheCover() {
        val cover = SwitchCoverPolicy.end()
        assertFalse(cover.switching)
        assertEquals(null, cover.switchingTo)
    }

    @Test
    fun overlayIsOnlyVisibleWhileSwitchingWithAPlayerSurface() {
        assertTrue(SwitchCoverPolicy.overlayVisible(switching = true, playerAvailable = true))
        assertFalse(SwitchCoverPolicy.overlayVisible(switching = true, playerAvailable = false))
        assertFalse(SwitchCoverPolicy.overlayVisible(switching = false, playerAvailable = true))
        assertFalse(SwitchCoverPolicy.overlayVisible(switching = false, playerAvailable = false))
    }

    @Test
    fun fadeUsesTheTwoHundredMillisecondTokenWithinCap() {
        // IptvScreen passes DesignTokens.Motion.SWITCH_FADE_MS to tween();
        // this guards the value the cover contract depends on.
        assertEquals(200, DesignTokens.Motion.SWITCH_FADE_MS)
        assertTrue(DesignTokens.Motion.SWITCH_FADE_MS <= DesignTokens.Motion.MAX_MS)
    }

    @Test
    fun lastFrameIsRetainedDuringPlayerSwap() {
        assertTrue(SwitchCoverPolicy.KEEP_LAST_FRAME)
    }
}
