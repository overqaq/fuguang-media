package com.fanqie.media.data
import androidx.room.*
@Entity(tableName = "source")
data class SourceEntity(
    @PrimaryKey val id: String, val name: String, val kind: String, val category: String, @ColumnInfo(name = "base_url") val baseUrl: String,
    @ColumnInfo(name = "mirrors_json") val mirrorsJson: String = "[]", @ColumnInfo(name = "headers_json") val headersJson: String = "{}",
    val priority: Int = 0, val enabled: Boolean = true, @ColumnInfo(name = "health_score") val healthScore: Double = 0.0,
    @ColumnInfo(name = "breaker_state") val breakerState: String = "closed", @ColumnInfo(name = "open_until_ms") val openUntilMs: Long = 0L,
    @ColumnInfo(name = "consecutive_failures") val consecutiveFailures: Int = 0, @ColumnInfo(name = "last_probe_at") val lastProbeAt: Long = 0L,
    @ColumnInfo(name = "last_error") val lastError: String? = null)
@Entity(tableName = "probe_log")
data class ProbeLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L, @ColumnInfo(name = "source_id") val sourceId: String, val ts: Long, val ok: Boolean,
    @ColumnInfo(name = "latency_ms") val latencyMs: Long, @ColumnInfo(name = "hit_rate") val hitRate: Double, val err: String? = null)
@Entity(tableName = "candidate_cache", primaryKeys = ["stable_key", "source_id"])
data class CandidateCacheEntity(
    @ColumnInfo(name = "stable_key") val stableKey: String, @ColumnInfo(name = "source_id") val sourceId: String, val url: String,
    @ColumnInfo(name = "headers_json") val headersJson: String = "{}", @ColumnInfo(name = "picked_at") val pickedAt: Long, val ttl: Long)
@Entity(tableName = "history", primaryKeys = ["category_id", "stable_key"])
data class HistoryEntity(
    @ColumnInfo(name = "category_id") val categoryId: String, @ColumnInfo(name = "stable_key") val stableKey: String, val title: String,
    val cover: String? = null, @ColumnInfo(name = "last_episode") val lastEpisode: Int = 0,
    @ColumnInfo(name = "position_ms") val positionMs: Long = 0L, @ColumnInfo(name = "is_finished") val isFinished: Boolean = false,
    @ColumnInfo(name = "updated_at") val updatedAt: Long)
@Entity(tableName = "favorite", primaryKeys = ["category_id", "stable_key"])
data class FavoriteEntity(
    @ColumnInfo(name = "category_id") val categoryId: String, @ColumnInfo(name = "stable_key") val stableKey: String, val title: String,
    val cover: String? = null, @ColumnInfo(name = "sort_order") val sortOrder: Int = 0, @ColumnInfo(name = "updated_at") val updatedAt: Long)
