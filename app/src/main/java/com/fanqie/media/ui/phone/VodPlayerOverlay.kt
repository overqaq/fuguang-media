package com.fanqie.media.ui.phone

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color as AndroidColor
import android.os.BatteryManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.fanqie.media.R
import com.fanqie.media.player.MediaTrackChoice
import com.fanqie.media.player.NoSpeedMenuPlayer
import com.fanqie.media.player.PlaybackSpeedPrefs
import com.fanqie.media.player.PlaybackSpeeds
import com.fanqie.media.player.PlayerCinemaPrefs
import com.fanqie.media.player.PlayerRuntimeInspector
import com.fanqie.media.player.PlayerStreamStats
import com.fanqie.media.player.SkipSegmentOptions
import com.fanqie.media.player.SleepTimerOption
import com.fanqie.media.player.VideoAspectMode
import com.fanqie.media.ui.theme.DesignTokens
import com.fanqie.media.ui.theme.FanqieColors
import com.fanqie.media.ui.theme.FanqieText
import com.fanqie.media.ui.theme.Space
import com.fanqie.media.vod.VodEpisodeUi
import com.fanqie.media.vod.VodPlayUi
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val BOOST_HOLD_MS = 350L
private const val GESTURE_HUD_HOLD_MS = 750L
private const val CONTROLS_AUTO_HIDE_MS = 4_500L
private const val LOCK_HINT_HIDE_MS = 2_800L
private const val TOAST_HOLD_MS = 3_800L
private const val DOUBLE_TAP_PULSE_MS = 650L

private enum class PlayerSheetTab(val label: String) {
    EPISODES("选集"),
    SPEED("倍速"),
    SETTINGS("画面与功能"),
    INFO("音轨与信息"),
}

