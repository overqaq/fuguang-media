package com.fanqie.media.vod
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.fanqie.media.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
data class VodHomeRowUi(val id: String, val title: String, val items: List<MediaSummary>, val failed: Boolean, val sort: String = VodCatalogCoordinator.SORT_TIME)
data class VodHomeUi(val category: MediaType, val loading: Boolean = true, val rows: List<VodHomeRowUi> = emptyList(), val loaded: Boolean = false)
data class VodTypeChip(val typeId: Int?, val name: String)
data class VodBrowseUi(
    val category: MediaType = MediaType.MOVIE, val loading: Boolean = false, val loadingMore: Boolean = false,
    val chips: List<VodTypeChip> = listOf(VodTypeChip(null, "全部")), val selectedTypeId: Int? = null, val year: Int? = null, val area: String? = null,
    val sort: String = VodCatalogCoordinator.SORT_TIME, val lang: String? = null, val mediaState: String? = null,
    val items: List<MediaSummary> = emptyList(), val page: Int = 0, val end: Boolean = false, val error: Boolean = false)
data class VodSearchUi(
    val query: String = "", val searching: Boolean = false, val searched: Boolean = false, val results: List<MediaSummary> = emptyList(),
    val partial: Boolean = false, val errors: Int = 0, val tookMs: Long = 0)
