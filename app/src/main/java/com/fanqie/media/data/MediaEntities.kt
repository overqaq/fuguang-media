package com.fanqie.media.data
import androidx.room.*
@Entity(
    tableName = "media_meta",
    indices = [Index(value = ["media_type", "updated_at"], name = "idx_media_meta_type_updated"), Index(value = ["merge_key"], name = "idx_media_meta_merge"),])
data class MediaMetaEntity(
    @PrimaryKey @ColumnInfo(name = "stable_key") val stableKey: String, @ColumnInfo(name = "merge_key") val mergeKey: String, val title: String,
    val year: Int?, @ColumnInfo(name = "media_type") val mediaType: String, val cover: String?, val rating: Double?, val region: String?,
    @ColumnInfo(name = "genres_json") val genresJson: String = "[]", val intro: String?,
    @ColumnInfo(name = "actors_json") val actorsJson: String = "[]", val director: String?, @ColumnInfo(name = "douban_id") val doubanId: String?,
    @ColumnInfo(name = "meta_source") val metaSource: String, @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(defaultValue = "0") val stale: Boolean = false)
@Entity(tableName = "media_source_item", primaryKeys = ["stable_key", "source_id", "line_name"])
data class MediaSourceItemEntity(
    @ColumnInfo(name = "stable_key") val stableKey: String, @ColumnInfo(name = "source_id") val sourceId: String,
    @ColumnInfo(name = "line_name") val lineName: String, @ColumnInfo(name = "vod_id") val vodId: String,
    @ColumnInfo(name = "play_url_json") val playUrlJson: String, @ColumnInfo(name = "episode_count") val episodeCount: Int,
    @ColumnInfo(name = "skipped_segments") val skippedSegments: Int, val remarks: String?, @ColumnInfo(name = "fetched_at") val fetchedAt: Long,
    @ColumnInfo(name = "ttl_ms") val ttlMs: Long)