private data class SkipUndoToast(val message: String, val undoPositionMs: Long)

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun VodPlayerOverlay(
    state: VodPlayUi,
    player: ExoPlayer?,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    onSwitchSource: () -> Unit,
    onToggleDrawer: () -> Unit,
    onSelectEpisode: (Int) -> Unit,
    onPlayNextNow: () -> Unit = {},
    onCancelAutoNext: () -> Unit = {},
    onAutoNextToggle: (Boolean) -> Unit = {},
    inPipMode: Boolean = false,
    onEnterPip: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val appContext = LocalContext.current
    var userSpeed by remember { mutableFloatStateOf(PlaybackSpeedPrefs.load(appContext)) }
    var aspectMode by remember { mutableStateOf(PlayerCinemaPrefs.loadAspect(appContext)) }
    var skipIntroSec by remember { mutableIntStateOf(PlayerCinemaPrefs.loadSkipIntroSeconds(appContext)) }
    var skipOutroSec by remember { mutableIntStateOf(PlayerCinemaPrefs.loadSkipOutroSeconds(appContext)) }
    var sleepTimer by remember { mutableStateOf(SleepTimerOption.OFF) }
    var sleepEndAtMs by remember { mutableLongStateOf(0L) }
    var sleepRemainingMs by remember { mutableLongStateOf(0L) }

    var controlsVisible by remember { mutableStateOf(true) }
    var controlsTouchEpoch by remember { mutableIntStateOf(0) }
    var locked by remember { mutableStateOf(false) }
    var lockButtonVisible by remember { mutableStateOf(false) }
    var boosting by remember { mutableStateOf(false) }
    var activeSheet by remember { mutableStateOf<PlayerSheetTab?>(null) }

    var gestureHud by remember { mutableStateOf<GestureHud?>(null) }
    var seekHud by remember { mutableStateOf<SeekPreviewHud?>(null) }
    var episodeSwipeHint by remember { mutableStateOf<String?>(null) }
    var pulseHud by remember { mutableStateOf<Pair<DoubleTapRegion, String>?>(null) }
    var cinemaToast by remember { mutableStateOf<String?>(null) }
    var skipUndo by remember { mutableStateOf<SkipUndoToast?>(null) }

    var isPlaying by remember(player) { mutableStateOf(player?.isPlaying == true) }
    var isBuffering by remember(player) { mutableStateOf(player?.playbackState == Player.STATE_BUFFERING) }
    var livePositionMs by remember { mutableLongStateOf(state.positionMs) }
    var liveDurationMs by remember { mutableLongStateOf(state.durationMs) }
    var streamStats by remember { mutableStateOf(PlayerStreamStats()) }
    var audioTracks by remember { mutableStateOf<List<MediaTrackChoice>>(emptyList()) }
    var subtitleTracks by remember { mutableStateOf<List<MediaTrackChoice>>(emptyList()) }
    var introSkippedEpisodeKey by remember { mutableStateOf("") }
    var outroTriggeredEpisodeKey by remember { mutableStateOf("") }
    var clockText by remember { mutableStateOf(currentClockText()) }
    var batteryPercent by remember { mutableIntStateOf(readBatteryPercent(appContext)) }

    val playerHolder = remember { arrayOfNulls<ExoPlayer>(1) }
    val seekStartPosHolder = remember { longArrayOf(0L) }
    val seekDurationHolder = remember { longArrayOf(0L) }
    val seekTargetHolder = remember { longArrayOf(0L) }

    val currentLocked by rememberUpdatedState(locked)
    val currentControlsVisible by rememberUpdatedState(controlsVisible)
    val currentSheet by rememberUpdatedState(activeSheet)
    val sheetOpen = state.drawerOpen || activeSheet != null

    PlayerImmersiveBars(enabled = state.active)

    LaunchedEffect(state.drawerOpen) {
        if (state.drawerOpen) activeSheet = PlayerSheetTab.EPISODES
        else if (activeSheet == PlayerSheetTab.EPISODES) activeSheet = null
    }

    LaunchedEffect(gestureHud) {
        if (gestureHud != null) {
            delay(GESTURE_HUD_HOLD_MS)
            gestureHud = null
        }
    }
    LaunchedEffect(pulseHud) {
        if (pulseHud != null) {
            delay(DOUBLE_TAP_PULSE_MS)
            pulseHud = null
        }
    }
    LaunchedEffect(cinemaToast) {
        if (cinemaToast != null) {
            delay(TOAST_HOLD_MS)
            cinemaToast = null
        }
    }
    LaunchedEffect(skipUndo) {
        if (skipUndo != null) {
            delay(TOAST_HOLD_MS + 1_200L)
            skipUndo = null
        }
    }

    LaunchedEffect(controlsVisible, isPlaying, sheetOpen, locked, controlsTouchEpoch, seekHud) {
        if (controlsVisible && isPlaying && !sheetOpen && !locked && seekHud == null) {
            delay(CONTROLS_AUTO_HIDE_MS)
            controlsVisible = false
        }
    }

    LaunchedEffect(locked, lockButtonVisible, controlsTouchEpoch) {
        if (locked && lockButtonVisible) {
            delay(LOCK_HINT_HIDE_MS)
            lockButtonVisible = false
        }
    }

    LaunchedEffect(state.active) {
        while (state.active) {
            clockText = currentClockText()
            batteryPercent = readBatteryPercent(appContext)
            delay(30_000L)
        }
    }

    LaunchedEffect(player, state.active, state.currentEpisode, state.title, skipIntroSec, skipOutroSec, sleepTimer, sleepEndAtMs) {
        val episodeKey = "${state.title}#${state.currentEpisode}"
        while (state.active) {
            val p = player
            if (p != null) {
                isPlaying = p.isPlaying
                isBuffering = p.playbackState == Player.STATE_BUFFERING
                val pos = p.currentPosition.coerceAtLeast(0L)
                val dur = p.duration.coerceAtLeast(0L)
                livePositionMs = pos
                if (dur > 0L) liveDurationMs = dur
                streamStats = PlayerRuntimeInspector.inspectStats(p)
                if (currentSheet == PlayerSheetTab.INFO) {
                    audioTracks = PlayerRuntimeInspector.listTracks(p, C.TRACK_TYPE_AUDIO)
                    subtitleTracks = PlayerRuntimeInspector.listTracks(p, C.TRACK_TYPE_TEXT)
                }
                if (!state.loading && state.episodes.size > 1 && introSkippedEpisodeKey != episodeKey &&
                    SkipSegmentOptions.shouldAutoSkipIntro(skipIntroSec, pos, dur)
                ) {
                    introSkippedEpisodeKey = episodeKey
                    val targetMs = skipIntroSec * 1_000L
                    p.seekTo(targetMs)
                    livePositionMs = targetMs
                    skipUndo = SkipUndoToast("已自动跳过片头 ${SkipSegmentOptions.format(skipIntroSec)}", pos)
                }
                if (!state.loading && state.autoNextEnabled && state.episodes.size > 1 &&
                    state.autoNextIn == 0 && outroTriggeredEpisodeKey != episodeKey &&
                    SkipSegmentOptions.shouldTriggerOutroSkip(skipOutroSec, pos, dur)
                ) {
                    val nextEp = state.episodes.firstOrNull { it.index > state.currentEpisode }
                    if (nextEp != null) {
                        outroTriggeredEpisodeKey = episodeKey
                        if (sleepTimer == SleepTimerOption.END_OF_EPISODE) {
                            p.pause()
                            sleepTimer = SleepTimerOption.OFF
                            cinemaToast = "本集已播完，睡眠定时自动暂停"
                        } else {
                            cinemaToast = "已跳过片尾，即将播放 ${nextEp.name}"
                            onSelectEpisode(nextEp.index)
                        }
                    }
                }
                if (sleepTimer == SleepTimerOption.END_OF_EPISODE && p.playbackState == Player.STATE_ENDED) {
                    p.pause()
                    sleepTimer = SleepTimerOption.OFF
                    cinemaToast = "本集已播完，睡眠定时自动暂停"
                }
            }
            if (sleepTimer.durationMs > 0L && sleepEndAtMs > 0L) {
                val left = sleepEndAtMs - System.currentTimeMillis()
                if (left <= 0L) {
                    sleepRemainingMs = 0L
                    sleepEndAtMs = 0L
                    sleepTimer = SleepTimerOption.OFF
                    player?.pause()
                    cinemaToast = "睡眠定时已到，已自动暂停"
                    controlsVisible = true
                } else {
                    sleepRemainingMs = left
                }
            } else {
                sleepRemainingMs = 0L
            }
            delay(500L)
        }
    }

    DisposableEffect(Unit) {
        onDispose { resetBrightnessOf(appContext) }
    }

    fun closeSheets() {
        activeSheet = null
        if (state.drawerOpen) onToggleDrawer()
    }

    fun openSheet(tab: PlayerSheetTab) {
        controlsTouchEpoch++
        if (tab == PlayerSheetTab.INFO) {
            audioTracks = PlayerRuntimeInspector.listTracks(player, C.TRACK_TYPE_AUDIO)
            subtitleTracks = PlayerRuntimeInspector.listTracks(player, C.TRACK_TYPE_TEXT)
        }
        if (tab == PlayerSheetTab.EPISODES && !state.drawerOpen) {
            onToggleDrawer()
        } else if (tab != PlayerSheetTab.EPISODES && state.drawerOpen) {
            onToggleDrawer()
        }
        activeSheet = tab
    }

    fun cycleAspect() {
        val next = aspectMode.next()
        aspectMode = next
        PlayerCinemaPrefs.saveAspect(appContext, next)
        cinemaToast = "画面比例：${next.label}"
        controlsTouchEpoch++
    }

    fun pickSleepTimer(option: SleepTimerOption) {
        sleepTimer = option
        sleepEndAtMs = if (option.durationMs > 0L) System.currentTimeMillis() + option.durationMs else 0L
        sleepRemainingMs = option.durationMs
        cinemaToast = if (option == SleepTimerOption.OFF) "已关闭睡眠定时" else "睡眠定时：${option.label}"
        controlsTouchEpoch++
    }

    fun seekByDelta(deltaMs: Long, region: DoubleTapRegion) {
        val p = player ?: return
        val dur = p.duration.coerceAtLeast(liveDurationMs)
        val cur = p.currentPosition.coerceAtLeast(0L)
        val target = if (dur > 0L) (cur + deltaMs).coerceIn(0L, dur) else (cur + deltaMs).coerceAtLeast(0L)
        p.seekTo(target)
        livePositionMs = target
        val label = if (deltaMs > 0L) "+${deltaMs / 1000}秒" else "${deltaMs / 1000}秒"
        pulseHud = region to label
    }

    BackHandler(enabled = state.active) {
        when {
            locked -> {
                lockButtonVisible = true
                controlsTouchEpoch++
                cinemaToast = "屏幕已锁定，请先点击解锁"
            }
            sheetOpen -> closeSheets()
            else -> onClose()
        }
    }

    LaunchedEffect(player, userSpeed, boosting) {
        player?.playbackParameters = PlaybackSpeeds.parameters(userSpeed, boosting)
    }
    val controllerPlayer = remember(player) { player?.let { NoSpeedMenuPlayer(it) } }
    val speedForListener by rememberUpdatedState(userSpeed)
    val boostingForListener by rememberUpdatedState(boosting)
    DisposableEffect(player) {
        val bound = player
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED)) {
                    isPlaying = player.isPlaying
                    isBuffering = player.playbackState == Player.STATE_BUFFERING
                }
                if (events.containsAny(Player.EVENT_TRACKS_CHANGED, Player.EVENT_VIDEO_SIZE_CHANGED)) {
                    streamStats = PlayerRuntimeInspector.inspectStats(player)
                }
                if (!events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)) return
                val want = PlaybackSpeeds.parameters(speedForListener, boostingForListener)
                if (player.playbackParameters.speed != want.speed) player.playbackParameters = want
            }
        }
        bound?.addListener(listener)
        onDispose { bound?.removeListener(listener) }
    }

    val currentEpisodeIdx = state.episodes.indexOfFirst { it.index == state.currentEpisode }
    val prevEpisode = if (currentEpisodeIdx > 0) state.episodes[currentEpisodeIdx - 1] else null
    val nextEpisode = if (currentEpisodeIdx in 0 until state.episodes.lastIndex) state.episodes[currentEpisodeIdx + 1] else null
    val currentPortrait by rememberUpdatedState(state.portrait)
    val currentHasMultiEpisodes by rememberUpdatedState(state.episodes.size > 1)
    val currentPrevEpisode by rememberUpdatedState(prevEpisode)
    val currentNextEpisode by rememberUpdatedState(nextEpisode)
    val currentOnSelectEpisode by rememberUpdatedState(onSelectEpisode)

    Box(modifier = modifier.fillMaxSize().background(FanqieColors.Player)) {
        val config = LocalConfiguration.current
        val sidePanel = config.smallestScreenWidthDp >= 600 && config.screenWidthDp >= 840 && sheetOpen

        Box(Modifier.fillMaxSize().padding(end = if (sidePanel) 380.dp else 0.dp)) {
            if (player != null) {
                AndroidView(
                    factory = { context ->
                        PlayerView(context).apply {
                            useController = false
                            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                            setBackgroundColor(AndroidColor.BLACK)
                            resizeMode = aspectMode.resizeMode()
                            val handler = android.os.Handler(android.os.Looper.getMainLooper())
                            val boostOn = Runnable { if (!currentLocked) boosting = true }
                            val watcher = PlayerGestureWatcher(
                                context = context,
                                isLocked = { currentLocked },
                                onLevel = { zone, level ->
                                    when (zone) {
                                        GestureZone.BRIGHTNESS -> {
                                            setBrightnessOf(context, level)
                                            gestureHud = GestureHud("亮度", brightnessPercent(level))
                                        }
                                        GestureZone.VOLUME -> {
                                            setVolumeOf(context, level)
                                            gestureHud = GestureHud("音量", brightnessPercent(level))
                                        }
                                    }
                                },
                                onDragStart = {
                                    handler.removeCallbacks(boostOn)
                                    boosting = false
                                },
                                onDoubleTap = {
                                    playerHolder[0]?.let { if (it.isPlaying) it.pause() else it.play() }
                                },
                                onDoubleTapRegion = { region ->
                                    handler.removeCallbacks(boostOn)
                                    boosting = false
                                    when (region) {
                                        DoubleTapRegion.LEFT -> seekByDelta(-DOUBLE_TAP_SEEK_MS, DoubleTapRegion.LEFT)
                                        DoubleTapRegion.RIGHT -> seekByDelta(DOUBLE_TAP_SEEK_MS, DoubleTapRegion.RIGHT)
                                        DoubleTapRegion.CENTER -> {
                                            playerHolder[0]?.let {
                                                if (it.isPlaying) it.pause() else it.play()
                                                controlsTouchEpoch++
                                            }
                                        }
                                    }
                                },
                                onSingleTap = {
                                    if (currentLocked) {
                                        lockButtonVisible = !lockButtonVisible
                                        controlsTouchEpoch++
                                    } else {
                                        controlsVisible = !currentControlsVisible
                                        controlsTouchEpoch++
                                    }
                                },
                                onSeekStart = {
                                    handler.removeCallbacks(boostOn)
                                    boosting = false
                                    val p = playerHolder[0]
                                    seekStartPosHolder[0] = p?.currentPosition?.coerceAtLeast(0L) ?: 0L
                                    seekDurationHolder[0] = p?.duration?.coerceAtLeast(0L) ?: 0L
                                    seekTargetHolder[0] = seekStartPosHolder[0]
                                },
                                onSeekDrag = { dx, widthPx ->
                                    val dur = seekDurationHolder[0]
                                    if (dur > 0L) {
                                        val delta = seekDeltaFromDrag(dx, widthPx, dur)
                                        val target = (seekStartPosHolder[0] + delta).coerceIn(0L, dur)
                                        seekTargetHolder[0] = target
                                        seekHud = SeekPreviewHud(target, dur, target - seekStartPosHolder[0])
                                    }
                                },
                                onSeekEnd = { commit ->
                                    val target = seekTargetHolder[0]
                                    if (commit && seekHud != null) {
                                        playerHolder[0]?.seekTo(target)
                                        livePositionMs = target
                                    }
                                    seekHud = null
                                },
                                enablePortraitEpisodeSwipe = { currentPortrait && currentHasMultiEpisodes },
                                onVerticalEpisodeSwipePreview = { dy ->
                                    episodeSwipeHint = when {
                                        dy < -40f -> currentNextEpisode?.let { "松手切换下一集：${it.name}" } ?: "已是最后一集"
                                        dy > 40f -> currentPrevEpisode?.let { "松手切换上一集：${it.name}" } ?: "已是第一集"
                                        else -> null
                                    }
                                },
                                onVerticalEpisodeSwipeEnd = { dir ->
                                    episodeSwipeHint = null
                                    when {
                                        dir > 0 -> {
                                            val target = currentNextEpisode
                                            if (target != null) {
                                                cinemaToast = "切换至 ${target.name}"
                                                currentOnSelectEpisode(target.index)
                                            } else {
                                                cinemaToast = "已是最后一集"
                                            }
                                        }
                                        dir < 0 -> {
                                            val target = currentPrevEpisode
                                            if (target != null) {
                                                cinemaToast = "切换至 ${target.name}"
                                                currentOnSelectEpisode(target.index)
                                            } else {
                                                cinemaToast = "已是第一集"
                                            }
                                        }
                                    }
                                },
                            )
                            setOnTouchListener { view, event ->
                                val handled = watcher.onTouch(view, event)
                                when (event.actionMasked) {
                                    android.view.MotionEvent.ACTION_DOWN -> {
                                        if (!currentLocked && !inBottomReservedZone(event.y, view.height)) {
                                            handler.postDelayed(boostOn, BOOST_HOLD_MS)
                                        }
                                    }
                                    android.view.MotionEvent.ACTION_UP,
                                    android.view.MotionEvent.ACTION_CANCEL -> {
                                        handler.removeCallbacks(boostOn)
                                        boosting = false
                                    }
                                }
                                handled
                            }
                        }
                    },
                    update = { view ->
                        playerHolder[0] = player
                        view.player = controllerPlayer
                        view.resizeMode = aspectMode.resizeMode()
                    },
                    onRelease = { view -> view.player = null },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // ---- Top Cinema Bar (synchronized auto-hide!) ----
            AnimatedVisibility(
                visible = controlsVisible && !locked && !inPipMode && state.error == null,
                enter = fadeIn(tween(DesignTokens.Motion.MEDIUM_MS)) + slideInVertically(tween(DesignTokens.Motion.MEDIUM_MS)) { -it / 3 },
                exit = fadeOut(tween(DesignTokens.Motion.MEDIUM_MS)) + slideOutVertically(tween(DesignTokens.Motion.MEDIUM_MS)) { -it / 3 },
                modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier.fillMaxWidth().background(
                        // craft-lint: ignore D005 - top cinema scrim for control legibility over video.
                        Brush.verticalGradient(listOf(FanqieColors.PlayerScrimTop, Color.Transparent)),
                    ),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = Space.m, vertical = Space.s),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CinemaCircleIconButton(onClick = onClose, contentDescription = stringResource(R.string.vod_player_close)) {
                            Icon(Icons.Rounded.ArrowBack, contentDescription = null, tint = FanqieColors.OnMedia, modifier = Modifier.size(22.dp))
                        }
                        Spacer(Modifier.width(Space.s))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                                Text(
                                    text = state.title,
                                    style = FanqieText.PlayerTitle,
                                    color = FanqieColors.OnMedia,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                streamStats.resolutionBadge?.let { badge ->
                                    CinemaTechBadge(label = badge, highlight = badge == "4K" || badge == "2K")
                                }
                                streamStats.fpsBadge?.let { fps ->
                                    CinemaTechBadge(label = fps, highlight = false)
                                }
                                if (sleepTimer != SleepTimerOption.OFF) {
                                    val timerText = if (sleepTimer.endOfEpisode) "播完停" else PlayerRuntimeInspector.formatRemainingTimer(sleepRemainingMs)
                                    CinemaTechBadge(label = timerText, highlight = true)
                                }
                                if (state.portrait && state.episodes.size > 1) {
                                    CinemaTechBadge(label = "中区上下滑切集", highlight = false)
                                }
                            }
                            val meta = buildList {
                                if (state.episodeLabel.isNotBlank()) add(state.episodeLabel)
                                if (state.sourceName.isNotBlank()) add(state.sourceName)
                                if (streamStats.videoCodec.isNotBlank()) add(streamStats.videoCodec)
                            }.joinToString(" · ")
                            if (meta.isNotBlank()) {
                                Text(
                                    text = meta,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = FanqieColors.OnMediaMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = Space.xxs),
                                )
                            }
                        }
                        Spacer(Modifier.width(Space.s))
                        // Clock & Battery Cinema Pill
                        Surface(
                            color = FanqieColors.PlayerGlass,
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = Space.m, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Space.s),
                            ) {
                                Text(text = clockText, style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnMedia)
                                if (batteryPercent in 0..100) {
                                    Text(
                                        text = "$batteryPercent%",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (batteryPercent <= 15) FanqieColors.Danger else FanqieColors.OnMediaMuted,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.width(Space.s))
                        if (onEnterPip != null) {
                            CinemaPillAction(label = "小窗", onClick = onEnterPip)
                            Spacer(Modifier.width(Space.xs))
                        }
                        CinemaPillAction(label = aspectMode.shortLabel, onClick = ::cycleAspect)
                        Spacer(Modifier.width(Space.xs))
                        CinemaCircleIconButton(onClick = { openSheet(PlayerSheetTab.SETTINGS) }, contentDescription = "更多设置") {
                            Icon(Icons.Rounded.Settings, contentDescription = null, tint = FanqieColors.OnMedia, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }

            // ---- Center Cinema Play / Rewind / Forward Cluster ----
            AnimatedVisibility(
                visible = controlsVisible && !locked && !inPipMode && !state.loading && state.error == null && seekHud == null && gestureHud == null,
                enter = fadeIn(tween(DesignTokens.Motion.MEDIUM_MS)),
                exit = fadeOut(tween(DesignTokens.Motion.MEDIUM_MS)),
                modifier = Modifier.align(Alignment.Center),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(Space.xxl),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        onClick = { seekByDelta(-DOUBLE_TAP_SEEK_MS, DoubleTapRegion.LEFT); controlsTouchEpoch++ },
                        shape = CircleShape,
                        color = FanqieColors.PlayerGlass,
                        border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                        modifier = Modifier.size(52.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("-10s", style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnMedia)
                        }
                    }
                    Surface(
                        onClick = {
                            player?.let { if (it.isPlaying) it.pause() else it.play() }
                            controlsTouchEpoch++
                        },
                        shape = CircleShape,
                        color = FanqieColors.Primary,
                        modifier = Modifier.size(68.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painter = painterResource(if (isPlaying) R.drawable.ic_player_pause else R.drawable.ic_player_play),
                                contentDescription = if (isPlaying) stringResource(R.string.player_pause) else stringResource(R.string.player_play),
                                tint = FanqieColors.OnPrimary,
                                modifier = Modifier.size(32.dp),
                            )
                        }
                    }
                    Surface(
                        onClick = { seekByDelta(DOUBLE_TAP_SEEK_MS, DoubleTapRegion.RIGHT); controlsTouchEpoch++ },
                        shape = CircleShape,
                        color = FanqieColors.PlayerGlass,
                        border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                        modifier = Modifier.size(52.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("+10s", style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnMedia)
                        }
                    }
                }
            }

            // ---- Left-edge Lock / Unlock Floating Button ----
            AnimatedVisibility(
                visible = !inPipMode && ((controlsVisible && !locked && state.error == null) || (locked && lockButtonVisible)),
                enter = fadeIn(tween(DesignTokens.Motion.SHORT_MS)),
                exit = fadeOut(tween(DesignTokens.Motion.SHORT_MS)),
                modifier = Modifier.align(Alignment.CenterStart).padding(start = Space.l),
            ) {
                Surface(
                    onClick = {
                        locked = !locked
                        controlsVisible = !locked
                        lockButtonVisible = locked
                        controlsTouchEpoch++
                        cinemaToast = if (locked) "已锁定屏幕，防止误触" else "屏幕已解锁"
                    },
                    shape = CircleShape,
                    color = if (locked) FanqieColors.PrimaryContainer else FanqieColors.PlayerGlass,
                    border = BorderStroke(1.dp, if (locked) FanqieColors.Primary else FanqieColors.CinemaGlassBorder),
                    modifier = Modifier.size(48.dp),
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

            // ---- Bottom Cinema Scrubber & Action Deck ----
            AnimatedVisibility(
                visible = controlsVisible && !locked && !inPipMode && state.error == null,
                enter = fadeIn(tween(DesignTokens.Motion.MEDIUM_MS)) + slideInVertically(tween(DesignTokens.Motion.MEDIUM_MS)) { it / 3 },
                exit = fadeOut(tween(DesignTokens.Motion.MEDIUM_MS)) + slideOutVertically(tween(DesignTokens.Motion.MEDIUM_MS)) { it / 3 },
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier.fillMaxWidth().background(
                        // craft-lint: ignore D005 - bottom cinema scrim for scrubber & control legibility.
                        Brush.verticalGradient(listOf(Color.Transparent, FanqieColors.PlayerScrimBottom)),
                    ),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().navigationBarsPadding()
                            .padding(start = Space.l, end = Space.l, top = Space.xl, bottom = Space.m),
                    ) {
                        CinemaScrubber(
                            positionMs = livePositionMs,
                            bufferedMs = streamStats.bufferedPositionMs,
                            durationMs = liveDurationMs,
                            onScrubStart = { controlsTouchEpoch++ },
                            onScrubChange = { target ->
                                livePositionMs = target
                                controlsTouchEpoch++
                            },
                            onScrubEnd = { target ->
                                player?.seekTo(target)
                                livePositionMs = target
                                controlsTouchEpoch++
                            },
                        )
                        Spacer(Modifier.height(Space.xs))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = {
                                    player?.let { if (it.isPlaying) it.pause() else it.play() }
                                    controlsTouchEpoch++
                                },
                            ) {
                                Icon(
                                    painter = painterResource(if (isPlaying) R.drawable.ic_player_pause else R.drawable.ic_player_play),
                                    contentDescription = if (isPlaying) stringResource(R.string.player_pause) else stringResource(R.string.player_play),
                                    tint = FanqieColors.OnMedia,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                            if (prevEpisode != null) {
                                IconButton(onClick = { onSelectEpisode(prevEpisode.index); controlsTouchEpoch++ }) {
                                    Icon(Icons.Rounded.KeyboardArrowLeft, contentDescription = "上一集", tint = FanqieColors.OnMedia)
                                }
                            }
                            if (nextEpisode != null) {
                                IconButton(onClick = { onSelectEpisode(nextEpisode.index); controlsTouchEpoch++ }) {
                                    Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = "下一集", tint = FanqieColors.OnMedia)
                                }
                            }
                            Text(
                                text = "${PlayerRuntimeInspector.formatDuration(livePositionMs)} / ${PlayerRuntimeInspector.formatDuration(liveDurationMs)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = FanqieColors.OnMediaMuted,
                                maxLines = 1,
                            )
                            Spacer(Modifier.weight(1f))
                            Row(horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalAlignment = Alignment.CenterVertically) {
                                if (state.canSwitch) {
                                    CinemaPillAction(
                                        label = stringResource(R.string.vod_player_switch_action),
                                        onClick = { onSwitchSource(); controlsTouchEpoch++ },
                                    )
                                }
                                CinemaPillAction(
                                    label = if (userSpeed == PlaybackSpeeds.NORMAL) "倍速" else PlaybackSpeeds.label(userSpeed),
                                    highlighted = userSpeed != PlaybackSpeeds.NORMAL,
                                    onClick = { openSheet(PlayerSheetTab.SPEED) },
                                )
                                if (state.episodes.size > 1) {
                                    CinemaPillAction(
                                        label = stringResource(R.string.vod_player_episodes),
                                        onClick = { openSheet(PlayerSheetTab.EPISODES) },
                                    )
                                }
                                CinemaPillAction(
                                    label = "信息",
                                    onClick = { openSheet(PlayerSheetTab.INFO) },
                                )
                            }
                        }
                    }
                }
            }

            // ---- Top Status Toasts: 2x Boost / Source Switch / General Toast ----
            Column(
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = Space.l),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Space.xs),
            ) {
                if (boosting) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = FanqieColors.PlayerGlassStrong,
                        border = BorderStroke(1.dp, FanqieColors.Primary),
                    ) {
                        Text(
                            text = "${PlaybackSpeeds.label(PlaybackSpeeds.BOOST)}快放中 »",
                            style = MaterialTheme.typography.labelLarge,
                            color = FanqieColors.Primary,
                            modifier = Modifier.padding(horizontal = Space.l, vertical = Space.s),
                        )
                    }
                }
                if (state.switching && state.error == null) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = FanqieColors.PlayerGlassStrong,
                        border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = Space.l, vertical = Space.s),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Space.s),
                        ) {
                            Text(text = stringResource(R.string.vod_player_switch_note), style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnMedia)
                            if (state.switchSourceName.isNotBlank()) {
                                Text(
                                    text = state.switchSourceName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = FanqieColors.Primary,
                                )
                            }
                        }
                    }
                }
                cinemaToast?.let { msg ->
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = FanqieColors.PlayerGlassStrong,
                        border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.labelMedium,
                            color = FanqieColors.OnMedia,
                            modifier = Modifier.padding(horizontal = Space.l, vertical = Space.s),
                        )
                    }
                }
            }

            // ---- Skip-Intro Undo Pill ----
            skipUndo?.let { undo ->
                Surface(
                    modifier = Modifier.align(Alignment.BottomStart).navigationBarsPadding()
                        .padding(start = Space.l, bottom = if (controlsVisible) 108.dp else Space.xl),
                    shape = RoundedCornerShape(50),
                    color = FanqieColors.PlayerGlassStrong,
                    border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                ) {
                    Row(
                        modifier = Modifier.padding(start = Space.l, end = Space.xs, top = Space.xxs, bottom = Space.xxs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text = undo.message, style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnMedia)
                        TextButton(
                            onClick = {
                                player?.seekTo(undo.undoPositionMs)
                                livePositionMs = undo.undoPositionMs
                                skipUndo = null
                            },
                        ) { Text("撤销", color = FanqieColors.Primary) }
                    }
                }
            }

            // ---- Portrait Short-Drama Episode Swipe Preview HUD ----
            episodeSwipeHint?.let { hint ->
                Surface(
                    modifier = Modifier.align(Alignment.Center),
                    shape = RoundedCornerShape(50),
                    color = FanqieColors.PlayerHudBg,
                    border = BorderStroke(1.dp, FanqieColors.Primary),
                ) {
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.titleSmall,
                        color = FanqieColors.OnMedia,
                        modifier = Modifier.padding(horizontal = Space.xl, vertical = Space.m),
                    )
                }
            }

            // ---- Horizontal Swipe Seek Preview HUD ----
            seekHud?.let { hud ->
                Surface(
                    modifier = Modifier.align(Alignment.Center),
                    shape = RoundedCornerShape(16.dp),
                    color = FanqieColors.PlayerHudBg,
                    border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = Space.xl, vertical = Space.l),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val deltaSec = hud.deltaMs / 1000L
                        val sign = if (deltaSec >= 0L) "+" else ""
                        Text(
                            text = "${sign}${deltaSec}秒",
                            style = MaterialTheme.typography.labelLarge,
                            color = FanqieColors.Primary,
                        )
                        Spacer(Modifier.height(Space.xs))
                        Text(
                            text = "${PlayerRuntimeInspector.formatDuration(hud.targetMs)} / ${PlayerRuntimeInspector.formatDuration(hud.durationMs)}",
                            style = MaterialTheme.typography.titleMedium,
                            color = FanqieColors.OnMedia,
                        )
                        Spacer(Modifier.height(Space.m))
                        val progress = if (hud.durationMs > 0L) (hud.targetMs.toFloat() / hud.durationMs).coerceIn(0f, 1f) else 0f
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.width(168.dp).height(4.dp).clip(RoundedCornerShape(2.dp)),
                            color = FanqieColors.Primary,
                            trackColor = FanqieColors.PlayerTrackBg,
                        )
                    }
                }
            }

            // ---- Double-Tap Left/Right Seek Pulse ----
            pulseHud?.let { (region, label) ->
                val alignment = when (region) {
                    DoubleTapRegion.LEFT -> Alignment.CenterStart
                    DoubleTapRegion.RIGHT -> Alignment.CenterEnd
                    DoubleTapRegion.CENTER -> Alignment.Center
                }
                Surface(
                    modifier = Modifier.align(alignment).padding(horizontal = Space.xxl),
                    shape = RoundedCornerShape(50),
                    color = FanqieColors.PlayerHudBg,
                    border = BorderStroke(1.dp, FanqieColors.Primary),
                ) {
                    Text(
                        text = if (region == DoubleTapRegion.LEFT) "« $label" else "$label »",
                        style = MaterialTheme.typography.titleSmall,
                        color = FanqieColors.Primary,
                        modifier = Modifier.padding(horizontal = Space.l, vertical = Space.s),
                    )
                }
            }

            // ---- Brightness / Volume Vertical Drag HUD ----
            gestureHud?.let { hud ->
                Surface(
                    modifier = Modifier.align(Alignment.Center),
                    shape = RoundedCornerShape(16.dp),
                    color = FanqieColors.PlayerHudBg,
                    border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = Space.xl, vertical = Space.l),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(text = hud.title, style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnMediaMuted)
                        Spacer(Modifier.height(Space.xs))
                        Text(text = "${hud.percent}%", style = MaterialTheme.typography.titleLarge, color = FanqieColors.OnMedia)
                        Spacer(Modifier.height(Space.m))
                        LinearProgressIndicator(
                            progress = { hud.percent / 100f },
                            modifier = Modifier.width(128.dp).height(4.dp).clip(RoundedCornerShape(2.dp)),
                            color = FanqieColors.Primary,
                            trackColor = FanqieColors.PlayerTrackBg,
                        )
                    }
                }
            }

            // ---- Auto-Play Next Countdown Pill ----
            if (state.autoNextIn > 0) {
                val nextName = state.episodes.firstOrNull { it.index == state.autoNextEpisode }?.name ?: "第 ${state.autoNextEpisode} 集"
                Surface(
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                        .padding(start = Space.l, end = Space.l, bottom = if (controlsVisible) 108.dp else Space.xl),
                    color = FanqieColors.PlayerGlassStrong,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                ) {
                    Row(
                        modifier = Modifier.padding(start = Space.l, end = Space.xs, top = Space.xs, bottom = Space.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = stringResource(R.string.vod_auto_next_up_next), style = MaterialTheme.typography.labelSmall, color = FanqieColors.Primary)
                            Text(
                                text = "$nextName · " + stringResource(R.string.vod_auto_next_in, state.autoNextIn),
                                style = MaterialTheme.typography.titleSmall,
                                color = FanqieColors.OnMedia,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = onPlayNextNow) { Text(text = stringResource(R.string.vod_auto_next_now), color = FanqieColors.Primary) }
                        TextButton(onClick = onCancelAutoNext) { Text(text = stringResource(R.string.vod_auto_next_cancel), color = FanqieColors.OnMediaMuted) }
                    }
                }
            }

            // ---- Loading / Mid-Play Buffering Indicator ----
            if ((state.loading || isBuffering) && state.error == null) {
                Surface(
                    modifier = Modifier.align(Alignment.Center),
                    shape = RoundedCornerShape(16.dp),
                    color = FanqieColors.PlayerHudBg,
                    border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = Space.xl, vertical = Space.m),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Space.m),
                    ) {
                        CircularProgressIndicator(color = FanqieColors.Primary, strokeWidth = 2.5.dp, modifier = Modifier.size(22.dp))
                        val label = if (state.loading) {
                            val src = state.sourceName.ifBlank { stringResource(R.string.vod_player_loading_source) }
                            stringResource(R.string.vod_player_loading, src)
                        } else {
                            "缓冲中…"
                        }
                        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnMedia)
                    }
                }
            }

            // ---- All-Fail Error Panel ----
            state.error?.let { error ->
                Surface(
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = Space.xl),
                    shape = RoundedCornerShape(20.dp),
                    color = FanqieColors.PlayerGlassStrong,
                    border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                ) {
                    Column(
                        modifier = Modifier.padding(Space.xl),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = stringResource(R.string.vod_player_all_fail_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = FanqieColors.OnMedia,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(Space.s))
                        Text(
                            text = stringResource(R.string.vod_player_all_fail_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = FanqieColors.OnMediaMuted,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(Space.xs))
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = FanqieColors.OnSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(Space.l))
                        Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                            Button(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(Space.xs))
                                Text(stringResource(R.string.vod_retry))
                            }
                            if (state.canSwitch) {
                                OutlinedButton(onClick = onSwitchSource, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Text(stringResource(R.string.vod_player_switch_action))
                                }
                            }
                            TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(text = stringResource(R.string.back), color = FanqieColors.OnMedia)
                            }
                        }
                    }
                }
            }
        }

        // ---- Multi-Tab Cinema Sheet (Bottom Sheet on Phone / Right Drawer on Tablet) ----
        val sheetTab = activeSheet ?: if (state.drawerOpen) PlayerSheetTab.EPISODES else null
        if (sheetTab != null) {
            CinemaPlayerSheet(
                sidePanel = sidePanel,
                tab = sheetTab,
                episodes = state.episodes,
                currentEpisode = state.currentEpisode,
                userSpeed = userSpeed,
                aspectMode = aspectMode,
                skipIntroSec = skipIntroSec,
                skipOutroSec = skipOutroSec,
                sleepTimer = sleepTimer,
                sleepRemainingMs = sleepRemainingMs,
                autoNextEnabled = state.autoNextEnabled,
                canSwitchSource = state.canSwitch,
                sourceName = state.sourceName,
                stats = streamStats,
                audioTracks = audioTracks,
                subtitleTracks = subtitleTracks,
                onTab = ::openSheet,
                onSelectEpisode = { index ->
                    closeSheets()
                    onSelectEpisode(index)
                },
                onSpeed = { step ->
                    userSpeed = step
                    PlaybackSpeedPrefs.save(appContext, step)
                    cinemaToast = "播放倍速：${PlaybackSpeeds.label(step)}"
                },
                onAspect = { mode ->
                    aspectMode = mode
                    PlayerCinemaPrefs.saveAspect(appContext, mode)
                    cinemaToast = "画面比例：${mode.label}"
                },
                onSkipIntro = { sec ->
                    skipIntroSec = sec
                    PlayerCinemaPrefs.saveSkipIntroSeconds(appContext, sec)
                },
                onSkipOutro = { sec ->
                    skipOutroSec = sec
                    PlayerCinemaPrefs.saveSkipOutroSeconds(appContext, sec)
                },
                onSleepTimer = ::pickSleepTimer,
                onAutoNextToggle = onAutoNextToggle,
                onSwitchSource = {
                    closeSheets()
                    onSwitchSource()
                },
                onSelectAudio = { choice ->
                    PlayerRuntimeInspector.selectTrack(player, C.TRACK_TYPE_AUDIO, choice)
                    audioTracks = PlayerRuntimeInspector.listTracks(player, C.TRACK_TYPE_AUDIO)
                    cinemaToast = "已切换音轨：${choice.label}"
                },
                onSelectSubtitle = { choice ->
                    PlayerRuntimeInspector.selectTrack(player, C.TRACK_TYPE_TEXT, choice)
                    subtitleTracks = PlayerRuntimeInspector.listTracks(player, C.TRACK_TYPE_TEXT)
                    cinemaToast = if (choice == null) "已关闭字幕" else "已切换字幕：${choice.label}"
                },
                onClose = ::closeSheets,
            )
        }
    }
}

