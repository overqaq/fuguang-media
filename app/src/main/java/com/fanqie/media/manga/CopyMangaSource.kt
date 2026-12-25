package com.fanqie.media.manga
import android.content.Context
import android.util.Log
import com.fanqie.media.core.SharedHttpClient
import com.fanqie.media.vod.VodHttpDiskCache
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.*
import org.json.*
import kotlin.coroutines.resume
class CopyMangaSource(private val config: MangaSourceConfig = DEFAULT_CONFIG) : MangaSource {
    override val id: String get() = config.id
    override val name: String get() = config.name
    private val resolution: String = config.imageResolution
    private val apiPath: String = config.apiBase
        .substringAfter("://")
        .substringAfter("/", "").trim('/').let { if (it.isEmpty()) "" else "/$it" }
    private val client = SharedHttpClient.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true).build()
    @Volatile private var lastGoodHost: String = config.primaryHost
    private var nextSlotAt = 0L
    override fun feeds(): List<MangaFeed> = listOf(
        MangaFeed("copy_latest", "最近更新", ordering = "-datetime_updated"), MangaFeed("copy_new", "最新话更新", kind = MangaFeed.KIND_NEWEST),
        MangaFeed("copy_hot", "最热漫画", ordering = "-popular"), MangaFeed("copy_rank_male", "男向周榜", kind = MangaFeed.KIND_RANKS, rankAudience = "male"),
        MangaFeed("copy_rank_female", "女向周榜", kind = MangaFeed.KIND_RANKS, rankAudience = "female"),
        MangaFeed("copy_tag_rexue", "热血向", ordering = "-popular", tag = "rexue"),
        MangaFeed("copy_tag_aiqing", "恋爱向", ordering = "-popular", tag = "aiqing"))
    override suspend fun list(feed: MangaFeed, page: Int): List<MangaSummary> = when (feed.kind) {
        MangaFeed.KIND_RANKS -> CopyMangaParser.parseWrappedList(
            apiGet(api("/ranks?type=1&date_type=${feed.rankDate}&audience_type=${feed.rankAudience}" + "&limit=$PAGE_SIZE&offset=${(page - 1).coerceAtLeast(0) * PAGE_SIZE}")),
        )
        MangaFeed.KIND_NEWEST -> CopyMangaParser.parseWrappedList(apiGet(api("/update/newest?limit=$PAGE_SIZE&offset=${(page - 1).coerceAtLeast(0) * PAGE_SIZE}")))
        else -> browse(feed.tag, feed.ordering, page)
    }
    override suspend fun browse(tag: String?, ordering: String, page: Int): List<MangaSummary> {
        val url = buildString {
            append(api("/comics?limit=$PAGE_SIZE&offset=${(page - 1).coerceAtLeast(0) * PAGE_SIZE}"))
            append("&ordering=").append(ordering.ifBlank { "-datetime_updated" })
            if (!tag.isNullOrBlank()) append("&theme=").append(tag)
            append("&_update=true")
        }
        return CopyMangaParser.parseComicList(apiGet(url))
    }
    override suspend fun search(query: String, page: Int): List<MangaSummary> {
        val url = api("/search/comic?q=${query.urlEncode()}&q_type=comic" + "&limit=$PAGE_SIZE&offset=${(page - 1).coerceAtLeast(0) * PAGE_SIZE}")
        return CopyMangaParser.parseComicList(apiGet(url))
    }
    override suspend fun detail(ref: MangaRef): MangaDetail = coroutineScope {
        val detailDeferred = async { apiGet(api("/comic2/${ref.path}"), ttlMs = CACHE_TTL_DETAIL_MS) }
        val chaptersDeferred = async { chapterList(ref) }
        val body = detailDeferred.await()
        val comic = JSONObject(body).optJSONObject("results")?.optJSONObject("comic") ?: throw IOException("详情结构异常")
        val summary = CopyMangaParser.parseComic(comic, ref.sourceId)
        val chapters = chaptersDeferred.await()
        MangaDetail(summary = summary.copy(chapterCount = chapters.size), chapters = chapters, suggestedMode = null)
    }
    private suspend fun chapterList(ref: MangaRef): List<MangaChapter> {
        val all = mutableListOf<MangaChapter>()
        var offset = 0
        while (offset < CHAPTER_HARD_CAP) {
            val url = api("/comic/${ref.path}/group/${CopyMangaConfig.GROUP}/chapters?limit=$CHAPTER_LIMIT&offset=$offset&_update=true")
            val json = JSONObject(apiGet(url, ttlMs = CACHE_TTL_DETAIL_MS)).optJSONObject("results") ?: break
            val batch = CopyMangaParser.parseChapterList(json.optJSONArray("list"), all.size)
            if (batch.isEmpty()) break
            all += batch
            val total = json.optInt("total", all.size)
            offset += CHAPTER_LIMIT
            if (all.size >= total || batch.size < CHAPTER_LIMIT) break
        }
        return all.sortedBy { it.index }
    }
    override suspend fun pages(ref: MangaRef, chapter: MangaChapter): List<MangaPage> {
        val body = apiGet(api("/comic/${ref.path}/chapter/${CopyMangaParser.uuidOf(chapter.path)}"), ttlMs = CACHE_TTL_PAGES_MS)
        val chapterJson = JSONObject(body).optJSONObject("results")?.optJSONObject("chapter") ?: throw IOException("章节正文结构异常")
        return CopyMangaParser.parsePages(chapterJson, resolution)
    }
    override suspend fun tags(): List<MangaTag> {
        val json = JSONObject(apiGet(api("/theme/comic/count?limit=100"), ttlMs = CACHE_TTL_DETAIL_MS))
            .optJSONObject("results")?.optJSONArray("list") ?: return emptyList()
        return (0 until json.length()).mapNotNull { i -> val o = json.optJSONObject(i) ?: return@mapNotNull null
            val path = o.optString("path_word")
            if (path.isBlank()) null else MangaTag(path, o.optString("name"), o.optInt("count"))
        }.sortedByDescending { it.count }
    }
    override fun imageRequest(url: String): Request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
    private suspend fun apiGet(url: String, ttlMs: Long = CACHE_TTL_LIST_MS): String {
        val pathKey = "manga://$id/${url.substringAfter("://").substringAfter('/', "")}"
        sharedDiskCache?.load(pathKey, maxAgeMs = ttlMs)?.let { return it }
        val order = buildList {
            add(lastGoodHost)
            config.mirrors.forEach { if (it != lastGoodHost) add(it) }
        }
        var lastError: Exception? = null
        for (host in order) {
            val target = url.replaceFirst(HOST_PREFIX_REGEX, "https://$host")
            val started = System.currentTimeMillis()
            try {
                val body = httpGet(withRateGate(target))
                lastGoodHost = host
                sharedDiskCache?.save(pathKey, body)
                Log.i(TAG, "MANGA_MIRROR source=$id host=$host ok=1 latency_ms=${System.currentTimeMillis() - started}" + " bytes=${body.length}")
                return body
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "MANGA_MIRROR source=$id host=$host ok=0 reason=${e.javaClass.simpleName}" + " latency_ms=${System.currentTimeMillis() - started}")
            }
        }
        throw lastError ?: IOException("全部镜像不可用")
    }
    private suspend fun withRateGate(url: String): String {
        val waitMs: Long = synchronized(this) {
            val now = System.currentTimeMillis()
            val slot = maxOf(now, nextSlotAt)
            nextSlotAt = slot + config.rateIntervalMs
            slot - now
        }
        if (waitMs > 0) kotlinx.coroutines.delay(waitMs)
        return url
    }
    private suspend fun httpGet(url: String): String = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation -> val builder = Request.Builder().url(url).header("User-Agent", USER_AGENT).header("Accept", "application/json")
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            config.headers.forEach { (key, value) -> builder.header(key, value) }
            val call = client.newCall(builder.build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) { continuation.resumeWith(Result.failure(e)) }
                    override fun onResponse(call: Call, response: Response) {
                        val result = response.use {
                            runCatching {
                                if (!it.isSuccessful) error("HTTP ${it.code}")
                                val text = it.body?.string().orEmpty()
                                if (text.isBlank()) error("空响应")
                                if (!it.request.url.host.startsWith("api.") && !it.request.url.host.startsWith("mapi.")) {
                                    error("被重定向到非 API 域名 ${it.request.url.host}")
                                }
                                text
                            }
                        }
                        continuation.resumeWith(result)
                    }
                },)
        }
    }
    private fun api(path: String): String = "https://$lastGoodHost$apiPath$path"
    internal companion object {
        const val ID = "manga-copymanga"
        const val NAME = "拷贝漫画"
        const val TAG = "FanqieManga"
        const val API_VERSION = "2026.08.21"
        const val ORIGIN = "https://2025copy.com"
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:109.0) Gecko/20100101 Firefox/114.0"
        const val PAGE_SIZE = 21
        const val CHAPTER_LIMIT = 100
        const val CHAPTER_HARD_CAP = 2000
        const val DEFAULT_RESOLUTION = "1500"
        private const val CACHE_TTL_LIST_MS = 10L * 60L * 1_000L
        private const val CACHE_TTL_DETAIL_MS = 30L * 60L * 1_000L
        private const val CACHE_TTL_PAGES_MS = 24L * 60L * 60L * 1_000L
        private val HOST_PREFIX_REGEX = Regex("https?://[^/]+")
        @Volatile private var sharedDiskCache: VodHttpDiskCache? = null
        fun attachCache(context: Context) {
            if (sharedDiskCache == null) { sharedDiskCache = VodHttpDiskCache(context.applicationContext) }
        }
        val DEFAULT_CONFIG = MangaSourceConfig(
            id = ID,
            name = NAME,
            protocol = MangaSourceConfig.PROTOCOL_COPYMANGA,
            apiBase = "https://${CopyMangaConfig.MIRRORS.first()}${CopyMangaConfig.API_PATH}",
            mirrors = CopyMangaConfig.MIRRORS,
            headers = MangaSourceConfig.COPYMANGA_DEFAULTS,
            rateIntervalMs = CopyMangaConfig.MIN_INTERVAL_MS,
            imageResolution = DEFAULT_RESOLUTION,
            priority = 100,
            nsfw = false,
            enabledByDefault = true,)
    }
}
internal object CopyMangaConfig {
    const val API_PATH = "/api/v3"
    const val GROUP = "default"
    const val MIN_INTERVAL_MS = 600L
    val MIRRORS = listOf("api.mangacopy.com", "mapi.copy20.com", "api.copy4000.com", "api.copy3000.com", "api.2026copy.com")
}
private const val RESOLUTION_REGEX = "\\d+(?=x\\.(?:jpg|webp)\$)"
internal object CopyMangaParser {
    fun parseComicList(body: String, sourceId: String = "manga-copymanga"): List<MangaSummary> {
        val root = JSONObject(body).optJSONObject("results")?.optJSONArray("list") ?: return emptyList()
        return parseComicArray(root, sourceId)
    }
    fun parseWrappedList(body: String, sourceId: String = "manga-copymanga"): List<MangaSummary> {
        val root = JSONObject(body).optJSONObject("results")?.optJSONArray("list") ?: return emptyList()
        return (0 until root.length()).mapNotNull { i -> val item = root.optJSONObject(i) ?: return@mapNotNull null
            val comic = item.optJSONObject("comic") ?: return@mapNotNull null
            val parsed = parseComic(comic, sourceId)
            parsed.copy(
                updatedAt = item.optString("datetime_created").takeIf { it.isNotBlank() } ?: parsed.updatedAt,
                popular = item.optLong("popular").takeIf { it > 0 } ?: parsed.popular,)
        }
    }
    fun parseComicArray(array: JSONArray, sourceId: String): List<MangaSummary> = (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.let { parseComic(it, sourceId) }
        }
    fun parseComic(o: JSONObject, sourceId: String): MangaSummary {
        val path = o.optString("path_word")
        val authors = o.optJSONArray("author")?.let { a ->
            (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() } }
        }.orEmpty()
        val themes = o.optJSONArray("theme")?.let { t ->
            (0 until t.length()).mapNotNull { i -> t.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() } }
        }.orEmpty()
        return MangaSummary(
            sourceId = sourceId,
            path = path,
            title = o.optString("name").ifBlank { path },
            cover = o.optString("cover").takeIf { it.isNotBlank() },
            author = authors.joinToString("、").takeIf { it.isNotBlank() },
            intro = o.optString("brief").trim().takeIf { it.isNotBlank() },
            status = o.optJSONObject("status")?.optString("display")?.takeIf { it.isNotBlank() },
            genres = themes.take(8),
            updatedAt = o.optString("datetime_updated").takeIf { it.isNotBlank() && it != "None" },
            popular = o.optLong("popular").takeIf { it > 0 },)
    }
    fun parseChapterList(array: JSONArray?, startIndex: Int = 0): List<MangaChapter> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { i -> val o = array.optJSONObject(i) ?: return@mapNotNull null
            val uuid = o.optString("uuid")
            if (uuid.isBlank()) return@mapNotNull null
            MangaChapter(
                path = "${o.optString("comic_path_word")}/chapter/$uuid",
                index = if (o.has("index")) o.optInt("index") else startIndex + i,
                title = o.optString("name").ifBlank { "第 ${startIndex + i + 1} 话" },
                dateText = o.optString("datetime_created").takeIf { it.isNotBlank() },
                pageCount = o.optInt("count"),)
        }
    }
    fun parsePages(chapter: JSONObject, resolution: String): List<MangaPage> {
        val contents = chapter.optJSONArray("contents") ?: return emptyList()
        val urls = (0 until contents.length()).mapNotNull { i ->
            contents.optJSONObject(i)?.optString("url")?.takeIf { it.isNotBlank() }
        }
        if (urls.isEmpty()) return emptyList()
        val words = chapter.optJSONArray("words")
        val ordered = if (words == null || words.length() != urls.size) {
            urls
        } else {
            urls.mapIndexed { index, url -> words.optInt(index, index) to url }.sortedBy { it.first }.map { it.second }
        }
        return ordered.mapIndexed { index, url -> MangaPage(index, applyResolution(url, resolution)) }
    }
    fun applyResolution(url: String, resolution: String): String = url.replaceFirst(Regex(RESOLUTION_REGEX), resolution)
    fun uuidOf(chapterPath: String): String = chapterPath.substringAfterLast('/')
    fun pathWordOf(chapterPath: String): String = chapterPath.substringBefore("/chapter/")
}
private fun String.urlEncode(): String = java.net.URLEncoder.encode(this, "UTF-8")
