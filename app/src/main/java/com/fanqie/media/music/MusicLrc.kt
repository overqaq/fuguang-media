package com.fanqie.media.music
object MusicLrc {
    data class Line(val timeMs: Long, val text: String)
    private val TIME_TAG = Regex("\\[(\\d{1,2}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")
    private val OFFSET_TAG = Regex("\\[offset:\\s*([+-]?\\d+)\\s*]", RegexOption.IGNORE_CASE)
    private const val MS_GROUP_MAX = 999
    fun parse(raw: String?): List<Line> {
        val text = raw?.takeIf { it.isNotBlank() } ?: return emptyList()
        val offset = OFFSET_TAG.find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val lines = mutableListOf<Line>()
        text.lineSequence().forEach { line -> val matches = TIME_TAG.findAll(line).toList()
            if (matches.isEmpty()) return@forEach
            val body = line.replace(TIME_TAG, "").trim()
            if (body.isEmpty()) return@forEach
            matches.forEach { match -> val minutes = match.groupValues[1].toLongOrNull() ?: return@forEach
                val seconds = match.groupValues[2].toLongOrNull() ?: return@forEach
                val fractionRaw = match.groupValues[3]
                val fraction = when (fractionRaw.length) {
                    0 -> 0L
                    1 -> fractionRaw.toLong() * 100L
                    2 -> fractionRaw.toLong() * 10L
                    else -> fractionRaw.take(3).toLong()
                }.coerceIn(0L, MS_GROUP_MAX.toLong())
                val time = (minutes * 60_000L + seconds * 1_000L + fraction + offset).coerceAtLeast(0L)
                lines += Line(time, body)
            }
        }
        return lines.sortedBy { it.timeMs }
    }
    fun lineAt(lines: List<Line>, positionMs: Long): Int {
        if (lines.isEmpty() || positionMs < lines.first().timeMs) return -1
        var low = 0
        var high = lines.lastIndex
        while (low < high) { val mid = (low + high + 1) ushr 1; if (lines[mid].timeMs <= positionMs) low = mid else high = mid - 1 }
        return low
    }
}
