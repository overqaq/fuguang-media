package com.fanqie.media.iptv
import com.fanqie.media.core.ChannelNormalizer
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
object EpgIndexParser {
    enum class DayStatus { Ok, Empty, Missing }
    data class Day(val date: String, val status: DayStatus, val count: Int)
    data class Channel(val id: String, val name: String, val days: List<Day>) {
        fun day(date: String): Day = days.firstOrNull { it.date == date } ?: Day(date, DayStatus.Missing, 0)
        val hasSchedule: Boolean get() = days.any { it.status == DayStatus.Ok && it.count > 0 }
    }
    data class Index(val generatedAt: String, val timezone: String, val dates: List<String>, val declaredChannelCount: Int, val channels: List<Channel>) {
        val countConserved: Boolean get() = channels.size == declaredChannelCount
        fun channel(id: String): Channel? = channels.firstOrNull { it.id == id }
    }
    fun parse(json: String): Index? = runCatching {
        val root = JSONObject(json)
        if (!root.has("channels")) return null
        val dates = root.optJSONArray("dates")?.let { arr ->
            List(arr.length()) { arr.optString(it) }.filter { it.isNotBlank() }
        }.orEmpty()
        val channelsObj = root.optJSONObject("channels") ?: return null
        val channels = channelsObj.keys().asSequence().mapNotNull { id -> val entry = channelsObj.optJSONObject(id) ?: return@mapNotNull null
            val daysObj = entry.optJSONObject("days")
            val days = if (daysObj == null) {
                dates.map { Day(it, DayStatus.Missing, 0) }
            } else {
                daysObj.keys().asSequence().mapNotNull { date -> val dayObj = daysObj.optJSONObject(date) ?: return@mapNotNull null
                    val status = when (dayObj.optString("status")) {
                        "ok" -> if (dayObj.optInt("count") > 0) DayStatus.Ok else DayStatus.Empty
                        else -> DayStatus.Empty
                    }
                    Day(date, status, dayObj.optInt("count"))
                }.sortedBy { it.date }.toList()
            }
            Channel(
                id = id,
                name = entry.optString("name").ifBlank { id },
                days = days,)
        }.sortedBy { it.id }.toList()
        Index(
            generatedAt = root.optString("generated_at"), timezone = root.optString("tz"), dates = dates,
            declaredChannelCount = root.optInt("channel_count", channels.size), channels = channels)
    }.onFailure {
        android.util.Log.w(EpgLoader.TAG, "EPG_PARSE fail err=${it.message}")
    }.getOrNull()
    fun parseFile(file: File): Index? = parse(file.readText())
}
object EpgChannelMatcher {
    fun normalize(value: String): String = value.lowercase().filter { it.isLetterOrDigit() }
    val epgIdToDisplayNames: Map<String, List<String>> = mapOf(
        "cctv5plus" to listOf("CCTV-5+", "CCTV5+", "CCTV-5plus"), "cctvchild" to listOf("CCTV-少儿", "CCTV少儿", "CCTV-14"),
        "cctvjilu" to listOf("CCTV-纪录", "CCTV纪录", "CCTV-9"), "btv1" to listOf("北京卫视"), "anhui" to listOf("安徽卫视"), "dongfang" to listOf("东方卫视"),
        "dongnan" to listOf("东南卫视"), "guangdong" to listOf("广东卫视"), "hunan" to listOf("湖南卫视"), "jiangsu" to listOf("江苏卫视"),
        "liaoning" to listOf("辽宁卫视"), "shenzhen" to listOf("深圳卫视"), "sichuan" to listOf("四川卫视"), "zhejiang" to listOf("浙江卫视"))
    fun displayNamesFor(epgId: String): List<String> = epgIdToDisplayNames[epgId].orEmpty()
    fun buildMapping(epgChannels: List<EpgIndexParser.Channel>, catalog: List<Triple<String, String?, String>>): Map<String, String> {
        val byTvgId = catalog.mapNotNull { (channelId, tvgId, _) ->
            tvgId?.takeIf { it.isNotBlank() }?.let { it to channelId }
        }.toMap()
        val byName = LinkedHashMap<String, String>()
        catalog.forEach { (channelId, _, displayName) -> val key = normalize(displayName)
            if (!byName.containsKey(key)) byName[key] = channelId
        }
        val mapping = LinkedHashMap<String, String>()
        epgChannels.forEach { epg -> val target = byTvgId[epg.id] ?: epgIdToDisplayNames[epg.id]?.asSequence()?.mapNotNull { byName[normalize(it)] }?.firstOrNull()
                ?: byName[normalize(epg.name)] ?: byName[normalize(epg.id)]
            if (target != null) mapping[epg.id] = target
        }
        return mapping
    }
    fun channelToEpg(epgChannels: List<EpgIndexParser.Channel>, channelIds: List<String>, channelNames: Map<String, String>): Map<String, String> {
        val byNormalizedName = LinkedHashMap<String, String>()
        channelIds.forEach { id -> val name = channelNames[id] ?: id
            val key = ChannelNormalizer.normalize(name)
            if (!byNormalizedName.containsKey(key)) byNormalizedName[key] = id
        }
        val mapping = LinkedHashMap<String, String>()
        epgChannels.forEach { epg ->
            val candidates = buildList {
                add(epg.id)
                add(ChannelNormalizer.normalize(epg.name))
                epgIdToDisplayNames[epg.id].orEmpty().forEach { add(ChannelNormalizer.normalize(it)) }
            }
            val target = candidates.firstNotNullOfOrNull { byNormalizedName[it] }
            if (target != null) mapping[target] = epg.id
        }
        return mapping
    }
}
class EpgIndexStore(private val file: File) {
    constructor(context: android.content.Context) : this(File(context.filesDir, CORE_FILE))
    private val lock = Any()
    @Volatile private var index: EpgIndexParser.Index? = null
    fun load(): EpgIndexParser.Index? {
        read()?.let { index = it }
        return index
    }
    fun save(next: EpgIndexParser.Index) {
        synchronized(lock) {
            runCatching {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(serialize(next))
                if (file.exists()) file.delete()
                tmp.renameTo(file)
                index = next
                android.util.Log.i(EpgLoader.TAG, "EPG_STORE channels=${next.channels.size} dates=${next.dates} " + "conserved=${next.countConserved} file=${file.name}")
            }.onFailure {
                android.util.Log.w(EpgLoader.TAG, "EPG_STORE fail err=${it.message}")
            }
        }
    }
    private fun read(): EpgIndexParser.Index? = runCatching {
        if (!file.exists()) return null
        EpgIndexParser.parse(file.readText())
    }.onFailure {
        android.util.Log.w(EpgLoader.TAG, "EPG_STORE read fail err=${it.message}")
    }.getOrNull()
    private fun serialize(index: EpgIndexParser.Index): String {
        val root = JSONObject()
        root.put("generated_at", index.generatedAt)
        root.put("tz", index.timezone)
        root.put("channel_count", index.declaredChannelCount)
        root.put("dates", org.json.JSONArray(index.dates))
        val channels = JSONObject()
        index.channels.forEach { channel -> val entry = JSONObject()
            entry.put("name", channel.name)
            val days = JSONObject()
            channel.days.forEach { day -> days.put(day.date, JSONObject().put("status", day.status.name.lowercase()).put("count", day.count))
            }
            entry.put("days", days)
            channels.put(channel.id, entry)
        }
        root.put("channels", channels)
        return root.toString()
    }
    private companion object { const val CORE_FILE = "epg_index.json" }
}
fun EpgIndexParser.Index.datesInZone(now: Date = Date()): List<String> {
    val zone = TimeZone.getTimeZone(timezone).takeIf {
        it.id != "GMT" || timezone.equals("GMT", ignoreCase = true)
    } ?: TimeZone.getDefault()
    val format = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { timeZone = zone }
    val calendar = Calendar.getInstance(zone).apply { time = now }
    val today = format.format(now)
    calendar.add(Calendar.DAY_OF_MONTH, 1)
    return listOf(today, format.format(calendar.time))
}
