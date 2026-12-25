package com.fanqie.media.ui.tv
import com.fanqie.media.vod.LiveMemoryStation
object TvLiveStartupLogic {
    const val EXIT_HOME = "home"
    fun startupChannel(channels: List<TvLiveChannel>, memoryTitle: String?): TvLiveChannel? = TvLiveFullscreenLogic.startupChannel(channels, memoryTitle)
    fun firstFrameSuccess(state: TvPlayerUiState): Boolean = state.firstFrameReached
    fun exitScreenOf(): String = EXIT_HOME
}
