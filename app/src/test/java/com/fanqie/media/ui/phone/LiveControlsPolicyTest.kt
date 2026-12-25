package com.fanqie.media.ui.phone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Item 21 ③: the fullscreen exit button must stay reachable and never eat taps. */
class LiveControlsPolicyTest {
    @Test
    fun `fullscreen never auto-hides the control bar`() {
        assertNull(LiveControlsPolicy.autoHideDelayMs(controlsVisible = true, playing = true, fullscreen = true))
        assertEquals(
            LiveControlsPolicy.CONTROLS_AUTO_HIDE_MS,
            LiveControlsPolicy.autoHideDelayMs(controlsVisible = true, playing = true, fullscreen = false),
        )
    }

    @Test
    fun `paused or hidden bar does not auto-hide`() {
        assertNull(LiveControlsPolicy.autoHideDelayMs(controlsVisible = true, playing = false, fullscreen = false))
        assertNull(LiveControlsPolicy.autoHideDelayMs(controlsVisible = false, playing = true, fullscreen = false))
    }

    @Test
    fun `video tap toggles outside fullscreen and keeps the bar in fullscreen`() {
        assertEquals(true, LiveControlsPolicy.onVideoTap(controlsVisible = false, fullscreen = false))
        assertEquals(false, LiveControlsPolicy.onVideoTap(controlsVisible = true, fullscreen = false))
        assertEquals(true, LiveControlsPolicy.onVideoTap(controlsVisible = true, fullscreen = true))
        assertEquals(true, LiveControlsPolicy.onVideoTap(controlsVisible = false, fullscreen = true))
    }

    @Test
    fun `entering fullscreen reveals the bar and exiting keeps it`() {
        assertEquals(true, LiveControlsPolicy.onFullscreenChange(entering = true, controlsVisible = false))
        assertEquals(true, LiveControlsPolicy.onFullscreenChange(entering = false, controlsVisible = true))
        assertEquals(false, LiveControlsPolicy.onFullscreenChange(entering = false, controlsVisible = false))
    }

    @Test
    fun `channel change resets the bar outside fullscreen only`() {
        assertEquals(false, LiveControlsPolicy.onChannelChange(fullscreen = false))
        assertEquals(true, LiveControlsPolicy.onChannelChange(fullscreen = true))
    }
}
