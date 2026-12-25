package com.fanqie.media.ui.phone
object LiveControlsPolicy {
    const val CONTROLS_AUTO_HIDE_MS = 4_500L
    fun autoHideDelayMs(controlsVisible: Boolean, playing: Boolean, fullscreen: Boolean): Long? =
        if (controlsVisible && playing && !fullscreen) CONTROLS_AUTO_HIDE_MS else null
    fun onVideoTap(controlsVisible: Boolean, fullscreen: Boolean): Boolean = if (fullscreen) true else !controlsVisible
    fun onFullscreenChange(entering: Boolean, controlsVisible: Boolean): Boolean = if (entering) true else controlsVisible
    fun onChannelChange(fullscreen: Boolean): Boolean = fullscreen
}
