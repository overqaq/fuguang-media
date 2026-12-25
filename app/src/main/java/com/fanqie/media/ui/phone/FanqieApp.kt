package com.fanqie.media.ui.phone
import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.*
import androidx.compose.ui.platform.*
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.res.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.exoplayer.ExoPlayer
import com.fanqie.media.R
import com.fanqie.media.core.ColdStartTrace
import com.fanqie.media.iptv.*
import com.fanqie.media.ui.theme.*
import com.fanqie.media.manga.*
import com.fanqie.media.music.*
import com.fanqie.media.vod.*
enum class FanqieTab(@StringRes val labelRes: Int, @DrawableRes val iconRes: Int, @StringRes val titleRes: Int, @StringRes val subtitleRes: Int) {
    LIVE(R.string.tab_live, R.drawable.ic_tab_live, R.string.tab_live, R.string.subtitle_live),
    MOVIE(R.string.tab_movie, R.drawable.ic_tab_movie, R.string.tab_movie, R.string.placeholder_movie),
    SERIES(R.string.tab_series, R.drawable.ic_tab_series, R.string.tab_series, R.string.placeholder_series),
    ANIME(R.string.tab_anime, R.drawable.ic_tab_movie, R.string.tab_anime, R.string.placeholder_anime),
    SHORTDRAMA(R.string.tab_short_drama, R.drawable.ic_tab_movie, R.string.tab_short_drama, R.string.placeholder_short_drama),
    MUSIC(R.string.tab_music, R.drawable.ic_tab_music, R.string.tab_music, R.string.placeholder_music),
    MANGA(R.string.tab_manga, R.drawable.ic_tab_manga, R.string.tab_manga, R.string.placeholder_manga),
    JAV(R.string.tab_jav, R.drawable.ic_tab_jav, R.string.tab_jav, R.string.placeholder_jav),
    PROFILE(R.string.tab_profile, R.drawable.ic_tab_profile, R.string.tab_profile, R.string.placeholder_profile),
}
data class VodActions(
    val ensureHome: (MediaType) -> Unit = {},
    val refreshHome: (MediaType) -> Unit = {},
    val openBrowse: (MediaType, String?) -> Unit = { _, _ -> },
    val selectType: (Int?) -> Unit = {},
    val selectYear: (Int?) -> Unit = {},
    val selectArea: (String?) -> Unit = {},
    val selectSort: (String) -> Unit = {},
    val selectLang: (String?) -> Unit = {},
    val selectMediaState: (String?) -> Unit = {},
    val loadMore: () -> Unit = {},
    val retryBrowse: () -> Unit = {},
    val clearBrowseFilters: () -> Unit = {},
    val search: (String) -> Unit = {},
    val retrySearch: () -> Unit = {},
    val toggleSource: (String, Boolean) -> Unit = { _, _ -> },
    val play: (MediaSummary) -> Unit = {},
    val retryPlay: () -> Unit = {},
    val closePlay: () -> Unit = {},
    val openDetail: (MediaSummary) -> Unit = {},
    val closeDetail: () -> Unit = {},
    val playDetail: () -> Unit = {},
    val retryDetail: () -> Unit = {},
    val toggleIntro: () -> Unit = {},
    val toggleFavorite: () -> Unit = {},
    val selectDetailSource: (String) -> Unit = {},
    val toggleAdMark: (String) -> Unit = {},
    val selectDetailEpisode: (Int) -> Unit = {},
    val switchPlaySource: () -> Unit = {},
    val togglePlayDrawer: () -> Unit = {},
    val selectPlayEpisode: (Int) -> Unit = {},
    val playNextNow: () -> Unit = {},
    val cancelAutoNext: () -> Unit = {},
    val setAutoNextEnabled: (Boolean) -> Unit = {},
    val refreshProfile: () -> Unit = {},
    val playHistory: (VodHistoryUi) -> Unit = {},
    val playFavorite: (VodFavoriteUi) -> Unit = {},
    val moveFavorite: (VodFavoriteUi, Int) -> Unit = { _, _ -> },
    val removeFavorite: (VodFavoriteUi) -> Unit = {},
    val removeHistory: (VodHistoryUi) -> Unit = {},
    val clearHistory: () -> Unit = {},)
