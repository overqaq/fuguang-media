package com.fanqie.media.ui.tv

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.fanqie.media.iptv.SwitchCoverPolicy
import com.fanqie.media.player.MediaTrackChoice
import com.fanqie.media.player.PlaybackSpeedPrefs
import com.fanqie.media.player.PlaybackSpeeds
import com.fanqie.media.player.PlayerCinemaPrefs
import com.fanqie.media.player.PlayerRuntimeInspector
import com.fanqie.media.player.PlayerStreamStats
import com.fanqie.media.player.SkipSegmentOptions
import com.fanqie.media.player.SleepTimerOption
import com.fanqie.media.player.VideoAspectMode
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
private const val MAX_FOCUS_REQUEST_FRAMES = 30
private const val INFO_LAYER_WIDTH_FRACTION = 0.68f
private const val EMPTY_WIDTH_FRACTION = 0.55f
private const val DRAWER_MAX_HEIGHT_FRACTION = 0.42f
private const val SWITCH_COVER_ALPHA = 0.35f
private const val POSITION_TICK_MS = 1_000L
private const val TV_BOOST_HOLD_MS = 350L

private enum class TvSettingsItemKey {
    ASPECT,
    SPEED,
    SKIP_INTRO,
    SKIP_OUTRO,
    SLEEP_TIMER,
    AUDIO_TRACK,
    SUBTITLE_TRACK,
}

private data class TvSettingsRow(
    val key: TvSettingsItemKey,
    val label: String,
    val value: String,
)

