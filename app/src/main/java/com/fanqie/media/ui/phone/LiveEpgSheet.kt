package com.fanqie.media.ui.phone
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fanqie.media.R
import com.fanqie.media.iptv.*
import com.fanqie.media.ui.theme.*
data class EpgProgramRow(val program: EpgProgram, val startLabel: String, val endLabel: String, val isNow: Boolean, val isPast: Boolean, val progress: Float?)
data class EpgDayTab(val date: String, val label: String, val selected: Boolean)
object LiveEpgSheetLogic {
    fun selectedChannelId(channels: List<IptvChannel>, nowPlayingId: String?, requestedId: String?): String? = channels.firstOrNull { it.id == requestedId }?.id
        ?: channels.firstOrNull { it.id == nowPlayingId }?.id ?: channels.firstOrNull()?.id
    fun programmeRows(programs: List<EpgProgram>, nowMs: Long, timezone: String): List<EpgProgramRow> = programs.map { program ->
        val isNow = nowMs in program.startMs until program.endMs
        EpgProgramRow(
            program = program, startLabel = EpgProgramGuide.clock(program.startMs, timezone),
            endLabel = EpgProgramGuide.clock(program.endMs, timezone), isNow = isNow, isPast = program.endMs <= nowMs,
            progress = if (isNow) EpgProgramGuide.progressOf(program, nowMs) else null)
    }
    fun dayTabs(dates: List<String>, selectedDate: String, timezone: String, nowMs: Long): List<EpgDayTab> = EpgProgramGuide.dayTabLabels(dates, timezone, nowMs).map { (date, label) ->
        EpgDayTab(date = date, label = label, selected = date == selectedDate)
    }
    fun focusIndex(programs: List<EpgProgram>, nowMs: Long): Int = EpgProgramGuide.focusIndex(programs, nowMs)
    fun channelNowLine(programs: List<EpgProgram>, nowMs: Long, timezone: String): String? {
        val current = EpgProgramGuide.current(programs, nowMs)
        if (current != null) return current.title
        val next = EpgProgramGuide.next(programs, nowMs)
        return next?.let { "${EpgProgramGuide.clock(it.startMs, timezone)} ${it.title}" }
    }
    fun nowNext(programs: List<EpgProgram>, nowMs: Long): EpgNowNextPrograms = EpgProgramGuide.nowNext(programs, nowMs)
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun LiveEpgSheet(state: IptvUiState, nowMs: Long, onSelectDate: (String) -> Unit, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = FanqieColors.SurfaceLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = FanqieColors.Outline) },) {
        Column(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.9f).navigationBarsPadding().padding(horizontal = Space.l).padding(bottom = Space.l)) {
            val timezone = state.epgTimezone.takeIf { it.isNotBlank() } ?: "Asia/Shanghai"
            val tabs = remember(state.epgDates, state.epgDate, timezone, nowMs) { LiveEpgSheetLogic.dayTabs(state.epgDates, state.epgDate, timezone, nowMs) }
            val selectedSummary = tabs.firstOrNull { it.selected }?.label
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(text = stringResource(R.string.detail_epg), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                        if (state.epgLoading) {
                            Spacer(modifier = Modifier.width(Space.s))
                            CircularProgressIndicator(modifier = Modifier.size(Space.l), color = FanqieColors.Primary, strokeWidth = 2.dp)
                        }
                    }
                    Spacer(modifier = Modifier.height(Space.xxs))
                    Text(
                        text = when {
                            state.epgLoading -> "正在更新节目单…"
                            selectedSummary != null && state.epgDate.isNotBlank() ->
                                "$selectedSummary · ${state.epgDate}"
                            state.epgDate.isNotBlank() -> state.epgDate
                            else -> state.epgStatus
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,)
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(Space.xxxl)) {
                    Icon(imageVector = Icons.Rounded.Close, contentDescription = stringResource(R.string.close), tint = FanqieColors.OnSurfaceVariant)
                }
            }
            if (tabs.size > 1) {
                Spacer(modifier = Modifier.height(Space.s))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    tabs.forEach { tab -> EpgDayTabChip(
                            tab = tab,
                            onClick = { if (!tab.selected) onSelectDate(tab.date) },)
                    }
                }
            }
            Spacer(modifier = Modifier.height(Space.m))
            if (state.channels.isEmpty()) {
                EpgSheetEmpty(text = "暂时还没有可用频道")
            } else {
                var selectedId by rememberSaveable { mutableStateOf("") }
                val activeId = LiveEpgSheetLogic.selectedChannelId(
                    channels = state.channels,
                    nowPlayingId = state.nowPlaying?.channelId,
                    requestedId = selectedId.takeIf { it.isNotBlank() },)
                val activeChannel = state.channels.firstOrNull { it.id == activeId }
                val channelListState = rememberLazyListState()
                val channelPillState = rememberLazyListState()
                LaunchedEffect(activeId, state.channels.size) {
                    val index = state.channels.indexOfFirst { it.id == activeId }
                    if (index >= 0) { channelListState.scrollToItem(index); channelPillState.scrollToItem(index) }
                }
                val activePrograms = remember(activeId, state.epgProgramsByChannel) {
                    EpgProgramGuide.fromTriples(
                        activeId?.let { state.epgProgramsByChannel[it] }.orEmpty(),)
                }
                val activeRows = remember(activePrograms, nowMs, timezone) { LiveEpgSheetLogic.programmeRows(activePrograms, nowMs, timezone) }
                if (wide) {
                    Row(modifier = Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                        LazyColumn(
                            state = channelListState, modifier = Modifier.width(232.dp).fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(Space.xs), contentPadding = PaddingValues(bottom = Space.l)) {
                            items(state.channels, key = { "epg_ch_${it.id}" }) { channel -> EpgChannelSideRow(
                                    channel = channel,
                                    selected = channel.id == activeId,
                                    playing = channel.id == state.nowPlaying?.channelId,
                                    nowLine = LiveEpgSheetLogic.channelNowLine(EpgProgramGuide.fromTriples(state.epgProgramsByChannel[channel.id].orEmpty(),), nowMs, timezone),
                                    onClick = { selectedId = channel.id },)
                            }
                        }
                        EpgProgramPane(
                            modifier = Modifier.weight(1f).fillMaxHeight(), channelName = activeChannel?.name, rows = activeRows,
                            loading = state.epgLoading, nowMs = nowMs, dateKey = state.epgDate, timezone = timezone)
                    }
                } else {
                    LazyRow(
                        state = channelPillState, modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s),
                        contentPadding = PaddingValues(bottom = Space.s)) {
                        items(state.channels, key = { "epg_pill_${it.id}" }) { channel -> EpgChannelPill(
                                channel = channel,
                                selected = channel.id == activeId,
                                playing = channel.id == state.nowPlaying?.channelId,
                                onClick = { selectedId = channel.id },)
                        }
                    }
                    EpgProgramPane(
                        modifier = Modifier.fillMaxWidth().weight(1f), channelName = activeChannel?.name, rows = activeRows,
                        loading = state.epgLoading, nowMs = nowMs, dateKey = state.epgDate, timezone = timezone)
                }
            }
        }
    }
}
@Composable private fun EpgDayTabChip(tab: EpgDayTab, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick), shape = RoundedCornerShape(10.dp),
        color = if (tab.selected) FanqieColors.Primary else FanqieColors.SurfaceContainer,
        contentColor = if (tab.selected) FanqieColors.OnPrimary else FanqieColors.OnSurfaceVariant,
        border = if (tab.selected) null else BorderStroke(1.dp, FanqieColors.OutlineVariant)
    ) { Text(text = tab.label, modifier = Modifier.padding(horizontal = Space.m, vertical = Space.s), style = MaterialTheme.typography.labelLarge, maxLines = 1) }
}
@Composable private fun EpgChannelPill(channel: IptvChannel, selected: Boolean, playing: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick), shape = RoundedCornerShape(12.dp),
        color = if (selected) FanqieColors.PrimaryContainer else FanqieColors.SurfaceContainer,
        contentColor = if (selected) FanqieColors.OnPrimaryContainer else FanqieColors.OnSurface,
        border = BorderStroke(1.dp, if (selected) FanqieColors.Primary else FanqieColors.OutlineVariant)) {
        Row(
            modifier = Modifier.padding(horizontal = Space.m, vertical = Space.s), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            if (playing) { Box(modifier = Modifier.size(Space.s).clip(CircleShape).background(FanqieColors.Primary)) }
            Text(text = channel.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
@Composable private fun EpgChannelSideRow(channel: IptvChannel, selected: Boolean, playing: Boolean, nowLine: String?, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick), shape = RoundedCornerShape(12.dp),
        color = if (selected) FanqieColors.PrimaryContainer else FanqieColors.SurfaceContainer,
        contentColor = if (selected) FanqieColors.OnPrimaryContainer else FanqieColors.OnSurface,
        border = BorderStroke(1.dp, if (selected) FanqieColors.Primary else FanqieColors.OutlineVariant)) {
        Column(modifier = Modifier.padding(horizontal = Space.m, vertical = Space.s)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                if (playing) { Box(modifier = Modifier.size(Space.s).clip(CircleShape).background(if (selected) FanqieColors.Primary else FanqieColors.Success)) }
                Text(text = channel.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(modifier = Modifier.height(Space.xxs))
            Text(
                text = nowLine ?: "暂无节目单", style = MaterialTheme.typography.bodySmall,
                color = if (selected) FanqieColors.OnPrimaryContainer else FanqieColors.OnSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
}
@Composable
private fun EpgProgramPane(modifier: Modifier, channelName: String?, rows: List<EpgProgramRow>, loading: Boolean, nowMs: Long, dateKey: String, timezone: String) {
    val listState = rememberLazyListState()
    val focusIndex = remember(rows, nowMs, timezone) {
        LiveEpgSheetLogic.focusIndex(rows.map { it.program }, nowMs)
    }
    LaunchedEffect(channelName, dateKey, rows.size) { if (rows.isNotEmpty() && focusIndex >= 0) listState.scrollToItem(focusIndex) }
    Column(modifier = modifier) {
        channelName?.let {
            Text(
                text = "$it 今日节目", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = Space.xs))
        }
        when {
            loading && rows.isEmpty() -> EpgSheetEmpty(text = "正在加载节目单…", showSpinner = true)
            rows.isEmpty() -> EpgSheetEmpty(text = "这一天暂无节目单，换个日期看看")
            else -> LazyColumn(
                state = listState, modifier = Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(Space.s),
                contentPadding = PaddingValues(bottom = Space.l)) {
                items(
                    items = rows,
                    key = { "${it.program.startMs}_${it.program.title}_${it.program.endMs}" },
                ) { row -> EpgProgramItem(row = row)
                }
            }
        }
    }
}
@Composable private fun EpgProgramItem(row: EpgProgramRow) {
    val background = when {
        row.isNow -> FanqieColors.PrimaryContainer
        row.isPast -> FanqieColors.Surface
        else -> FanqieColors.SurfaceContainer
    }
    val titleColor = when {
        row.isNow -> FanqieColors.OnPrimaryContainer
        row.isPast -> FanqieColors.OnSurfaceVariant
        else -> FanqieColors.OnSurface
    }
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(background).then(
                if (row.isNow) {
                    Modifier.padding(Space.xxs)
                } else { Modifier },
            ).padding(horizontal = Space.m, vertical = Space.s),
        verticalAlignment = Alignment.Top,) {
        Column(modifier = Modifier.widthIn(min = 48.dp)) {
            Text(text = row.startLabel, style = MaterialTheme.typography.labelLarge, color = if (row.isNow) FanqieColors.Primary else titleColor, maxLines = 1)
            Text(text = row.endLabel, style = MaterialTheme.typography.labelSmall, color = FanqieColors.OnSurfaceVariant, maxLines = 1)
        }
        Spacer(modifier = Modifier.width(Space.m))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (row.isNow) {
                    Box(modifier = Modifier.size(Space.s).clip(CircleShape).background(FanqieColors.Primary))
                    Spacer(modifier = Modifier.width(Space.xs))
                }
                Text(
                    text = row.program.title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (row.isNow) FontWeight.SemiBold else FontWeight.Normal, color = titleColor, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
            }
            if (row.isNow) {
                Spacer(modifier = Modifier.height(Space.xs))
                Text(text = "正在播出", style = MaterialTheme.typography.labelSmall, color = FanqieColors.Primary, maxLines = 1)
                row.progress?.let { fraction -> Spacer(modifier = Modifier.height(Space.xs))
                    EpgProgressBar(fraction = fraction)
                }
            }
        }
    }
}
@Composable fun EpgProgressBar(fraction: Float, modifier: Modifier = Modifier) {
    val safe = fraction.coerceIn(0f, 1f)
    Box(modifier = modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(FanqieColors.OutlineVariant)) {
        if (safe > 0f) { Box(modifier = Modifier.fillMaxWidth(safe).height(3.dp).clip(RoundedCornerShape(2.dp)).background(FanqieColors.Primary)) }
    }
}
@Composable private fun ColumnScope.EpgSheetEmpty(text: String, showSpinner: Boolean = false) {
    Box(modifier = Modifier.fillMaxWidth().weight(1f, fill = false), contentAlignment = Alignment.Center) {
        Column(modifier = Modifier.padding(vertical = Space.xxl), horizontalAlignment = Alignment.CenterHorizontally) {
            if (showSpinner) {
                CircularProgressIndicator(modifier = Modifier.size(Space.xl), color = FanqieColors.Primary, strokeWidth = 2.dp)
                Spacer(modifier = Modifier.height(Space.m))
            }
            Text(text = text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