data class MangaActions(
    val ensureHome: () -> Unit = {},
    val refreshHome: () -> Unit = {},
    val openBrowse: () -> Unit = {},
    val selectTag: (String?) -> Unit = {},
    val selectOrdering: (String) -> Unit = {},
    val loadMore: () -> Unit = {},
    val retryBrowse: () -> Unit = {},
    val search: (String) -> Unit = {},
    val retrySearch: () -> Unit = {},
    val openDetail: (MangaSummary) -> Unit = {},
    val openDetailRef: (MangaRef) -> Unit = {},
    val resumeReading: (MangaRef) -> Unit = {},
    val retryDetail: () -> Unit = {},
    val closeDetail: () -> Unit = {},
    val toggleIntro: () -> Unit = {},
    val toggleShelf: () -> Unit = {},
    val openReader: (Int?) -> Unit = {},
    val closeReader: () -> Unit = {},
    val selectChapter: (Int) -> Unit = {},
    val previousChapter: () -> Unit = {},
    val nextChapter: () -> Unit = {},
    val onPageSeen: (Int) -> Unit = {},
    val setMode: (com.fanqie.media.manga.MangaReadingMode) -> Unit = {},
    val toggleChrome: () -> Unit = {},
    val togglePageNumber: () -> Unit = {},
    val toggleKeepScreenOn: () -> Unit = {},
    val toggleDarkPage: () -> Unit = {},
    val retryReader: () -> Unit = {},
    val refreshShelf: () -> Unit = {},
    val removeFromShelf: (MangaRef) -> Unit = {},
    val clearHistory: () -> Unit = {},)