@Composable
private fun CinemaCircleIconButton(onClick: () -> Unit, contentDescription: String, content: @Composable () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = FanqieColors.PlayerGlass,
        border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
        modifier = Modifier.size(40.dp).semantics { this.contentDescription = contentDescription },
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}

@Composable
private fun CinemaPillAction(label: String, highlighted: Boolean = false, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (highlighted) FanqieColors.PrimaryContainer else FanqieColors.PlayerGlass,
        border = BorderStroke(1.dp, if (highlighted) FanqieColors.Primary else FanqieColors.CinemaGlassBorder),
        modifier = Modifier.heightIn(min = 36.dp),
    ) {
        Box(modifier = Modifier.padding(horizontal = Space.m, vertical = 6.dp), contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (highlighted) FanqieColors.Primary else FanqieColors.OnMedia,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun CinemaTechBadge(label: String, highlight: Boolean) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (highlight) FanqieColors.PlayerBadgeBg else FanqieColors.PlayerGlass,
        border = BorderStroke(1.dp, if (highlight) FanqieColors.Primary else FanqieColors.CinemaGlassBorder),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (highlight) FanqieColors.Primary else FanqieColors.OnMediaMuted,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun CinemaScrubber(
    positionMs: Long,
    bufferedMs: Long,
    durationMs: Long,
    onScrubStart: () -> Unit,
    onScrubChange: (Long) -> Unit,
    onScrubEnd: (Long) -> Unit,
) {
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    val playedFraction = if (dragging) dragFraction
    else if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val bufferedFraction = if (durationMs > 0L) (bufferedMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val trackHeight by animateDpAsState(targetValue = if (dragging) 6.dp else 3.5.dp, animationSpec = tween(DesignTokens.Motion.SHORT_MS), label = "scrubberHeight")
    val thumbSize by animateDpAsState(targetValue = if (dragging) 18.dp else 12.dp, animationSpec = tween(DesignTokens.Motion.SHORT_MS), label = "scrubberThumb")

    Column(modifier = Modifier.fillMaxWidth()) {
        if (dragging && durationMs > 0L) {
            val previewMs = (dragFraction * durationMs).toLong().coerceIn(0L, durationMs)
            Surface(
                shape = RoundedCornerShape(50),
                color = FanqieColors.PlayerHudBg,
                border = BorderStroke(1.dp, FanqieColors.Primary),
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = Space.xs),
            ) {
                Text(
                    text = "${PlayerRuntimeInspector.formatDuration(previewMs)} / ${PlayerRuntimeInspector.formatDuration(durationMs)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = FanqieColors.Primary,
                    modifier = Modifier.padding(horizontal = Space.m, vertical = Space.xs),
                )
            }
        }
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth().height(28.dp)
                .pointerInput(durationMs) {
                    detectTapGestures { offset ->
                        if (durationMs <= 0L) return@detectTapGestures
                        val fraction = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        onScrubEnd((fraction * durationMs).toLong())
                    }
                }
                .pointerInput(durationMs) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            if (durationMs <= 0L) return@detectHorizontalDragGestures
                            dragging = true
                            dragFraction = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            onScrubStart()
                            onScrubChange((dragFraction * durationMs).toLong())
                        },
                        onHorizontalDrag = { change, _ ->
                            if (!dragging || durationMs <= 0L) return@detectHorizontalDragGestures
                            change.consume()
                            dragFraction = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            onScrubChange((dragFraction * durationMs).toLong())
                        },
                        onDragEnd = {
                            if (dragging && durationMs > 0L) onScrubEnd((dragFraction * durationMs).toLong())
                            dragging = false
                        },
                        onDragCancel = { dragging = false },
                    )
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier.fillMaxWidth().height(trackHeight).clip(RoundedCornerShape(50)).background(FanqieColors.PlayerTrackBg),
            ) {
                if (bufferedFraction > 0f) {
                    Box(modifier = Modifier.fillMaxWidth(bufferedFraction).fillMaxHeight().background(FanqieColors.PlayerTrackBuffered))
                }
                if (playedFraction > 0f) {
                    Box(modifier = Modifier.fillMaxWidth(playedFraction).fillMaxHeight().background(FanqieColors.Primary))
                }
            }
            val thumbOffset = ((maxWidth - thumbSize) * playedFraction).coerceAtLeast(0.dp)
            Box(
                modifier = Modifier.offset(x = thumbOffset).size(thumbSize)
                    .background(FanqieColors.CinemaAmbientGlow, CircleShape)
                    .padding(2.dp)
                    .background(FanqieColors.Primary, CircleShape),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BoxScope.CinemaPlayerSheet(
    sidePanel: Boolean,
    tab: PlayerSheetTab,
    episodes: List<VodEpisodeUi>,
    currentEpisode: Int,
    userSpeed: Float,
    aspectMode: VideoAspectMode,
    skipIntroSec: Int,
    skipOutroSec: Int,
    sleepTimer: SleepTimerOption,
    sleepRemainingMs: Long,
    autoNextEnabled: Boolean,
    canSwitchSource: Boolean,
    sourceName: String,
    stats: PlayerStreamStats,
    audioTracks: List<MediaTrackChoice>,
    subtitleTracks: List<MediaTrackChoice>,
    onTab: (PlayerSheetTab) -> Unit,
    onSelectEpisode: (Int) -> Unit,
    onSpeed: (Float) -> Unit,
    onAspect: (VideoAspectMode) -> Unit,
    onSkipIntro: (Int) -> Unit,
    onSkipOutro: (Int) -> Unit,
    onSleepTimer: (SleepTimerOption) -> Unit,
    onAutoNextToggle: (Boolean) -> Unit,
    onSwitchSource: () -> Unit,
    onSelectAudio: (MediaTrackChoice) -> Unit,
    onSelectSubtitle: (MediaTrackChoice?) -> Unit,
    onClose: () -> Unit,
) {
    val visibleTabs = remember(episodes.size) {
        buildList {
            if (episodes.size > 1) add(PlayerSheetTab.EPISODES)
            add(PlayerSheetTab.SPEED)
            add(PlayerSheetTab.SETTINGS)
            add(PlayerSheetTab.INFO)
        }
    }
    val effectiveTab = if (tab in visibleTabs) tab else visibleTabs.first()

    val controls: @Composable () -> Unit = {
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = Space.l),
            horizontalArrangement = Arrangement.spacedBy(Space.xl),
        ) {
            items(visibleTabs, key = { it.name }) { item ->
                SheetTab(label = item.label, selected = effectiveTab == item, onClick = { onTab(item) })
            }
        }
        Spacer(Modifier.height(Space.xs))
        when (effectiveTab) {
            PlayerSheetTab.EPISODES -> {
                AutoNextRow(enabled = autoNextEnabled, onToggle = onAutoNextToggle)
                EpisodeGrid(episodes = episodes, current = currentEpisode, onSelect = onSelectEpisode)
            }
            PlayerSheetTab.SPEED -> {
                SpeedGrid(userSpeed = userSpeed, onSpeed = onSpeed)
            }
            PlayerSheetTab.SETTINGS -> {
                CinemaSettingsPanel(
                    aspectMode = aspectMode,
                    skipIntroSec = skipIntroSec,
                    skipOutroSec = skipOutroSec,
                    sleepTimer = sleepTimer,
                    sleepRemainingMs = sleepRemainingMs,
                    canSwitchSource = canSwitchSource,
                    sourceName = sourceName,
                    onAspect = onAspect,
                    onSkipIntro = onSkipIntro,
                    onSkipOutro = onSkipOutro,
                    onSleepTimer = onSleepTimer,
                    onSwitchSource = onSwitchSource,
                )
            }
            PlayerSheetTab.INFO -> {
                CinemaTrackAndInfoPanel(
                    sourceName = sourceName,
                    stats = stats,
                    audioTracks = audioTracks,
                    subtitleTracks = subtitleTracks,
                    onSelectAudio = onSelectAudio,
                    onSelectSubtitle = onSelectSubtitle,
                )
            }
        }
        Spacer(Modifier.height(Space.m))
    }

    if (sidePanel) {
        Column(
            Modifier.align(Alignment.CenterEnd).width(380.dp).fillMaxSize()
                .background(FanqieColors.PlayerGlassStrong)
                .border(1.dp, FanqieColors.CinemaGlassBorder)
                .statusBarsPadding().navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("播放器设置", style = MaterialTheme.typography.titleMedium, color = FanqieColors.OnSurface, modifier = Modifier.weight(1f))
                IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = FanqieColors.OnSurfaceVariant) }
            }
            controls()
        }
    } else {
        ModalBottomSheet(
            onDismissRequest = onClose,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = FanqieColors.SurfaceLow,
            scrimColor = FanqieColors.PlayerScrimTop,
            dragHandle = { SheetDragHandle() },
        ) { controls() }
    }
}

