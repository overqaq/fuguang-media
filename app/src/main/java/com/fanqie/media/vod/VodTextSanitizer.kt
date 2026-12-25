package com.fanqie.media.vod
object VodTextSanitizer {
    private val tagRegex = Regex("<[^>]*>")
    private val controlRegex = Regex("[\\u0000-\\u001F]")
    private val spaceRegex = Regex("\\s+")
    private val entities = listOf(
        "&nbsp;" to " ",
        "&amp;" to "&",
        "&lt;" to "<",
        "&gt;" to ">",
        "&quot;" to "\"",
        "&#39;" to "'",
        "&apos;" to "'",)
    fun clean(raw: String?, maxChars: Int = 600): String? {
        if (raw.isNullOrBlank()) return null
        var text = tagRegex.replace(raw, " ")
        text = controlRegex.replace(text, " ")
        for ((entity, value) in entities) text = text.replace(entity, value)
        text = spaceRegex.replace(text, " ").trim()
        if (text.isEmpty()) return null
        if (maxChars <= 0 || text.length <= maxChars) return text
        return text.take(maxChars - 1).trimEnd() + "…"
    }
}
