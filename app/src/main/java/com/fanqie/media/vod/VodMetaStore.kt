package com.fanqie.media.vod
import com.fanqie.media.data.*
import org.json.JSONArray
class VodMetaStore(private val dao: MediaMetaDao?) {
    suspend fun save(summary: MediaSummary, detail: MediaDetail?, now: Long = System.currentTimeMillis()) {
        val store = dao ?: return
        val existing = runCatching { store.find(summary.stableKey) }.getOrNull()
        runCatching {
            store.upsert(
                MediaMetaEntity(
                    stableKey = summary.stableKey,
                    mergeKey = summary.mergeKey,
                    title = summary.title,
                    year = summary.year,
                    mediaType = summary.mediaType.wire,
                    cover = summary.cover,
                    rating = summary.rating?.toDouble(),
                    region = summary.region,
                    genresJson = JSONArray(
                        summary.genres.ifEmpty { parseArray(existing?.genresJson) },
                    ).toString(),
                    intro = detail?.intro ?: existing?.intro ?: summary.remarks,
                    actorsJson = JSONArray(detail?.actors ?: parseArray(existing?.actorsJson)).toString(),
                    director = detail?.director ?: existing?.director,
                    doubanId = detail?.doubanId ?: existing?.doubanId,
                    metaSource = detail?.metaSource ?: META_MACCMS,
                    updatedAt = now,
                    stale = false,),)
        }
    }
    suspend fun find(stableKey: String): MediaMetaEntity? = dao?.let { runCatching { it.find(stableKey) }.getOrNull() }
    suspend fun summaryOf(category: MediaType, stableKey: String, fallbackTitle: String, fallbackCover: String?): MediaSummary {
        val meta = find(stableKey)
        if (meta != null) {
            return MediaSummary(
                stableKey = meta.stableKey, mergeKey = meta.mergeKey, title = meta.title, year = meta.year,
                mediaType = MediaType.fromWire(meta.mediaType) ?: category, cover = meta.cover ?: fallbackCover, rating = meta.rating?.toFloat(),
                region = meta.region, remarks = null, sourceCount = 1, bestLine = null, genres = parseArray(meta.genresJson))
        }
        val info = TitleNormalizer.parse(fallbackTitle, null, category.wire)
        return MediaSummary(
            stableKey = stableKey.ifBlank { info.stableKey },
            mergeKey = info.mergeKey,
            title = fallbackTitle,
            year = info.year,
            mediaType = category,
            cover = fallbackCover,
            rating = null,
            region = null,
            remarks = null,
            sourceCount = 1,
            bestLine = null,
            genres = emptyList(),)
    }
    private fun parseArray(json: String?): List<String> = runCatching {
        val array = JSONArray(json ?: "[]")
        (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
    }.getOrDefault(emptyList())
    companion object { const val META_MACCMS = "maccms" }
}
