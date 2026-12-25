package com.fanqie.media.data
import androidx.room.*
@Dao
interface SourceDao {
    @Query("SELECT * FROM source ORDER BY priority DESC")
    suspend fun all(): List<SourceEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(source: SourceEntity)
    @Query("UPDATE source SET health_score = :score, breaker_state = :state, open_until_ms = :openUntil, consecutive_failures = :failures, last_probe_at = :probeAt, last_error = :error WHERE id = :id")
    suspend fun updateHealth(id: String, score: Double, state: String, openUntil: Long, failures: Int, probeAt: Long, error: String?)
}
@Dao
interface ProbeLogDao {
    @Insert
    suspend fun insert(log: ProbeLogEntity)
    @Query("SELECT * FROM probe_log ORDER BY ts DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<ProbeLogEntity>
}
@Dao
interface CandidateCacheDao {
    @Query("SELECT * FROM candidate_cache WHERE stable_key = :stableKey ORDER BY picked_at DESC")
    suspend fun forStableKey(stableKey: String): List<CandidateCacheEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(candidate: CandidateCacheEntity)
}
@Dao
interface HistoryDao {
    @Query("SELECT * FROM history WHERE category_id = :categoryId AND stable_key = :stableKey LIMIT 1")
    suspend fun find(categoryId: String, stableKey: String): HistoryEntity?
    @Query("SELECT * FROM history WHERE category_id NOT IN ('live', 'music') " + "ORDER BY updated_at DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<HistoryEntity>
    @Query("SELECT * FROM history WHERE category_id = 'live' " + "ORDER BY updated_at DESC LIMIT 1")
    suspend fun lastLiveMemory(): HistoryEntity?
    @Query("DELETE FROM history WHERE category_id = 'live' AND stable_key <> :keepKey")
    suspend fun clearLiveMemoryExcept(keepKey: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(history: HistoryEntity)
    @Query("DELETE FROM history WHERE category_id = :categoryId AND stable_key = :stableKey")
    suspend fun delete(categoryId: String, stableKey: String)
    @Query("DELETE FROM history WHERE category_id NOT IN ('live', 'music')")
    suspend fun clearVodHistory()
    @Query("SELECT * FROM history WHERE is_finished = 0 AND position_ms > 0 " + "AND category_id NOT IN ('live', 'music') " + "ORDER BY updated_at DESC LIMIT :limit")
    suspend fun unfinished(limit: Int): List<HistoryEntity>
    @Query("SELECT * FROM history WHERE category_id = 'music' " + "ORDER BY updated_at DESC LIMIT :limit")
    suspend fun musicRecent(limit: Int): List<HistoryEntity>
    @Query("DELETE FROM history WHERE category_id = 'music'")
    suspend fun clearMusicHistory()
}
@Dao
interface FavoriteDao {
    @Query("SELECT * FROM favorite ORDER BY sort_order ASC, updated_at DESC")
    suspend fun all(): List<FavoriteEntity>
    @Query("SELECT * FROM favorite WHERE category_id = :categoryId ORDER BY sort_order ASC, updated_at DESC")
    suspend fun byCategory(categoryId: String): List<FavoriteEntity>
    @Query("SELECT * FROM favorite WHERE category_id = :categoryId AND stable_key = :stableKey LIMIT 1")
    suspend fun find(categoryId: String, stableKey: String): FavoriteEntity?
    @Query("SELECT COALESCE(MAX(sort_order), 0) FROM favorite")
    suspend fun maxSortOrder(): Int
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(favorite: FavoriteEntity)
    @Query("UPDATE favorite SET sort_order = :order WHERE category_id = :categoryId AND stable_key = :stableKey")
    suspend fun setSortOrder(categoryId: String, stableKey: String, order: Int)
    @Query("DELETE FROM favorite WHERE category_id = :categoryId AND stable_key = :stableKey")
    suspend fun delete(categoryId: String, stableKey: String)
}
