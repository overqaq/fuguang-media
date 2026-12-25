package com.fanqie.media.iptv
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import androidx.media3.common.Player
import com.fanqie.media.BuildConfig
import com.fanqie.media.FanqieApp
import com.fanqie.media.core.*
import com.fanqie.media.data.SourceEntity
import com.fanqie.media.player.FanqiePlayer
import com.fanqie.media.source.*
import com.fanqie.media.vod.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.*
import kotlin.coroutines.resume
enum class IptvPhase { LOADING, PROBING, PLAYING, FAILED }
data class NowPlaying(val channelId: String, val channelName: String, val url: String, val host: String, val rank: Int, val latencyMs: Long)
data class IptvUiState(
    val phase: IptvPhase = IptvPhase.LOADING, val status: String = "正在为你挑选能看的台", val channels: List<IptvChannel> = emptyList(),
    val playableIds: Set<String> = emptySet(), val deadIds: Set<String> = emptySet(), val nowPlaying: NowPlaying? = null, val scanned: Int = 0,
    val scanTotal: Int = 0, val epgStatus: String = "EPG 加载中", val epgDates: List<String> = emptyList(), val epgDate: String = "",
    val epgTimezone: String = "Asia/Shanghai", val epgLoading: Boolean = false, val epgProgramsByChannel: Map<String, List<Triple<Long, Long,
    String>>> = emptyMap(), val epgTodayProgramsByChannel: Map<String, List<Triple<Long, Long, String>>> = emptyMap(),
    val manualSourceUrls: Map<String, String> = emptyMap(), val favoriteIds: Set<String> = emptySet(), val switchNote: String? = null,
    val rankStatus: String = "源排序：等待首次测速", val rankingUpdatedAt: Long = 0L, val switching: Boolean = false, val switchingTo: String? = null)
