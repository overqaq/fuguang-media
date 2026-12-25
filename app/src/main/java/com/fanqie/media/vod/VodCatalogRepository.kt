package com.fanqie.media.vod
import android.util.Log
import com.fanqie.media.core.SharedHttpClient
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
internal class VodFetchPolicy(val forceNetwork: Boolean) : AbstractCoroutineContextElement(Key) {
    @Volatile var servedFromCache: Boolean = false
    companion object Key : CoroutineContext.Key<VodFetchPolicy>
}
class VodCatalogRepository(private val subscription: VodSubscription, private val diskCache: VodHttpDiskCache? = null) {
    @Volatile var forceNetwork: Boolean = false
    @Volatile var servedFromCache: Boolean = false
    private val client = SharedHttpClient.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true).build()
    private val adapter = MaccmsAdapter(
        MaccmsFetcher { error("sync fetch is not used; use VodCatalogRepository.fetch") },)
    fun sources(): List<VodSourceConfig> = subscription.sources.sortedByDescending { it.priority }
    fun source(id: String): VodSourceConfig? = subscription.sources.firstOrNull { it.id == id }
    fun sections(category: MediaType): List<HomeSection> = subscription.homeSections.filter { it.category == category }
    suspend fun section(section: HomeSection, source: VodSourceConfig): List<MediaSummary> {
        val typeId = source.typeId(section.category) ?: return emptyList()
        val json = fetch(source, adapter.buildFilterDetailUrl(apiBase = source.apiBase, typeId = typeId, page = section.page, sort = section.sort,))
        return adapter.parseDetailPages(json, source.id, section.category).take(section.limit).map { it.detail.summary }
    }
    suspend fun categories(source: VodSourceConfig): List<VodCategory> = adapter.parseListPage(fetch(source, adapter.buildListUrl(source.apiBase))).categories
    suspend fun browse(source: VodSourceConfig, category: MediaType, typeId: Int, page: Int, sort: String, year: Int?, area: String?, lang: String? = null, state: String? = null): List<MediaSummary> {
        val json = fetch(
            source,
            adapter.buildFilterDetailUrl(apiBase = source.apiBase, typeId = typeId, page = page, sort = sort, year = year, area = area, lang = lang, state = state),)
        return adapter.parseDetailPages(json, source.id, category).map { it.detail.summary }
    }
    suspend fun search(source: VodSourceConfig, keyword: String): List<MediaSummary> = searchDetails(source, keyword).map { it.detail.summary }
    suspend fun searchDetails(source: VodSourceConfig, keyword: String, category: MediaType = MediaType.MOVIE): List<VodDetailPage> {
        val json = fetch(source, adapter.buildSearchUrl(source.apiBase, keyword))
        return adapter.parseDetailPages(json, source.id, category)
    }
    private suspend fun fetch(source: VodSourceConfig, url: String): String {
        val policy = coroutineContext[VodFetchPolicy]
        val bypassCache = policy?.forceNetwork ?: forceNetwork
        if (!bypassCache) {
            diskCache?.load(url)?.let { cached ->
                if (policy != null) policy.servedFromCache = true
                servedFromCache = true
                Log.i(CACHE_TAG, "HTTP_CACHE_HIT ${url.take(90)} bytes=${cached.length}")
                return cached
            }
        }
        val body = fetchNetwork(source, url)
        diskCache?.save(url, body)
        return body
    }
    private suspend fun fetchNetwork(source: VodSourceConfig, url: String): String = suspendCancellableCoroutine { continuation ->
            val call = client.newCall(buildRequest(source, url))
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) { continuation.resumeWith(Result.failure(e)) }
                    override fun onResponse(call: Call, response: Response) {
                        val result = response.use {
                            runCatching {
                                if (!it.isSuccessful) error("HTTP ${it.code}")
                                it.body?.string() ?: error("empty body")
                            }
                        }
                        continuation.resumeWith(result)
                    }
                },)
        }
    private fun buildRequest(source: VodSourceConfig, url: String): Request {
        val builder = Request.Builder().url(url).header("User-Agent", source.headers["User-Agent"] ?: DEFAULT_UA)
        if (source.needsReferer) builder.header("Referer", source.apiBase)
        source.headers.forEach { (key, value) ->
            if (!key.equals("User-Agent", ignoreCase = true)) builder.header(key, value)
        }
        return builder.build()
    }
    private companion object { const val DEFAULT_UA = "Mozilla/5.0 (Linux; Android 14) Fuguang/0.5"; const val CACHE_TAG = "FanqieVodCache" }
}
