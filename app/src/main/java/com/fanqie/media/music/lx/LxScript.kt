package com.fanqie.media.music.lx
data class LxScript(
    val id: String, val name: String, val version: String, val description: String, val homepage: String, val sources: List<String> = emptyList(),
    val tokens: Map<String, String> = emptyMap(), val rawScript: String) {
    val isUsable: Boolean get() = rawScript.contains("globalThis.lx") || rawScript.contains("lx.EVENT_NAMES")
    companion object {
        private val HEADER_FIELD = Regex("""^\s*\*\s*@([a-z_]+)\s+(.*)$""", RegexOption.MULTILINE)
        private val SOURCE_LIST = Regex("""['"]?(kw|kg|tx|wy|mg)['"]?\s*:\s*\{""")
        private val TOKEN_KEYS = listOf("wy_token", "tx_token", "kg_token", "kw_token", "mg_token")
        fun parse(id: String, raw: String, tokens: Map<String, String> = emptyMap()): LxScript? {
            if (!raw.contains("globalThis.lx") && !raw.contains("lx.EVENT_NAMES")) return null
            val fields = HEADER_FIELD.findAll(raw).associate { it.groupValues[1] to it.groupValues[2].trim() }
            return LxScript(
                id = id,
                name = fields["name"].orEmpty().ifBlank { id },
                version = fields["version"].orEmpty(),
                description = fields["description"].orEmpty(),
                homepage = fields["homepage"].orEmpty(),
                sources = SOURCE_LIST.findAll(raw).map { it.groupValues[1] }.distinct().toList(),
                tokens = TOKEN_KEYS.mapNotNull { key ->
                    (tokens[key] ?: fields[key])?.takeIf { it.isNotBlank() }?.let { key to it }
                }.toMap(),
                rawScript = raw,)
        }
    }
}
data class LxRequest(val action: String, val source: String, val infoJson: String)
data class LxResult(val action: String, val payloadJson: String) {
    fun musicUrl(): String? {
        val text = payloadJson.trim()
        if (text.startsWith("http")) return text.trim('"')
        val url = Regex(""""url"\s*:\s*"([^"]+)"""").find(text)?.groupValues?.get(1)
        return url?.takeIf { it.startsWith("http") }
    }
    fun qualityOf(): String {
        val text = payloadJson.trim()
        if (!text.startsWith("{")) return ""
        return Regex(""""quality"\s*:\s*"([^"]+)"""").find(text)?.groupValues?.get(1).orEmpty()
    }
}
