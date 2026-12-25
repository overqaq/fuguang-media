package com.fanqie.media.vod
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.fanqie.media.core.BreakerState
import com.fanqie.media.crowd.CrowdRankingStore
import com.fanqie.media.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
data class VodDetailUi(
    val active: Boolean = false, val loading: Boolean = false, val loadingLabel: String = "", val summary: MediaSummary? = null,
    val intro: String? = null, val introExpanded: Boolean = false, val actors: List<String> = emptyList(), val director: String? = null,
    val rating: Float? = null, val sources: List<VodDetailSourceUi> = emptyList(), val lines: Map<String, Line> = emptyMap(),
    val selectedSourceId: String? = null, val episodes: List<Episode> = emptyList(), val selectedEpisodeIndex: Int = 1,
    val resumeEpisode: Int? = null, val favorite: Boolean = false, val manualSourcePick: Boolean = false, val partial: Int = 0,
    val error: String? = null) {
    val selectedSource: VodDetailSourceUi?
        get() = sources.firstOrNull { it.sourceId == selectedSourceId }
    fun episode(index: Int): Episode? = episodes.firstOrNull { it.index == index }
    fun playRequest(): VodPlayRequest? {
        val summary = summary ?: return null
        return VodPlayRequest(summary = summary, episodeIndex = selectedEpisodeIndex, sourceId = selectedSourceId, explicitSource = manualSourcePick && selectedSourceId != null)
    }
}
data class VodPlayRequest(val summary: MediaSummary, val episodeIndex: Int, val sourceId: String?, val explicitSource: Boolean)
class VodDetailCoordinator(
    context: Context,
    private val scope: CoroutineScope,
    private val prefs: VodSourcePrefs,
    private val poolState: () -> VodPoolState,
    private val breakerState: (String) -> BreakerState,
    private val historyDao: HistoryDao? = null,
    private val favoriteDao: FavoriteDao? = null,
    mediaMetaDao: MediaMetaDao? = null,
    private val onPlay: (MediaSummary, Int, String?, Boolean) -> Unit = { _, _, _, _ -> },) {
    private val app = context.applicationContext
    private var repository: VodCatalogRepository? = null
    @Volatile private var subscriptionMissing = false
    private suspend fun repository(): VodCatalogRepository? {
        repository?.let { return it }
        if (subscriptionMissing) return null
        val subscription = VodSubscriptionCache.get(app) ?: run { subscriptionMissing = true; return null }
        return VodCatalogRepository(subscription, VodHttpDiskCache(app)).also { repository = it }
    }
    private val metaStore = VodMetaStore(mediaMetaDao)
    private val adPrefs = VodAdPrefs(app)
    private val _state = MutableStateFlow(VodDetailUi())
    val state: StateFlow<VodDetailUi> = _state
    private var loadJob: Job? = null
    private var lastSummary: MediaSummary? = null
    fun open(summary: MediaSummary) {
        loadJob?.cancel()
        lastSummary = summary
        _state.value = VodDetailUi(active = true, loading = true, summary = summary)
        Log.i(TAG, "DETAIL_OPEN stable=${summary.stableKey} type=${summary.mediaType.wire}")
        loadJob = scope.launch { load(summary) }
    }
    fun retry() { lastSummary?.let(::open) }
    fun close() {
        loadJob?.cancel()
        loadJob = null
        lastSummary = null
        _state.value = VodDetailUi()
        Log.i(TAG, "DETAIL_CLOSE")
    }
    fun toggleIntro() {
        _state.update { it.copy(introExpanded = !it.introExpanded) }
    }
    fun toggleAdMark(sourceId: String) {
        val row = _state.value.sources.firstOrNull { it.sourceId == sourceId } ?: return
        val next = !row.hasAd
        adPrefs.setHasAd(row.sourceName, next)
        Log.i(TAG, "DETAIL_AD_MARK source=$sourceId name=${row.sourceName} hasAd=$next")
        retry()
    }
    fun selectSource(sourceId: String) {
        _state.update { current ->
            if (current.sources.none { it.sourceId == sourceId }) return@update current
            Log.i(TAG, "DETAIL_SOURCE stable=${current.summary?.stableKey ?: ""} source=$sourceId")
            current.copy(selectedSourceId = sourceId, manualSourcePick = true, episodes = current.lines[sourceId]?.episodes.orEmpty(), selectedEpisodeIndex = 1)
        }
    }
    fun selectEpisode(index: Int) {
        _state.update { current ->
            if (current.episodes.none { it.index == index }) current
            else current.copy(selectedEpisodeIndex = index)
        }
    }
    fun playSelected() {
        val request = _state.value.playRequest() ?: return
        onPlay(request.summary, request.episodeIndex, request.sourceId, request.explicitSource)
    }
    fun toggleFavorite() {
        val current = _state.value
        val summary = current.summary ?: return
        val dao = favoriteDao ?: return
        scope.launch {
            val key = summary.stableKey
            val existing = runCatching {
                dao.find(summary.mediaType.wire, key)
            }.getOrNull()
            if (existing == null) {
                val order = runCatching { dao.maxSortOrder() }.getOrDefault(0) + 1
                dao.upsert(
                    FavoriteEntity(
                        categoryId = summary.mediaType.wire, stableKey = key, title = summary.title, cover = summary.cover, sortOrder = order,
                        updatedAt = System.currentTimeMillis()),)
                Log.i(TAG, "FAVORITE_ADD stable=$key title=${summary.title}")
            } else {
                dao.delete(summary.mediaType.wire, key)
                Log.i(TAG, "FAVORITE_REMOVE stable=$key title=${summary.title}")
            }
            _state.update { it.copy(favorite = existing == null) }
        }
    }
    private suspend fun load(summary: MediaSummary) {
        val repo = repository()
        if (repo == null) { fail("影视源订阅不可用"); return }
        val rows = poolState().sources.associateBy { it.id }
        val sources = repo.sources()
        val candidates = VodCandidates.build(sources, rows, prefs::isEnabled, breakerState, prior = CrowdRankingStore::priorMs)
        val plan = VodPlaybackResolver.rank(candidates)
        if (plan.isEmpty()) {
            _state.update { it.copy(loading = false, error = VodDetailMerge.NO_SOURCE_TEXT) }
            Log.w(TAG, "DETAIL_MISS stable=${summary.stableKey} reason=no_source")
            return
        }
        val rememberedDeferred = scope.async(Dispatchers.IO) {
            runCatching { historyDao?.find(summary.mediaType.wire, summary.stableKey)?.lastEpisode }.getOrNull()
        }
        val favoriteDeferred = scope.async(Dispatchers.IO) {
            runCatching { favoriteDao?.find(summary.mediaType.wire, summary.stableKey) != null }.getOrDefault(false)
        }
        val resolvedMap = java.util.concurrent.ConcurrentHashMap<String, VodDetailPage>()
        plan.forEach { candidate ->
            VodDetailCache.get(summary.mediaType.wire, summary.stableKey, candidate.id)?.let { cached -> resolvedMap[candidate.id] = cached
            }
        }
        suspend fun publish(phase: String, snapshot: Map<String, VodDetailPage>, totalQueried: Int, finalPass: Boolean) {
            val remembered = rememberedDeferred.await()
            val favorite = favoriteDeferred.await()
            val measured = VodCandidates.facts(
                sources,
                rows,
                breakerState,
                prefs::isEnabled,
                prior = CrowdRankingStore::priorMs,
                hasAd = { name, server -> adPrefs.hasAd(name, server) },
                adKnown = { name, server -> adPrefs.isKnown(name, server) },)
            val merged = VodDetailMerge.merge(measured, snapshot, null, summary.stableKey)
            if (merged.sources.isEmpty()) {
                if (finalPass) {
                    _state.update { it.copy(loading = false, error = VodDetailMerge.NO_SOURCE_TEXT) }
                    Log.w(TAG, "DETAIL_MISS stable=${summary.stableKey} fetched=${snapshot.size} sources=0")
                }
                return
            }
            val selected = merged.selectedSourceId
            val page = selected?.let { snapshot[it] }
            val detail = page?.detail
            if (finalPass) {
                detail?.let { runCatching { metaStore.save(summary, it) } }
            }
            val episodes = merged.episodes
            val rating = detail?.summary?.rating ?: summary.rating
            val startEpisode = VodPlayPlanner.pickEpisode(summary.mediaType, episodes, remembered)?.index ?: 1
            _state.update { current -> val keepManual = current.manualSourcePick && current.selectedSourceId != null &&
                    merged.lines.containsKey(current.selectedSourceId)
                val nextSelected = if (keepManual) current.selectedSourceId else selected
                val nextEpisodes = if (keepManual) {
                    merged.lines[nextSelected]?.episodes.orEmpty()
                } else { episodes }
                current.copy(
                    loading = false,
                    error = null,
                    summary = detail?.summary ?: summary,
                    intro = detail?.intro ?: current.intro,
                    actors = detail?.actors.orEmpty().ifEmpty { current.actors },
                    director = detail?.director ?: current.director,
                    rating = rating,
                    sources = merged.sources.map { row -> row.copy(adMarked = adPrefs.isMarked(row.sourceName))
                    },
                    lines = merged.lines,
                    selectedSourceId = nextSelected,
                    episodes = nextEpisodes,
                    selectedEpisodeIndex = if (keepManual) current.selectedEpisodeIndex else startEpisode,
                    resumeEpisode = remembered,
                    favorite = favorite,
                    partial = (totalQueried - snapshot.size).coerceAtLeast(0),)
            }
            val row = merged.sources.firstOrNull { it.sourceId == selected }
            if (phase == "measured") { prefetchStartupLines(repo, plan, snapshot, summary, remembered, selected) }
            Log.i(
                TAG,
                "DETAIL_READY phase=$phase stable=${summary.stableKey} sources=${merged.sources.size}" +
                    " selected=${selected ?: "-"} line=${row?.lineName ?: "-"}" + " episodes=${row?.episodeCount ?: 0} skipped=${row?.skippedSegments ?: 0}" +
                    " latencies=" + merged.sources.joinToString(",") { source ->
                        "${source.sourceId}:${source.latencyMs ?: -1}"
                    } + " meta=${VodDetailMerge.metadataVisible(rating, detail?.director, detail?.actors.orEmpty())}" + " intro_len=${detail?.intro?.length ?: 0}" +
                    " intro_expandable=${VodDetailMerge.introExpandable(detail?.intro)}",)
        }
        val publishedFast = java.util.concurrent.atomic.AtomicBoolean(false)
        if (resolvedMap.isNotEmpty()) { publishedFast.set(true); publish("cached", HashMap(resolvedMap), plan.size, finalPass = false) }
        val missingPlan = plan.filter { !resolvedMap.containsKey(it.id) }
        if (missingPlan.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                coroutineScope {
                    missingPlan.map { candidate ->
                        async {
                            val page = fetchDetail(repo, candidate, summary)
                            if (page != null) {
                                resolvedMap[candidate.id] = page
                                VodDetailCache.put(summary.mediaType.wire, summary.stableKey, candidate.id, page)
                                VodDetailCache.put(page.detail.summary.mediaType.wire, page.detail.summary.stableKey, candidate.id, page)
                                if (publishedFast.compareAndSet(false, true)) { publish("first_hit", HashMap(resolvedMap), plan.size, finalPass = false) }
                            }
                        }
                    }.awaitAll()
                }
            }
        }
        val resolved = HashMap(resolvedMap)
        val remembered = rememberedDeferred.await()
        publish("instant", resolved, plan.size, finalPass = true)
        if (resolved.isNotEmpty()) { measureMediaLatency(repo, plan, resolved, summary, remembered); publish("measured", resolved, plan.size, finalPass = true) }
    }
    private suspend fun measureMediaLatency(repo: VodCatalogRepository, plan: List<PlaybackCandidate>, resolved: Map<String, VodDetailPage>, summary: MediaSummary, remembered: Int?) {
        val targets = plan.mapNotNull { candidate -> val source = repo.source(candidate.id) ?: return@mapNotNull null
            val line = resolved[candidate.id]?.detail?.lines?.let(VodPlayPlanner::pickLine) ?: return@mapNotNull null
            val episode = VodPlayPlanner.pickEpisode(summary.mediaType, line.episodes, remembered) ?: return@mapNotNull null
            Triple(candidate, source, episode)
        }
        if (targets.isEmpty()) return
        withContext(Dispatchers.IO) {
            coroutineScope {
                targets.map { (candidate, source, episode) ->
                    async {
                        val wall = SystemClock.elapsedRealtime()
                        val ms = VodMediaWarmup.measureTtfB(url = episode.playUrl, headers = VodCandidates.headers(source), timeoutMs = TTFB_TIMEOUT_MS)
                        val wallMs = SystemClock.elapsedRealtime() - wall
                        VodLatencyRegistry.record(candidate.id, ms ?: wallMs)
                        Log.i(TAG, "VOD_TTFB source=${candidate.id} ep=${episode.index}" + " ttf_ms=${ms ?: -1} wall_ms=$wallMs ok=${ms != null}")
                    }
                }.awaitAll()
            }
        }
        val order = plan.map { it.id to VodLatencyRegistry.mediaLatency(it.id) }.joinToString(",") { (id, ms) -> "$id:${ms ?: -1}" }
        Log.i(TAG, "VOD_TTFB_RANK stable=${summary.stableKey} measured=$order")
    }
    private fun prefetchStartupLines(
        repo: VodCatalogRepository, plan: List<PlaybackCandidate>, resolved: Map<String, VodDetailPage>, summary: MediaSummary, remembered: Int?,
        selectedSourceId: String?) {
        val targets = plan.take(VodPlaybackResolver.MAX_CANDIDATES).mapNotNull { candidate -> val source = repo.source(candidate.id) ?: return@mapNotNull null
                val line = resolved[candidate.id]?.detail?.lines?.let(VodPlayPlanner::pickLine) ?: return@mapNotNull null
                val episode = VodPlayPlanner.pickEpisode(summary.mediaType, line.episodes, remembered) ?: return@mapNotNull null
                Triple(candidate, source, episode)
            }
        if (targets.isEmpty()) return
        val headId = selectedSourceId ?: targets.first().first.id
        scope.launch(Dispatchers.IO) {
            coroutineScope {
                targets.mapIndexed { index, (candidate, source, episode) ->
                    async {
                        val headers = VodCandidates.headers(source)
                        if (candidate.id == headId || index == 0) {
                            val warmup = VodMediaWarmup.prefetch(url = episode.playUrl, headers = headers, timeoutMs = PREFETCH_TIMEOUT_MS)
                            VodMediaWarmup.logPrefetch(candidate.id, rank = 1, warmup = warmup)
                            warmup.firstSegmentMs?.let { segment ->
                                if (VodLatencyRegistry.mediaLatency(candidate.id) == null) {
                                    VodLatencyRegistry.record(candidate.id, (warmup.masterMs ?: 0L) + segment)
                                }
                            }
                        } else {
                            VodMediaWarmup.warmMaster(url = episode.playUrl, headers = headers, timeoutMs = PREFETCH_TIMEOUT_MS)
                            Log.i(TAG, "VOD_PREFETCH source=${candidate.id} rank=${index + 1}" + " via=player_stack master_only=true")
                        }
                    }
                }.awaitAll()
            }
        }
    }
    private suspend fun fetchDetail(repo: VodCatalogRepository, candidate: PlaybackCandidate, summary: MediaSummary): VodDetailPage? {
        val source = repo.source(candidate.id) ?: return null
        val keywords = VodPlayPlanner.searchKeywords(summary)
        for (query in keywords) {
            val pages = withTimeoutOrNull(DETAIL_FETCH_TIMEOUT_MS) {
                runCatching {
                    repo.searchDetails(source, query, summary.mediaType)
                }.getOrNull()
            }.orEmpty()
            val hit = VodPlayPlanner.pickDetail(pages, summary)
            if (hit != null) return hit
        }
        return null
    }
    private fun fail(message: String) {
        _state.update { it.copy(loading = false, error = message) }
        Log.w(TAG, "DETAIL_ERROR stable=${lastSummary?.stableKey ?: ""} err=$message")
    }
    private companion object {
        const val TAG = "FanqieRoute"
        const val DETAIL_FETCH_TIMEOUT_MS = 6_000L
        const val TTFB_TIMEOUT_MS = 2_000
        const val PREFETCH_TIMEOUT_MS = 2_500
    }
}