@Composable
private fun SheetDragHandle() {
    Box(modifier = Modifier.fillMaxWidth().padding(top = Space.m, bottom = Space.s), contentAlignment = Alignment.Center) {
        Box(modifier = Modifier.width(36.dp).height(4.dp).background(FanqieColors.Outline, RoundedCornerShape(2.dp)))
    }
}

@Composable
private fun SheetTab(label: String, selected: Boolean, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onClick).padding(vertical = Space.s),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = if (selected) FanqieColors.Primary else FanqieColors.OnSurfaceVariant,
        )
        Spacer(Modifier.height(Space.xs))
        Box(modifier = Modifier.width(24.dp).height(2.5.dp).clip(RoundedCornerShape(2.dp)).background(if (selected) FanqieColors.Primary else Color.Transparent))
    }
}

@Composable
private fun AutoNextRow(enabled: Boolean, onToggle: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(R.string.vod_auto_next_switch),
            style = MaterialTheme.typography.bodyMedium,
            color = FanqieColors.OnSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = enabled,
            onCheckedChange = onToggle,
            colors = SwitchDefaults.colors(
                checkedThumbColor = FanqieColors.OnPrimary,
                checkedTrackColor = FanqieColors.Primary,
                uncheckedThumbColor = FanqieColors.OnSurfaceVariant,
                uncheckedTrackColor = FanqieColors.SurfaceHigh,
            ),
        )
    }
}

