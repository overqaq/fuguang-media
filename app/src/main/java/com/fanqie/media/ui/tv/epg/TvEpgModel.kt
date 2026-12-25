package com.fanqie.media.ui.tv.epg
import androidx.compose.runtime.Immutable
import com.fanqie.media.core.ChannelNormalizer
import com.fanqie.media.iptv.EpgIndexParser
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
@Immutable data class EpgCell(val channelId: String, val channelName: String, val startMs: Long, val endMs: Long, val title: String, val isNow: Boolean)
@Immutable data class EpgNowNext(val now: String?, val next: String?) { val isEmpty: Boolean get() = now == null && next == null }
@Immutable data class EpgTimelineRow(val channelId: String, val channelName: String, val cells: List<EpgCell>, val number: Int = 0)
@Immutable data class EpgGridGeometry(val startHourMs: Long, val hourWidth: Double, val windowHours: Int)
@Immutable data class EpgGuideState(val index: EpgIndexParser.Index, val selectedDate: String, val scheduledChannelIds: List<String>) {
    val placeholderChannelIds: List<String>
        get() = index.channels.map { it.id }.filterNot { it in scheduledChannelIds.toSet() }
}
object EpgGuideLogic {
    fun dateFormat(timezone: String): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { timeZone = zoneOf(timezone) }
    fun formatDate(epochMs: Long, timezone: String): String = dateFormat(timezone).format(Date(epochMs))
    fun stateFor(index: EpgIndexParser.Index, date: String? = null): EpgGuideState {
        val day = date?.takeIf { d -> index.dates.contains(d) } ?: index.dates.firstOrNull() ?: index.channels.firstOrNull()?.days?.firstOrNull()?.date ?: ""
        return EpgGuideState(
            index = index,
            selectedDate = day,
            scheduledChannelIds = index.channels.filter { it.day(day).status == EpgIndexParser.DayStatus.Ok }.map { it.id },)
    }
    fun dayTabs(index: EpgIndexParser.Index, nowMs: Long, timezone: String): List<Pair<String, String>> {
        val today = formatDate(nowMs, timezone)
        val tomorrow = formatDate(nextDayMs(nowMs, timezone), timezone)
        val shortFormat = SimpleDateFormat("MM-dd", Locale.ROOT).apply { timeZone = zoneOf(timezone) }
        return index.dates.map { date ->
            val label = when (date) {
                today -> "今天"
                tomorrow -> "明天"
                else -> shortFormat.format(isoDateToEpochMs(date, timezone))
            }
            date to label
        }
    }
    private fun nextDayMs(nowMs: Long, timezone: String): Long {
        val calendar = Calendar.getInstance(zoneOf(timezone)).apply { timeInMillis = nowMs; add(Calendar.DAY_OF_MONTH, 1) }
        return calendar.timeInMillis
    }
    private fun isoDateToEpochMs(date: String, timezone: String): Long {
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { timeZone = zoneOf(timezone); isLenient = false }
        val parsed = runCatching { format.parse(date) }.getOrNull()
        return parsed?.time ?: 0L
    }
    fun zoneOf(timezone: String): TimeZone = runCatching { TimeZone.getTimeZone(timezone) }.getOrElse { TimeZone.getDefault() }
            .takeIf { it.id != "GMT" || timezone.equals("GMT", ignoreCase = true) } ?: TimeZone.getDefault()
    fun windowStartMs(nowMs: Long, timezone: String): Long {
        val calendar = Calendar.getInstance(zoneOf(timezone)).apply {
            timeInMillis = nowMs
            clear(Calendar.MILLISECOND)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
        }
        return calendar.timeInMillis
    }
    fun windowForDate(nowMs: Long, date: String, timezone: String, offset: Int, hours: Int): Long {
        val midnight = isoDateToEpochMsAtMidnight(date, timezone)
        if (midnight <= 0L) return pagedWindowStartMs(nowMs, timezone, offset)
        val hour = Calendar.getInstance(zoneOf(timezone)).apply { timeInMillis = nowMs }.get(Calendar.HOUR_OF_DAY)
        val firstHour = if (date == today(timezone, nowMs)) hour else 0
        val lastStart = (24 - hours).coerceAtLeast(0)
        val start = firstHour.coerceAtMost(lastStart) + offset * PAGE_STEP_HOURS
        return midnight + start.coerceIn(0, lastStart) * HOUR_MS
    }
    const val PAGE_STEP_HOURS = 3
    fun pagedWindowStartMs(nowMs: Long, timezone: String, pageOffset: Int): Long = windowStartMs(nowMs, timezone) + pageOffset.toLong() * PAGE_STEP_HOURS * HOUR_MS
    fun clampPageOffset(pageOffset: Int, maxPageOffset: Int = MAX_PAGE_OFFSET): Int =
        pageOffset.coerceIn(-maxPageOffset.coerceAtLeast(0), maxPageOffset.coerceAtLeast(0))
    fun nowLineFraction(nowMs: Long, windowStartMs: Long, windowHours: Int): Float? {
        val windowMs = windowHours.coerceAtLeast(1) * HOUR_MS
        return ((nowMs - windowStartMs).toFloat() / windowMs).coerceIn(0f, 1f)
    }
    fun nowLineInsideWindow(nowMs: Long, windowStartMs: Long, windowHours: Int): Boolean {
        val windowMs = windowHours.coerceAtLeast(1) * HOUR_MS
        return nowMs in windowStartMs..(windowStartMs + windowMs)
    }
    fun nowNext(programmes: List<Triple<Long, Long, String>>, nowMs: Long): EpgNowNext {
        val now = programmes.firstOrNull { (start, end, _) -> nowMs in start until end }
        val next = programmes.filter { (start, _, _) -> start > nowMs }.minByOrNull { (start, _, _) -> start }
        return EpgNowNext(now = now?.third, next = next?.third)
    }
    fun programLineFromIndex(index: EpgIndexParser.Index?, epgChannelId: String?, date: String): String? {
        if (index == null || epgChannelId == null) return null
        val channel = index.channel(epgChannelId) ?: return null
        val day = channel.day(date)
        if (day.status != EpgIndexParser.DayStatus.Ok) return null
        return "正在播出 · 共 ${day.count} 期"
    }
    fun epgIdsForChannels(index: EpgIndexParser.Index?, channelIds: List<String>, channelNames: Map<String, String> = emptyMap()): Map<String, String> {
        if (index == null) return emptyMap()
        return com.fanqie.media.iptv.EpgChannelMatcher.channelToEpg(epgChannels = index.channels, channelIds = channelIds, channelNames = channelNames)
    }
    fun cellsFor(channelId: String, channelName: String, programmes: List<Triple<Long, Long, String>>, windowStartMs: Long, windowEndMs: Long, nowMs: Long): List<EpgCell> = programmes
        .mapNotNull { (start, end, title) -> val clippedStart = maxOf(start, windowStartMs)
            val clippedEnd = minOf(end, windowEndMs)
            if (clippedEnd <= clippedStart) null else EpgCell(channelId = channelId, channelName = channelName, startMs = clippedStart, endMs = clippedEnd, title = title, isNow = nowMs in start until end)
        }.sortedBy { it.startMs }
    fun hourLabels(windowStartMs: Long, windowHours: Int, timezone: String): List<String> {
        val format = SimpleDateFormat("HH:mm", Locale.ROOT).apply { timeZone = zoneOf(timezone) }
        return List(windowHours.coerceAtLeast(1)) { offset -> format.format(Date(windowStartMs + offset.toLong() * HOUR_MS))
        }
    }
    fun programmesFromIndex(index: EpgIndexParser.Index?, date: String): Map<String, List<Triple<Long, Long, String>>> {
        if (index == null) return emptyMap()
        val midnight = isoDateToEpochMsAtMidnight(date, index.timezone)
        if (midnight <= 0L) return emptyMap()
        return index.channels.mapNotNull { channel -> val day = channel.day(date)
            if (day.status != EpgIndexParser.DayStatus.Ok || day.count <= 0) return@mapNotNull null
            val perHour = IntArray(24) { day.count / 24 }
            var remainder = day.count % 24
            var hour = 0
            while (remainder > 0) {
                perHour[hour] += 1
                hour += 1
                remainder -= 1
            }
            var segment = 0
            val programmes: List<Triple<Long, Long, String>> = perHour.toList().mapIndexedNotNull { h, n ->
                if (n <= 0) return@mapIndexedNotNull null
                segment += 1
                val start = midnight + h.toLong() * HOUR_MS
                Triple(start, start + HOUR_MS, "第 $segment 段 · 共 ${day.count} 期")
            }
            channel.id to programmes
        }.toMap()
    }
    private fun isoDateToEpochMsAtMidnight(date: String, timezone: String): Long {
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { timeZone = zoneOf(timezone); isLenient = false }
        val parsed = runCatching { format.parse(date) }.getOrNull() ?: return 0L
        val calendar = Calendar.getInstance(zoneOf(timezone)).apply {
            time = parsed
            clear(Calendar.MILLISECOND)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
        }
        return calendar.timeInMillis
    }
    fun timelineRows(
        state: EpgGuideState, programmesByChannel: Map<String, List<Triple<Long, Long, String>>>, windowStartMs: Long, windowHours: Int, nowMs: Long,
        timezone: String
    ): List<EpgTimelineRow> {
        val windowEndMs = windowStartMs + windowHours.coerceAtLeast(1) * HOUR_MS
        return state.scheduledChannelIds.mapNotNull { id -> val channel = state.index.channel(id) ?: return@mapNotNull null
            EpgTimelineRow(
                channelId = id, channelName = channel.name,
                cells = cellsFor(channelId = id, channelName = channel.name, programmes = programmesByChannel[id].orEmpty(), windowStartMs = windowStartMs, windowEndMs = windowEndMs, nowMs = nowMs,)
            )
        }.mapIndexed { index, row -> row.copy(number = index + 1) }
    }
    const val HOUR_MS = 3_600_000L
    const val MAX_PAGE_OFFSET = 3
    fun today(timezone: String, nowMs: Long = System.currentTimeMillis()): String = formatDate(nowMs, timezone)

