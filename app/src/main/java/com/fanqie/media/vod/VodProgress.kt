package com.fanqie.media.vod
object VodProgress {
    const val WRITE_INTERVAL_MS = 5_000L
    fun due(lastWriteAt: Long, now: Long): Boolean = lastWriteAt <= 0L || now - lastWriteAt >= WRITE_INTERVAL_MS
    fun anchor(category: String, stableKey: String): String = "$category|$stableKey"
    fun sameAnchor(a: String, b: String): Boolean = a == b
    fun resumePosition(finished: Boolean, positionMs: Long, durationMs: Long): Long {
        if (finished || positionMs <= 0L) return 0L
        if (durationMs > 0L && positionMs >= durationMs) return 0L
        return positionMs
    }
    const val FINISH_TOLERANCE_MS = 5_000L
    fun isFinishedAt(positionMs: Long, durationMs: Long): Boolean {
        if (durationMs <= 0L || positionMs <= 0L) return false
        return positionMs + FINISH_TOLERANCE_MS >= durationMs
    }
    fun historyLine(category: String, stableKey: String, episode: Int, positionMs: Long, sourceId: String): String = "HISTORY_WRITE category=$category stable=$stableKey ep=$episode" +
        " position_ms=$positionMs source=$sourceId"
    fun resumeLine(stableKey: String, episode: Int, positionMs: Long, sourceId: String): String =
        "RESUME stable=$stableKey ep=$episode position_ms=$positionMs source=$sourceId"
    fun episodesLine(stableKey: String, lineName: String, count: Int, skipped: Int): String =
        "EPISODES stable=$stableKey line=$lineName count=$count skipped=$skipped"
    fun firstFrameLine(category: String, elapsedMs: Long, sourceId: String, lineName: String): String = "FIRST_FRAME category=$category elapsed_ms=$elapsedMs" +
        " source=$sourceId line=$lineName"
}
