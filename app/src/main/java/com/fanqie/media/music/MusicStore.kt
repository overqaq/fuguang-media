package com.fanqie.media.music
import android.content.Context
import com.fanqie.media.data.*
class MusicPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    fun quality(): MusicQuality = MusicQuality.fromWire(prefs.getString(KEY_QUALITY, null)) ?: MusicQuality.HIGH
    fun setQuality(quality: MusicQuality) = prefs.edit().putString(KEY_QUALITY, quality.wire).apply()
    fun disabledSources(): Set<String> = prefs.getStringSet(KEY_DISABLED, emptySet())?.toSet() ?: emptySet()
    fun setSourceEnabled(id: String, enabled: Boolean) = synchronized(LOCK) {
        val next = disabledSources().toMutableSet()
        if (enabled) next.remove(id) else next.add(id)
        prefs.edit().putStringSet(KEY_DISABLED, next).apply()
    }
    fun playMode(): MusicPlayMode = runCatching {
        MusicPlayMode.valueOf(prefs.getString(KEY_MODE, null) ?: MusicPlayMode.ORDER.name)
    }.getOrDefault(MusicPlayMode.ORDER)
    fun setPlayMode(mode: MusicPlayMode) = prefs.edit().putString(KEY_MODE, mode.name).apply()
    fun lyricEnabled(): Boolean = prefs.getBoolean(KEY_LYRIC, true)
    fun setLyricEnabled(enabled: Boolean) = prefs.edit().putBoolean(KEY_LYRIC, enabled).apply()
    companion object {
        private val LOCK = Any()
        private const val NAME = "music_prefs"
        private const val KEY_QUALITY = "quality"
        private const val KEY_DISABLED = "disabled_sources"
        private const val KEY_MODE = "play_mode"
        private const val KEY_LYRIC = "lyric_on"
    }
}
class MusicStore(private val historyDao: HistoryDao?, private val favoriteDao: FavoriteDao?, private val nowMs: () -> Long = System::currentTimeMillis) {
    suspend fun favorites(): List<MusicTrack> = runCatching {
        favoriteDao?.byCategory(MusicPartitions.FAVORITE).orEmpty().mapNotNull { it.toTrack() }
    }.getOrDefault(emptyList())
    suspend fun favoriteKeys(): Set<String> = runCatching {
        favoriteDao?.byCategory(MusicPartitions.FAVORITE).orEmpty().map { it.stableKey }.toSet()
    }.getOrDefault(emptySet())
    suspend fun toggleFavorite(track: MusicTrack): Boolean = runCatching {
        val dao = favoriteDao ?: return false
        val existing = dao.find(MusicPartitions.FAVORITE, track.stableKey)
        if (existing != null) {
            dao.delete(MusicPartitions.FAVORITE, track.stableKey)
            false
        } else {
            dao.upsert(
                FavoriteEntity(
                    categoryId = MusicPartitions.FAVORITE, stableKey = track.stableKey, title = track.displayTitle, cover = track.cover,
                    sortOrder = dao.maxSortOrder() + 1, updatedAt = nowMs()),)
            true
        }
    }.getOrDefault(false)
    suspend fun removeFavorite(stableKey: String) = runCatching {
        favoriteDao?.delete(MusicPartitions.FAVORITE, stableKey)
        Unit
    }.getOrDefault(Unit)
    suspend fun history(limit: Int = 50): List<MusicTrack> = runCatching {
        historyDao?.musicRecent(limit).orEmpty().mapNotNull { it.toTrack() }
    }.getOrDefault(emptyList())
    suspend fun recordPlay(track: MusicTrack, positionMs: Long = 0L) = runCatching {
        historyDao?.upsert(
            HistoryEntity(
                categoryId = MusicPartitions.HISTORY, stableKey = track.stableKey, title = track.displayTitle, cover = track.cover, lastEpisode = 0,
                positionMs = positionMs, isFinished = false, updatedAt = nowMs()),)
        Unit
    }.getOrDefault(Unit)
    suspend fun clearHistory() = runCatching {
        historyDao?.clearMusicHistory()
        Unit
    }.getOrDefault(Unit)
    private fun FavoriteEntity.toTrack(): MusicTrack? = decodeTitle(title)?.let { (name, artist) ->
        MusicTrack(stableKey = stableKey, sourceId = SOURCE_UNKNOWN, extId = stableKey, title = name, artist = artist, cover = cover)
    }
    private fun HistoryEntity.toTrack(): MusicTrack? = decodeTitle(title)?.let { (name, artist) ->
        MusicTrack(stableKey = stableKey, sourceId = SOURCE_UNKNOWN, extId = stableKey, title = name, artist = artist, cover = cover)
    }
    companion object {
        const val SOURCE_UNKNOWN = "local"
        private const val SEPARATOR = " — "
        fun encodeTitle(track: MusicTrack): String = if (track.artist.isBlank()) track.title else track.title + SEPARATOR + track.artist
        fun decodeTitle(raw: String): Pair<String, String>? {
            if (raw.isBlank()) return null
            val index = raw.lastIndexOf(SEPARATOR)
            return if (index <= 0) raw to "" else raw.substring(0, index) to raw.substring(index + SEPARATOR.length)
        }
    }
}
private val MusicTrack.displayTitle: String
    get() = MusicStore.encodeTitle(this)
