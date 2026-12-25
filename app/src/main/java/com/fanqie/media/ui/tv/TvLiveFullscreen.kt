package com.fanqie.media.ui.tv
import android.util.Log
import com.fanqie.media.vod.LiveMemoryStation
private const val TAG = "FanqieTv"
object TvLiveFullscreenLogic {
    const val numberInputTimeoutMs: Long = 1_500L
    const val MAX_NUMBER_DIGITS = 3
    fun moveAndSwitch(cursor: Int, delta: Int, channelCount: Int): Int? {
        if (channelCount <= 0) return null
        val from = cursor.coerceIn(0, channelCount - 1)
        val next = (from + delta).coerceIn(0, channelCount - 1)
        return if (next == from) null else next
    }
    fun openOverlay(channels: List<TvLiveChannel>, currentChannelId: String?): Int {
        if (channels.isEmpty()) return -1
        val index = channels.indexOfFirst { it.id == currentChannelId }
        return if (index >= 0) index else 0
    }
    fun pushDigit(input: String?, digit: Int): String {
        val d = digit.coerceIn(0, 9)
        val current = input.orEmpty()
        return if (current.length >= MAX_NUMBER_DIGITS) d.toString() else current + d
    }
    fun resolveNumberTarget(channels: List<TvLiveChannel>, input: String?): TvLiveChannel? {
        val digits = input?.trim().orEmpty()
        if (digits.isEmpty() || digits.any { it < '0' || it > '9' }) return null
        val number = digits.toIntOrNull() ?: return null
        if (number < 1 || number > channels.size) return null
        return channels[number - 1]
    }
    fun numberTargetIndex(channels: List<TvLiveChannel>, input: String?): Int? {
        val hit = resolveNumberTarget(channels, input) ?: return null
        val index = channels.indexOfFirst { it.id == hit.id }
        return index.takeIf { it >= 0 }
    }
    const val LAYER_OVERLAY = "live-fullscreen-overlay"
    const val LAYER_FULLSCREEN = "live-fullscreen-page"
    fun backLayerOf(overlayOpen: Boolean, fullscreenOpen: Boolean): String = when {
        overlayOpen -> LAYER_OVERLAY
        fullscreenOpen -> LAYER_FULLSCREEN
        else -> TvBackDispatcher.PAGE_EXIT
    }
    fun startupChannel(channels: List<TvLiveChannel>, memoryTitle: String?): TvLiveChannel? {
        val memoryKey = memoryTitle?.takeIf { it.isNotBlank() }?.let { LiveMemoryStation.stableKey(it) }
        if (!memoryKey.isNullOrEmpty()) {
            val hit = channels.firstOrNull { LiveMemoryStation.stableKey(it.name) == memoryKey }
            if (hit != null) return hit
        }
        val cctv1Key = LiveMemoryStation.stableKey("CCTV-1")
        return channels.firstOrNull { LiveMemoryStation.stableKey(it.name) == cctv1Key } ?: channels.firstOrNull()
    }
    fun numberedChannels(channels: List<TvLiveChannel>): List<TvLiveChannel> = TvLiveCatalogLogic.withNumbers(channels)
}
object TvLiveSourceFlow {
    const val LAYER_SOURCE = "live-fullscreen-source"
    data class KeyResult(val state: TvLiveFullscreenState, val pickedIndex: Int? = null, val consumed: Boolean = true)
    fun options(channel: TvLiveChannel?): List<String?> {
        val streams = channel?.streams.orEmpty().filter { it.url.isNotBlank() }.distinctBy { it.url }
        return listOf(null) + streams.map { it.url }
    }
    fun initialCursor(channel: TvLiveChannel?, playingUrl: String?, manualUrl: String?): Int {
        val streams = channel?.streams.orEmpty().filter { it.url.isNotBlank() }.distinctBy { it.url }
        val target = playingUrl?.takeIf { url -> streams.any { it.url == url } } ?: manualUrl?.takeIf { url -> streams.any { it.url == url } } ?: return 0
        return streams.indexOfFirst { it.url == target }.coerceAtLeast(0) + 1
    }
    fun moveCursor(cursor: Int, delta: Int, optionCount: Int): Int? {
        if (optionCount <= 0) return null
        val from = cursor.coerceIn(0, optionCount - 1)
        val next = (from + delta).coerceIn(0, optionCount - 1)
        return if (next == from) null else next
    }
    fun routeKey(state: TvLiveFullscreenState, action: TvKeyAction, digit: Int?, options: List<String?>): KeyResult {
        if (!state.sourceOverlayOpen) return KeyResult(state, null, false)
        return when (action) {
            TvKeyAction.Back -> KeyResult(state.copy(sourceOverlayOpen = false, sourceCursor = 0), pickedIndex = null, consumed = true)
            TvKeyAction.Confirm -> {
                val count = options.size.coerceAtLeast(0)
                if (count == 0) {
                    KeyResult(state.copy(sourceOverlayOpen = false, overlayOpen = false, sourceCursor = 0), pickedIndex = null, consumed = true)
                } else {
                    val pick = state.sourceCursor.coerceIn(0, count - 1)
                    KeyResult(state.copy(sourceOverlayOpen = false, overlayOpen = false, sourceCursor = pick,), pickedIndex = pick, consumed = true)
                }
            }
            TvKeyAction.DpadUp -> {
                val next = moveCursor(state.sourceCursor, -1, options.size)
                KeyResult(if (next == null) state else state.copy(sourceCursor = next), pickedIndex = null, consumed = true)
            }
            TvKeyAction.DpadDown -> {
                val next = moveCursor(state.sourceCursor, 1, options.size)
                KeyResult(if (next == null) state else state.copy(sourceCursor = next), pickedIndex = null, consumed = true)
            }
            else -> KeyResult(state, pickedIndex = null, consumed = true)
        }
    }
}
data class TvLiveFullscreenState(
    val fullscreenOpen: Boolean = false, val overlayOpen: Boolean = false, val currentChannelId: String = "", val overlayCursor: Int = 0,
    val numberInput: String = "", val sourceOverlayOpen: Boolean = false, val sourceCursor: Int = 0)
