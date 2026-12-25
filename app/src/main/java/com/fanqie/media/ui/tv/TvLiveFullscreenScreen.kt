package com.fanqie.media.ui.tv

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.fanqie.media.iptv.SwitchCoverPolicy
import com.fanqie.media.player.PlayerCinemaPrefs
import com.fanqie.media.player.PlayerRuntimeInspector
import com.fanqie.media.player.PlayerStreamStats
import com.fanqie.media.ui.theme.DesignTokens
import com.fanqie.media.ui.theme.TvDimens
import com.fanqie.media.ui.theme.TvPalette
import com.fanqie.media.ui.theme.TvShapes
import com.fanqie.media.ui.theme.TvTimers
import com.fanqie.media.ui.theme.TvType
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "FanqieTv"
private const val FULLSCREEN_MAX_FOCUS_FRAMES = 30
private const val OVERLAY_WIDTH_FRACTION = TvSelectorOverlayLogic.WIDTH_FRACTION

@OptIn(UnstableApi::class)
@Composable
fun TvLiveFullscreenScreen(
    state: TvLiveFullscreenState,
    player: ExoPlayer?,
    channels: List<TvLiveChannel>,
    onPlayChannel: (TvLiveChannel) -> Unit,
    onExitFullscreen: () -> Unit,
    onStateChange: (TvLiveFullscreenState) -> Unit,
    onOpenGuide: () -> Unit = {},
    categories: List<TvLiveCategory>? = null,
    categoryIndex: Int = 0,
    onCategoryChange: (Int) -> Unit = {},
    manualSourceUrls: Map<String, String> = emptyMap(),
    playingUrl: String? = null,
    onSelectSource: (TvLiveChannel, String?) -> Unit = { _, _ -> },
    onToggleFavorite: (TvLiveChannel) -> Unit = {},
    onOpenSearch: () -> Unit = {},
    keySink: MutableState<((android.view.KeyEvent) -> Boolean)?>? = null,
    playbackError: String? = null,
    onRetry: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    if (!state.fullscreenOpen) return
    val appContext = LocalContext.current
    val numbered = remember(channels) { TvLiveFullscreenLogic.numberedChannels(channels) }
    var keyEpoch by remember { mutableIntStateOf(0) }
    var bannerVisible by remember { mutableStateOf(true) }
    var bannerEpoch by remember { mutableIntStateOf(0) }
    var streamStats by remember { mutableStateOf(PlayerStreamStats()) }
    var isBuffering by remember(player) { mutableStateOf(false) }
    var clockText by remember { mutableStateOf(liveClockNow()) }
    val aspectMode = remember { PlayerCinemaPrefs.loadAspect(appContext) }

    val rootRequester = remember { FocusRequester() }
    var rootFocused by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val sourceListState = rememberLazyListState()

    // Auto-show and auto-hide live info banner on channel switch (fixes permanent subtitle obstruction!)
    LaunchedEffect(state.currentChannelId, bannerEpoch) {
        if (state.currentChannelId.isNotEmpty()) {
            bannerVisible = true
            delay(TvTimers.LIVE_BANNER_HIDE_MS)
            bannerVisible = false
        }
    }

    LaunchedEffect(state.fullscreenOpen) {
        while (state.fullscreenOpen) {
            clockText = liveClockNow()
            player?.let {
                streamStats = PlayerRuntimeInspector.inspectStats(it)
                isBuffering = it.playbackState == Player.STATE_BUFFERING
            }
            delay(2_000L)
        }
    }

    DisposableEffect(player) {
        val bound = player
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_IS_PLAYING_CHANGED)) {
                    isBuffering = player.playbackState == Player.STATE_BUFFERING
                }
                if (events.containsAny(Player.EVENT_VIDEO_SIZE_CHANGED, Player.EVENT_TRACKS_CHANGED)) {
                    streamStats = PlayerRuntimeInspector.inspectStats(player)
                }
            }
        }
        bound?.addListener(listener)
        onDispose { bound?.removeListener(listener) }
    }

    LaunchedEffect(state.fullscreenOpen) {
        repeat(FULLSCREEN_MAX_FOCUS_FRAMES) { attempt ->
            if (rootFocused) return@LaunchedEffect
            runCatching { rootRequester.requestFocus() }.onFailure {
                Log.w(TAG, "TVFULL_FOCUS retry=$attempt ${it.message}")
            }
            withFrameNanos { }
        }
        if (!rootFocused) Log.e(TAG, "TVFULL_FOCUS failed")
    }
    LaunchedEffect(state.numberInput, keyEpoch) {
        if (state.numberInput.isEmpty()) return@LaunchedEffect
        delay(TvLiveFullscreenLogic.numberInputTimeoutMs)
        onStateChange(TvLiveFullscreenFlow.clearNumberInput(state))
    }
    LaunchedEffect(state.overlayOpen, state.overlayCursor, numbered) {
        if (state.overlayOpen && !state.sourceOverlayOpen && numbered.isNotEmpty()) {
            listState.scrollToItem(state.overlayCursor.coerceIn(0, numbered.lastIndex))
        }
    }
    val sourceOverlayChannel = numbered.firstOrNull { it.id == state.currentChannelId } ?: numbered.getOrNull(state.overlayCursor)
    LaunchedEffect(state.sourceOverlayOpen, state.sourceCursor, sourceOverlayChannel?.id) {
        if (state.sourceOverlayOpen && sourceOverlayChannel != null) {
            val optionCount = TvLiveSourceFlow.options(sourceOverlayChannel).size
            if (optionCount > 0) {
                sourceListState.scrollToItem(state.sourceCursor.coerceIn(0, optionCount - 1))
            }
        }
    }
    val onBackLayer: () -> Unit = {
        val (next, layer) = TvLiveFullscreenFlow.back(state)
        Log.i(TAG, "TVFULL_BACK layer=$layer overlay=${state.overlayOpen}")
        when (layer) {
            TvLiveFullscreenLogic.LAYER_OVERLAY -> onStateChange(next)
            TvLiveSourceFlow.LAYER_SOURCE -> onStateChange(next)
            TvLiveFullscreenLogic.LAYER_FULLSCREEN -> {
                onStateChange(next)
                onExitFullscreen()
            }
            else -> Unit
        }
    }
    BackHandler(enabled = state.fullscreenOpen) { onBackLayer() }
    val switchCategory: (Int) -> Unit = { delta ->
        val count = categories?.size ?: 0
        if (count > 0) {
            val next = (categoryIndex + delta).coerceIn(0, count - 1)
            if (next != categoryIndex) {
                Log.i(TAG, "TVFULL_CATEGORY from=$categoryIndex to=$next")
                onCategoryChange(next)
            }
        }
    }
    val onRootKey: (TvKeyAction, Int?) -> Boolean = onRootKey@{ action, digit ->
        if (playbackError != null && !state.overlayOpen && action == TvKeyAction.Confirm) {
            Log.i(TAG, "TVFULL_RETRY playback_error_shown")
            onRetry()
            return@onRootKey true
        }
        if (action == TvKeyAction.PlayPause && player != null) {
            if (player.playWhenReady) player.pause() else player.play()
            bannerEpoch += 1
            return@onRootKey true
        }
        if (action == TvKeyAction.Menu && state.overlayOpen && !state.sourceOverlayOpen) {
            val channel = numbered.getOrNull(state.overlayCursor)
            if (channel != null) {
                Log.i(TAG, "TVFULL_FAVORITE_TOGGLE channel=${channel.id}")
                onToggleFavorite(channel)
            }
            return@onRootKey channel != null
        }
        if (action == TvKeyAction.Search && !state.sourceOverlayOpen) {
            Log.i(TAG, "TVFULL_SEARCH_OPEN")
            onOpenSearch()
            return@onRootKey true
        }
        if (state.sourceOverlayOpen) {
            if (action == TvKeyAction.Back) {
                onBackLayer()
                return@onRootKey true
            }
            val channel = sourceOverlayChannel
            val options = TvLiveSourceFlow.options(channel)
            val result = TvLiveSourceFlow.routeKey(state, action, digit, options)
            if (result.pickedIndex != null && channel != null) {
                val picked = options.getOrNull(result.pickedIndex)
                Log.i(TAG, "TVFULL_SOURCE_PICK channel=${channel.id} url=${picked ?: "auto"}")
                onSelectSource(channel, picked)
                bannerEpoch += 1
            }
            if (result.state != state) onStateChange(result.state)
            return@onRootKey result.consumed
        }
        val (next, switched, consumed) = TvLiveFullscreenFlow.routeKey(state = state, action = action, digit = digit, channels = numbered)
        when {
            !consumed -> false
            action == TvKeyAction.Back -> {
                onBackLayer()
                true
            }
            action == TvKeyAction.Menu || action == TvKeyAction.Guide -> {
                onOpenGuide()
                true
            }
            action == TvKeyAction.DpadLeft -> {
                switchCategory(-1)
                true
            }
            action == TvKeyAction.DpadRight -> {
                switchCategory(1)
                true
            }
            else -> {
                keyEpoch += 1
                if (next.sourceOverlayOpen && !state.sourceOverlayOpen) {
                    val channel = numbered.firstOrNull { it.id == state.currentChannelId } ?: numbered.getOrNull(state.overlayCursor)
                    val cursor = TvLiveSourceFlow.initialCursor(
                        channel = channel,
                        playingUrl = playingUrl,
                        manualUrl = channel?.let { manualSourceUrls[it.id] },
                    )
                    Log.i(TAG, "TVFULL_SOURCE_OPEN channel=${channel?.id ?: "-"} cursor=$cursor")
                    onStateChange(next.copy(sourceCursor = cursor))
                } else {
                    if (switched != null) {
                        val viaNumber = digit == null && state.numberInput.isNotEmpty()
                        Log.i(
                            TAG,
                            if (viaNumber) {
                                "TVFULL_SWITCH number=${switched.number} id=${switched.id}"
                            } else {
                                "TVFULL_SWITCH instant=${switched.id} number=${switched.number}"
                            },
                        )
                        bannerEpoch += 1
                        onPlayChannel(switched)
                    }
                    onStateChange(next)
                }
                true
            }
        }
    }
    val routeKeyToScreen: (android.view.KeyEvent) -> Boolean = { event ->
        if (event.action != android.view.KeyEvent.ACTION_DOWN) {
            false
        } else {
            onRootKey(tvKeyActionOf(Key(event.keyCode)), digitOfKeyCode(event.keyCode))
        }
    }
    DisposableEffect(onRootKey, keySink) {
        keySink?.value = routeKeyToScreen
        onDispose { keySink?.value = null }
    }
    BoxWithConstraints(
        modifier = modifier.fillMaxSize().background(TvPalette.Player).focusRequester(rootRequester)
            .onFocusChanged { rootFocused = it.isFocused }.focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                onRootKey(tvKeyActionOf(event.key), digitOfKeyCode(event.key.keyCode.toInt()))
            },
    ) {
        val geometry = rememberTvPlayerGeometry(maxWidth, maxHeight)
        val scaled = TvDimens.LocalTvScaled.current
        val overlayWidth = maxWidth * OVERLAY_WIDTH_FRACTION
        if (player != null) {
            AndroidView(
                factory = { context ->
                    PlayerView(context).apply {
                        useController = false
                        setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                        setKeepContentOnPlayerReset(SwitchCoverPolicy.KEEP_LAST_FRAME)
                        setBackgroundColor(TvPalette.Player.toArgb())
                        resizeMode = aspectMode.resizeMode()
                        isFocusable = false
                        isFocusableInTouchMode = false
                        isClickable = false
                        setOnKeyListener { _, _, event -> routeKeyToScreen(event) }
                    }
                },
                update = { view ->
                    view.player = player
                    view.resizeMode = aspectMode.resizeMode()
                },
                onRelease = { view -> view.player = null },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // ---- Auto-hiding Cinema Live Channel Banner (no permanent subtitle obstruction!) ----
        val current = numbered.firstOrNull { it.id == state.currentChannelId }
        AnimatedVisibility(
            visible = current != null && (bannerVisible || state.overlayOpen) && playbackError == null,
            enter = fadeIn(tween(DesignTokens.Motion.MEDIUM_MS)),
            exit = fadeOut(tween(DesignTokens.Motion.MEDIUM_MS)),
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
        ) {
            if (current != null) {
                Box(
                    modifier = Modifier.fillMaxWidth().background(
                        // craft-lint: ignore D005 - cinema live banner scrim for legibility.
                        Brush.verticalGradient(listOf(Color.Transparent, TvPalette.PlayerBottomScrim)),
                    ),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = geometry.safeHorizontal, vertical = geometry.safeVertical),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(geometry.gapS),
                            ) {
                                Box(modifier = Modifier.size(scaled.playerLiveDotSize).clip(CircleShape).background(TvPalette.Live))
                                if (current.number > 0) {
                                    Box(
                                        modifier = Modifier.clip(TvShapes.Control).background(TvPalette.PrimaryContainer)
                                            .padding(horizontal = geometry.gapS, vertical = geometry.gapXs),
                                    ) {
                                        Text(
                                            text = current.number.toString().padStart(3, '0'),
                                            style = TvType.Badge,
                                            color = TvPalette.Primary,
                                            maxLines = 1,
                                        )
                                    }
                                }
                                Text(
                                    text = current.name,
                                    style = TvType.SectionTitle,
                                    color = TvPalette.OnSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                streamStats.resolutionBadge?.let { res ->
                                    Box(
                                        modifier = Modifier.clip(TvShapes.Control).background(TvPalette.PlayerBadgeBg)
                                            .border(TvDimens.ToggleStrokeWidth, TvPalette.Primary, TvShapes.Control)
                                            .padding(horizontal = geometry.gapS, vertical = geometry.gapXs),
                                    ) {
                                        Text(text = res, style = TvType.Aux, color = TvPalette.Primary, maxLines = 1)
                                    }
                                }
                                streamStats.fpsBadge?.let { fps ->
                                    Box(
                                        modifier = Modifier.clip(TvShapes.Control).background(TvPalette.CinemaGlass)
                                            .padding(horizontal = geometry.gapS, vertical = geometry.gapXs),
                                    ) {
                                        Text(text = fps, style = TvType.Aux, color = TvPalette.OnSurfaceVariant, maxLines = 1)
                                    }
                                }
                            }
                            Spacer(Modifier.height(geometry.gapXs))
                            TvEpgLine(program = current.epgProgram, style = TvType.BodySecondary)
                        }
                        if (!state.overlayOpen) {
                            Spacer(Modifier.width(geometry.gapL))
                            Column(horizontalAlignment = Alignment.End) {
                                if (clockText.isNotBlank()) {
                                    Text(text = clockText, style = TvType.Label, color = TvPalette.OnSurface, maxLines = 1)
                                    Spacer(Modifier.height(geometry.gapXs))
                                }
                                Text(text = "OK 频道 · 菜单 节目单 · 上下换台", style = TvType.Aux, color = TvPalette.OnSurfaceVariant, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }

        // ---- Live Channel Number Input Pill ----
        if (state.numberInput.isNotEmpty()) {
            Box(
                modifier = Modifier.align(Alignment.TopEnd).padding(geometry.safeHorizontal)
                    .clip(TvShapes.Control).background(TvPalette.CinemaGlass)
                    .border(TvDimens.ToggleStrokeWidth, TvPalette.Primary, TvShapes.Control)
                    .padding(horizontal = geometry.gapL, vertical = geometry.gapS),
            ) {
                Text(text = state.numberInput, style = TvType.PageTitle, color = TvPalette.Primary)
            }
        }

        // ---- Live Buffering Pill ----
        if (isBuffering && playbackError == null && !state.overlayOpen) {
            Row(
                modifier = Modifier.align(Alignment.Center).clip(TvShapes.Control).background(TvPalette.CinemaGlass)
                    .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, TvShapes.Control)
                    .padding(horizontal = geometry.gapXl, vertical = geometry.gapM),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(geometry.gapM),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(geometry.gapXl), color = TvPalette.Primary, strokeWidth = TvDimens.LiveProgressHeight * geometry.scale)
                Text(text = "正在连接直播信号…", style = TvType.BodySecondary, color = TvPalette.OnSurface)
            }
        }

        if (playbackError != null && !state.overlayOpen) {
            Column(
                modifier = Modifier.align(Alignment.Center).clip(RoundedCornerShape(TvShapes.CardRadius))
                    .background(TvPalette.CinemaGlass)
                    .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, RoundedCornerShape(TvShapes.CardRadius))
                    .padding(horizontal = geometry.gapL, vertical = geometry.gapM),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(text = TvPlayerCopy.ERROR_TITLE, style = TvType.SectionTitle, color = TvPalette.OnSurface)
                Spacer(Modifier.height(geometry.gapXs))
                Text(text = playbackError, style = TvType.BodySecondary, color = TvPalette.OnSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(geometry.gapXs))
                Text(text = "按 OK 重试 · 上下键换台", style = TvType.BodySecondary, color = TvPalette.Primary)
            }
        }
        if (state.overlayOpen && !state.sourceOverlayOpen) {
            TvSelectorOverlay(
                rows = TvSelectorOverlayLogic.channelRows(channels = numbered, highlightIndex = state.overlayCursor, playingId = state.currentChannelId),
                listState = listState,
                overlayWidth = overlayWidth,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(geometry.gapXs)) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(geometry.gapXs)) {
                        if (categories != null) {
                            categories.forEachIndexed { index, category ->
                                val selected = index == categoryIndex
                                Text(
                                    text = category.label,
                                    style = TvType.Label,
                                    color = if (selected) TvPalette.Primary else TvPalette.OnSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.clip(TvShapes.Control)
                                        .background(if (selected) TvPalette.PrimaryContainer else Color.Transparent)
                                        .padding(horizontal = geometry.gapM, vertical = geometry.gapXs),
                                )
                            }
                        }
                    }
                    Text(text = "左右切分类 · 确认换源 · 菜单键收藏", style = TvType.Aux, color = TvPalette.OnSurfaceVariant)
                }
            }
        }
        if (state.sourceOverlayOpen) {
            val sourceChannel = sourceOverlayChannel
            if (sourceChannel != null) {
                val sourceRows = TvSelectorOverlayLogic.liveSourceRows(
                    channel = sourceChannel,
                    manualUrl = manualSourceUrls[sourceChannel.id],
                    playingUrl = playingUrl ?: sourceChannel.playUrl,
                    highlightIndex = state.sourceCursor,
                )
                TvSelectorOverlay(
                    rows = sourceRows,
                    listState = sourceListState,
                    overlayWidth = overlayWidth,
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "播放源 · ${sourceChannel.name}",
                            style = TvType.SectionTitle,
                            color = TvPalette.OnSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(geometry.gapXs))
                        Text(
                            text = "上下选源 · OK 确认 · BACK 返回频道",
                            style = TvType.Aux,
                            color = TvPalette.OnSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

internal const val DIGIT_ZERO_KEYCODE = 7
internal const val DIGIT_NINE_KEYCODE = 16
internal val KeyEventDigitRange: IntRange = DIGIT_ZERO_KEYCODE..DIGIT_NINE_KEYCODE
internal fun digitOfKeyCode(keyCode: Int): Int? = if (keyCode in KeyEventDigitRange) keyCode - DIGIT_ZERO_KEYCODE else null

private fun liveClockNow(): String =
    runCatching { SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()) }.getOrDefault("")
