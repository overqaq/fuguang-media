package com.fanqie.media.ui.tv
import android.content.Context
import android.util.Log
import com.fanqie.media.crowd.CrowdRankingStore
import com.fanqie.media.vod.*
import kotlinx.coroutines.*
fun interface TvDetailCatalogSource { suspend fun load(request: TvDetailRequest): TvDetailContent }
class VodTvDetailSource(context: Context) : TvDetailCatalogSource {
    private val app = context.applicationContext
    private val diskCache by lazy { VodHttpDiskCache(app) }
    override suspend fun load(request: TvDetailRequest): TvDetailContent = withContext(Dispatchers.IO) {
        val subscription = VodSubscriptionCache.get(app) ?: error(TvDetailCopy.NO_SUBSCRIPTION)
        val repository = VodCatalogRepository(subscription, diskCache)
        val summary = request.toSummary()
        val sources = repository.sources().take(MAX_DETAIL_SOURCES)
        if (sources.isEmpty()) error(TvDetailCopy.NO_SOURCE)
        val (hits, related, favorite) = coroutineScope {
            val hitsDeferred = sources.map { source ->
                async {
                    val cached = VodDetailCache.get(summary.mediaType.wire, summary.stableKey, source.id)
                    val page = cached ?: fetchDetail(repository, source, summary)?.also { fresh ->
                        VodDetailCache.put(summary.mediaType.wire, summary.stableKey, source.id, fresh)
                        VodDetailCache.put(fresh.detail.summary.mediaType.wire, fresh.detail.summary.stableKey, source.id, fresh)
                    }
                    source to page
                }
            }
            val relatedDeferred = async { relatedFor(repository, request, summary) }
            val favoriteDeferred = async {
                val favoriteDao = runCatching {
                    val db = (app as? com.fanqie.media.FanqieApp)?.database ?: com.fanqie.media.data.FanqieDatabase.build(app)
                    db.favoriteDao()
                }.getOrNull()
                favoriteDao?.let { dao ->
                    runCatching {
                        dao.find(request.mediaType.wire, request.stableKey) != null
                    }.getOrDefault(false)
                } == true
            }
            val resolvedHits = hitsDeferred.awaitAll().mapNotNull { (source, page) -> page?.let { source to it } }
            Triple(resolvedHits, relatedDeferred.await(), favoriteDeferred.await())
        }
        if (hits.isEmpty()) {
            Log.w(TAG, "TVDETAIL_MISS title=${summary.title} sources=${sources.size}")
            error(TvDetailCopy.NO_SOURCE)
        }
        val (_, primary) = hits.first()
        val detail = primary.detail
        fun latencyOf(sourceId: String): Long? = VodLatencyRegistry.mediaLatency(sourceId) ?: CrowdRankingStore.priorMs(sourceId)
        val adPrefs = runCatching { com.fanqie.media.vod.VodAdPrefs(app) }.getOrNull()
        val rows = hits.map { (source, page) -> val line = VodPlayPlanner.pickLine(page.detail.lines)
            val latency = latencyOf(source.id)
            TvDetailSourceRow(
                sourceId = source.id,
                label = VodDetailMerge.label(source.name, latency),
                episodeCount = line?.episodes?.size ?: 0,
                latencyMs = latency,
                healthScore = line?.healthScore?.takeIf { it > 0f },
                sourceName = source.name,
                hasAd = adPrefs?.hasAd(source.name) ?: true,)
        }
        val episodes = VodPlayPlanner.pickLine(detail.lines)?.episodes.orEmpty()
        val sourceLines = hits.associate { (source, page) -> source.id to page.detail.lines.filter { it.episodes.isNotEmpty() }.map { line -> TvDetailLineRow(
                        lineName = line.lineName,
                        episodeCount = line.episodes.size,
                        healthScore = line.healthScore.takeIf { it > 0f },
                        latencyMs = latencyOf(line.sourceId),
                        episodes = line.episodes,)
                }
        }
        val lineRows = sourceLines[rows.first().sourceId].orEmpty()
        val selectedLineIndex = lineRows.indexOfFirst { it.episodes == episodes }.coerceAtLeast(0)
        val notice = TvDetailLogic.partialNotice(sources.size - hits.size)
        Log.i(
            TAG,
            "TVDETAIL_READY title=${summary.title} sources=${hits.size}/${sources.size}" + " line=${detail.lines.size} episodes=${episodes.size}" + " related=${related.size} intro_len=${detail.intro?.length ?: 0}"
        )
        TvDetailContent(
            request = request,
            title = VodTextSanitizer.clean(detail.summary.title, maxChars = 60) ?: request.title,
            mediaType = detail.summary.mediaType,
            year = detail.summary.year ?: request.year,
            region = detail.summary.region ?: request.region,
            genres = detail.summary.genres.ifEmpty { request.genres }.mapNotNull { VodTextSanitizer.clean(it, maxChars = 12) }.distinct().take(3),
            intro = VodTextSanitizer.clean(detail.intro, maxChars = 600),
            cover = detail.summary.cover ?: request.cover,
            sources = rows,
            selectedSourceId = rows.first().sourceId,
            episodes = episodes,
            related = related,
            notice = notice,
            lines = lineRows,
            selectedLineIndex = selectedLineIndex,
            sourceLines = sourceLines,
            favorite = favorite,)
    }
    private suspend fun fetchDetail(repository: VodCatalogRepository, source: VodSourceConfig, summary: MediaSummary): VodDetailPage? {
        for (query in VodPlayPlanner.searchKeywords(summary)) {
            val pages = withTimeoutOrNull(DETAIL_FETCH_TIMEOUT_MS) {
                runCatching {
                    repository.searchDetails(source, query, summary.mediaType)
                }.getOrNull()
            }.orEmpty()
            VodPlayPlanner.pickDetail(pages, summary)?.let { return it }
        }
        return null
    }
    private suspend fun relatedFor(repository: VodCatalogRepository, request: TvDetailRequest, summary: MediaSummary): List<MediaSummary> {
        val section = repository.sections(request.mediaType).firstOrNull { repository.source(it.sourceId) != null } ?: return emptyList()
        val source = repository.source(section.sourceId) ?: return emptyList()
        val items = withTimeoutOrNull(RELATED_FETCH_TIMEOUT_MS) {
            runCatching { repository.section(section, source) }.getOrNull()
        }.orEmpty()
        return items.asSequence().filter { it.stableKey != summary.stableKey && it.title != summary.title }.distinctBy { it.stableKey }
            .take(TvDetailLogic.RELATED_LIMIT).toList()
    }
    private companion object {
        const val TAG = "FanqieTv"
        const val MAX_DETAIL_SOURCES = 3
        const val DETAIL_FETCH_TIMEOUT_MS = 6_000L
        const val RELATED_FETCH_TIMEOUT_MS = 4_000L
    }
}