@Composable fun FanqieApp(
    state: IptvUiState,
    player: ExoPlayer?,
    secondaryPlayer: ExoPlayer? = null,
    raceVisible: Boolean = false,
    onChannelClick: (IptvChannel) -> Unit,
    onChannelFocus: (IptvChannel) -> Unit = {},
    onUserInput: () -> Unit = {},
    onSelectSource: (IptvChannel, StreamUrl?) -> Unit = { _, _ -> },
    onToggleFavorite: (IptvChannel) -> Unit = {},
    onEpgDateSelect: (String) -> Unit = {},
    onLiveLeave: () -> Unit = {},
    onLiveReenter: () -> Unit = {},
    onLiveShortcut: (IptvChannel) -> Unit = onChannelClick,
    onPauseVod: () -> Unit = {},
    vodState: VodPoolState = VodPoolState(),
    onTripVodBreaker: (String) -> Unit = {},
    vodUi: VodUiState = VodUiState(),
    vodPlay: VodPlayUi = VodPlayUi(),
    vodDetail: VodDetailUi = VodDetailUi(),
    vodProfile: VodProfileUi = VodProfileUi(),
    vodActions: VodActions = VodActions(),
    musicUi: MusicUiState = MusicUiState(),
    musicActions: MusicActions = MusicActions(),
    musicSourceRows: List<com.fanqie.media.music.MusicSourceRow> = emptyList(),
    mangaUi: MangaUiState = MangaUiState(),
    mangaActions: MangaActions = MangaActions(),
    crowdReportEnabled: Boolean = true,
    onCrowdReportChange: (Boolean) -> Unit = {},
    enabledTabs: Set<FanqieTab> = FanqieTab.entries.toSet(),
    onModuleChange: (FanqieTab, Boolean) -> Unit = { _, _ -> },
    entryTab: FanqieTab? = null,
    onEntryChange: (FanqieTab?) -> Unit = {},
    inPipMode: Boolean = false,
    pipSupported: Boolean = false,
    onEnterPip: (Boolean) -> Unit = {},
    onLiveFullscreenChanged: (Boolean) -> Unit = {},
    updateState: com.fanqie.media.update.AppUpdateUiState = com.fanqie.media.update.AppUpdateUiState.Idle,
    onCheckUpdate: () -> Unit = {},) {
    val initial = ModulePlan.landing(enabledTabs, entryTab)
    var selectedTab by rememberSaveable { mutableStateOf(initial.name) }
    var hub by rememberSaveable { mutableStateOf(if (selectedTab == FanqieTab.PROFILE.name) Hub.Home else Hub.Sections) }
    val openHub: (Hub) -> Unit = { hub = it; selectedTab = FanqieTab.PROFILE.name }
    val pageStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var librarySearchOpen by rememberSaveable { mutableStateOf(false) }
    var openMusicFavorites by rememberSaveable { mutableStateOf(false) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var vodBrowseOpen by rememberSaveable { mutableStateOf(false) }
    var vodSearchOpen by rememberSaveable { mutableStateOf(false) }
    var vodSourcesOpen by rememberSaveable { mutableStateOf(false) }
    var musicPlayerOpen by rememberSaveable { mutableStateOf(false) }
    var musicSearchOpen by rememberSaveable { mutableStateOf(false) }
    var musicSourcesOpen by rememberSaveable { mutableStateOf(false) }
    var mangaBrowseOpen by rememberSaveable { mutableStateOf(false) }
    var mangaSearchOpen by rememberSaveable { mutableStateOf(false) }
    var mangaShelfOpen by rememberSaveable { mutableStateOf(false) }
    var mangaDetailReversed by rememberSaveable { mutableStateOf(true) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var agreementOpen by rememberSaveable { mutableStateOf(false) }
    var feedbackOpen by rememberSaveable { mutableStateOf(false) }
    var liveFullscreen by rememberSaveable { mutableStateOf(false) }
    val tab = FanqieTab.valueOf(selectedTab)
    val mangaReaderActive = mangaUi.reader.active
    val mangaDetailActive = mangaUi.detail.active
    val visibleTabs = remember(enabledTabs) { ModulePlan.visible(enabledTabs) }
    val barVisible = !liveFullscreen && !inPipMode && ModulePlan.showBottomBar(enabledTabs)
    val rail = barVisible && LocalConfiguration.current.screenWidthDp >= 720
    val inHub = tab == FanqieTab.PROFILE && hub != Hub.Profile
    LaunchedEffect(liveFullscreen) { onLiveFullscreenChanged(liveFullscreen) }
    LaunchedEffect(enabledTabs) {
        if (tab !in visibleTabs || !ModulePlan.canRest(enabledTabs, tab)) { openHub(Hub.Home) }
    }
    val noModalOpen = !vodDetail.active && !vodPlay.active && !searchOpen && !librarySearchOpen && !vodBrowseOpen &&
        !vodSearchOpen && !vodSourcesOpen && !musicPlayerOpen && !musicSearchOpen && !musicSourcesOpen && !settingsOpen && !agreementOpen && !feedbackOpen && !mangaBrowseOpen && !mangaSearchOpen && !mangaShelfOpen &&
        !mangaDetailActive && !mangaReaderActive
    val atRootHome = barVisible && tab == FanqieTab.PROFILE && hub == Hub.Home && noModalOpen
    val exitGuard = remember { com.fanqie.media.ui.ExitBackGuard() }
    var exitToastVisible by remember { mutableStateOf(false) }
    val hostActivity = LocalContext.current as? Activity
    LaunchedEffect(exitToastVisible) {
        if (exitToastVisible) {
            kotlinx.coroutines.delay(com.fanqie.media.ui.ExitBackGuard.DEFAULT_WINDOW_MS)
            exitToastVisible = false
        }
    }
    BackHandler(enabled = barVisible && (tab != FanqieTab.PROFILE || hub != Hub.Home) && noModalOpen) {
        openHub(if (tab != FanqieTab.PROFILE) hub else Hub.Home)
    }
    BackHandler(enabled = atRootHome) {
        if (exitGuard.onBackPressed()) {
            exitToastVisible = false
            hostActivity?.finish()
        } else {
            exitToastVisible = true
        }
    }
    LaunchedEffect(tab, hub, enabledTabs, vodPlay.active, vodDetail.active) {
        if (tab == FanqieTab.PROFILE && !vodPlay.active && !vodDetail.active) {
            vodActions.refreshProfile()
            if (FanqieTab.MOVIE in enabledTabs) vodActions.ensureHome(MediaType.MOVIE)
            if (FanqieTab.SERIES in enabledTabs) vodActions.ensureHome(MediaType.TV)
            if (FanqieTab.ANIME in enabledTabs) vodActions.ensureHome(MediaType.ANIME)
            if (FanqieTab.SHORTDRAMA in enabledTabs) vodActions.ensureHome(MediaType.SHORT)
        }
    }
    LaunchedEffect(tab) {
        ColdStartTrace.mark("tab", "name=${tab.name}")
        if (tab != FanqieTab.LIVE) liveFullscreen = false
        when (tab) {
            FanqieTab.MOVIE -> vodActions.ensureHome(MediaType.MOVIE)
            FanqieTab.SERIES -> vodActions.ensureHome(MediaType.TV)
            FanqieTab.ANIME -> vodActions.ensureHome(MediaType.ANIME)
            FanqieTab.SHORTDRAMA -> vodActions.ensureHome(MediaType.SHORT)
            FanqieTab.MANGA -> mangaActions.ensureHome()
            FanqieTab.PROFILE -> Unit
            else -> Unit
        }
    }
    LaunchedEffect(tab, vodPlay.active, vodDetail.active) {
        if (vodPlay.active) return@LaunchedEffect
        val gone = tab != FanqieTab.LIVE || vodDetail.active
        if (gone) onLiveLeave() else onLiveReenter()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (vodPlay.active) onPauseVod() else onLiveLeave() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { if (!vodPlay.active && tab == FanqieTab.LIVE) onLiveReenter() }
    VodLandscapeWhile(vodPlay.active && !vodPlay.portrait && LocalConfiguration.current.smallestScreenWidthDp < 600)
    BackHandler(enabled = librarySearchOpen) { librarySearchOpen = false }
    BackHandler(enabled = searchOpen && !vodPlay.active) { searchOpen = false }
    BackHandler(enabled = vodSearchOpen && !vodPlay.active) { vodSearchOpen = false }
    BackHandler(enabled = vodBrowseOpen && !vodSearchOpen && !vodPlay.active) { vodBrowseOpen = false }
    BackHandler(enabled = vodSourcesOpen && !vodPlay.active && !vodDetail.active) { vodSourcesOpen = false }
    BackHandler(enabled = musicSearchOpen && !musicPlayerOpen) { musicSearchOpen = false }
    BackHandler(enabled = musicSourcesOpen && !musicSearchOpen) { musicSourcesOpen = false }
    BackHandler(enabled = musicPlayerOpen && !musicSourcesOpen) { musicPlayerOpen = false }
    val musicArtistOnTop = musicUi.artistPage != null && (musicUi.albumPage == null || musicUi.artistTop)
    val musicAlbumOnTop = musicUi.albumPage != null && (musicUi.artistPage == null || !musicUi.artistTop)
    BackHandler(enabled = musicAlbumOnTop && !musicPlayerOpen) { musicActions.onCloseAlbum() }
    BackHandler(enabled = musicArtistOnTop && !musicPlayerOpen) { musicActions.onCloseArtist() }
    BackHandler(enabled = mangaReaderActive) { mangaActions.closeReader() }
    BackHandler(enabled = mangaDetailActive && !mangaReaderActive) { mangaActions.closeDetail() }
    BackHandler(enabled = mangaSearchOpen && !mangaReaderActive && !mangaDetailActive) { mangaSearchOpen = false }
    BackHandler(enabled = mangaBrowseOpen && !mangaSearchOpen && !mangaReaderActive && !mangaDetailActive) { mangaBrowseOpen = false }
    BackHandler(enabled = mangaShelfOpen && !mangaBrowseOpen && !mangaSearchOpen && !mangaReaderActive && !mangaDetailActive) { mangaShelfOpen = false }
    BackHandler(enabled = settingsOpen && !agreementOpen && !feedbackOpen) { settingsOpen = false }
    BackHandler(enabled = agreementOpen) { agreementOpen = false }
    BackHandler(enabled = feedbackOpen) { feedbackOpen = false }
    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                Column {
                    if (barVisible && !(tab == FanqieTab.MUSIC && LocalConfiguration.current.smallestScreenWidthDp >= 600) && musicUi.hasPlayback && !musicPlayerOpen && !vodPlay.active && !vodDetail.active) {
                        MusicMiniBar(
                            state = musicUi,
                            onOpen = { musicPlayerOpen = true },
                            onToggle = musicActions.onToggle,
                            onClose = musicActions.onStop,)
                    }
                    if (barVisible && !rail) HubNavigation(if (tab == FanqieTab.PROFILE) hub else Hub.Sections, false, openHub)
                }
            },
        ) { innerPadding ->
            Row(Modifier.fillMaxSize().padding(innerPadding)) {
                if (rail) HubNavigation(if (tab == FanqieTab.PROFILE) hub else Hub.Sections, true, openHub)
                Box(Modifier.weight(1f).fillMaxSize()) {
                    Box(
                        modifier = Modifier.fillMaxSize().then(
                                if (tab == FanqieTab.LIVE) {
                                    Modifier
                                } else {
                                    Modifier.clearAndSetSemantics { }
                                },),) {
                        IptvScreen(
                            state = state,
                            player = if (vodPlay.active) null else player,
                            secondaryPlayer = if (vodPlay.active) null else secondaryPlayer,
                            raceVisible = raceVisible,
                            fullscreen = liveFullscreen,
                            onFullscreenChange = { liveFullscreen = it },
                            onChannelClick = onChannelClick,
                            onSearchClick = { searchOpen = true },
                            onChannelFocus = onChannelFocus,
                            onUserInput = onUserInput,
                            onSelectSource = onSelectSource,
                            onToggleFavorite = onToggleFavorite,
                            onEpgDateSelect = onEpgDateSelect,
                            inPipMode = inPipMode,
                            onEnterPip = if (pipSupported) ({ onEnterPip(false) }) else null,)
                    }
                    val screenKey = if (tab == FanqieTab.PROFILE) hub.name else tab.name
                    pageStates.SaveableStateProvider(screenKey) {
                    when (tab) {
                        FanqieTab.LIVE -> Unit
                        FanqieTab.MOVIE -> VodHomeScreen(
                            home = vodUi.movie,
                            onSearch = { vodSearchOpen = true },
                            onBack = { openHub(hub) },
                            onBrowse = { vodActions.openBrowse(MediaType.MOVIE, null); vodBrowseOpen = true },
                            onMore = { sort -> vodActions.openBrowse(MediaType.MOVIE, sort)
                                vodBrowseOpen = true
                            },
                            onRetry = { vodActions.refreshHome(MediaType.MOVIE) },
                            onPlay = vodActions.openDetail,)
                        FanqieTab.SERIES -> VodHomeScreen(
                            home = vodUi.tv,
                            onSearch = { vodSearchOpen = true },
                            onBack = { openHub(hub) },
                            onBrowse = { vodActions.openBrowse(MediaType.TV, null); vodBrowseOpen = true },
                            onMore = { sort -> vodActions.openBrowse(MediaType.TV, sort)
                                vodBrowseOpen = true
                            },
                            onRetry = { vodActions.refreshHome(MediaType.TV) },
                            onPlay = vodActions.openDetail,)
                        FanqieTab.ANIME -> VodHomeScreen(
                            home = vodUi.anime,
                            onSearch = { vodSearchOpen = true },
                            onBack = { openHub(hub) },
                            onBrowse = { vodActions.openBrowse(MediaType.ANIME, null); vodBrowseOpen = true },
                            onMore = { sort -> vodActions.openBrowse(MediaType.ANIME, sort)
                                vodBrowseOpen = true
                            },
                            onRetry = { vodActions.refreshHome(MediaType.ANIME) },
                            onPlay = vodActions.openDetail,)
                        FanqieTab.SHORTDRAMA -> VodHomeScreen(
                            home = vodUi.shortDrama,
                            onSearch = { vodSearchOpen = true },
                            onBack = { openHub(hub) },
                            onBrowse = { vodActions.openBrowse(MediaType.SHORT, null); vodBrowseOpen = true },
                            onMore = { sort -> vodActions.openBrowse(MediaType.SHORT, sort)
                                vodBrowseOpen = true
                            },
                            onRetry = { vodActions.refreshHome(MediaType.SHORT) },
                            onPlay = vodActions.openDetail,)
                        FanqieTab.MUSIC -> MusicScreen(
                            state = musicUi,
                            actions = musicActions,
                            onOpenSearch = { musicSearchOpen = true },
                            onBack = { openHub(hub) },
                            openFavorites = openMusicFavorites,
                            onFavoritesOpened = { openMusicFavorites = false },
                            onOpenSources = { musicSourcesOpen = true },)
                        FanqieTab.MANGA -> MangaHomeScreen(
                            home = mangaUi.home,
                            onBack = { openHub(hub) },
                            onSearch = { mangaSearchOpen = true },
                            onBrowse = { mangaActions.openBrowse(); mangaBrowseOpen = true },
                            onShelf = { mangaActions.refreshShelf(); mangaShelfOpen = true },
                            onOpen = mangaActions.openDetail,
                            onResume = { mangaActions.resumeReading(it.ref) },
                            onRetry = mangaActions.refreshHome,)
                        FanqieTab.JAV -> PlaceholderScreen(
                            tab = tab,
                            onGoLive = { selectedTab = FanqieTab.LIVE.name },)
                        FanqieTab.PROFILE -> if (inHub) {
                            androidx.compose.runtime.key(hub) {
                                AggregateHome(
                                    hub, visibleTabs.filter { it != FanqieTab.PROFILE }, vodUi, vodProfile, vodActions,
                                    active = !vodDetail.active && !vodPlay.active, live = state,
                                    onChannel = { selectedTab = FanqieTab.LIVE.name; onLiveShortcut(it) },
                                    onModule = { selectedTab = it.name }, onHub = openHub,
                                    settings = { settingsOpen = true }, search = { librarySearchOpen = true },)
                            }
                        } else VodProfileScreen(
                            state = vodProfile,
                            onOpenHistory = vodActions.playHistory,
                            onRemoveHistory = vodActions.removeHistory,
                            onClearHistory = vodActions.clearHistory,
                            onOpenFavorite = vodActions.playFavorite,
                            onMoveFavorite = vodActions.moveFavorite,
                            onRemoveFavorite = vodActions.removeFavorite,
                            onOpenSources = { vodSourcesOpen = true },
                            onShelf = if (FanqieTab.MANGA in enabledTabs) ({ mangaActions.refreshShelf(); mangaShelfOpen = true }) else null,
                            onSongs = if (FanqieTab.MUSIC in enabledTabs) ({ openMusicFavorites = true; selectedTab = FanqieTab.MUSIC.name }) else null,
                            onDiscover = { openHub(Hub.Sections) },
                            onOpenSettings = { settingsOpen = true },)
                    }
                    }
                }
            }
        }
        if (!barVisible && tab != FanqieTab.PROFILE && !settingsOpen && !agreementOpen && !searchOpen && !vodPlay.active && !vodDetail.active) {
            IconButton(
                onClick = { settingsOpen = true },
                modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = Space.s, end = Space.xxxl),
            ) { Icon(imageVector = Icons.Rounded.Settings, contentDescription = stringResource(R.string.settings_entry), tint = FanqieColors.OnSurface) }
        }
        AnimatedVisibility(
            visible = librarySearchOpen,
            enter = fadeIn(tween(DesignTokens.Motion.SHORT_MS)),
            exit = fadeOut(tween(DesignTokens.Motion.SHORT_MS)),
        ) {
            LibrarySearch(enabledTabs, state.channels, vodUi.search, mangaUi.search, musicUi,
                vodActions, mangaActions, musicActions,
                onBack = { librarySearchOpen = false },
                onLive = { channel ->
                    librarySearchOpen = false
                    selectedTab = FanqieTab.LIVE.name
                    onLiveShortcut(channel)
                },
                onPlayer = { musicPlayerOpen = true })
        }
        if (vodBrowseOpen) {
            VodBrowseScreen(
                state = vodUi.browse,
                onBack = { vodBrowseOpen = false },
                onType = vodActions.selectType,
                onYear = vodActions.selectYear,
                onArea = vodActions.selectArea,
                onLang = vodActions.selectLang,
                onMediaState = vodActions.selectMediaState,
                onSort = vodActions.selectSort,
                onLoadMore = vodActions.loadMore,
                onRetry = vodActions.retryBrowse,
                onClearFilters = vodActions.clearBrowseFilters,
                onPlay = vodActions.openDetail,)
        }
        if (vodSearchOpen) {
            VodSearchScreen(
                state = vodUi.search,
                onBack = { vodSearchOpen = false },
                onSearch = vodActions.search,
                onRetry = vodActions.retrySearch,
                onPlay = vodActions.openDetail,)
        }
        if (vodSourcesOpen) {
            VodSourceListScreen(
                state = vodState,
                onTripBreaker = onTripVodBreaker,
                onToggleSource = vodActions.toggleSource,
                onBack = { vodSourcesOpen = false },)
        }
        if (musicSourcesOpen) {
            MusicSourceScreen(
                rows = musicSourceRows,
                disabled = musicUi.sourceDisabled,
                lxScripts = musicUi.lxScripts,
                onBack = { musicSourcesOpen = false },
                onToggle = musicActions.onToggleSource,
                onAdd = musicActions.onAddSource,
                onRemove = musicActions.onRemoveSource,
                onLxToggle = musicActions.onLxToggle,
                onLxRemove = musicActions.onLxRemove,
                onLxAdd = musicActions.onLxAdd,)
        }
        if (musicSearchOpen) {
            MusicSearchScreen(
                onToggleFavorite = musicActions.onToggleFavorite,
                state = musicUi,
                onBack = { musicSearchOpen = false },
                onSearch = musicActions.onSearch,
                onPlay = { tracks, index -> musicActions.onPlay(tracks, index)
                    musicPlayerOpen = true
                },
                onOpenArtist = musicActions.onOpenArtist,
                onOpenAlbum = musicActions.onOpenAlbum,
                onOpenPlayer = { musicPlayerOpen = true },
                onTogglePlay = musicActions.onToggle,
                onStop = musicActions.onStop,)
        }
        if (musicUi.artistTop) {
            if (musicUi.albumPage != null) {
                MusicAlbumScreen(state = musicUi, actions = musicActions, onOpenPlayer = { musicPlayerOpen = true })
            }
            if (musicUi.artistPage != null) {
                MusicArtistScreen(state = musicUi, actions = musicActions, onOpenPlayer = { musicPlayerOpen = true })
            }
        } else {
            if (musicUi.artistPage != null) {
                MusicArtistScreen(state = musicUi, actions = musicActions, onOpenPlayer = { musicPlayerOpen = true })
            }
            if (musicUi.albumPage != null) {
                MusicAlbumScreen(state = musicUi, actions = musicActions, onOpenPlayer = { musicPlayerOpen = true })
            }
        }
        if (musicPlayerOpen && musicUi.hasPlayback) {
            MusicPlayerScreen(
                state = musicUi,
                actions = musicActions.copy(
                    onClose = { musicPlayerOpen = false; musicActions.onClose() },),)
        }
        if (mangaBrowseOpen) {
            MangaBrowseScreen(
                state = mangaUi.browse,
                onBack = { mangaBrowseOpen = false },
                onSelectTag = mangaActions.selectTag,
                onSelectOrdering = mangaActions.selectOrdering,
                onLoadMore = mangaActions.loadMore,
                onRetry = mangaActions.retryBrowse,
                onClear = mangaActions.openBrowse,
                onOpen = mangaActions.openDetail,)
        }
        if (mangaSearchOpen) {
            MangaSearchScreen(
                state = mangaUi.search,
                onBack = { mangaSearchOpen = false },
                onSearch = mangaActions.search,
                onRetry = mangaActions.retrySearch,
                onOpen = mangaActions.openDetail,)
        }
        if (mangaShelfOpen) {
            MangaShelfScreen(
                state = mangaUi.shelf,
                onBack = { mangaShelfOpen = false },
                onOpen = { mangaActions.openDetailRef(it) },
                onResume = { item -> if (item.readAt > 0L) mangaActions.resumeReading(item.ref) else mangaActions.openDetailRef(item.ref) },
                onRemove = mangaActions.removeFromShelf,
                onClearHistory = mangaActions.clearHistory,)
        }
        if (mangaDetailActive) {
            MangaDetailScreen(
                state = mangaUi.detail,
                onBack = mangaActions.closeDetail,
                onToggleShelf = mangaActions.toggleShelf,
                onToggleIntro = mangaActions.toggleIntro,
                onRead = { index -> mangaActions.openReader(index) },
                onToggleOrder = { mangaDetailReversed = !mangaDetailReversed },
                orderedReversed = mangaDetailReversed,
                onRetry = mangaActions.retryDetail,)
        }
        if (mangaReaderActive) {
            MangaReaderScreen(
                state = mangaUi.reader, onBack = mangaActions.closeReader, onPageSeen = mangaActions.onPageSeen,
                onSelectChapter = mangaActions.selectChapter, onPreviousChapter = mangaActions.previousChapter,
                onNextChapter = mangaActions.nextChapter, onSetMode = mangaActions.setMode, onToggleChrome = mangaActions.toggleChrome,
                onTogglePageNumber = mangaActions.togglePageNumber, onToggleKeepScreenOn = mangaActions.toggleKeepScreenOn,
                onToggleDarkPage = mangaActions.toggleDarkPage, onToggleShelf = mangaActions.toggleShelf, onRetry = mangaActions.retryReader)
        }
        AnimatedVisibility(
            visible = settingsOpen,
            enter = fadeIn(tween(DesignTokens.Motion.SHORT_MS)),
            exit = fadeOut(tween(DesignTokens.Motion.SHORT_MS)),
        ) {
            SettingsScreen(
                crowdReportEnabled = crowdReportEnabled,
                onCrowdReportChange = onCrowdReportChange,
                onOpenAgreement = { agreementOpen = true },
                onBack = { settingsOpen = false },
                enabledTabs = enabledTabs,
                onModuleChange = onModuleChange,
                entryTab = entryTab,
                onEntryChange = onEntryChange,
                updateState = updateState,
                onCheckUpdate = onCheckUpdate,
                onOpenFeedback = { feedbackOpen = true },)
        }
        if (agreementOpen) {
            AgreementScreen(onBack = { agreementOpen = false })
        }
        AnimatedVisibility(
            visible = feedbackOpen,
            enter = fadeIn(tween(DesignTokens.Motion.SHORT_MS)),
            exit = fadeOut(tween(DesignTokens.Motion.SHORT_MS)),
        ) {
            FeedbackScreen(onBack = { feedbackOpen = false })
        }
        if (searchOpen) {
            SearchScreen(
                channels = state.channels,
                onClose = { searchOpen = false },
                onPlay = { channel -> onChannelClick(channel)
                    searchOpen = false
                },)
        }
        AnimatedVisibility(
            visible = vodDetail.active,
            enter = fadeIn(tween(DesignTokens.Motion.SHORT_MS)),
            exit = fadeOut(tween(DesignTokens.Motion.SHORT_MS)),
        ) {
            VodDetailScreen(
                state = vodDetail, onBack = vodActions.closeDetail, onPlay = vodActions.playDetail, onRetry = vodActions.retryDetail,
                onToggleIntro = vodActions.toggleIntro, onToggleFavorite = vodActions.toggleFavorite, onSelectSource = vodActions.selectDetailSource,
                onToggleAdMark = vodActions.toggleAdMark, onSelectEpisode = vodActions.selectDetailEpisode)
        }
        AnimatedVisibility(
            visible = vodPlay.active,
            enter = fadeIn(tween(DesignTokens.Motion.SHORT_MS)),
            exit = fadeOut(tween(DesignTokens.Motion.SHORT_MS)),
        ) {
            VodPlayerOverlay(
                state = vodPlay, player = player, onClose = vodActions.closePlay, onRetry = vodActions.retryPlay,
                onSwitchSource = vodActions.switchPlaySource, onToggleDrawer = vodActions.togglePlayDrawer,
                onSelectEpisode = vodActions.selectPlayEpisode, onPlayNextNow = vodActions.playNextNow, onCancelAutoNext = vodActions.cancelAutoNext,
                onAutoNextToggle = vodActions.setAutoNextEnabled,
                inPipMode = inPipMode,
                onEnterPip = if (pipSupported) ({ onEnterPip(vodPlay.portrait) }) else null)
        }
        AnimatedVisibility(
            visible = exitToastVisible,
            enter = fadeIn(tween(DesignTokens.Motion.SHORT_MS)),
            exit = fadeOut(tween(DesignTokens.Motion.SHORT_MS)),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 96.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(50),
                color = FanqieColors.CinemaGlass,
                border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
            ) {
                Text(
                    text = "再按一次返回退出浮光",
                    style = MaterialTheme.typography.labelLarge,
                    color = FanqieColors.OnSurface,
                    modifier = Modifier.padding(horizontal = Space.xl, vertical = Space.s),
                )
            }
        }
    }
}
@Composable private fun VodLandscapeWhile(active: Boolean) {
    val context = LocalContext.current
    DisposableEffect(active) {
        val activity = context as? Activity
        if (activity == null) return@DisposableEffect onDispose { }
        if (active) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE // craft-lint: ignore L004
        } else {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED // craft-lint: ignore L004
        }
        onDispose {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED // craft-lint: ignore L004
        }
    }
}
@Composable private fun PlaceholderScreen(tab: FanqieTab, onGoLive: () -> Unit, onOpenSources: (() -> Unit)? = null) {
    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
        Text(
            text = stringResource(tab.titleRes), modifier = Modifier.padding(horizontal = Space.l, vertical = Space.xl),
            style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
        Column(
            modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = Space.xxl), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Box(modifier = Modifier.size(72.dp).clip(CircleShape).background(FanqieColors.SurfaceContainer), contentAlignment = Alignment.Center) {
                Icon(painter = painterResource(tab.iconRes), contentDescription = null, modifier = Modifier.size(30.dp), tint = FanqieColors.OnSurfaceVariant)
            }
            Spacer(modifier = Modifier.height(Space.l))
            Text(text = stringResource(R.string.coming_soon), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
            Spacer(modifier = Modifier.height(Space.s))
            Text(
                text = stringResource(tab.subtitleRes), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            Spacer(modifier = Modifier.height(Space.l))
            TextButton(onClick = onGoLive) {
                Text(text = stringResource(R.string.go_live), style = MaterialTheme.typography.labelLarge, color = FanqieColors.Primary)
            }
            if (onOpenSources != null) {
                TextButton(onClick = onOpenSources) {
                    Text(text = stringResource(R.string.vod_sources_entry), style = MaterialTheme.typography.labelLarge, color = FanqieColors.OnSurfaceVariant)
                }
            }
        }
    }
}
