package com.fanqie.media.ui.tv
import com.fanqie.media.data.*
import com.fanqie.media.vod.*
import kotlinx.coroutines.*
object TvPersonalRowIds {
    const val RESUME = "personal-resume"
    const val RESUME_TITLE = "继续看"
    const val LIVE_FOLLOW = "personal-live-follow"
    const val LIVE_FOLLOW_TITLE = "在追的直播"
    const val LIMIT = 20
}
data class TvResumeItem(val item: TvHomeItem, val episode: Int, val positionMs: Long)
object TvPersonalRowLogic {
    fun resumeRow(history: List<HistoryEntity>, limit: Int = TvPersonalRowIds.LIMIT): List<TvResumeItem> = history.filter { !it.isFinished && it.positionMs > 0L }
            .sortedByDescending { it.updatedAt }.take(limit).map { row -> TvResumeItem(
                    item = TvHomeItem(
                        stableKey = row.stableKey,
                        title = row.title,
                        cover = row.cover?.takeIf { it.isNotBlank() },
                        mediaType = MediaType.fromWire(row.categoryId) ?: MediaType.MOVIE,
                        year = null,
                        rating = null,
                        region = null,
                        genres = emptyList(),),
                    episode = row.lastEpisode,
                    positionMs = row.positionMs,)
            }
    fun liveFollowRow(favorites: List<FavoriteEntity>, limit: Int = TvPersonalRowIds.LIMIT): List<TvHomeItem> = favorites.filter { LiveFavorite.isLive(it) }
            .take(limit).map { fav -> TvHomeItem(
                    stableKey = fav.stableKey,
                    title = fav.title,
                    cover = fav.cover?.takeIf { it.isNotBlank() },
                    mediaType = MediaType.TV,
                    year = null,
                    rating = null,
                    region = null,
                    genres = emptyList(),)
            }
    fun resumeProgressLabel(episode: Int, positionMs: Long): String {
        val time = TvPlayerCopy.formatTime(positionMs)
        return if (episode > 0) "第 $episode 集 · $time" else time
    }
    fun personalRows(resume: List<TvResumeItem>, liveFollow: List<TvHomeItem>): List<TvHomeRow> = buildList {
        if (resume.isNotEmpty()) {
            add(
                TvHomeRow(
                    id = TvPersonalRowIds.RESUME,
                    title = TvPersonalRowIds.RESUME_TITLE,
                    items = resume.map { entry -> entry.item.copy(progressLabel = resumeProgressLabel(entry.episode, entry.positionMs))
                    },),)
        }
        if (liveFollow.isNotEmpty()) { add(TvHomeRow(id = TvPersonalRowIds.LIVE_FOLLOW, title = TvPersonalRowIds.LIVE_FOLLOW_TITLE, items = liveFollow,)) }
    }
    sealed interface EnterAction {
        data object EnterDetail : EnterAction
        data object SwitchLiveChannel : EnterAction
    }
    fun enterAction(rowId: String?): EnterAction = when (rowId) { TvPersonalRowIds.LIVE_FOLLOW -> EnterAction.SwitchLiveChannel; else -> EnterAction.EnterDetail }
    fun cardKey(rowId: String, stableKey: String): String = "$rowId:$stableKey"
}
interface TvPersonalSource {
    suspend fun load(): PersonalData
    data class PersonalData(val resume: List<TvResumeItem> = emptyList(), val liveFollow: List<TvHomeItem> = emptyList())
}
val EmptyTvPersonalSource: TvPersonalSource = object : TvPersonalSource {
    override suspend fun load(): TvPersonalSource.PersonalData = TvPersonalSource.PersonalData()
}
class RoomTvPersonalSource(private val historyDao: HistoryDao?, private val favoriteDao: FavoriteDao?, private val metaStore: VodMetaStore = VodMetaStore(null)) : TvPersonalSource {
    override suspend fun load(): TvPersonalSource.PersonalData = withContext(Dispatchers.IO) {
        val history = runCatching { historyDao?.unfinished(TvPersonalRowIds.LIMIT) }.getOrNull().orEmpty()
        val resume = TvPersonalRowLogic.resumeRow(history).map { entry ->
            val summary = runCatching {
                metaStore.summaryOf(category = entry.item.mediaType, stableKey = entry.item.stableKey, fallbackTitle = entry.item.title, fallbackCover = entry.item.cover)
            }.getOrNull()
            entry.copy(item = summary?.let(TvHomeLogic::itemFrom) ?: entry.item)
        }
        val live = runCatching {
            favoriteDao?.byCategory(LiveFavorite.CATEGORY_ID)
        }.getOrNull().orEmpty()
        TvPersonalSource.PersonalData(resume = resume, liveFollow = TvPersonalRowLogic.liveFollowRow(live))
    }
}
