package com.fanqie.media.ui.tv.epg

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import com.fanqie.media.iptv.EpgIndexParser
import com.fanqie.media.ui.theme.TvDimens
import com.fanqie.media.ui.theme.TvPalette
import com.fanqie.media.ui.theme.TvShapes
import com.fanqie.media.ui.theme.TvType
import com.fanqie.media.ui.tv.TvBackDispatcher
import com.fanqie.media.ui.tv.TvKeyAction
import com.fanqie.media.ui.tv.TvLiveCopy
import com.fanqie.media.ui.tv.tvFocusRing
import com.fanqie.media.ui.tv.tvKeyActionOf
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "FanqieTv"
const val DEFAULT_WINDOW_HOURS = 6

private enum class EpgFocusZone { DATE, CHANNELS, PROGRAMS }

private data class EpgChannelEntry(
    val channelId: String,
    val channelName: String,
    val number: Int,
    val liveProgram: EpgDayProgramItem?,
)

@Composable
fun TvEpgGridScreen(
    index: EpgIndexParser.Index?,
    nowMs: Long,
    backDispatcher: TvBackDispatcher,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    windowHours: Int = DEFAULT_WINDOW_HOURS,
    programmesByChannel: Map<String, List<Triple<Long, Long, String>>> = emptyMap(),
    selectedDate: String? = null,
    onDateSelected: (String) -> Unit = {},
    currentChannel: String? = null,
    channelNumbers: Map<String, Int> = emptyMap(),
    onTune: (String) -> Unit = {},
    loading: Boolean = false,
) {
    val dimens = TvDimens.LocalTvScaled.current
    val tabHeight = TvDimens.rememberTextHeldHeight(dimens.liveTabHeight, TvType.Label)
    val root = remember { FocusRequester() }
    val channelListState = rememberLazyListState()
    val programListState = rememberLazyListState()

    var localDayIndex by remember { mutableIntStateOf(0) }
    var focusZone by remember { mutableStateOf(EpgFocusZone.CHANNELS) }

    fun back() {
        val layer = backDispatcher.dispatch()
        Log.i(TAG, "TVGUIDE_BACK layer=$layer depth=${backDispatcher.depth}")
        if (layer == TvBackDispatcher.PAGE_EXIT) onExit()
    }
    BackHandler { back() }
    LaunchedEffect(Unit) { runCatching { root.requestFocus() } }

    val state = remember(index, selectedDate) { index?.let { EpgGuideLogic.stateFor(it, selectedDate) } }
    val timezone = index?.timezone?.takeIf { it.isNotBlank() } ?: "Asia/Shanghai"
    val tabs = remember(index, nowMs) { index?.let { EpgGuideLogic.dayTabs(it, nowMs, it.timezone) }.orEmpty() }
    val activeDate = selectedDate?.takeIf { d -> tabs.any { it.first == d } }
        ?: tabs.getOrNull(localDayIndex)?.first
        ?: state?.selectedDate.orEmpty()
    val dayIndex = tabs.indexOfFirst { it.first == activeDate }.coerceAtLeast(0)
    val guide = remember(index, activeDate) { index?.let { EpgGuideLogic.stateFor(it, activeDate) } }

    val channels = remember(guide, programmesByChannel, nowMs, timezone, channelNumbers) {
        val scheduled = guide?.scheduledChannelIds.orEmpty()
        val raw = scheduled.mapNotNull { id ->
            val ch = guide?.index?.channel(id) ?: return@mapNotNull null
            val dayItems = EpgGuideLogic.daySchedule(programmesByChannel[id].orEmpty(), nowMs, timezone)
            val live = dayItems.firstOrNull { it.status == EpgProgramStatus.LIVE }
                ?: dayItems.firstOrNull { it.status == EpgProgramStatus.UPCOMING }
            EpgChannelEntry(
                channelId = id,
                channelName = ch.name,
                number = channelNumbers[id] ?: 0,
                liveProgram = live,
            )
        }
        if (channelNumbers.isEmpty()) raw
        else raw.sortedWith(compareBy<EpgChannelEntry> { channelNumbers[it.channelId] ?: Int.MAX_VALUE }.thenBy { it.channelName })
    }

    val channelIds = remember(channels) { channels.map { it.channelId } }
    var focusedChannelIdx by remember(channelIds, currentChannel) {
        mutableIntStateOf(channelIds.indexOf(currentChannel).coerceAtLeast(0))
    }
    val selectedChannel = channels.getOrNull(focusedChannelIdx.coerceIn(0, (channels.size - 1).coerceAtLeast(0)))

    val dayPrograms = remember(selectedChannel?.channelId, programmesByChannel, nowMs, timezone) {
        val id = selectedChannel?.channelId ?: return@remember emptyList()
        EpgGuideLogic.daySchedule(programmesByChannel[id].orEmpty(), nowMs, timezone)
    }

    var focusedProgramIdx by remember(selectedChannel?.channelId, activeDate, dayPrograms.size) {
        mutableIntStateOf(EpgGuideLogic.initialProgramIndex(dayPrograms))
    }

    LaunchedEffect(focusedChannelIdx, channels.size) {
        if (focusedChannelIdx in channels.indices) {
            val info = channelListState.layoutInfo
            val fullyVisible = info.visibleItemsInfo.any {
                it.index == focusedChannelIdx && it.offset >= 0 && it.offset + it.size <= info.viewportEndOffset
            }
            if (!fullyVisible) runCatching { channelListState.scrollToItem((focusedChannelIdx - 1).coerceAtLeast(0)) }
        }
    }

    LaunchedEffect(selectedChannel?.channelId, activeDate, dayPrograms.size) {
        if (dayPrograms.isNotEmpty()) {
            val initIdx = EpgGuideLogic.initialProgramIndex(dayPrograms)
            focusedProgramIdx = initIdx
            runCatching { programListState.scrollToItem((initIdx - 1).coerceAtLeast(0)) }
        } else {
            focusedProgramIdx = 0
        }
    }

    LaunchedEffect(focusedProgramIdx, focusZone, dayPrograms.size) {
        if (focusZone == EpgFocusZone.PROGRAMS && focusedProgramIdx in dayPrograms.indices) {
            val info = programListState.layoutInfo
            val fullyVisible = info.visibleItemsInfo.any {
                it.index == focusedProgramIdx && it.offset >= 0 && it.offset + it.size <= info.viewportEndOffset
            }
            if (!fullyVisible) runCatching { programListState.scrollToItem((focusedProgramIdx - 2).coerceAtLeast(0)) }
        }
    }

    val selectDay: (Int) -> Unit = { requested ->
        if (tabs.isNotEmpty()) {
            val next = requested.coerceIn(0, tabs.lastIndex)
            localDayIndex = next
            val date = tabs[next].first
            if (date != activeDate) onDateSelected(date)
        }
    }

    val cycleDay: () -> Unit = {
        if (tabs.size > 1) {
            selectDay((dayIndex + 1) % tabs.size)
        }
    }

    LaunchedEffect(channels.size, activeDate) {
        Log.i(TAG, "TVGUIDE_RENDER rows=${channels.size} date=$activeDate hours=$windowHours")
    }

    val clockLabel = remember(nowMs, timezone) {
        runCatching {
            SimpleDateFormat("HH:mm", Locale.ROOT).apply { timeZone = EpgGuideLogic.zoneOf(timezone) }.format(Date(nowMs))
        }.getOrDefault("")
    }

    Box(
        modifier = modifier.fillMaxSize().background(TvPalette.Bg).focusRequester(root).onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (tvKeyActionOf(event.key)) {
                TvKeyAction.Menu -> {
                    cycleDay()
                    true
                }
                TvKeyAction.Back -> {
                    back()
                    true
                }
                TvKeyAction.DpadUp -> {
                    when (focusZone) {
                        EpgFocusZone.DATE -> Unit
                        EpgFocusZone.CHANNELS -> {
                            if (focusedChannelIdx == 0) focusZone = EpgFocusZone.DATE
                            else focusedChannelIdx -= 1
                        }
                        EpgFocusZone.PROGRAMS -> {
                            if (focusedProgramIdx > 0) focusedProgramIdx -= 1
                            else focusZone = EpgFocusZone.DATE
                        }
                    }
                    true
                }
                TvKeyAction.DpadDown -> {
                    when (focusZone) {
                        EpgFocusZone.DATE -> if (channels.isNotEmpty()) focusZone = EpgFocusZone.CHANNELS
                        EpgFocusZone.CHANNELS -> {
                            if (focusedChannelIdx < channels.lastIndex) focusedChannelIdx += 1
                        }
                        EpgFocusZone.PROGRAMS -> {
                            if (focusedProgramIdx < dayPrograms.lastIndex) focusedProgramIdx += 1
                        }
                    }
                    true
                }
                TvKeyAction.DpadLeft -> {
                    when (focusZone) {
                        EpgFocusZone.DATE -> selectDay(dayIndex - 1)
                        EpgFocusZone.PROGRAMS -> focusZone = EpgFocusZone.CHANNELS
                        EpgFocusZone.CHANNELS -> Unit
                    }
                    true
                }
                TvKeyAction.DpadRight -> {
                    when (focusZone) {
                        EpgFocusZone.DATE -> selectDay(dayIndex + 1)
                        EpgFocusZone.CHANNELS -> if (dayPrograms.isNotEmpty()) focusZone = EpgFocusZone.PROGRAMS
                        EpgFocusZone.PROGRAMS -> Unit
                    }
                    true
                }
                TvKeyAction.Confirm -> {
                    when (focusZone) {
                        EpgFocusZone.DATE -> if (channels.isNotEmpty()) focusZone = EpgFocusZone.CHANNELS
                        EpgFocusZone.CHANNELS, EpgFocusZone.PROGRAMS -> {
                            selectedChannel?.channelId?.takeIf { it in channelNumbers }?.let(onTune)
                        }
                    }
                    true
                }
                else -> false
            }
        }.focusable(),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(
                start = dimens.safeHorizontal,
                end = dimens.safeHorizontal,
                top = dimens.safeVertical,
                bottom = dimens.safeVertical,
            ),
        ) {
            // ---- Header Bar: Title + Date Pills + Clock + Remote Hints ----
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(text = "节目单", style = TvType.PageTitle, color = TvPalette.OnSurface)
                Spacer(modifier = Modifier.width(TvDimens.SpaceL))
                tabs.forEachIndexed { idx, (date, label) ->
                    val selected = idx == dayIndex
                    val focused = focusZone == EpgFocusZone.DATE && selected
                    val shortDate = date.removePrefix("${date.substringBefore('-')}-")
                    Box(
                        modifier = Modifier.height(tabHeight).tvFocusRing(focused).clip(TvShapes.Control)
                            .background(if (selected) TvPalette.Primary else TvPalette.Surface2)
                            .border(TvDimens.ToggleStrokeWidth, if (selected) TvPalette.Primary else TvPalette.CinemaGlassBorder, TvShapes.Control)
                            .padding(horizontal = TvDimens.SpaceL),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "$label $shortDate",
                            style = TvType.Label,
                            color = if (selected) TvPalette.OnPrimary else TvPalette.OnSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    Spacer(modifier = Modifier.width(TvDimens.SpaceS))
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "上下选台 · 右键看节目 · 菜单切日期 · OK 切台",
                    style = TvType.Aux,
                    color = TvPalette.OnSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (clockLabel.isNotBlank()) {
                    Spacer(modifier = Modifier.width(TvDimens.SpaceM))
                    Box(
                        modifier = Modifier.clip(TvShapes.Control).background(TvPalette.CinemaGlass)
                            .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, TvShapes.Control)
                            .padding(horizontal = TvDimens.SpaceM, vertical = TvDimens.SpaceXs),
                    ) {
                        Text(text = clockLabel, style = TvType.Label, color = TvPalette.OnSurface, maxLines = 1)
                    }
                }
            }

            Spacer(modifier = Modifier.height(TvDimens.SpaceL))

            if (index == null || channels.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (loading) "正在加载节目单…" else TvLiveCopy.NO_EPG,
                        style = TvType.Body,
                        color = TvPalette.OnSurfaceVariant,
                    )
                }
            } else {
                // ---- Two-Column Master-Detail Cinema Layout ----
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(dimens.gridGutter),
                ) {
                    // Left Column (36%): Channel List with live now-playing & mini progress
                    Column(
                        modifier = Modifier.fillMaxWidth(TvDimens.EpgLeftPaneFraction).fillMaxHeight()
                            .clip(TvShapes.Panel).background(TvPalette.Surface1)
                            .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, TvShapes.Panel)
                            .padding(TvDimens.SpaceM),
                    ) {
                        Row(modifier = Modifier.fillMaxWidth().padding(bottom = TvDimens.SpaceS), verticalAlignment = Alignment.CenterVertically) {
                            Text(text = "电视频道", style = TvType.Label, color = TvPalette.OnSurfaceVariant, modifier = Modifier.weight(1f))
                            Text(text = "${channels.size} 台", style = TvType.Aux, color = TvPalette.OnSurfaceVariant)
                        }
                        LazyColumn(
                            state = channelListState,
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceS),
                            contentPadding = PaddingValues(vertical = TvDimens.SpaceXs),
                        ) {
                            itemsIndexed(channels, key = { _, ch -> ch.channelId }) { idx, ch ->
                                val isSelected = idx == focusedChannelIdx
                                val isFocused = focusZone == EpgFocusZone.CHANNELS && isSelected
                                val isWatching = ch.channelId == currentChannel
                                EpgChannelCard(
                                    entry = ch,
                                    selected = isSelected,
                                    focused = isFocused,
                                    watching = isWatching,
                                    dimens = dimens,
                                )
                            }
                        }
                    }

                    // Right Column (64%): Focused Program Detail Header + Full-Day Vertical Schedule
                    Column(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceM),
                    ) {
                        val highlightedProgram = dayPrograms.getOrNull(focusedProgramIdx)
                            ?: dayPrograms.firstOrNull { it.status == EpgProgramStatus.LIVE }
                            ?: dayPrograms.firstOrNull()
                        val nextProgram = highlightedProgram?.let { cur ->
                            val idx = dayPrograms.indexOf(cur)
                            if (idx >= 0) dayPrograms.getOrNull(idx + 1) else null
                        }

                        EpgFocusDetailCard(
                            channel = selectedChannel,
                            program = highlightedProgram,
                            nextProgram = nextProgram,
                            nowMs = nowMs,
                            canTune = selectedChannel?.channelId in channelNumbers,
                            dimens = dimens,
                        )

                        Column(
                            modifier = Modifier.weight(1f).fillMaxWidth()
                                .clip(TvShapes.Panel).background(TvPalette.Surface1)
                                .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, TvShapes.Panel)
                                .padding(TvDimens.SpaceM),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(bottom = TvDimens.SpaceS),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val dayLabel = tabs.getOrNull(dayIndex)?.second.orEmpty()
                                Text(
                                    text = "${dayLabel}全天节目表",
                                    style = TvType.Label,
                                    color = TvPalette.OnSurface,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = if (dayPrograms.isNotEmpty()) "共 ${dayPrograms.size} 档" else "",
                                    style = TvType.Aux,
                                    color = TvPalette.OnSurfaceVariant,
                                )
                            }
                            if (dayPrograms.isEmpty()) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(
                                        text = if (loading) "正在加载当日节目单…" else TvLiveCopy.NO_EPG,
                                        style = TvType.Body,
                                        color = TvPalette.OnSurfaceVariant,
                                    )
                                }
                            } else {
                                LazyColumn(
                                    state = programListState,
                                    modifier = Modifier.fillMaxSize(),
                                    verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceXs),
                                    contentPadding = PaddingValues(vertical = TvDimens.SpaceXs),
                                ) {
                                    itemsIndexed(dayPrograms, key = { idx, item -> "${selectedChannel?.channelId}_${item.startMs}_$idx" }) { idx, item ->
                                        EpgVerticalProgramRow(
                                            item = item,
                                            nowMs = nowMs,
                                            focused = focusZone == EpgFocusZone.PROGRAMS && idx == focusedProgramIdx,
                                            dimens = dimens,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EpgChannelCard(
    entry: EpgChannelEntry,
    selected: Boolean,
    focused: Boolean,
    watching: Boolean,
    dimens: TvDimens.Scaled,
) {
    val bg = when {
        focused -> TvPalette.PrimaryContainer
        selected -> TvPalette.Surface3
        else -> TvPalette.Surface2
    }
    Column(
        modifier = Modifier.fillMaxWidth().heightIn(min = dimens.epgChannelCardHeight)
            .tvFocusRing(focused).clip(TvShapes.Control).background(bg)
            .padding(horizontal = TvDimens.SpaceM, vertical = TvDimens.SpaceS),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceS)) {
            if (entry.number > 0) {
                Box(
                    modifier = Modifier.width(dimens.liveChannelBadgeWidth).height(dimens.liveChannelBadgeHeight)
                        .clip(TvShapes.Control).background(if (focused || selected) TvPalette.Primary else TvPalette.Surface3),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = entry.number.toString(),
                        style = TvType.Badge,
                        color = if (focused || selected) TvPalette.OnPrimary else TvPalette.OnSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            Text(
                text = entry.channelName,
                style = TvType.CardTitle,
                color = if (focused) TvPalette.Primary else TvPalette.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (watching) {
                Box(modifier = Modifier.size(dimens.liveNowDotSize).clip(CircleShape).background(TvPalette.Live))
            }
        }
        Spacer(modifier = Modifier.height(TvDimens.SpaceXs))
        val sub = entry.liveProgram?.let { "${it.startLabel} ${it.title}" } ?: TvLiveCopy.NO_EPG
        Text(
            text = sub,
            style = TvType.Aux,
            color = if (entry.liveProgram?.status == EpgProgramStatus.LIVE && (focused || selected)) TvPalette.OnSurface else TvPalette.OnSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (entry.liveProgram?.status == EpgProgramStatus.LIVE && entry.liveProgram.progress > 0f) {
            Spacer(modifier = Modifier.height(TvDimens.SpaceXs))
            Box(modifier = Modifier.fillMaxWidth().height(dimens.liveProgressHeight).clip(TvShapes.Control).background(TvPalette.Divider)) {
                Box(modifier = Modifier.fillMaxWidth(entry.liveProgram.progress).fillMaxHeight().background(TvPalette.Primary))
            }
        }
    }
}

@Composable
private fun EpgFocusDetailCard(
    channel: EpgChannelEntry?,
    program: EpgDayProgramItem?,
    nextProgram: EpgDayProgramItem?,
    nowMs: Long,
    canTune: Boolean,
    dimens: TvDimens.Scaled,
) {
    Column(
        modifier = Modifier.fillMaxWidth().heightIn(min = dimens.epgHeaderCardMinHeight)
            .clip(TvShapes.Panel).background(TvPalette.CinemaGlass)
            .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, TvShapes.Panel)
            .padding(horizontal = TvDimens.SpaceL, vertical = TvDimens.SpaceM),
        verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceS),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceS)) {
            if (channel != null && channel.number > 0) {
                Box(
                    modifier = Modifier.clip(TvShapes.Control).background(TvPalette.PrimaryContainer)
                        .padding(horizontal = TvDimens.SpaceS, vertical = TvDimens.SpaceXs),
                ) {
                    Text(text = channel.number.toString().padStart(3, '0'), style = TvType.Badge, color = TvPalette.Primary, maxLines = 1)
                }
            }
            Text(
                text = channel?.channelName.orEmpty(),
                style = TvType.Label,
                color = TvPalette.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (program != null) {
                val isLive = program.status == EpgProgramStatus.LIVE
                Box(
                    modifier = Modifier.clip(TvShapes.Control)
                        .background(if (isLive) TvPalette.PlayerBadgeBg else TvPalette.Surface3)
                        .padding(horizontal = TvDimens.SpaceS, vertical = TvDimens.SpaceXs),
                ) {
                    Text(
                        text = EpgGuideLogic.statusBadgeText(program, nowMs),
                        style = TvType.Aux,
                        color = if (isLive) TvPalette.Primary else TvPalette.OnSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            Spacer(modifier = Modifier.weight(1f))
            if (canTune) {
                Box(
                    modifier = Modifier.clip(TvShapes.Control).background(TvPalette.Primary)
                        .padding(horizontal = TvDimens.SpaceM, vertical = TvDimens.SpaceXs),
                ) {
                    Text(text = "OK 立即观看", style = TvType.Aux, color = TvPalette.OnPrimary, maxLines = 1)
                }
            }
        }
        Text(
            text = program?.title ?: TvLiveCopy.NO_EPG,
            style = TvType.SectionTitle,
            color = TvPalette.OnSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceL)) {
            if (program != null) {
                val timeStyle = remember { TvType.BodySecondary.copy(fontFeatureSettings = "tnum") }
                Text(text = program.timeRange, style = timeStyle, color = TvPalette.Primary, maxLines = 1)
            }
            if (nextProgram != null) {
                Text(
                    text = "下一档  ${nextProgram.startLabel} ${nextProgram.title}",
                    style = TvType.Aux,
                    color = TvPalette.OnSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (program?.status == EpgProgramStatus.LIVE && program.progress > 0f) {
            Box(modifier = Modifier.fillMaxWidth().height(dimens.liveNowProgressHeight).clip(TvShapes.Control).background(TvPalette.Divider)) {
                Box(modifier = Modifier.fillMaxWidth(program.progress).fillMaxHeight().background(TvPalette.Primary))
            }
        }
    }
}

@Composable
private fun EpgVerticalProgramRow(
    item: EpgDayProgramItem,
    nowMs: Long,
    focused: Boolean,
    dimens: TvDimens.Scaled,
) {
    val isLive = item.status == EpgProgramStatus.LIVE
    val isPast = item.status == EpgProgramStatus.PAST
    val bg = when {
        focused -> TvPalette.PrimaryContainer
        isLive -> TvPalette.Surface3
        else -> TvPalette.Surface2
    }
    val timeStyle = remember { TvType.Label.copy(fontFeatureSettings = "tnum") }
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = dimens.epgProgramRowHeight)
            .tvFocusRing(focused).clip(TvShapes.Control).background(bg)
            .padding(horizontal = TvDimens.SpaceM, vertical = TvDimens.SpaceS),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceM),
    ) {
        Text(
            text = item.timeRange,
            style = timeStyle,
            color = when {
                focused || isLive -> TvPalette.Primary
                isPast -> TvPalette.OnSurfaceVariant
                else -> TvPalette.OnSurface
            },
            maxLines = 1,
            modifier = Modifier.width(dimens.epgProgramTimeWidth),
        )
        Text(
            text = item.title,
            style = TvType.Body,
            color = when {
                focused -> TvPalette.OnSurface
                isLive -> TvPalette.Primary
                isPast -> TvPalette.OnSurfaceVariant
                else -> TvPalette.OnSurface
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceXs)) {
            if (isLive) {
                Box(modifier = Modifier.size(dimens.liveNowDotSize).clip(CircleShape).background(TvPalette.Live))
            }
            Text(
                text = if (isLive) "直播中" else EpgGuideLogic.statusBadgeText(item, nowMs),
                style = TvType.Aux,
                color = if (isLive) TvPalette.Primary else TvPalette.OnSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}
