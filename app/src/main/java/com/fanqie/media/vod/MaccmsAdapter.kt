package com.fanqie.media.vod
import org.json.*
import java.net.URLEncoder
fun interface MaccmsFetcher { fun get(url: String): String }
class MaccmsAdapter(private val fetcher: MaccmsFetcher) {
    fun list(apiBase: String): VodListPage = parseListPage(fetcher.get(buildListUrl(apiBase)))
    fun detail(apiBase: String, sourceId: String, typeId: Int, page: Int, category: MediaType): VodDetailPage? =
        parseDetailPage(fetcher.get(buildDetailUrl(apiBase, typeId, page)), sourceId, category)
    fun search(apiBase: String, sourceId: String, keyword: String, category: MediaType): List<VodDetailPage> =
        parseDetailPages(fetcher.get(buildSearchUrl(apiBase, keyword)), sourceId, category)
    fun buildListUrl(apiBase: String): String = withQuery(apiBase, "ac=list")
    fun buildDetailUrl(apiBase: String, typeId: Int, page: Int): String = withQuery(apiBase, "ac=detail&t=$typeId&pg=$page")
    fun buildDetailPageUrl(apiBase: String, page: Int): String = withQuery(apiBase, "ac=detail&pg=$page")
    fun buildFilterDetailUrl(apiBase: String, typeId: Int, page: Int, sort: String? = null, year: Int? = null, area: String? = null, lang: String? = null, state: String? = null): String {
        val query = buildString {
            append("ac=detail&t=").append(typeId)
            append("&pg=").append(page)
            if (!sort.isNullOrBlank()) append("&by=").append(URLEncoder.encode(sort, "UTF-8"))
            if (year != null && year > 0) append("&year=").append(year)
            if (!area.isNullOrBlank()) append("&area=").append(URLEncoder.encode(area, "UTF-8"))
            if (!lang.isNullOrBlank()) append("&lang=").append(URLEncoder.encode(lang, "UTF-8"))
            if (!state.isNullOrBlank()) append("&state=").append(URLEncoder.encode(state, "UTF-8"))
        }
        return withQuery(apiBase, query)
    }
    fun buildSearchUrl(apiBase: String, keyword: String): String = withQuery(apiBase, "ac=detail&wd=${URLEncoder.encode(keyword, "UTF-8")}")
    fun parseListPage(json: String, fallbackCategory: MediaType = MediaType.MOVIE): VodListPage {
        val root = JSONObject(json)
        val categories = parseCategories(root.optJSONArray("class"))
        val typeMap = categories.mapNotNull { category ->
            category.mediaType?.let { category.typeId to it }
        }.toMap()
        val array = root.optJSONArray("list") ?: JSONArray()
        val items = (0 until array.length()).mapNotNull { index -> val item = array.optJSONObject(index) ?: return@mapNotNull null
            val vodId = item.text("vod_id") ?: return@mapNotNull null
            val rawName = item.text("vod_name") ?: return@mapNotNull null
            val typeId = item.text("type_id")?.toIntOrNull()
            val mediaType = typeId?.let { typeMap[it] } ?: fallbackCategory
            val info = TitleNormalizer.parse(rawName, item.text("vod_year"), mediaType.wire)
            VodListItem(vodId = vodId, summary = buildSummary(item, rawName, info, mediaType))
        }
        val page = root.optInt("page", 1)
        val total = root.optInt("total", 0)
        val limit = root.text("limit")?.toIntOrNull() ?: 0
        val pageCount = when {
            root.has("pagecount") -> root.optInt("pagecount", 0)
            limit > 0 && total > 0 -> (total + limit - 1) / limit
            else -> 0
        }
        return VodListPage(categories = categories, items = items, page = page, pageCount = pageCount, total = total)
    }
    fun parseDetailPage(json: String, sourceId: String, category: MediaType): VodDetailPage? = parseDetailPages(json, sourceId, category).firstOrNull()
    fun parseDetailPages(json: String, sourceId: String, category: MediaType): List<VodDetailPage> {
        val root = JSONObject(json)
        val array = root.optJSONArray("list") ?: return emptyList()
        return (0 until array.length()).mapNotNull { index -> val item = array.optJSONObject(index) ?: return@mapNotNull null
            parseDetailObject(item, sourceId, category)
        }
    }
    private fun parseDetailObject(item: JSONObject, sourceId: String, category: MediaType): VodDetailPage? {
        val rawName = item.text("vod_name") ?: return null
        val info = TitleNormalizer.parse(rawName, item.text("vod_year"), category.wire)
        val parsed = VodPlayUrlParser.parse(playFrom = item.text("vod_play_from"), playUrl = item.text("vod_play_url"), sourceId = sourceId) { index ->
            TitleNormalizer.episodeKey(category.wire, info.title, info.year, index)
        }
        val detail = MediaDetail(
            summary = buildSummary(item, rawName, info, category),
            intro = VodTextSanitizer.clean(item.text("vod_content") ?: item.text("vod_blurb"), maxChars = 600),
            actors = parseStringList(item.text("vod_actor"), limit = 20, maxChars = 40),
            director = VodTextSanitizer.clean(item.text("vod_director"), maxChars = 80), doubanId = item.text("vod_douban_id"), metaSource = "maccms",
            lines = parsed.lines)
        return VodDetailPage(
            detail = detail,
            lineMismatch = parsed.lineMismatch,
            skippedSegments = parsed.lines.sumOf { it.skippedSegments },)
    }
    private fun buildSummary(item: JSONObject, rawName: String, info: TitleInfo, mediaType: MediaType): MediaSummary = MediaSummary(
        stableKey = info.stableKey, mergeKey = info.mergeKey, title = VodTextSanitizer.clean(rawName, maxChars = 120) ?: rawName, year = info.year,
        mediaType = mediaType, cover = item.text("vod_pic") ?: item.text("vod_cover"), rating = parseRating(item),
        region = VodTextSanitizer.clean(item.text("vod_area"), maxChars = 40),
        remarks = VodTextSanitizer.clean(item.text("vod_remarks"), maxChars = 120), sourceCount = 1, bestLine = null,
        genres = parseStringList(item.text("vod_class"), limit = 8, maxChars = 24))
    private fun parseCategories(array: JSONArray?): List<VodCategory> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { index -> val item = array.optJSONObject(index) ?: return@mapNotNull null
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
    private fun withQuery(apiBase: String, query: String): String {
        val base = apiBase.trim()
        val separator = when {
            base.endsWith("?") || base.endsWith("&") -> ""
            base.contains('?') -> "&"
            else -> "?"
        }
        return base + separator + query
    }
    private fun JSONObject.text(key: String): String? = optString(key).trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
}
