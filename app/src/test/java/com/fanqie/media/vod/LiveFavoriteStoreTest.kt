package com.fanqie.media.vod

import com.fanqie.media.data.FavoriteDao
import com.fanqie.media.data.FavoriteEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 直播收藏共享存储（favorite 表 live 分区，三端同源）的回归。 */
class LiveFavoriteStoreTest {

    private class FakeFavoriteDao : FavoriteDao {
        private val rows = linkedMapOf<Pair<String, String>, FavoriteEntity>()

        override suspend fun all(): List<FavoriteEntity> = rows.values.toList()

        override suspend fun byCategory(categoryId: String): List<FavoriteEntity> =
            rows.values.filter { it.categoryId == categoryId }

        override suspend fun find(categoryId: String, stableKey: String): FavoriteEntity? =
            rows[categoryId to stableKey]

        override suspend fun maxSortOrder(): Int = rows.values.maxOfOrNull { it.sortOrder } ?: 0

        override suspend fun upsert(favorite: FavoriteEntity) {
            rows[favorite.categoryId to favorite.stableKey] = favorite
        }

        override suspend fun setSortOrder(categoryId: String, stableKey: String, order: Int) {
            val existing = rows[categoryId to stableKey] ?: return
            rows[categoryId to stableKey] = existing.copy(sortOrder = order)
        }

        override suspend fun delete(categoryId: String, stableKey: String) {
            rows.remove(categoryId to stableKey)
        }
    }

    @Test
    fun toggleAddsAndRemovesOnlyLiveCategoryRecords() = runBlocking {
        val dao = FakeFavoriteDao()
        // 既有 VOD 收藏行不受直播收藏写入影响。
        val vodRow = FavoriteEntity(
            categoryId = "movie",
            stableKey = "movie-1",
            title = "电影",
            cover = null,
            sortOrder = 1,
            updatedAt = 1L,
        )
        dao.upsert(vodRow)
        val store = LiveFavoriteStore(dao) { 100L }

        assertFalse(store.isFavorite("CCTV-1 综合"))
        assertTrue(store.toggle("CCTV-1 综合", "https://cdn.example.com/logo.png"))
        assertEquals(setOf(LiveFavorite.stableKey("CCTV-1 综合")), store.favoriteKeys())
        val row = dao.find(LiveFavorite.CATEGORY_ID, LiveFavorite.stableKey("CCTV-1 综合"))!!
        assertEquals("CCTV-1 综合", row.title)
        assertEquals("https://cdn.example.com/logo.png", row.cover)
        assertEquals(2, row.sortOrder)
        assertEquals(100L, row.updatedAt)
        assertEquals(listOf(vodRow), dao.all().filter { !LiveFavorite.isLive(it) })

        // 再按一次 = 取消收藏；VOD 行仍保留。
        assertFalse(store.toggle("CCTV-1 综合"))
        assertTrue(store.favoriteKeys().isEmpty())
        assertNull(dao.find(LiveFavorite.CATEGORY_ID, LiveFavorite.stableKey("CCTV-1 综合")))
        assertEquals(vodRow, dao.find("movie", "movie-1"))
    }

    @Test
    fun removeReportsWhetherAnythingWasDeleted() = runBlocking {
        val dao = FakeFavoriteDao()
        val store = LiveFavoriteStore(dao) { 1L }
        assertFalse(store.remove("湖南卫视"))
        assertTrue(store.toggle("湖南卫视"))
        assertTrue(store.remove("湖南卫视"))
        assertFalse(store.remove("湖南卫视"))
        assertTrue(store.favoriteKeys().isEmpty())
    }

    @Test
    fun matchingIdsMapsStoredKeysBackToCurrentChannelIds() {
        val keys = setOf(
            LiveFavorite.stableKey("CCTV-1 综合"),
            LiveFavorite.stableKey("湖南卫视"),
        )
        val channels = listOf(
            "c1" to "CCTV-1 综合",
            "c2" to "CCTV-2 财经",
            "h1" to "湖南卫视",
            // 大小写/首尾空格差异按同一 normalize 口径命中。
            "c3" to "  cctv-1 综合  ",
        )
        val ids = LiveFavoriteStore.matchingIds(keys, channels)
        assertEquals(setOf("c1", "h1", "c3"), ids)
        assertTrue(LiveFavoriteStore.matchingIds(emptySet(), channels).isEmpty())
        // 当前清单里不存在的收藏键不产出假 id。
        assertEquals(setOf("h1"), LiveFavoriteStore.matchingIds(setOf(LiveFavorite.stableKey("湖南卫视")), channels))
    }
}
