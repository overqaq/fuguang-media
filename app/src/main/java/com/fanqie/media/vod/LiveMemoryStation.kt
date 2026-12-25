package com.fanqie.media.vod
import com.fanqie.media.core.ChannelNormalizer
import com.fanqie.media.data.HistoryEntity
object LiveMemoryStation {
    const val CATEGORY_ID = "live"
    fun stableKey(displayName: String): String = ChannelNormalizer.normalize(displayName)
    fun isMemoryRow(entity: HistoryEntity): Boolean = entity.categoryId == CATEGORY_ID
    fun clearOtherRows(rows: List<HistoryEntity>, keepKey: String): List<HistoryEntity> = rows.filter { isMemoryRow(it) && it.stableKey != keepKey }
    fun entity(displayName: String, cover: String? = null, updatedAt: Long): HistoryEntity = HistoryEntity(
        categoryId = CATEGORY_ID, stableKey = stableKey(displayName), title = displayName.trim(), cover = cover, lastEpisode = 0, positionMs = 0L,
        isFinished = false, updatedAt = updatedAt)
    fun resolve(entity: HistoryEntity?, currentChannelNames: List<String>): String? {
        val row = entity ?: return null
        if (!isMemoryRow(row)) return null
        val key = row.stableKey
        if (key.isEmpty()) return null
        val hit = currentChannelNames.asSequence().map { stableKey(it) }.any { it == key }
        return if (hit) row.title else null
    }
    fun rememberLine(stableKey: String, title: String): String = "LIVE_MEMORY_WRITE stable=$stableKey title=$title"
    fun readLine(stableKey: String, hit: Boolean): String = "LIVE_MEMORY_READ stable=$stableKey hit=$hit"
}
