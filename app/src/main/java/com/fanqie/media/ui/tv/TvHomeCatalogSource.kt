package com.fanqie.media.ui.tv
import android.content.Context
import com.fanqie.media.vod.*
import kotlinx.coroutines.*
fun interface TvHomeCatalogSource { suspend fun load(): TvHomeCatalog }
val EmptyTvHomeSource: TvHomeCatalogSource = TvHomeCatalogSource { TvHomeCatalog() }
class VodTvHomeSource(context: Context, private val category: MediaType = MediaType.MOVIE) : TvHomeCatalogSource {
    private val app = context.applicationContext
    private val diskCache by lazy { VodHttpDiskCache(app) }
    private val prefs by lazy { VodSourcePrefs(app) }
    override suspend fun load(): TvHomeCatalog = withContext(Dispatchers.IO) {
        val cached = memoryCache[category]
        val now = System.currentTimeMillis()
        if (cached != null && now - cached.savedAtMs <= MEMORY_TTL_MS && cached.catalog.rows.isNotEmpty()) { return@withContext cached.catalog }
        val subscription = VodSubscriptionCache.get(app) ?: error(TvDetailCopy.NO_SUBSCRIPTION)
        val repository = VodCatalogRepository(subscription, diskCache)
        val rows = coroutineScope {
            repository.sections(category).map { section ->
                async {
                    val primary = repository.source(section.sourceId)?.takeIf { prefs.isEnabled(it.id) }
                    var items = primary?.let {
                        withTimeoutOrNull(SECTION_TIMEOUT_MS) {
                            runCatching { repository.section(section, it) }.getOrNull()
                        }.orEmpty()
                    }.orEmpty()
                    if (items.isEmpty()) {
                        val alternates = repository.sources().filter { it.id != section.sourceId && prefs.isEnabled(it.id) && it.typeId(section.category) != null }
                            .take(FALLBACK_ATTEMPTS)
                        for (alt in alternates) {
                            val altItems = withTimeoutOrNull(FALLBACK_TIMEOUT_MS) {
                                runCatching { repository.section(section, alt) }.getOrNull()
                            }.orEmpty()
                            if (altItems.isNotEmpty()) { items = altItems; break }
                        }
                    }
                    VodHomeRowUi(id = section.id, title = section.title, items = items, failed = items.isEmpty())
                }
            }.awaitAll()
        }
        val result = TvHomeCatalog(rows = TvHomeLogic.rowsFromHomeUi(rows), loading = false)
        if (result.rows.isNotEmpty()) { memoryCache[category] = CachedHome(result, System.currentTimeMillis()) }
        result
    }
    private data class CachedHome(val catalog: TvHomeCatalog, val savedAtMs: Long)
    private companion object {
        const val SECTION_TIMEOUT_MS = 6_000L
        const val FALLBACK_TIMEOUT_MS = 3_500L
        const val FALLBACK_ATTEMPTS = 2
        const val MEMORY_TTL_MS = 90_000L
        val memoryCache = java.util.concurrent.ConcurrentHashMap<MediaType, CachedHome>()
    }
}
internal class AggregateTvSource(context: Context) : TvHomeCatalogSource {
    private val sources = listOf(MediaType.MOVIE, MediaType.TV).map { it to VodTvHomeSource(context, it) }
    override suspend fun load(): TvHomeCatalog = coroutineScope {
        val rows = sources.map { (type, source) ->
            async {
                source.load().rows.map { row -> row.copy(id = type.wire + ":" + row.id)
                }
            }
        }.awaitAll().flatten()
        TvHomeCatalog(rows = rows, loading = false)
    }
}
