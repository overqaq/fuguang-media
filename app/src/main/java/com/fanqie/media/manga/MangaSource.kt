package com.fanqie.media.manga
import okhttp3.Request
interface MangaSource {
    val id: String
    val name: String
    fun feeds(): List<MangaFeed>
    suspend fun list(feed: MangaFeed, page: Int): List<MangaSummary>
    suspend fun browse(tag: String?, ordering: String, page: Int): List<MangaSummary>
    suspend fun search(query: String, page: Int): List<MangaSummary>
    suspend fun detail(ref: MangaRef): MangaDetail
    suspend fun pages(ref: MangaRef, chapter: MangaChapter): List<MangaPage>
    suspend fun tags(): List<MangaTag> = emptyList()
    fun imageRequest(url: String): Request = Request.Builder().url(url).build()
}
object MangaSourceRegistry {
    private const val TAG = "FanqieRoute"
    fun builtIn(): List<MangaSource> = listOf(CopyMangaSource())
    fun instantiate(config: MangaSourceConfig): MangaSource? = when (config.protocol) {
            MangaSourceConfig.PROTOCOL_COPYMANGA -> CopyMangaSource(config)
            else -> {
                android.util.Log.w(TAG, "MANGA_SOURCE_NO_PARSER id=${config.id} protocol=${config.protocol}")
                null
            }
        }
    fun from(configs: List<MangaSourceConfig>): List<MangaSource> = configs.sortedByDescending { it.priority }.mapNotNull { instantiate(it) }
    fun byId(id: String): MangaSource? = builtIn().firstOrNull { it.id == id }
}
