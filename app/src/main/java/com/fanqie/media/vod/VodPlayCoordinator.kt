package com.fanqie.media.vod
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.fanqie.media.core.BreakerState
import com.fanqie.media.crowd.*
import com.fanqie.media.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
interface VodPlaybackSink {
    fun prepareVod()
    fun playVod(
        url: String, headers: Map<String, String>, title: String, sourceId: String, sourceName: String, episodeLabel: String, category: String,
        onFirstFrame: () -> Unit, onError: (String) -> Unit)
    fun stopVod()
    suspend fun positionMs(): Long
    suspend fun durationMs(): Long
    suspend fun seekTo(positionMs: Long)
}
data class VodEpisodeUi(val index: Int, val name: String)
data class VodPlayUi(
    val active: Boolean = false, val loading: Boolean = false, val title: String = "", val portrait: Boolean = false, val episodeLabel: String = "",
    val sourceName: String = "", val error: String? = null, val switching: Boolean = false, val switchSourceName: String = "",
    val episodes: List<VodEpisodeUi> = emptyList(), val currentEpisode: Int = 1, val drawerOpen: Boolean = false, val canSwitch: Boolean = false,
    val positionMs: Long = 0L, val durationMs: Long = 0L, val autoNextIn: Int = 0, val autoNextEpisode: Int = 0, val autoNextEnabled: Boolean = true)
