package com.fanqie.media.ui

class ExitBackGuard(private val windowMs: Long = DEFAULT_WINDOW_MS) {
    private var lastPressMs: Long = Long.MIN_VALUE

    /**
     * Returns true when a second back press lands within [windowMs] of the previous press,
     * signaling that the app should exit. Otherwise records this press and returns false.
     */
    fun onBackPressed(nowMs: Long = System.currentTimeMillis()): Boolean {
        val prev = lastPressMs
        if (prev != Long.MIN_VALUE && nowMs - prev in 0L..windowMs) {
            lastPressMs = Long.MIN_VALUE
            return true
        }
        lastPressMs = nowMs
        return false
    }

    fun reset() {
        lastPressMs = Long.MIN_VALUE
    }

    companion object {
        const val DEFAULT_WINDOW_MS: Long = 2_000L
    }
}
