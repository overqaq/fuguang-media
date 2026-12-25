package com.fanqie.media.data
import androidx.room.*
@Dao
interface MediaMetaDao {
    @Query("SELECT * FROM media_meta WHERE stable_key = :stableKey LIMIT 1")
    suspend fun find(stableKey: String): MediaMetaEntity?
    @Query("SELECT * FROM media_meta WHERE merge_key = :mergeKey ORDER BY updated_at DESC")
    suspend fun byMergeKey(mergeKey: String): List<MediaMetaEntity>
    @Query("SELECT * FROM media_meta WHERE media_type = :mediaType ORDER BY updated_at DESC LIMIT :limit")
    suspend fun latest(mediaType: String, limit: Int): List<MediaMetaEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: MediaMetaEntity)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<MediaMetaEntity>)
}
@Dao
interface MediaSourceItemDao {
    @Query("SELECT * FROM media_source_item WHERE stable_key = :stableKey ORDER BY fetched_at DESC")
    suspend fun forStableKey(stableKey: String): List<MediaSourceItemEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<MediaSourceItemEntity>)
    @Query("DELETE FROM media_source_item WHERE stable_key = :stableKey AND source_id = :sourceId")
    suspend fun deleteSource(stableKey: String, sourceId: String)
    @Query("DELETE FROM media_source_item WHERE stable_key = :stableKey AND source_id = :sourceId AND line_name = :lineName")
    suspend fun deleteLine(stableKey: String, sourceId: String, lineName: String)
}
