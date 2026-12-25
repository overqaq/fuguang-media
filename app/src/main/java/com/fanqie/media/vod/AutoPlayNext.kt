package com.fanqie.media.vod
import android.content.Context
object AutoPlayNext {
    const val COUNTDOWN_SECONDS = 5
    const val WATCH_AHEAD_MS = 12_000L
    const val FAST_POLL_MS = 1_000L
    fun nextIndex(episodes: List<VodEpisodeUi>, current: Int): Int? = episodes.asSequence().map { it.index }.filter { it > current }.minOrNull()
    fun shouldTrigger(enabled: Boolean, episodes: List<VodEpisodeUi>, current: Int, positionMs: Long, durationMs: Long): Boolean = enabled &&
        nextIndex(episodes, current) != null && VodProgress.isFinishedAt(positionMs, durationMs)
}
object AutoPlayNextPrefs {
    private const val PREFS = "player"
    private const val KEY = "auto_next"
    fun load(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)
    fun save(context: Context, enabled: Boolean) { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, enabled).apply() }
}
