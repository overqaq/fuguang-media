package com.fanqie.media.ui.theme
object TvMotionTokens {
    private object Fill {
        val FOCUS_SCALE: Int = DesignTokens.Motion.MEDIUM_MS
        val FOCUS_BORDER: Int = DesignTokens.Motion.SHORT_MS
        val STATE_CHANGE: Int = DesignTokens.Motion.MEDIUM_MS
        val FOCUS_OVERLAY: Int = DesignTokens.Motion.LONG_MS
    }
    val FOCUS_SCALE_DURATION_MS: Int? get() = Fill.FOCUS_SCALE
    val FOCUS_BORDER_DURATION_MS: Int? get() = Fill.FOCUS_BORDER
    val STATE_CHANGE_DURATION_MS: Int? get() = Fill.STATE_CHANGE
    val FOCUS_OVERLAY_DURATION_MS: Int? get() = Fill.FOCUS_OVERLAY
    val isReady: Boolean
        get() = FOCUS_SCALE_DURATION_MS != null && FOCUS_BORDER_DURATION_MS != null && FOCUS_OVERLAY_DURATION_MS != null
}