data class VodUiState(
    val movie: VodHomeUi = VodHomeUi(MediaType.MOVIE), val tv: VodHomeUi = VodHomeUi(MediaType.TV), val anime: VodHomeUi = VodHomeUi(MediaType.ANIME),
    val shortDrama: VodHomeUi = VodHomeUi(MediaType.SHORT), val browse: VodBrowseUi = VodBrowseUi(), val search: VodSearchUi = VodSearchUi()) {
    fun home(category: MediaType): VodHomeUi = when (category) {
        MediaType.TV -> tv
        MediaType.ANIME -> anime
        MediaType.SHORT -> shortDrama
        else -> movie
    }
}
class VodCatalogCoordinator(
    context: Context,
    private val scope: CoroutineScope,
    private val breakerState: (String) -> BreakerState = { BreakerState.CLOSED },) {
    private val appContext = context.applicationContext
    private val appStart = SystemClock.elapsedRealtime()
    private val prefs = VodSourcePrefs(context)
    private var repository: VodCatalogRepository? = null
    @Volatile private var subscriptionMissing = false
    private suspend fun repository(): VodCatalogRepository? {
        repository?.let { return it }
        if (subscriptionMissing) return null
        val subscription = VodSubscriptionCache.get(appContext) ?: run { subscriptionMissing = true; return null }
        return VodCatalogRepository(subscription, VodHttpDiskCache(appContext)).also { repository = it }
    }
    private fun repositoryUnavailable(): Boolean = repository == null && subscriptionMissing
    private val _state = MutableStateFlow(VodUiState())
    val state: StateFlow<VodUiState> = _state
    private val homeJobs = mutableMapOf<MediaType, Job>()
    private val homeLogged = mutableSetOf<MediaType>()
    private val homeNetRefreshed = mutableSetOf<MediaType>()
    private var browseJob: Job? = null
    private var searchJob: Job? = null
    fun start() {
        ensureHome(MediaType.MOVIE)
        scope.launch {
            delay(HOME_PREFETCH_DELAY_MS)
            ensureHome(MediaType.TV)
            ensureHome(MediaType.ANIME)
            ensureHome(MediaType.SHORT)
        }
    }
    private fun fallbackSections(repo: VodCatalogRepository, category: MediaType): List<HomeSection> {
        val enabled = repo.sources().filter { prefs.isEnabled(it.id) && it.typeId(category) != null }
        if (enabled.isEmpty()) return emptyList()
        val label = when (category) {
            MediaType.MOVIE -> "电影"
            MediaType.TV -> "剧集"
            MediaType.ANIME -> "动漫"
            MediaType.SHORT -> "短剧"
        }
        val plans = listOf(
            Triple("latest", "最新$label", SORT_TIME),
            Triple("hot", "热门$label", SORT_HITS),
            Triple("score", "高分$label", SORT_SCORE),
            Triple("more", "更多$label", SORT_TIME),
        )
        return plans.mapIndexed { index, plan ->
            val (prefix, title, sort) = plan
            HomeSection(
                id = "$prefix-${category.wire}", title = title, category = category, sourceId = enabled[index % enabled.size].id,
                sort = sort, page = if (prefix == "more") 2 else 1, limit = 20)
        }
    }
    fun ensureHome(category: MediaType) {
        if (repositoryUnavailable()) return
        if (_state.value.home(category).loaded) return
        if (homeJobs[category]?.isActive == true) return
        homeJobs[category] = scope.launch {
            val fromDisk = loadHome(category, forceNetwork = false)
            if (fromDisk && homeNetRefreshed.add(category)) { loadHome(category, forceNetwork = true) }
        }
    }
    fun refreshHome(category: MediaType) {
        if (repositoryUnavailable()) return
        homeJobs[category]?.cancel()
        homeJobs[category] = scope.launch { loadHome(category, forceNetwork = true) }
    }
    private suspend fun fetchSectionWithFallback(repo: VodCatalogRepository, section: HomeSection, primary: VodSourceConfig): List<MediaSummary>? {
        val started = SystemClock.elapsedRealtime()
        val first = withTimeoutOrNull(HOME_SECTION_BUDGET_MS) {
            runCatching { repo.section(section, primary) }.getOrNull()
        }
        if (!first.isNullOrEmpty()) return first
        val firstMs = SystemClock.elapsedRealtime() - started
        Log.w(TAG_BOOT, "HOME_SECTION_SLOW section=${section.id} source=${primary.id} ms=$firstMs" + " items=${first?.size ?: 0} 换源重试")
        val alternates = repo.sources().filter { it.id != primary.id && prefs.isEnabled(it.id) && it.typeId(section.category) != null }.take(HOME_FALLBACK_ATTEMPTS)
        for (alt in alternates) {
            val altStarted = SystemClock.elapsedRealtime()
            val items = withTimeoutOrNull(HOME_FALLBACK_BUDGET_MS) {
                runCatching { repo.section(section, alt) }.getOrNull()
            }
            if (!items.isNullOrEmpty()) {
                Log.i(
                    TAG_BOOT,
                    "HOME_SECTION_FALLBACK section=${section.id} from=${primary.id} to=${alt.id}" + " ms=${SystemClock.elapsedRealtime() - started} items=${items.size}"
                )
                return items
            }
        }
        Log.w(
            TAG_BOOT,
            "HOME_SECTION_FAIL section=${section.id} source=${primary.id}" + " tried=${alternates.joinToString(",") { it.id }} ms=${SystemClock.elapsedRealtime() - started}"
        )
        return first
    }
    private suspend fun loadHome(category: MediaType, forceNetwork: Boolean): Boolean {
        val repo = repository() ?: return false
        val hadRows = _state.value.home(category).rows.isNotEmpty()
        if (!hadRows) {
            updateHome(category) { it.copy(loading = true) }
        }
        val policy = VodFetchPolicy(forceNetwork = forceNetwork)
        val sections = repo.sections(category).ifEmpty { fallbackSections(repo, category) }
        val started = SystemClock.elapsedRealtime()
        val slots = arrayOfNulls<VodHomeRowUi>(sections.size)
        val slotLock = Any()
        val rows = withContext(policy) {
            coroutineScope {
                sections.mapIndexed { index, section ->
                    async {
                        val source = repo.source(section.sourceId)
                        val row = if (source == null || !prefs.isEnabled(source.id)) {
                            Log.w(TAG_BOOT, "HOME_SECTION_FAIL section=${section.id} reason=source_disabled source=${section.sourceId}")
                            VodHomeRowUi(section.id, section.title, emptyList(), failed = true, sort = section.sort)
                        } else {
                            val items = fetchSectionWithFallback(repo, section, source)
                            VodHomeRowUi(id = section.id, title = section.title, items = items.orEmpty().distinctBy { it.stableKey }, failed = items == null || items.isEmpty(), sort = section.sort)
                        }
                        if (!hadRows && !row.failed) {
                            val snapshot = synchronized(slotLock) { slots[index] = row; slots.filterNotNull() }
                            if (snapshot.isNotEmpty()) {
                                updateHome(category) { it.copy(loading = false, rows = snapshot) }
                            }
                        }
                        row
                    }
                }.awaitAll()
            }
        }
        val fromDisk = policy.servedFromCache && !forceNetwork
        updateHome(category) { it.copy(loading = false, loaded = true, rows = rows) }
        if (homeLogged.add(category)) {
            val cards = rows.sumOf { it.items.size }
            val failed = rows.count { it.failed }
            Log.i(
                TAG_BOOT,
                "HOME_READY category=${category.wire} cards=$cards" + " elapsed_ms=${SystemClock.elapsedRealtime() - appStart}" + " sections=${rows.size} failed=$failed" + " load_ms=${SystemClock.elapsedRealtime() - started}"
            )
            ColdStartTrace.mark("vod_home_ready", "category=${category.wire} cards=$cards load_ms=${SystemClock.elapsedRealtime() - started}")
        }
        Log.i(
            "FanqieVodCache",
            "HOME_PASS category=${category.wire} from_disk=$fromDisk" + " cards=${rows.sumOf { it.items.size }} ms=${SystemClock.elapsedRealtime() - started}",)
        return fromDisk
    }
    fun openBrowse(category: MediaType, presetSort: String? = null) {
        if (repositoryUnavailable()) return
        browseJob?.cancel()
        _state.update {
            it.copy(browse = VodBrowseUi(category = category, loading = true, chips = listOf(VodTypeChip(null, "全部")), sort = presetSort ?: SORT_TIME,))
        }
        browseJob = scope.launch {
            val repo = repository() ?: run {
                _state.update { it.copy(browse = it.browse.copy(loading = false, error = true)) }
                return@launch
            }
            val chipsDeferred = async {
                runCatching { buildChips(repo, category) }.getOrDefault(listOf(VodTypeChip(null, "全部")))
            }
            loadBrowsePage(reset = true)
            val chips = chipsDeferred.await()
            _state.update { it.copy(browse = it.browse.copy(chips = chips)) }
        }
    }
    private suspend fun buildChips(repo: VodCatalogRepository, category: MediaType): List<VodTypeChip> {
        val allOnly = listOf(VodTypeChip(null, "全部"))
        val primary = repo.sources().firstOrNull { prefs.isEnabled(it.id) } ?: return allOnly
        val configured = primary.typeId(category) ?: return allOnly
        val categories = repo.categories(primary)
        if (category == MediaType.SHORT && primary.shortDramaTypes.isNotEmpty()) {
            val names = categories.associate { it.typeId to it.typeName }
            return allOnly + primary.shortDramaTypes.mapNotNull { id ->
                names[id]?.let { VodTypeChip(id, it) }
            }
        }
        val self = categories.firstOrNull { it.typeId == configured }
        val rootId = self?.parentId?.takeIf { it > 0 } ?: configured
        val children = if (rootId == configured) {
            categories.filter { it.parentId == configured }
        } else {
            categories.filter { it.parentId == rootId }
        }
        val siblings = children.ifEmpty {
            categories.filter {
                it.mediaType == category && it.typeId != configured &&
                    !it.typeName.contains("里番") && !it.typeName.contains("伦理")
            }
        }.distinctBy { it.typeId }.take(10).map { VodTypeChip(it.typeId, it.typeName) }
        return allOnly + siblings
    }
    fun loadMore() {
        val browse = _state.value.browse
        if (browse.loading || browse.loadingMore || browse.end) return
        browseJob = scope.launch { loadBrowsePage(reset = false) }
    }
    fun selectType(typeId: Int?) = reloadBrowse { it.copy(selectedTypeId = typeId) }
    fun selectYear(year: Int?) = reloadBrowse { it.copy(year = year) }
    fun selectArea(area: String?) = reloadBrowse { it.copy(area = area) }
    fun selectSort(sort: String) = reloadBrowse { it.copy(sort = sort) }
    fun selectLang(lang: String?) = reloadBrowse { it.copy(lang = lang) }
    fun selectMediaState(state: String?) = reloadBrowse { it.copy(mediaState = state) }
    fun retryBrowse() {
        if (repositoryUnavailable()) return
        browseJob?.cancel()
        _state.update { it.copy(browse = it.browse.copy(loading = true, loadingMore = false, error = false, page = 0, end = false)) }
        browseJob = scope.launch { loadBrowsePage(reset = true) }
    }
    fun clearBrowseFilters() = reloadBrowse { it.copy(selectedTypeId = null, year = null, area = null, sort = SORT_TIME, lang = null, mediaState = null) }
    private fun reloadBrowse(change: (VodBrowseUi) -> VodBrowseUi) {
        if (repositoryUnavailable()) return
        browseJob?.cancel()
        _state.update { it.copy(browse = change(it.browse).copy(loading = true, items = emptyList(), page = 0, end = false, error = false)) }
        browseJob = scope.launch { loadBrowsePage(reset = true) }
    }
    private suspend fun loadBrowsePage(reset: Boolean) {
        val repo = repository() ?: return
        val browse = _state.value.browse
        val page = if (reset) 1 else browse.page + 1
        _state.update { it.copy(browse = it.browse.copy(loading = reset, loadingMore = !reset, error = false)) }
        val enabled = repo.sources().filter { prefs.isEnabled(it.id) }
        val healthy = enabled.filter { breakerState(it.id) != BreakerState.OPEN }
        val primary = (healthy.ifEmpty { enabled }).firstOrNull()
        val fanout = if (browse.selectedTypeId != null) {
            listOfNotNull(primary)
        } else {
            healthy.ifEmpty { enabled }
        }
        val baselineItems = if (reset) emptyList() else _state.value.browse.items
        val baselineKeys = baselineItems.mapTo(HashSet()) { it.stableKey }
        val partialLock = Any()
        val collected = ArrayList<MediaSummary>()
        val outcomes = coroutineScope {
            fanout.map { source ->
                async {
                    val typeId = browse.selectedTypeId ?: source.typeId(browse.category)
                    if (typeId == null) return@async emptyList()
                    val part = withTimeoutOrNull(BROWSE_TIMEOUT_MS) {
                        runCatching {
                            repo.browse(
                                source = source, category = browse.category, typeId = typeId, page = page, sort = browse.sort, year = browse.year,
                                area = browse.area, lang = browse.lang, state = browse.mediaState)
                        }.getOrDefault(emptyList())
                    }.orEmpty()
                    if (part.isNotEmpty() && fanout.size > 1) {
                        val mergedNow = synchronized(partialLock) {
                            collected.addAll(part)
                            VodCatalogMerge.merge(collected).filter { it.stableKey !in baselineKeys }
                        }
                        if (mergedNow.isNotEmpty()) {
                            _state.update {
                                val current = it.browse
                                it.copy(browse = current.copy(loading = false, loadingMore = false, items = if (reset) mergedNow else baselineItems + mergedNow, page = page, error = false,))
                            }
                        }
                    }
                    part
                }
            }.awaitAll()
        }
        val merged = VodCatalogMerge.merge(outcomes.flatten())
        val fresh = merged.filter { it.stableKey !in baselineKeys }
        _state.update {
            val current = it.browse
            it.copy(
                browse = current.copy(
                    loading = false, loadingMore = false, chips = current.chips, items = if (reset) fresh else baselineItems + fresh, page = page,
                    end = fresh.isEmpty(), error = reset && fresh.isEmpty() && merged.isEmpty()),)
        }
    }
    fun search(rawQuery: String) {
        if (repositoryUnavailable()) return
        val query = rawQuery.trim()
        if (query.isEmpty()) return
        searchJob?.cancel()
        _state.update { it.copy(search = VodSearchUi(query = query, searching = true)) }
        searchJob = scope.launch {
            val repo = repository() ?: run {
                _state.update { it.copy(search = VodSearchUi(query = query, searching = false, searched = true, partial = true, errors = 1,)) }
                return@launch
            }
            val started = SystemClock.elapsedRealtime()
            val sources = repo.sources().filter { prefs.isEnabled(it.id) && it.searchEnabled }
            val searchLock = Any()
            val accumulated = ArrayList<MediaSummary>()
            val outcomes = coroutineScope {
                sources.map { source ->
                    async {
                        if (breakerState(source.id) == BreakerState.OPEN) { return@async SourceOutcome(emptyList(), error = true) }
                        val outcome = withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                            runCatching { repo.search(source, query) }.fold(
                                    onSuccess = { SourceOutcome(it, error = false) },
                                    onFailure = { SourceOutcome(emptyList(), error = true) },)
                        } ?: SourceOutcome(emptyList(), error = true)
                        if (outcome.items.isNotEmpty()) {
                            val partialMerged = synchronized(searchLock) { accumulated.addAll(outcome.items); VodCatalogMerge.merge(accumulated) }
                            _state.update {
                                if (it.search.query != query) it else it.copy(search = it.search.copy(searching = false, searched = true, results = partialMerged, tookMs = SystemClock.elapsedRealtime() - started,))
                            }
                        }
                        outcome
                    }
                }.awaitAll()
            }
            val errors = outcomes.count { it.error }
            val merged = VodCatalogMerge.merge(outcomes.flatMap { it.items })
            val took = SystemClock.elapsedRealtime() - started
            _state.update {
                it.copy(search = VodSearchUi(query = query, searching = false, searched = true, results = merged, partial = errors > 0, errors = errors, tookMs = took,))
            }
            Log.i(TAG_ROUTE, VodCatalogMerge.searchLine(query = query, fanout = sources.size, returned = merged.size, partial = errors > 0, errors = errors, tookMs = took,))
        }
    }
    fun retrySearch() { val query = _state.value.search.query; if (query.isNotBlank()) search(query) }
    fun toggleSource(sourceId: String, enabled: Boolean) {
        prefs.setEnabled(sourceId, enabled)
        MediaType.entries.forEach { category ->
            if (_state.value.home(category).loaded) refreshHome(category)
        }
        if (_state.value.browse.loading || _state.value.browse.items.isNotEmpty()) { openBrowse(_state.value.browse.category) }
    }
    fun isSourceEnabled(sourceId: String): Boolean = prefs.isEnabled(sourceId)
    private fun updateHome(category: MediaType, change: (VodHomeUi) -> VodHomeUi) {
        _state.update {
            when (category) {
                MediaType.TV -> it.copy(tv = change(it.tv))
                MediaType.ANIME -> it.copy(anime = change(it.anime))
                MediaType.SHORT -> it.copy(shortDrama = change(it.shortDrama))
                else -> it.copy(movie = change(it.movie))
            }
        }
    }
    private data class SourceOutcome(val items: List<MediaSummary>, val error: Boolean)
    companion object {
        const val TAG_BOOT = "FanqieBoot"
        const val TAG_ROUTE = "FanqieRoute"
        const val SORT_TIME = "time"
        const val SORT_HITS = "hits"
        const val SORT_SCORE = "score"
        const val SORT_UPS = "ups"
        private const val HOME_SECTION_BUDGET_MS = 7_000L
        private const val HOME_FALLBACK_BUDGET_MS = 4_000L
        private const val HOME_FALLBACK_ATTEMPTS = 2
        private const val HOME_PREFETCH_DELAY_MS = 900L
        private const val BROWSE_TIMEOUT_MS = 8_000L
        private const val SEARCH_TIMEOUT_MS = 8_000L
    }
}
