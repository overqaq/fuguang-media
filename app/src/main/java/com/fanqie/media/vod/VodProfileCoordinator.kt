package com.fanqie.media.vod
import android.content.Context
import android.util.Log
import com.fanqie.media.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
data class VodHistoryUi(
    val categoryId: String, val stableKey: String, val title: String, val cover: String?, val episode: Int, val positionMs: Long,
    val finished: Boolean, val updatedAt: Long) {
    val progressLabel: String
        get() = when {
            finished -> "已看完"
            episode <= 0 -> "未开始"
            positionMs <= 0L -> "第${episode}集"
            else -> "第${episode}集 · ${clock(positionMs)}"
        }
    private fun clock(ms: Long): String {
        val total = ms / 1_000
        val hours = total / 3_600
        val minutes = (total % 3_600) / 60
        val seconds = total % 60
        return if (hours > 0) {
            String.format(java.util.Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else { String.format(java.util.Locale.US, "%02d:%02d", minutes, seconds) }
    }
}
data class VodFavoriteUi(val categoryId: String, val stableKey: String, val title: String, val cover: String?, val sortOrder: Int)
data class VodProfileUi(val loading: Boolean = false, val history: List<VodHistoryUi> = emptyList(), val favorites: List<VodFavoriteUi> = emptyList(), val error: Boolean = false)
class VodProfileCoordinator(
    context: Context,
    private val scope: CoroutineScope,
    private val historyDao: HistoryDao?,
    private val favoriteDao: FavoriteDao?,
    mediaMetaDao: com.fanqie.media.data.MediaMetaDao? = null,
    private val onPlay: (MediaSummary, Int) -> Unit = { _, _ -> },) {
    private val app = context.applicationContext
    private val metaStore = VodMetaStore(mediaMetaDao)
    private val _state = MutableStateFlow(VodProfileUi())
    val state: StateFlow<VodProfileUi> = _state
    private var loaded = false
    fun ensureLoaded() {
        if (loaded) return
        refresh()
    }
    fun refresh() {
        val history = historyDao
        val favorites = favoriteDao
        if (history == null && favorites == null) {
            _state.update { it.copy(error = true) }
            return
        }
        _state.update { it.copy(loading = true) }
        scope.launch {
            val rows = runCatching { history?.recent(HISTORY_LIMIT).orEmpty() }.getOrDefault(emptyList())
            val saved = runCatching {
                favorites?.all().orEmpty().filterNot(LiveFavorite::isLive).filterNot { it.categoryId == com.fanqie.media.music.MusicPartitions.FAVORITE }
            }.getOrDefault(emptyList())
            loaded = true
            _state.update {
                it.copy(
                    loading = false,
                    error = false,
                    history = rows.map { row -> VodHistoryUi(
                        categoryId = row.categoryId, stableKey = row.stableKey, title = row.title, cover = row.cover, episode = row.lastEpisode,
                        positionMs = row.positionMs, finished = row.isFinished, updatedAt = row.updatedAt)
                    },
                    favorites = saved.map { row ->
                        VodFavoriteUi(categoryId = row.categoryId, stableKey = row.stableKey, title = row.title, cover = row.cover, sortOrder = row.sortOrder)
                    },)
            }
            Log.i(TAG, "PROFILE_READY history=${rows.size} favorites=${saved.size}")
        }
    }
    fun playHistory(item: VodHistoryUi) {
        scope.launch {
            val category = MediaType.fromWire(item.categoryId) ?: MediaType.MOVIE
            val summary = metaStore.summaryOf(category, item.stableKey, item.title, item.cover)
            Log.i(TAG, "PROFILE_PLAY kind=history stable=${item.stableKey} ep=${item.episode}" + " position_ms=${item.positionMs} via=resolve")
            onPlay(summary, item.episode.takeIf { it > 0 } ?: 1)
        }
    }
    fun playFavorite(item: VodFavoriteUi) {
        scope.launch {
            val category = MediaType.fromWire(item.categoryId) ?: MediaType.MOVIE
            val summary = metaStore.summaryOf(category, item.stableKey, item.title, item.cover)
            Log.i(TAG, "PROFILE_PLAY kind=favorite stable=${item.stableKey} via=resolve")
            onPlay(summary, 1)
        }
    }
    fun moveFavorite(item: VodFavoriteUi, delta: Int) {
        val dao = favoriteDao ?: return
        val list = _state.value.favorites
        val index = list.indexOfFirst { it.stableKey == item.stableKey }
        if (index < 0) return
        val target = index + delta
        if (target !in list.indices) return
        val other = list[target]
        val a = list[index]
        scope.launch {
            runCatching { dao.setSortOrder(a.categoryId, a.stableKey, other.sortOrder); dao.setSortOrder(other.categoryId, other.stableKey, a.sortOrder) }
            Log.i(TAG, "FAVORITE_MOVE stable=${a.stableKey} delta=$delta to=${other.sortOrder}")
            refresh()
        }
    }
    fun removeFavorite(item: VodFavoriteUi) {
        val dao = favoriteDao ?: return
        scope.launch {
            runCatching { dao.delete(item.categoryId, item.stableKey) }
            Log.i(TAG, "FAVORITE_REMOVE stable=${item.stableKey}")
            refresh()
        }
    }
    fun removeHistory(item: VodHistoryUi) {
        val dao = historyDao ?: return
        scope.launch {
            runCatching { dao.delete(item.categoryId, item.stableKey) }
            Log.i(TAG, "HISTORY_REMOVE stable=${item.stableKey}")
            refresh()
        }
    }
    fun clearHistory() {
        val dao = historyDao ?: return
        scope.launch {
            runCatching { dao.clearVodHistory() }
            Log.i(TAG, "HISTORY_CLEAR_ALL")
            refresh()
        }
    }
    companion object { private const val TAG = "FanqieRoute"; private const val HISTORY_LIMIT = 60 }
}
