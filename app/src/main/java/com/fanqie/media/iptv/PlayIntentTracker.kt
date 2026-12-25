package com.fanqie.media.iptv
data class PlayIntent(val generation: Long, val channelId: String, val url: String?, val userSwitch: Boolean)
data class IntentStart(val intent: PlayIntent, val reused: Boolean, val previous: PlayIntent?, val supersededCount: Long)
class PlayIntentTracker {
    @Volatile var generation: Long = 0L
        private set
    @Volatile var current: PlayIntent? = null
        private set
    @Volatile var paintedGeneration: Long = -1L
        private set
    @Volatile var supersededCount: Long = 0L
        private set
    @Volatile var staleDropCount: Long = 0L
        private set
    fun begin(channelId: String, url: String?, userSwitch: Boolean, visibleChannelId: String?, playingNow: Boolean = true, explicitSourceSwitch: Boolean = false): IntentStart {
        val previous = current
        val sameIntent = !explicitSourceSwitch && userSwitch && playingNow && previous != null && previous.channelId == channelId && visibleChannelId == channelId &&
            paintedGeneration >= 0L
        if (sameIntent && previous != null) { return IntentStart(intent = previous, reused = true, previous = null, supersededCount = supersededCount) }
        return claim(PlayIntent(generation + 1L, channelId, url, userSwitch), previous)
    }
    fun supersede(channelId: String, url: String? = null): IntentStart {
        val previous = current
        val start = claim(PlayIntent(generation + 1L, channelId, url, userSwitch = false), previous)
        current = null
        return start
    }
    private fun claim(intent: PlayIntent, previous: PlayIntent?): IntentStart {
        generation = intent.generation
        current = intent
        if (previous != null) supersededCount += 1L
        return IntentStart(intent = intent, reused = false, previous = previous, supersededCount = supersededCount)
    }
    fun isCurrent(generation: Long): Boolean = generation == this.generation
    fun isCurrent(intent: PlayIntent): Boolean = intent.generation == generation && current?.channelId == intent.channelId
    fun markPainted(generation: Long): Boolean {
        if (!isCurrent(generation)) return false
        paintedGeneration = generation
        return true
    }
    fun dropStale(): Long { staleDropCount += 1L; return staleDropCount }
    fun hasVisibleFrame(): Boolean = paintedGeneration >= 0L
}
