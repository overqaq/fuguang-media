package com.fanqie.media.music
enum class MusicQuality(val wire: String, val label: String, val bitrate: Int) {
    LOW("128k", "标准", 128),
    HIGH("320k", "高品质", 320),
    LOSSLESS("flac", "无损", 999),
    ;
    companion object {
        fun fromWire(raw: String?): MusicQuality? {
            val key = raw?.trim()?.lowercase()?.ifBlank { null } ?: return null
            return when {
                key in setOf("128k", "128s", "standard", "128") -> LOW
                key in setOf("320k", "320s", "exhigh", "320") -> HIGH
                key in setOf("flac", "flac24bit", "24bit", "master", "hires", "atmos", "atmos_plus", "atmos_2", "jymaster", "doalby", "lossless") -> LOSSLESS
                else -> null
            }
        }
        fun downgrade(quality: MusicQuality): MusicQuality = when (quality) {
            LOSSLESS -> HIGH
            HIGH -> LOW
            LOW -> LOW
        }
    }
}
enum class MusicCapability { SEARCH, URL, LYRIC, CHART, ARTIST_SEARCH, ARTIST_SONGS, ARTIST_ALBUMS, ARTIST_INFO, ALBUM_SEARCH, ALBUM_DETAIL, ALBUM_INFO }
data class MusicTrack(
    val stableKey: String, val sourceId: String, val extId: String, val title: String, val artist: String, val album: String = "",
    val durationMs: Long = 0L, val cover: String? = null, val playUrlHint: String? = null, val lyricHint: String? = null,
    val maxQuality: MusicQuality? = null, val artistId: String? = null, val albumId: String? = null)
data class MusicArtist(
    val id: String, val name: String, val avatar: String? = null, val alias: String = "", val songCount: Int = 0, val albumCount: Int = 0,
    val sourceId: String = "", val description: String = "")
data class MusicAlbum(
    val id: String, val name: String, val cover: String? = null, val artist: String = "", val artistId: String? = null,
    val publishTimeMs: Long = 0L, val songCount: Int = 0, val sourceId: String = "")
data class MusicAlbumFull(val album: MusicAlbum, val description: String = "", val songs: List<MusicTrack> = emptyList())
data class MusicArtistFull(val artist: MusicArtist, val albums: List<MusicAlbum> = emptyList())
data class MusicPlayTarget(val sourceId: String, val url: String, val quality: MusicQuality, val headers: Map<String, String> = emptyMap(), val expireAtMs: Long = 0L)
data class MusicChart(val id: String, val name: String, val sourceId: String, val upstreamId: String)
data class MusicEndpoint(
    val path: String = "", val method: String = "GET", val query: Map<String, String> = emptyMap(), val list: String = "", val fields: Map<String,
    String> = emptyMap(), val capability: MusicCapability = MusicCapability.SEARCH, val meta: Map<String, String> = emptyMap())
data class MusicSourceConfig(
    val id: String, val name: String, val base: String, val priority: Int = 0, val headers: Map<String, String> = emptyMap(),
    val capabilities: Set<MusicCapability> = emptySet(), val endpoints: Map<MusicCapability, MusicEndpoint> = emptyMap(),
    val qualities: Set<MusicQuality> = setOf(MusicQuality.LOW, MusicQuality.HIGH), val enabledByDefault: Boolean = true,
    val userAdded: Boolean = false) {
    fun endpoint(capability: MusicCapability): MusicEndpoint? = if (capability in capabilities) endpoints[capability] else null
    fun bestQuality(preferred: MusicQuality): MusicQuality {
        if (preferred in qualities) return preferred
        var q = preferred
        repeat(2) { q = MusicQuality.downgrade(q); if (q in qualities) return q }
        return qualities.minByOrNull { it.ordinal } ?: MusicQuality.LOW
    }
}
object MusicKeys {
    private val KUGOU_IMAGE_HOSTS = listOf("http://imge.kugou.com/", "http://singerimg.kugou.com/")
    fun normalize(raw: String?): String = raw.orEmpty().trim().lowercase().replace(Regex("[\\s\\-_·、,，.。!！?？'\"()（）\\[\\]【】]+"), "")
    fun stableKey(title: String, artist: String): String = "${normalize(title)}::${normalize(artist)}"
    fun searchQuery(raw: String): String = raw.trim()
    /**
     * 封面地址归一：酷狗接口给的图片是 http:// 且带 {size} 占位（imge.kugou.com/stdmusic/{size}/…），
     * 换成 https + 实际尺寸，否则 Coil 在 Android 9+ 明文/坏 URL 拉不到图。
     */
    fun coverUrl(raw: String?): String? {
        val url = raw?.trim().orEmpty()
        if (!url.startsWith("http")) return null
        val sized = url.replace("{size}", COVER_SIZE)
        val upgraded = if (KUGOU_IMAGE_HOSTS.any { sized.startsWith(it) }) sized.replaceFirst("http://", "https://") else sized
        return upgraded
    }
    fun publishTimeMs(raw: String?): Long {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return 0L
        text.toLongOrNull()?.let { millis -> return if (millis in 1 until 100_000_000_000L) millis * 1000L else millis }
        DATE_PATTERNS.forEach { pattern ->
            val parsed = runCatching { java.text.SimpleDateFormat(pattern, java.util.Locale.US).parse(text.take(pattern.length)) }.getOrNull()
            if (parsed != null) return parsed.time
        }
        return 0L
    }
    const val COVER_SIZE = "400"
    private val DATE_PATTERNS = listOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd")
    fun platformOf(sourceId: String?): String? = when {
        sourceId.isNullOrBlank() -> null
        sourceId.contains("netease") || sourceId.contains("163") || sourceId.contains("gdstudio") || sourceId.endsWith("wy") -> "wy"
        sourceId.contains("kugou") || sourceId.endsWith("kg") -> "kg"
        sourceId.contains("kuwo") || sourceId.endsWith("kw") -> "kw"
        sourceId.contains("tencent") || sourceId.contains("qq") || sourceId.endsWith("tx") -> "tx"
        sourceId.contains("migu") || sourceId.endsWith("mg") -> "mg"
        else -> null
    }
}
object MusicPartitions {
    const val FAVORITE = "music"
    const val HISTORY = "music"
}