@Composable
private fun EpisodeGrid(episodes: List<VodEpisodeUi>, current: Int, onSelect: (Int) -> Unit) {
    val fontScale = LocalDensity.current.fontScale
    val columns = if (fontScale >= 1.5f) 4 else 6
    val currentIndex = episodes.indexOfFirst { it.index == current }.coerceAtLeast(0)
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = currentIndex / columns * columns)
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = gridState,
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalArrangement = Arrangement.spacedBy(Space.s),
        contentPadding = PaddingValues(start = Space.l, end = Space.l, top = Space.s, bottom = Space.m),
        modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
    ) {
        gridItems(episodes, key = { it.index }) { episode ->
            val selected = episode.index == current
            Surface(
                onClick = { onSelect(episode.index) },
                color = if (selected) FanqieColors.Primary else FanqieColors.SurfaceContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.aspectRatio(1f),
            ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = episodeChipLabel(episode.name),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (selected) FanqieColors.OnPrimary else FanqieColors.OnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun SpeedGrid(userSpeed: Float, onSpeed: (Float) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m)) {
        Text("长按视频画面可临时 2 倍速快放", style = MaterialTheme.typography.bodySmall, color = FanqieColors.OnSurfaceVariant)
        Spacer(Modifier.height(Space.m))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            PlaybackSpeeds.STEPS.forEach { step ->
                val selected = step == userSpeed
                Surface(
                    onClick = { onSpeed(step) },
                    color = if (selected) FanqieColors.Primary else FanqieColors.SurfaceContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f).height(48.dp),
                ) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = PlaybackSpeeds.label(step),
                            style = MaterialTheme.typography.titleSmall,
                            color = if (selected) FanqieColors.OnPrimary else FanqieColors.OnSurface,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CinemaSettingsPanel(
    aspectMode: VideoAspectMode,
    skipIntroSec: Int,
    skipOutroSec: Int,
    sleepTimer: SleepTimerOption,
    sleepRemainingMs: Long,
    canSwitchSource: Boolean,
    sourceName: String,
    onAspect: (VideoAspectMode) -> Unit,
    onSkipIntro: (Int) -> Unit,
    onSkipOutro: (Int) -> Unit,
    onSleepTimer: (SleepTimerOption) -> Unit,
    onSwitchSource: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState())
            .padding(horizontal = Space.l, vertical = Space.s),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        OptionSection(title = "画面比例") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                VideoAspectMode.entries.forEach { mode ->
                    OptionChip(
                        label = mode.shortLabel,
                        selected = mode == aspectMode,
                        modifier = Modifier.weight(1f),
                        onClick = { onAspect(mode) },
                    )
                }
            }
        }
        OptionSection(title = "自动跳过片头") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                items(SkipSegmentOptions.INTRO_SECONDS, key = { "intro_$it" }) { sec ->
                    OptionChip(label = SkipSegmentOptions.format(sec), selected = sec == skipIntroSec, onClick = { onSkipIntro(sec) })
                }
            }
        }
        OptionSection(title = "自动跳过片尾") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                items(SkipSegmentOptions.OUTRO_SECONDS, key = { "outro_$it" }) { sec ->
                    OptionChip(label = SkipSegmentOptions.format(sec), selected = sec == skipOutroSec, onClick = { onSkipOutro(sec) })
                }
            }
        }
        val timerTitle = if (sleepTimer.durationMs > 0L && sleepRemainingMs > 0L) {
            "睡眠定时（剩余 ${PlayerRuntimeInspector.formatRemainingTimer(sleepRemainingMs)}）"
        } else "睡眠定时"
        OptionSection(title = timerTitle) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                items(SleepTimerOption.entries.toList(), key = { it.name }) { opt ->
                    OptionChip(label = opt.label, selected = opt == sleepTimer, onClick = { onSleepTimer(opt) })
                }
            }
        }
        if (canSwitchSource) {
            Surface(
                onClick = onSwitchSource,
                shape = RoundedCornerShape(12.dp),
                color = FanqieColors.SurfaceContainer,
                border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = Space.l, vertical = Space.m),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("切换播放线路", style = MaterialTheme.typography.titleSmall, color = FanqieColors.OnSurface)
                        if (sourceName.isNotBlank()) {
                            Text("当前：$sourceName", style = MaterialTheme.typography.bodySmall, color = FanqieColors.OnSurfaceVariant)
                        }
                    }
                    Text("立即切换", style = MaterialTheme.typography.labelLarge, color = FanqieColors.Primary)
                }
            }
        }
    }
}

