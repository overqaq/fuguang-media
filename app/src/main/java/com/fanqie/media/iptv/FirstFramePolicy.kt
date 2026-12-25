package com.fanqie.media.iptv
import com.fanqie.media.core.CoreConstants
enum class FirstFrameOutcome { PAINTED, ERROR, TIMEOUT }
object FirstFrameFailoverPolicy {
    const val ATTEMPTS_PER_SOURCE = 1
    val timeoutMs: Long = CoreConstants.PLAYBACK_FIRST_FRAME_TIMEOUT_MS
    fun attemptsPerSource(): Int = ATTEMPTS_PER_SOURCE
    fun shouldSwitchSource(outcome: FirstFrameOutcome, attemptsOnSource: Int): Boolean =
        outcome != FirstFrameOutcome.PAINTED && attemptsOnSource >= ATTEMPTS_PER_SOURCE
    fun worstCaseWaitMs(sourceCount: Int): Long = sourceCount.coerceAtLeast(0).toLong() * ATTEMPTS_PER_SOURCE * timeoutMs
}
