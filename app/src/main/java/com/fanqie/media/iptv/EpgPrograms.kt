package com.fanqie.media.iptv
import android.content.Context
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.*
import com.fanqie.media.core.SharedHttpClient
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
data class EpgProgram(val startMs: Long, val endMs: Long, val title: String)
data class EpgChannelSchedule(val epgChannelId: String, val date: String, val name: String = "", val programs: List<EpgProgram> = emptyList())
data class EpgNowNextPrograms(val current: EpgProgram?, val next: EpgProgram?) {
    val isEmpty: Boolean get() = current == null && next == null
}
object EpgProgramUrls {
    private val safeId = Regex("[A-Za-z0-9_+\\-]+")
    private val safeDate = Regex("\\d{4}-\\d{2}-\\d{2}")
    fun urlFor(indexUrl: String?, epgChannelId: String, date: String): String? {
        val base = indexUrl?.trim().orEmpty().substringBefore('#').substringBefore('?')
        if (base.isBlank() || epgChannelId.isBlank() || date.isBlank()) return null
        if (!safeId.matches(epgChannelId) || !safeDate.matches(date)) return null
        val slash = base.lastIndexOf('/')
        if (slash <= 0) return null
        val dir = base.substring(0, slash)
        return "$dir/$epgChannelId.$date.json"
    }
}
object EpgProgramParser {
    private val iso = Regex(
        """^(\d{4})-(\d{1,2})-(\d{1,2})[T ](\d{1,2}):(\d{2})(?::(\d{2}))?(?:\.\d+)?(Z|[+-]\d{2}:?\d{2})?$""",
    )
    fun parseTimeMs(raw: String?, timezone: String = "Asia/Shanghai"): Long? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        val m = iso.matchEntire(value) ?: return null
        val year = m.groupValues[1].toIntOrNull() ?: return null
        val month = m.groupValues[2].toIntOrNull() ?: return null
        val day = m.groupValues[3].toIntOrNull() ?: return null
        val hour = m.groupValues[4].toIntOrNull() ?: return null
        val minute = m.groupValues[5].toIntOrNull() ?: return null
        val second = m.groupValues[6].toIntOrNull() ?: 0
        if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..60) { return null }
        val offsetRaw = m.groupValues[7]
        val offsetMinutes = parseOffsetMinutes(offsetRaw) ?: return null
        val zone = if (offsetRaw.isEmpty()) {
            runCatching { TimeZone.getTimeZone(timezone) }.getOrElse { TimeZone.getDefault() }.takeIf { it.id != "GMT" || timezone.equals("GMT", ignoreCase = true) }
                ?: TimeZone.getDefault()
        } else { TimeZone.getTimeZone("UTC") }
        val calendar = Calendar.getInstance(zone, Locale.ROOT).apply {
            isLenient = false
            clear()
            set(year, month - 1, day, hour, minute, second)
        }
        val parsed = runCatching { calendar.timeInMillis }.getOrNull() ?: return null
        return if (offsetRaw.isEmpty()) parsed else parsed - offsetMinutes * 60_000L
    }
    private fun parseOffsetMinutes(raw: String): Int? {
        if (raw.isEmpty() || raw.equals("Z", ignoreCase = true)) return 0
        val sign = if (raw[0] == '-') -1 else 1
        val digits = raw.substring(1).replace(":", "")
        if (digits.length != 4) return null
        val h = digits.substring(0, 2).toIntOrNull() ?: return null
        val m = digits.substring(2, 4).toIntOrNull() ?: return null
        if (h > 23 || m > 59) return null
        return sign * (h * 60 + m)
    }
    fun parse(json: String, fallbackChannelId: String = "", fallbackDate: String = "", timezone: String = "Asia/Shanghai"): EpgChannelSchedule? = runCatching {
        val root = JSONObject(json)
        val events = root.optJSONArray("events") ?: return@runCatching null
        val id = root.optString("epg_channel_id").trim().ifBlank { fallbackChannelId }
        val date = root.optString("date").trim().ifBlank { fallbackDate }
        val programs = ArrayList<EpgProgram>(events.length())
        for (i in 0 until events.length()) {
            val event = events.optJSONObject(i) ?: continue
            val start = parseTimeMs(event.optString("start"), timezone) ?: continue
            val end = parseTimeMs(event.optString("stop"), timezone) ?: continue
            val title = event.optString("title").trim()
            if (title.isEmpty() || end <= start) continue
            programs += EpgProgram(startMs = start, endMs = end, title = title)
        }
        EpgChannelSchedule(
            epgChannelId = id,
            date = date,
            name = root.optString("name").trim(),
            programs = programs.sortedBy { it.startMs }.distinctBy { it.startMs to it.title },)
    }.onFailure {
        Log.w(EpgLoader.TAG, "EPG_PROGRAM_PARSE fail err=${it.message}")
    }.getOrNull()
}
class EpgProgramStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, DIR)
    private val lock = Any()
    fun load(epgChannelId: String, date: String, timezone: String = "Asia/Shanghai"): EpgChannelSchedule? = synchronized(lock) {
            runCatching {
                val file = fileFor(epgChannelId, date)
                if (!file.exists()) return null
                EpgProgramParser.parse(json = file.readText(), fallbackChannelId = epgChannelId, fallbackDate = date, timezone = timezone)
            }.onFailure {
                Log.w(EpgLoader.TAG, "EPG_PROGRAM_STORE read fail id=$epgChannelId date=$date err=${it.message}")
            }.getOrNull()
        }
    fun save(epgChannelId: String, date: String, rawBody: String, timezone: String = "Asia/Shanghai"): EpgChannelSchedule? {
        val parsed = EpgProgramParser.parse(json = rawBody, fallbackChannelId = epgChannelId, fallbackDate = date, timezone = timezone) ?: return null
        synchronized(lock) {
            runCatching {
                dir.mkdirs()
                val file = fileFor(epgChannelId, date)
                val tmp = File(dir, file.name + ".tmp")
                tmp.writeText(rawBody)
                if (file.exists()) file.delete()
                if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
            }.onFailure {
                Log.w(EpgLoader.TAG, "EPG_PROGRAM_STORE write fail id=$epgChannelId date=$date err=${it.message}")
            }
        }
        return parsed
    }
    private fun fileFor(epgChannelId: String, date: String): File {
        val safeId = epgChannelId.replace(Regex("[^A-Za-z0-9_+\\-]"), "_")
        val safeDate = date.replace(Regex("[^0-9\\-]"), "_")
        return File(dir, "${safeId}_$safeDate.json")
    }
    private companion object { const val DIR = "epg_programs" }
}
class EpgProgramLoader {
    private val client = SharedHttpClient.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(EpgLoaderTimeout().valueMs, TimeUnit.MILLISECONDS).build()
    suspend fun fetch(url: String): String = suspendCancellableCoroutine { cont -> val call = client.newCall(Request.Builder().url(url).build())
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use { res ->
                        if (!res.isSuccessful) error("http=${res.code}")
                        val body = res.body?.string() ?: error("empty_body")
                        if (body.isBlank()) error("empty_body")
                        body
                    }
                }
                if (cont.isActive) {
                    result.fold(
                        onSuccess = { cont.resume(it) },
                        onFailure = { cont.resumeWithException(it) },)
                }
            }
        })
    }
    private class EpgLoaderTimeout {
        val valueMs: Long = com.fanqie.media.core.CoreConstants.EPG_LOAD_TIMEOUT_MS
    }
}
class EpgProgramRepository(context: Context) {
    private val app = context.applicationContext
    private val store = EpgProgramStore(app)
    private val loader = EpgProgramLoader()
    suspend fun loadDay(indexUrl: String?, epgIds: List<String>, date: String, timezone: String = "Asia/Shanghai"): Map<String, EpgChannelSchedule> = withContext(Dispatchers.IO) {
        val out = LinkedHashMap<String, EpgChannelSchedule>()
        val missing = ArrayList<String>()
        epgIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { id ->
            val cached = runCatching { store.load(id, date, timezone) }.getOrNull()
            if (cached != null) out[id] = cached else missing += id
        }
        if (missing.isNotEmpty()) {
            val semaphore = Semaphore(MAX_PARALLEL)
            val fetched = coroutineScope {
                missing.map { id ->
                    async {
                        semaphore.withPermit { id to fetchOne(indexUrl, id, date, timezone) }
                    }
                }.awaitAll()
            }
            fetched.forEach { (id, schedule) ->
                if (schedule != null) out[id] = schedule
            }
        }
        out
    }
    private suspend fun fetchOne(indexUrl: String?, epgId: String, date: String, timezone: String): EpgChannelSchedule? {
        val url = EpgProgramUrls.urlFor(indexUrl, epgId, date) ?: return null
        return runCatching {
            val body = loader.fetch(url)
            val schedule = store.save(epgId, date, body, timezone) ?: error("parse_fail")
            Log.i(TAG, "EPG_PROGRAM_LOAD ok id=$epgId date=$date count=${schedule.programs.size} bytes=${body.length}")
            schedule
        }.onFailure {
            Log.w(TAG, "EPG_PROGRAM_LOAD fail id=$epgId date=$date err=${it.message}")
        }.getOrNull()
    }
    private companion object { const val TAG = EpgLoader.TAG; const val MAX_PARALLEL = 6 }
}
object EpgProgramGuide {
    fun fromTriples(programs: List<Triple<Long, Long, String>>): List<EpgProgram> =
        programs.map { EpgProgram(startMs = it.first, endMs = it.second, title = it.third) }
    fun toTriples(programs: List<EpgProgram>): List<Triple<Long, Long, String>> = programs.map { Triple(it.startMs, it.endMs, it.title) }
    fun current(programs: List<EpgProgram>, nowMs: Long): EpgProgram? = programs.firstOrNull { nowMs in it.startMs until it.endMs }
    fun next(programs: List<EpgProgram>, nowMs: Long): EpgProgram? = programs.filter { it.startMs > nowMs }.minByOrNull { it.startMs }
            ?: programs.firstOrNull { it.startMs > nowMs }
    fun nowNext(programs: List<EpgProgram>, nowMs: Long): EpgNowNextPrograms = EpgNowNextPrograms(
            current = current(programs, nowMs),
            next = programs.filter { it.startMs > nowMs }.minByOrNull { it.startMs },)
    fun progressOf(program: EpgProgram, nowMs: Long): Float? {
        if (nowMs !in program.startMs until program.endMs) return null
        val span = program.endMs - program.startMs
        if (span <= 0L) return 0f
        return ((nowMs - program.startMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    }
    fun clock(ms: Long, timezone: String): String = SimpleDateFormat("HH:mm", Locale.ROOT).apply { timeZone = zoneOf(timezone) }.format(Date(ms))
    fun timeRange(program: EpgProgram, timezone: String): String = "${clock(program.startMs, timezone)}-${clock(program.endMs, timezone)}"
    fun focusIndex(programs: List<EpgProgram>, nowMs: Long): Int {
        val current = programs.indexOfFirst { nowMs in it.startMs until it.endMs }
        if (current >= 0) return current
        val upcoming = programs.indexOfFirst { it.startMs > nowMs }
        return if (upcoming >= 0) upcoming else programs.lastIndex
    }
    fun dayTabLabels(dates: List<String>, timezone: String, nowMs: Long): List<Pair<String, String>> {
        val today = formatDate(nowMs, timezone)
        val calendar = Calendar.getInstance(zoneOf(timezone), Locale.ROOT).apply { timeInMillis = nowMs; add(Calendar.DAY_OF_MONTH, 1) }
        val tomorrow = formatDate(calendar.timeInMillis, timezone)
        val shortFormat = SimpleDateFormat("MM-dd", Locale.ROOT).apply { timeZone = zoneOf(timezone) }
        return dates.map { date ->
            val label = when (date) {
                today -> "今天"
                tomorrow -> "明天"
                else -> {
                    val parsed = runCatching {
                        SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply {
                            timeZone = zoneOf(timezone)
                            isLenient = false
                        }.parse(date)
                    }.getOrNull()
                    if (parsed != null) shortFormat.format(parsed) else date
                }
            }
            date to label
        }
    }
    fun formatDate(epochMs: Long, timezone: String): String = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { timeZone = zoneOf(timezone) }.format(Date(epochMs))
    private fun zoneOf(timezone: String): TimeZone = runCatching { TimeZone.getTimeZone(timezone) }.getOrElse { TimeZone.getDefault() }
            .takeIf { it.id != "GMT" || timezone.equals("GMT", ignoreCase = true) } ?: TimeZone.getDefault()
}
