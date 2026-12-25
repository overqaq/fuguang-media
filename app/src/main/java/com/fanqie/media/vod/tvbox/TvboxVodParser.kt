package com.fanqie.media.vod.tvbox
import com.fanqie.media.vod.*
import org.json.*
object TvboxVodParser {
    data class PlayResult(val url: String, val parse: Int, val header: Map<String, String>, val supported: Boolean)
    fun parseCategories(json: String?): List<VodCategory> {
        if (json.isNullOrBlank()) return emptyList()
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        return categoriesFrom(root.optJSONArray("class"))
    }
    fun parseVideoList(json: String?, sourceId: String, fallbackCategory: MediaType = MediaType.MOVIE): List<VodListItem> {
        if (json.isNullOrBlank()) return emptyList()
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val typeMap = categoriesFrom(root.optJSONArray("class")).mapNotNull { c -> c.mediaType?.let { c.typeId to it } }.toMap()
        val array = root.optJSONArray("list") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i -> val item = array.optJSONObject(i) ?: return@mapNotNull null
            val vodId = item.text("vod_id") ?: return@mapNotNull null
            val rawName = item.text("vod_name") ?: return@mapNotNull null
            val typeId = item.text("type_id")?.toIntOrNull()
            val mediaType = typeId?.let { typeMap[it] } ?: fallbackCategory
            val info = TitleNormalizer.parse(rawName, item.text("vod_year"), mediaType.wire)
            VodListItem(vodId = vodId, summary = buildSummary(item, rawName, info, mediaType))
        }
    }
    fun parseDetailPages(json: String?, sourceId: String, category: MediaType = MediaType.MOVIE): List<VodDetailPage> {
        if (json.isNullOrBlank()) return emptyList()
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val array = root.optJSONArray("list") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i -> val item = array.optJSONObject(i) ?: return@mapNotNull null
            parseDetailObject(item, sourceId, category)
        }
    }
    fun parseDetailPage(json: String?, sourceId: String, category: MediaType = MediaType.MOVIE): VodDetailPage? =
        parseDetailPages(json, sourceId, category).firstOrNull()
    fun parsePlayerContent(json: String?): PlayResult {
        if (json.isNullOrBlank()) return PlayResult("", -1, emptyMap(), false)
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return PlayResult("", -1, emptyMap(), false)
        val parse = root.optInt("parse", 0)
        val url = root.text("url") ?: ""
        val header = root.optJSONObject("header")?.let { h ->
            buildMap { h.keys().forEach { k -> put(k, h.optString(k)) } }
        } ?: emptyMap()
        return PlayResult(url = url, parse = parse, header = header, supported = parse == 0 && url.isNotBlank())
    }
    fun parsePlayLines(item: JSONObject, sourceId: String, category: MediaType = MediaType.MOVIE): List<Line> {
        val rawName = item.text("vod_name") ?: "未知"
        val info = TitleNormalizer.parse(rawName, item.text("vod_year"), category.wire)
        return VodPlayUrlParser.parse(playFrom = item.text("vod_play_from"), playUrl = item.text("vod_play_url"), sourceId = sourceId) { index -> TitleNormalizer.episodeKey(category.wire, info.title, info.year, index) }.lines
    }
    private fun parseDetailObject(item: JSONObject, sourceId: String, category: MediaType): VodDetailPage? {
        val rawName = item.text("vod_name") ?: return null
        val info = TitleNormalizer.parse(rawName, item.text("vod_year"), category.wire)
        val parsed = VodPlayUrlParser.parse(playFrom = item.text("vod_play_from"), playUrl = item.text("vod_play_url"), sourceId = sourceId) { index -> TitleNormalizer.episodeKey(category.wire, info.title, info.year, index) }
        val detail = MediaDetail(
            summary = buildSummary(item, rawName, info, category),
            intro = VodTextSanitizer.clean(item.text("vod_content") ?: item.text("vod_blurb"), maxChars = 600),
            actors = parseStringList(item.text("vod_actor"), limit = 20, maxChars = 40),
            director = VodTextSanitizer.clean(item.text("vod_director"), maxChars = 80), doubanId = item.text("vod_douban_id"), metaSource = "tvbox",
            lines = parsed.lines)
        return VodDetailPage(
            detail = detail,
            lineMismatch = parsed.lineMismatch,
            skippedSegments = parsed.lines.sumOf { it.skippedSegments },)
    }
    private fun buildSummary(item: JSONObject, rawName: String, info: com.fanqie.media.vod.TitleInfo, mediaType: MediaType): MediaSummary = MediaSummary(
        stableKey = info.stableKey, mergeKey = info.mergeKey, title = VodTextSanitizer.clean(rawName, maxChars = 120) ?: rawName, year = info.year,
        mediaType = mediaType, cover = item.text("vod_pic") ?: item.text("vod_cover"), rating = parseRating(item),
        region = VodTextSanitizer.clean(item.text("vod_area"), maxChars = 40),
        remarks = VodTextSanitizer.clean(item.text("vod_remarks"), maxChars = 120), sourceCount = 1, bestLine = null,
        genres = parseStringList(item.text("vod_class"), limit = 8, maxChars = 24))
    private fun categoriesFrom(array: JSONArray?): List<VodCategory> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { i -> val item = array.optJSONObject(i) ?: return@mapNotNull null
            val typeId = item.text("type_id")?.toIntOrNull() ?: return@mapNotNull null
            val typeName = item.text("type_name") ?: return@mapNotNull null
            VodCategory(
                typeId = typeId, typeName = typeName, parentId = item.text("type_pid")?.toIntOrNull() ?: item.text("type_1")?.toIntOrNull(),
                mediaType = MediaType.fromTypeName(typeName))
        }
    }
    private fun parseRating(item: JSONObject): Float? {
        val raw = item.text("vod_douban_score")?.toFloatOrNull() ?: item.optDouble("vod_douban_score", Double.NaN).takeIf { !it.isNaN() }?.toFloat()
        return raw?.takeIf { it > 0f }
    }
    private fun parseStringList(raw: String?, limit: Int, maxChars: Int): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(',', '，', '/', '|', '、').mapNotNull { VodTextSanitizer.clean(it, maxChars) }.filter { it.isNotBlank() }.distinct().take(limit)
    }
    private fun JSONObject.text(key: String): String? = optString(key).trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
}
