package com.fanqie.media.ui.tv
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import com.fanqie.media.ui.theme.*
import com.fanqie.media.vod.Episode
object TvSelectorOverlayLogic {
    const val WIDTH_FRACTION: Float = 0.34f
    const val BADGE_WIDTH_FRACTION: Float = 0.12245f
    const val SIGNAL_MAX_BARS: Int = 5
    const val SIGNAL_FAST_FACTOR: Int = 2
    data class Row(
        val key: String, val badge: String, val label: String, val secondary: String? = null, val signalBars: Int? = null,
        val highlighted: Boolean = false, val playing: Boolean = false)
    fun channelRows(channels: List<TvLiveChannel>, highlightIndex: Int, playingId: String? = null): List<Row> = channels.mapIndexed { index, channel -> Row(
            key = "sel-ch-${channel.id}",
            badge = channel.number.toString(),
            label = channel.name,
            secondary = channel.epgProgram?.takeIf { it.isNotBlank() },
            highlighted = index == highlightIndex,
            playing = playingId != null && channel.id == playingId,)
    }
    fun episodeRows(episodes: List<Episode>, highlightIndex: Int, playingIndex: Int? = null): List<Row> = episodes.mapIndexed { index, episode -> Row(
        key = "sel-ep-${episode.index}", badge = episode.index.toString(), label = TvDetailLogic.episodeLabel(episode),
        highlighted = index == highlightIndex, playing = playingIndex != null && index == playingIndex)
    }
    fun sourceRows(
        sources: List<TvDetailSourceRow>,
        highlightIndex: Int,
        signals: (TvDetailSourceRow) -> Int? = { signalFromHealth(it.healthScore) },
    ): List<Row> = sources.mapIndexed { index, source -> Row(
        key = "sel-src-${source.sourceId}", badge = (index + 1).toString(), label = source.label, signalBars = signals(source),
        highlighted = index == highlightIndex)
    }
    fun liveSourceRows(channel: TvLiveChannel?, manualUrl: String?, playingUrl: String?, highlightIndex: Int): List<Row> {
        val streams = channel?.streams.orEmpty().filter { it.url.isNotBlank() }.distinctBy { it.url }
        val activeManual = manualUrl?.takeIf { url -> streams.any { it.url == url } }
        val activePlaying = playingUrl?.takeIf { url -> streams.any { it.url == url } }
        val auto = Row(
            key = "sel-live-auto", badge = "A", label = "自动选择", secondary = if (activeManual == null) "按测速与健康度自动挑源" else "取消固定线路，恢复自动选择",
            signalBars = null, highlighted = highlightIndex == 0, playing = activeManual == null)
        val rows = streams.mapIndexed { index, stream ->
            val secondary = buildString {
                append("线路 ${index + 1}")
                if (stream.source.isNotBlank()) append(" · ${stream.source}")
            }
            Row(
                key = "sel-live-${stream.url}", badge = (index + 1).toString(), label = stream.host, secondary = secondary,
                signalBars = signalFromLatency(stream.latencyMs), highlighted = highlightIndex == index + 1,
                playing = (activePlaying ?: activeManual) == stream.url)
        }
        return listOf(auto) + rows
    }
    fun lineRows(lines: List<TvDetailLineRow>, highlightIndex: Int): List<Row> = lines.mapIndexed { index, line -> Row(
        key = "sel-line-$index", badge = (index + 1).toString(),
        label = TvDetailLogic.lineLabel(lineName = line.lineName, index = index + 1, episodeCount = line.episodeCount),
        signalBars = signalFromHealth(line.healthScore) ?: signalFromLatency(line.latencyMs), highlighted = index == highlightIndex)
    }
    fun switchRows(content: TvDetailContent, targets: List<TvDetailSwitchTarget>, highlightIndex: Int): List<Row> {
        var sourceOrdinal = 0
        var lineOrdinal = 0
        return targets.mapIndexed { index, target ->
            when (target) {
                is TvDetailSwitchTarget.Source -> {
                    sourceOrdinal += 1
                    val source = content.sources.firstOrNull { it.sourceId == target.sourceId }
                    Row(
                        key = "sel-src-${target.sourceId}",
                        badge = sourceOrdinal.toString(),
                        label = source?.let { s ->
                            if (s.hasAd) "${s.label} · 广告" else s.label
                        } ?: target.sourceId,
                        secondary = source?.let { TvDetailLogic.episodeCountLine(it.episodeCount) },
                        signalBars = source?.let { signalFromHealth(it.healthScore) ?: signalFromLatency(it.latencyMs) },
                        highlighted = index == highlightIndex,
                        playing = target.sourceId == content.selectedSourceId,)
                }
                is TvDetailSwitchTarget.Line -> {
                    lineOrdinal += 1
                    val line = content.lines.getOrNull(target.lineIndex)
                    Row(
                        key = "sel-line-${target.lineIndex}",
                        badge = lineOrdinal.toString(),
                        label = TvDetailLogic.lineLabel(lineName = line?.lineName, index = target.lineIndex + 1, episodeCount = line?.episodeCount ?: 0),
                        signalBars = line?.let { signalFromHealth(it.healthScore) ?: signalFromLatency(it.latencyMs) },
                        highlighted = index == highlightIndex,
                        playing = target.lineIndex == content.selectedLineIndex,)
                }
            }
        }
    }
    fun signalFromLatency(latencyMs: Long?): Int? {
        val ms = latencyMs ?: return null
        if (ms <= 0L) return null
        val slow = TvLiveCatalogLogic.SLOW_LATENCY_MS
        return when {
            ms < slow -> SIGNAL_MAX_BARS
            ms < slow * SIGNAL_FAST_FACTOR -> (SIGNAL_MAX_BARS + 1) / 2
            else -> 1
        }
    }
    const val HEALTH_BAND: Float = 1f / SIGNAL_MAX_BARS
    fun signalFromHealth(healthScore: Float?): Int? {
        val score = healthScore ?: return null
        if (!score.isFinite() || score <= 0f) return null
        val clamped = score.coerceIn(0f, 1f)
        return when {
            clamped >= 4f * HEALTH_BAND -> SIGNAL_MAX_BARS
            clamped >= 3f * HEALTH_BAND -> 4
            clamped >= 2f * HEALTH_BAND -> 3
            clamped >= HEALTH_BAND -> 2
            else -> 1
        }
    }
}
@Composable
fun TvSelectorOverlay(rows: List<TvSelectorOverlayLogic.Row>, listState: LazyListState, overlayWidth: Dp, modifier: Modifier = Modifier, header: (@Composable () -> Unit)? = null) {
    val dimens = TvDimens.LocalTvScaled.current
    val scale = dimens.scale
    Box(modifier = modifier.fillMaxSize().background(TvPalette.ScrimBar)) {
        LazyColumn(
            state = listState,
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(overlayWidth).background(TvPalette.Surface2).padding(horizontal = TvDimens.SpaceM * scale, vertical = TvDimens.SpaceL * scale),
            verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceXs * scale)) {
            if (header != null) {
                item(key = "selector-header") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = TvDimens.SpaceXs * scale, end = TvDimens.SpaceXs * scale, bottom = TvDimens.SpaceS * scale),
                        horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceXs * scale)
                    ) { header() }
                }
            }
            selectorRows(rows, overlayWidth)
        }
    }
}
private fun LazyListScope.selectorRows(rows: List<TvSelectorOverlayLogic.Row>, overlayWidth: Dp) {
    itemsIndexed(rows, key = { _, row -> row.key }) { _, row -> TvSelectorRow(row = row, badgeWidth = overlayWidth * TvSelectorOverlayLogic.BADGE_WIDTH_FRACTION)
    }
}
@Composable private fun TvSelectorRow(row: TvSelectorOverlayLogic.Row, badgeWidth: Dp) {
    val dimens = TvDimens.LocalTvScaled.current
    val scale = dimens.scale
    val rowHeight = TvDimens.rememberTextHeldHeight(dimens.selectorRowHeight, TvType.CardTitle)
    val labelColor = if (row.playing) TvPalette.Primary else TvPalette.OnSurface
    val badgeColor = if (row.playing) TvPalette.Primary else TvPalette.OnSurfaceVariant
    val subColor = if (row.playing) TvPalette.OnMediaMuted else TvPalette.OnSurfaceVariant
    val badgeText = if (row.key.startsWith("sel-ch-")) row.badge.padStart(3, '0') else row.badge
    val base = when {
        row.playing -> TvPalette.PrimaryContainer
        row.highlighted -> TvPalette.Surface3
        else -> Color.Transparent
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = TvDimens.SpaceM * scale).height(rowHeight).tvFocusRing(focused = row.highlighted).clip(TvShapes.Control).background(base).padding(horizontal = TvDimens.SpaceM * scale, vertical = TvDimens.SpaceS * scale),
        verticalAlignment = Alignment.CenterVertically) {
        Text(text = badgeText, style = TvType.BodySecondary, color = badgeColor, maxLines = 1, modifier = Modifier.width(badgeWidth))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceS * scale)) {
                Text(
                    text = row.label, style = TvType.CardTitle, color = labelColor, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                if (row.playing) { TvPlayingWave(color = TvPalette.Primary) }
            }
            row.secondary?.takeIf { it.isNotBlank() }?.let { secondary ->
                Text(text = secondary, style = TvType.Aux, color = subColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        row.signalBars?.let { bars -> Spacer(Modifier.width(TvDimens.SpaceS * scale))
            TvSignalBars(bars = bars)
        }
    }
}
@Composable private fun TvPlayingWave(color: Color) {
    val scale = TvDimens.LocalTvScaled.current.scale
    val barWidth = TvDimens.FocusRingOffset * scale
    val maxHeight = (TvDimens.SpaceL + TvDimens.SpaceXs) * scale
    Row(modifier = Modifier.height(maxHeight), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(TvDimens.FocusRingOffset * scale)) {
        listOf(0.31f, 0.69f, 0.44f, 0.81f).forEach { ratio ->
            Box(modifier = Modifier.width(barWidth).height(maxHeight * ratio).clip(TvShapes.Control).background(color))
        }
    }
}
@Composable fun TvSignalBars(bars: Int, modifier: Modifier = Modifier) {
    val scale = TvDimens.LocalTvScaled.current.scale
    Row(
        modifier = modifier.height(TvDimens.SpaceL * scale), verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceXs * scale)) {
        for (index in 0 until TvSelectorOverlayLogic.SIGNAL_MAX_BARS) {
            val lit = index < bars
            Box(
                modifier = Modifier.width(TvDimens.SpaceS * scale).height(TvDimens.SpaceL * scale * (index + 1) / TvSelectorOverlayLogic.SIGNAL_MAX_BARS)
                    .clip(TvShapes.Control).background(if (lit) TvPalette.Success else TvPalette.Divider),)
        }
    }
}
