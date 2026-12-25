package com.fanqie.media.ui.phone
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.annotation.StringRes
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.fanqie.media.R
import com.fanqie.media.iptv.*
import com.fanqie.media.player.PlayerCinemaPrefs
import com.fanqie.media.player.VideoAspectMode
import com.fanqie.media.ui.theme.*
import kotlinx.coroutines.delay
private const val TAG_FULLSCREEN = "FanqieFullscreen"
@Composable fun IptvScreen(
    state: IptvUiState,
    player: ExoPlayer?,
    fullscreen: Boolean,
    onFullscreenChange: (Boolean) -> Unit,
    onChannelClick: (IptvChannel) -> Unit,
    onSearchClick: () -> Unit,
    onChannelFocus: (IptvChannel) -> Unit = {},
    onUserInput: () -> Unit = {},
    onSelectSource: (IptvChannel, StreamUrl?) -> Unit = { _, _ -> },
    onToggleFavorite: (IptvChannel) -> Unit = {},
    onEpgDateSelect: (String) -> Unit = {},
    secondaryPlayer: ExoPlayer? = null,
    raceVisible: Boolean = false,
    inPipMode: Boolean = false,
    onEnterPip: (() -> Unit)? = null,) {
    val currentOnUserInput by rememberUpdatedState(onUserInput)
    var detailsOpen by remember { mutableStateOf(false) }
    var epgOpen by remember { mutableStateOf(false) }
    var sourceOpen by remember { mutableStateOf(false) }
    var channelDrawerOpen by remember { mutableStateOf(false) }
    var liveLocked by remember { mutableStateOf(false) }
    var liveLockHintVisible by remember { mutableStateOf(false) }
    val appContext = LocalContext.current
    var liveAspect by remember { mutableStateOf(PlayerCinemaPrefs.loadAspect(appContext)) }
    var liveGestureHud by remember { mutableStateOf<GestureHud?>(null) }
    var liveToast by remember { mutableStateOf<String?>(null) }
    var nowClockMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.epgDate, state.epgLoading, state.nowPlaying?.url) {
        while (true) { nowClockMs = System.currentTimeMillis(); delay(30_000L) }
    }
    LaunchedEffect(liveGestureHud) {
        if (liveGestureHud != null) { delay(750L); liveGestureHud = null }
    }
    LaunchedEffect(liveToast) {
        if (liveToast != null) { delay(2_400L); liveToast = null }
    }
    LaunchedEffect(liveLocked, liveLockHintVisible) {
        if (liveLocked && liveLockHintVisible) { delay(2_800L); liveLockHintVisible = false }
    }
    LaunchedEffect(fullscreen) {
        if (!fullscreen) {
            channelDrawerOpen = false
            liveLocked = false
            liveLockHintVisible = false
            resetBrightnessOf(appContext)
        }
    }
    DisposableEffect(Unit) { onDispose { resetBrightnessOf(appContext) } }
    var selectedCategoryName by rememberSaveable { mutableStateOf(ChannelCategory.ALL.name) }
    val selectedCategory = ChannelCategory.valueOf(selectedCategoryName)
    val categories = remember(state.channels, state.favoriteIds) {
        val counts = state.channels.groupingBy { categoryOf(it.group) }.eachCount()
        ChannelCategory.entries.filter {
            it == ChannelCategory.ALL ||
                (it == ChannelCategory.FAVORITES && state.favoriteIds.isNotEmpty()) ||
                (counts[it] ?: 0) > 0
        }
    }
    LaunchedEffect(categories) {
        if (selectedCategory !in categories) selectedCategoryName = ChannelCategory.ALL.name
    }
    val filtered = remember(state.channels, state.favoriteIds, selectedCategory) {
        when (selectedCategory) {
            ChannelCategory.ALL -> state.channels
            ChannelCategory.FAVORITES -> state.channels.filter { it.id in state.favoriteIds }
            else -> state.channels.filter { categoryOf(it.group) == selectedCategory }
        }
    }
    val gridState = rememberSaveable(saver = IptvGridScrollState.Saver) { LazyGridState() }
    val categoryRowState = rememberLazyListState()
    var playerPinnedOpen by rememberSaveable { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(false) }
    var appliedCategory by remember { mutableStateOf(selectedCategory.name) }
    val columns = if (LocalDensity.current.fontScale >= 1.5f) 1 else 2
    val scrolledAway by remember {
        derivedStateOf { gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 24 }
    }
    val wide = !fullscreen && androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 760
    val compact = !wide && scrolledAway && !playerPinnedOpen
    val miniPlayer = compact && !fullscreen
    val playing = rememberIsPlaying(player)
    val playingChannel = state.channels.firstOrNull { it.id == state.nowPlaying?.channelId }
    val epgTimezone = state.epgTimezone.takeIf { it.isNotBlank() } ?: "Asia/Shanghai"
    val playingPrograms = remember(state.epgTodayProgramsByChannel, playingChannel?.id) {
        EpgProgramGuide.fromTriples(state.epgTodayProgramsByChannel[playingChannel?.id].orEmpty())
    }
    val playingNowNext = remember(playingPrograms, nowClockMs) { EpgProgramGuide.nowNext(playingPrograms, nowClockMs) }
    val hasManualSource = playingChannel?.let { channel ->
        state.manualSourceUrls[channel.id]?.let { url ->
            channel.urls.any { it.url == url }
        }
    } == true
    val detailsLabel = stringResource(R.string.playback_details)
    var showSwitchNotice by remember(state.switchNote) { mutableStateOf(state.switchNote != null) }
    val flingGate = remember { FlingMotionGate() }
    var flinging by remember { mutableStateOf(false) }
    LaunchedEffect(selectedCategory) {
        if (appliedCategory != selectedCategory.name) { appliedCategory = selectedCategory.name; gridState.scrollToItem(0) }
    }
    LaunchedEffect(gridState) {
        snapshotFlow { gridState.isScrollInProgress }.collect { scrolling ->
            if (scrolling) {
                if (playerPinnedOpen) {
                    Log.i(
                        MOTION_LOG_TAG,
                        "PLAYER_COLLAPSE source=scroll " + "first_index=${gridState.firstVisibleItemIndex} " + "offset=${gridState.firstVisibleItemScrollOffset} " + "grid=${System.identityHashCode(gridState)}"
                    )
                }
                playerPinnedOpen = false
                while (gridState.isScrollInProgress) { currentOnUserInput(); delay(250L) }
            } else {
                flingGate.onScrollStopped()
                if (flinging) {
                    flinging = false
                    Log.i(
                        MOTION_LOG_TAG,
                        "GRID_FLING active=false enter_anim=true " + "first_index=${gridState.firstVisibleItemIndex} " + "offset=${gridState.firstVisibleItemScrollOffset}"
                    )
                }
            }
        }
    }
    LaunchedEffect(playerPinnedOpen, compact, fullscreen) {
        if (!fullscreen) {
            val durationMs = if (compact) {
                DesignTokens.Motion.MEDIUM_MS.toLong()
            } else { DesignTokens.Motion.LONG_MS.toLong() }
            delay(durationMs + 40L)
            Log.i(
                MOTION_LOG_TAG,
                "PLAYER_LAYOUT compact=$compact pinned=$playerPinnedOpen " + "first_index=${gridState.firstVisibleItemIndex} " + "offset=${gridState.firstVisibleItemScrollOffset} " + "grid=${System.identityHashCode(gridState)}"
            )
        }
    }
    LaunchedEffect(state.nowPlaying?.channelId) { controlsVisible = LiveControlsPolicy.onChannelChange(fullscreen) }
    LaunchedEffect(fullscreen) { controlsVisible = LiveControlsPolicy.onFullscreenChange(fullscreen, controlsVisible) }
    LaunchedEffect(controlsVisible, playing, fullscreen) {
        val autoHideMs = LiveControlsPolicy.autoHideDelayMs(controlsVisible, playing, fullscreen)
        if (autoHideMs != null) { delay(autoHideMs); controlsVisible = false }
    }
    LaunchedEffect(state.switchNote) {
        if (state.switchNote != null) {
            showSwitchNotice = true
            delay(6000)
            showSwitchNotice = false
        }
    }
    val switchRelativeChannel: (Int) -> Unit = { delta ->
        val list = filtered.ifEmpty { state.channels }
        val curIdx = list.indexOfFirst { it.id == state.nowPlaying?.channelId }
        if (list.size > 1) {
            val nextIdx = if (curIdx < 0) 0 else (curIdx + delta + list.size) % list.size
            val next = list[nextIdx]
            onChannelClick(next)
            liveToast = next.name
        }
    }
    BackHandler(enabled = fullscreen) {
        when {
            liveLocked -> {
                liveLockHintVisible = true
                liveToast = "屏幕已锁定，请先点击解锁"
            }
            channelDrawerOpen -> channelDrawerOpen = false
            else -> onFullscreenChange(false)
        }
    }
    ImmersiveBars(enabled = fullscreen)
    Column(
        modifier = Modifier.fillMaxSize().onPreviewKeyEvent {
                currentOnUserInput()
                false
            }.pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) { awaitPointerEvent(PointerEventPass.Initial); currentOnUserInput() }
                }
            },) {
        if (!fullscreen) { AppHeader(onSearchClick = onSearchClick, modifier = Modifier.statusBarsPadding()) }
        val playerBlockModifier = when {
            fullscreen -> Modifier.fillMaxSize()
            SmoothBMotion.EXPAND_ENABLED -> Modifier.fillMaxWidth().animateContentSize(
                    animationSpec = tween(
                        if (compact) {
                            DesignTokens.Motion.MEDIUM_MS
                        } else { DesignTokens.Motion.LONG_MS },),)
            else -> Modifier.fillMaxWidth()
        }
        val stage: @Composable () -> Unit = {
            Column(modifier = playerBlockModifier) {
                Row(
                    modifier = when {
                        fullscreen -> Modifier.fillMaxSize()
                        miniPlayer -> Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s)
                        else -> Modifier.fillMaxWidth()
                    },
                    verticalAlignment = Alignment.CenterVertically,) {
                    PlayerStage(
                        state = state,
                        player = player,
                        secondaryPlayer = secondaryPlayer,
                        raceVisible = raceVisible,
                        detailsLabel = detailsLabel,
                        controlsVisible = controlsVisible && !liveLocked && !inPipMode,
                        playing = playing,
                        fullscreen = fullscreen,
                        compact = miniPlayer,
                        aspectMode = liveAspect,
                        locked = liveLocked,
                        lockHintVisible = liveLockHintVisible && !inPipMode,
                        gestureHud = if (inPipMode) null else liveGestureHud,
                        toastText = if (inPipMode) null else liveToast,
                        isFavorite = playingChannel?.let { it.id in state.favoriteIds } == true,
                        onToggleFavorite = { playingChannel?.let(onToggleFavorite) },
                        onTap = {
                            if (fullscreen && liveLocked) {
                                liveLockHintVisible = !liveLockHintVisible
                            } else if (channelDrawerOpen) {
                                channelDrawerOpen = false
                            } else if (!miniPlayer) {
                                controlsVisible = LiveControlsPolicy.onVideoTap(controlsVisible, fullscreen)
                            }
                        },
                        onTogglePlay = { if (playing) player?.pause() else player?.play() },
                        onToggleFullscreen = {
                            Log.i(TAG_FULLSCREEN, "FULLSCREEN_TOGGLE to=${!fullscreen} source=controls_bar")
                            onFullscreenChange(!fullscreen)
                        },
                        onShowDetails = { detailsOpen = true },
                        onOpenEpg = { epgOpen = true },
                        onOpenSource = { sourceOpen = true },
                        onOpenChannelDrawer = { channelDrawerOpen = !channelDrawerOpen; controlsVisible = false },
                        onPrevChannel = { switchRelativeChannel(-1) },
                        onNextChannel = { switchRelativeChannel(1) },
                        onCycleAspect = {
                            val next = liveAspect.next()
                            liveAspect = next
                            PlayerCinemaPrefs.saveAspect(appContext, next)
                            liveToast = "画面比例：${next.label}"
                        },
                        onToggleLock = {
                            liveLocked = !liveLocked
                            liveLockHintVisible = liveLocked
                            if (liveLocked) { controlsVisible = false; channelDrawerOpen = false }
                            liveToast = if (liveLocked) "已锁定屏幕，防止误触" else "屏幕已解锁"
                        },
                        onEnterPip = onEnterPip,
                        onGestureHud = { liveGestureHud = it },
                        modifier = when {
                            fullscreen -> Modifier.fillMaxSize()
                            miniPlayer -> Modifier.width(128.dp).height(72.dp).clip(MaterialTheme.shapes.small)
                            else -> Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                        },)
                    if (miniPlayer) {
                        Spacer(modifier = Modifier.width(Space.m))
                        CompactCaption(
                            state = state,
                            sourceCount = playingChannel?.urls?.size ?: 1,
                            nowNext = playingNowNext,
                            onOpenEpg = { epgOpen = true },
                            onOpenSource = { sourceOpen = true },
                            modifier = Modifier.weight(1f),)
                        TextButton(
                            onClick = {
                                Log.i(
                                    MOTION_LOG_TAG,
                                    "PLAYER_EXPAND_START " + "first_index=${gridState.firstVisibleItemIndex} " + "offset=${gridState.firstVisibleItemScrollOffset} " + "grid=${System.identityHashCode(gridState)}"
                                )
                                playerPinnedOpen = true
                            },
                            contentPadding = PaddingValues(horizontal = Space.s, vertical = Space.s),
                        ) { Text(text = stringResource(R.string.expand_player), style = MaterialTheme.typography.labelMedium, color = FanqieColors.Primary) }
                    }
                }
                if (!fullscreen && !compact) {
                    PlayerCaption(
                        now = state.nowPlaying,
                        channel = playingChannel,
                        nowNext = playingNowNext,
                        epgLoading = state.epgLoading,
                        manualSource = hasManualSource,
                        timezone = epgTimezone,
                        nowMs = nowClockMs,
                        onOpenEpg = { epgOpen = true },
                        onOpenSource = { sourceOpen = true },
                        onShowDetails = { detailsOpen = true },)
                    if (state.switchNote != null && showSwitchNotice) { SwitchNotice() }
                }
            }
        }
        val guide: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {
            if (!fullscreen) {
                if (state.channels.isNotEmpty()) {
                    CategoryRow(
                        state = categoryRowState,
                        categories = categories,
                        selected = selectedCategory,
                        onSelect = { category -> selectedCategoryName = category.name },)
                    ChannelGridHeader(count = filtered.size)
                    Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(columns),
                            state = gridState,
                            modifier = Modifier.fillMaxSize().pointerInput(gridState) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                            flingGate.onScrollStopped()
                                            if (flinging) { flinging = false; Log.i(MOTION_LOG_TAG, "GRID_FLING active=false reason=pointer_down enter_anim=true") }
                                            val tracker = LiftVelocityTracker()
                                            tracker.addPosition(down.position.y, down.uptimeMillis)
                                            while (true) {
                                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                                tracker.addPosition(change.position.y, change.uptimeMillis)
                                                if (!change.pressed) {
                                                    val velocityY = tracker.velocityPxPerSec()
                                                    val phase = flingGate.onGestureEnd(velocityY)
                                                    if (phase == FlingMotionGate.Phase.FLINGING) {
                                                        flinging = true
                                                        Log.i(
                                                            MOTION_LOG_TAG,
                                                            "GRID_FLING active=true enter_anim=false " + "velocity=${velocityY.toInt()} " + "threshold=${SmoothBMotion.FLING_MIN_VELOCITY_PX_PER_SEC.toInt()}"
                                                        )
                                                    }
                                                    break
                                                }
                                            }
                                        }
                                    }
                                },
                            contentPadding = PaddingValues(start = Space.l, end = Space.l, top = Space.xs, bottom = Space.xl),
                            horizontalArrangement = Arrangement.spacedBy(Space.m),
                            verticalArrangement = Arrangement.spacedBy(Space.m),) {
                            items(
                                filtered,
                                key = { it.id },
                                contentType = { "channel_card" },
                            ) { channel -> ChannelCard(
                                    channel = channel,
                                    dead = state.deadIds.contains(channel.id),
                                    nowPlaying = state.nowPlaying?.channelId == channel.id,
                                    playingLatencyMs = state.nowPlaying?.latencyMs,
                                    animateEnter = !flinging,
                                    onClick = { onChannelClick(channel) },
                                    onFocus = onChannelFocus,)
                            }
                        }
                    }
                } else {
                    Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(modifier = Modifier.size(Space.xxl), color = MaterialTheme.colorScheme.primary, strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.height(Space.l))
                            Text(text = stringResource(R.string.loading_channels), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        if (wide) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1.15f)) { stage() }
                Column(Modifier.weight(1f)) { guide() }
            }
        } else { stage(); guide() }
    }
    if (detailsOpen && state.nowPlaying != null) {
        PlaybackDetailsSheet(
            now = state.nowPlaying,
            channel = playingChannel,
            rankStatus = state.rankStatus,
            epgStatus = state.epgStatus,
            scanned = state.scanned,
            scanTotal = state.scanTotal,
            onDismiss = { detailsOpen = false },)
    }
    if (epgOpen) {
        LiveEpgSheet(
            state = state,
            nowMs = nowClockMs,
            onSelectDate = onEpgDateSelect,
            onDismiss = { epgOpen = false },)
    }
    if (sourceOpen && playingChannel != null) {
        LiveSourceSheet(
            channel = playingChannel,
            playingUrl = state.nowPlaying?.url,
            manualUrl = state.manualSourceUrls[playingChannel.id],
            onSelect = { stream -> sourceOpen = false
                onSelectSource(playingChannel, stream)
            },
            onDismiss = { sourceOpen = false },)
    }
    if (fullscreen && channelDrawerOpen && !inPipMode && state.channels.isNotEmpty()) {
        FullscreenChannelDrawer(
            channels = state.channels,
            favoriteIds = state.favoriteIds,
            currentId = state.nowPlaying?.channelId,
            onPick = { ch ->
                channelDrawerOpen = false
                onChannelClick(ch)
            },
            onDismiss = { channelDrawerOpen = false },
        )
    }
}
@Composable private fun AppHeader(onSearchClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier = modifier.fillMaxWidth().height(56.dp).padding(horizontal = Space.l), verticalAlignment = Alignment.CenterVertically) {
        Image(painter = painterResource(R.drawable.ic_brand_ring), contentDescription = null, modifier = Modifier.size(38.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(text = stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
        Spacer(modifier = Modifier.weight(1f))
        IconButton(onClick = onSearchClick, modifier = Modifier.size(Space.xxxl)) {
            Icon(
                imageVector = Icons.Rounded.Search, contentDescription = stringResource(R.string.search_channels), tint = FanqieColors.OnSurface,
                modifier = Modifier.size(23.dp))
        }
    }
}
@androidx.annotation.OptIn(UnstableApi::class)
private fun livePlayerView(context: android.content.Context, aspectMode: VideoAspectMode = VideoAspectMode.FIT): PlayerView = PlayerView(context).apply {
        useController = false
        setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
        setBackgroundColor(android.graphics.Color.BLACK)
        setKeepContentOnPlayerReset(SwitchCoverPolicy.KEEP_LAST_FRAME)
        setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
        resizeMode = aspectMode.resizeMode()
    }
@androidx.annotation.OptIn(UnstableApi::class)
@Composable private fun PlayerStage(
    state: IptvUiState,
    player: ExoPlayer?,
    secondaryPlayer: ExoPlayer? = null,
    raceVisible: Boolean = false,
    detailsLabel: String,
    controlsVisible: Boolean,
    playing: Boolean,
    fullscreen: Boolean,
    compact: Boolean,
    aspectMode: VideoAspectMode = VideoAspectMode.FIT,
    locked: Boolean = false,
    lockHintVisible: Boolean = false,
    gestureHud: GestureHud? = null,
    toastText: String? = null,
    isFavorite: Boolean = false,
    onToggleFavorite: () -> Unit = {},
    onTap: () -> Unit,
    onTogglePlay: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onShowDetails: () -> Unit,
    onOpenEpg: () -> Unit = {},
    onOpenSource: () -> Unit = {},
    onOpenChannelDrawer: () -> Unit = {},
    onPrevChannel: () -> Unit = {},
    onNextChannel: () -> Unit = {},
    onCycleAspect: () -> Unit = {},
    onToggleLock: () -> Unit = {},
    onEnterPip: (() -> Unit)? = null,
    onGestureHud: (GestureHud) -> Unit = {},
    modifier: Modifier = Modifier,) {
    val now = state.nowPlaying
    val switchLabel = if (state.switchingTo != null) {
        stringResource(R.string.switching_channel_to, state.switchingTo)
    } else { stringResource(R.string.switching_channel) }
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnShowDetails by rememberUpdatedState(onShowDetails)
    val currentLocked by rememberUpdatedState(locked)
    val currentOnTogglePlay by rememberUpdatedState(onTogglePlay)
    val currentOnGestureHud by rememberUpdatedState(onGestureHud)
    val stageContext = LocalContext.current
    Box(
        modifier = modifier.background(FanqieColors.Player).pointerInput(now?.url, fullscreen) {
                if (!fullscreen) {
                    detectTapGestures(
                        onTap = { if (now != null) currentOnTap() },
                        onLongPress = { if (now != null) currentOnShowDetails() },)
                } else {
                    var startX = 0f
                    var startY = 0f
                    var startLevel = 0.5f
                    var zone: GestureZone? = null
                    var dragging = false
                    var lastTapMs = 0L
                    awaitPointerEventScope {
                        while (true) {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            startX = down.position.x
                            startY = down.position.y
                            dragging = false
                            val allowDrag = !currentLocked && !inBottomReservedZone(startY, size.height)
                            zone = if (allowDrag) gestureZoneOf(startX, size.width) else null
                            startLevel = when (zone) {
                                GestureZone.BRIGHTNESS -> brightnessOf(stageContext)
                                GestureZone.VOLUME -> volumeLevelOf(stageContext)
                                null -> 0f
                            }
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    if (!dragging) {
                                        val nowMs = android.os.SystemClock.uptimeMillis()
                                        if (!currentLocked && nowMs - lastTapMs <= DOUBLE_TAP_WINDOW_MS) {
                                            lastTapMs = 0L
                                            currentOnTogglePlay()
                                        } else {
                                            lastTapMs = nowMs
                                            if (now != null) currentOnTap()
                                        }
                                    }
                                    break
                                }
                                val dx = change.position.x - startX
                                val dy = change.position.y - startY
                                if (!dragging && zone != null && isVerticalDrag(dx, dy)) {
                                    dragging = true
                                }
                                if (dragging && zone != null) {
                                    val nextLevel = levelFromDrag(startLevel, dy, size.height.toFloat())
                                    when (zone) {
                                        GestureZone.BRIGHTNESS -> {
                                            setBrightnessOf(stageContext, nextLevel)
                                            currentOnGestureHud(GestureHud("亮度", brightnessPercent(nextLevel)))
                                        }
                                        GestureZone.VOLUME -> {
                                            setVolumeOf(stageContext, nextLevel)
                                            currentOnGestureHud(GestureHud("音量", brightnessPercent(nextLevel)))
                                        }
                                        null -> Unit
                                    }
                                }
                            }
                        }
                    }
                }
            },) {
        if (secondaryPlayer != null) {
            AndroidView(
                factory = { context -> livePlayerView(context, aspectMode) },
                update = { view -> view.player = secondaryPlayer; view.resizeMode = aspectMode.resizeMode() },
                onRelease = { view -> view.player = null },
                modifier = Modifier.fillMaxSize(),)
        }
        if (!raceVisible && player != null) {
            AndroidView(
                factory = { context -> livePlayerView(context, aspectMode) },
                update = { view -> view.player = player; view.resizeMode = aspectMode.resizeMode() },
                onRelease = { view -> view.player = null },
                modifier = Modifier.fillMaxSize(),)
        } else if (player == null && secondaryPlayer == null) { PlayerLoading() }
        if (SwitchCoverPolicy.overlayVisible(state.switching, player != null || secondaryPlayer != null)) {
            SwitchLoadingOverlay(visible = state.switching, label = switchLabel, modifier = Modifier.fillMaxSize())
        }
        if (controlsVisible && now != null && !compact) {
            PlayerControls(
                channelName = now.channelName, playing = playing, fullscreen = fullscreen, aspectLabel = aspectMode.shortLabel,
                onTogglePlay = onTogglePlay, onToggleFullscreen = onToggleFullscreen, isFavorite = isFavorite, onToggleFavorite = onToggleFavorite,
                onOpenEpg = onOpenEpg, onOpenSource = onOpenSource, onOpenChannelDrawer = onOpenChannelDrawer,
                onPrevChannel = onPrevChannel, onNextChannel = onNextChannel, onCycleAspect = onCycleAspect,
                onEnterPip = onEnterPip,
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth())
        }
        if (fullscreen && ((controlsVisible && !locked) || (locked && lockHintVisible))) {
            Surface(
                onClick = onToggleLock,
                shape = CircleShape,
                color = if (locked) FanqieColors.PrimaryContainer else FanqieColors.PlayerGlass,
                border = BorderStroke(1.dp, if (locked) FanqieColors.Primary else FanqieColors.CinemaGlassBorder),
                modifier = Modifier.align(Alignment.CenterStart).padding(start = Space.l).size(Space.xxxl),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = if (locked) "解锁屏幕" else "锁定屏幕",
                        tint = if (locked) FanqieColors.Primary else FanqieColors.OnMedia,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        gestureHud?.let { hud ->
            Surface(
                modifier = Modifier.align(Alignment.Center),
                shape = MaterialTheme.shapes.large,
                color = FanqieColors.PlayerHudBg,
                border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
            ) {
                Column(modifier = Modifier.padding(horizontal = Space.xl, vertical = Space.l), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(text = hud.title, style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnMediaMuted)
                    Spacer(Modifier.height(Space.xs))
                    Text(text = "${hud.percent}%", style = MaterialTheme.typography.titleLarge, color = FanqieColors.OnMedia)
                    Spacer(Modifier.height(Space.s))
                    LinearProgressIndicator(
                        progress = { hud.percent / 100f },
                        modifier = Modifier.width(120.dp).height(Space.xs).clip(MaterialTheme.shapes.extraSmall),
                        color = FanqieColors.Primary,
                        trackColor = FanqieColors.PlayerTrackBg,
                    )
                }
            }
        }
        toastText?.let { msg ->
            Surface(
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = Space.l),
                shape = RoundedCornerShape(50),
                color = FanqieColors.PlayerGlassStrong,
                border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
            ) {
                Text(text = msg, style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnMedia, modifier = Modifier.padding(horizontal = Space.l, vertical = Space.s))
            }
        }
        if (!compact && !fullscreen) {
            now?.let {
                PhaseBadge(phase = state.phase, modifier = Modifier.align(Alignment.TopStart).padding(Space.m))
                IconButton(
                    onClick = onShowDetails,
                    modifier = Modifier.align(Alignment.TopEnd).padding(Space.l).size(Space.xxxl).padding(Space.xs)
                        .background(FanqieColors.MediaScrim, CircleShape),
                ) { Icon(imageVector = Icons.Rounded.Info, contentDescription = detailsLabel, tint = FanqieColors.OnMedia) }
            }
        }
    }
}
@Composable private fun PlayerControls(
    channelName: String,
    playing: Boolean,
    fullscreen: Boolean,
    aspectLabel: String = "适应",
    onTogglePlay: () -> Unit,
    onToggleFullscreen: () -> Unit,
    isFavorite: Boolean = false,
    onToggleFavorite: () -> Unit = {},
    onOpenEpg: () -> Unit = {},
    onOpenSource: () -> Unit = {},
    onOpenChannelDrawer: () -> Unit = {},
    onPrevChannel: () -> Unit = {},
    onNextChannel: () -> Unit = {},
    onCycleAspect: () -> Unit = {},
    onEnterPip: (() -> Unit)? = null,
    modifier: Modifier = Modifier,) {
    Row(
        modifier = modifier.background(FanqieColors.PlayerGlassStrong).navigationBarsPadding().pointerInput(Unit) { detectTapGestures { } }.padding(horizontal = Space.s, vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically,) {
        IconButton(onClick = onTogglePlay, modifier = Modifier.size(Space.xxxl)) {
            Icon(
                painter = painterResource(if (playing) R.drawable.ic_player_pause else R.drawable.ic_player_play),
                contentDescription = stringResource(if (playing) R.string.player_pause else R.string.player_play), tint = FanqieColors.OnMedia)
        }
        if (fullscreen) {
            IconButton(onClick = onPrevChannel, modifier = Modifier.size(40.dp)) {
                Icon(imageVector = Icons.Rounded.KeyboardArrowLeft, contentDescription = "上一台", tint = FanqieColors.OnMedia)
            }
            IconButton(onClick = onNextChannel, modifier = Modifier.size(40.dp)) {
                Icon(imageVector = Icons.Rounded.KeyboardArrowRight, contentDescription = "下一台", tint = FanqieColors.OnMedia)
            }
        }
        Text(
            text = channelName, modifier = Modifier.weight(1f).padding(horizontal = Space.s), style = MaterialTheme.typography.titleSmall,
            color = FanqieColors.OnMedia, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (fullscreen) {
            Text(
                text = "频道",
                modifier = Modifier.heightIn(min = Space.xxxl).clip(MaterialTheme.shapes.small).clickable(onClickLabel = "频道列表", onClick = onOpenChannelDrawer).padding(horizontal = Space.s),
                style = MaterialTheme.typography.labelMedium, color = FanqieColors.Primary, maxLines = 1)
            Text(
                text = aspectLabel,
                modifier = Modifier.heightIn(min = Space.xxxl).clip(MaterialTheme.shapes.small).clickable(onClickLabel = "画面比例", onClick = onCycleAspect).padding(horizontal = Space.s),
                style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnMedia, maxLines = 1)
            if (onEnterPip != null) {
                Text(
                    text = "小窗",
                    modifier = Modifier.heightIn(min = Space.xxxl).clip(MaterialTheme.shapes.small).clickable(onClickLabel = "小窗播放", onClick = onEnterPip).padding(horizontal = Space.s),
                    style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnMedia, maxLines = 1)
            }
        }
        Text(
            text = if (isFavorite) "已收藏" else "收藏",
            modifier = Modifier.heightIn(min = Space.xxxl).clip(MaterialTheme.shapes.small).clickable(onClickLabel = "收藏频道", onClick = onToggleFavorite).padding(horizontal = Space.xs),
            style = MaterialTheme.typography.labelMedium, color = if (isFavorite) FanqieColors.Primary else FanqieColors.OnMedia, maxLines = 1)
        Text(
            text = "节目单",
            modifier = Modifier.heightIn(min = Space.xxxl).clip(MaterialTheme.shapes.small).clickable(onClickLabel = "节目单", onClick = onOpenEpg).padding(horizontal = Space.xs),
            style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnMedia, maxLines = 1)
        Text(
            text = "选源",
            modifier = Modifier.heightIn(min = Space.xxxl).clip(MaterialTheme.shapes.small).clickable(onClickLabel = "选择线路", onClick = onOpenSource).padding(horizontal = Space.xs),
            style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnMedia, maxLines = 1)
        IconButton(onClick = onToggleFullscreen, modifier = Modifier.size(Space.xxxl)) {
            Icon(
                painter = painterResource(if (fullscreen) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen),
                contentDescription = stringResource(if (fullscreen) R.string.fullscreen_exit else R.string.fullscreen_enter),
                tint = FanqieColors.OnMedia,)
        }
    }
}
@Composable private fun FullscreenChannelDrawer(
    channels: List<IptvChannel>,
    favoriteIds: Set<String>,
    currentId: String?,
    onPick: (IptvChannel) -> Unit,
    onDismiss: () -> Unit,
) {
    var onlyFavorites by remember { mutableStateOf(false) }
    val shown = remember(channels, favoriteIds, onlyFavorites) {
        if (onlyFavorites) channels.filter { it.id in favoriteIds } else channels
    }
    val initialIdx = remember(shown, currentId) { shown.indexOfFirst { it.id == currentId }.coerceAtLeast(0) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (initialIdx - 2).coerceAtLeast(0))
    Box(
        modifier = Modifier.fillMaxSize().background(FanqieColors.PlayerScrimTop)
            .clickable(onClickLabel = "关闭频道列表", onClick = onDismiss),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Column(
            modifier = Modifier.width(300.dp).fillMaxHeight()
                .background(FanqieColors.PlayerGlassStrong)
                .border(1.dp, FanqieColors.CinemaGlassBorder)
                .clickable(enabled = false, onClick = {})
                .statusBarsPadding().navigationBarsPadding()
                .padding(horizontal = Space.l, vertical = Space.m),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(text = "频道列表", style = MaterialTheme.typography.titleMedium, color = FanqieColors.OnSurface, modifier = Modifier.weight(1f))
                if (favoriteIds.isNotEmpty()) {
                    TextButton(onClick = { onlyFavorites = !onlyFavorites }) {
                        Text(text = if (onlyFavorites) "看全部" else "只看收藏 (${favoriteIds.size})", color = FanqieColors.Primary)
                    }
                }
            }
            Spacer(Modifier.height(Space.xs))
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                items(shown, key = { "drawer_${it.id}" }) { ch ->
                    val playing = ch.id == currentId
                    Surface(
                        onClick = { onPick(ch) },
                        shape = MaterialTheme.shapes.small,
                        color = if (playing) FanqieColors.PrimaryContainer else FanqieColors.SurfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = Space.m, vertical = Space.s),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Space.s),
                        ) {
                            ChannelLogo(ch.name, Modifier.size(36.dp, 24.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = ch.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (playing) FanqieColors.Primary else FanqieColors.OnSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = displayGroup(ch.group),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = FanqieColors.OnSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                            if (playing) {
                                Text(text = "播放中", style = MaterialTheme.typography.labelSmall, color = FanqieColors.Primary)
                            }
                        }
                    }
                }
            }
        }
    }
}
@Composable private fun rememberIsPlaying(player: ExoPlayer?): Boolean {
    var playing by remember(player) { mutableStateOf(player?.isPlaying == true) }
    DisposableEffect(player) {
        if (player == null) return@DisposableEffect onDispose { }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        }
        player.addListener(listener)
        playing = player.isPlaying
        onDispose { player.removeListener(listener) }
    }
    return playing
}
@Composable private fun ImmersiveBars(enabled: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return
    val window = view.context.findActivity()?.window
    DisposableEffect(window, enabled) {
        if (window == null) {
            onDispose { }
        } else {
            val controller = WindowCompat.getInsetsController(window, view)
            if (enabled) {
                controller.hide(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else { controller.show(WindowInsetsCompat.Type.systemBars()) }
            Log.i(TAG_FULLSCREEN, "FULLSCREEN_BARS enabled=$enabled behavior=${controller.systemBarsBehavior}")
            view.postDelayed({
                val insets = ViewCompat.getRootWindowInsets(view)
                val statusTop = insets?.getInsets(WindowInsetsCompat.Type.statusBars())?.top
                val navBottom = insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom
                Log.i(TAG_FULLSCREEN, "FULLSCREEN_BARS_SYNC enabled=$enabled status_inset=$statusTop nav_inset=$navBottom")
            }, 500L)
            onDispose { if (enabled) controller.show(WindowInsetsCompat.Type.systemBars()) }
        }
    }
}
private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}
@Composable
private fun CompactCaption(state: IptvUiState, sourceCount: Int, nowNext: EpgNowNextPrograms, onOpenEpg: () -> Unit, onOpenSource: () -> Unit, modifier: Modifier = Modifier) {
    val phaseRes = when (state.phase) {
        IptvPhase.PLAYING -> R.string.live_now
        IptvPhase.FAILED -> R.string.play_failed
        else -> R.string.connecting
    }
    val switched = state.switchNote != null
    val latency = state.nowPlaying?.latencyMs ?: 0L
    val epgLine = nowNext.current?.title ?: nowNext.next?.let { "接下来 ${it.title}" } ?: if (state.epgLoading) "节目单加载中…" else "暂无节目单"
    Column(modifier = modifier) {
        Text(
            text = state.nowPlaying?.channelName ?: stringResource(R.string.loading_channels), style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(modifier = Modifier.height(Space.xxs))
        Text(
            text = if (switched) {
                stringResource(R.string.switch_note)
            } else if (latency > 0L) {
                stringResource(R.string.compact_meta_latency, stringResource(phaseRes), latency)
            } else { stringResource(R.string.compact_meta, stringResource(phaseRes), sourceCount) },
            style = MaterialTheme.typography.bodySmall,
            color = if (switched) FanqieColors.Warning else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,)
        Spacer(modifier = Modifier.height(Space.xxs))
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = epgLine,
                modifier = Modifier.weight(1f).heightIn(min = Space.xxl).clip(RoundedCornerShape(6.dp)).clickable(onClick = onOpenEpg).padding(vertical = Space.xs),
                style = MaterialTheme.typography.bodySmall,
                color = if (nowNext.current != null) FanqieColors.Primary else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Spacer(modifier = Modifier.width(Space.xs))
            Text(
                text = "选源",
                modifier = Modifier.heightIn(min = Space.xxl).clip(RoundedCornerShape(6.dp)).clickable(onClick = onOpenSource).padding(horizontal = Space.s, vertical = Space.xs),
                style = MaterialTheme.typography.labelSmall, color = FanqieColors.Primary, maxLines = 1)
        }
    }
}
@Composable private fun PhaseBadge(phase: IptvPhase, modifier: Modifier = Modifier) {
    val labelRes = when (phase) {
        IptvPhase.PLAYING -> R.string.live_now
        IptvPhase.FAILED -> R.string.play_failed
        else -> R.string.connecting
    }
    val dotColor = when (phase) {
        IptvPhase.PLAYING -> FanqieColors.Primary
        IptvPhase.FAILED -> FanqieColors.Danger
        else -> FanqieColors.Warning
    }
    Row(
        modifier = modifier.background(FanqieColors.MediaScrim, CircleShape).padding(horizontal = Space.s, vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically,) {
        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(dotColor))
        Spacer(modifier = Modifier.width(Space.xs))
        Text(text = stringResource(labelRes), style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnMedia, maxLines = 1)
    }
}
@Composable private fun SwitchLoadingOverlay(visible: Boolean, label: String, modifier: Modifier = Modifier) {
    val alpha by animateFloatAsState(targetValue = if (visible) 1f else 0f, animationSpec = tween(DesignTokens.Motion.SWITCH_FADE_MS), label = "switch-cover")
    if (alpha <= 0.01f) return
    Box(
        modifier = modifier.graphicsLayer { this.alpha = alpha },
        contentAlignment = Alignment.Center,) {
        Box(modifier = Modifier.fillMaxSize().background(FanqieColors.Player.copy(alpha = 0.35f)))
        Row(
            modifier = Modifier.background(FanqieColors.MediaScrim.copy(alpha = 0.82f), CircleShape).padding(horizontal = Space.l, vertical = Space.m),
            verticalAlignment = Alignment.CenterVertically,) {
            CircularProgressIndicator(modifier = Modifier.size(Space.xl), color = FanqieColors.Primary, strokeWidth = 2.dp)
            Spacer(modifier = Modifier.width(Space.m))
            Text(text = label, style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnMedia, maxLines = 1)
        }
    }
}
@Composable private fun PlayerLoading() {
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator(modifier = Modifier.size(Space.xxl), color = MaterialTheme.colorScheme.primary, strokeWidth = 2.dp)
        Spacer(modifier = Modifier.height(Space.l))
        Text(text = stringResource(R.string.loading_title), style = MaterialTheme.typography.bodyLarge, color = FanqieColors.OnMedia)
        Spacer(modifier = Modifier.height(Space.xs))
        Text(text = stringResource(R.string.loading_subtitle), style = MaterialTheme.typography.bodySmall, color = FanqieColors.OnMediaMuted)
    }
}
@Composable private fun PlayerCaption(
    now: NowPlaying?, channel: IptvChannel?, nowNext: EpgNowNextPrograms, epgLoading: Boolean, manualSource: Boolean, timezone: String, nowMs: Long,
    onOpenEpg: () -> Unit, onOpenSource: () -> Unit, onShowDetails: () -> Unit) {
    if (now == null) return
    Column(modifier = Modifier.fillMaxWidth().padding(start = Space.l, end = Space.l, top = Space.m, bottom = Space.s)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = now.channelName, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                Spacer(modifier = Modifier.height(Space.xs))
                Text(
                    text = stringResource(R.string.player_meta_line, displayGroup(channel?.group.orEmpty()), now.rank, channel?.urls?.size ?: 1),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            if (now.latencyMs > 0L) { Spacer(modifier = Modifier.width(Space.m)); LatencyChip(latencyMs = now.latencyMs) }
            Spacer(modifier = Modifier.width(Space.s))
            Text(
                text = if (manualSource) "已选源" else "选源",
                modifier = Modifier.heightIn(min = Space.xxxl).clip(RoundedCornerShape(8.dp)).clickable(onClick = onOpenSource).padding(horizontal = Space.xs),
                style = MaterialTheme.typography.labelLarge, color = if (manualSource) FanqieColors.Warning else FanqieColors.Primary, maxLines = 1)
            Spacer(modifier = Modifier.width(Space.xs))
            Row(
                modifier = Modifier.heightIn(min = Space.xxxl).clip(RoundedCornerShape(8.dp)).clickable(onClick = onShowDetails),
                horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalAlignment = Alignment.CenterVertically) {
                Text(text = stringResource(R.string.details_action), style = MaterialTheme.typography.labelLarge, color = FanqieColors.Primary)
                Icon(imageVector = Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = FanqieColors.Primary, modifier = Modifier.size(16.dp))
            }
        }
        Spacer(modifier = Modifier.height(Space.s))
        LiveEpgCaptionCard(nowNext = nowNext, loading = epgLoading, timezone = timezone, nowMs = nowMs, onOpenEpg = onOpenEpg)
    }
}
@Composable private fun LiveEpgCaptionCard(nowNext: EpgNowNextPrograms, loading: Boolean, timezone: String, nowMs: Long, onOpenEpg: () -> Unit) {
    val current = nowNext.current
    val next = nowNext.next
    val display = current ?: next
    val range = display?.let { EpgProgramGuide.timeRange(it, timezone) }
    val progress = current?.let { EpgProgramGuide.progressOf(it, nowMs) }
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(FanqieColors.CinemaGlass)
            .border(1.dp, FanqieColors.CinemaGlassBorder, RoundedCornerShape(14.dp)).clickable(onClick = onOpenEpg)
            .padding(horizontal = Space.m, vertical = Space.s),) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (current != null) {
                Box(modifier = Modifier.size(Space.s).clip(CircleShape).background(FanqieColors.Primary))
                Spacer(modifier = Modifier.width(Space.xs))
            }
            Text(
                text = when {
                    current != null -> "正在播出"
                    next != null -> "接下来"
                    loading -> "节目单加载中…"
                    else -> "节目单"
                },
                style = MaterialTheme.typography.labelMedium,
                color = if (current != null) FanqieColors.Primary else FanqieColors.OnSurfaceVariant,
                maxLines = 1,)
            if (range != null) {
                Spacer(modifier = Modifier.width(Space.s))
                Text(text = range, style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnSurfaceVariant, maxLines = 1)
            }
            Spacer(modifier = Modifier.weight(1f))
            Text(text = "完整节目单", style = MaterialTheme.typography.labelMedium, color = FanqieColors.Primary, maxLines = 1)
            Icon(imageVector = Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = FanqieColors.Primary, modifier = Modifier.size(16.dp))
        }
        Spacer(modifier = Modifier.height(Space.xxs))
        Text(
            text = current?.title ?: next?.title ?: if (loading) "正在加载节目单…" else "暂无节目单", style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold, color = if (current != null) FanqieColors.OnSurface else FanqieColors.OnSurfaceVariant, maxLines = 2,
            overflow = TextOverflow.Ellipsis)
        if (progress != null) { Spacer(modifier = Modifier.height(Space.xs)); EpgProgressBar(fraction = progress) }
        if (current != null && next != null) {
            Spacer(modifier = Modifier.height(Space.xs))
            Text(
                text = "接下来 ${EpgProgramGuide.clock(next.startMs, timezone)}  ${next.title}", style = MaterialTheme.typography.bodySmall,
                color = FanqieColors.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
@Composable private fun LatencyChip(latencyMs: Long) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(color = latencyColor(latencyMs))
        Spacer(modifier = Modifier.width(5.dp))
        Text(text = latencyLabel(latencyMs), style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnSurfaceVariant, maxLines = 1)
    }
}
@Composable private fun SwitchNotice() {
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        StatusDot(color = FanqieColors.Warning)
        Spacer(modifier = Modifier.width(Space.s))
        Text(text = stringResource(R.string.switch_note), style = MaterialTheme.typography.bodySmall, color = FanqieColors.Warning)
    }
}
@Composable private fun CategoryRow(state: LazyListState, categories: List<ChannelCategory>, selected: ChannelCategory, onSelect: (ChannelCategory) -> Unit) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(), state = state, contentPadding = PaddingValues(horizontal = Space.l),
        horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        items(count = categories.size, key = { categories[it].name }) { index -> val category = categories[index]
            CategoryChip(
                category = category,
                selected = category == selected,
                onClick = { onSelect(category) },)
        }
    }
}
@Composable private fun CategoryChip(category: ChannelCategory, selected: Boolean, onClick: () -> Unit) {
    Box(modifier = Modifier.heightIn(min = Space.xxxl).selectable(selected = selected, role = Role.Tab, onClick = onClick,), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier.height(34.dp).widthIn(min = 52.dp).clip(RoundedCornerShape(17.dp))
                .background(if (selected) FanqieColors.PrimaryContainer else FanqieColors.CinemaGlass)
                .border(1.dp, if (selected) FanqieColors.Primary else FanqieColors.CinemaGlassBorder, RoundedCornerShape(17.dp))
                .padding(horizontal = Space.m),
            contentAlignment = Alignment.Center) {
            Text(
                text = stringResource(category.labelRes),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                color = if (selected) FanqieColors.OnPrimaryContainer else FanqieColors.OnSurfaceVariant, maxLines = 1)
        }
    }
}
@Composable private fun ChannelGridHeader(count: Int) {
    Row(modifier = Modifier.fillMaxWidth().padding(start = Space.l, end = Space.l, top = 10.dp, bottom = Space.m), verticalAlignment = Alignment.CenterVertically) {
        Text(text = stringResource(R.string.section_channels), style = FanqieText.SectionTitle, color = MaterialTheme.colorScheme.onSurface)
        Spacer(modifier = Modifier.weight(1f))
        Text(text = stringResource(R.string.channel_count, count), style = FanqieText.SectionCount, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
@Composable private fun ChannelCard(
    channel: IptvChannel, dead: Boolean, nowPlaying: Boolean, playingLatencyMs: Long?, animateEnter: Boolean, onClick: () -> Unit,
    onFocus: (IptvChannel) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val enterProgress = rememberEnterAnimationState(animateEnter)
    val playingLatency = playingLatencyMs?.takeIf { it > 0L }
    val cachedLatency = remember(channel) { channelLatency(channel) }
    val latency = if (nowPlaying) playingLatency ?: cachedLatency else cachedLatency
    val measured = latency > 0L
    val statusText = when {
        nowPlaying -> stringResource(R.string.playing)
        dead -> stringResource(R.string.unavailable)
        !measured -> stringResource(R.string.untested)
        else -> stringResource(R.string.live_available)
    }
    val statusColor = when {
        nowPlaying -> FanqieColors.Primary
        dead -> FanqieColors.Danger
        !measured -> FanqieColors.Warning
        else -> FanqieColors.OnSurfaceVariant
    }
    val statusIconColor = when {
        nowPlaying -> FanqieColors.Primary
        dead -> FanqieColors.Danger
        !measured -> FanqieColors.Warning
        else -> FanqieColors.Success
    }
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().cardFocusPressMotion(focused, pressed, enterProgress).onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocus(channel)
            },
        shape = MaterialTheme.shapes.medium,
        color = if (nowPlaying) FanqieColors.SurfaceHigh else FanqieColors.CinemaGlass,
        border = BorderStroke(1.dp, if (nowPlaying) FanqieColors.Primary else FanqieColors.CinemaGlassBorder),
        interactionSource = interactionSource,) {
        Column(modifier = Modifier.padding(horizontal = Space.m, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ChannelLogo(name = channel.name, modifier = Modifier.size(width = 42.dp, height = 38.dp))
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = channel.name,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (dead) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else { MaterialTheme.colorScheme.onSurface },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,)
                    Spacer(modifier = Modifier.height(Space.xxs))
                    Text(
                        text = displayGroup(channel.group), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(modifier = Modifier.height(Space.s))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (nowPlaying) {
                    SoundWaveIcon(color = statusIconColor)
                } else { StatusDot(color = statusIconColor) }
                Spacer(modifier = Modifier.width(6.dp))
                Text(text = statusText, style = MaterialTheme.typography.labelMedium, color = statusColor, maxLines = 1)
            }
        }
    }
}
@Composable private fun SoundWaveIcon(color: Color) {
    Row(modifier = Modifier.height(14.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
        listOf(5.dp, 11.dp, 7.dp, 13.dp).forEach { barHeight ->
            Box(modifier = Modifier.width(2.dp).height(barHeight).clip(RoundedCornerShape(1.dp)).background(color))
        }
    }
}
@Composable private fun StatusDot(color: Color, size: Dp = 6.dp) { Box(modifier = Modifier.size(size).clip(CircleShape).background(color)) }
private fun latencyColor(latencyMs: Long): Color = when {
    latencyMs <= 0L -> FanqieColors.Outline
    latencyMs < 80L -> FanqieColors.Success
    latencyMs < 150L -> FanqieColors.Warning
    else -> FanqieColors.Danger
}
enum class ChannelCategory(@StringRes val labelRes: Int) {
    ALL(R.string.category_all),
    FAVORITES(R.string.category_favorites),
    CCTV(R.string.category_cctv),
    SATELLITE(R.string.category_satellite),
    LOCAL(R.string.category_local),
    HK_TW(R.string.category_hk_tw),
    MOVIE(R.string.category_movie),
    SPORTS(R.string.category_sports),
    OTHER(R.string.category_other),
}
private val leadingSymbols = Regex("^[^\\p{L}\\p{N}]+")
private val groupSuffix = Regex("(频道|备用)+$")
internal fun channelLatency(channel: IptvChannel): Long = channel.urls.asSequence().map { it.latencyMs }.filter { it > 0L }.minOrNull() ?: 0L
internal fun displayGroup(group: String): String {
    val cleaned = group.replace(leadingSymbols, "").trim()
    val simplified = cleaned.replace(groupSuffix, "").trim()
    return simplified.ifBlank { cleaned.ifBlank { group } }
}
private val provinceMarkers = listOf(
    "北京", "上海", "天津", "重庆", "河北", "山西", "辽宁", "吉林", "黑龙江", "江苏", "浙江", "安徽", "福建", "江西", "山东", "河南", "湖北", "湖南", "广东", "广西", "海南", "四川", "贵州", "云南",
    "西藏", "陕西", "甘肃", "青海", "宁夏", "新疆", "内蒙古", "延边", "深圳", "厦门", "三沙")
private fun categoryOf(group: String): ChannelCategory = when {
    group.contains("央视") -> ChannelCategory.CCTV
    group.contains("卫视") -> ChannelCategory.SATELLITE
    group.contains("体育") || group.contains("🏀") -> ChannelCategory.SPORTS
    group.contains("电影") || group.contains("剧场") || group.contains("影视") || group.contains("动画") || group.contains("🎬") ||
        group.contains("🪁") -> ChannelCategory.MOVIE
    group.contains("港") || group.contains("澳") || group.contains("台湾") -> ChannelCategory.HK_TW
    group.contains("地方") || group.contains("频道") || provinceMarkers.any { group.contains(it) } -> ChannelCategory.LOCAL
    else -> ChannelCategory.OTHER
}
@Composable internal fun latencyLabel(latencyMs: Long): String = if (latencyMs > 0L) {
        stringResource(R.string.latency_ms, latencyMs)
    } else { stringResource(R.string.latency_pending) }
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaybackDetailsSheet(now: NowPlaying, channel: IptvChannel?, rankStatus: String, epgStatus: String, scanned: Int, scanTotal: Int, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = FanqieColors.SurfaceLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = FanqieColors.Outline) },) {
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = Space.xl).padding(bottom = Space.xl)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(text = stringResource(R.string.playback_details), modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = onDismiss, modifier = Modifier.size(Space.xxxl)) {
                    Icon(imageVector = Icons.Rounded.Close, contentDescription = stringResource(R.string.close), tint = FanqieColors.OnSurfaceVariant)
                }
            }
            Spacer(modifier = Modifier.height(Space.l))
            val sourceTotal = channel?.urls?.size ?: now.rank
            val friendlyRank = rankStatus.replace("源排序：", "").replace("源排序", "").trim().ifBlank { rankStatus }
            val friendlyEpg = when {
                epgStatus.contains("不可用") -> stringResource(R.string.detail_epg_unavailable)
                epgStatus.contains("已加载") -> stringResource(R.string.detail_epg_ready)
                epgStatus.contains("加载") -> stringResource(R.string.detail_epg_loading)
                else -> epgStatus
            }
            DetailRow(stringResource(R.string.detail_channel), now.channelName)
            DetailRow(stringResource(R.string.detail_source), stringResource(R.string.detail_source_value, now.rank, sourceTotal))
            DetailRow(stringResource(R.string.detail_latency), latencyLabel(now.latencyMs))
            DetailRow(label = stringResource(R.string.detail_address), value = now.host, selectable = true)
            channel?.group?.let { group -> DetailRow(stringResource(R.string.detail_group), displayGroup(group))
            }
            DetailRow(stringResource(R.string.detail_ranking), friendlyRank)
            DetailRow(stringResource(R.string.detail_epg), friendlyEpg)
            DetailRow(label = stringResource(R.string.detail_scan), value = stringResource(R.string.scan_progress, scanned, scanTotal))
        }
    }
}
@Composable private fun DetailRow(label: String, value: String, selectable: Boolean = false) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = Space.s)) {
        Text(text = label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(modifier = Modifier.height(Space.xs))
        if (selectable) {
            SelectionContainer { Text(text = value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface) }
        } else { Text(text = value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface) }
    }
}
internal object IptvGridScrollState {
    val Saver: Saver<LazyGridState, Any> = listSaver(
        save = { state -> listOf(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
        },
        restore = { values -> LazyGridState(firstVisibleItemIndex = values[0].coerceAtLeast(0), firstVisibleItemScrollOffset = values[1].coerceAtLeast(0))
        },)
}