object TvLiveFullscreenFlow {
    fun openSourceOverlay(state: TvLiveFullscreenState, initialCursor: Int): TvLiveFullscreenState {
        val next = state.copy(sourceOverlayOpen = true, sourceCursor = initialCursor.coerceAtLeast(0))
        Log.i(TAG, "TVFULL_SOURCE_OPEN channel=${state.currentChannelId} cursor=${next.sourceCursor}")
        return next
    }
    fun openOverlay(state: TvLiveFullscreenState, channels: List<TvLiveChannel>): TvLiveFullscreenState {
        val highlight = TvLiveFullscreenLogic.openOverlay(channels, state.currentChannelId)
        val next = state.copy(overlayOpen = true, overlayCursor = highlight.coerceAtLeast(0), numberInput = "")
        Log.i(TAG, "TVFULL_OVERLAY open=true cursor=${next.overlayCursor}")
        return next
    }
    fun switchBy(state: TvLiveFullscreenState, delta: Int, channels: List<TvLiveChannel>): Pair<TvLiveFullscreenState, TvLiveChannel?> {
        val next = TvLiveFullscreenLogic.moveAndSwitch(state.overlayCursor, delta, channels.size) ?: run {
                Log.i(TAG, "TVFULL_SWITCH_MISS size=${channels.size} cursor=${state.overlayCursor} input=${state.numberInput}")
                return state to null
            }
        val channel = channels.getOrNull(next) ?: run {
            Log.i(TAG, "TVFULL_SWITCH_MISS size=${channels.size} cursor=$next input=${state.numberInput}")
            return state to null
        }
        return state.copy(overlayCursor = next, currentChannelId = channel.id, numberInput = "") to channel
    }
    fun pushDigit(state: TvLiveFullscreenState, digit: Int): TvLiveFullscreenState =
        state.copy(numberInput = TvLiveFullscreenLogic.pushDigit(state.numberInput, digit))
    fun clearNumberInput(state: TvLiveFullscreenState): TvLiveFullscreenState = state.copy(numberInput = "")
    fun switchByNumber(state: TvLiveFullscreenState, channels: List<TvLiveChannel>): Pair<TvLiveFullscreenState, TvLiveChannel?> {
        val index = TvLiveFullscreenLogic.numberTargetIndex(channels, state.numberInput) ?: run {
                Log.i(TAG, "TVFULL_SWITCH_MISS size=${channels.size} cursor=${state.overlayCursor} input=${state.numberInput}")
                return state.copy(numberInput = "") to null
            }
        val channel = channels[index]
        return state.copy(overlayCursor = index, currentChannelId = channel.id, numberInput = "") to channel
    }
    fun back(state: TvLiveFullscreenState): Pair<TvLiveFullscreenState, String> {
        if (state.sourceOverlayOpen) { return state.copy(sourceOverlayOpen = false, sourceCursor = 0) to TvLiveSourceFlow.LAYER_SOURCE }
        return when (TvLiveFullscreenLogic.backLayerOf(state.overlayOpen, state.fullscreenOpen)) {
            TvLiveFullscreenLogic.LAYER_OVERLAY -> state.copy(overlayOpen = false, numberInput = "") to TvLiveFullscreenLogic.LAYER_OVERLAY
            TvLiveFullscreenLogic.LAYER_FULLSCREEN ->
                state.copy(fullscreenOpen = false, overlayOpen = false, sourceOverlayOpen = false, numberInput = "") to TvLiveFullscreenLogic.LAYER_FULLSCREEN
            else -> state to TvBackDispatcher.PAGE_EXIT
        }
    }
    fun routeKey(state: TvLiveFullscreenState, action: TvKeyAction, digit: Int?, channels: List<TvLiveChannel>): Triple<TvLiveFullscreenState, TvLiveChannel?, Boolean> {
        Log.i(TAG, "TVFULL_KEY action=$action digit=$digit overlay=${state.overlayOpen} number=${state.numberInput}")
        if (action == TvKeyAction.Back) { val (next, _) = back(state); return Triple(next, null, true) }
        if (state.sourceOverlayOpen) { return Triple(state, null, true) }
        if (digit != null) { return Triple(pushDigit(state, digit), null, true) }
        return when (action) {
            TvKeyAction.Confirm ->
                if (state.numberInput.isNotEmpty()) {
                    val (next, channel) = switchByNumber(state, channels)
                    Triple(next, channel, true)
                } else if (state.overlayOpen) {
                    Triple(openSourceOverlay(state, 0), null, true)
                } else { Triple(openOverlay(state, channels), null, true) }
            TvKeyAction.DpadUp -> {
                if (state.numberInput.isNotEmpty()) {
                    val (next, channel) = switchByNumber(state, channels)
                    Triple(next, channel, true)
                } else { val (next, channel) = switchBy(state, -1, channels); Triple(next, channel, true) }
            }
            TvKeyAction.DpadDown -> {
                if (state.numberInput.isNotEmpty()) {
                    val (next, channel) = switchByNumber(state, channels)
                    Triple(next, channel, true)
                } else { val (next, channel) = switchBy(state, 1, channels); Triple(next, channel, true) }
            }
            TvKeyAction.DpadLeft, TvKeyAction.DpadRight ->
                if (state.overlayOpen) Triple(state, null, true) else Triple(state, null, false)
            TvKeyAction.Menu, TvKeyAction.Guide -> Triple(state, null, true)
            else -> Triple(state, null, false)
        }
    }
}
