package com.fanqie.media.ui.phone
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.fanqie.media.BuildConfig
import com.fanqie.media.consent.ConsentStore
import com.fanqie.media.consent.CrowdReportGate
import com.fanqie.media.consent.consentDate
import com.fanqie.media.core.*
import com.fanqie.media.crowd.*
import com.fanqie.media.iptv.*
import com.fanqie.media.music.MusicCoordinator
import com.fanqie.media.manga.*
import com.fanqie.media.ui.phone.MangaActions
import com.fanqie.media.ui.theme.FanqieTheme
import com.fanqie.media.ui.tv.*
import com.fanqie.media.update.AppUpdateManager
import com.fanqie.media.vod.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
class MainActivity : ComponentActivity() {
    private lateinit var coordinator: IptvBootCoordinator
    private lateinit var vodCoordinator: VodPoolCoordinator
    private lateinit var catalogCoordinator: VodCatalogCoordinator
    private lateinit var playCoordinator: VodPlayCoordinator
    private lateinit var detailCoordinator: VodDetailCoordinator
    private lateinit var profileCoordinator: VodProfileCoordinator
    private lateinit var musicCoordinator: com.fanqie.media.music.MusicCoordinator
    private lateinit var mangaCoordinator: MangaCoordinator
    private lateinit var updateManager: AppUpdateManager
    private lateinit var consentStore: ConsentStore
    private lateinit var crowdReporter: CrowdReporter
    private val modulePrefs by lazy { ModulePrefs(this) }
    private val moduleEnabled by lazy { MutableStateFlow(modulePrefs.enabled()) }
    private val moduleEntry by lazy { MutableStateFlow(modulePrefs.entry()) }
    private val inPipMode = MutableStateFlow(false)
    private var liveFullscreenActive = false
    private var poisonFirstUrl = false
    private var forceRankRefresh = false
    private var stallTestUrls: List<String> = emptyList()
    private val started = AtomicBoolean(false)
    private var lazyVod = false
    private val vodStartOnce = AtomicBoolean(false)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (detectRedirectToTv(this)) {
            Log.i(TAG_CONSENT, "TVREDIRECT_FROM_MAIN")
            startActivity(Intent(this, TvMainActivity::class.java))
            finish()
            return
        }
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        addOnPictureInPictureModeChangedListener { info ->
            inPipMode.value = info.isInPictureInPictureMode
        }
        coordinator = IptvBootCoordinator(this, lifecycleScope)
        vodCoordinator = VodPoolCoordinator(this, lifecycleScope)
        catalogCoordinator = VodCatalogCoordinator(this, lifecycleScope) { sourceId -> vodCoordinator.breakerState(sourceId)
        }
        val app = application as com.fanqie.media.FanqieApp
        consentStore = app.consentStore
        crowdReporter = CrowdClient.create(this, consentStore, lifecycleScope)
        val database = app.database
        val prefs = VodSourcePrefs(this)
        playCoordinator = VodPlayCoordinator(
            context = this,
            scope = lifecycleScope,
            prefs = prefs,
            poolState = { vodCoordinator.state.value },
            breakerState = { sourceId -> vodCoordinator.breakerState(sourceId) },
            sink = coordinator,
            historyDao = database.historyDao(),
            metaStore = VodMetaStore(database.mediaMetaDao()),
            poisonRank1 = intent.getBooleanExtra("vod_poison_rank1", false) || intent.getStringExtra("vod_poison_rank1") == "true",
            crowdSink = crowdReporter,)
        detailCoordinator = VodDetailCoordinator(
            context = this,
            scope = lifecycleScope,
            prefs = prefs,
            poolState = { vodCoordinator.state.value },
            breakerState = { sourceId -> vodCoordinator.breakerState(sourceId) },
            historyDao = database.historyDao(),
            favoriteDao = database.favoriteDao(),
            mediaMetaDao = database.mediaMetaDao(),
            onPlay = { summary, episode, sourceId, explicitSource -> ensureVodStarted("detail_play")
                playCoordinator.play(summary = summary, episodeIndex = episode, sourceId = sourceId, explicitSource = explicitSource)
            },)
        profileCoordinator = VodProfileCoordinator(
            context = this,
            scope = lifecycleScope,
            historyDao = database.historyDao(),
            favoriteDao = database.favoriteDao(),
            mediaMetaDao = database.mediaMetaDao(),
            onPlay = { summary, episode -> ensureVodStarted("profile_play")
                playCoordinator.play(summary, episode, null)
            },)
        musicCoordinator = MusicCoordinator(context = this, scope = lifecycleScope, historyDao = database.historyDao(), favoriteDao = database.favoriteDao())
        mangaCoordinator = MangaCoordinator(
            context = this, scope = lifecycleScope, shelfDao = database.mangaShelfDao(), progressDao = database.mangaProgressDao(),
            historyDao = database.mangaHistoryDao())
        updateManager = AppUpdateManager(this, lifecycleScope)
        poisonFirstUrl = intent.getBooleanExtra("poison_first_url", false) || intent.getStringExtra("poison_first_url") == "true"
        forceRankRefresh = intent.getBooleanExtra("force_rank_refresh", false) || intent.getStringExtra("force_rank_refresh") == "true"
        if (BuildConfig.DEBUG) {
            val rawUrls = intent.getStringExtra(StallTestInjection.EXTRA_URLS) ?: intent.getStringArrayExtra(StallTestInjection.EXTRA_URLS)?.joinToString(",")
            stallTestUrls = StallTestInjection.parse(rawUrls)
        }
        setContent {
            FanqieTheme {
                val consent by consentStore.state.collectAsStateWithLifecycle(initialValue = null)
                val current = consent
                if (current == null) { Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)); return@FanqieTheme }
                LaunchedEffect(current.granted) { if (current.granted) startAppOnce() }
                val state by coordinator.state.collectAsStateWithLifecycle()
                val player by coordinator.playerFlow.collectAsStateWithLifecycle()
                val secondaryPlayer by
                    coordinator.secondaryPlayerFlow.collectAsStateWithLifecycle()
                val raceVisible by coordinator.raceVisible.collectAsStateWithLifecycle()
                val vodState by vodCoordinator.state.collectAsStateWithLifecycle()
                val vodUi by catalogCoordinator.state.collectAsStateWithLifecycle()
                val vodPlay by playCoordinator.state.collectAsStateWithLifecycle()
                val vodDetail by detailCoordinator.state.collectAsStateWithLifecycle()
                val vodProfile by profileCoordinator.state.collectAsStateWithLifecycle()
                val musicUi by musicCoordinator.state.collectAsStateWithLifecycle()
                val musicPool by musicCoordinator.poolState.collectAsStateWithLifecycle()
                val mangaUi by mangaCoordinator.state.collectAsStateWithLifecycle()
                val enabledTabs by moduleEnabled.collectAsStateWithLifecycle()
                val entryTab by moduleEntry.collectAsStateWithLifecycle()
                val pipActive by inPipMode.collectAsStateWithLifecycle()
                val updateState by updateManager.state.collectAsStateWithLifecycle()
                val pipSupported = remember {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
                }
                FanqieApp(
                    state = state,
                    player = player,
                    secondaryPlayer = if (vodPlay.active) null else secondaryPlayer,
                    raceVisible = raceVisible,
                    inPipMode = pipActive,
                    pipSupported = pipSupported,
                    onEnterPip = ::enterVideoPip,
                    onLiveFullscreenChanged = { liveFullscreenActive = it },
                    updateState = updateState,
                    onCheckUpdate = updateManager::checkManually,
                    onChannelClick = { channel -> coordinator.playChannel(channel, channel.firstUrl, userSwitch = true)
                    },
                    onChannelFocus = { channel ->
                        ColdStartTrace.mark("live_focus", "channel=${channel.id}")
                        coordinator.onChannelFocused(channel)
                    },
                    onUserInput = coordinator::noteUserInput,
                    onSelectSource = { channel, stream -> coordinator.selectSource(channel, stream) },
                    onToggleFavorite = coordinator::toggleFavorite,
                    onEpgDateSelect = coordinator::selectEpgDate,
                    onLiveLeave = coordinator::leaveLive,
                    onLiveReenter = coordinator::reenterLive,
                    onLiveShortcut = coordinator::reenterLive,
                    onPauseVod = { coordinator.playerFlow.value?.pause() },
                    vodState = vodState,
                    onTripVodBreaker = vodCoordinator::tripBreaker,
                    vodUi = vodUi,
                    vodPlay = vodPlay,
                    vodDetail = vodDetail,
                    vodProfile = vodProfile,
                    musicUi = musicUi,
                    musicSourceRows = musicPool.rows,
                    mangaUi = mangaUi,
                    mangaActions = MangaActions(
                        ensureHome = mangaCoordinator::ensureHome,
                        refreshHome = mangaCoordinator::refreshHome,
                        openBrowse = { mangaCoordinator.openBrowse() },
                        selectTag = mangaCoordinator::selectTag,
                        selectOrdering = mangaCoordinator::selectOrdering,
                        loadMore = mangaCoordinator::loadMoreBrowse,
                        retryBrowse = mangaCoordinator::retryBrowse,
                        search = mangaCoordinator::search,
                        retrySearch = mangaCoordinator::retrySearch,
                        openDetail = { mangaCoordinator.openDetail(MangaRef(it.sourceId, it.path)) },
                        openDetailRef = mangaCoordinator::openDetail,
                        resumeReading = mangaCoordinator::resumeReading,
                        retryDetail = mangaCoordinator::retryDetail,
                        closeDetail = mangaCoordinator::closeDetail,
                        toggleIntro = mangaCoordinator::toggleIntro,
                        toggleShelf = mangaCoordinator::toggleShelf,
                        openReader = mangaCoordinator::openReaderFromDetail,
                        closeReader = mangaCoordinator::closeReader,
                        selectChapter = mangaCoordinator::selectChapter,
                        previousChapter = mangaCoordinator::previousChapter,
                        nextChapter = mangaCoordinator::nextChapter,
                        onPageSeen = mangaCoordinator::onPageSeen,
                        setMode = mangaCoordinator::setMode,
                        toggleChrome = mangaCoordinator::toggleChrome,
                        togglePageNumber = mangaCoordinator::togglePageNumber,
                        toggleKeepScreenOn = mangaCoordinator::toggleKeepScreenOn,
                        toggleDarkPage = mangaCoordinator::toggleDarkPage,
                        retryReader = mangaCoordinator::retryReader,
                        refreshShelf = mangaCoordinator::refreshShelf,
                        removeFromShelf = mangaCoordinator::removeFromShelf,
                        clearHistory = mangaCoordinator::clearHistory,),
                    musicActions = MusicActions(
                        onStart = musicCoordinator::start,
                        onSelectChart = musicCoordinator::selectChart,
                        onSearch = musicCoordinator::search,
                        onPlay = { tracks, index -> musicCoordinator.play(tracks, index) },
                        onPlayTrack = { track -> musicCoordinator.play(listOf(track), 0) },
                        onToggle = musicCoordinator::togglePlay,
                        onNext = musicCoordinator::next,
                        onPrevious = musicCoordinator::previous,
                        onSeek = musicCoordinator::seek,
                        onCycleMode = musicCoordinator::cycleMode,
                        onQuality = musicCoordinator::setQuality,
                        onToggleFavorite = musicCoordinator::toggleFavorite,
                        onToggleLyric = musicCoordinator::toggleLyric,
                        onClose = musicCoordinator::close,
                        onStop = musicCoordinator::stop,
                        onToggleSource = musicCoordinator::toggleSource,
                        onAddSource = { source -> musicCoordinator.addSource(source) },
                        onRemoveSource = musicCoordinator::removeSource,
                        onLxToggle = musicCoordinator::lxToggle,
                        onLxRemove = musicCoordinator::lxRemove,
                        onLxAdd = { url, text, done -> musicCoordinator.lxAdd(url, text, done) },
                        onRefreshProfile = musicCoordinator::refreshProfile,
                        onSearchArtists = musicCoordinator::searchArtists,
                        onSearchAlbums = musicCoordinator::searchAlbums,
                        onOpenArtist = { id, sourceId, name, avatar -> musicCoordinator.openArtist(id, sourceId, name, avatar) },
                        onCloseArtist = musicCoordinator::closeArtist,
                        onOpenAlbum = { id, sourceId, name, cover, artist, artistId -> musicCoordinator.openAlbum(id, sourceId, name, cover, artist, artistId) },
                        onCloseAlbum = musicCoordinator::closeAlbum,),
                    crowdReportEnabled = current.crowdReportEnabled,
                    enabledTabs = enabledTabs,
                    onModuleChange = { tab, on -> modulePrefs.setEnabled(tab, on)
                        moduleEnabled.value = modulePrefs.enabled()
                    },
                    entryTab = entryTab,
                    onEntryChange = { tab -> modulePrefs.setEntry(tab)
                        moduleEntry.value = tab
                    },
                    onCrowdReportChange = { enabled ->
                        lifecycleScope.launch { consentStore.setCrowdReportEnabled(enabled); Log.i(TAG_CONSENT, "CROWD_REPORT_TOGGLE enabled=$enabled") }
                    },
                    vodActions = VodActions(
                        ensureHome = { category ->
                            ensureVodStarted("home_${category.wire}")
                            catalogCoordinator.ensureHome(category)
                        },
                        refreshHome = { category ->
                            ensureVodStarted("refresh_${category.wire}")
                            catalogCoordinator.refreshHome(category)
                        },
                        openBrowse = { category, presetSort -> ensureVodStarted("browse")
                            catalogCoordinator.openBrowse(category, presetSort)
                        },
                        selectType = catalogCoordinator::selectType,
                        selectYear = catalogCoordinator::selectYear,
                        selectArea = catalogCoordinator::selectArea,
                        selectSort = catalogCoordinator::selectSort,
                        selectLang = catalogCoordinator::selectLang,
                        selectMediaState = catalogCoordinator::selectMediaState,
                        loadMore = catalogCoordinator::loadMore,
                        retryBrowse = catalogCoordinator::retryBrowse,
                        clearBrowseFilters = catalogCoordinator::clearBrowseFilters,
                        search = { query -> ensureVodStarted("search")
                            catalogCoordinator.search(query)
                        },
                        retrySearch = { ensureVodStarted("search_retry"); catalogCoordinator.retrySearch() },
                        toggleSource = { id, enabled -> vodCoordinator.setSourceEnabled(id, enabled)
                            catalogCoordinator.toggleSource(id, enabled)
                        },
                        play = { summary -> ensureVodStarted("play")
                            playCoordinator.play(summary)
                        },
                        retryPlay = { ensureVodStarted("play_retry"); playCoordinator.retry() },
                        closePlay = playCoordinator::close,
                        openDetail = { summary -> ensureVodStarted("detail")
                            detailCoordinator.open(summary)
                        },
                        closeDetail = detailCoordinator::close,
                        playDetail = detailCoordinator::playSelected,
                        retryDetail = detailCoordinator::retry,
                        toggleIntro = detailCoordinator::toggleIntro,
                        toggleFavorite = detailCoordinator::toggleFavorite,
                        selectDetailSource = detailCoordinator::selectSource,
                        toggleAdMark = detailCoordinator::toggleAdMark,
                        selectDetailEpisode = detailCoordinator::selectEpisode,
                        switchPlaySource = playCoordinator::switchSource,
                        togglePlayDrawer = playCoordinator::toggleDrawer,
                        selectPlayEpisode = playCoordinator::selectEpisode,
                        playNextNow = playCoordinator::playNextNow,
                        cancelAutoNext = playCoordinator::cancelAutoNext,
                        setAutoNextEnabled = playCoordinator::setAutoNextEnabled,
                        refreshProfile = { ensureVodStarted("profile"); profileCoordinator.refresh() },
                        playHistory = { item -> ensureVodStarted("profile_history")
                            profileCoordinator.playHistory(item)
                        },
                        playFavorite = { item -> ensureVodStarted("profile_favorite")
                            profileCoordinator.playFavorite(item)
                        },
                        moveFavorite = profileCoordinator::moveFavorite,
                        removeFavorite = profileCoordinator::removeFavorite,
                        removeHistory = profileCoordinator::removeHistory,
                        clearHistory = profileCoordinator::clearHistory,),)
                if (!current.granted) {
                    ConsentDialog(
                        onAgree = { agreeToConsent() },
                        onDecline = { declineConsent() },)
                } else {
                    AppUpdateDialog(
                        state = updateState,
                        onStartDownload = updateManager::startDownload,
                        onSwitchRoute = updateManager::switchDownloadRoute,
                        onCancelDownload = updateManager::cancelDownload,
                        onInstall = { ctx -> updateManager.triggerInstall(ctx) },
                        onIgnore = updateManager::ignoreVersion,
                        onDismiss = updateManager::dismiss,
                        onResumePermissionCheck = updateManager::refreshInstallPermissionState,
                    )
                }
            }
        }
    }
    private fun startAppOnce() {
        if (!started.compareAndSet(false, true)) return
        Log.i(TAG_CONSENT, "APP_START consent_granted=true")
        val coldStart = ColdStartConfig.decision(this)
        lazyVod = coldStart.lazyVod
        ColdStartTrace.mark(
            "app_start",
            "lazy_vod=$lazyVod source=${coldStart.source}" + " rapid_switch_aggressive=${coldStart.rapidSwitchAggressive}" + " rapid_window_ms=${coldStart.rapidSwitchWindowMs}" + " rapid_parallel=${coldStart.rapidSwitchParallel}" + " rapid_source=${coldStart.rapidSwitchSource}"
        )
        coordinator.start(
            poisonFirstUrl = poisonFirstUrl, forceRankRefresh = forceRankRefresh, stallTestUrls = stallTestUrls,
            rapidSwitchAggressive = coldStart.rapidSwitchAggressive, rapidSwitchWindowMs = coldStart.rapidSwitchWindowMs,
            rapidSwitchParallel = coldStart.rapidSwitchParallel)
        crowdReporter.start()
        if (!lazyVod) {
            vodCoordinator.start()
            catalogCoordinator.start()
        } else { observeFirstFrameThenMaybeWarmVod() }
        lifecycleScope.launch {
            delay(3_000L)
            updateManager.checkSilently()
        }
    }
    private fun observeFirstFrameThenMaybeWarmVod() {
        lifecycleScope.launch {
            coordinator.state.first { it.phase == IptvPhase.PLAYING }
            delay(LAZY_VOD_IDLE_DELAY_MS)
            ensureVodStarted("idle_after_first_frame")
        }
    }
    private fun ensureVodStarted(trigger: String) {
        if (!lazyVod) return
        if (!vodStartOnce.compareAndSet(false, true)) return
        val sinceFirstFrame = ColdStartTrace.sinceFirstFrameMs()
        ColdStartTrace.mark("vod_trigger", "trigger=$trigger since_first_frame_ms=$sinceFirstFrame")
        vodCoordinator.start()
    }
    private fun agreeToConsent() {
        lifecycleScope.launch {
            consentStore.grantConsent()
            Log.i(TAG_CONSENT, "CONSENT_GRANTED date=${consentDate(System.currentTimeMillis())}")
            val allowed = CrowdReportGate.mayReport(consentStore)
            Log.i(TAG_CONSENT, "CROWD_REPORT_GATE allowed=$allowed")
        }
    }
    private fun declineConsent() { Log.i(TAG_CONSENT, "CONSENT_DECLINED"); finish() }
    private fun enterVideoPip(portrait: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        val ratio = if (portrait) Rational(9, 16) else Rational(16, 9)
        val params = PictureInPictureParams.Builder().setAspectRatio(ratio).build()
        runCatching { enterPictureInPictureMode(params) }
    }
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val vodActive = ::playCoordinator.isInitialized && playCoordinator.state.value.active
        val playingNow = ::coordinator.isInitialized && coordinator.playerFlow.value?.isPlaying == true
        if ((vodActive || liveFullscreenActive) && playingNow) {
            enterVideoPip(portrait = vodActive && playCoordinator.state.value.portrait)
        }
    }
    override fun onStop() {
        if (::crowdReporter.isInitialized) crowdReporter.onBackground()
        super.onStop()
    }
    override fun onDestroy() {
        if (::coordinator.isInitialized) coordinator.release()
        if (::musicCoordinator.isInitialized) musicCoordinator.release()
        super.onDestroy()
    }
    private companion object { const val TAG_CONSENT = "FanqieConsent"; private const val LAZY_VOD_IDLE_DELAY_MS = 2_000L }
}
