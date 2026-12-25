package com.fanqie.media.ui.tv
import com.fanqie.media.iptv.*
object TvLiveFailoverLogic {
    data class Cursor(val index: Int = 0, val attemptsOnSource: Int = 0)
    sealed interface Step {
        data object Painted : Step
        data class SwitchNext(val nextIndex: Int) : Step
        data object Exhausted : Step
    }
    fun onWindowEnd(cursor: Cursor, outcome: FirstFrameOutcome, sourceCount: Int): Step {
        if (outcome == FirstFrameOutcome.PAINTED) return Step.Painted
        val attempts = cursor.attemptsOnSource + 1
        if (!FirstFrameFailoverPolicy.shouldSwitchSource(outcome, attempts)) { return Step.Painted }
        val next = cursor.index + 1
        return if (next < sourceCount) Step.SwitchNext(next) else Step.Exhausted
    }
    fun advanced(nextIndex: Int): Cursor = Cursor(index = nextIndex, attemptsOnSource = 0)
    fun playableStreams(streams: List<StreamUrl?>): List<StreamUrl> = streams.filterNotNull().filter { it.url.isNotBlank() }
    fun orderedStreams(streams: List<StreamUrl>, ranking: ChannelRanking?): List<StreamUrl> = RankingEngine.orderStreams(playableStreams(streams), ranking)
    fun prioritizeManual(streams: List<StreamUrl>, manualUrl: String?): List<StreamUrl> {
        val target = manualUrl?.trim().orEmpty()
        if (target.isEmpty()) return streams
        val hit = streams.firstOrNull { it.url == target } ?: return streams
        return listOf(hit) + streams.filterNot { it === hit }
    }
}
