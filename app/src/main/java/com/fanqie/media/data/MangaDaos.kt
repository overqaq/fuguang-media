package com.fanqie.media.data
import androidx.room.*
@Dao
interface MangaShelfDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: MangaShelfEntity)
    @Query("DELETE FROM manga_shelf WHERE source_id = :sourceId AND path = :path")
    suspend fun remove(sourceId: String, path: String)
    @Query("SELECT * FROM manga_shelf WHERE source_id = :sourceId AND path = :path LIMIT 1")
    suspend fun find(sourceId: String, path: String): MangaShelfEntity?
    @Query("SELECT * FROM manga_shelf ORDER BY last_read_at DESC, added_at DESC")
    suspend fun all(): List<MangaShelfEntity>
    @Query(
        "UPDATE manga_shelf SET last_chapter_index = :chapterIndex, last_chapter_title = :chapterTitle, " + "last_page_index = :pageIndex, last_read_at = :readAt " +
            "WHERE source_id = :sourceId AND path = :path",)
    suspend fun touch(sourceId: String, path: String, chapterIndex: Int, chapterTitle: String?, pageIndex: Int, readAt: Long)
}
@Dao
interface MangaProgressDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: MangaProgressEntity)
    @Query("SELECT * FROM manga_progress WHERE source_id = :sourceId AND manga_path = :mangaPath " + "ORDER BY chapter_index ASC")
    suspend fun forManga(sourceId: String, mangaPath: String): List<MangaProgressEntity>
    @Query("SELECT * FROM manga_progress WHERE source_id = :sourceId AND manga_path = :mangaPath " + "ORDER BY updated_at DESC LIMIT 1")
    suspend fun latest(sourceId: String, mangaPath: String): MangaProgressEntity?
    @Query("DELETE FROM manga_progress WHERE source_id = :sourceId AND manga_path = :mangaPath")
    suspend fun clearManga(sourceId: String, mangaPath: String)
}
@Dao
interface MangaHistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: MangaHistoryEntity)
    @Query("SELECT * FROM manga_history ORDER BY read_at DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<MangaHistoryEntity>
    @Query("SELECT * FROM manga_history WHERE source_id = :sourceId AND manga_path = :path LIMIT 1")
    suspend fun find(sourceId: String, path: String): MangaHistoryEntity?
    @Query("DELETE FROM manga_history WHERE source_id = :sourceId AND manga_path = :path")
    suspend fun remove(sourceId: String, path: String)
    @Query("DELETE FROM manga_history")
    suspend fun clear()
}
