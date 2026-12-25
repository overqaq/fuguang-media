package com.fanqie.media.data
import androidx.room.*
@Entity(tableName = "manga_shelf", primaryKeys = ["source_id", "path"], indices = [Index(value = ["last_read_at"], name = "idx_manga_shelf_read")])
data class MangaShelfEntity(
    @ColumnInfo(name = "source_id") val sourceId: String, val path: String, val title: String, val cover: String?, val author: String?,
    val status: String?, @ColumnInfo(name = "added_at") val addedAt: Long, @ColumnInfo(name = "last_chapter_index") val lastChapterIndex: Int = 0,
    @ColumnInfo(name = "last_chapter_title") val lastChapterTitle: String? = null, @ColumnInfo(name = "last_page_index") val lastPageIndex: Int = 0,
    @ColumnInfo(name = "last_read_at") val lastReadAt: Long = 0L)
@Entity(
    tableName = "manga_progress", primaryKeys = ["source_id", "manga_path", "chapter_path"],
    indices = [Index(value = ["source_id", "manga_path"], name = "idx_manga_progress_manga")])
data class MangaProgressEntity(
    @ColumnInfo(name = "source_id") val sourceId: String, @ColumnInfo(name = "manga_path") val mangaPath: String,
    @ColumnInfo(name = "chapter_path") val chapterPath: String, @ColumnInfo(name = "chapter_index") val chapterIndex: Int,
    @ColumnInfo(name = "page_index") val pageIndex: Int, @ColumnInfo(name = "page_count") val pageCount: Int, val read: Boolean = false,
    @ColumnInfo(name = "updated_at") val updatedAt: Long)
@Entity(tableName = "manga_history", primaryKeys = ["source_id", "manga_path"])
data class MangaHistoryEntity(
    @ColumnInfo(name = "source_id") val sourceId: String, @ColumnInfo(name = "manga_path") val mangaPath: String, val title: String,
    val cover: String?, @ColumnInfo(name = "chapter_path") val chapterPath: String, @ColumnInfo(name = "chapter_index") val chapterIndex: Int,
    @ColumnInfo(name = "chapter_title") val chapterTitle: String?, @ColumnInfo(name = "page_index") val pageIndex: Int,
    @ColumnInfo(name = "read_at") val readAt: Long)
