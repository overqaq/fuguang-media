package com.fanqie.media.vod
import com.fanqie.media.core.ChannelNormalizer
import com.fanqie.media.data.FavoriteEntity
object LiveFavorite {
    const val CATEGORY_ID = "live"
    fun stableKey(displayName: String): String = ChannelNormalizer.normalize(displayName)
    fun entity(displayName: String, cover: String? = null, sortOrder: Int = 0, updatedAt: Long): FavoriteEntity = FavoriteEntity(categoryId = CATEGORY_ID, stableKey = stableKey(displayName), title = displayName.trim(), cover = cover, sortOrder = sortOrder, updatedAt = updatedAt)
    fun isLive(entity: FavoriteEntity): Boolean = entity.categoryId == CATEGORY_ID
}