    fun daySchedule(
        programmes: List<Triple<Long, Long, String>>,
        nowMs: Long,
        timezone: String,
    ): List<EpgDayProgramItem> {
        if (programmes.isEmpty()) return emptyList()
        val fmt = SimpleDateFormat("HH:mm", Locale.ROOT).apply { timeZone = zoneOf(timezone) }
        return programmes.sortedBy { it.first }.map { (start, end, title) ->
            val status = when {
                nowMs in start until end -> EpgProgramStatus.LIVE
                end <= nowMs -> EpgProgramStatus.PAST
                else -> EpgProgramStatus.UPCOMING
            }
            val progress = if (status == EpgProgramStatus.LIVE && end > start) {
                ((nowMs - start).toFloat() / (end - start).toFloat()).coerceIn(0f, 1f)
            } else 0f
            val range = "${fmt.format(Date(start))} - ${fmt.format(Date(end))}"
            EpgDayProgramItem(
                startMs = start,
                endMs = end,
                timeRange = range,
                startLabel = fmt.format(Date(start)),
                title = title.ifBlank { "未知节目" },
                status = status,
                progress = progress,
            )
        }
    }

    fun initialProgramIndex(items: List<EpgDayProgramItem>): Int {
        if (items.isEmpty()) return 0
        val liveIdx = items.indexOfFirst { it.status == EpgProgramStatus.LIVE }
        if (liveIdx >= 0) return liveIdx
        val upcomingIdx = items.indexOfFirst { it.status == EpgProgramStatus.UPCOMING }
        return if (upcomingIdx >= 0) upcomingIdx else 0
    }

    fun statusBadgeText(item: EpgDayProgramItem, nowMs: Long): String = when (item.status) {
        EpgProgramStatus.LIVE -> {
            val leftMin = ((item.endMs - nowMs).coerceAtLeast(0L) / 60_000L).toInt()
            if (leftMin > 0) "正在播出 · 剩 ${leftMin} 分钟" else "正在播出"
        }
        EpgProgramStatus.UPCOMING -> {
            val waitMin = ((item.startMs - nowMs).coerceAtLeast(0L) / 60_000L).toInt()
            when {
                waitMin in 1..90 -> "${waitMin} 分钟后"
                else -> "未开播"
            }
        }
        EpgProgramStatus.PAST -> "已播完"
    }
}

enum class EpgProgramStatus { PAST, LIVE, UPCOMING }

@Immutable
data class EpgDayProgramItem(
    val startMs: Long,
    val endMs: Long,
    val timeRange: String,
    val startLabel: String,
    val title: String,
    val status: EpgProgramStatus,
    val progress: Float = 0f,
)