@Composable
private fun CinemaTrackAndInfoPanel(
    sourceName: String,
    stats: PlayerStreamStats,
    audioTracks: List<MediaTrackChoice>,
    subtitleTracks: List<MediaTrackChoice>,
    onSelectAudio: (MediaTrackChoice) -> Unit,
    onSelectSubtitle: (MediaTrackChoice?) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState())
            .padding(horizontal = Space.l, vertical = Space.s),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        OptionSection(title = "视频与流媒体信息") {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = FanqieColors.SurfaceContainer,
                border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(Space.m), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    StatLine("画面规格", listOfNotNull(stats.resolutionText, stats.fpsBadge).joinToString(" · "))
                    StatLine("音视频编码", stats.codecText)
                    StatLine("当前缓冲", "${stats.bufferedPercent}%")
                    if (stats.bitrateKbps > 0) StatLine("参考码率", "${stats.bitrateKbps} kbps")
                    if (sourceName.isNotBlank()) StatLine("播放线路", sourceName)
                }
            }
        }
        if (audioTracks.isNotEmpty()) {
            OptionSection(title = "音轨切换") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    items(audioTracks, key = { "a_${it.groupIndex}_${it.trackIndex}" }) { track ->
                        OptionChip(label = track.label, selected = track.selected, onClick = { onSelectAudio(track) })
                    }
                }
            }
        }
        OptionSection(title = "内嵌字幕") {
            if (subtitleTracks.isEmpty()) {
                Text("当前片源未包含可切换的内嵌字幕轨", style = MaterialTheme.typography.bodySmall, color = FanqieColors.OnSurfaceVariant)
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    item(key = "sub_off") {
                        OptionChip(label = "关闭字幕", selected = subtitleTracks.none { it.selected }, onClick = { onSelectSubtitle(null) })
                    }
                    items(subtitleTracks, key = { "s_${it.groupIndex}_${it.trackIndex}" }) { track ->
                        OptionChip(label = track.label, selected = track.selected, onClick = { onSelectSubtitle(track) })
                    }
                }
            }
        }
    }
}

