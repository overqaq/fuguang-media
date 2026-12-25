package com.fanqie.media.ui.tv
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fanqie.media.R
import kotlinx.coroutines.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import com.fanqie.media.data.FanqieDatabase
import com.fanqie.media.iptv.*
import com.fanqie.media.source.SourceContract
import com.fanqie.media.ui.theme.*
import com.fanqie.media.ui.tv.TvHomeLogic.toDetailRequest
import com.fanqie.media.ui.tv.epg.EpgGuideLogic
import com.fanqie.media.ui.tv.epg.TvEpgGridScreen
import com.fanqie.media.vod.*
class TvMainActivity : ComponentActivity() {
    private val backDispatcher = TvBackDispatcher()
    private val startScreen: TvStartScreen
        get() = when (intent?.getStringExtra(EXTRA_START_SCREEN)) {
            SCREEN_LIVE -> TvStartScreen.LiveFullscreen
            SCREEN_DETAIL -> TvStartScreen.Detail
            SCREEN_EPG -> TvStartScreen.Epg
            SCREEN_MUSIC -> TvStartScreen.Music
            else -> TvStartScreen.Home
        }
    private val screenForDestination: (TvRailDestination) -> TvStartScreen
        get() = { dest ->
            when (dest) {
                TvRailDestination.Vod, TvRailDestination.Mine, TvRailDestination.Following -> TvStartScreen.Browse
                TvRailDestination.Settings -> TvStartScreen.Settings
                TvRailDestination.Music -> TvStartScreen.Music
                TvRailDestination.Home -> TvStartScreen.Home
                TvRailDestination.Live -> TvStartScreen.LiveFullscreen
            }
        }
    private var epgReturnScreen: TvStartScreen? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        Log.i(
            TAG,
            "TVENTRY activity=TvMainActivity uiMode=${
                resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
            } orientation=${resources.configuration.orientation}",)
        onBackPressedDispatcher.addCallback(this) {
            if (backDispatcher.dispatch() == TvBackDispatcher.PAGE_EXIT) { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
        }
        setContent {
            FanqieTheme {
                TvTypeFloor {
                    val configuration = LocalConfiguration.current
                    val dimens = remember(configuration.screenWidthDp, configuration.screenHeightDp) {
                        TvDimens.scaled(canvasWidthDp = configuration.screenWidthDp.toFloat(), canvasHeightDp = configuration.screenHeightDp.toFloat())
                    }
                    CompositionLocalProvider(TvDimens.LocalTvScaled provides dimens) {
                        val detected = rememberTvFormFactor()
                        val spec = TvSizeTokens.of(TvFormFactor.Television)
                        var detailRequest by remember { mutableStateOf(detailRequestFrom(intent)) }
                        val detailSource = remember { VodTvDetailSource(applicationContext) }
                        val homeSource = remember { AggregateTvSource(applicationContext) }
                        val browseSource = remember { AggregateTvSource(applicationContext) }
                        val personalSource = remember {
                            val db = (applicationContext as? com.fanqie.media.FanqieApp)?.database ?: FanqieDatabase.build(applicationContext)
                            RoomTvPersonalSource(historyDao = db.historyDao(), favoriteDao = db.favoriteDao(), metaStore = VodMetaStore(db.mediaMetaDao()))
                        }
                        var activeScreen by remember { mutableStateOf(startScreen) }
                        val homeMemory = remember { TvHomeMemory() }
                        val followingMemory = remember { TvHomeMemory() }
                        val browseMemory = remember { TvBrowseMemory() }
                        var settingsReturn by remember { mutableStateOf(TvStartScreen.Home) }
                        val openSettings = {
                            settingsReturn = activeScreen
                            activeScreen = TvStartScreen.Settings
                        }
                        var browsePage by remember { mutableStateOf(TvRailDestination.Vod) }
                        val scope = rememberCoroutineScope()
                        val vodCoordinator = remember(scope) { VodCatalogCoordinator(applicationContext, scope) }
                        val vodState by vodCoordinator.state.collectAsStateWithLifecycle()
                        var vodBrowseStarted by remember { mutableStateOf(false) }
                        var vodSearchOpen by remember { mutableStateOf(false) }
                        var vodSearchResumeQuery by remember { mutableStateOf<String?>(null) }
                        val personalCatalog = remember {
                            TvHomeCatalogSource {
                                val data = personalSource.load()
                                TvHomeCatalog(TvPersonalRowLogic.personalRows(data.resume, emptyList()), loading = false)
                            }
                        }
                        val localCatalog = remember {
                            TvHomeCatalogSource {
                                val base = homeSource.load()
                                val seriesRows = base.rows.mapNotNull { row ->
                                    val filtered = row.items.filter { it.mediaType != MediaType.MOVIE }
                                    if (filtered.isEmpty()) null else row.copy(id = "follow-rec-${row.id}", title = "推荐追更 · ${row.title}", items = filtered)
                                }.take(2)
                                TvHomeCatalog(rows = seriesRows, loading = false)
                            }
                        }
                        val openQuickVodSearch: () -> Unit = {
                            browsePage = TvRailDestination.Vod
                            if (!vodBrowseStarted) { vodBrowseStarted = true; vodCoordinator.openBrowse(MediaType.MOVIE) }
                            vodSearchOpen = true
                            activeScreen = TvStartScreen.Browse
                        }
                        val tvModulePrefs = remember { TvModulePrefs(applicationContext) }
                        var tvModules by remember { mutableStateOf(tvModulePrefs.enabled()) }
                        var tvOrder by remember { mutableStateOf(tvModulePrefs.order()) }
                        var tvEntry by remember { mutableStateOf(tvModulePrefs.entry()) }
                        val liveManualPrefs = remember { LiveSourcePrefs(applicationContext) }
                        var liveManualSourceUrls by remember {
                            mutableStateOf(
                                runCatching { liveManualPrefs.all() }.getOrDefault(emptyMap()),)
                        }
                        val tvRail = remember(tvModules, tvOrder) { TvModulePlan.visible(tvModules, tvOrder) }
                        val tvSettingsRows = tvOrder
                        val tvEntryLabel = tvEntry?.label ?: "接着上次"
                        var detailReturnScreen by remember { mutableStateOf<TvStartScreen?>(null) }
                        val enterItem: (TvHomeItem) -> Unit = { item ->
                            Log.i(TAG, "TVHOME_ENTER title=${item.title} key=${item.stableKey}")
                            detailRequest = item.toDetailRequest()
                            detailReturnScreen = activeScreen
                            activeScreen = TvStartScreen.Detail
                        }
                        val enterSummary: (MediaSummary) -> Unit = { summary ->
                            Log.i(TAG, "TVVOD_ENTER title=${summary.title} key=${summary.stableKey}")
                            detailRequest = summary.toTvDetailRequest()
                            detailReturnScreen = activeScreen
                            activeScreen = TvStartScreen.Detail
                        }
                        var sourcesReturn by remember { mutableStateOf(TvStartScreen.MoreSettings) }
                        val profileCoordinator = remember(scope) {
                            val db = (applicationContext as? com.fanqie.media.FanqieApp)?.database ?: FanqieDatabase.build(applicationContext)
                            VodProfileCoordinator(
                                context = applicationContext,
                                scope = scope,
                                historyDao = db.historyDao(),
                                favoriteDao = db.favoriteDao(),
                                mediaMetaDao = db.mediaMetaDao(),
                                onPlay = { summary, _ -> detailRequest = summary.toTvDetailRequest()
                                    detailReturnScreen = TvStartScreen.Browse
                                    activeScreen = TvStartScreen.Detail
                                },)
                        }
                        val profileState by profileCoordinator.state.collectAsStateWithLifecycle()
                        val musicCoordinator = remember(scope) {
                            val db = (applicationContext as? com.fanqie.media.FanqieApp)?.database ?: FanqieDatabase.build(applicationContext)
                            com.fanqie.media.music.MusicCoordinator(context = applicationContext, scope = scope, historyDao = db.historyDao(), favoriteDao = db.favoriteDao())
                        }
                        val musicState by musicCoordinator.state.collectAsStateWithLifecycle()
                        val musicPoolState by musicCoordinator.poolState.collectAsStateWithLifecycle()
                        if (intent?.getBooleanExtra("lx_selftest", false) == true) {
                            LaunchedEffect(Unit) { com.fanqie.media.music.lx.LxSelfTest.run(applicationContext) }
                        }
                        val musicActions = remember(musicCoordinator) {
                            com.fanqie.media.ui.phone.MusicActions(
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
                                onRefreshProfile = musicCoordinator::refreshProfile,)
                        }
                        val poolCoordinator = remember(scope) { VodPoolCoordinator(applicationContext, scope) }
                        val poolState by poolCoordinator.state.collectAsStateWithLifecycle()
                        val updateManager = remember(scope) { com.fanqie.media.update.AppUpdateManager(applicationContext, scope) }
                        val updateState by updateManager.state.collectAsStateWithLifecycle()
                        val consentStore = remember { (applicationContext as? com.fanqie.media.FanqieApp)?.consentStore }
                        val consentState by (consentStore?.state?.collectAsStateWithLifecycle(initialValue = null)
                            ?: remember { mutableStateOf(null) })
                        var crowdReportEnabled by remember { mutableStateOf(true) }
                        LaunchedEffect(consentState) {
                            consentState?.let { crowdReportEnabled = it.crowdReportEnabled }
                        }
                        val needConsent = consentState != null && consentState?.granted == false &&
                            intent?.getStringExtra(EXTRA_START_SCREEN).isNullOrBlank()
                        LaunchedEffect(needConsent) {
                            if (!needConsent) {
                                delay(3_000L)
                                updateManager.checkSilently()
                            }
                        }
                        var requestedStation by remember { mutableStateOf<String?>(null) }
                        var fullscreenState by remember { mutableStateOf(TvLiveFullscreenState()) }
                        val fullscreenKeyHandler = remember { mutableStateOf<((KeyEvent) -> Boolean)?>(null) }
                        DisposableEffect(Unit) {
                            val window = window
                            val original = window.callback
                            val interceptor = object : DelegatingWindowCallback(original) {
                                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                                    if (fullscreenState.fullscreenOpen &&
                                        event.keyCode != KeyEvent.KEYCODE_BACK // craft-lint: ignore N002（只放行 BACK，本身不拦 BACK；targetSdk=34）
                                    ) { val handler = fullscreenKeyHandler.value; if (handler != null && handler(event)) return true }
                                    return super.dispatchKeyEvent(event)
                                }
                            }
                            window.callback = interceptor
                            onDispose { window.callback = original }
                        }
                        var overlayCategoryIndex by remember { mutableStateOf(0) }
                        var liveCatalog by remember { mutableStateOf<TvLiveCatalog?>(null) }
                        val liveNowSource = remember {
                            EpgTvLiveNowSource(
                                liveSource = IptvLiveCatalogSource(applicationContext), epgStore = EpgIndexStore(applicationContext),
                                programRepository = EpgProgramRepository(applicationContext))
                        }
                        val liveMemory = remember {
                            val db = (applicationContext as? com.fanqie.media.FanqieApp)?.database ?: FanqieDatabase.build(applicationContext)
                            RoomLiveMemoryStore(historyDao = db.historyDao())
                        }
                        val railSelect: (TvRailDestination) -> Unit = { dest ->
                            if (dest == TvRailDestination.Live) {
                                Log.i(TAG, "TVRAIL_LIVE fullscreen entry")
                                vodSearchOpen = false
                                vodSearchResumeQuery = null
                                fullscreenState = fullscreenState.copy(fullscreenOpen = true)
                                activeScreen = TvStartScreen.LiveFullscreen
                            } else {
                                if (dest != TvRailDestination.Vod) { vodSearchOpen = false; vodSearchResumeQuery = null }
                                val next = screenForDestination(dest)
                                if (next == TvStartScreen.Settings) settingsReturn = activeScreen
                                if (next == TvStartScreen.Browse) {
                                    browsePage = dest
                                    if (dest == TvRailDestination.Vod && !vodBrowseStarted) { vodBrowseStarted = true; vodCoordinator.openBrowse(MediaType.MOVIE) }
                                }
                                activeScreen = next
                            }
                        }
                        LaunchedEffect(Unit) {
                            if (tvEntry != null) {
                                val land = TvModulePlan.landing(tvModules, tvEntry)
                                Log.i(TAG, "TVSIMPLE entry=${tvEntry?.name} land=${land.name}")
                                railSelect(land)
                            }
                        }
                        val playerSession = remember { TvPlayerSession(applicationContext) }
                        DisposableEffect(playerSession) {
                            onDispose { playerSession.release() }
                        }
                        var detailFocusEpoch by remember { mutableStateOf(0) }
                        val tvExitGuard = remember { com.fanqie.media.ui.ExitBackGuard() }
                        var tvExitToastVisible by remember { mutableStateOf(false) }
                        LaunchedEffect(tvExitToastVisible) {
                            if (tvExitToastVisible) {
                                delay(com.fanqie.media.ui.ExitBackGuard.DEFAULT_WINDOW_MS)
                                tvExitToastVisible = false
                            }
                        }
                        LaunchedEffect(activeScreen) {
                            if (activeScreen != TvStartScreen.Home) {
                                tvExitGuard.reset()
                                tvExitToastVisible = false
                            }
                            Log.i(TAG, "TVSPEC detected=$detected applied=${spec.formFactor}" + " screen=$activeScreen ${specSummary(spec, dimens)}")
                        }
                        Box(modifier = Modifier.fillMaxSize()) {
                            when (activeScreen) {
                                TvStartScreen.Home -> TvHomeSkeleton(
                                    spec = spec,
                                    backDispatcher = backDispatcher,
                                    onExit = {
                                        if (tvExitGuard.onBackPressed()) {
                                            tvExitToastVisible = false
                                            finish()
                                        } else {
                                            tvExitToastVisible = true
                                        }
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                    source = homeSource,
                                    memory = homeMemory,
                                    onRailSelect = railSelect,
                                    railDestinations = TvModulePlan.withPersonalPages(tvRail),
                                    onMenuKey = openSettings,
                                    onSearchKey = openQuickVodSearch,
                                    onEnterItem = enterItem,
                                    personalSource = personalSource,
                                    onSwitchLiveChannel = { item -> requestedStation = item.title
                                        Log.i(TAG, "TVHOME_LIVE_SWITCH title=${item.title} key=${item.stableKey}")
                                        fullscreenState = fullscreenState.copy(fullscreenOpen = true)
                                        activeScreen = TvStartScreen.LiveFullscreen
                                    },
                                    liveNowSource = liveNowSource,
                                    onOpenLiveNow = { channel ->
                                        Log.i(TAG, "TVHOME_OPEN_LIVENOW channel=${channel.name}")
                                        requestedStation = channel.name
                                        fullscreenState = TvLiveFullscreenState(fullscreenOpen = true)
                                        activeScreen = TvStartScreen.LiveFullscreen
                                    },)
                                TvStartScreen.Settings -> TvSettingsScreen(
                                    spec = spec,
                                    rows = tvSettingsRows,
                                    enabled = tvModules,
                                    railPreview = tvRail,
                                    entryLabel = tvEntryLabel,
                                    onToggle = { dest -> tvModulePrefs.setEnabled(dest, dest !in tvModules)
                                        tvModules = tvModulePrefs.enabled()
                                        Log.i(TAG, "TVSIMPLE toggle ${dest.name} on=${dest in tvModules}")
                                    },
                                    onMove = { from, to -> val next = tvOrder.toMutableList()
                                        val item = next.removeAt(from)
                                        next.add(to.coerceIn(0, next.size), item)
                                        tvOrder = next
                                        tvModulePrefs.setOrder(next)
                                        Log.i(TAG, "TVSIMPLE move $from->$to")
                                    },
                                    onHide = { dest -> tvModulePrefs.setEnabled(dest, false)
                                        tvModules = tvModulePrefs.enabled()
                                        Log.i(TAG, "TVSIMPLE hide ${dest.name}")
                                    },
                                    onCycleEntry = {
                                        val options = listOf<TvRailDestination?>(null) + TvModulePlan.CONTENTS
                                        val next = options[(options.indexOf(tvEntry) + 1) % options.size]
                                        tvModulePrefs.setEntry(next)
                                        tvEntry = next
                                        Log.i(TAG, "TVSIMPLE entry=${next?.name ?: "follow"}")
                                    },
                                    onExit = {
                                        activeScreen = when (settingsReturn) {
                                            TvStartScreen.Music -> if (TvRailDestination.Music in tvRail) settingsReturn else TvStartScreen.Home
                                            TvStartScreen.Browse -> if (TvRailDestination.Vod in tvRail) settingsReturn else TvStartScreen.Home
                                            else -> TvStartScreen.Home
                                        }
                                    },
                                    onOpenMore = { activeScreen = TvStartScreen.MoreSettings },)
                                TvStartScreen.MoreSettings -> TvMoreSettingsScreen(
                                    crowdReportEnabled = crowdReportEnabled,
                                    onCrowdReportChange = { next -> crowdReportEnabled = next
                                        scope.launch { consentStore?.setCrowdReportEnabled(next) }
                                        Log.i(TAG, "TVSET_CROWD enabled=$next")
                                    },
                                    onOpenAgreement = { activeScreen = TvStartScreen.Agreement },
                                    onOpenSources = { sourcesReturn = TvStartScreen.MoreSettings; activeScreen = TvStartScreen.Sources },
                                    onBack = { activeScreen = TvStartScreen.Settings },
                                    updateState = updateState,
                                    onCheckUpdate = updateManager::checkManually,
                                    onOpenFeedback = { activeScreen = TvStartScreen.Feedback },
                                    modifier = Modifier.fillMaxSize(),)
                                TvStartScreen.Feedback -> TvFeedbackScreen(
                                    onBack = { activeScreen = TvStartScreen.MoreSettings },
                                    modifier = Modifier.fillMaxSize(),)
                                TvStartScreen.Agreement -> TvAgreementScreen(
                                    onBack = { activeScreen = TvStartScreen.MoreSettings },
                                    modifier = Modifier.fillMaxSize(),)
                                TvStartScreen.Sources -> {
                                    LaunchedEffect(Unit) { poolCoordinator.start() }
                                    TvSourceListScreen(
                                        state = poolState,
                                        onToggleSource = poolCoordinator::setSourceEnabled,
                                        onTripBreaker = poolCoordinator::tripBreaker,
                                        onBack = { activeScreen = sourcesReturn },
                                        modifier = Modifier.fillMaxSize(),)
                                }
                                TvStartScreen.Browse -> androidx.compose.runtime.key(browsePage) {
                                    if (browsePage == TvRailDestination.Vod) {
                                        TvVodBrowseScreen(
                                            memory = browseMemory,
                                            state = vodState.browse,
                                            searchState = vodState.search,
                                            railDestinations = TvModulePlan.withPersonalPages(tvRail),
                                            selectedPage = browsePage,
                                            searchOpen = vodSearchOpen,
                                            searchInitialQuery = vodSearchResumeQuery,
                                            onSearchOpenChange = { open -> vodSearchOpen = open
                                                if (!open) { vodSearchResumeQuery = null; browseMemory.clearSearch() }
                                                Log.i(TAG, "TVVOD_SEARCH open=$open")
                                            },
                                            onRailSelect = railSelect,
                                            onOpenCategory = { type ->
                                                Log.i(TAG, "TVVOD_CATEGORY type=${type.wire}")
                                                vodCoordinator.openBrowse(type)
                                            },
                                            onSelectType = vodCoordinator::selectType,
                                            onSelectSort = vodCoordinator::selectSort,
                                            onSelectYear = vodCoordinator::selectYear,
                                            onSelectArea = vodCoordinator::selectArea,
                                            onSelectLang = vodCoordinator::selectLang,
                                            onSelectMediaState = vodCoordinator::selectMediaState,
                                            onLoadMore = vodCoordinator::loadMore,
                                            onRetry = vodCoordinator::retryBrowse,
                                            onClearFilters = vodCoordinator::clearBrowseFilters,
                                            onSearch = { query -> vodSearchResumeQuery = query
                                                vodCoordinator.search(query)
                                            },
                                            onRetrySearch = vodCoordinator::retrySearch,
                                            onEnterItem = enterSummary,
                                            onExit = { activeScreen = TvStartScreen.Home },
                                            onMenuKey = openSettings,
                                            modifier = Modifier.fillMaxSize(),)
                                    } else if (browsePage == TvRailDestination.Mine) {
                                        LaunchedEffect(Unit) { profileCoordinator.refresh() }
                                        TvProfileScreen(
                                            state = profileState,
                                            onOpenHistory = profileCoordinator::playHistory,
                                            onRemoveHistory = profileCoordinator::removeHistory,
                                            onClearHistory = profileCoordinator::clearHistory,
                                            onOpenFavorite = profileCoordinator::playFavorite,
                                            onMoveFavorite = profileCoordinator::moveFavorite,
                                            onRemoveFavorite = profileCoordinator::removeFavorite,
                                            onOpenSources = { sourcesReturn = TvStartScreen.Browse; activeScreen = TvStartScreen.Sources },
                                            onBack = { activeScreen = TvStartScreen.Home },
                                            modifier = Modifier.fillMaxSize(),)
                                    } else {
                                        TvHomeSkeleton(
                                            spec = spec,
                                            backDispatcher = backDispatcher,
                                            onExit = { activeScreen = TvStartScreen.Home },
                                            modifier = Modifier.fillMaxSize(),
                                            selectedPage = browsePage,
                                            memory = followingMemory,
                                            source = when (browsePage) {
                                                TvRailDestination.Mine -> personalCatalog
                                                TvRailDestination.Following -> localCatalog
                                                else -> browseSource
                                            },
                                            onRailSelect = railSelect,
                                            railDestinations = TvModulePlan.withPersonalPages(tvRail),
                                            onMenuKey = openSettings,
                                            onSearchKey = openQuickVodSearch,
                                            onEnterItem = enterItem,
                                            heroVisible = false,)
                                    }
                                }
                                TvStartScreen.Music -> TvMusicScreen(
                                    state = musicState,
                                    actions = musicActions,
                                    onExit = { activeScreen = TvStartScreen.Home },
                                    onMenuKey = openSettings,
                                    modifier = Modifier.fillMaxSize(),)
                                TvStartScreen.LiveFullscreen -> {
                                    val catalog = liveCatalog
                                    val overlayCategories = remember(catalog) {
                                        val base = catalog?.let { TvLiveCatalogLogic.categories(it) }.orEmpty()
                                            .filterNot { it.group == null && it.tab == TvLiveTab.Local }
                                        listOf(TvLiveCategory(TvLiveTab.Cctv, group = "全部")) + base
                                    }
                                    val visible = remember(catalog, overlayCategoryIndex, overlayCategories.getOrNull(overlayCategoryIndex)) {
                                        val category = overlayCategories.getOrNull(overlayCategoryIndex)
                                        when {
                                            catalog == null -> emptyList()
                                            category == null || category.group == "全部" -> catalog.channels
                                            else -> TvLiveCatalogLogic.forCategory(catalog, category)
                                        }
                                    }
                                    LaunchedEffect(Unit) {
                                        if (liveCatalog == null) {
                                            runCatching { IptvLiveCatalogSource(applicationContext).load() }.onSuccess { liveCatalog = it }
                                                .onFailure { Log.w(TAG, "TVFULL_LOAD_FAIL err=${it.message}") }
                                        }
                                    }
                                    LaunchedEffect(catalog) {
                                        val catalogValue: TvLiveCatalog = catalog ?: return@LaunchedEffect
                                        val list = catalogValue.channels
                                        if (fullscreenState.currentChannelId.isNotEmpty()) return@LaunchedEffect
                                        val memory = requestedStation ?: runCatching {
                                            liveMemory.lastChannel(list.map { it.name })
                                        }.getOrNull()
                                        val start = TvLiveStartupLogic.startupChannel(list, memory)
                                        requestedStation = null
                                        Log.i(TAG, "TVFULL_STARTUP memory=${memory ?: "-"} " + "channel=${start?.id ?: "-"} number=${start?.number ?: -1}")
                                        if (start != null) {
                                            val startId = start.id
                                            val cursor = list.indexOfFirst { channel -> channel.id == startId
                                            }.coerceAtLeast(0)
                                            fullscreenState = fullscreenState.copy(fullscreenOpen = true, currentChannelId = start.id, overlayCursor = cursor)
                                            openLiveChannel(playerSession, start.appliedManual(liveManualSourceUrls[start.id]))
                                        }
                                    }
                                    LaunchedEffect(playerSession.ui.phase) {
                                        if (!TvLiveStartupLogic.firstFrameSuccess(playerSession.ui)) return@LaunchedEffect
                                        val name = playerSession.ui.channelName.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
                                        Log.i(TAG, "TVFULL_MEMORY_WRITE channel=$name")
                                        runCatching { liveMemory.remember(name) }
                                    }
                                    TvLiveFullscreenScreen(
                                        state = fullscreenState,
                                        player = playerSession.exoPlayer,
                                        channels = visible,
                                        onPlayChannel = { channel -> fullscreenState = fullscreenState.copy(currentChannelId = channel.id)
                                            openLiveChannel(playerSession, channel.appliedManual(liveManualSourceUrls[channel.id]))
                                        },
                                        onExitFullscreen = {
                                            playerSession.closePlayback()
                                            requestedStation = null
                                            fullscreenState = TvLiveFullscreenState()
                                            activeScreen = TvStartScreen.Home
                                        },
                                        onStateChange = { fullscreenState = it },
                                        onOpenGuide = { epgReturnScreen = TvStartScreen.LiveFullscreen; activeScreen = TvStartScreen.Epg },
                                        categories = overlayCategories,
                                        categoryIndex = overlayCategoryIndex,
                                        manualSourceUrls = liveManualSourceUrls,
                                        playingUrl = playerSession.ui.liveSourceUrl,
                                        onSelectSource = { channel, url ->
                                            runCatching { liveManualPrefs.setManualUrl(channel.id, url) }
                                            liveManualSourceUrls = runCatching { liveManualPrefs.all() }.getOrDefault(liveManualSourceUrls)
                                            Log.i(TAG, "TVFULL_SOURCE_SELECT channel=${channel.id}" + " mode=${if (url == null) "auto" else "manual"}" + " url=${url ?: "auto"}")
                                            val target = channel.copy(
                                                manualSourceUrl = url?.takeIf { picked ->
                                                    channel.streams.any { it.url == picked }
                                                },)
                                            openLiveChannel(playerSession, target)
                                        },
                                        onToggleFavorite = { channel ->
                                            scope.launch {
                                                val updated = runCatching {
                                                    val db = (applicationContext as? com.fanqie.media.FanqieApp)?.database
                                                        ?: FanqieDatabase.build(applicationContext)
                                                    val store = com.fanqie.media.vod.LiveFavoriteStore(db.favoriteDao())
                                                    val added = store.toggle(channel.name, channel.logo)
                                                    val keys = store.favoriteKeys()
                                                    added to keys
                                                }.getOrNull()
                                                if (updated != null) {
                                                    val (added, keys) = updated
                                                    liveCatalog = liveCatalog?.let { cat -> cat.copy(
                                                            favoriteIds = com.fanqie.media.vod.LiveFavoriteStore.matchingIds(
                                                                keys,
                                                                cat.channels.map { it.id to it.name },),)
                                                    }
                                                    Log.i(TAG, "TVFULL_FAVORITE channel=${channel.id}" + " favorite=$added count=${liveCatalog?.favoriteIds?.size ?: 0}")
                                                }
                                            }
                                        },
                                        onCategoryChange = { index -> overlayCategoryIndex = index
                                            val category = overlayCategories.getOrNull(index)
                                            val list = when {
                                                catalog == null -> emptyList()
                                                category == null || category.group == "全部" -> catalog.channels
                                                else -> TvLiveCatalogLogic.forCategory(catalog, category)
                                            }
                                            val cursor = list.indexOfFirst {
                                                it.id == fullscreenState.currentChannelId
                                            }.coerceAtLeast(0)
                                            fullscreenState = fullscreenState.copy(overlayCursor = cursor)
                                        },
                                        modifier = Modifier.fillMaxSize(),
                                        keySink = fullscreenKeyHandler,
                                        playbackError = if (playerSession.ui.phase == TvPlayerPhase.Error) {
                                            playerSession.ui.error ?: "源暂不可用，请重试或换台"
                                        } else { null },
                                        onRetry = playerSession::retry,
                                        onOpenSearch = { activeScreen = TvStartScreen.LiveSearch },)
                                }
                                TvStartScreen.LiveSearch -> {
                                    LaunchedEffect(Unit) {
                                        if (liveCatalog == null) {
                                            runCatching { IptvLiveCatalogSource(applicationContext).load() }.onSuccess { liveCatalog = it }.onFailure {
                                                    Log.w(TAG, "TVLIVESEARCH_LOAD_FAIL err=${it.message}")
                                                }
                                        }
                                    }
                                    TvLiveSearchScreen(
                                        channels = liveCatalog?.channels.orEmpty(),
                                        onSelect = { channel -> val cursor = liveCatalog?.channels?.indexOfFirst { it.id == channel.id }?.coerceAtLeast(0) ?: 0
                                            overlayCategoryIndex = 0
                                            fullscreenState = fullscreenState.copy(fullscreenOpen = true, currentChannelId = channel.id, overlayCursor = cursor)
                                            Log.i(TAG, "TVLIVESEARCH_PICK channel=${channel.id} number=${channel.number}")
                                            openLiveChannel(playerSession, channel.appliedManual(liveManualSourceUrls[channel.id]))
                                            activeScreen = TvStartScreen.LiveFullscreen
                                        },
                                        onBack = { activeScreen = TvStartScreen.LiveFullscreen },
                                        modifier = Modifier.fillMaxSize(),)
                                }
                                TvStartScreen.Epg -> {
                                    val epgStore = remember { EpgIndexStore(applicationContext) }
                                    val epgProgramsRepo = remember { EpgProgramRepository(applicationContext) }
                                    var epgSnapshot by remember { mutableStateOf(epgStore.load()) }
                                    var epgDate by remember { mutableStateOf(epgSnapshot?.let(::defaultEpgDate).orEmpty()) }
                                    var epgProgrammes by remember { mutableStateOf<Map<String, List<Triple<Long, Long, String>>>>(emptyMap()) }
                                    var epgLoading by remember { mutableStateOf(false) }
                                    var epgLoadedDate by remember { mutableStateOf("") }
                                    var epgNowMs by remember { mutableStateOf(System.currentTimeMillis()) }
                                    LaunchedEffect(Unit) {
                                        while (true) { epgNowMs = System.currentTimeMillis(); delay(30_000L) }
                                    }
                                    LaunchedEffect(epgStore) {
                                        val loaded = withContext(Dispatchers.IO) { EpgLoader().load(SourceContract.DEFAULT_IPTV.epgUrl) }
                                        loaded.getOrNull()?.let {
                                            epgStore.save(it)
                                            epgSnapshot = epgStore.load()
                                            if (epgDate.isBlank()) { epgDate = defaultEpgDate(it) }
                                        }
                                        var waited = 0
                                        while (epgSnapshot == null && waited < 30_000) {
                                            delay(2_000)
                                            waited += 2_000
                                            epgSnapshot = epgStore.load()
                                        }
                                    }
                                    LaunchedEffect(epgSnapshot, epgDate) {
                                        val index = epgSnapshot ?: return@LaunchedEffect
                                        val date = epgDate.takeIf { it in index.dates } ?: defaultEpgDate(index)
                                        if (date.isBlank()) return@LaunchedEffect
                                        if (date != epgDate) { epgDate = date; return@LaunchedEffect }
                                        epgLoading = true
                                        if (epgLoadedDate != date) { epgProgrammes = emptyMap() }
                                        val timezone = index.timezone.takeIf { it.isNotBlank() } ?: "Asia/Shanghai"
                                        val schedules = withContext(Dispatchers.IO) {
                                            runCatching {
                                                epgProgramsRepo.loadDay(
                                                    indexUrl = SourceContract.DEFAULT_IPTV.epgUrl,
                                                    epgIds = index.channels.map { it.id },
                                                    date = date,
                                                    timezone = timezone,)
                                            }.getOrNull().orEmpty()
                                        }
                                        val byChannel = schedules.mapValues { (_, schedule) -> EpgProgramGuide.toTriples(schedule.programs)
                                        }.filterValues { it.isNotEmpty() }
                                        epgProgrammes = byChannel
                                        epgLoadedDate = date
                                        epgLoading = false
                                        Log.i(TAG, "TVGUIDE_PROGRAMS date=$date channels=${index.channels.size}" + " loaded=${byChannel.size}")
                                    }
                                    TvEpgGridScreen(
                                        index = epgSnapshot,
                                        currentChannel = liveCatalog?.channels?.firstOrNull { it.id == fullscreenState.currentChannelId }?.epgChannelId,
                                        channelNumbers = liveCatalog?.channels.orEmpty().mapIndexedNotNull { i, channel ->
                                            channel.epgChannelId?.let { it to (i + 1) }
                                        }.toMap(),
                                        onTune = { id ->
                                            val list = liveCatalog?.channels.orEmpty()
                                            val cursor = list.indexOfFirst { it.epgChannelId == id }
                                            if (cursor >= 0) {
                                                val channel = list[cursor]
                                                overlayCategoryIndex = 0
                                                epgReturnScreen = null
                                                if (channel.id != fullscreenState.currentChannelId) {
                                                    openLiveChannel(playerSession, channel.appliedManual(liveManualSourceUrls[channel.id]))
                                                }
                                                fullscreenState = TvLiveFullscreenState(fullscreenOpen = true, currentChannelId = channel.id, overlayCursor = cursor)
                                                activeScreen = TvStartScreen.LiveFullscreen
                                            }
                                        },
                                        programmesByChannel = epgProgrammes,
                                        nowMs = epgNowMs,
                                        backDispatcher = backDispatcher,
                                        onExit = {
                                            val returnTo = epgReturnScreen
                                            if (returnTo != null) {
                                                epgReturnScreen = null
                                                activeScreen = returnTo
                                            } else { finish() }
                                        },
                                        modifier = Modifier.fillMaxSize(),
                                        selectedDate = epgDate.takeIf { it.isNotBlank() },
                                        onDateSelected = { date -> epgDate = date },
                                        loading = epgLoading,)
                                }
                                TvStartScreen.Detail -> TvDetailScreen(
                                    source = detailSource,
                                    request = detailRequest,
                                    backDispatcher = backDispatcher,
                                    onExit = {
                                        val returnTo = detailReturnScreen
                                        detailReturnScreen = null
                                        if (returnTo != null) activeScreen = returnTo else finish()
                                    },
                                    onPlayEpisode = { content, episode ->
                                        Log.i(TAG, "TVDETAIL_PLAY title=${content.title} ep=${episode.index}" + " source=${content.selectedSourceId ?: "-"}")
                                        playerSession.open(content, episode)
                                    },
                                    onOpenRelated = { summary -> detailRequest = summary.toTvDetailRequest()
                                    },
                                    focusEpoch = detailFocusEpoch,
                                    modifier = Modifier.fillMaxSize(),)
                            }
                            if (!fullscreenState.fullscreenOpen) {
                            TvPlayerOverlay(
                                state = playerSession.ui,
                                player = playerSession.exoPlayer,
                                onBack = {
                                    val action = playerSession.dispatchBack()
                                    if (action == TvPlayerBackAction.ExitPlayer) { detailFocusEpoch += 1 }
                                    action
                                },
                                onShowControls = playerSession::showControls,
                                onHideControls = playerSession::hideControls,
                                onTogglePlayPause = playerSession::togglePlayPause,
                                onToggleDrawer = playerSession::toggleDrawer,
                                onSelectEpisode = playerSession::selectEpisode,
                                onSeekTo = playerSession::seekTo,
                                onRetry = playerSession::retry,
                                onTick = playerSession::refreshPosition,
                                onSwitchSource = playerSession::switchSource,
                                onToggleAutoNext = playerSession::toggleAutoNext,
                                onPlayNextNow = playerSession::playNextNow,
                                onCancelAutoNext = playerSession::cancelAutoNext,)
                            }
                            if (tvExitToastVisible) {
                                Box(
                                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = TvDimens.SpaceXxl)
                                        .clip(TvShapes.Pill)
                                        .background(TvPalette.CinemaGlass)
                                        .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, TvShapes.Pill)
                                        .padding(horizontal = TvDimens.SpaceXl, vertical = TvDimens.SpaceM),
                                ) {
                                    Text(text = "再按一次返回键退出浮光", style = TvType.Label, color = TvPalette.OnSurface)
                                }
                            }
                            if (needConsent) {
                                TvConsentGate(
                                    maxWidth = dimens.consentCardMaxWidth,
                                    onAgree = { scope.launch { consentStore?.grantConsent() } },
                                    onDecline = { finish() },
                                )
                            } else {
                                TvUpdateOverlay(
                                    state = updateState,
                                    maxWidth = dimens.consentCardMaxWidth,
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
            }
        }
    }
    private fun detailRequestFrom(intent: Intent?): TvDetailRequest {
        val title = intent?.getStringExtra(EXTRA_DETAIL_TITLE)?.trim().orEmpty()
        if (title.isEmpty()) return TvDetailRequest.demo()
        val key = intent?.getStringExtra(EXTRA_DETAIL_KEY)?.trim().orEmpty().ifEmpty { title }
        val type = MediaType.fromWire(intent?.getStringExtra(EXTRA_DETAIL_TYPE)) ?: MediaType.TV
        return TvDetailRequest(stableKey = key, title = title, mediaType = type)
    }
    private fun specSummary(spec: TvSizeSpec, dimens: TvDimens.Scaled): String {
        return "columns=${spec.gridColumns} rowCards=${spec.rowVisibleCards} " + "fontFloor=${spec.minFontSp}sp fontScale=${spec.minFontScale} " +
            "scale=${dimens.scale} " + "safe=${dimens.safeHorizontal.value.toInt()}x" +
            "${dimens.safeVertical.value.toInt()}dp(min ${dimens.safeHorizontalMin.value.toInt()}dp) " + "posterAspect=${spec.posterAspectRatio}"
    }
    private enum class TvStartScreen { Home, LiveFullscreen, LiveSearch, Detail, Epg, Browse, Settings, MoreSettings, Agreement, Feedback, Sources, Music }
    private fun TvLiveChannel.appliedManual(manualUrl: String?): TvLiveChannel = copy(
            manualSourceUrl = manualUrl?.takeIf { url ->
                streams.any { it.url == url }
            },)
    private fun openLiveChannel(session: TvPlayerSession, channel: TvLiveChannel) {
        val request = TvLivePlayAdapter.requestOf(channel)
        Log.i(TAG, "TVFULL_OPEN channel=${channel.id} num=${channel.number}" + " canPlay=${request.canPlay} url_len=${request.episode?.playUrl?.length ?: 0}")
        session.openLive(request)
    }
    private companion object {
        const val TAG = "FanqieTv"
        const val EXTRA_START_SCREEN = "tv_screen"
        const val SCREEN_LIVE = "live"
        const val SCREEN_DETAIL = "detail"
        const val SCREEN_EPG = "epg"
        const val SCREEN_MUSIC = "music"
        const val EXTRA_DETAIL_TITLE = "tv_detail_title"
        const val EXTRA_DETAIL_KEY = "tv_detail_key"
        const val EXTRA_DETAIL_TYPE = "tv_detail_type"
    }
}
private fun defaultEpgDate(index: EpgIndexParser.Index): String {
    val today = EpgGuideLogic.today(index.timezone)
    return if (today in index.dates) today else index.dates.firstOrNull().orEmpty()
}
private open class DelegatingWindowCallback(private val base: Window.Callback) : Window.Callback by base {
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = base.dispatchKeyEvent(event)
}

@Composable
private fun TvConsentGate(maxWidth: androidx.compose.ui.unit.Dp, onAgree: () -> Unit, onDecline: () -> Unit) {
    var cursor by remember { mutableStateOf(0) }
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
    Box(
        modifier = Modifier.fillMaxSize().background(TvPalette.PlayerDrawerScrim)
            .focusRequester(requester).focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (tvKeyActionOf(event.key)) {
                    TvKeyAction.DpadLeft -> { cursor = 0; true }
                    TvKeyAction.DpadRight -> { cursor = 1; true }
                    TvKeyAction.Confirm -> { if (cursor == 0) onAgree() else onDecline(); true }
                    TvKeyAction.Back -> { onDecline(); true }
                    else -> true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = maxWidth).clip(TvShapes.Panel)
                .background(TvPalette.CinemaGlass)
                .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, TvShapes.Panel)
                .padding(TvDimens.SpaceXl),
        ) {
            Text(text = stringResource(R.string.agreement_dialog_title), style = TvType.PageTitle, color = TvPalette.OnSurface)
            Spacer(Modifier.height(TvDimens.SpaceM))
            Text(text = stringResource(R.string.agreement_dialog_body), style = TvType.Body, color = TvPalette.OnSurfaceVariant)
            Spacer(Modifier.height(TvDimens.SpaceXl))
            Row(horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceM)) {
                Box(
                    modifier = Modifier.weight(1f).height(TvDimens.ControlHeight).tvFocusRing(cursor == 0).clip(TvShapes.Control)
                        .background(if (cursor == 0) TvPalette.Primary else TvPalette.Surface2),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.agreement_agree),
                        style = TvType.Label,
                        color = if (cursor == 0) TvPalette.OnPrimary else TvPalette.OnSurface,
                    )
                }
                Box(
                    modifier = Modifier.weight(1f).height(TvDimens.ControlHeight).tvFocusRing(cursor == 1).clip(TvShapes.Control)
                        .background(if (cursor == 1) TvPalette.Primary else TvPalette.Surface2),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.agreement_decline),
                        style = TvType.Label,
                        color = if (cursor == 1) TvPalette.OnPrimary else TvPalette.OnSurfaceVariant,
                    )
                }
            }
        }
    }
}