private data class ProbeTarget(val channel: IptvChannel, val stream: StreamUrl)
private sealed class PlayResult {
    data object FirstFrame : PlayResult()
    data class Failed(val reason: String) : PlayResult()
    data object Timeout : PlayResult()
}
class IptvBootCoordinator(
    context: Context,
    private val scope: CoroutineScope,
    private val clock: NowClock = NowClock { System.currentTimeMillis() },
) : VodPlaybackSink {
    private val app = context.applicationContext
    private val repository = IptvRepository(app)
    private val probe = StreamProbe()
    private val epgLoader = EpgLoader()
    private val epgIndexStore = EpgIndexStore(app)
    private val epgPrograms = EpgProgramRepository(app)
    private val liveSourcePrefs = LiveSourcePrefs(app)
    private val favoriteStore: LiveFavoriteStore? by lazy {
        (app as? FanqieApp)?.let { LiveFavoriteStore(it.database.favoriteDao()) }
    }
    private val player = FanqiePlayer(app)
    private val race = RaceEngine()
    private val breakers = BreakerRegistry()
    private val rankingStore = RankingStore(app, clock)
    private val preconnect = PreconnectWarmer(scope)
    private val inputGate = InputPriorityGate()
    private val sourceLoader = SubscriptionLoader(
        config = SourceBuildConfig.current(),
        consent = (app as FanqieApp).consentStore,
        transport = OkHttpSourceTransport(),
        cache = FileSourceCache(app),
        builtinJson = {
            runCatching {
                app.assets.open("subscription.json").bufferedReader().use { it.readText() }
            }.getOrNull()
        },
        elapsedClock = SystemClock::elapsedRealtime,
        bootMarker = { BootMarker.current(app) },)
    @Volatile private var sourcePolicy: SourcePolicy = SourcePolicy.NONE
    private val deadPolicy = DeadSourcePolicy.production()
    @Volatile private var bypassFreezeGeneration = -1L
    @Volatile private var bypassFreezeChannelId: String? = null
    private val failedUrls: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    @Volatile private var stallTestInjected = false
    private val _state = MutableStateFlow(
        IptvUiState(manualSourceUrls = runCatching { liveSourcePrefs.all() }.getOrDefault(emptyMap())),)
    val state: StateFlow<IptvUiState> = _state
    @Volatile private var epgIndexUrl: String? = null
    @Volatile private var epgIndexCache: EpgIndexParser.Index? = null
    private val epgLoadGeneration = AtomicInteger(0)
    val playerFlow = player.playerFlow
    val secondaryPlayerFlow = player.secondaryPlayerFlow
    val raceVisible = player.raceVisible
    private val probeCache = ConcurrentHashMap<String, ProbeOutcome>()
    private val playbackStarted = AtomicBoolean(false)
    private val firstFrameLogged = AtomicBoolean(false)
    private val rankScanRunning = AtomicBoolean(false)
    private val switchStartAt = AtomicLong(0L)
    @Volatile private var switchTargetId: String = ""
    private val stallBudget = StallSwitchBudget()
    @Volatile private var channels: List<IptvChannel> = emptyList()
    private var bootStartMs = SystemClock.elapsedRealtime()
    private var playbackJob: Job? = null
    private var watchdogJob: Job? = null
    private var rankScanJob: Job? = null
    private var refreshLoopJob: Job? = null
    private var verifyJob: Job? = null
    private var failoverJob: Job? = null
    private var fastProbeJob: Job? = null
    private val intents = PlayIntentTracker()
    private val playGeneration: Long get() = intents.generation
    private val rapidSwitch = RapidSwitchTracker()
    @Volatile private var rapidAggressiveGeneration = -1L
    @Volatile private var rapidParallelEnabled = true
    @Volatile private var vodActive = false
    @Volatile private var liveTornDown = false
    @Volatile private var lastWatchedChannelId: String? = null
    private val failedChannels = Collections.synchronizedSet(mutableSetOf<String>())
    fun start(
        poisonFirstUrl: Boolean = false, forceRankRefresh: Boolean = false, stallTestUrls: List<String> = emptyList(),
        rapidSwitchAggressive: Boolean = true, rapidSwitchWindowMs: Long = ColdStartConfig.RAPID_SWITCH_WINDOW_MS,
        rapidSwitchParallel: Boolean = true) {
        rapidSwitch.configure(rapidSwitchAggressive, rapidSwitchWindowMs)
        rapidParallelEnabled = rapidSwitchParallel
        rapidAggressiveGeneration = -1L
        bootStartMs = SystemClock.elapsedRealtime()
        ColdStartTrace.mark("boot_start")
        Log.i(TAG_BOOT, "BOOT_START category=iptv")
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { sourceLoader.load() }
            sourcePolicy = loaded.policy.withLocallyAlive(deadPolicy.localAliveUrls)
            Log.i(
                SourceContract.TAG,
                "SRC_APPLY tier=${loaded.origin.wire} version=${loaded.payload.version}" + " sources=${loaded.payload.sources.size} reason=${loaded.reason}",)
            ColdStartTrace.mark("iptv_parse_start")
            val asset = withContext(Dispatchers.IO) { repository.load(loaded.payload.subscription) }
            ColdStartTrace.mark("iptv_parse_end", "channels=${asset.channels.size} urls=${asset.channels.sumOf { it.urls.size }}")
            val hotIds = loaded.payload.hotChannelIds
            val channelsWithHot = if (hotIds.isEmpty()) {
                asset.channels
            } else {
                asset.channels.map { channel ->
                    if (channel.id in hotIds) channel.copy(hot = true) else channel
                }
            }
            if (hotIds.isNotEmpty()) {
                Log.i(SourceContract.TAG, "SRC_HOT channels=${hotIds.size} sample=${hotIds.take(12).joinToString(",")}")
            }
            val meta = sourcePolicy.metaByUrl()
            val storedSnapshot = withContext(Dispatchers.IO) { rankingStore.load() }
            val snapshot = if (meta.isEmpty()) {
                storedSnapshot
            } else { RankingEngine.annotateSnapshot(storedSnapshot, meta) }
            seedDeadOverrides(snapshot)
            if (loaded.sameVersionAsCache) {
                Log.i(SourceContract.TAG, "SRC_APPLY same_version=true version=${loaded.payload.version}" + " cache_write=skip persist=mapping+meta")
            }
            persistSourceAnnotations(channelsWithHot, meta)
            val now = clock.nowMs()
            val stallTestChannel = StallTestInjection.createChannel(stallTestUrls)
            val ranked = RankingEngine.apply(channelsWithHot, snapshot)
            val stallTargetIndex = if (stallTestChannel != null) {
                ranked.indexOfFirst { channel -> HotChannels.isHot(channel) && sourcePolicy.autoCandidates(channel.urls, SystemClock.elapsedRealtime()).isNotEmpty()
                }
            } else { -1 }
            val bootChannels = if (stallTargetIndex >= 0 && stallTestChannel != null) {
                ranked.toMutableList().also { list -> val target = list[stallTargetIndex]
                    list[stallTargetIndex] = target.copy(
                        urls = stallTestChannel.urls.mapIndexed { index, stream -> stream.copy(rank = index + 1)
                        },)
                }
            } else { ranked }
            val stallTestChannelId = if (stallTargetIndex >= 0) {
                bootChannels[stallTargetIndex].id
            } else { null }
            stallTestInjected = stallTestChannelId != null
            channels = bootChannels
            val hasRanking = snapshot.channels.isNotEmpty()
            val hotChannels = HotChannels.hotOnly(bootChannels)
            val hotUrlTotal = hotChannels.sumOf { it.urls.size }
            val favoriteKeys = withContext(Dispatchers.IO) {
                runCatching { favoriteStore?.favoriteKeys() }.getOrNull().orEmpty()
            }
            val favoriteIds = bootChannels.filter { LiveFavorite.stableKey(it.name) in favoriteKeys }.map { it.id }.toSet()
            _state.update {
                it.copy(
                    phase = IptvPhase.PROBING,
                    status = if (hasRanking) "按上次测速结果起播" else "正在为你挑选能看的台",
                    channels = bootChannels,
                    favoriteIds = favoriteIds,
                    scanned = if (hasRanking) hotUrlTotal else 0,
                    scanTotal = hotUrlTotal,
                    rankStatus = if (hasRanking) {
                        "源排序：${snapshot.channels.size} 台（上次测速）"
                    } else { "源排序：等待首次测速" },
                    rankingUpdatedAt = snapshot.updatedAt,)
            }
            Log.i(TAG_BOOT, "BOOT_DONE categories=1 inputs_required=0")
            Log.i(TAG_ROUTE, "RANK_LOAD channels=${snapshot.channels.size} updated_at=${snapshot.updatedAt} " + "has_ranking=$hasRanking")
            Log.i(TAG_ROUTE, RankingPolicy.policyLine(snapshot.updatedAt, now))
            Log.i(
                TAG_ROUTE,
                "HOT_CHANNELS hot=${hotChannels.size} cold=${bootChannels.size - hotChannels.size} " + "hot_urls=$hotUrlTotal ttl_ms=${CoreConstants.RANK_PROBE_TTL_MS}"
            )
            logRankTop(bootChannels, CoreConstants.RANK_LOG_TOP_CHANNELS)
            initDatabase()
            loadEpg(asset.subscription.epgUrl)
            val first = bootChannels.firstOrNull { channel -> HotChannels.isHot(channel) &&
                    sourcePolicy.autoCandidates(channel.urls, SystemClock.elapsedRealtime()).isNotEmpty()
            }
            val stallTestStream = if (stallTestInjected && first != null && first.id == stallTestChannelId) {
                sourcePolicy.autoCandidates(first.urls, SystemClock.elapsedRealtime()).firstOrNull()
            } else { null }
            val stallTestActive = stallTestChannelId != null && first != null && first.id == stallTestChannelId && stallTestStream != null
            stallTestInjected = stallTestActive
            if (stallTestActive && first != null && stallTestStream != null) {
                Log.i(TAG_ROUTE, "STALL_TEST_INJECT channel=${first.id} urls=${first.urls.size} " + "debug=${BuildConfig.DEBUG} first=${stallTestStream.url}")
                playbackStarted.set(true)
                scope.launch(Dispatchers.Main) { playChannel(first, stallTestStream, 0L) }
            } else if (poisonFirstUrl && first != null) {
                val bad = first.urls.first().copy(url = POISON_URL, source = "poison", rank = 1, latencyMs = 0L)
                val rest = first.urls.mapIndexed { index, stream -> stream.copy(rank = index + 2)
                }
                val mutated = first.copy(urls = listOf(bad) + rest)
                channels = bootChannels.map { if (it.id == mutated.id) mutated else it }
                _state.update { it.copy(channels = channels) }
                playbackStarted.set(true)
                scope.launch(Dispatchers.Main) { playChannel(mutated, bad, 0L) }
            } else if (hasRanking && first != null) {
                val stream = sourcePolicy.autoCandidates(first.urls, SystemClock.elapsedRealtime()).firstOrNull()
                if (stream == null) {
                    launchFastProbe()
                    startRefreshLoop()
                    return@launch
                }
                playbackStarted.set(true)
                scope.launch(Dispatchers.Main) { playChannel(first, stream, stream.latencyMs) }
            } else { launchFastProbe() }
            if (stallTestInjected) {
                Log.i(TAG_ROUTE, "RANK_SCAN_SKIP reason=stall_test_inject")
            } else if (forceRankRefresh) {
                Log.i(TAG_ROUTE, "RANK_REFRESH trigger=manual")
                launchRankScan("manual")
            } else if (RankingPolicy.needsRefresh(snapshot.updatedAt, now)) { launchRankScan("boot_stale") }
            startRefreshLoop()
        }
    }
    fun onChannelFocused(channel: IptvChannel) {
        if (vodActive) return
        val nowElapsed = SystemClock.elapsedRealtime()
        val policy = sourcePolicy
        val frozen = policy.frozenUrls(channel.urls, nowElapsed).toSet()
        val ranked = rankingStore.channel(channel.id)?.sources.orEmpty().associateBy { it.url }
        val ordered = policy.autoCandidates(channel.urls, nowElapsed)
        val preconnectChannel = if (ordered == channel.urls) {
            channel
        } else { channel.copy(urls = ordered) }
        fun serverAdvised(stream: StreamUrl): Boolean = policy.advisedState(stream.url, nowElapsed) != null
        preconnect.onFocus(
            channel = preconnectChannel,
            isWarmable = { stream -> val measured = ranked[stream.url]
                stream.url !in frozen && !breakers.get(stream.url).isOpen() && stream.url !in failedUrls &&
                    (serverAdvised(stream) || ((measured == null || measured.measuredAt <= 0L || measured.ok) && probeCache[stream.url]?.ok != false))
            },
            isDead = { stream -> serverAdvised(stream) },)
    }
    fun noteUserInput() { inputGate.notifyInput() }
    fun playChannel(channel: IptvChannel, preferred: StreamUrl? = null, latencyMs: Long = 0L, userSwitch: Boolean = false, explicitSourceSwitch: Boolean = false) {
        if (vodActive) { Log.i(TAG_ROUTE, "PLAY_SKIP category=iptv reason=vod_active"); return }
        if (liveTornDown) {
            Log.i(TAG_ROUTE, "PLAY_SKIP category=iptv reason=live_left channel=${channel.name}")
            return
        }
        val savedManualUrl = if (explicitSourceSwitch) null else liveSourcePrefs.manualUrl(channel.id)
        val manualStream = savedManualUrl?.let { url -> channel.urls.firstOrNull { it.url == url } }
        val autoFirstUrl = if (manualStream != null && !explicitSourceSwitch) {
            sourcePolicy.autoCandidates(channel.urls, SystemClock.elapsedRealtime()).firstOrNull()?.url
        } else { null }
        val effectivePreferred = when {
            manualStream != null && (preferred == null || preferred.url == channel.firstUrl?.url || preferred.url == autoFirstUrl) -> manualStream
            else -> preferred
        }
        val preferManualFirst = manualStream != null && effectivePreferred?.url == manualStream.url
        val effectiveLatencyMs = if (effectivePreferred !== preferred && effectivePreferred != null) {
            effectivePreferred.latencyMs
        } else { latencyMs }
        val start = intents.begin(
            channelId = channel.id, url = effectivePreferred?.url, userSwitch = userSwitch, visibleChannelId = _state.value.nowPlaying?.channelId,
            playingNow = _state.value.phase == IptvPhase.PLAYING, explicitSourceSwitch = explicitSourceSwitch)
        if (start.reused) {
            Log.i(TAG_BOOT, "SWITCH_SUPERSEDE_SKIP channel=${channel.id} generation=${start.intent.generation}" + " reason=same_channel_playing")
            return
        }
        val generation = start.intent.generation
        if (userSwitch) {
            val rapid = rapidSwitch.onUserSwitch(SystemClock.elapsedRealtime())
            if (rapid.rapid) {
                rapidAggressiveGeneration = generation
                if (BuildConfig.DEBUG) {
                    Log.d(
                        TAG_BOOT,
                        "RAPID_WINDOW channel=${channel.id} generation=$generation" + " gap_ms=${rapid.gapMs} window_ms=${rapidSwitch.windowMs}" + " rank1_timeout_ms=${ColdStartConfig.RAPID_RANK1_TIMEOUT_MS}"
                    )
                }
            } else { rapidAggressiveGeneration = -1L }
        }
        val previous = start.previous
        val cover = SwitchCoverPolicy.begin(channel.name)
        _state.update { it.copy(switching = cover.switching, switchingTo = cover.switchingTo) }
        if (userSwitch) {
            val pendingStart = switchStartAt.getAndSet(SystemClock.elapsedRealtime())
            if (pendingStart != 0L) {
                Log.i(TAG_BOOT, "SWITCH_ABORT channel=$switchTargetId elapsed_ms=${SystemClock.elapsedRealtime() - pendingStart} reason=preempted")
            }
            switchTargetId = channel.id
            stallBudget.reset()
            Log.i(TAG_BOOT, "SWITCH_START channel=${channel.id} from=${_state.value.nowPlaying?.channelId ?: "none"}")
        }
        if (userSwitch) {
            bypassFreezeGeneration = generation
            bypassFreezeChannelId = channel.id
            val frozen = sourcePolicy.frozenUrls(channel.urls, SystemClock.elapsedRealtime())
            if (frozen.isNotEmpty()) {
                Log.i(TAG_ROUTE, "SRC_FREEZE_BYPASS channel=${channel.id} count=${frozen.size}" + " reason=user_switch policy=${sourcePolicy.version}")
            }
        }
        val cancelledJobs = listOfNotNull(
            playbackJob.takeIf { it?.isActive == true },
            watchdogJob.takeIf { it?.isActive == true },
            verifyJob.takeIf { it?.isActive == true },
            failoverJob.takeIf { it?.isActive == true },
            fastProbeJob.takeIf { it?.isActive == true },
        ).size
        playbackJob?.cancel()
        watchdogJob?.cancel()
        verifyJob?.cancel()
        failoverJob?.cancel()
        failoverJob = null
        fastProbeJob?.cancel()
        fastProbeJob = null
        if (previous != null && previous.generation != intents.paintedGeneration) {
            player.abandonPendingSession()
            Log.i(TAG_ROUTE, "SWITCH_SUPERSEDE_CANCEL previous=${previous.generation}" + " channel=${previous.channelId} reason=old_not_painted")
        }
        Log.i(
            TAG_BOOT,
            "SWITCH_SUPERSEDE channel=${channel.id} from=${previous?.channelId ?: "none"}" + " generation=$generation previous_generation=${previous?.generation ?: 0L}" + " cancelled_jobs=$cancelledJobs cancelled_intents=${if (previous != null) 1 else 0}" + " total_superseded=${start.supersededCount} user_switch=$userSwitch" + " explicit_source_switch=$explicitSourceSwitch"
        )
        player.sessionErrorListener = null
        failedChannels.clear()
        if (userSwitch) { failedUrls.clear() }
        playbackJob = scope.launch(Dispatchers.Main) {
            val ok = playSession(
                generation = generation, startChannel = channel, preferred = effectivePreferred, latencyMs = effectiveLatencyMs,
                allowChannelScan = !userSwitch, preferredFirst = explicitSourceSwitch && effectivePreferred != null || preferManualFirst)
            if (!ok && generation == playGeneration) {
                switchStartAt.set(0L)
                val cover = SwitchCoverPolicy.end()
                _state.update { it.copy(phase = IptvPhase.FAILED, status = "本机网络播不了 IPTV", switching = cover.switching, switchingTo = cover.switchingTo) }
            }
        }
    }
    fun switchToNextSource(channel: IptvChannel) {
        if (vodActive) { Log.i(TAG_ROUTE, "SOURCE_SWITCH_SKIP category=iptv reason=vod_active"); return }
        val now = _state.value.nowPlaying
        val currentUrl = if (now?.channelId == channel.id) now.url else null
        val ordered = sourcePolicy.autoCandidates(channel.urls, SystemClock.elapsedRealtime())
        if (ordered.isEmpty()) return
        val next = SourceFailover.next(ordered, currentUrl) ?: ordered.firstOrNull { it.url != currentUrl } ?: return
        Log.i(TAG_ROUTE, "SOURCE_SWITCH_EXPLICIT channel=${channel.id} from=${currentUrl ?: "none"} to=${next.url}")
        playChannel(channel = channel, preferred = next, latencyMs = next.latencyMs, userSwitch = true, explicitSourceSwitch = true)
    }
    fun toggleFavorite(channel: IptvChannel) {
        val store = favoriteStore ?: return
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val added = store.toggle(channel.name, channel.logo)
                    val keys = store.favoriteKeys()
                    val list = channels.ifEmpty { _state.value.channels }
                    added to LiveFavoriteStore.matchingIds(keys, list.map { it.id to it.name })
                }.getOrNull()
            } ?: return@launch
            _state.update { it.copy(favoriteIds = result.second) }
            Log.i(TAG_BOOT, "LIVE_FAVORITE channel=${channel.id} favorite=${result.first} count=${result.second.size}")
        }
    }
    fun selectSource(channel: IptvChannel, stream: StreamUrl?) {
        if (vodActive) {
            Log.i(TAG_ROUTE, "SOURCE_MANUAL_SKIP category=iptv reason=vod_active channel=${channel.id}")
            return
        }
        runCatching { liveSourcePrefs.setManualUrl(channel.id, stream?.url) }
        _state.update {
            it.copy(manualSourceUrls = runCatching { liveSourcePrefs.all() }.getOrDefault(it.manualSourceUrls))
        }
        Log.i(TAG_ROUTE, "SOURCE_MANUAL_PICK channel=${channel.id} mode=${if (stream == null) "auto" else "manual"}" + " url=${stream?.url ?: "auto"}")
        playChannel(channel = channel, preferred = stream, latencyMs = stream?.latencyMs ?: 0L, userSwitch = true, explicitSourceSwitch = true)
    }
    fun selectEpgDate(date: String) {
        val current = _state.value
        if (date.isBlank()) return
        if (date == current.epgDate && (current.epgLoading || current.epgProgramsByChannel.isNotEmpty())) return
        val index = epgIndexCache ?: epgIndexStore.load() ?: return
        if (date !in index.dates) return
        val today = index.datesInZone().firstOrNull { it in index.dates } ?: index.dates.firstOrNull().orEmpty()
        loadEpgPrograms(index, date, isToday = date == today)
    }
    override fun prepareVod() {
        vodActive = true
        playbackStarted.set(true)
        val start = intents.supersede("vod_prepare")
        val cancelledJobs = listOfNotNull(
            playbackJob.takeIf { it?.isActive == true },
            watchdogJob.takeIf { it?.isActive == true },
            verifyJob.takeIf { it?.isActive == true },
            failoverJob.takeIf { it?.isActive == true },
            fastProbeJob.takeIf { it?.isActive == true },
        ).size
        playbackJob?.cancel()
        watchdogJob?.cancel()
        verifyJob?.cancel()
        failoverJob?.cancel()
        failoverJob = null
        fastProbeJob?.cancel()
        fastProbeJob = null
        player.sessionErrorListener = null
        player.stop()
        preconnect.cancel()
        Log.i(
            TAG_BOOT,
            "SWITCH_SUPERSEDE channel=vod from=${start.previous?.channelId ?: "none"}" + " generation=${start.intent.generation}" + " cancelled_jobs=$cancelledJobs cancelled_intents=${if (start.previous != null) 1 else 0}" + " total_superseded=${start.supersededCount} reason=vod_prepare"
        )
        val cover = SwitchCoverPolicy.end()
        _state.update { it.copy(switching = cover.switching, switchingTo = cover.switchingTo) }
        Log.i(TAG_ROUTE, "VOD_PLAY_PREPARE")
    }
    override fun playVod(
        url: String, headers: Map<String, String>, title: String, sourceId: String, sourceName: String, episodeLabel: String, category: String,
        onFirstFrame: () -> Unit, onError: (String) -> Unit) {
        vodActive = true
        playbackStarted.set(true)
        val start = intents.supersede("vod:$title", url)
        val cancelledJobs = listOfNotNull(
            playbackJob.takeIf { it?.isActive == true },
            watchdogJob.takeIf { it?.isActive == true },
            verifyJob.takeIf { it?.isActive == true },
            failoverJob.takeIf { it?.isActive == true },
            fastProbeJob.takeIf { it?.isActive == true },
        ).size
        playbackJob?.cancel()
        watchdogJob?.cancel()
        verifyJob?.cancel()
        failoverJob?.cancel()
        failoverJob = null
        fastProbeJob?.cancel()
        fastProbeJob = null
        player.sessionErrorListener = null
        val generation = start.intent.generation
        Log.i(
            TAG_BOOT,
            "SWITCH_SUPERSEDE channel=vod from=${start.previous?.channelId ?: "none"}" + " generation=$generation cancelled_jobs=$cancelledJobs" + " cancelled_intents=${if (start.previous != null) 1 else 0}" + " total_superseded=${start.supersededCount} reason=vod_play"
        )
        val startedAt = SystemClock.elapsedRealtime()
        Log.i(TAG_ROUTE, "PLAY category=vod title=$title source=$sourceId source_name=$sourceName" + " episode=$episodeLabel url=$url")
        player.play(
            url = url,
            headers = headers,
            mimeType = player.inferMimeType(url),
            connectTimeoutMs = VOD_CONNECT_TIMEOUT_MS,
            readTimeoutMs = VOD_READ_TIMEOUT_MS,
            onFirstFrame = {
                if (generation == playGeneration && vodActive) {
                    Log.i(
                        TAG_BOOT,
                        "FIRST_FRAME category=$category" + " elapsed_ms=${SystemClock.elapsedRealtime() - startedAt}" + " source=$sourceId episode=$episodeLabel url_rank=1"
                    )
                    onFirstFrame()
                }
            },
            onError = { message ->
                if (generation == playGeneration && vodActive) {
                    Log.w(TAG_ROUTE, "PLAY_FAIL category=vod title=$title source=$sourceId err=$message")
                    onError(message)
                }
            },)
    }
    override fun stopVod() {
        if (!vodActive) return
        vodActive = false
        val start = intents.supersede("vod_stop")
        playbackJob?.cancel()
        watchdogJob?.cancel()
        verifyJob?.cancel()
        failoverJob?.cancel()
        failoverJob = null
        fastProbeJob?.cancel()
        fastProbeJob = null
        player.sessionErrorListener = null
        player.stop()
        Log.i(
            TAG_BOOT,
            "SWITCH_SUPERSEDE channel=live_resume from=vod generation=${start.intent.generation}" + " total_superseded=${start.supersededCount} reason=vod_stop",)
        Log.i(TAG_ROUTE, "VOD_PLAY_STOP")
        if (liveTornDown) { Log.i(TAG_ROUTE, "IPTV_RESUME_SKIP reason=torn_down"); return }
        val now = _state.value.nowPlaying
        if (now != null) {
            val channel = channels.firstOrNull { it.id == now.channelId }
            if (channel != null) {
                Log.i(TAG_ROUTE, "IPTV_RESUME channel=${channel.name}")
                stallBudget.reset()
                playChannel(channel, channel.urls.firstOrNull { it.url == now.url }, 0L)
            }
        }
    }
    @MainThread fun leaveLive() {
        if (vodActive) return
        _state.value.nowPlaying?.channelId?.let { lastWatchedChannelId = it }
        if (liveTornDown && !player.isPlayingOnMain()) {
            _state.update { it.copy(nowPlaying = null) }
            return
        }
        liveTornDown = true
        intents.supersede("live_leave")
        playbackJob?.cancel()
        watchdogJob?.cancel()
        verifyJob?.cancel()
        failoverJob?.cancel()
        failoverJob = null
        fastProbeJob?.cancel()
        fastProbeJob = null
        player.sessionErrorListener = null
        player.stop()
        preconnect.cancel()
        _state.update { it.copy(nowPlaying = null) }
        Log.i(TAG_ROUTE, "LIVE_LEAVE torn_down=true")
    }
    fun reenterLive() = reenterLive(null)
    fun reenterLive(requested: IptvChannel?) {
        if (!liveTornDown && requested == null) return
        liveTornDown = false
        val id = requested?.id ?: _state.value.nowPlaying?.channelId ?: lastWatchedChannelId
        val channel = channels.firstOrNull { it.id == id } ?: channels.firstOrNull { it.id !in _state.value.deadIds && it.urls.isNotEmpty() } ?: return
        stallBudget.reset()
        Log.i(TAG_ROUTE, "LIVE_REENTER channel=${channel.name}")
        playChannel(channel, channel.firstUrl, userSwitch = true)
    }
    override suspend fun positionMs(): Long = withContext(Dispatchers.Main) { runCatching { player.positionMs() }.getOrDefault(0L) }
    override suspend fun durationMs(): Long = withContext(Dispatchers.Main) { runCatching { player.lengthMs() }.getOrDefault(0L) }
    override suspend fun seekTo(positionMs: Long) {
        withContext(Dispatchers.Main) { runCatching { player.seekTo(positionMs) } }
    }
    private fun nextChannelAfter(after: IptvChannel): IptvChannel? {
        val currentIndex = channels.indexOfFirst { it.id == after.id }
        return channels.drop((currentIndex + 1).coerceAtLeast(0)).firstOrNull { it.id !in failedChannels } ?: channels.firstOrNull { it.id !in failedChannels }
    }
    private fun playNextChannel(after: IptvChannel, generation: Long) {
        if (!intents.isCurrent(generation)) { logStaleDrop(generation, "next_channel"); return }
        val next = nextChannelAfter(after) ?: return
        val stream = sourcePolicy.autoCandidates(next.urls, SystemClock.elapsedRealtime()).firstOrNull() ?: return
        launchFailover(generation, "next_channel") { playChannel(next, stream, stream.latencyMs) }
    }
    private suspend fun playSession(generation: Long, startChannel: IptvChannel, preferred: StreamUrl?, latencyMs: Long, allowChannelScan: Boolean = true, preferredFirst: Boolean = false): Boolean {
        var channel = startChannel
        var preferredStream = preferred
        var firstPass = true
        while (generation == playGeneration) {
            val played = tryChannel(generation, channel, preferredStream, preferredFirst && firstPass)
            if (played) return true
            failedChannels.add(channel.id)
            if (!allowChannelScan) {
                Log.w(TAG_ROUTE, "FAILOVER_STOP channel=${channel.id} generation=$generation" + " reason=sources_exhausted allow_channel_scan=false")
                return false
            }
            val index = channels.indexOfFirst { it.id == channel.id }
            val next = channels.drop((index + 1).coerceAtLeast(0)).firstOrNull { it.id !in failedChannels } ?: channels.firstOrNull { it.id !in failedChannels }
            if (next == null || !firstPass && next.id == startChannel.id) return false
            channel = next
            if (channel.id != startChannel.id && bypassFreezeChannelId != null) {
                bypassFreezeChannelId = null
                Log.i(TAG_ROUTE, "SRC_FREEZE_BYPASS_CLEAR channel=${channel.id} reason=auto_channel_switch")
            }
            preferredStream = null
            firstPass = false
            latencyMs.let { }
        }
        return false
    }
    private suspend fun tryChannel(generation: Long, channel: IptvChannel, preferred: StreamUrl?, preferredFirst: Boolean = false): Boolean {
        if (channel.urls.isEmpty()) return false
        val streams = buildList {
            preferred?.let { add(it) }
            channel.urls.forEach { if (it.url != preferred?.url) add(it) }
        }
        val autoNow = SystemClock.elapsedRealtime()
        val bypass = SourceSelection.bypassesFreeze(requestGeneration = generation, bypassGeneration = bypassFreezeGeneration, channelId = channel.id, bypassChannelId = bypassFreezeChannelId)
        val ordered = if (preferredFirst) streams else { SourceSelection.order(streams, sourcePolicy, autoNow, bypass) }
        val advisedStates = ordered.map { sourcePolicy.advisedState(it.url, autoNow) }
        val deadCandidates = advisedStates.count { it == SourceState.DEAD }
        val degradedCandidates = advisedStates.count { it == SourceState.DEGRADED }
        val advisedCandidates = deadCandidates + degradedCandidates
        val allAdvised = ordered.isNotEmpty() && advisedCandidates == ordered.size
        val allDead = allAdvised && deadCandidates == ordered.size
        if (!bypass) {
            val frozen = sourcePolicy.frozenUrls(streams, autoNow)
            val frozenSkipped = frozen.count { url -> ordered.none { it.url == url } }
            deadPolicy.onFrozenSkips(frozenSkipped)
            if (frozenSkipped > 0 || advisedCandidates > 0) {
                Log.i(
                    TAG_ROUTE,
                    "SRC_FREEZE_SKIP channel=${channel.id} frozen=$frozenSkipped" + " dead=$deadCandidates degraded=$degradedCandidates" + " candidates=${ordered.size} policy=${sourcePolicy.version}"
                )
            }
            if (frozenSkipped > 0) {
                Log.i(TAG_ROUTE, "FROZEN_SKIP channel=${channel.id} count=$frozenSkipped" + " urls=${frozen.filter { url -> ordered.none { it.url == url } }.joinToString(",")}")
            }
        }
        deadPolicy.beginSwitch()
        var startIndex = 0
        if (generation == rapidAggressiveGeneration) {
            when (val race = tryRapidRace(generation, channel, ordered)) {
                is RapidRaceResult.Painted -> {
                    return handlePainted(generation = generation, channel = channel, stream = race.stream, advisedState = null, index = race.index, warmAgeMs = race.warmAgeMs)
                }
                RapidRaceResult.Failed -> startIndex = 2
                null -> Unit
            }
        }
        for (index in startIndex until ordered.size) {
            val stream = ordered[index]
            if (generation != playGeneration) return false
            val advisedState = if (bypass) null else sourcePolicy.advisedState(stream.url, autoNow)
            if (advisedState != null) {
                val lastResort = allAdvised && deadPolicy.isCoolingDown(stream.url, autoNow) && ordered.drop(index + 1).none { candidate ->
                        sourcePolicy.advisedState(candidate.url, autoNow) != null && !deadPolicy.isCoolingDown(candidate.url, autoNow)
                    }
                val prefix = advisedPrefix(advisedState)
                when (deadPolicy.decide(stream.url, autoNow, lastResort = lastResort)) {
                    DeadDecision.SKIP_COOLDOWN -> {
                        deadPolicy.onAdvisedSkipCooldown(advisedState)
                        Log.i(TAG_ROUTE, "${prefix}_SKIP_COOLDOWN channel=${channel.id} rank=${stream.rank}" + " url=${stream.url} reason=cooldown")
                        continue
                    }
                    DeadDecision.SKIP_LIMIT -> {
                        deadPolicy.onAdvisedSkipLimit(advisedState)
                        Log.i(TAG_ROUTE, "${prefix}_SKIP_LIMIT channel=${channel.id} rank=${stream.rank}" + " url=${stream.url} cap=${deadPolicy.config.maxTriesPerSwitch}")
                        continue
                    }
                    DeadDecision.ALLOW -> Unit
                }
            }
            val ignoreBreaker = advisedState != null && deadPolicy.shouldIgnoreBreaker(allAdvised)
            val breaker = breakers.get(stream.url)
            if (breaker.isOpen()) {
                if (!ignoreBreaker) {
                    Log.i(TAG_ROUTE, "BREAKER_SKIP category=iptv url=${stream.sourceTag} state=open")
                    continue
                }
                Log.i(TAG_ROUTE, "BREAKER_BYPASS category=iptv url=${stream.sourceTag} state=open" + " reason=${advisedPrefix(advisedState)}_last_resort")
            }
            if (breaker.state == BreakerState.HALF_OPEN && !breaker.tryAcquireProbe()) {
                if (!ignoreBreaker) {
                    Log.i(TAG_ROUTE, "BREAKER_SKIP category=iptv url=${stream.sourceTag} state=half_open_busy")
                    continue
                }
                Log.i(TAG_ROUTE, "BREAKER_BYPASS category=iptv url=${stream.sourceTag} state=half_open_busy" + " reason=${advisedPrefix(advisedState)}_last_resort")
            }
            if (advisedState != null) {
                deadPolicy.onAdvisedTry(stream.url, advisedState)
                Log.i(
                    TAG_ROUTE,
                    "${advisedPrefix(advisedState)}_TRY channel=${channel.id}" + " rank=${stream.rank} url=${stream.url}" + " source=${stream.source} all_advised=$allAdvised" + " all_dead=$allDead" + " cap=${deadPolicy.config.maxTriesPerSwitch}"
                )
            }
            var attempts = 0
            val warmAgeMs = preconnect.consume(stream)
            while (attempts < FirstFrameFailoverPolicy.attemptsPerSource()) {
                if (generation != playGeneration) return false
                attempts += 1
                Log.i(
                    TAG_ROUTE,
                    "PLAY category=iptv channel=${channel.name} rank=${stream.rank} " + "url=${stream.url} source=${stream.source} latency_ms=${stream.latencyMs} " + "preconnected=${warmAgeMs != null} warm_age_ms=${warmAgeMs ?: -1}"
                )
                when (val result = playOnce(generation, stream)) {
                    PlayResult.FirstFrame -> {
                        return handlePainted(generation = generation, channel = channel, stream = stream, advisedState = advisedState, index = index, warmAgeMs = warmAgeMs)
                    }
                    is PlayResult.Failed -> {
                        failedUrls.add(stream.url)
                        markLocalDead(channel, stream)
                        val state = breaker.onFailure()
                        Log.w(
                            TAG_ROUTE,
                            "PLAY_FAIL category=iptv url=${stream.sourceTag} rank=${stream.rank} " + "state=${state.name} failures=${breaker.consecutiveFailures} " + "attempts=$attempts err=${result.reason}"
                        )
                        if (FirstFrameFailoverPolicy.shouldSwitchSource(FirstFrameOutcome.ERROR, attempts)) {
                            val next = ordered.getOrNull(index + 1)
                            if (next != null) {
                                Log.i(
                                    TAG_ROUTE,
                                    "SWITCH_SOURCE reason=first_frame_error channel=${channel.id} " + "from=${stream.sourceTag} from_url=${stream.url} " + "to=${next.sourceTag} " + "from_rank=${stream.rank} to_rank=${next.rank} " + "attempts=$attempts breaker=${state.name}"
                                )
                                _state.update {
                                    it.copy(switchNote = "已自动换源：${stream.host} → ${next.host}")
                                }
                            }
                            break
                        }
                    }
                    PlayResult.Timeout -> {
                        failedUrls.add(stream.url)
                        markLocalDead(channel, stream)
                        val state = breaker.onFailure()
                        val rapid = BuildConfig.DEBUG && generation == rapidAggressiveGeneration
                        if (rapid) {
                            Log.d(
                                TAG_BOOT,
                                "RAPID_${if (index == 0) "RANK1" else "RANK${index + 1}"}_TIMEOUT" + " channel=${channel.id} rank=${stream.rank}" + " index=${index + 1}" + " timeout_ms=${ColdStartConfig.RAPID_RANK1_TIMEOUT_MS}"
                            )
                        }
                        Log.w(
                            TAG_ROUTE,
                            "PLAY_TIMEOUT category=iptv url=${stream.sourceTag} rank=${stream.rank} " + "state=${state.name} failures=${breaker.consecutiveFailures} attempts=$attempts"
                        )
                        if (FirstFrameFailoverPolicy.shouldSwitchSource(FirstFrameOutcome.TIMEOUT, attempts)) {
                            val next = ordered.getOrNull(index + 1)
                            if (next != null) {
                                if (rapid && index == 0) {
                                    Log.d(
                                        TAG_BOOT,
                                        "RAPID_RANK2_TAKEOVER channel=${channel.id}" + " from_rank=${stream.rank} to_rank=${next.rank}" + " waited_ms=${ColdStartConfig.RAPID_RANK1_TIMEOUT_MS}" + " reason=rank1_timeout"
                                    )
                                }
                                Log.i(
                                    TAG_ROUTE,
                                    "SWITCH_SOURCE reason=first_frame_timeout channel=${channel.id} " + "from=${stream.sourceTag} from_url=${stream.url} " + "to=${next.sourceTag} " + "from_rank=${stream.rank} to_rank=${next.rank} " + "waited_ms=${FirstFrameFailoverPolicy.timeoutMs} breaker=${state.name}"
                                )
                                _state.update {
                                    it.copy(switchNote = "已自动换源：${stream.host} → ${next.host}")
                                }
                            }
                            break
                        }
                    }
                }
            }
            if (advisedState != null) {
                val advisedNow = SystemClock.elapsedRealtime()
                deadPolicy.onAdvisedFailure(stream.url, advisedNow, advisedState)
                Log.i(
                    TAG_ROUTE,
                    "${advisedPrefix(advisedState)}_COOLDOWN channel=${channel.id}" + " rank=${stream.rank} url=${stream.url}" + " cooldown_ms=${deadPolicy.config.cooldownMs}" + " until_ms=${advisedNow + deadPolicy.config.cooldownMs}"
                )
            }
        }
        logDeadStats("failed")
        return false
    }
    private fun handlePainted(generation: Long, channel: IptvChannel, stream: StreamUrl, advisedState: SourceState?, index: Int, warmAgeMs: Long?): Boolean {
        if (!intents.isCurrent(generation)) { logStaleDrop(generation, "stale_first_frame"); return false }
        intents.markPainted(generation)
        val breaker = breakers.get(stream.url)
        breaker.onSuccess()
        if (advisedState != null) {
            deadPolicy.onAdvisedOk(stream.url, advisedState)
            Log.i(
                TAG_ROUTE,
                "${advisedPrefix(advisedState)}_OK channel=${channel.id}" + " rank=${stream.rank} url=${stream.url}" + " source=${stream.source} reason=first_frame",
            )
        }
        val okChannel = channel.id
        val okName = channel.name
        val okUrl = stream.url
        scope.launch(Dispatchers.IO) { rankingStore.markSourceAlive(okChannel, okName, okUrl) }
        logFirstFrame(channel, stream)
        logSwitchFrame(channel, stream, preconnected = warmAgeMs != null)
        if (BuildConfig.DEBUG && generation == rapidAggressiveGeneration && index > 0) {
            Log.d(TAG_BOOT, "RAPID_RANK2_PAINTED channel=${channel.id}" + " rank=${stream.rank} index=${index + 1}")
        }
        player.sessionErrorListener = { message ->
            Log.w(TAG_ROUTE, "PLAYBACK_ERROR category=iptv url=${stream.sourceTag} err=$message")
            launchFailover(generation, "playback_error") { failOverFrom(generation, channel, stream) }
        }
        _state.update {
            val cover = SwitchCoverPolicy.end()
            it.copy(
                phase = IptvPhase.PLAYING,
                status = "直播中",
                switching = cover.switching,
                switchingTo = cover.switchingTo,
                nowPlaying = NowPlaying(
                    channelId = channel.id,
                    channelName = channel.name,
                    url = stream.url,
                    host = stream.host,
                    rank = stream.rank,
                    latencyMs = stream.latencyMs.takeIf { value -> value > 0 } ?: probeCache[stream.url]?.latencyMs ?: 0L,),)
        }
        startWatchdog(generation, channel, stream)
        launchVerify(generation, channel)
        logDeadStats("painted")
        return true
    }
    private sealed class RapidRaceResult {
        data class Painted(val stream: StreamUrl, val index: Int, val warmAgeMs: Long?) : RapidRaceResult()
        data object Failed : RapidRaceResult()
    }
    private sealed class RapidRaceEvent {
        data object PrimaryFrame : RapidRaceEvent()
        data object SecondaryFrame : RapidRaceEvent()
        data class PrimaryError(val message: String) : RapidRaceEvent()
        data class SecondaryError(val message: String) : RapidRaceEvent()
        data object PrimaryTimeout : RapidRaceEvent()
        data object SecondaryTimeout : RapidRaceEvent()
    }
    private suspend fun tryRapidRace(generation: Long, channel: IptvChannel, ordered: List<StreamUrl>): RapidRaceResult? {
        if (!rapidParallelEnabled) return null
        if (ordered.size < 2) return null
        val now = SystemClock.elapsedRealtime()
        val first = ordered[0]
        val second = ordered[1]
        val raceable = listOf(first, second).all { stream -> sourcePolicy.advisedState(stream.url, now) == null && !breakers.get(stream.url).isOpen() &&
                breakers.get(stream.url).state != BreakerState.HALF_OPEN
        }
        if (!raceable) return null
        val warm0 = preconnect.consume(first)
        val warm1 = preconnect.consume(second)
        Log.i(
            TAG_ROUTE,
            "PLAY category=iptv channel=${channel.name} rank=${first.rank} " + "url=${first.url} source=${first.source} latency_ms=${first.latencyMs} " + "preconnected=${warm0 != null} warm_age_ms=${warm0 ?: -1} race=1"
        )
        Log.i(
            TAG_ROUTE,
            "PLAY category=iptv channel=${channel.name} rank=${second.rank} " + "url=${second.url} source=${second.source} latency_ms=${second.latencyMs} " + "preconnected=${warm1 != null} warm_age_ms=${warm1 ?: -1} race=2"
        )
        val events = Channel<RapidRaceEvent>(Channel.UNLIMITED)
        val primaryFrameSeen = AtomicBoolean(false)
        var primaryPainted = false
        var primaryDone = false
        var secondaryDone = false
        var primaryError: String? = null
        var secondaryError: String? = null
        player.startRace(
            primaryUrl = first.url,
            primaryHeaders = first.headers,
            primaryMimeType = player.inferMimeType(first.url, probeCache[first.url]?.contentType),
            primaryOnFirstFrame = { primaryFrameSeen.set(true); events.trySend(RapidRaceEvent.PrimaryFrame) },
            primaryOnError = { events.trySend(RapidRaceEvent.PrimaryError(it)) },
            secondaryUrl = second.url,
            secondaryHeaders = second.headers,
            secondaryMimeType = player.inferMimeType(second.url, probeCache[second.url]?.contentType),
            secondaryOnFirstFrame = { events.trySend(RapidRaceEvent.SecondaryFrame) },
            secondaryOnError = { events.trySend(RapidRaceEvent.SecondaryError(it)) },)
        val primaryTimeoutJob = scope.launch {
            delay(ColdStartConfig.RAPID_RANK1_TIMEOUT_MS)
            if (!primaryFrameSeen.get() && !primaryPainted) {
                if (BuildConfig.DEBUG) {
                    Log.d(TAG_BOOT, "RAPID_RANK1_TIMEOUT channel=${channel.id} rank=1 index=1" + " timeout_ms=${ColdStartConfig.RAPID_RANK1_TIMEOUT_MS}")
                }
                player.stopPrimary()
                events.trySend(RapidRaceEvent.PrimaryTimeout)
            }
        }
        val secondaryTimeoutJob = scope.launch {
            delay(ColdStartConfig.RAPID_RANK1_TIMEOUT_MS + ColdStartConfig.RAPID_RANK2_GRACE_MS)
            events.trySend(RapidRaceEvent.SecondaryTimeout)
        }
        try {
            while (true) {
                when (val event = events.receive()) {
                    RapidRaceEvent.PrimaryFrame -> {
                        primaryPainted = true
                        player.activatePrimary()
                        return RapidRaceResult.Painted(first, 0, warm0)
                    }
                    RapidRaceEvent.SecondaryFrame -> {
                        player.activateSecondary()
                        if (BuildConfig.DEBUG) {
                            Log.d(TAG_BOOT, "RAPID_RANK2_TAKEOVER channel=${channel.id}" + " from_rank=${first.rank} to_rank=${second.rank}" + " reason=parallel_first_frame")
                        }
                        return RapidRaceResult.Painted(second, 1, warm1)
                    }
                    is RapidRaceEvent.PrimaryError -> { primaryError = event.message; primaryDone = true }
                    is RapidRaceEvent.SecondaryError -> { secondaryError = event.message; secondaryDone = true }
                    RapidRaceEvent.PrimaryTimeout -> { primaryDone = true }
                    RapidRaceEvent.SecondaryTimeout -> { secondaryDone = true }
                }
                if (primaryDone && secondaryDone) {
                    player.stopRace()
                    logRaceFailure(first, primaryError)
                    logRaceFailure(second, secondaryError)
                    return RapidRaceResult.Failed
                }
            }
        } catch (error: CancellationException) {
            if (generation == playGeneration) player.stopRace()
            throw error
        } finally { primaryTimeoutJob.cancel(); secondaryTimeoutJob.cancel() }
    }
    private fun logRaceFailure(stream: StreamUrl, message: String?) {
        failedUrls.add(stream.url)
        val state = breakers.get(stream.url).onFailure()
        if (message != null) {
            Log.w(TAG_ROUTE, "PLAY_FAIL category=iptv url=${stream.sourceTag} rank=${stream.rank} " + "state=${state.name} race=true err=$message")
        } else {
            Log.w(TAG_ROUTE, "PLAY_TIMEOUT category=iptv url=${stream.sourceTag} rank=${stream.rank} " + "state=${state.name} race=true")
        }
    }
    private fun advisedPrefix(state: SourceState?): String = when (state) {
        SourceState.DEGRADED -> "DEGRADED"
        SourceState.DEAD -> "DEAD"
        else -> "ADVISED"
    }
    private fun logDeadStats(reason: String) {
        val stats = deadPolicy.stats()
        if (stats.deadTry == 0 && stats.deadOk == 0 && stats.deadSkipCooldown == 0 && stats.deadSkipLimit == 0 && stats.degradedTry == 0 && stats.degradedOk == 0 &&
            stats.degradedSkipCooldown == 0 && stats.degradedSkipLimit == 0 && stats.frozenSkip == 0
        ) { return }
        Log.i(TAG_ROUTE, stats.line(reason))
    }
    private fun seedDeadOverrides(snapshot: RankingSnapshot) {
        val nowElapsed = SystemClock.elapsedRealtime()
        var deadRevived = 0
        var degradedRevived = 0
        snapshot.channels.values.forEach { ranking ->
            ranking.sources.forEach { source ->
                if (!source.ok || source.measuredAt <= 0L) return@forEach
                when (sourcePolicy.stateOf(source.url, nowElapsed)) {
                    SourceState.DEAD -> { deadPolicy.markLocallyAlive(source.url); deadRevived += 1 }
                    SourceState.DEGRADED -> { deadPolicy.markLocallyAlive(source.url); degradedRevived += 1 } else -> Unit
                }
            }
        }
        if (deadRevived > 0) { Log.i(TAG_ROUTE, "DEAD_REVIVE reason=rank_store count=$deadRevived") }
        if (degradedRevived > 0) { Log.i(TAG_ROUTE, "DEGRADED_REVIVE reason=rank_store count=$degradedRevived") }
    }
    private fun reviveProbeWinners(outcomes: Map<String, ProbeOutcome>, reason: String) {
        outcomes.forEach { (url, outcome) ->
            if (!outcome.ok) return@forEach
            val state = sourcePolicy.stateOf(url, SystemClock.elapsedRealtime())
            if (state != SourceState.DEAD && state != SourceState.DEGRADED) return@forEach
            if (!deadPolicy.isLocallyAlive(url)) {
                Log.i(TAG_ROUTE, "${advisedPrefix(state)}_REVIVE reason=$reason url=$url")
            }
            deadPolicy.markLocallyAlive(url)
        }
    }
    private suspend fun playOnce(generation: Long, stream: StreamUrl): PlayResult = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { continuation ->
                if (generation != playGeneration) { continuation.resume(PlayResult.Failed("stale")); return@suspendCancellableCoroutine }
                val timeoutMs = if (generation == rapidAggressiveGeneration) {
                    ColdStartConfig.RAPID_RANK1_TIMEOUT_MS
                } else { CoreConstants.PLAYBACK_FIRST_FRAME_TIMEOUT_MS }
                val done = AtomicBoolean(false)
                val timeoutJob = scope.launch {
                    delay(timeoutMs)
                    if (done.compareAndSet(false, true)) {
                        if (generation == playGeneration) player.stop()
                        continuation.resume(PlayResult.Timeout)
                    }
                }
                continuation.invokeOnCancellation { timeoutJob.cancel(); if (generation == playGeneration) player.stop() }
                try {
                    val mime = player.inferMimeType(stream.url, probeCache[stream.url]?.contentType)
                    player.play(
                        url = stream.url,
                        headers = stream.headers,
                        mimeType = mime,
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
        }
    private fun startWatchdog(generation: Long, channel: IptvChannel, stream: StreamUrl) {
        watchdogJob?.cancel()
        watchdogJob = scope.launch(Dispatchers.Default) {
            var lastPosition = -1L
            var frozenMs = 0L
            val buffering = BufferingStallDetector()
            while (isActive && generation == playGeneration) {
                delay(WATCHDOG_SAMPLE_MS)
                val state = withContext(Dispatchers.Main) { player.playbackState() }
                val isBuffering = state == Player.STATE_BUFFERING
                if (buffering.onSample(isBuffering, WATCHDOG_SAMPLE_MS)) {
                    val stalledMs = buffering.bufferingMs
                    Log.w(TAG_ROUTE, "STALL category=iptv url=${stream.sourceTag} kind=buffering stalled_ms=$stalledMs")
                    handleStall(generation, channel, stream, stalledMs, "buffering")
                    return@launch
                }
                if (isBuffering) { frozenMs = 0L; continue }
                val playing = withContext(Dispatchers.Main) { player.isPlaying() }
                if (!playing) { frozenMs = 0L; continue }
                val position = withContext(Dispatchers.Main) { player.positionMs() }
                if (position == lastPosition) {
                    frozenMs += WATCHDOG_SAMPLE_MS
                } else { frozenMs = 0L; lastPosition = position }
                if (frozenMs >= CoreConstants.FREEZE_TIMEOUT_MS) {
                    Log.w(TAG_ROUTE, "STALL category=iptv url=${stream.sourceTag} kind=frozen stalled_ms=$frozenMs")
                    handleStall(generation, channel, stream, frozenMs, "frozen")
                    return@launch
                }
            }
        }
    }
    private fun handleStall(generation: Long, channel: IptvChannel, stream: StreamUrl, stalledMs: Long, kind: String) {
        if (!intents.isCurrent(generation)) { logStaleDrop(generation, "stall_$kind"); return }
        failedUrls.add(stream.url)
        breakers.get(stream.url).onFailure()
        if (!stallBudget.tryConsume()) {
            Log.w(
                TAG_ROUTE,
                "SWITCH_SOURCE reason=stall_giveup channel=${channel.id} from=${stream.sourceTag} " + "switches=${stallBudget.used} max=${stallBudget.max} kind=$kind stalled_ms=$stalledMs"
            )
            launchFailover(generation, "stall_giveup") { stopForStall(generation, channel) }
            return
        }
        val attempt = stallBudget.used
        val nextSource = nextAutoSource(channel, stream, requireClosedBreaker = true)
        if (nextSource != null) {
            Log.i(
                TAG_ROUTE,
                "SWITCH_SOURCE reason=stall channel=${channel.id} from=${stream.sourceTag} " + "to=${nextSource.sourceTag} attempt=$attempt max=${stallBudget.max} " + "kind=$kind stalled_ms=$stalledMs"
            )
            launchFailover(generation, "stall_source") {
                _state.update { it.copy(switchNote = "已自动换源：${stream.host} → ${nextSource.host}") }
                playChannel(channel, nextSource, nextSource.latencyMs)
            }
            return
        }
        failedChannels.add(channel.id)
        val nextChannel = nextChannelAfter(channel)
        val fallback = nextChannel?.let { candidate -> sourcePolicy.autoCandidates(candidate.urls, SystemClock.elapsedRealtime()).firstOrNull()
        }
        if (nextChannel != null && fallback != null) {
            Log.i(
                TAG_ROUTE,
                "SWITCH_SOURCE reason=stall channel=${channel.id} from=${stream.sourceTag} " + "to=${nextChannel.id}/${fallback.sourceTag} attempt=$attempt " + "max=${stallBudget.max} kind=$kind stalled_ms=$stalledMs"
            )
            launchFailover(generation, "stall_channel") {
                _state.update { it.copy(switchNote = "已自动换源：${channel.name} → ${nextChannel.name}") }
                playChannel(nextChannel, fallback, fallback.latencyMs)
            }
        } else {
            Log.w(
                TAG_ROUTE,
                "SWITCH_SOURCE reason=stall_giveup channel=${channel.id} from=${stream.sourceTag} " + "switches=$attempt max=${stallBudget.max} reason=no_candidate",
            )
            launchFailover(generation, "stall_giveup") { stopForStall(generation, channel) }
        }
    }
    private fun stopForStall(generation: Long, channel: IptvChannel) {
        if (!intents.isCurrent(generation)) { logStaleDrop(generation, "stall_stop"); return }
        val start = intents.supersede("stall_stop")
        watchdogJob?.cancel()
        playbackJob?.cancel()
        verifyJob?.cancel()
        player.sessionErrorListener = null
        player.stop()
        val message = "连续换源 ${stallBudget.used} 次仍卡顿，已停止播放"
        Log.w(TAG_ROUTE, "STALL_STOP category=iptv channel=${channel.id} switches=${stallBudget.used} " + "max=${stallBudget.max}")
        Log.i(
            TAG_BOOT,
            "SWITCH_SUPERSEDE channel=stall_stop from=${start.previous?.channelId ?: "none"}" + " generation=${start.intent.generation}" + " cancelled_intents=${if (start.previous != null) 1 else 0}" + " total_superseded=${start.supersededCount} reason=stall_stop"
        )
        _state.update { it.copy(phase = IptvPhase.FAILED, status = message, switchNote = message) }
    }
    private fun nextAutoSource(channel: IptvChannel, current: StreamUrl?, requireClosedBreaker: Boolean = false): StreamUrl? {
        val ordered = sourcePolicy.autoCandidates(channel.urls, SystemClock.elapsedRealtime())
        return SourceFailover.next(ordered, current?.url) { stream -> !requireClosedBreaker || !breakers.get(stream.url).isOpen()
        }
    }
    private fun failOverFrom(generation: Long, channel: IptvChannel, stream: StreamUrl) {
        if (!intents.isCurrent(generation)) { logStaleDrop(generation, "playback_error"); return }
        failedUrls.add(stream.url)
        val index = channel.urls.indexOfFirst { it.url == stream.url }
        val next = nextAutoSource(channel, stream) ?: if (index >= 0) channel.urls.getOrNull(index + 1) else null
        if (next != null) {
            playChannel(channel, next, next.latencyMs)
        } else { failedChannels.add(channel.id); playNextChannel(channel, generation) }
    }
    private fun markLocalDead(channel: IptvChannel, stream: StreamUrl) {
        val id = channel.id
        val name = channel.name
        val url = stream.url
        if (id.isBlank() || url.isBlank()) return
        scope.launch(Dispatchers.IO) {
            runCatching { rankingStore.markSourceDead(id, name, url) }
        }
    }
    private fun logFirstFrame(channel: IptvChannel, stream: StreamUrl) {
        if (firstFrameLogged.compareAndSet(false, true)) {
            val elapsed = SystemClock.elapsedRealtime() - bootStartMs
            Log.i(TAG_BOOT, "FIRST_FRAME category=iptv elapsed_ms=$elapsed channel=${channel.name} url_rank=${stream.rank}")
            ColdStartTrace.markFirstFrame(elapsed, "channel=${channel.name} url_rank=${stream.rank}")
        }
    }
    private fun logSwitchFrame(channel: IptvChannel, stream: StreamUrl, preconnected: Boolean) {
        val startedAt = switchStartAt.get()
        if (startedAt == 0L) return
        if (channel.id != switchTargetId) {
            if (switchStartAt.compareAndSet(startedAt, 0L)) {
                Log.i(
                    TAG_BOOT,
                    "SWITCH_FRAME_DROP channel=${channel.id} target=$switchTargetId" + " elapsed_ms=${SystemClock.elapsedRealtime() - startedAt}" + " reason=not_switch_target"
                )
            }
            return
        }
        switchStartAt.set(0L)
        val elapsed = SystemClock.elapsedRealtime() - startedAt
        Log.i(TAG_BOOT, "SWITCH_FRAME channel=${channel.id} elapsed_ms=$elapsed source=${stream.rank} " + "preconnected=$preconnected")
    }
    private fun launchFailover(generation: Long, reason: String, block: () -> Unit) {
        if (!intents.isCurrent(generation)) { logStaleDrop(generation, reason); return }
        failoverJob?.cancel()
        failoverJob = scope.launch(Dispatchers.Main) {
            if (!intents.isCurrent(generation)) { logStaleDrop(generation, reason); return@launch }
            block()
        }
    }
    private fun logStaleDrop(generation: Long, reason: String) {
        val drops = intents.dropStale()
        Log.i(TAG_BOOT, "SWITCH_SUPERSEDE_DROP generation=$generation current=${playGeneration}" + " stale_drops=$drops reason=$reason")
    }
    private suspend fun persistSourceAnnotations(channels: List<IptvChannel>, meta: Map<String, SourceMeta>) {
        val mapping = SourceMapping.channelSources(channels, sourcePolicy)
        if (mapping.isEmpty()) {
            val changed = withContext(Dispatchers.IO) { rankingStore.annotateSources(meta, emptyMap()) }
            Log.i(SourceContract.TAG, "SRC_SOURCE_MAP preserved=true channels=0 rows=0 changed=$changed" + " reason=no_url_match policy=${sourcePolicy.version}")
            return
        }
        val changed = withContext(Dispatchers.IO) { rankingStore.annotateSources(meta, mapping) }
        Log.i(
            SourceContract.TAG,
            "SRC_SOURCE_MAP channels=${mapping.size}" + " rows=${mapping.values.sumOf { it.size }} changed=$changed" + " policy=${sourcePolicy.version}",)
    }
    private fun logRankTop(channelList: List<IptvChannel>, limit: Int) {
        channelList.take(limit).forEach { channel -> Log.i(TAG_ROUTE, RankingEngine.rankLine(channel))
        }
    }
    private fun launchFastProbe() {
        val bootGeneration = playGeneration
        fastProbeJob?.cancel()
        fastProbeJob = scope.launch(Dispatchers.IO) {
            val hot = HotChannels.hotOnly(channels)
            if (hot.isEmpty()) {
                Log.w(TAG_ROUTE, "FAST_PROBE_SKIP reason=no_hot_channel")
                val first = channels.firstOrNull { it.urls.isNotEmpty() } ?: return@launch
                val stream = sourcePolicy.autoCandidates(first.urls, SystemClock.elapsedRealtime()).firstOrNull() ?: return@launch
                if (!intents.isCurrent(bootGeneration)) { logStaleDrop(bootGeneration, "fast_probe_direct"); return@launch }
                if (playbackStarted.compareAndSet(false, true)) {
                    scope.launch(Dispatchers.Main) {
                        if (!intents.isCurrent(bootGeneration)) { logStaleDrop(bootGeneration, "fast_probe_direct_main"); return@launch }
                        playChannel(first, stream, stream.latencyMs)
                    }
                }
                return@launch
            }
            val batches = hot.chunked(CoreConstants.BOOT_PROBE_FAST_WINDOW_CHANNELS)
            Log.i(TAG_ROUTE, "FAST_PROBE start hot=${hot.size} batches=${batches.size} " + "window=${CoreConstants.BOOT_PROBE_FAST_WINDOW_CHANNELS}")
            for (batch in batches) {
                if (playbackStarted.get()) return@launch
                if (!intents.isCurrent(bootGeneration)) { logStaleDrop(bootGeneration, "fast_probe"); return@launch }
                val autoNow = SystemClock.elapsedRealtime()
                val targets = batch.flatMap { channel ->
                    sourcePolicy.autoCandidates(channel.urls, autoNow).take(2).map { stream ->
                        RaceTarget("${channel.id}|${stream.url}", ProbeTarget(channel, stream))
                    }
                }
                if (targets.isEmpty()) continue
                val byId = targets.associateBy { it.id }
                race.race(
                    targets = targets,
                    concurrency = CoreConstants.STREAM_PROBE_CONCURRENCY,
                    targetTimeoutMillis = CoreConstants.STREAM_PROBE_TARGET_TIMEOUT_MS,
                    totalTimeoutMillis = CoreConstants.STREAM_PROBE_TOTAL_TIMEOUT_MS,
                    probe = { target -> probeUrl(target.stream).ok },
                    onFirstSuccess = { result -> val payload = byId[result.id]?.payload ?: return@race
                        val state = sourcePolicy.stateOf(payload.stream.url, SystemClock.elapsedRealtime())
                        if (state == SourceState.DEAD || state == SourceState.DEGRADED) {
                            deadPolicy.markLocallyAlive(payload.stream.url)
                            rankingStore.markSourceAlive(channelId = payload.channel.id, channelName = payload.channel.name, url = payload.stream.url)
                            Log.i(TAG_ROUTE, "${advisedPrefix(state)}_REVIVE" + " reason=fast_probe url=${payload.stream.url}")
                        }
                        if (!intents.isCurrent(bootGeneration)) { logStaleDrop(bootGeneration, "fast_probe_result"); return@race }
                        if (playbackStarted.compareAndSet(false, true)) {
                            scope.launch(Dispatchers.Main) {
                                if (!intents.isCurrent(bootGeneration)) { logStaleDrop(bootGeneration, "fast_probe_result_main"); return@launch }
                                playChannel(payload.channel, payload.stream, result.latencyMs)
                            }
                        }
                    },)
            }
        }
    }
    private fun launchRankScan(trigger: String) {
        if (!rankScanRunning.compareAndSet(false, true)) { Log.i(TAG_ROUTE, "RANK_SCAN_SKIP trigger=$trigger reason=already_running"); return }
        val scanGeneration = playGeneration
        rankScanJob = scope.launch(Dispatchers.IO) {
            try {
                val planNow = clock.nowMs()
                val plan = RankScanPlanner.plan(channels, rankingStore.load(), planNow)
                Log.i(
                    TAG_ROUTE,
                    "RANK_SCAN_PLAN trigger=$trigger hot=${plan.hotChannels} " + "cold=${plan.coldChannels} targets=${plan.targets.size} " + "skipped_fresh=${plan.skippedFresh} ttl_ms=${CoreConstants.RANK_PROBE_TTL_MS}"
                )
                if (plan.isEmpty) {
                    rankingStore.markScanned(planNow)
                    _state.update { it.copy(rankStatus = "源排序：热门台均为最新", rankingUpdatedAt = planNow) }
                    Log.i(TAG_ROUTE, "RANK_SCAN_SKIP trigger=$trigger reason=ttl_fresh hot=${plan.hotChannels} " + "skipped_fresh=${plan.skippedFresh} cold=${plan.coldChannels}")
                    return@launch
                }
                val tasks = plan.targets
                var waitedMs = 0L
                while (
                    playbackStarted.get() && !withContext(Dispatchers.Main) { player.isPlaying() } && waitedMs < CoreConstants.FIRST_FRAME_BUDGET_MS
                ) { delay(200L); waitedMs += 200L }
                val playingStart = withContext(Dispatchers.Main) { player.isPlaying() }
                val scanStartedAt = SystemClock.elapsedRealtime()
                val parkedAtStart = inputGate.parkedMs()
                val parkedPermitAtStart = inputGate.parkedPermitMs()
                val parkedIdleAtStart = inputGate.parkedIdleMs()
                Log.i(
                    TAG_ROUTE,
                    "RANK_SCAN start trigger=$trigger channels=${plan.channelCount} " + "urls=${tasks.size} hot=${plan.hotChannels} cold_skipped=${plan.coldChannels} " + "fresh_skipped=${plan.skippedFresh} playing=$playingStart waited_ms=$waitedMs"
                )
                _state.update {
                    it.copy(scanned = 0, scanTotal = tasks.size, rankStatus = "源排序：测速中 0/${tasks.size}")
                }
                val outcomes = ConcurrentHashMap<String, ProbeOutcome>()
                val aliveCount = AtomicInteger(0)
                val done = AtomicInteger(0)
                coroutineScope {
                    tasks.map { (_, stream) ->
                        async {
                            inputGate.withProbeSlot(CoreConstants.RANK_SCAN_CONCURRENCY) {
                                val outcome = probeUrl(stream, fresh = true)
                                if (outcomes.putIfAbsent(stream.url, outcome) == null && outcome.ok) { aliveCount.incrementAndGet() }
                                val finished = done.incrementAndGet()
                                if (finished % 20 == 0 || finished == tasks.size) {
                                    _state.update {
                                        it.copy(scanned = finished, rankStatus = "源排序：测速中 $finished/${tasks.size}")
                                    }
                                }
                            }
                        }
                    }.awaitAll()
                }
                reviveProbeWinners(outcomes, "rank_scan")
                val now = clock.nowMs()
                val previous = rankingStore.load()
                val sourceMeta = sourcePolicy.metaByUrl()
                val rankings = plan.targets.map { it.first.id }.distinct().mapNotNull { channelId ->
                    val channel = channels.firstOrNull { it.id == channelId } ?: return@mapNotNull null
                    RankingEngine.rankMeasured(channel, previous.channels[channelId], outcomes, now, sourceMeta)
                }
                val measuredById = rankings.associateBy { it.channelId }
                rankingStore.merge(rankings, fullScan = true)
                val rankedChannels = channels.map { channel ->
                    measuredById[channel.id]?.let { RankingEngine.applyChannel(channel, it) } ?: channel
                }
                val listDiff = ChannelListDiffer.diff(channels, rankedChannels)
                val mergedChannels = listDiff.channels
                channels = mergedChannels
                Log.i(
                    TAG_ROUTE,
                    "RANK_DIFF trigger=$trigger changed=${listDiff.changedIds.size} " + "removed=${listDiff.removedIds.size} reused=${listDiff.reused} " + "total=${mergedChannels.size}"
                )
                val measuredIds = measuredById.keys.toSet()
                val playableIds = _state.value.playableIds.filterNot { it in measuredIds }.toMutableSet()
                val deadIds = _state.value.deadIds.filterNot { it in measuredIds }.toMutableSet()
                rankings.forEach { ranking ->
                    if (ranking.sources.any { it.ok }) {
                        playableIds += ranking.channelId
                    } else { deadIds += ranking.channelId }
                }
                _state.update {
                    it.copy(
                        channels = mergedChannels,
                        playableIds = playableIds,
                        deadIds = deadIds,
                        scanned = tasks.size,
                        scanTotal = tasks.size,
                        rankStatus = "源排序：热门台 ${rankings.size} 台已更新",
                        rankingUpdatedAt = now,
                        status = when {
                            it.nowPlaying != null -> "直播中"
                            playableIds.isNotEmpty() -> "选择频道开始播放"
                            else -> "本机网络播不了 IPTV"
                        },)
                }
                val total = outcomes.size
                val alive = aliveCount.get()
                val rate = if (total > 0) alive.toDouble() / total else 0.0
                Log.i(TAG_ROUTE, "IPTV_PREFILTER total=$total playable=$alive " + "pass_rate=${String.format(Locale.US, "%.3f", rate)}")
                logRankTop(rankedChannels, CoreConstants.RANK_LOG_TOP_CHANNELS)
                if (!playbackStarted.get() && intents.isCurrent(scanGeneration)) {
                    rankedChannels.firstOrNull { channel -> HotChannels.isHot(channel) && channel.urls.any { stream -> outcomes[stream.url]?.ok == true }
                    }?.let { channel ->
                        val stream = channel.urls.firstOrNull { outcomes[it.url]?.ok == true }
                        if (stream != null && playbackStarted.compareAndSet(false, true)) {
                            scope.launch(Dispatchers.Main) {
                                if (!intents.isCurrent(scanGeneration)) { logStaleDrop(scanGeneration, "rank_scan_start"); return@launch }
                                playChannel(channel, stream, stream.latencyMs)
                            }
                        }
                    }
                }
                val playingEnd = withContext(Dispatchers.Main) { player.isPlaying() }
                val position = withContext(Dispatchers.Main) { player.positionMs() }
                val scanElapsed = SystemClock.elapsedRealtime() - scanStartedAt
                Log.i(
                    TAG_ROUTE,
                    "RANK_SCAN_DONE trigger=$trigger channels=${rankings.size} urls=$total " + "playable=$alive playing=$playingEnd position_ms=$position " + "elapsed_ms=$scanElapsed waited_ms=$waitedMs " + "input_parked_ms=${inputGate.parkedMs() - parkedAtStart} " + "input_park_permit_ms=${inputGate.parkedPermitMs() - parkedPermitAtStart} " + "input_park_idle_ms=${inputGate.parkedIdleMs() - parkedIdleAtStart}"
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w(TAG_ROUTE, "RANK_SCAN_FAIL trigger=$trigger err=${error.message}", error)
            } finally { rankScanRunning.set(false) }
        }
    }
    private fun launchVerify(generation: Long, channel: IptvChannel) {
        if (!intents.isCurrent(generation)) { logStaleDrop(generation, "verify"); return }
        verifyJob?.cancel()
        if (stallTestInjected) {
            Log.i(TAG_ROUTE, "VERIFY_SKIP category=iptv channel=${channel.id} reason=stall_test")
            return
        }
        if (!HotChannels.isHot(channel)) {
            Log.i(TAG_ROUTE, "VERIFY_SKIP category=iptv channel=${channel.id} reason=cold_channel")
            return
        }
        val now = clock.nowMs()
        val previous = rankingStore.channel(channel.id)
        val targets = channel.urls.take(CoreConstants.RANK_TARGET_CANDIDATES).filter { stream ->
            val measuredAt = previous?.sources?.firstOrNull { it.url == stream.url }?.measuredAt ?: 0L
            RankingPolicy.needsProbe(measuredAt, now)
        }
        if (targets.isEmpty()) {
            Log.i(TAG_ROUTE, "VERIFY_SKIP category=iptv channel=${channel.id} reason=ttl_fresh")
            return
        }
        verifyJob = scope.launch(Dispatchers.IO) {
            val parkedAtStart = inputGate.parkedMs()
            val parkedPermitAtStart = inputGate.parkedPermitMs()
            val parkedIdleAtStart = inputGate.parkedIdleMs()
            val outcomes = ConcurrentHashMap<String, ProbeOutcome>()
            coroutineScope {
                targets.map { stream ->
                    async {
                        inputGate.withProbeSlot(CoreConstants.RANK_TARGET_CANDIDATES) { outcomes[stream.url] = probeUrl(stream, fresh = true) }
                    }
                }.awaitAll()
            }
            if (!intents.isCurrent(generation)) { logStaleDrop(generation, "verify_result"); return@launch }
            reviveProbeWinners(outcomes, "verify")
            val measuredAt = clock.nowMs()
            val ranking = RankingEngine.rankMeasured(channel, rankingStore.channel(channel.id), outcomes, measuredAt, sourcePolicy.metaByUrl())
            rankingStore.merge(listOf(ranking), fullScan = false)
            if (!intents.isCurrent(generation)) { logStaleDrop(generation, "verify_publish"); return@launch }
            val updated = RankingEngine.applyChannel(channel, ranking)
            if (updated.urls.firstOrNull()?.url != channel.urls.firstOrNull()?.url) {
                Log.i(TAG_ROUTE, "RERANK category=iptv channel=${channel.name} " + "rank1=${updated.urls.firstOrNull()?.url}")
            }
            _state.update { current ->
                val nextChannels = current.channels.map { if (it.id == channel.id) updated else it }
                val diff = ChannelListDiffer.diff(current.channels, nextChannels)
                current.copy(channels = diff.channels, rankStatus = "源排序：已校验 ${channel.name}")
            }
            val detail = ranking.sources.take(3).mapIndexed { index, source ->
                "rank${index + 1}=${source.url} latency${index + 1}=${source.latencyMs}ms"
            }.joinToString(" ")
            Log.i(
                TAG_ROUTE,
                "VERIFY category=iptv channel=${channel.name} measured=${targets.size} $detail " + "input_parked_ms=${inputGate.parkedMs() - parkedAtStart} " + "input_park_permit_ms=${inputGate.parkedPermitMs() - parkedPermitAtStart} " + "input_park_idle_ms=${inputGate.parkedIdleMs() - parkedIdleAtStart}"
            )
        }
    }
    private fun startRefreshLoop() {
        refreshLoopJob?.cancel()
        refreshLoopJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                delay(CoreConstants.RANK_CHECK_INTERVAL_MS)
                val last = rankingStore.lastScanAt()
                val now = clock.nowMs()
                if (RankingPolicy.needsRefresh(last, now)) {
                    Log.i(TAG_ROUTE, "RANK_REFRESH trigger=24h_timer last_scan_at=$last now=$now")
                    launchRankScan("24h_timer")
                }
            }
        }
    }
    private suspend fun probeUrl(stream: StreamUrl, fresh: Boolean = false): ProbeOutcome {
        if (!fresh) probeCache[stream.url]?.let { return it }
        val outcome = withContext(Dispatchers.IO) { probe.probe(stream) }
        probeCache[stream.url] = outcome
        if (outcome.ok) {
            Log.i(TAG_ROUTE, "PROBE_OK category=iptv url=${stream.sourceTag} code=${outcome.code} " + "latency_ms=${outcome.latencyMs} type=${outcome.contentType}")
        }
        return outcome
    }
    private fun loadEpg(url: String?) {
        epgIndexUrl = url
        scope.launch(Dispatchers.IO) {
            val result = epgLoader.load(url)
            result.getOrNull()?.let { epgIndexStore.save(it); epgIndexCache = it }
            val index = result.getOrNull() ?: epgIndexStore.load()
            if (index != null) epgIndexCache = index
            val dates = index?.dates.orEmpty()
            val today = index?.let { parsed ->
                parsed.datesInZone().firstOrNull { it in parsed.dates } ?: parsed.dates.firstOrNull().orEmpty()
            }.orEmpty()
            val timezone = index?.timezone?.takeIf { it.isNotBlank() } ?: "Asia/Shanghai"
            val status = when {
                result.isSuccess -> "EPG 已加载"
                index != null -> "EPG 已加载"
                else -> "EPG 不可用（不影响播放）"
            }
            _state.update {
                it.copy(
                    epgStatus = status,
                    epgDates = dates,
                    epgTimezone = timezone,
                    epgDate = today,
                    epgLoading = index != null && today.isNotBlank(),
                    epgProgramsByChannel = if (index != null && today.isNotBlank()) {
                        emptyMap()
                    } else { it.epgProgramsByChannel },
                    epgTodayProgramsByChannel = if (index != null && today.isNotBlank()) {
                        emptyMap()
                    } else { it.epgTodayProgramsByChannel },)
            }
            if (index != null && today.isNotBlank()) { loadEpgPrograms(index, today, isToday = true) }
        }
    }
    private fun loadEpgPrograms(index: EpgIndexParser.Index, date: String, isToday: Boolean = false) {
        val generation = epgLoadGeneration.incrementAndGet()
        val timezone = index.timezone.takeIf { it.isNotBlank() } ?: "Asia/Shanghai"
        _state.update {
            it.copy(
                epgDate = date,
                epgTimezone = timezone,
                epgLoading = true,
                epgProgramsByChannel = if (isToday) {
                    it.epgTodayProgramsByChannel
                } else { emptyMap() },)
        }
        scope.launch(Dispatchers.IO) {
            val channelToEpg = EpgChannelMatcher.channelToEpg(
                epgChannels = index.channels,
                channelIds = channels.map { it.id },
                channelNames = channels.associate { it.id to it.name },)
            val epgIds = channelToEpg.values.distinct()
            val schedules = runCatching {
                epgPrograms.loadDay(indexUrl = epgIndexUrl ?: epgIndexStoreUrl(), epgIds = epgIds, date = date, timezone = timezone)
            }.getOrNull().orEmpty()
            val byChannel = LinkedHashMap<String, List<Triple<Long, Long, String>>>()
            channelToEpg.forEach { (channelId, epgId) -> val programs = schedules[epgId]?.programs.orEmpty()
                if (programs.isNotEmpty()) {
                    byChannel[channelId] = programs.map { Triple(it.startMs, it.endMs, it.title) }
                }
            }
            Log.i(TAG_BOOT, "EPG_PROGRAMS_LOAD date=$date channels=${channelToEpg.size} epg_ids=${epgIds.size}" + " cached=${schedules.size} with_programs=${byChannel.size}")
            if (generation != epgLoadGeneration.get()) return@launch
            _state.update {
                it.copy(
                    epgProgramsByChannel = byChannel,
                    epgTodayProgramsByChannel = if (isToday) {
                        byChannel
                    } else { it.epgTodayProgramsByChannel },
                    epgLoading = false,)
            }
        }
    }
    private fun epgIndexStoreUrl(): String? = runCatching {
            (app as? FanqieApp)?.assets?.open("subscription.json")?.bufferedReader()?.use {
                org.json.JSONObject(it.readText()).optJSONObject("categories")?.optJSONObject("iptv")?.optString("epg")
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: SourceContract.DEFAULT_IPTV.epgUrl
    private fun initDatabase() {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val database = (app as FanqieApp).database
                database.sourceDao().upsert(
                    SourceEntity(
                        id = "iptv-prefilter",
                        name = "内置 IPTV 预筛子集",
                        kind = "live_tv",
                        category = "iptv",
                        baseUrl = "asset://iptv/cn_prefiltered.m3u",
                        priority = 100,),)
                database.sourceDao().all()
                Log.i(TAG_BOOT, "DB_READY tables=5")
            }.onFailure { Log.w(TAG_BOOT, "DB_FAIL err=${it.message}", it) }
        }
    }
    fun release() {
        intents.supersede("release")
        playbackJob?.cancel()
        watchdogJob?.cancel()
        rankScanJob?.cancel()
        refreshLoopJob?.cancel()
        verifyJob?.cancel()
        failoverJob?.cancel()
        fastProbeJob?.cancel()
        preconnect.cancel()
        player.release()
    }
    companion object {
        const val TAG_BOOT = "FanqieBoot"
        const val TAG_ROUTE = "FanqieRoute"
        const val POISON_URL = "http://127.0.0.1:9/fanqie-dead.m3u8"
        private const val WATCHDOG_SAMPLE_MS = 500L
        private const val VOD_CONNECT_TIMEOUT_MS = 15_000
        private const val VOD_READ_TIMEOUT_MS = 15_000
    }
}
