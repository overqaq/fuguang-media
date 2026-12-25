package com.fanqie.media.ui.tv
import android.content.Context
import android.util.Log
import androidx.compose.runtime.*
import androidx.media3.exoplayer.ExoPlayer
import com.fanqie.media.player.FanqiePlayer
import com.fanqie.media.iptv.*
import com.fanqie.media.ui.theme.TvDimens
import com.fanqie.media.vod.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
private const val TAG = "FanqieTv"
@Stable class TvPlayerSession(context: Context) {
    private val app = context.applicationContext
    private val engine = FanqiePlayer(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val headerCache = mutableMapOf<String, Map<String, String>>()
    var ui by mutableStateOf(TvPlayerUiState())
        private set
    var exoPlayer by mutableStateOf<ExoPlayer?>(null)
        private set
    private var content: TvDetailContent? = null
    private var current: Episode? = null
    private var sourceTracks: List<TvPlayTrack> = emptyList()
    private var autoNextEnabled: Boolean = AutoPlayNextPrefs.load(app)
    private var autoNextJob: Job? = null
    private var autoNextWatchJob: Job? = null
    private var autoNextDismissed: Boolean = false
    private var liveChannelId: String = ""
    private var liveChannelName: String = ""
    private val rankingStore by lazy { RankingStore(app) }
    private var liveStream: StreamUrl? = null
    private var liveManualUrl: String? = null
    private var liveStreams: List<StreamUrl> = emptyList()
    private var failoverCursor = TvLiveFailoverLogic.Cursor()
    private var windowDone: AtomicBoolean? = null
    private var windowTimeoutJob: Job? = null
    private var playGeneration = 0
    init {
        engine.sessionErrorListener = { message -> onPlayerError(message) }
    }
    fun open(content: TvDetailContent, episode: Episode) {
        this.content = content
        this.current = episode
        autoNextJob?.cancel()
        autoNextJob = null
        autoNextWatchJob?.cancel()
        autoNextWatchJob = null
        autoNextDismissed = false
        sourceTracks = TvPlaySourcePlan.tracks(content)
        liveStream = null
        liveManualUrl = null
        liveStreams = emptyList()
        failoverCursor = TvLiveFailoverLogic.Cursor()
        ui = TvPlayerUiState(
            visible = true,
            phase = TvPlayerPhase.Loading,
            title = content.title,
            episodeLabel = episode.name,
            sourceLabel = content.selectedSource?.label.orEmpty(),
            episodes = content.episodes.map { TvPlayerEpisode(it.index, it.name) },
            currentEpisode = episode.index,
            controlsVisible = true,
            drawerOpen = false,
            canSwitchSource = sourceTracks.size > 1,
            autoNextEnabled = autoNextEnabled,)
        startPlayback(episode, target = null, withCover = false)
    }
    fun openLive(request: TvLivePlayRequest) {
        val episode = request.episode
        autoNextJob?.cancel()
        autoNextJob = null
        autoNextWatchJob?.cancel()
        autoNextWatchJob = null
        autoNextDismissed = false
        sourceTracks = emptyList()
        liveStream = request.stream
        liveManualUrl = request.manualSourceUrl?.takeIf { it.isNotBlank() }
        liveChannelId = request.channelId
        liveChannelName = request.channelName
        val incoming = request.streams.ifEmpty { listOfNotNull(request.stream) }
        val ranked = TvLiveFailoverLogic.orderedStreams(streams = incoming, ranking = liveRanking())
        liveStreams = TvLiveFailoverLogic.prioritizeManual(ranked, liveManualUrl)
        if (liveStreams != incoming) {
            Log.i(
                TAG,
                "TVPLAYER_RANK_ORDER channel=${request.channelName} sources=${liveStreams.size}" + " changed=true first_host=${liveStreams.firstOrNull()?.host ?: "-"}" + " was_first_host=${incoming.firstOrNull()?.host ?: "-"}" + " manual=${liveManualUrl != null}"
            )
        }
        failoverCursor = TvLiveFailoverLogic.Cursor()
        if (episode == null) {
            closePlayback()
            Log.w(TAG, "TVPLAYER_NO_SOURCE channel=${request.channelName}")
            ui = TvPlayerUiState(
                visible = true, phase = TvPlayerPhase.NoSource, channelName = request.channelName, epgProgram = request.epgProgram,
                qualityLabel = request.qualityLabel, latencyLabel = request.latencyLabel, controlsVisible = true, autoNextEnabled = autoNextEnabled)
            return
        }
        content = null
        current = episode
        ui = TvPlayerUiState(
            visible = true, phase = TvPlayerPhase.Loading, channelName = request.channelName, epgProgram = request.epgProgram,
            qualityLabel = request.qualityLabel, latencyLabel = request.latencyLabel, episodes = emptyList(), currentEpisode = episode.index,
            controlsVisible = true, drawerOpen = false, canSwitchSource = false, liveSourceUrl = liveStreams.firstOrNull()?.url,
            autoNextEnabled = autoNextEnabled)
        startPlayback(episode, target = null, withCover = false)
    }
    fun selectEpisode(index: Int) {
        val episode = content?.episodes?.firstOrNull { it.index == index } ?: return
        if (episode.index == current?.index && ui.firstFrameReached) { ui = ui.copy(drawerOpen = false, controlsVisible = true); return }
        autoNextJob?.cancel()
        autoNextJob = null
        autoNextWatchJob?.cancel()
        autoNextWatchJob = null
        autoNextDismissed = false
        ui = ui.copy(drawerOpen = false, controlsVisible = true, autoNextIn = 0, autoNextEpisode = 0)
        startPlayback(episode, target = episode.name, withCover = true)
    }
    fun switchSource() {
        val open = content ?: return
        val tracks = sourceTracks.ifEmpty { TvPlaySourcePlan.tracks(open) }
        val track = TvPlaySourcePlan.next(open, tracks) ?: return
        val switched = TvPlaySourcePlan.apply(open, track)
        val episode = TvPlaySourcePlan.episodeFor(track, current?.index ?: ui.currentEpisode) ?: return
        content = switched
        current = episode
        sourceTracks = tracks
        val targetLabel = listOfNotNull(
            track.sourceLabel.takeIf { it.isNotBlank() },
            track.lineName?.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
        ui = ui.copy(
            title = switched.title,
            sourceLabel = track.sourceLabel,
            episodes = switched.episodes.map { TvPlayerEpisode(it.index, it.name) },
            currentEpisode = episode.index,
            canSwitchSource = tracks.size > 1,
            drawerOpen = false,
            controlsVisible = true,
            autoNextEnabled = autoNextEnabled,)
        Log.i(
            TAG,
            "TVPLAYER_SWITCH_SOURCE title=${switched.title} target=${targetLabel.ifBlank { "-" }}" + " source=${track.sourceId} line=${track.lineIndex} ep=${episode.index}" + " tracks=${tracks.size}"
        )
        startPlayback(episode, target = targetLabel.takeIf { it.isNotBlank() }, withCover = true)
    }
    fun playNextNow() {
        val index = ui.autoNextEpisode
        autoNextJob?.cancel()
        autoNextJob = null
        if (index > 0) selectEpisode(index)
    }
    fun cancelAutoNext() {
        autoNextJob?.cancel()
        autoNextJob = null
        autoNextDismissed = true
        ui = ui.copy(autoNextIn = 0, autoNextEpisode = 0)
        Log.i(TAG, "TVPLAYER_AUTO_NEXT_CANCEL")
    }
    fun toggleAutoNext() { setAutoNextEnabled(!autoNextEnabled) }
    fun setAutoNextEnabled(enabled: Boolean) {
        autoNextEnabled = enabled
        AutoPlayNextPrefs.save(app, enabled)
        if (!enabled) {
            autoNextJob?.cancel()
            autoNextJob = null
            autoNextDismissed = true
            ui = ui.copy(autoNextIn = 0, autoNextEpisode = 0, autoNextEnabled = false)
        } else { autoNextDismissed = false; ui = ui.copy(autoNextEnabled = true) }
        Log.i(TAG, "TVPLAYER_AUTO_NEXT_PREF enabled=$enabled")
    }
    fun retry() { val episode = current ?: content?.episodes?.firstOrNull() ?: return; startPlayback(episode, target = episode.name, withCover = true) }
    fun togglePlayPause() {
        if (!ui.firstFrameReached) { retry(); return }
        val exo = exoPlayer ?: return
        if (exo.isPlaying) {
            exo.pause()
            ui = ui.copy(phase = TvPlayerPhase.Paused)
        } else { exo.play(); ui = ui.copy(phase = TvPlayerPhase.Playing) }
        refreshPosition()
    }
    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        exoPlayer?.seekTo(clamped)
        ui = ui.copy(positionMs = clamped)
    }
    fun showControls() { refreshPosition(); ui = ui.copy(controlsVisible = true) }
    fun hideControls() { ui = ui.copy(controlsVisible = false) }
    fun toggleDrawer() { refreshPosition(); ui = ui.copy(drawerOpen = !ui.drawerOpen) }
    fun dispatchBack(): TvPlayerBackAction {
        val action = TvPlayerBack.next(ui)
        if (action == TvPlayerBackAction.ExitPlayer) {
            val title = ui.title
            closePlayback()
            Log.i(TAG, "TVPLAYER_EXIT_PLAYER title=$title")
        } else { ui = TvPlayerBack.after(ui, action) }
        Log.i(TAG, "TVPLAYER_BACK action=$action drawer=${ui.drawerOpen}" + " controls=${ui.controlsVisible} visible=${ui.visible}")
        return action
    }
    private fun cancelFirstFrameWait() {
        windowDone?.set(true)
        windowDone = null
        windowTimeoutJob?.cancel()
        windowTimeoutJob = null
    }
    fun closePlayback() {
        ++playGeneration
        autoNextJob?.cancel()
        autoNextJob = null
        autoNextWatchJob?.cancel()
        autoNextWatchJob = null
        autoNextDismissed = false
        cancelFirstFrameWait()
        engine.stop()
        exoPlayer?.pause()
        content = null
        current = null
        sourceTracks = emptyList()
        liveStream = null
        liveManualUrl = null
        liveStreams = emptyList()
        liveChannelId = ""
        liveChannelName = ""
        failoverCursor = TvLiveFailoverLogic.Cursor()
        ui = TvPlayerUiState(autoNextEnabled = autoNextEnabled)
        Log.i(TAG, "TVPLAYER_CLOSE")
    }
    fun refreshPosition() {
        val exo = exoPlayer ?: return
        if (!ui.firstFrameReached) return
        val duration = exo.duration.coerceAtLeast(0L)
        val position = exo.currentPosition.coerceAtLeast(0L)
        ui = ui.copy(positionMs = position, durationMs = duration)
    }
    fun release() {
        scope.cancel()
        autoNextJob = null
        autoNextWatchJob = null
        cancelFirstFrameWait()
        engine.release()
        exoPlayer = null
        sourceTracks = emptyList()
        ui = TvPlayerUiState()
        liveChannelId = ""
        liveChannelName = ""
        liveManualUrl = null
    }
    private fun startPlayback(episode: Episode, target: String?, withCover: Boolean) {
        current = episode
        if (content == null) {
            val before = liveStreams
            val ordered = TvLiveFailoverLogic.prioritizeManual(TvLiveFailoverLogic.orderedStreams(liveStreams, liveRanking()), liveManualUrl)
            if (ordered != before) {
                liveStreams = ordered
                Log.i(
                    TAG,
                    "TVPLAYER_RANK_ORDER channel=${ui.channelName} sources=${ordered.size}" + " changed=true first_host=${ordered.firstOrNull()?.host ?: "-"}" + " was_first_host=${before.firstOrNull()?.host ?: "-"}" + " manual=${liveManualUrl != null}"
                )
            }
        }
        val generation = ++playGeneration
        cancelFirstFrameWait()
        failoverCursor = TvLiveFailoverLogic.Cursor()
        autoNextJob?.cancel()
        autoNextJob = null
        autoNextWatchJob?.cancel()
        autoNextWatchJob = null
        autoNextDismissed = false
        ui = TvSwitchCoverFlow.onStart(state = ui, target = target, episodeLabel = episode.name, episodeIndex = episode.index, withCover = withCover).copy(autoNextIn = 0, autoNextEpisode = 0, autoNextEnabled = autoNextEnabled)
        Log.i(
            TAG,
            "TVPLAYER_OPEN title=${content?.title ?: "-"} channel=${ui.channelName}" + " ep=${episode.index} url_len=${episode.playUrl.length}" + " source=${failoverCursor.index + 1}/${liveStreams.size}"
        )
        scope.launch {
            val vodHeaders = if (content == null) emptyMap() else headersFor(episode.lineRef.sourceId)
            if (!ui.visible) return@launch
            if (generation != playGeneration) return@launch
            engine.stop()
            prepareCurrentSource(generation, episode, vodHeaders, FirstFrameFailoverPolicy.timeoutMs)
        }
        if (content != null) startAutoNextWatcher(generation)
    }
    private fun startAutoNextWatcher(generation: Int) {
        autoNextWatchJob = scope.launch {
            var nearEnd = false
            while (playGeneration == generation && ui.visible) {
                delay(if (nearEnd) TvAutoNextLogic.FAST_POLL_MS else TvAutoNextLogic.POLL_MS)
                if (playGeneration != generation || !ui.visible || content == null) break
                if (!ui.firstFrameReached) continue
                if (ui.phase != TvPlayerPhase.Playing) continue
                val exo = exoPlayer ?: continue
                val position = runCatching { exo.currentPosition }.getOrDefault(0L).coerceAtLeast(0L)
                val duration = runCatching { exo.duration }.getOrDefault(0L).coerceAtLeast(0L)
                nearEnd = duration > 0L && position + TvAutoNextLogic.WATCH_AHEAD_MS >= duration
                if (ui.positionMs != position || ui.durationMs != duration) { ui = ui.copy(positionMs = position, durationMs = duration) }
                val finished = duration > 0L && VodProgress.isFinishedAt(position, duration)
                if (autoNextDismissed) {
                    if (!finished) autoNextDismissed = false
                    continue
                }
                if (autoNextJob != null || ui.autoNextIn > 0) continue
                if (TvAutoNextLogic.shouldTrigger(enabled = autoNextEnabled, episodes = ui.episodes, current = ui.currentEpisode, positionMs = position, durationMs = duration)) {
                    TvAutoNextLogic.nextIndex(ui.episodes, ui.currentEpisode)?.let(::startAutoNext)
                }
            }
        }
    }
    private fun startAutoNext(index: Int) {
        autoNextJob?.cancel()
        ui = ui.copy(autoNextEpisode = index, autoNextIn = TvAutoNextLogic.COUNTDOWN_SECONDS)
        Log.i(TAG, "TVPLAYER_AUTO_NEXT_START ep=$index seconds=${TvAutoNextLogic.COUNTDOWN_SECONDS}")
        autoNextJob = scope.launch {
            for (second in TvAutoNextLogic.COUNTDOWN_SECONDS downTo 1) {
                delay(1_000L)
                if (ui.autoNextEpisode != index) return@launch
                ui = ui.copy(autoNextIn = second - 1)
            }
            autoNextJob = null
            Log.i(TAG, "TVPLAYER_AUTO_NEXT_FIRE ep=$index")
            selectEpisode(index)
        }
    }
    private fun prepareCurrentSource(generation: Int, episode: Episode, vodHeaders: Map<String, String>, windowMs: Long) {
        val stream = liveStreams.getOrNull(failoverCursor.index)
        val url = stream?.url ?: episode.playUrl
        if (content == null && ui.liveSourceUrl != url) { ui = ui.copy(liveSourceUrl = url) }
        val headers = if (content == null) liveHeadersForCurrentSource() else vodHeaders
        val done = AtomicBoolean(false)
        windowDone = done
        val timeoutJob = scope.launch {
            delay(windowMs)
            if (generation == playGeneration && done.compareAndSet(false, true)) {
                Log.w(
                    TAG,
                    "TVPLAYER_FAILOVER_TIMEOUT channel=${ui.channelName}" + " source=${failoverCursor.index + 1}/${liveStreams.size}" + " waited_ms=$windowMs url_len=${url.length}"
                )
                onWindowEnd(generation, episode, vodHeaders, FirstFrameOutcome.TIMEOUT)
            }
        }
        windowTimeoutJob = timeoutJob
        exoPlayer = engine.play(
            url = url,
            headers = headers,
            mimeType = engine.inferMimeType(url),
            connectTimeoutMs = LIVE_CONNECT_TIMEOUT_MS,
            readTimeoutMs = LIVE_READ_TIMEOUT_MS,
            onFirstFrame = {
                if (generation == playGeneration && done.compareAndSet(false, true)) {
                    timeoutJob.cancel()
                    ui = TvSwitchCoverFlow.onFirstFrame(state = ui, positionMs = exoPlayer?.currentPosition ?: 0L, durationMs = exoPlayer?.duration ?: 0L)
                    Log.i(TAG, "TVPLAYER_FIRST_FRAME ep=${episode.index} url_len=${url.length}" + " source=${failoverCursor.index + 1}/${liveStreams.size}")
                    recordLiveEvidence(url = url, alive = true)
                }
            },
            onError = { message ->
                if (generation == playGeneration && done.compareAndSet(false, true)) {
                    timeoutJob.cancel()
                    Log.w(TAG, "TVPLAYER_FAILOVER_ERROR channel=${ui.channelName}" + " source=${failoverCursor.index + 1}/${liveStreams.size} msg=$message")
                    onWindowEnd(generation, episode, vodHeaders, FirstFrameOutcome.ERROR)
                }
            },)
    }
    private fun onWindowEnd(generation: Int, episode: Episode, vodHeaders: Map<String, String>, outcome: FirstFrameOutcome) {
        if (generation != playGeneration) return
        windowTimeoutJob?.cancel()
        if (outcome != FirstFrameOutcome.PAINTED) {
            liveStreams.getOrNull(failoverCursor.index)?.url?.let { failedUrl -> recordLiveEvidence(url = failedUrl, alive = false)
            }
        }
        val step = TvLiveFailoverLogic.onWindowEnd(cursor = failoverCursor, outcome = outcome, sourceCount = liveStreams.size)
        when (step) {
            TvLiveFailoverLogic.Step.Painted -> Unit
            is TvLiveFailoverLogic.Step.SwitchNext -> {
                failoverCursor = TvLiveFailoverLogic.advanced(step.nextIndex)
                val next = liveStreams.getOrNull(step.nextIndex)
                val nextHost = next?.host ?: episode.name
                ui = TvSwitchCoverFlow.onSwitchToNext(state = ui, target = nextHost)
                Log.i(
                    TAG,
                    "TVPLAYER_SWITCH_SOURCE channel=${ui.channelName}" + " from=${failoverCursor.index}/${liveStreams.size}" + " to=${step.nextIndex + 1}/${liveStreams.size}" + " reason=${if (outcome == FirstFrameOutcome.TIMEOUT) "first_frame_timeout" else "first_frame_error"}" + " waited_ms=${FirstFrameFailoverPolicy.timeoutMs}"
                )
                engine.stop()
                prepareCurrentSource(generation, episode, vodHeaders, FirstFrameFailoverPolicy.timeoutMs)
            }
            TvLiveFailoverLogic.Step.Exhausted -> {
                onPlayerError(TvPlayerCopy.LIVE_SOURCES_EXHAUSTED)
                Log.w(
                    TAG,
                    "TVPLAYER_FAILOVER_EXHAUSTED channel=${ui.channelName}" + " sources=${liveStreams.size}" + " reason=${if (outcome == FirstFrameOutcome.TIMEOUT) "first_frame_timeout" else "first_frame_error"}"
                )
            }
        }
    }
    private fun onPlayerError(message: String) {
        windowTimeoutJob?.cancel()
        ui = TvSwitchCoverFlow.onFailure(state = ui, message = message)
        Log.w(TAG, "TVPLAYER_ERROR ep=${current?.index ?: -1} msg=$message")
    }
    private fun recordLiveEvidence(url: String, alive: Boolean) {
        val id = liveChannelId
        if (id.isBlank() || url.isBlank()) return
        val name = liveChannelName
        scope.launch(Dispatchers.IO) {
            runCatching {
                if (alive) {
                    rankingStore.markSourceAlive(id, name, url)
                } else { rankingStore.markSourceDead(id, name, url) }
            }
        }
    }
    private fun liveRanking() = liveChannelId.takeIf { it.isNotBlank() }?.let { rankingStore.channel(it) }
    private suspend fun headersFor(sourceId: String): Map<String, String> {
        headerCache[sourceId]?.let { return it }
        val subscription = runCatching { VodSubscriptionCache.get(app) }.getOrNull() ?: return emptyMap()
        val source = subscription.sources.firstOrNull { it.id == sourceId } ?: return emptyMap()
        return VodCandidates.headers(source).also { headerCache[sourceId] = it }
    }
    private fun liveHeaders(stream: StreamUrl?): Map<String, String> {
        val base = stream?.headers ?: emptyMap()
        return if (base.keys.any { it.equals("User-Agent", ignoreCase = true) }) {
            base
        } else { base + ("User-Agent" to StreamProbe.DEFAULT_UA) }
    }
    private fun liveHeadersForCurrentSource(): Map<String, String> = liveHeaders(liveStreams.getOrNull(failoverCursor.index) ?: liveStream)
    val episodeColumns: Int get() = TvDimens.EpisodeColumns
    private companion object { const val LIVE_CONNECT_TIMEOUT_MS = 15_000; const val LIVE_READ_TIMEOUT_MS = 15_000 }
}