class VodPlayCoordinator(
    context: Context, private val scope: CoroutineScope, private val prefs: VodSourcePrefs, private val poolState: () -> VodPoolState,
    private val breakerState: (String) -> BreakerState, private val sink: VodPlaybackSink, private val historyDao: HistoryDao? = null,
    private val metaStore: VodMetaStore = VodMetaStore(null), private val poisonRank1: Boolean = false,
    private val crowdSink: CrowdSampleSink? = null) {
    private val app = context.applicationContext
    private var repository: VodCatalogRepository? = null
    @Volatile private var subscriptionMissing = false
    private suspend fun repository(): VodCatalogRepository? {
        repository?.let { return it }
        if (subscriptionMissing) return null
        val subscription = VodSubscriptionCache.get(app) ?: run { subscriptionMissing = true; return null }
        return VodCatalogRepository(subscription, VodHttpDiskCache(app)).also { repository = it }
    }
    private val _state = MutableStateFlow(VodPlayUi())
    val state: StateFlow<VodPlayUi> = _state
    private var playJob: Job? = null
    private var positionJob: Job? = null
    private var lastSummary: MediaSummary? = null
    private var preferredEpisode: Int? = null
    private var preferredSourceId: String? = null
    private var preferredExplicit: Boolean = false
    private var lastPlan: List<PlaybackCandidate> = emptyList()
    private var attempted: MutableList<String> = mutableListOf()
    private var playingSourceId: String = ""
    private var playingEpisode: Int = 1
    private var firstFrameReached: Boolean = false
    private var autoNextEnabled: Boolean = AutoPlayNextPrefs.load(app)
    private var autoNextJob: Job? = null
    fun play(summary: MediaSummary, episodeIndex: Int? = null, sourceId: String? = null, explicitSource: Boolean = false) {
        playJob?.cancel()
        positionJob?.cancel()
        positionJob = null
        Log.i(
            TAG,
            "VOD_PLAY_TAP category=${summary.mediaType.wire} title=${summary.title}" + " stable=${summary.stableKey} source=${sourceId ?: "-"} ep=${episodeIndex ?: "-"}"
        )
        sink.prepareVod()
        lastSummary = summary
        preferredEpisode = episodeIndex
        preferredSourceId = sourceId
        preferredExplicit = explicitSource
        firstFrameReached = false
        autoNextJob?.cancel()
        autoNextJob = null
        _state.value = VodPlayUi(
            active = true, loading = true, title = summary.title, portrait = summary.mediaType == MediaType.SHORT, currentEpisode = episodeIndex ?: 1,
            drawerOpen = false, autoNextEnabled = autoNextEnabled)
        playJob = scope.launch {
            val repo = repository()
            if (repo == null) {
                _state.value = VodPlayUi(active = true, title = summary.title, portrait = summary.mediaType == MediaType.SHORT, error = "影视源订阅不可用")
                return@launch
            }
            resolveAndPlay(repo, summary)
        }
    }
    fun retry() {
        lastSummary?.let {
            play(it, preferredEpisode, playingSourceId.ifBlank { null }, explicitSource = true)
        }
    }
    fun switchSource() {
        val summary = lastSummary ?: return
        val next = lastPlan.firstOrNull {
            it.id != playingSourceId && it.id !in attempted
        } ?: lastPlan.firstOrNull { it.id != playingSourceId } ?: return
        Log.i(
            TAG,
            VodSwitchPlan.line(
                category(summary),
                SwitchStep(
                    tried = attempted.size,
                    from = playingSourceId.ifBlank { lastPlan.firstOrNull()?.id.orEmpty() },
                    to = next.id,
                    reason = VodSwitchPlan.REASON_MANUAL,),),)
        play(
            summary,
            playingEpisode.takeIf { it > 0 } ?: preferredEpisode,
            next.id,
            explicitSource = true,)
    }
    fun selectEpisode(index: Int) {
        val summary = lastSummary ?: return
        if (index == playingEpisode && !_state.value.loading) {
            _state.update { it.copy(drawerOpen = false) }
            return
        }
        play(summary, index, playingSourceId.ifBlank { null }, explicitSource = true)
    }
    fun toggleDrawer() {
        _state.update { it.copy(drawerOpen = !it.drawerOpen) }
    }
    fun close() {
        playJob?.cancel()
        playJob = null
        positionJob?.cancel()
        positionJob = null
        autoNextJob?.cancel()
        autoNextJob = null
        val summary = lastSummary
        val episode = playingEpisode
        val sourceId = playingSourceId
        val reached = firstFrameReached
        lastSummary = null
        attempted = mutableListOf()
        lastPlan = emptyList()
        playingSourceId = ""
        firstFrameReached = false
        if (summary != null && reached) {
            scope.launch {
                val position = runCatching { sink.positionMs() }.getOrDefault(0L)
                writeHistoryRow(summary, episode, position, sourceId, final = true)
                sink.stopVod()
                _state.value = VodPlayUi()
                Log.i(TAG, "VOD_PLAY_CLOSE")
            }
        } else {
            summary?.let {
                Log.i(TAG, "HISTORY_SKIP stable=${it.stableKey} reason=no_first_frame")
            }
            sink.stopVod()
            _state.value = VodPlayUi()
            Log.i(TAG, "VOD_PLAY_CLOSE")
        }
    }
    private suspend fun resolveAndPlay(repo: VodCatalogRepository, summary: MediaSummary) {
        val category = category(summary)
        val started = SystemClock.elapsedRealtime()
        val rows = poolState().sources.associateBy { it.id }
        val candidates = VodCandidates.build(repo.sources(), rows, prefs::isEnabled, breakerState, prior = CrowdRankingStore::priorMs)
        val planned = VodPlaybackResolver.plan(candidates).ordered
        val plan = preferredPlan(planned, preferredSourceId, preferredExplicit)
        lastPlan = plan
        attempted = mutableListOf()
        val planText = plan.joinToString(",") { candidate ->
            "${candidate.id}:h=${health(candidate.healthScore)}" + ":media_ms=${candidate.mediaLatencyMs.takeIf { it != Long.MAX_VALUE } ?: -1}" +
                ":prior_ms=${candidate.priorLatencyMs ?: -1}" + ":starts=${candidate.startsOk}"
        }
        Log.i(
            TAG,
            "VOD_PLAY category=$category title=${summary.title}" + " stable=${summary.stableKey} candidates=$planText" + " proxy_default=${plan.filter { it.proxyDefault }.joinToString(",") { it.id }}"
        )
        if (plan.isEmpty()) { fail("没有可用的采集源", canSwitch = false); return }
        var attemptRank = 0
        for (candidate in plan) {
            if (attempted.size >= VodPlaybackResolver.MAX_CANDIDATES) break
            attemptRank += 1
            _state.update { it.copy(loading = true, sourceName = candidate.name) }
            val source = repo.source(candidate.id)
            if (source == null) { attempted += candidate.id; continue }
            val page = fetchDetail(repo, candidate, summary)
            if (page == null) {
                attempted += candidate.id
                logSwitch(category, candidate, plan, VodSwitchPlan.REASON_ERROR)
                continue
            }
            val line = VodPlayPlanner.pickLine(page.detail.lines)
            if (line == null) {
                attempted += candidate.id
                logSwitch(category, candidate, plan, VodSwitchPlan.REASON_ERROR)
                continue
            }
            Log.i(TAG, VodProgress.episodesLine(stableKey = summary.stableKey, lineName = line.lineName, count = line.episodes.size, skipped = line.skippedSegments,))
            val remembered = runCatching {
                historyDao?.find(summary.mediaType.wire, summary.stableKey)?.lastEpisode
            }.getOrNull()
            val wanted = preferredEpisode ?: remembered
            val episode = VodPlayPlanner.pickEpisode(summary.mediaType, line.episodes, wanted)
            if (episode == null) {
                attempted += candidate.id
                logSwitch(category, candidate, plan, VodSwitchPlan.REASON_ERROR)
                continue
            }
            val ticket = VodPlaybackResolver.buildTicket(
                summary = summary, episode = episode, line = line, candidate = candidate, headers = VodCandidates.headers(source),
                pickedAt = SystemClock.elapsedRealtime(), proxyBase = proxyBase(),
                alternates = VodPlaybackResolver.alternates(plan = plan, currentSourceId = candidate.id))
            if (ticket.proxySkipped) {
                Log.i(TAG, "PROXY_SKIP category=$category source=${candidate.id} reason=no_server")
            }
            val playUrl = if (poisonRank1 && attemptRank == 1) {
                Log.i(TAG, "VOD_POISON category=$category rank=1 source=${candidate.id}")
                POISON_URL
            } else { ticket.url }
            attempted += candidate.id
            playingSourceId = candidate.id
            playingEpisode = episode.index
            val attemptStarted = SystemClock.elapsedRealtime()
            val label = episode.name.ifBlank { "第${episode.index}集" }
            _state.update {
                it.copy(
                    loading = true,
                    sourceName = candidate.name,
                    episodeLabel = label,
                    currentEpisode = episode.index,
                    episodes = line.episodes.map { ep ->
                        VodEpisodeUi(ep.index, ep.name.ifBlank { "第${ep.index}集" })
                    },
                    error = null,
                    canSwitch = plan.size > attempted.size,)
            }
            Log.i(
                TAG,
                "VOD_TICKET category=$category stable=${summary.stableKey}" + " source=${candidate.id} line=${line.lineName}" + " episode=${episode.index} rank=$attemptRank via=${ticket.via}" + " alternates=${ticket.alternates.size}"
            )
            when (val result = playOnce(playUrl, ticket, summary, candidate, label)) {
                PlayResult.FirstFrame -> {
                    recordCrowdSample(candidate.id, ok = true, since = attemptStarted)
                    onFirstFrame(summary, episode, candidate, line, started)
                    return
                }
                is PlayResult.Failed -> {
                    recordCrowdSample(candidate.id, ok = false, since = attemptStarted)
                    Log.w(TAG, "VOD_PLAY_FAIL rank=$attemptRank source=${candidate.id} err=${result.message}")
                    logSwitch(category, candidate, plan, VodSwitchPlan.REASON_ERROR)
                }
                PlayResult.Timeout -> {
                    recordCrowdSample(candidate.id, ok = false, since = attemptStarted)
                    Log.w(TAG, "VOD_PLAY_TIMEOUT rank=$attemptRank source=${candidate.id}")
                    logSwitch(category, candidate, plan, VodSwitchPlan.REASON_TIMEOUT)
                }
            }
        }
        fail("所有线路都试过了，稍后再试", canSwitch = false)
    }
    private suspend fun onFirstFrame(summary: MediaSummary, episode: Episode, candidate: PlaybackCandidate, line: Line, started: Long) {
        val category = category(summary)
        val elapsed = SystemClock.elapsedRealtime() - started
        val recorded = runCatching {
            historyDao?.find(summary.mediaType.wire, summary.stableKey)
        }.getOrNull()
        firstFrameReached = true
        val duration = runCatching { sink.durationMs() }.getOrDefault(0L)
        val sameEpisode = recorded?.lastEpisode == episode.index
        val resumePosition = VodProgress.resumePosition(finished = recorded?.isFinished == true && sameEpisode, positionMs = if (sameEpisode) (recorded?.positionMs ?: 0L) else 0L, durationMs = duration)
        if (recorded != null) {
            Log.i(TAG, VodProgress.resumeLine(stableKey = summary.stableKey, episode = episode.index, positionMs = resumePosition, sourceId = candidate.id,))
            if (resumePosition > 0L) {
                runCatching { sink.seekTo(resumePosition) }
                Log.i(TAG, "SEEK category=$category stable=${summary.stableKey}" + " position_ms=$resumePosition source=${candidate.id}")
            }
        }
        _state.update {
            it.copy(
                active = true,
                loading = false,
                error = null,
                switching = false,
                switchSourceName = "",
                canSwitch = lastPlan.size > 1,
                episodeLabel = episode.name.ifBlank { "第${episode.index}集" },
                currentEpisode = episode.index,
                positionMs = resumePosition,
                durationMs = duration,)
        }
        Log.i(
            TAG,
            "VOD_PLAY_READY category=$category title=${summary.title}" + " source=${candidate.id} line=${line.lineName}" + " episode=${episode.index} took_ms=$elapsed"
        )
        runCatching { metaStore.save(summary, null) }
        writeHistory(resumePosition, final = false)
        startPositionLoop(summary, episode.index, candidate.id)
    }
    private fun recordCrowdSample(candidateId: String, ok: Boolean, since: Long) {
        val sink = crowdSink ?: return
        val elapsed = (SystemClock.elapsedRealtime() - since).coerceAtLeast(1L)
        runCatching { sink.onPlaybackAttempt(candidateId, ok, elapsed) }
    }
    private fun startPositionLoop(summary: MediaSummary, episode: Int, sourceId: String) {
        positionJob?.cancel()
        positionJob = scope.launch {
            var lastWriteAt = SystemClock.elapsedRealtime()
            var nearEnd = false
            while (isActive) {
                delay(if (nearEnd) AutoPlayNext.FAST_POLL_MS else VodProgress.WRITE_INTERVAL_MS)
                val position = runCatching { sink.positionMs() }.getOrDefault(0L)
                val duration = runCatching { sink.durationMs() }.getOrDefault(0L)
                nearEnd = duration > 0L && position + AutoPlayNext.WATCH_AHEAD_MS >= duration
                if (position > 0L) {
                    val now = SystemClock.elapsedRealtime()
                    if (VodProgress.due(lastWriteAt, now)) { lastWriteAt = now; writeHistory(position, final = false) }
                    _state.update { it.copy(positionMs = position, durationMs = duration) }
                }
                if (autoNextJob == null) {
                    val episodes = _state.value.episodes
                    if (AutoPlayNext.shouldTrigger(enabled = autoNextEnabled, episodes = episodes, current = playingEpisode, positionMs = position, durationMs = duration,)) {
                        AutoPlayNext.nextIndex(episodes, playingEpisode)?.let(::startAutoNext)
                    }
                }
            }
        }
    }
    private fun startAutoNext(index: Int) {
        _state.update { it.copy(autoNextEpisode = index, autoNextIn = AutoPlayNext.COUNTDOWN_SECONDS) }
        Log.i(TAG, "VOD_AUTO_NEXT_START ep=$index seconds=${AutoPlayNext.COUNTDOWN_SECONDS}")
        autoNextJob = scope.launch {
            for (second in AutoPlayNext.COUNTDOWN_SECONDS downTo 1) {
                delay(1_000L)
                _state.update { it.copy(autoNextIn = second - 1) }
            }
            autoNextJob = null
            Log.i(TAG, "VOD_AUTO_NEXT_FIRE ep=$index")
            selectEpisode(index)
        }
    }
    fun playNextNow() {
        val index = _state.value.autoNextEpisode
        autoNextJob?.cancel()
        autoNextJob = null
        if (index > 0) selectEpisode(index)
    }
    fun cancelAutoNext() {
        autoNextJob?.cancel()
        autoNextJob = null
        _state.update { it.copy(autoNextIn = 0, autoNextEpisode = 0) }
        Log.i(TAG, "VOD_AUTO_NEXT_CANCEL")
    }
    fun setAutoNextEnabled(enabled: Boolean) {
        autoNextEnabled = enabled
        AutoPlayNextPrefs.save(app, enabled)
        if (!enabled) cancelAutoNext() else _state.update { it.copy(autoNextEnabled = true) }
        Log.i(TAG, "VOD_AUTO_NEXT_PREF enabled=$enabled")
    }
    private fun writeHistory(positionMs: Long, final: Boolean) {
        val summary = lastSummary ?: return
        writeHistoryRow(summary, playingEpisode, positionMs, playingSourceId, final)
    }
    private fun writeHistoryRow(summary: MediaSummary, episode: Int, positionMs: Long, sourceId: String, final: Boolean) {
        val dao = historyDao ?: return
        if (positionMs > 0L || final) {
            Log.i(TAG, VodProgress.historyLine(category = category(summary), stableKey = summary.stableKey, episode = episode, positionMs = positionMs, sourceId = sourceId,))
        }
        scope.launch {
            runCatching {
                val existing = dao.find(summary.mediaType.wire, summary.stableKey)
                val finished = if (final) {
                    val duration = runCatching { sink.durationMs() }.getOrDefault(0L)
                    VodProgress.isFinishedAt(positionMs, duration)
                } else { false }
                dao.upsert(
                    HistoryEntity(
                        categoryId = summary.mediaType.wire, stableKey = summary.stableKey, title = summary.title,
                        cover = summary.cover ?: existing?.cover, lastEpisode = episode, positionMs = positionMs, isFinished = finished,
                        updatedAt = System.currentTimeMillis()),)
                if (finished) {
                    Log.i(TAG, "HISTORY_FINISHED category=${category(summary)} stable=${summary.stableKey}" + " position_ms=$positionMs")
                }
            }
        }
        if (final) Log.i(TAG, "HISTORY_FLUSH stable=${summary.stableKey} position_ms=$positionMs")
    }
    private suspend fun fetchDetail(repo: VodCatalogRepository, candidate: PlaybackCandidate, summary: MediaSummary): VodDetailPage? {
        VodDetailCache.get(summary.mediaType.wire, summary.stableKey, candidate.id)?.let { page ->
            Log.i(TAG, "VOD_DETAIL_CACHE hit=true source=${candidate.id} stable=${summary.stableKey}")
            return page
        }
        val source = repo.source(candidate.id) ?: return null
        for (query in VodPlayPlanner.searchKeywords(summary)) {
            val pages = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
                runCatching {
                    repo.searchDetails(source, query, summary.mediaType)
                }.getOrNull()
            }.orEmpty()
            VodPlayPlanner.pickDetail(pages, summary)?.let { return it }
        }
        Log.w(TAG, "VOD_PLAY_MISS source=${candidate.id}")
        return null
    }
    private suspend fun playOnce(url: String, ticket: PlaybackTicket, summary: MediaSummary, candidate: PlaybackCandidate, label: String): PlayResult = suspendCancellableCoroutine { continuation ->
        val done = AtomicBoolean(false)
        val timeoutJob = scope.launch {
            delay(FIRST_FRAME_TIMEOUT_MS)
            if (done.compareAndSet(false, true)) { sink.prepareVod(); continuation.resume(PlayResult.Timeout) }
        }
        continuation.invokeOnCancellation { timeoutJob.cancel() }
        try {
            sink.playVod(
                url = url,
                headers = ticket.headers,
                title = summary.title,
                sourceId = candidate.id,
                sourceName = candidate.name,
                episodeLabel = label,
                category = category(summary),
                onFirstFrame = {
                    if (done.compareAndSet(false, true)) { timeoutJob.cancel(); continuation.resume(PlayResult.FirstFrame) }
                },
                onError = { message ->
                    if (done.compareAndSet(false, true)) { timeoutJob.cancel(); continuation.resume(PlayResult.Failed(message)) }
                },)
        } catch (error: Exception) {
            if (done.compareAndSet(false, true)) { timeoutJob.cancel(); continuation.resume(PlayResult.Failed(error.message ?: "play_error")) }
        }
    }
    private fun logSwitch(category: String, candidate: PlaybackCandidate, plan: List<PlaybackCandidate>, reason: String) {
        val next = VodSwitchPlan.next(plan, attempted, reason)
        if (next == null) {
            Log.w(TAG, "SWITCH_SKIP category=$category reason=no_more_source tried=${attempted.size}")
            return
        }
        val nextName = plan.firstOrNull { it.id == next.to }?.name.orEmpty()
        _state.update { it.copy(switching = true, switchSourceName = nextName) }
        Log.i(TAG, VodSwitchPlan.line(category, next.copy(from = candidate.id)))
    }
    private fun preferredPlan(plan: List<PlaybackCandidate>, preferred: String?, explicit: Boolean): List<PlaybackCandidate> {
        if (preferred == null || plan.isEmpty()) return plan
        val hit = plan.firstOrNull { it.id == preferred } ?: preferredCandidate(preferred) ?: return plan
        val ordered = VodPlaybackResolver.preferredFirst(plan, hit, explicit)
        if (ordered.firstOrNull()?.id != hit.id) {
            Log.i(TAG, "VOD_SOURCE_PREF_SKIP source=$preferred" + " reason=slower_than_rank1 rank1=${plan.first().id}" + " rank1_media_ms=${plan.first().mediaLatencyMs}")
        }
        return ordered
    }
    private fun preferredCandidate(sourceId: String): PlaybackCandidate? {
        val source = VodSubscriptionCache.peek()?.sources?.firstOrNull { it.id == sourceId } ?: return null
        if (!prefs.isEnabled(sourceId)) return null
        if (breakerState(sourceId) == BreakerState.OPEN) return null
        val row = poolState().sources.firstOrNull { it.id == sourceId }
        val local = VodCandidates.measuredLatency(sourceId, row)
        return PlaybackCandidate(
            id = source.id,
            name = source.name,
            priority = source.priority,
            enabled = true,
            breakerOpen = false,
            healthScore = row?.healthScore ?: 0.0,
            healthMeasured = (row?.probes ?: 0) > 0,
            startsOk = row?.startsOk ?: 0,
            mediaLatencyMs = local,
            priorLatencyMs = if (local == Long.MAX_VALUE) {
                CrowdRankingStore.priorMs(sourceId)?.takeIf { it > 0L }
            } else { null },
            proxyDefault = source.proxyDefault,)
    }
    private fun fail(message: String, canSwitch: Boolean) {
        _state.update { it.copy(active = true, loading = false, error = message, canSwitch = canSwitch && lastPlan.size > 1) }
        Log.w(TAG, "VOD_PLAY_ERROR title=${lastSummary?.title ?: ""} err=$message")
    }
    private fun category(summary: MediaSummary): String = summary.mediaType.wire
    private fun proxyBase(): String? = VodSubscriptionCache.peek()?.proxyBase
    private fun health(value: Double): String = String.format(java.util.Locale.US, "%.3f", value)
    private sealed interface PlayResult {
        data object FirstFrame : PlayResult
        data class Failed(val message: String) : PlayResult
        data object Timeout : PlayResult
    }
    private companion object {
        const val TAG = "FanqieRoute"
        const val FIRST_FRAME_TIMEOUT_MS = 8_000L
        const val RESOLVE_TIMEOUT_MS = 8_000L
        const val POISON_URL = "http://10.255.255.1/vod-poison.m3u8"
    }
}
