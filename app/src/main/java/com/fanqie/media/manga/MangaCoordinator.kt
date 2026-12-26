package com.fanqie.media.manga
import android.content.Context
import android.util.Log
import com.fanqie.media.data.*
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
class MangaCoordinator(
    context: Context, private val scope: CoroutineScope, private val shelfDao: MangaShelfDao, private val progressDao: MangaProgressDao,
    private val historyDao: MangaHistoryDao, private val sourceOverride: MangaSource? = null) {
    private val appContext = context.applicationContext
    @Volatile private var source: MangaSource = sourceOverride ?: MangaSourceRegistry.builtIn().first()
    private val sourceReady by lazy { scope.async { selectSource() } }
    private val progressLock = Mutex()
    private val _state = MutableStateFlow(MangaUiState())
    val state = _state
    private val pageCache = object : LinkedHashMap<String, List<MangaPage>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MangaPage>>?) = size > PAGE_CACHE_SIZE
    }
    private var browseJob: Job? = null
    private var searchJob: Job? = null
    private var detailJob: Job? = null
    private var chapterJob: Job? = null
    private var detailRef: MangaRef? = null
    private var resumeOnOpen = false
    @Volatile private var homeStarted = false
    @Volatile private var lastProgressWriteAt = 0L
    private val prefetchingChapters: MutableSet<String> = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    init {
        if (sourceOverride == null) {
            runCatching { CopyMangaSource.attachCache(appContext) }
        }
    }
    fun ensureHome() {
        if (homeStarted) return
        homeStarted = true
        refreshHome()
    }
    fun refreshHome() {
        val hadRows = _state.value.home.rows.isNotEmpty()
        _state.update { it.copy(home = it.home.copy(loading = !hadRows, failed = false)) }
        scope.launch {
            resolveSource()
            val feeds = source.feeds()
            val started = System.currentTimeMillis()
            val slots = arrayOfNulls<MangaRowUi>(feeds.size)
            val slotLock = Any()
            val resumeDeferred = async { resumeOf(_state.value.home.resume) }
            val rows = coroutineScope {
                feeds.mapIndexed { index, feed ->
                    async {
                        val items = withTimeoutOrNull(ROW_BUDGET_MS) {
                            runCatching { source.list(feed, 1) }.getOrNull()
                        }.orEmpty()
                        val row = MangaRowUi(id = feed.id, title = feed.title, items = items.distinctBy { it.stableKey }.take(feed.limit), failed = items.isEmpty())
                        if (!hadRows && !row.failed) {
                            val partial = synchronized(slotLock) { slots[index] = row; slots.filterNotNull() }
                            if (partial.isNotEmpty()) {
                                _state.update { it.copy(home = it.home.copy(loading = false, failed = false, rows = partial)) }
                            }
                        }
                        row
                    }
                }.awaitAll()
            }
            val ok = rows.count { !it.failed }
            val resume = resumeDeferred.await()
            _state.update {
                it.copy(
                    home = it.home.copy(
                        loading = false,
                        failed = ok == 0,
                        rows = rows.filter { row -> !row.failed },
                        resume = resume,),)
            }
            Log.i(
                TAG,
                "MANGA_HOME_READY source=${source.id} rows=${rows.size} ok=$ok " + "cards=${rows.sumOf { it.items.size }} elapsed_ms=${System.currentTimeMillis() - started}"
            )
        }
    }
    private suspend fun resolveSource() = sourceReady.await()
    private suspend fun selectSource() {
        if (sourceOverride != null) return
        val dispatch = runCatching { MangaRemoteDelivery(appContext).refresh() }.getOrNull()
        val remote = dispatch?.sources?.let { MangaSourceRegistry.from(it) }.orEmpty()
        if (remote.isNotEmpty()) {
            source = remote.first()
            Log.i(TAG, "MANGA_SOURCE_PICK tier=${dispatch?.tier} source=${source.id} name=${source.name} " + "candidates=${remote.size}")
            return
        }
        val fromAsset = runCatching {
            val text = appContext.assets.open(SUBSCRIPTION_ASSET).bufferedReader().use { it.readText() }
            MangaSubscription.parse(org.json.JSONObject(text))
        }.getOrNull()
        val bundled = MangaSourceRegistry.from(fromAsset?.enabledSources().orEmpty())
        if (bundled.isNotEmpty()) {
            source = bundled.first()
            Log.i(TAG, "MANGA_SOURCE_PICK tier=asset source=${source.id} name=${source.name} candidates=${bundled.size}")
        } else {
            Log.i(TAG, "MANGA_SOURCE_PICK tier=builtin source=${source.id} name=${source.name}")
        }
    }
    private suspend fun resumeOf(current: MangaResumeUi?): MangaResumeUi? {
        current?.let { return it }
        return historyDao.recent(1).firstOrNull()?.let {
            MangaResumeUi(
                ref = MangaRef(it.sourceId, it.mangaPath), title = it.title, cover = it.cover, chapterTitle = it.chapterTitle.orEmpty(),
                pageIndex = it.pageIndex, readAt = it.readAt)
        }
    }
    fun openBrowse(tag: String? = null, ordering: String = MangaBrowseUi.DEFAULT_ORDERING) {
        _state.update { it.copy(browse = MangaBrowseUi(loading = true, tags = it.browse.tags, tag = tag, ordering = ordering)) }
        requestBrowse(1, replace = true)
    }
    fun selectTag(tag: String?) = openBrowse(tag, _state.value.browse.ordering)
    fun selectOrdering(ordering: String) = openBrowse(_state.value.browse.tag, ordering)
    fun loadMoreBrowse() {
        val b = _state.value.browse
        if (!b.loading && b.hasMore && !b.failed) requestBrowse(b.page + 1, replace = false)
    }
    fun retryBrowse() {
        val b = _state.value.browse
        requestBrowse(if (b.items.isEmpty()) 1 else b.page + 1, replace = b.items.isEmpty())
    }
    private fun requestBrowse(page: Int, replace: Boolean) {
        browseJob?.cancel()
        _state.update { it.copy(browse = it.browse.copy(loading = true, failed = false)) }
        browseJob = scope.launch {
            resolveSource()
            val tags: Deferred<List<MangaTag>>? = if (_state.value.browse.tags.isEmpty()) async {
                runCatching { source.tags() }.getOrDefault(emptyList())
            } else null
            loadBrowsePage(page, replace)
            val available = tags?.await().orEmpty()
            ensureActive()
            if (available.isNotEmpty()) _state.update { it.copy(browse = it.browse.copy(tags = available.distinctBy { tag -> tag.path }.filter { tag -> tag.path.isNotEmpty() })) }
        }
    }
    private suspend fun loadBrowsePage(page: Int, replace: Boolean) {
        val b = _state.value.browse
        val started = System.currentTimeMillis()
        val result = withTimeoutOrNull(ROW_BUDGET_MS) {
            runCatching { source.browse(b.tag, b.ordering, page) }.getOrNull()
        }
        currentCoroutineContext().ensureActive()
        val items = result.orEmpty()
        _state.update {
            val merged = (if (replace) items else it.browse.items + items).distinctBy { m -> m.stableKey }
            it.copy(browse = it.browse.copy(loading = false, failed = result == null, items = merged,
                page = if (result == null) b.page else page, hasMore = items.size >= PAGE_SIZE))
        }
        Log.i(
            TAG,
            "BROWSE tag=${b.tag ?: "-"} ordering=${b.ordering} page=$page returned=${items.size} " + "total=${_state.value.browse.items.size} elapsed_ms=${System.currentTimeMillis() - started}"
        )
    }
    fun search(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        _state.update { it.copy(search = MangaSearchUi(query = q, loading = true)) }
        searchJob?.cancel()
        searchJob = scope.launch {
            resolveSource()
            val started = System.currentTimeMillis()
            val items = withTimeoutOrNull(ROW_BUDGET_MS * 2) {
                runCatching { source.search(q, 1) }.getOrNull()
            }
            ensureActive()
            _state.update { it.copy(search = it.search.copy(loading = false, failed = items == null, items = items.orEmpty().distinctBy { item -> item.stableKey }, done = true)) }
            Log.i(TAG, "MANGA_SEARCH q=$q source=${source.id} returned=${items.orEmpty().size} " + "elapsed_ms=${System.currentTimeMillis() - started}")
        }
    }
    fun retrySearch() = search(_state.value.search.query)
    fun openDetail(ref: MangaRef) = requestDetail(ref, resume = false)
    fun resumeReading(ref: MangaRef) = requestDetail(ref, resume = true)
    fun retryDetail() { detailRef?.let { requestDetail(it, resumeOnOpen) } }

    private fun requestDetail(ref: MangaRef, resume: Boolean) {
        detailJob?.cancel()
        detailRef = ref
        resumeOnOpen = resume
        _state.update { it.copy(detail = MangaDetailUi(active = true, loading = true)) }
        detailJob = scope.launch {
            resolveSource()
            val detail = runCatching { withTimeoutOrNull(ROW_BUDGET_MS * 2) { source.detail(ref) } }.getOrNull()
            ensureActive()
            val sid = MangaSourceIds.storageId(ref.sourceId)
            val inShelf = shelfDao.find(sid, ref.path) != null
            val progress = progressDao.latest(sid, ref.path)
            val history = if (progress == null) historyDao.find(sid, ref.path) else null
            val path = progress?.chapterPath ?: history?.chapterPath
            val chapters = detail?.chapters.orEmpty()
            val index = chapters.indexOfFirst { it.path == path }.takeIf { it >= 0 }
            ensureActive()
            if (detailRef != ref || !_state.value.detail.active) return@launch
            _state.update {
                it.copy(detail = it.detail.copy(loading = false, failed = detail == null, manga = detail?.summary,
                    chapters = chapters, inShelf = inShelf, resumeChapterIndex = index,
                    resumePageIndex = if (index == null) 0 else progress?.pageIndex ?: history?.pageIndex ?: 0,
                    suggestedMode = detail?.suggestedMode))
            }
            if (resume && index != null) openReader(ref)
        }
    }
    fun closeDetail() {
        detailJob?.cancel()
        detailRef = null
        resumeOnOpen = false
        _state.update { it.copy(detail = MangaDetailUi()) }
    }
    fun toggleIntro() = _state.update { it.copy(detail = it.detail.copy(introExpanded = !it.detail.introExpanded)) }
    fun toggleShelf() {
        val manga = _state.value.detail.manga ?: return
        val ref = MangaRef(manga.sourceId, manga.path)
        scope.launch {
            val sid = MangaSourceIds.storageId(ref.sourceId)
            val existed = shelfDao.find(sid, ref.path) != null
            if (existed) {
                shelfDao.remove(sid, ref.path)
            } else {
                val progress = progressDao.latest(sid, ref.path)
                val history = historyDao.find(sid, ref.path)
                shelfDao.upsert(
                    MangaShelfEntity(
                        sourceId = sid, path = ref.path, title = manga.title, cover = manga.cover, author = manga.author,
                        status = manga.status, addedAt = System.currentTimeMillis(),
                        lastChapterIndex = progress?.chapterIndex ?: history?.chapterIndex ?: 0, lastChapterTitle = history?.chapterTitle,
                        lastPageIndex = progress?.pageIndex ?: history?.pageIndex ?: 0, lastReadAt = progress?.updatedAt ?: history?.readAt ?: 0L),)
            }
            _state.update {
                if (detailRef != ref) it else it.copy(detail = it.detail.copy(inShelf = !existed), reader = it.reader.copy(inShelf = !existed))
            }
            Log.i(TAG, "SHELF_TOGGLE path=${ref.path} added=${!existed}")
            refreshShelf()
        }
    }
    fun openReader(ref: MangaRef, chapterIndex: Int? = null, pageIndex: Int? = null) {
        val chapters = _state.value.detail.chapters
        if (chapters.isEmpty()) return
        val target = (chapterIndex ?: _state.value.detail.resumeChapterIndex ?: 0).coerceIn(0, (chapters.size - 1).coerceAtLeast(0))
        val startPage = (
            pageIndex ?: _state.value.detail.resumePageIndex.takeIf { chapterIndex == null && _state.value.detail.resumeChapterIndex == target } ?: 0
            ).coerceAtLeast(0)
        _state.update {
            it.copy(
                reader = it.reader.copy(
                    active = true, loading = true, failed = false, ref = ref, title = it.detail.manga?.title.orEmpty(),
                    cover = it.detail.manga?.cover, chapters = chapters, chapterIndex = target, pages = emptyList(), pageIndex = startPage,
                    mode = it.reader.mode, chromeVisible = false),)
        }
        _state.update { it.copy(reader = it.reader.copy(inShelf = it.detail.inShelf)) }
        requestChapter(ref, target, startPage)
    }
    fun selectChapter(index: Int) {
        val r = _state.value.reader
        val ref = r.ref ?: return
        if (index !in 0..r.chapters.lastIndex || index == r.chapterIndex && !r.loading) return
        requestChapter(ref, index, 0)
    }
    fun nextChapter() { val r = _state.value.reader; if (r.hasNextChapter) selectChapter(r.chapterIndex + 1) }
    fun previousChapter() { val r = _state.value.reader; if (r.hasPreviousChapter) selectChapter(r.chapterIndex - 1) }
    private fun requestChapter(ref: MangaRef, index: Int, startPage: Int) {
        chapterJob?.cancel()
        _state.update { it.copy(reader = it.reader.copy(chapterIndex = index, loading = true, failed = false, pages = emptyList(), pageIndex = startPage)) }
        chapterJob = scope.launch { loadChapter(ref, index, startPage) }
    }
    private suspend fun loadChapter(ref: MangaRef, index: Int, startPage: Int) {
        val chapter = _state.value.reader.chapters.getOrNull(index) ?: return
        val started = System.currentTimeMillis()
        val cached = synchronized(pageCache) { pageCache[chapter.path] }
        val pages = cached ?: runCatching {
            withTimeoutOrNull(ROW_BUDGET_MS * 2) { source.pages(ref, chapter) }
        }.getOrNull().orEmpty()
        currentCoroutineContext().ensureActive()
        if (pages.isNotEmpty()) {
            synchronized(pageCache) { pageCache[chapter.path] = pages }
        }
        val ok = pages.isNotEmpty()
        val page = MangaProgressPolicy.clampPage(startPage, pages.size)
        _state.update { it.copy(reader = it.reader.copy(loading = false, failed = !ok, chapterIndex = index, pages = pages, pageIndex = page,)) }
        Log.i(
            TAG,
            "CHAPTERS path=${ref.path} chapter=$index title=${chapter.title} pages=${pages.size} " + "cached=${cached != null} start_page=$page elapsed_ms=${System.currentTimeMillis() - started}"
        )
        if (ok) {
            writeProgress(ref, chapter, page, pages.size, immediate = true, reader = _state.value.reader)
            if (cached == null) {
                Log.i(TAG, "PAGE_FIRST path=${ref.path} chapter=$index page=$page elapsed_ms=${System.currentTimeMillis() - started}")
            }
        }
    }
    fun onPageSeen(pageIndex: Int) {
        val r = _state.value.reader
        val ref = r.ref ?: return
        if (!r.active || r.pages.isEmpty()) return
        val index = pageIndex.coerceIn(0, r.pages.lastIndex)
        if (index == r.pageIndex) return
        _state.update { it.copy(reader = it.reader.copy(pageIndex = index)) }
        val chapter = r.chapters.getOrNull(r.chapterIndex) ?: return
        val isLast = MangaProgressPolicy.isLastPage(index, r.pages.size)
        val now = System.currentTimeMillis()
        if (MangaProgressPolicy.shouldWrite(index, r.pages.size, now, lastProgressWriteAt)) {
            scope.launch { writeProgress(ref, chapter, index, r.pages.size, immediate = isLast, reader = r) }
        }
        if (r.pages.size - index <= NEXT_CHAPTER_PREFETCH_THRESHOLD && r.hasNextChapter) { prefetchChapter(ref, r.chapters[r.chapterIndex + 1]) }
    }
    private fun prefetchChapter(ref: MangaRef, next: MangaChapter) {
        if (synchronized(pageCache) { pageCache.containsKey(next.path) }) return
        if (!prefetchingChapters.add(next.path)) return
        scope.launch {
            try {
                val pages = withTimeoutOrNull(ROW_BUDGET_MS * 2) {
                    runCatching { source.pages(ref, next) }.getOrNull()
                }.orEmpty()
                if (pages.isNotEmpty()) {
                    synchronized(pageCache) { pageCache[next.path] = pages }
                }
            } finally { prefetchingChapters.remove(next.path) }
        }
    }
    private suspend fun writeProgress(ref: MangaRef, chapter: MangaChapter, pageIndex: Int, pageCount: Int, immediate: Boolean, reader: MangaReaderUi) = progressLock.withLock {
        val now = System.currentTimeMillis()
        lastProgressWriteAt = now
        val read = MangaProgressPolicy.isFinished(pageIndex, pageCount)
        val sid = MangaSourceIds.storageId(ref.sourceId)
        progressDao.upsert(
            MangaProgressEntity(
                sourceId = sid, mangaPath = ref.path, chapterPath = chapter.path, chapterIndex = chapter.index, pageIndex = pageIndex,
                pageCount = pageCount, read = read, updatedAt = now),)
        historyDao.upsert(
            MangaHistoryEntity(
                sourceId = sid,
                mangaPath = ref.path,
                title = reader.title,
                cover = reader.cover,
                chapterPath = chapter.path,
                chapterIndex = chapter.index,
                chapterTitle = chapter.title,
                pageIndex = pageIndex,
                readAt = now,),)
        shelfDao.touch(sid, ref.path, chapter.index, chapter.title, pageIndex, now)
        _state.update {
            it.copy(
                home = it.home.copy(
                    resume = MangaResumeUi(ref = ref, title = reader.title, cover = reader.cover, chapterTitle = chapter.title, pageIndex = pageIndex, readAt = now),
                ),)
        }
        Log.i(TAG, "PROGRESS_WRITE path=${ref.path} chapter=${chapter.index} page=$pageIndex" + "/$pageCount read=$read mode=immediate:$immediate")
    }
    fun openReaderFromDetail(chapterIndex: Int?) { val manga = _state.value.detail.manga ?: return; openReader(MangaRef(manga.sourceId, manga.path), chapterIndex) }
    fun retryReader() {
        val r = _state.value.reader
        val ref = r.ref ?: return
        requestChapter(ref, r.chapterIndex, r.pageIndex)
    }
    fun setMode(mode: MangaReadingMode) {
        val r = _state.value.reader
        if (r.mode == mode) return
        _state.update { it.copy(reader = it.reader.copy(mode = mode)) }
        Log.i(TAG, "MANGA_MODE path=${r.ref?.path ?: "-"} mode=${mode.wire}")
    }
    fun toggleChrome() = _state.update { it.copy(reader = it.reader.copy(chromeVisible = !it.reader.chromeVisible)) }
    fun togglePageNumber() = _state.update { it.copy(reader = it.reader.copy(showPageNumber = !it.reader.showPageNumber)) }
    fun toggleKeepScreenOn() = _state.update { it.copy(reader = it.reader.copy(keepScreenOn = !it.reader.keepScreenOn)) }
    fun toggleDarkPage() = _state.update { it.copy(reader = it.reader.copy(darkPage = !it.reader.darkPage)) }
    fun closeReader() {
        chapterJob?.cancel()
        val r = _state.value.reader
        val ref = r.ref
        if (ref != null && r.pages.isNotEmpty()) {
            val chapter = r.chapters.getOrNull(r.chapterIndex)
            if (chapter != null) {
                scope.launch { writeProgress(ref, chapter, r.pageIndex, r.pages.size, immediate = true, reader = r) }
            }
        }
        _state.update {
            val detail = if (r.pages.isNotEmpty()) it.detail.copy(resumeChapterIndex = r.chapterIndex, resumePageIndex = r.pageIndex) else it.detail
            it.copy(reader = it.reader.copy(active = false, chromeVisible = false), detail = detail)
        }
        if (resumeOnOpen) closeDetail()
        Log.i(TAG, "READER_CLOSE path=${ref?.path ?: "-"} chapter=${r.chapterIndex} page=${r.pageIndex}")
    }
    fun refreshShelf() {
        scope.launch {
            val shelf = shelfDao.all().map {
                MangaShelfItem(
                    ref = MangaRef(it.sourceId, it.path), title = it.title, cover = it.cover, lastChapterTitle = it.lastChapterTitle,
                    pageIndex = it.lastPageIndex, addedAt = it.addedAt, readAt = it.lastReadAt)
            }
            val history = historyDao.recent(HISTORY_LIMIT).map {
                MangaShelfItem(
                    ref = MangaRef(it.sourceId, it.mangaPath), title = it.title, cover = it.cover, lastChapterTitle = it.chapterTitle,
                    pageIndex = it.pageIndex, addedAt = it.readAt, readAt = it.readAt)
            }
            _state.update { it.copy(shelf = MangaShelfUi(shelf = shelf, history = history)) }
            Log.i(TAG, "SHELF_READY shelf=${shelf.size} history=${history.size}")
        }
    }
    fun removeFromShelf(ref: MangaRef) {
        scope.launch {
            shelfDao.remove(MangaSourceIds.storageId(ref.sourceId), ref.path)
            _state.update { it.copy(detail = it.detail.copy(inShelf = false)) }
            refreshShelf()
        }
    }
    fun clearHistory() {
        scope.launch {
            historyDao.clear()
            refreshShelf()
            Log.i(TAG, "HISTORY_CLEARED")
        }
    }
    private companion object {
        const val TAG = "FanqieManga"
        const val ROW_BUDGET_MS = 7_000L
        const val PAGE_SIZE = 21
        const val PAGE_CACHE_SIZE = 12
        const val HISTORY_LIMIT = 30
        const val NEXT_CHAPTER_PREFETCH_THRESHOLD = 3
        const val SUBSCRIPTION_ASSET = "subscription.json"
    }
}