@OptIn(UnstableApi::class)
@Composable
fun TvPlayerOverlay(
    state: TvPlayerUiState,
    player: ExoPlayer?,
    onBack: () -> TvPlayerBackAction,
    onShowControls: () -> Unit,
    onHideControls: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onToggleDrawer: () -> Unit,
    onSelectEpisode: (Int) -> Unit,
    onSeekTo: (Long) -> Unit,
    onRetry: () -> Unit,
    onTick: () -> Unit,
    onSwitchSource: () -> Unit = {},
    onToggleAutoNext: () -> Unit = {},
    onPlayNextNow: () -> Unit = {},
    onCancelAutoNext: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    if (!state.visible) return
    val controls = remember(state) { controlsFor(state) }
    val defaultControlIndex = remember(controls) { controls.indexOf(TvPlayerControl.PlayPause).coerceAtLeast(0) }
    var focus by remember(state.visible) { mutableStateOf(TvPlayerFocus(controlIndex = defaultControlIndex)) }
    var pendingSeekMs by remember(state.visible) { mutableStateOf<Long?>(null) }
    var seekBaseMs by remember(state.visible) { mutableLongStateOf(0L) }
    val rootRequester = remember { FocusRequester() }
    var rootFocused by remember { mutableStateOf(false) }
    var keyEpoch by remember(state.visible) { mutableIntStateOf(0) }
    val scaled = TvDimens.LocalTvScaled.current
    val appContext = LocalContext.current

    var userSpeed by remember { mutableFloatStateOf(PlaybackSpeedPrefs.load(appContext)) }
    var aspectMode by remember { mutableStateOf(PlayerCinemaPrefs.loadAspect(appContext)) }
    var skipIntroSec by remember { mutableIntStateOf(PlayerCinemaPrefs.loadSkipIntroSeconds(appContext)) }
    var skipOutroSec by remember { mutableIntStateOf(PlayerCinemaPrefs.loadSkipOutroSeconds(appContext)) }
    var sleepTimer by remember { mutableStateOf(SleepTimerOption.OFF) }
    var sleepEndAtMs by remember { mutableLongStateOf(0L) }
    var sleepRemainingMs by remember { mutableLongStateOf(0L) }

    var boosting by remember { mutableStateOf(false) }
    var speedPickerOpen by remember { mutableStateOf(false) }
    var speedPickIndex by remember { mutableIntStateOf(0) }
    var settingsOpen by remember { mutableStateOf(false) }
    var settingsCursor by remember { mutableIntStateOf(0) }
    var pendingConfirm by remember { mutableStateOf(false) }

    var streamStats by remember { mutableStateOf(PlayerStreamStats()) }
    var isBuffering by remember(player) { mutableStateOf(false) }
    var audioTracks by remember { mutableStateOf<List<MediaTrackChoice>>(emptyList()) }
    var subtitleTracks by remember { mutableStateOf<List<MediaTrackChoice>>(emptyList()) }
    var tvToast by remember { mutableStateOf<String?>(null) }
    var introSkippedKey by remember { mutableStateOf("") }
    var outroTriggeredKey by remember { mutableStateOf("") }
    var clockText by remember { mutableStateOf(tvClockNow()) }

    val boostHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    val boostOnRunnable = remember {
        Runnable { boosting = true; Log.i(TAG, "TVPLAYER_SPEED_BOOST on=true user=$userSpeed") }
    }

    LaunchedEffect(player, userSpeed, boosting) {
        player?.playbackParameters = PlaybackSpeeds.parameters(userSpeed, boosting)
    }
    val speedForListener by rememberUpdatedState(userSpeed)
    val boostingForListener by rememberUpdatedState(boosting)
    DisposableEffect(player) {
        val bound = player
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_IS_PLAYING_CHANGED)) {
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
        onDispose { bound?.removeListener(listener); boostHandler.removeCallbacks(boostOnRunnable) }
    }

    fun applySpeed(step: Float) {
        userSpeed = step
        PlaybackSpeedPrefs.save(appContext, step)
        tvToast = "播放倍速：${PlaybackSpeeds.label(step)}"
    }

    fun refreshTracks() {
        audioTracks = PlayerRuntimeInspector.listTracks(player, C.TRACK_TYPE_AUDIO)
        subtitleTracks = PlayerRuntimeInspector.listTracks(player, C.TRACK_TYPE_TEXT)
        streamStats = PlayerRuntimeInspector.inspectStats(player)
    }

    val settingsRows = remember(aspectMode, userSpeed, skipIntroSec, skipOutroSec, sleepTimer, sleepRemainingMs, audioTracks, subtitleTracks) {
        buildList {
            add(TvSettingsRow(TvSettingsItemKey.ASPECT, "画面比例", aspectMode.label))
            add(TvSettingsRow(TvSettingsItemKey.SPEED, "播放倍速", PlaybackSpeeds.label(userSpeed)))
            add(TvSettingsRow(TvSettingsItemKey.SKIP_INTRO, "跳过片头", SkipSegmentOptions.format(skipIntroSec)))
            add(TvSettingsRow(TvSettingsItemKey.SKIP_OUTRO, "跳过片尾", SkipSegmentOptions.format(skipOutroSec)))
            val timerVal = if (sleepTimer.durationMs > 0L && sleepRemainingMs > 0L) {
                "${sleepTimer.label} (${PlayerRuntimeInspector.formatRemainingTimer(sleepRemainingMs)})"
            } else sleepTimer.label
            add(TvSettingsRow(TvSettingsItemKey.SLEEP_TIMER, "睡眠定时", timerVal))
            if (audioTracks.size > 1) {
                val selectedAudio = audioTracks.firstOrNull { it.selected }?.label ?: "默认"
                add(TvSettingsRow(TvSettingsItemKey.AUDIO_TRACK, "音轨切换", selectedAudio))
            }
            if (subtitleTracks.isNotEmpty()) {
                val selectedSub = subtitleTracks.firstOrNull { it.selected }?.label ?: "关闭"
                add(TvSettingsRow(TvSettingsItemKey.SUBTITLE_TRACK, "内嵌字幕", selectedSub))
            }
        }
    }

    fun stepSettingRow(row: TvSettingsRow, delta: Int) {
        when (row.key) {
            TvSettingsItemKey.ASPECT -> {
                val entries = VideoAspectMode.entries
                val next = entries[(aspectMode.ordinal + delta + entries.size) % entries.size]
                aspectMode = next
                PlayerCinemaPrefs.saveAspect(appContext, next)
                tvToast = "画面比例：${next.label}"
            }
            TvSettingsItemKey.SPEED -> {
                val steps = PlaybackSpeeds.STEPS
                val idx = PlaybackSpeeds.indexOf(userSpeed)
                val next = steps[(idx + delta + steps.size) % steps.size]
                applySpeed(next)
            }
            TvSettingsItemKey.SKIP_INTRO -> {
                val opts = SkipSegmentOptions.INTRO_SECONDS
                val idx = opts.indexOf(skipIntroSec).coerceAtLeast(0)
                val next = opts[(idx + delta + opts.size) % opts.size]
                skipIntroSec = next
                PlayerCinemaPrefs.saveSkipIntroSeconds(appContext, next)
            }
            TvSettingsItemKey.SKIP_OUTRO -> {
                val opts = SkipSegmentOptions.OUTRO_SECONDS
                val idx = opts.indexOf(skipOutroSec).coerceAtLeast(0)
                val next = opts[(idx + delta + opts.size) % opts.size]
                skipOutroSec = next
                PlayerCinemaPrefs.saveSkipOutroSeconds(appContext, next)
            }
            TvSettingsItemKey.SLEEP_TIMER -> {
                val opts = SleepTimerOption.entries
                val next = opts[(sleepTimer.ordinal + delta + opts.size) % opts.size]
                sleepTimer = next
                sleepEndAtMs = if (next.durationMs > 0L) System.currentTimeMillis() + next.durationMs else 0L
                sleepRemainingMs = next.durationMs
                tvToast = if (next == SleepTimerOption.OFF) "已关闭睡眠定时" else "睡眠定时：${next.label}"
            }
            TvSettingsItemKey.AUDIO_TRACK -> {
                if (audioTracks.isNotEmpty()) {
                    val cur = audioTracks.indexOfFirst { it.selected }.coerceAtLeast(0)
                    val next = audioTracks[(cur + delta + audioTracks.size) % audioTracks.size]
                    PlayerRuntimeInspector.selectTrack(player, C.TRACK_TYPE_AUDIO, next)
                    refreshTracks()
                    tvToast = "音轨：${next.label}"
                }
            }
            TvSettingsItemKey.SUBTITLE_TRACK -> {
                if (subtitleTracks.isNotEmpty()) {
                    val allChoices: List<MediaTrackChoice?> = listOf(null) + subtitleTracks
                    val cur = allChoices.indexOfFirst { it?.selected == true }.coerceAtLeast(0)
                    val next = allChoices[(cur + delta + allChoices.size) % allChoices.size]
                    PlayerRuntimeInspector.selectTrack(player, C.TRACK_TYPE_TEXT, next)
                    refreshTracks()
                    tvToast = if (next == null) "已关闭字幕" else "字幕：${next.label}"
                }
            }
        }
    }

    LaunchedEffect(tvToast) {
        if (tvToast != null) {
            delay(TvTimers.SKIP_TOAST_HIDE_MS)
            tvToast = null
        }
    }

    LaunchedEffect(state.visible) {
        while (state.visible) {
            clockText = tvClockNow()
            delay(30_000L)
        }
    }

    LaunchedEffect(player, state.visible, state.currentEpisode, state.title, skipIntroSec, skipOutroSec, sleepTimer, sleepEndAtMs) {
        val epKey = "${state.title}#${state.currentEpisode}"
        while (state.visible) {
            val p = player
            if (p != null) {
                streamStats = PlayerRuntimeInspector.inspectStats(p)
                isBuffering = p.playbackState == Player.STATE_BUFFERING
                val pos = p.currentPosition.coerceAtLeast(0L)
                val dur = p.duration.coerceAtLeast(state.durationMs)
                if (state.firstFrameReached && state.episodes.size > 1 && introSkippedKey != epKey &&
                    SkipSegmentOptions.shouldAutoSkipIntro(skipIntroSec, pos, dur)
                ) {
                    introSkippedKey = epKey
                    val target = skipIntroSec * 1_000L
                    onSeekTo(target)
                    tvToast = "已自动跳过片头 ${SkipSegmentOptions.format(skipIntroSec)}"
                }
                if (state.firstFrameReached && state.autoNextEnabled && state.episodes.size > 1 &&
                    state.autoNextIn == 0 && outroTriggeredKey != epKey &&
                    SkipSegmentOptions.shouldTriggerOutroSkip(skipOutroSec, pos, dur)
                ) {
                    val nextEp = nextEpisode(state)
                    if (nextEp != null) {
                        outroTriggeredKey = epKey
                        if (sleepTimer == SleepTimerOption.END_OF_EPISODE) {
                            if (state.phase == TvPlayerPhase.Playing) onTogglePlayPause()
                            sleepTimer = SleepTimerOption.OFF
                            tvToast = "本集已播完，睡眠定时已自动暂停"
                        } else {
                            tvToast = "已跳过片尾，即将播放 ${nextEp.name}"
                            onSelectEpisode(nextEp.index)
                        }
                    }
                }
                if (sleepTimer == SleepTimerOption.END_OF_EPISODE && p.playbackState == Player.STATE_ENDED) {
                    if (state.phase == TvPlayerPhase.Playing) onTogglePlayPause()
                    sleepTimer = SleepTimerOption.OFF
                    tvToast = "本集已播完，睡眠定时已自动暂停"
                }
            }
            if (sleepTimer.durationMs > 0L && sleepEndAtMs > 0L) {
                val left = sleepEndAtMs - System.currentTimeMillis()
                if (left <= 0L) {
                    sleepRemainingMs = 0L
                    sleepEndAtMs = 0L
                    sleepTimer = SleepTimerOption.OFF
                    if (state.phase == TvPlayerPhase.Playing) onTogglePlayPause()
                    onShowControls()
                    tvToast = "睡眠定时已到，已自动暂停"
                } else {
                    sleepRemainingMs = left
                }
            } else {
                sleepRemainingMs = 0L
            }
            delay(1_000L)
        }
    }

    BackHandler(enabled = state.visible) {
        when {
            settingsOpen -> settingsOpen = false
            speedPickerOpen -> speedPickerOpen = false
            state.autoNextIn > 0 -> onCancelAutoNext()
            else -> onBack()
        }
    }

    LaunchedEffect(state.visible) {
        repeat(MAX_FOCUS_REQUEST_FRAMES) { attempt ->
            if (rootFocused) return@LaunchedEffect
            runCatching { rootRequester.requestFocus() }.onFailure {
                Log.w(TAG, "TVPLAYER_FOCUS retry=$attempt ${it.message}")
            }
            withFrameNanos { }
        }
        if (!rootFocused) Log.e(TAG, "TVPLAYER_FOCUS failed")
    }

    LaunchedEffect(state.visible, state.controlsVisible, state.drawerOpen, settingsOpen, speedPickerOpen, state.firstFrameReached, keyEpoch) {
        if (!state.visible || !state.controlsVisible || state.drawerOpen || settingsOpen || speedPickerOpen || !state.firstFrameReached) {
            return@LaunchedEffect
        }
        delay(TvTimers.CONTROL_BAR_HIDE_MS)
        onHideControls()
    }

    LaunchedEffect(state.visible, state.controlsVisible, state.firstFrameReached) {
        if (!state.visible || !state.controlsVisible || !state.firstFrameReached) return@LaunchedEffect
        while (true) {
            delay(POSITION_TICK_MS)
            onTick()
        }
    }

    LaunchedEffect(pendingSeekMs) {
        val target = pendingSeekMs ?: return@LaunchedEffect
        delay(TvTimers.SEEK_DEBOUNCE_MS)
        onSeekTo(target)
        pendingSeekMs = null
    }

    val seekBy: (Long) -> Unit = { delta ->
        if (state.durationMs > 0L) {
            if (pendingSeekMs == null) seekBaseMs = state.positionMs
            val from = pendingSeekMs ?: state.positionMs
            pendingSeekMs = TvPlayerSeek.step(from, delta, state.durationMs)
            focus = focus.copy(controlIndex = controls.indexOf(TvPlayerControl.Progress).coerceAtLeast(0))
        }
    }

    val safeState = {
        val index = focus.controlIndex.coerceIn(0, controls.lastIndex.coerceAtLeast(0))
        val clamped = if (index == focus.controlIndex) focus else focus.copy(controlIndex = index)
        clamped.copy(episodeCount = state.episodes.size, columns = TvDimens.EpisodeColumns)
    }

    val runConfirm: () -> Boolean = {
        val current = safeState()
        if (speedPickerOpen) {
            applySpeed(PlaybackSpeeds.STEPS[speedPickIndex.coerceIn(0, PlaybackSpeeds.STEPS.lastIndex)])
            speedPickerOpen = false
            true
        } else if (current.zone == TvPlayerZone.Drawer) {
            current.focusedEpisode(state.copy(drawerOpen = true))?.let { episode ->
                onToggleDrawer()
                onSelectEpisode(episode.index)
                focus = current.copy(zone = TvPlayerZone.Controls)
            }
            true
        } else if (state.autoNextIn > 0) {
            onPlayNextNow()
            true
        } else {
            when (controls.getOrNull(current.controlIndex)) {
                TvPlayerControl.PlayPause -> onTogglePlayPause()
                TvPlayerControl.Episodes -> {
                    onToggleDrawer()
                    focus = current.enterDrawer(state.copy(drawerOpen = true))
                }
                TvPlayerControl.Previous -> previousEpisode(state)?.let { onSelectEpisode(it.index) }
                TvPlayerControl.Next -> nextEpisode(state)?.let { onSelectEpisode(it.index) }
                TvPlayerControl.AutoNext -> onToggleAutoNext()
                TvPlayerControl.SwitchSource -> onSwitchSource()
                TvPlayerControl.Speed -> {
                    speedPickIndex = PlaybackSpeeds.indexOf(userSpeed)
                    speedPickerOpen = true
                }
                TvPlayerControl.Progress, null -> Unit
            }
            true
        }
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize().background(TvPalette.Player).focusRequester(rootRequester)
            .onFocusChanged { focusState -> rootFocused = focusState.isFocused }.focusable().onPreviewKeyEvent { event ->
                val confirmKey = tvKeyActionOf(event.key) == TvKeyAction.Confirm
                if (event.type == KeyEventType.KeyUp) {
                    if (!confirmKey) return@onPreviewKeyEvent false
                    boostHandler.removeCallbacks(boostOnRunnable)
                    if (boosting) {
                        boosting = false
                        pendingConfirm = false
                        Log.i(TAG, "TVPLAYER_SPEED_BOOST on=false")
                        return@onPreviewKeyEvent true
                    }
                    if (pendingConfirm) {
                        pendingConfirm = false
                        return@onPreviewKeyEvent runConfirm()
                    }
                    return@onPreviewKeyEvent false
                }
                val action = tvKeyActionOf(event.key)
                if (action != TvKeyAction.Unmapped) keyEpoch += 1

                if (settingsOpen) {
                    when (action) {
                        TvKeyAction.Back, TvKeyAction.Menu -> settingsOpen = false
                        TvKeyAction.DpadUp -> settingsCursor = (settingsCursor - 1 + settingsRows.size) % settingsRows.size
                        TvKeyAction.DpadDown -> settingsCursor = (settingsCursor + 1) % settingsRows.size
                        TvKeyAction.DpadLeft -> settingsRows.getOrNull(settingsCursor)?.let { stepSettingRow(it, -1) }
                        TvKeyAction.DpadRight, TvKeyAction.Confirm -> settingsRows.getOrNull(settingsCursor)?.let { stepSettingRow(it, 1) }
                        else -> Unit
                    }
                    return@onPreviewKeyEvent action != TvKeyAction.Unmapped
                }

                if (action == TvKeyAction.Back && state.autoNextIn > 0) {
                    onCancelAutoNext()
                    Log.i(TAG, "TVPLAYER_BACK action=CancelAutoNext drawer=${state.drawerOpen} controls=${state.controlsVisible} visible=${state.visible}")
                    return@onPreviewKeyEvent true
                }
                if (action == TvKeyAction.Back && speedPickerOpen) {
                    speedPickerOpen = false
                    return@onPreviewKeyEvent true
                }
                if (action == TvKeyAction.Back) {
                    val layer = onBack()
                    Log.i(TAG, "TVPLAYER_BACK action=$layer drawer=${state.drawerOpen} controls=${state.controlsVisible} visible=${state.visible}")
                    return@onPreviewKeyEvent true
                }
                if (speedPickerOpen) {
                    val steps = PlaybackSpeeds.STEPS
                    when (action) {
                        TvKeyAction.DpadLeft -> speedPickIndex = (speedPickIndex - 1 + steps.size) % steps.size
                        TvKeyAction.DpadRight -> speedPickIndex = (speedPickIndex + 1) % steps.size
                        TvKeyAction.Confirm -> {
                            applySpeed(steps[speedPickIndex.coerceIn(0, steps.lastIndex)])
                            speedPickerOpen = false
                        }
                        else -> Unit
                    }
                    return@onPreviewKeyEvent action != TvKeyAction.Unmapped
                }
                if (action == TvKeyAction.Menu && !state.drawerOpen) {
                    refreshTracks()
                    settingsCursor = 0
                    settingsOpen = true
                    return@onPreviewKeyEvent true
                }
                if (state.autoNextIn > 0 && action == TvKeyAction.Confirm && !state.controlsVisible) {
                    pendingConfirm = true
                    return@onPreviewKeyEvent true
                }
                if (!state.controlsVisible) {
                    when (action) {
                        TvKeyAction.DpadLeft -> {
                            onShowControls()
                            seekBy(-TvTimers.SEEK_STEP_MS)
                            return@onPreviewKeyEvent true
                        }
                        TvKeyAction.DpadRight -> {
                            onShowControls()
                            seekBy(TvTimers.SEEK_STEP_MS)
                            return@onPreviewKeyEvent true
                        }
                        TvKeyAction.PlayPause -> {
                            onTogglePlayPause()
                            onShowControls()
                            return@onPreviewKeyEvent true
                        }
                        TvKeyAction.DpadUp -> {
                            refreshTracks()
                            settingsCursor = 0
                            settingsOpen = true
                            return@onPreviewKeyEvent true
                        }
                        TvKeyAction.Unmapped -> return@onPreviewKeyEvent false
                        else -> {
                            onShowControls()
                            return@onPreviewKeyEvent true
                        }
                    }
                }
                if (state.emptyVisible) {
                    if (action == TvKeyAction.Confirm) onRetry()
                    return@onPreviewKeyEvent action != TvKeyAction.Unmapped
                }
                val current = safeState()
                when (action) {
                    TvKeyAction.DpadLeft -> {
                        if (current.zone == TvPlayerZone.Drawer) {
                            focus = current.moveDrawerHorizontal(-1)
                        } else if (controls.getOrNull(current.controlIndex) == TvPlayerControl.Progress) {
                            seekBy(-TvTimers.SEEK_STEP_MS)
                        } else {
                            focus = current.moveControl(-1, controls.size)
                        }
                        true
                    }
                    TvKeyAction.DpadRight -> {
                        if (current.zone == TvPlayerZone.Drawer) {
                            focus = current.moveDrawerHorizontal(1)
                        } else if (controls.getOrNull(current.controlIndex) == TvPlayerControl.Progress) {
                            seekBy(TvTimers.SEEK_STEP_MS)
                        } else {
                            focus = current.moveControl(1, controls.size)
                        }
                        true
                    }
                    TvKeyAction.DpadDown -> {
                        if (current.zone == TvPlayerZone.Controls && state.hasEpisodes) {
                            onToggleDrawer()
                            focus = current.enterDrawer(state.copy(drawerOpen = true))
                        } else if (current.zone == TvPlayerZone.Drawer) {
                            focus = current.moveDrawerVertical(1)
                        }
                        true
                    }
                    TvKeyAction.DpadUp -> {
                        if (current.zone == TvPlayerZone.Drawer) {
                            val atTopRow = current.drawerIndex < current.columns
                            if (atTopRow) {
                                onToggleDrawer()
                                focus = current.exitDrawer(state)
                            } else {
                                focus = current.moveDrawerVertical(-1)
                            }
                        } else {
                            refreshTracks()
                            settingsCursor = 0
                            settingsOpen = true
                        }
                        true
                    }
                    TvKeyAction.Confirm -> {
                        pendingConfirm = true
                        boostHandler.postDelayed(boostOnRunnable, TV_BOOST_HOLD_MS)
                        true
                    }
                    TvKeyAction.PlayPause -> {
                        onTogglePlayPause()
                        true
                    }
                    TvKeyAction.Menu -> {
                        refreshTracks()
                        settingsCursor = 0
                        settingsOpen = true
                        true
                    }
                    TvKeyAction.Back -> true
                    TvKeyAction.Guide,
                    TvKeyAction.Search,
                    TvKeyAction.Unmapped -> false
                }
            },
    ) {
        val geometry = rememberTvPlayerGeometry(maxWidth, maxHeight)
        val controlHeight = TvDimens.rememberTextHeldHeight(geometry.controlHeight, TvType.Label)
        val episodeCellHeight = TvDimens.rememberTextHeldHeight(geometry.episodeHeight, TvType.Label)
        val progressFocused = focus.zone == TvPlayerZone.Controls && controls.getOrNull(focus.controlIndex) == TvPlayerControl.Progress
        val progressHeight = if (progressFocused) geometry.progressFocusedHeight else geometry.progressHeight
        val shownPosition = pendingSeekMs ?: state.positionMs
        val bufferedFraction = if (state.durationMs > 0L) {
            (streamStats.bufferedPositionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
        } else 0f

        if (player != null) {
            AndroidView(
                factory = { context ->
                    PlayerView(context).apply {
                        useController = false
                        setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                        setKeepContentOnPlayerReset(SwitchCoverPolicy.KEEP_LAST_FRAME)
                        setBackgroundColor(TvPalette.Player.toArgb())
                        resizeMode = aspectMode.resizeMode()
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

        // ---- Top Cinema Info Bar (auto-hides cleanly with controls!) ----
        val showTopChrome = state.controlsVisible || state.phase == TvPlayerPhase.Loading || state.emptyVisible
        AnimatedVisibility(
            visible = showTopChrome && !settingsOpen,
            enter = fadeIn(tween(DesignTokens.Motion.MEDIUM_MS)),
            exit = fadeOut(tween(DesignTokens.Motion.MEDIUM_MS)),
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
        ) {
            Box(
                modifier = Modifier.fillMaxWidth().heightIn(min = scaled.playerTopScrimHeight).background(
                    // craft-lint: ignore D005 - top cinema scrim keeps header readable over video.
                    Brush.verticalGradient(listOf(TvPalette.PlayerTopScrim, Color.Transparent)),
                ),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .padding(start = geometry.safeHorizontal, top = geometry.safeVertical, end = geometry.safeHorizontal),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(modifier = Modifier.weight(1f).widthIn(max = geometry.contentWidth * INFO_LAYER_WIDTH_FRACTION)) {
                        if (state.channelName.isNotBlank()) {
                            Text(
                                text = state.channelName,
                                style = TvType.SectionTitle,
                                color = TvPalette.OnSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (state.title.isNotBlank()) {
                            Text(
                                text = state.title,
                                style = if (state.channelName.isBlank()) TvType.PageTitle else TvType.CardTitle,
                                color = TvPalette.OnSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        val meta = listOf(state.episodeLabel, state.sourceLabel).filter { it.isNotBlank() }.joinToString(" · ")
                        if (meta.isNotBlank()) {
                            Text(
                                text = meta,
                                style = TvType.BodySecondary,
                                color = TvPalette.OnMediaMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = geometry.gapXs),
                            )
                        }
                        if (state.channelName.isNotBlank()) {
                            Spacer(Modifier.height(geometry.gapXs))
                            TvEpgLine(program = state.epgProgram, style = TvType.BodySecondary)
                        }
                        val techBadges = buildList {
                            streamStats.resolutionBadge?.let { add(it to (it == "4K" || it == "2K")) }
                            streamStats.fpsBadge?.let { add(it to false) }
                            streamStats.videoCodec.takeIf { it.isNotBlank() }?.let { add(it to false) }
                            if (aspectMode != VideoAspectMode.FIT) add(aspectMode.shortLabel to false)
                            if (sleepTimer != SleepTimerOption.OFF) {
                                val t = if (sleepTimer.endOfEpisode) "播完暂停" else "定时 ${PlayerRuntimeInspector.formatRemainingTimer(sleepRemainingMs)}"
                                add(t to true)
                            }
                            listOfNotNull(state.qualityLabel, state.latencyLabel).filter { it.isNotBlank() }.forEach { add(it to false) }
                        }
                        if (techBadges.isNotEmpty()) {
                            Spacer(Modifier.height(geometry.gapS))
                            Row(horizontalArrangement = Arrangement.spacedBy(geometry.gapS)) {
                                techBadges.forEach { (badge, highlight) ->
                                    TvCinemaBadge(label = badge, highlight = highlight, geometry = geometry)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.width(geometry.gapL))
                    if (clockText.isNotBlank()) {
                        Box(
                            modifier = Modifier.clip(TvShapes.Control).background(TvPalette.CinemaGlass)
                                .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, TvShapes.Control)
                                .padding(horizontal = geometry.gapL, vertical = geometry.gapS),
                        ) {
                            Text(text = clockText, style = TvType.Label, color = TvPalette.OnSurface, maxLines = 1)
                        }
                    }
                }
            }
        }

        // ---- Bottom Cinema Controls & Scrubber (auto-hides cleanly) ----
        AnimatedVisibility(
            visible = state.controlsVisible && !state.emptyVisible && !settingsOpen,
            enter = fadeIn(tween(DesignTokens.Motion.MEDIUM_MS)),
            exit = fadeOut(tween(DesignTokens.Motion.MEDIUM_MS)),
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
        ) {
            Box(
                modifier = Modifier.fillMaxWidth().heightIn(min = scaled.playerBottomScrimHeight).background(
                    // craft-lint: ignore D005 - bottom cinema scrim for scrubber & control readability.
                    Brush.verticalGradient(listOf(Color.Transparent, TvPalette.PlayerBottomScrim)),
                ),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .padding(start = geometry.safeHorizontal, end = geometry.safeHorizontal, bottom = geometry.bottomSafeInset),
                ) {
                    val fraction = if (state.durationMs > 0L) {
                        (shownPosition.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
                    } else 0f
                    val thumbSize = geometry.progressThumb
                    val timeStyle = remember { TvType.Aux.copy(fontFeatureSettings = "tnum") }

                    // Floating Seek Delta Bubble while scrubbing with D-Pad
                    pendingSeekMs?.let { target ->
                        val deltaSec = (target - seekBaseMs) / 1000L
                        val sign = if (deltaSec >= 0L) "+" else ""
                        Box(
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                                .padding(bottom = scaled.playerSeekBubbleGap)
                                .clip(TvShapes.Control)
                                .background(TvPalette.CinemaGlass)
                                .border(TvDimens.ToggleStrokeWidth, TvPalette.Primary, TvShapes.Control)
                                .padding(horizontal = geometry.gapL, vertical = geometry.gapXs),
                        ) {
                            Text(
                                text = "${TvPlayerCopy.formatTime(target)}  (${sign}${deltaSec}s)",
                                style = TvType.Label,
                                color = TvPalette.Primary,
                                maxLines = 1,
                            )
                        }
                    }

                    BoxWithConstraints(modifier = Modifier.fillMaxWidth().height(thumbSize).tvFocusRing(progressFocused)) {
                        Box(
                            modifier = Modifier.align(Alignment.CenterStart).fillMaxWidth().height(progressHeight)
                                .clip(TvShapes.Control).background(TvPalette.Divider),
                        ) {
                            if (bufferedFraction > 0f) {
                                Box(modifier = Modifier.fillMaxWidth(bufferedFraction).fillMaxHeight().background(TvPalette.PlayerTrackBuffered))
                            }
                            if (fraction > 0f) {
                                Box(modifier = Modifier.fillMaxWidth(fraction).fillMaxHeight().background(TvPalette.Primary))
                            }
                        }
                        Box(
                            modifier = Modifier.align(Alignment.CenterStart).offset(x = (maxWidth - thumbSize) * fraction)
                                .size(thumbSize).clip(CircleShape).background(TvPalette.Primary),
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth().padding(top = geometry.gapXs), verticalAlignment = Alignment.CenterVertically) {
                        Text(text = TvPlayerCopy.formatTime(shownPosition), style = timeStyle, color = TvPalette.OnSurface)
                        Spacer(Modifier.weight(1f))
                        Text(text = TvPlayerCopy.formatTime(state.durationMs), style = timeStyle, color = TvPalette.OnSurfaceVariant)
                    }
                    Spacer(Modifier.height(geometry.gapS))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(geometry.controlGap),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (speedPickerOpen) {
                            PlaybackSpeeds.STEPS.forEachIndexed { index, step ->
                                val picked = index == speedPickIndex
                                Box(
                                    modifier = Modifier.heightIn(min = controlHeight).widthIn(min = geometry.controlMinSize)
                                        .tvFocusRing(picked).clip(TvShapes.Control)
                                        .background(
                                            when {
                                                picked -> TvPalette.Primary
                                                step == userSpeed -> TvPalette.Surface3
                                                else -> TvPalette.CinemaGlass
                                            },
                                        )
                                        .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, TvShapes.Control)
                                        .padding(horizontal = geometry.controlPadding, vertical = geometry.gapXs),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = PlaybackSpeeds.label(step),
                                        style = TvType.Label,
                                        color = if (picked) TvPalette.OnPrimary else TvPalette.OnSurface,
                                        maxLines = 1,
                                    )
                                }
                            }
                        } else {
                            controls.forEachIndexed { index, control ->
                                if (control == TvPlayerControl.Progress) return@forEachIndexed
                                val focused = focus.zone == TvPlayerZone.Controls && focus.controlIndex == index
                                val label = when (control) {
                                    TvPlayerControl.Previous -> TvPlayerCopy.PREVIOUS
                                    TvPlayerControl.PlayPause -> if (state.phase == TvPlayerPhase.Playing) TvPlayerCopy.PAUSE else TvPlayerCopy.PLAY
                                    TvPlayerControl.Next -> TvPlayerCopy.NEXT
                                    TvPlayerControl.Episodes -> TvPlayerCopy.EPISODES
                                    TvPlayerControl.AutoNext -> if (state.autoNextEnabled) TvPlayerCopy.AUTO_NEXT_ON else TvPlayerCopy.AUTO_NEXT_OFF
                                    TvPlayerControl.SwitchSource -> TvPlayerCopy.SWITCH_SOURCE
                                    TvPlayerControl.Progress -> TvPlayerCopy.PROGRESS
                                    TvPlayerControl.Speed -> if (userSpeed == PlaybackSpeeds.NORMAL) TvPlayerCopy.SPEED else PlaybackSpeeds.label(userSpeed)
                                }
                                if (control == TvPlayerControl.Episodes) {
                                    Spacer(Modifier.weight(1f))
                                }
                                TvControlButton(label = label, focused = focused, height = controlHeight, geometry = geometry)
                            }
                        }
                    }
                    Spacer(Modifier.height(geometry.gapS))
                    val hint = if (state.hasEpisodes) {
                        "左右快进 · 长按 OK 2倍速 · 上键/菜单 画面与高级设置 · 下键选集"
                    } else {
                        "左右快进 · 长按 OK 2倍速 · 上键/菜单 画面与高级设置"
                    }
                    Text(text = hint, style = TvType.Aux, color = TvPalette.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        // ---- Auto-Play Next Countdown ----
        if (state.autoNextIn > 0) {
            val nextName = state.episodes.firstOrNull { it.index == state.autoNextEpisode }?.name ?: "第 ${state.autoNextEpisode} 集"
            Column(
                modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(start = geometry.safeHorizontal, end = geometry.safeHorizontal, bottom = geometry.bottomSafeInset + geometry.controlHeight + geometry.gapL)
                    .widthIn(max = geometry.contentWidth * INFO_LAYER_WIDTH_FRACTION)
                    .clip(TvShapes.Control).background(TvPalette.CinemaGlass)
                    .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, TvShapes.Control)
                    .padding(horizontal = geometry.gapL, vertical = geometry.gapM),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(text = TvPlayerCopy.AUTO_NEXT_TITLE, style = TvType.Label, color = TvPalette.Primary, maxLines = 1)
                Spacer(Modifier.height(geometry.gapXs))
                Text(text = TvPlayerCopy.autoNextLine(nextName, state.autoNextIn), style = TvType.SectionTitle, color = TvPalette.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(geometry.gapXs))
                Text(text = TvPlayerCopy.AUTO_NEXT_HINT, style = TvType.Aux, color = TvPalette.OnSurfaceVariant, maxLines = 1)
            }
        }

        // ---- Top-Center Boost / Toast Pill ----
        Column(
            modifier = Modifier.align(Alignment.TopCenter).padding(top = geometry.safeVertical),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(geometry.gapXs),
        ) {
            if (boosting) {
                Box(
                    modifier = Modifier.clip(TvShapes.Control).background(TvPalette.CinemaGlass)
                        .border(TvDimens.ToggleStrokeWidth, TvPalette.Primary, TvShapes.Control)
                        .padding(horizontal = geometry.gapL, vertical = geometry.gapS),
                ) {
                    Text(text = "${PlaybackSpeeds.label(PlaybackSpeeds.BOOST)}快放中 »", style = TvType.Label, color = TvPalette.Primary)
                }
            }
            tvToast?.let { msg ->
                Box(
                    modifier = Modifier.clip(TvShapes.Control).background(TvPalette.CinemaGlass)
                        .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, TvShapes.Control)
                        .padding(horizontal = geometry.gapL, vertical = geometry.gapS),
                ) {
                    Text(text = msg, style = TvType.Label, color = TvPalette.OnSurface, maxLines = 1)
                }
            }
        }

        // ---- Loading / Buffering Glass Pill ----
        if ((state.phase == TvPlayerPhase.Loading || isBuffering) && !state.switching && !state.emptyVisible) {
            Row(
                modifier = Modifier.align(Alignment.Center).clip(TvShapes.Control).background(TvPalette.CinemaGlass)
                    .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, TvShapes.Control)
                    .padding(horizontal = geometry.gapXl, vertical = geometry.gapM),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(geometry.gapM),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(geometry.gapXl), color = TvPalette.Primary, strokeWidth = TvDimens.LiveProgressHeight * geometry.scale)
                Text(
                    text = if (state.phase == TvPlayerPhase.Loading) TvPlayerCopy.LOADING else "正在缓冲…",
                    style = TvType.BodySecondary,
                    color = TvPalette.OnSurface,
                )
            }
        }

        // ---- Error Empty State ----
        if (state.emptyVisible) {
            Column(modifier = Modifier.align(Alignment.Center).widthIn(max = geometry.contentWidth * EMPTY_WIDTH_FRACTION), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(text = TvPlayerCopy.ERROR_TITLE, style = TvType.SectionTitle, color = TvPalette.OnSurface, textAlign = TextAlign.Center)
                Spacer(Modifier.height(geometry.gapS))
                Text(text = TvPlayerCopy.emptyDetail(state.phase, state.error), style = TvType.BodySecondary, color = TvPalette.OnSurfaceVariant, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(geometry.gapL))
                TvEmptyStateRow(dimens = scaled, text = TvPlayerCopy.NO_EPG, onRetry = onRetry, focused = true)
            }
        }

        // ---- Episode Drawer ----
        if (state.drawerOpen && state.hasEpisodes) {
            TvEpisodeDrawer(state = state, geometry = geometry, cellHeight = episodeCellHeight, focus = focus)
        }

        // ---- Right-Side TV Cinema Settings & Stream Info Drawer ----
        AnimatedVisibility(
            visible = settingsOpen,
            enter = fadeIn(tween(DesignTokens.Motion.MEDIUM_MS)) + slideInHorizontally(tween(DesignTokens.Motion.MEDIUM_MS)) { it / 2 },
            exit = fadeOut(tween(DesignTokens.Motion.MEDIUM_MS)) + slideOutHorizontally(tween(DesignTokens.Motion.MEDIUM_MS)) { it / 2 },
            modifier = Modifier.fillMaxSize(),
        ) {
            TvCinemaSettingsDrawer(
                rows = settingsRows,
                cursor = settingsCursor.coerceIn(0, (settingsRows.size - 1).coerceAtLeast(0)),
                stats = streamStats,
                sourceLabel = state.sourceLabel,
                panelWidth = scaled.playerSettingsPanelWidth,
                geometry = geometry,
            )
        }

        TvSwitchCover(visible = SwitchCoverPolicy.overlayVisible(state.switching, player != null), target = state.switchingTo, geometry = geometry)
    }
}

@Composable
private fun TvCinemaBadge(label: String, highlight: Boolean, geometry: TvPlayerGeometry) {
    Box(
        modifier = Modifier.clip(TvShapes.Control)
            .background(if (highlight) TvPalette.PlayerBadgeBg else TvPalette.CinemaGlass)
            .border(TvDimens.ToggleStrokeWidth, if (highlight) TvPalette.Primary else TvPalette.CinemaGlassBorder, TvShapes.Control)
            .padding(horizontal = geometry.gapS, vertical = geometry.gapXs),
    ) {
        Text(text = label, style = TvType.Aux, color = if (highlight) TvPalette.Primary else TvPalette.OnSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun TvCinemaSettingsDrawer(
    rows: List<TvSettingsRow>,
    cursor: Int,
    stats: PlayerStreamStats,
    sourceLabel: String,
    panelWidth: Dp,
    geometry: TvPlayerGeometry,
) {
    Box(modifier = Modifier.fillMaxSize().background(TvPalette.PlayerDrawerScrim), contentAlignment = Alignment.CenterEnd) {
        Column(
            modifier = Modifier.width(panelWidth).fillMaxHeight()
                .background(TvPalette.CinemaGlass)
                .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder)
                .padding(horizontal = geometry.gapL, vertical = geometry.safeVertical),
        ) {
            Text(text = "影院设置", style = TvType.SectionTitle, color = TvPalette.OnSurface)
            Spacer(Modifier.height(geometry.gapXs))
            Text(text = "上下选择 · 左右/OK 调整 · 返回关闭", style = TvType.Aux, color = TvPalette.OnSurfaceVariant)
            Spacer(Modifier.height(geometry.gapL))
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(geometry.gapS),
            ) {
                itemsIndexed(rows, key = { _, row -> row.key.name }) { index, row ->
                    val focused = index == cursor
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = geometry.controlHeight)
                            .tvFocusRing(focused).clip(TvShapes.Control)
                            .background(if (focused) TvPalette.PrimaryContainer else TvPalette.Surface2)
                            .padding(horizontal = geometry.gapM, vertical = geometry.gapS),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = row.label,
                            style = TvType.Label,
                            color = if (focused) TvPalette.Primary else TvPalette.OnSurface,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                        )
                        Text(
                            text = row.value,
                            style = TvType.BodySecondary,
                            color = if (focused) TvPalette.OnSurface else TvPalette.OnSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(Modifier.height(geometry.gapM))
            Column(
                modifier = Modifier.fillMaxWidth().clip(TvShapes.Control).background(TvPalette.Surface2)
                    .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, TvShapes.Control)
                    .padding(geometry.gapM),
                verticalArrangement = Arrangement.spacedBy(geometry.gapXs),
            ) {
                Text(text = "流媒体信息", style = TvType.Label, color = TvPalette.Primary)
                TvStatRow("规格", listOfNotNull(stats.resolutionText, stats.fpsBadge).joinToString(" · "))
                TvStatRow("编码", stats.codecText)
                TvStatRow("缓冲", "${stats.bufferedPercent}%")
                if (sourceLabel.isNotBlank()) TvStatRow("线路", sourceLabel)
            }
        }
    }
}

@Composable
private fun TvStatRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text = label, style = TvType.Aux, color = TvPalette.OnSurfaceVariant, modifier = Modifier.weight(1f))
        Text(text = value, style = TvType.Aux, color = TvPalette.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun previousEpisode(state: TvPlayerUiState): TvPlayerEpisode? {
    val index = state.episodes.indexOfFirst { it.index == state.currentEpisode }
    return if (index > 0) state.episodes[index - 1] else null
}

private fun nextEpisode(state: TvPlayerUiState): TvPlayerEpisode? {
    val index = state.episodes.indexOfFirst { it.index == state.currentEpisode }
    return if (index >= 0 && index < state.episodes.lastIndex) state.episodes[index + 1] else null
}

@Composable
private fun TvControlButton(label: String, focused: Boolean, height: Dp, geometry: TvPlayerGeometry) {
    Box(
        modifier = Modifier.heightIn(min = height).widthIn(min = geometry.controlMinSize).tvFocusRing(focused).clip(TvShapes.Control)
            .background(if (focused) TvPalette.Primary else TvPalette.CinemaGlass)
            .border(TvDimens.ToggleStrokeWidth, if (focused) TvPalette.Primary else TvPalette.CinemaGlassBorder, TvShapes.Control)
            .padding(horizontal = geometry.controlPadding, vertical = geometry.gapXs),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TvType.Label,
            color = if (focused) TvPalette.OnPrimary else TvPalette.OnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TvEpisodeDrawer(state: TvPlayerUiState, geometry: TvPlayerGeometry, cellHeight: Dp, focus: TvPlayerFocus) {
    val rows = remember(state.episodes, geometry.episodeColumns) { state.episodes.chunked(geometry.episodeColumns) }
    val listState = remember(state.episodes) { LazyListState() }
    LaunchedEffect(focus.zone, focus.drawerIndex) {
        if (focus.zone == TvPlayerZone.Drawer) {
            listState.scrollToItem(focus.drawerIndex / geometry.episodeColumns)
        }
    }
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Column(
            modifier = Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(topStart = TvShapes.ControlRadius, topEnd = TvShapes.ControlRadius))
                .background(TvPalette.CinemaGlass)
                .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, RoundedCornerShape(topStart = TvShapes.ControlRadius, topEnd = TvShapes.ControlRadius))
                .padding(start = geometry.safeHorizontal, end = geometry.safeHorizontal, top = geometry.gapL, bottom = geometry.bottomSafeInset),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(text = TvPlayerCopy.EPISODES, style = TvType.SectionTitle, color = TvPalette.OnSurface)
                Spacer(Modifier.width(geometry.gapM))
                Text(text = "共 ${state.episodes.size} 集", style = TvType.Aux, color = TvPalette.OnSurfaceVariant)
                Spacer(Modifier.weight(1f))
                Text(text = "BACK 收回选集", style = TvType.Aux, color = TvPalette.OnSurfaceVariant)
            }
            Spacer(Modifier.height(geometry.gapS))
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().heightIn(max = geometry.contentWidth * DRAWER_MAX_HEIGHT_FRACTION),
                verticalArrangement = Arrangement.spacedBy(geometry.gapS),
            ) {
                itemsIndexed(
                    items = rows,
                    key = { _, rowEpisodes -> "ep-row-${rowEpisodes.firstOrNull()?.index ?: 0}" },
                ) { rowIndex, rowEpisodes ->
                    Row(horizontalArrangement = Arrangement.spacedBy(geometry.gutter)) {
                        rowEpisodes.forEachIndexed { column, episode ->
                            val flat = rowIndex * geometry.episodeColumns + column
                            val focused = focus.zone == TvPlayerZone.Drawer && focus.drawerIndex == flat
                            Box(
                                modifier = Modifier.width(geometry.episodeWidth).height(cellHeight).tvFocusRing(focused).clip(TvShapes.Control)
                                    .background(if (episode.index == state.currentEpisode) TvPalette.PrimaryContainer else TvPalette.Surface3)
                                    .padding(horizontal = geometry.gapS),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = episode.name,
                                    style = TvType.Label,
                                    color = if (episode.index == state.currentEpisode) TvPalette.Primary else TvPalette.OnSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvSwitchCover(visible: Boolean, target: String?, geometry: TvPlayerGeometry) {
    val alpha by animateFloatAsState(targetValue = if (visible) 1f else 0f, animationSpec = tween(DesignTokens.Motion.SWITCH_FADE_MS), label = "tv-switch-cover")
    if (alpha <= 0.01f) return
    Box(
        modifier = Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha },
        contentAlignment = Alignment.Center,
    ) {
        Box(modifier = Modifier.fillMaxSize().background(TvPalette.Player.copy(alpha = SWITCH_COVER_ALPHA)))
        Row(
            modifier = Modifier.background(TvPalette.CinemaGlass, CircleShape)
                .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, CircleShape)
                .padding(horizontal = geometry.gapXl, vertical = geometry.gapL),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(geometry.gapXl), color = TvPalette.Primary, strokeWidth = TvDimens.LiveProgressHeight * geometry.scale)
            Spacer(Modifier.width(geometry.gapM))
            Text(text = TvPlayerCopy.switchingLabel(target), style = TvType.BodySecondary, color = TvPalette.OnSurface, maxLines = 1)
        }
    }
}

private fun tvClockNow(): String =
    runCatching { SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()) }.getOrDefault("")
