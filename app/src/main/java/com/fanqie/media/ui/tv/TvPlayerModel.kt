package com.fanqie.media.ui.tv
import com.fanqie.media.iptv.SwitchCoverPolicy
import com.fanqie.media.ui.theme.TvDimens
import com.fanqie.media.vod.*
import java.util.Locale
enum class TvPlayerPhase {
    Loading,
    Playing,
    Paused,
    Error,
    NoSource,
}
data class TvPlayerEpisode(val index: Int, val name: String)
data class TvPlayerUiState(
    val visible: Boolean = false, val phase: TvPlayerPhase = TvPlayerPhase.NoSource, val title: String = "", val episodeLabel: String = "",
    val sourceLabel: String = "", val channelName: String = "", val epgProgram: String? = null, val qualityLabel: String? = null,
    val latencyLabel: String? = null, val liveSourceUrl: String? = null, val switching: Boolean = false, val switchingTo: String? = null,
    val controlsVisible: Boolean = true, val drawerOpen: Boolean = false, val error: String? = null, val canSwitchSource: Boolean = false,
    val positionMs: Long = 0L, val durationMs: Long = 0L, val episodes: List<TvPlayerEpisode> = emptyList(), val currentEpisode: Int = 1,
    val autoNextIn: Int = 0, val autoNextEpisode: Int = 0, val autoNextEnabled: Boolean = true) {
    val hasEpisodes: Boolean get() = episodes.isNotEmpty()
    val emptyVisible: Boolean
        get() = visible && (phase == TvPlayerPhase.Error || phase == TvPlayerPhase.NoSource)
    val firstFrameReached: Boolean
        get() = phase == TvPlayerPhase.Playing || phase == TvPlayerPhase.Paused
    val progressFraction: Float
        get() {
            if (durationMs <= 0L) return 0f
            return (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        }
}
object TvPlayerCopy {
    const val NO_EPG: String = TvLiveCopy.NO_EPG
    const val ERROR_TITLE: String = "该源播放失败"
    const val NO_SOURCE_TITLE: String = "暂无可用源"
    const val RETRY: String = "重 试"
    const val PLAY: String = "播 放"
    const val PAUSE: String = "暂 停"
    const val PREVIOUS: String = "上一集"
    const val NEXT: String = "下一集"
    const val EPISODES: String = "选 集"
    const val PROGRESS: String = "进 度"
    const val SPEED: String = "倍速"
    const val SWITCH_SOURCE: String = "换 源"
    const val AUTO_NEXT_ON: String = "自动连播：开"
    const val AUTO_NEXT_OFF: String = "自动连播：关"
    const val AUTO_NEXT_TITLE: String = "接下来播放"
    const val AUTO_NEXT_HINT: String = "OK 立即播放 · 返回取消"
    const val LOADING: String = "正在载入播放地址…"
    const val SWITCHING: String = "正在换源"
    const val SWITCHING_TO: String = "正在换源 · %s"
    const val LIVE_SOURCES_EXHAUSTED: String = "该频道所有源均无画面，请重试或换台"
    fun switchingLabel(target: String?): String = if (target.isNullOrBlank()) SWITCHING else String.format(Locale.ROOT, SWITCHING_TO, target)
    fun autoNextLine(episodeLabel: String, seconds: Int): String = String.format(Locale.ROOT, "%s · %d 秒后自动播放", episodeLabel, seconds)
    fun formatTime(ms: Long): String {
        val total = (ms.coerceAtLeast(0L) / 1000L)
        val hours = total / 3600L
        val minutes = (total % 3600L) / 60L
        val seconds = total % 60L
        return if (hours > 0L) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        } else { String.format(Locale.ROOT, "%02d:%02d", minutes, seconds) }
    }
    fun emptyDetail(phase: TvPlayerPhase, error: String?): String = when {
        phase == TvPlayerPhase.NoSource -> NO_SOURCE_TITLE
        !error.isNullOrBlank() -> error
        else -> ERROR_TITLE
    }
}
enum class TvPlayerBackAction {
    CloseDrawer,
    HideControls,
    ExitPlayer,
    ExitActivity,
}
object TvPlayerBack {
    const val LAYER_DRAWER = "player-drawer"
    const val LAYER_CONTROLS = "player-controls"
    const val LAYER_PLAYER = "player-page"
    const val LAYER_ACTIVITY = "activity-exit"
    fun topLayer(state: TvPlayerUiState): String = when {
        state.drawerOpen -> LAYER_DRAWER
        state.controlsVisible -> LAYER_CONTROLS
        state.visible -> LAYER_PLAYER
        else -> LAYER_ACTIVITY
    }
    fun next(state: TvPlayerUiState): TvPlayerBackAction = when (topLayer(state)) {
        LAYER_DRAWER -> TvPlayerBackAction.CloseDrawer
        LAYER_CONTROLS -> TvPlayerBackAction.HideControls
        LAYER_PLAYER -> TvPlayerBackAction.ExitPlayer
        else -> TvPlayerBackAction.ExitActivity
    }
    fun after(state: TvPlayerUiState, action: TvPlayerBackAction): TvPlayerUiState = when (action) {
            TvPlayerBackAction.CloseDrawer -> state.copy(drawerOpen = false)
            TvPlayerBackAction.HideControls -> state.copy(controlsVisible = false)
            TvPlayerBackAction.ExitPlayer -> state.copy(visible = false, controlsVisible = false, drawerOpen = false)
            TvPlayerBackAction.ExitActivity -> state
        }
    fun layers(state: TvPlayerUiState): List<String> = buildList {
        if (state.drawerOpen) add(LAYER_DRAWER)
        if (state.controlsVisible) add(LAYER_CONTROLS)
        if (state.visible) add(LAYER_PLAYER)
        add(LAYER_ACTIVITY)
    }
}
object TvSwitchCoverFlow {
    fun onStart(state: TvPlayerUiState, target: String?, episodeLabel: String, episodeIndex: Int, withCover: Boolean): TvPlayerUiState {
        val cover = if (withCover) {
            SwitchCoverPolicy.begin(target ?: episodeLabel)
        } else { SwitchCoverPolicy.end() }
        return state.copy(
            phase = TvPlayerPhase.Loading, currentEpisode = episodeIndex, episodeLabel = episodeLabel, error = null, switching = cover.switching,
            switchingTo = cover.switchingTo)
    }
    fun onFirstFrame(state: TvPlayerUiState, positionMs: Long, durationMs: Long): TvPlayerUiState {
        val end = SwitchCoverPolicy.end()
        return state.copy(
            phase = TvPlayerPhase.Playing, switching = end.switching, switchingTo = end.switchingTo, positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L))
    }
    fun onFailure(state: TvPlayerUiState, message: String): TvPlayerUiState {
        val end = SwitchCoverPolicy.end()
        return state.copy(phase = TvPlayerPhase.Error, error = message, switching = end.switching, switchingTo = end.switchingTo)
    }
    fun onSwitchToNext(state: TvPlayerUiState, target: String?): TvPlayerUiState {
        val cover = SwitchCoverPolicy.begin(target ?: state.channelName)
        return state.copy(phase = TvPlayerPhase.Loading, error = null, switching = cover.switching, switchingTo = cover.switchingTo)
    }
}
object TvAutoNextLogic {
    const val POLL_MS: Long = VodProgress.WRITE_INTERVAL_MS
    const val FAST_POLL_MS: Long = AutoPlayNext.FAST_POLL_MS
    const val WATCH_AHEAD_MS: Long = AutoPlayNext.WATCH_AHEAD_MS
    const val COUNTDOWN_SECONDS: Int = AutoPlayNext.COUNTDOWN_SECONDS
    fun nextIndex(episodes: List<TvPlayerEpisode>, current: Int): Int? = episodes.asSequence().map { it.index }.filter { it > current }.minOrNull()
    fun shouldTrigger(enabled: Boolean, episodes: List<TvPlayerEpisode>, current: Int, positionMs: Long, durationMs: Long): Boolean = enabled &&
        nextIndex(episodes, current) != null && VodProgress.isFinishedAt(positionMs, durationMs)
}
enum class TvPlayerControl { Progress, Previous, PlayPause, Next, Episodes, AutoNext, SwitchSource, Speed }
enum class TvPlayerZone { Controls, Drawer }
fun controlsFor(state: TvPlayerUiState): List<TvPlayerControl> = buildList {
    add(TvPlayerControl.Progress)
    if (state.hasEpisodes) add(TvPlayerControl.Previous)
    add(TvPlayerControl.PlayPause)
    if (state.hasEpisodes) {
        add(TvPlayerControl.Next)
        add(TvPlayerControl.Episodes)
        add(TvPlayerControl.AutoNext)
    }
    if (state.canSwitchSource) add(TvPlayerControl.SwitchSource)
    add(TvPlayerControl.Speed)
}
data class TvPlayerFocus(
    val zone: TvPlayerZone = TvPlayerZone.Controls, val controlIndex: Int = TvPlayerControl.PlayPause.ordinal, val drawerIndex: Int = 0,
    val episodeCount: Int = 0, val columns: Int = TvDimens.EpisodeColumns) {
    val drawerRows: Int
        get() = if (episodeCount <= 0) 0 else (episodeCount + columns - 1) / columns
    fun controlCount(state: TvPlayerUiState): Int = controlsFor(state).size
    fun moveControl(delta: Int, controlCount: Int): TvPlayerFocus {
        if (controlCount <= 0) return this
        val next = (controlIndex + delta).coerceIn(0, controlCount - 1)
        return if (next == controlIndex) this else copy(controlIndex = next)
    }
    fun moveDrawerHorizontal(delta: Int): TvPlayerFocus {
        if (episodeCount <= 0) return this
        val next = (drawerIndex + delta).coerceIn(0, episodeCount - 1)
        return if (next == drawerIndex) this else copy(drawerIndex = next)
    }
    fun moveDrawerVertical(delta: Int): TvPlayerFocus {
        if (episodeCount <= 0) return this
        val next = (drawerIndex + delta * columns).coerceIn(0, episodeCount - 1)
        return if (next == drawerIndex) this else copy(drawerIndex = next)
    }
    fun enterDrawer(state: TvPlayerUiState): TvPlayerFocus {
        if (!state.drawerOpen || episodeCount <= 0) return this
        return copy(zone = TvPlayerZone.Drawer, drawerIndex = drawerIndex.coerceIn(0, episodeCount - 1))
    }
    fun exitDrawer(state: TvPlayerUiState): TvPlayerFocus {
        val controls = controlsFor(state)
        val episodesIndex = controls.indexOf(TvPlayerControl.Episodes).takeIf { it >= 0 } ?: TvPlayerControl.PlayPause.ordinal.coerceAtMost(controls.lastIndex)
        return copy(zone = TvPlayerZone.Controls, controlIndex = episodesIndex.coerceIn(0, controls.lastIndex))
    }
    fun focusedEpisode(state: TvPlayerUiState): TvPlayerEpisode? {
        if (zone != TvPlayerZone.Drawer) return null
        return state.episodes.getOrNull(drawerIndex)
    }
}
object TvPlayerSeek {
    fun step(positionMs: Long, deltaMs: Long, durationMs: Long): Long {
        if (durationMs <= 0L) return positionMs.coerceAtLeast(0L)
        return (positionMs + deltaMs).coerceIn(0L, durationMs)
    }
}
