package com.fanqie.media.music
import org.json.*
object MusicJsonPath {
    fun listItems(root: Any?, path: String): List<Any> {
        val value = resolve(root, path.removeSuffix("[]")) ?: return emptyList()
        return when (value) {
            is JSONArray -> (0 until value.length()).mapNotNull { value.opt(it) }
            is JSONObject -> listOf(value)
            else -> emptyList()
        }
    }
    fun resolve(root: Any?, path: String): Any? {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return root
        var current: Any? = root
        for (rawSegment in trimmed.split('.')) {
            if (rawSegment.isEmpty()) return null
            val name = rawSegment.substringBefore('[')
            val bracket = INDEX_IN_SEGMENT.find(rawSegment)?.groupValues?.get(1)?.toIntOrNull()
            val next: Any? = when (val node = current) {
                is JSONObject -> {
                    val value = node.opt(name)
                    if (bracket != null && value is JSONArray && bracket in 0 until value.length()) {
                        value.opt(bracket)
                    } else { value }
                }
                is JSONArray ->
                    if (bracket != null && bracket in 0 until node.length()) node.opt(bracket) else null
                else -> null
            }
            if (next == null || next === JSONObject.NULL) return null
            current = next
        }
        return current
    }
    fun string(item: Any?, path: String): String? = when (val value = resolve(item, path)) {
        null, JSONObject.NULL -> null
        is JSONArray -> if (value.length() == 0) null else value.opt(0)?.toString()
        is JSONObject -> value.toString().ifBlank { null } else -> value.toString().ifBlank { null }
    }
    fun durationMs(item: Any?, path: String): Long {
        val raw = string(item, path)?.trim()?.toLongOrNull() ?: return 0L
        return if (raw in 1 until DURATION_SECOND_CEILING) raw * 1_000L else raw
    }
    /**
     * 字段路径支持 # 后缀变换，适配「只有 filename: 周杰伦 - 晴天」这类合并字段：
     *   - filename#title / filename#artist：按 " - " 拆歌手与歌名
     *   - hash#lower / hash#upper：统一大小写
     */
    fun field(item: Any?, spec: String): String? {
        val mark = spec.indexOf('#')
        if (mark < 0) return string(item, spec)
        val raw = string(item, spec.substring(0, mark)) ?: return null
        return when (spec.substring(mark + 1)) {
            "title" -> splitArtistTitle(raw).second
            "artist" -> splitArtistTitle(raw).first
            "lower" -> raw.lowercase()
            "upper" -> raw.uppercase()
            else -> raw
        }
    }
    fun splitArtistTitle(raw: String): Pair<String, String> {
        val text = raw.trim()
        val mark = text.indexOf(" - ")
        if (mark <= 0 || mark + 3 >= text.length) return "" to text
        return text.substring(0, mark).trim() to text.substring(mark + 3).trim()
    }
    fun isValidPath(path: String): Boolean {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return true
        val mark = trimmed.indexOf('#')
        if (mark >= 0) {
            val suffix = trimmed.substring(mark + 1)
            if (suffix !in TRANSFORMS) return false
            if (mark == 0) return false
        }
        val base = if (mark >= 0) trimmed.substring(0, mark) else trimmed
        return base.split('.').all { segment -> segment.isNotEmpty() && SEGMENT.matches(segment)
        }
    }
    val TRANSFORMS = setOf("title", "artist", "lower", "upper")
    private val INDEX_IN_SEGMENT = Regex("\\[(\\d+)]")
    private val SEGMENT = Regex("^[A-Za-z_][A-Za-z0-9_@\\[\\]]*$")
    const val DURATION_SECOND_CEILING = 100_000L
}
