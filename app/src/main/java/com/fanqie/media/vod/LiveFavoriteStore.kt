package com.fanqie.media.vod
import com.fanqie.media.data.FavoriteDao
class LiveFavoriteStore(private val dao: FavoriteDao, private val nowMs: () -> Long = System::currentTimeMillis) {
    suspend fun favoriteKeys(): Set<String> = dao.byCategory(LiveFavorite.CATEGORY_ID).map { it.stableKey }.toSet()
    suspend fun isFavorite(displayName: String): Boolean = dao.find(LiveFavorite.CATEGORY_ID, LiveFavorite.stableKey(displayName)) != null
    suspend fun toggle(displayName: String, cover: String? = null): Boolean {
        val key = LiveFavorite.stableKey(displayName)
        val existing = dao.find(LiveFavorite.CATEGORY_ID, key)
        if (existing != null) { dao.delete(LiveFavorite.CATEGORY_ID, key); return false }
        val now = nowMs()
        dao.upsert(LiveFavorite.entity(displayName = displayName, cover = cover, sortOrder = dao.maxSortOrder() + 1, updatedAt = now,))
        return true
    }
    suspend fun remove(displayName: String): Boolean {
        val key = LiveFavorite.stableKey(displayName)
        if (dao.find(LiveFavorite.CATEGORY_ID, key) == null) return false
        dao.delete(LiveFavorite.CATEGORY_ID, key)
        return true
    }
    companion object {
        fun matchingIds(keys: Set<String>, channels: List<Pair<String, String>>): Set<String> = channels.filter { (_, name) -> LiveFavorite.stableKey(name) in keys }
                .map { (id, _) -> id }.toSet()
    }
}