@Composable
private fun OptionSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Text(text = title, style = MaterialTheme.typography.labelLarge, color = FanqieColors.OnSurfaceVariant)
        content()
    }
}

@Composable
private fun OptionChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) FanqieColors.Primary else FanqieColors.SurfaceContainer,
        border = BorderStroke(1.dp, if (selected) FanqieColors.Primary else FanqieColors.CinemaGlassBorder),
        modifier = modifier.heightIn(min = 42.dp),
    ) {
        Box(modifier = Modifier.padding(horizontal = Space.m, vertical = Space.s), contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) FanqieColors.OnPrimary else FanqieColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StatLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text = label, style = MaterialTheme.typography.bodySmall, color = FanqieColors.OnSurfaceVariant, modifier = Modifier.weight(1f))
        Text(text = value, style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnSurface, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun PlayerImmersiveBars(enabled: Boolean) {
    val context = LocalContext.current
    DisposableEffect(enabled, context) {
        val window = context.findPlayerActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        if (enabled && controller != null) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

private fun Context.findPlayerActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

private fun currentClockText(): String =
    runCatching { SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()) }.getOrDefault("")

private fun readBatteryPercent(context: Context): Int {
    val intent = runCatching { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull() ?: return -1
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    if (level < 0 || scale <= 0) return -1
    return (level * 100) / scale
}
