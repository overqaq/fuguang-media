package com.fanqie.media.iptv
import com.fanqie.media.core.CoreConstants
class StallSwitchBudget(val max: Int = CoreConstants.STALL_SWITCH_MAX) {
    var used: Int = 0
        private set
    val exhausted: Boolean get() = used >= max
    fun tryConsume(): Boolean {
        if (exhausted) return false
        used += 1
        return true
    }
    fun reset() { used = 0 }
}
class BufferingStallDetector(private val timeoutMs: Long = CoreConstants.STALL_BUFFERING_TIMEOUT_MS) {
    var bufferingMs: Long = 0L
        private set
    fun onSample(buffering: Boolean, sampleMs: Long): Boolean { bufferingMs = if (buffering) bufferingMs + sampleMs else 0L; return bufferingMs >= timeoutMs }
    fun reset() { bufferingMs = 0L }
}
