package com.fanqie.media.manga
data class MangaRef(val sourceId: String, val path: String)
data class MangaSummary(
    val sourceId: String, val path: String, val title: String, val cover: String?, val author: String? = null, val intro: String? = null,
    val status: String? = null, val genres: List<String> = emptyList(), val updatedAt: String? = null, val popular: Long? = null,
    val sourceName: String? = null, val chapterCount: Int = 0) {
    val stableKey: String get() = "${normalizeTitle(title)}|$sourceId|$path"
    companion object { fun normalizeTitle(title: String): String = title.trim().lowercase().replace(Regex("\\s+"), "") }
}
data class MangaChapter(val path: String, val index: Int, val title: String, val dateText: String? = null, val pageCount: Int = 0)
data class MangaPage(val index: Int, val url: String)
data class MangaDetail(val summary: MangaSummary, val chapters: List<MangaChapter>, val suggestedMode: MangaReadingMode? = null)
data class MangaFeed(
    val id: String, val title: String, val ordering: String = "", val tag: String? = null, val kind: String = KIND_COMICS,
    val rankDate: String = "week", val rankAudience: String = "male", val limit: Int = 20) {
    companion object {
        const val KIND_COMICS = "comics"
        const val KIND_RANKS = "ranks"
        const val KIND_NEWEST = "newest"
    }
}
data class MangaTag(val path: String, val name: String, val count: Int = 0)
enum class MangaReadingMode(val wire: String, val label: String) {
    WEBTOON("webtoon", "长条"),
    PAGED_RTL("paged_rtl", "右翻"),
    PAGED_LTR("paged_ltr", "左翻"),
    ;
    val isPaged: Boolean get() = this != WEBTOON
    val reversed: Boolean get() = this == PAGED_RTL
    companion object {
        fun fromWire(value: String?): MangaReadingMode = entries.firstOrNull { it.wire == value } ?: WEBTOON
        fun guessFromSize(width: Int, height: Int): MangaReadingMode? {
            if (width <= 0 || height <= 0) return null
            return if (height.toDouble() > width.toDouble() * MIN_WEBTOON_RATIO) WEBTOON else PAGED_RTL
        }
        private const val MIN_WEBTOON_RATIO = 1.8
    }
}
data class MangaRowUi(val id: String, val title: String, val items: List<MangaSummary>, val failed: Boolean = false)
data class MangaResumeUi(val ref: MangaRef, val title: String, val cover: String?, val chapterTitle: String, val pageIndex: Int, val readAt: Long)
data class MangaHomeUi(val loading: Boolean = false, val failed: Boolean = false, val rows: List<MangaRowUi> = emptyList(), val resume: MangaResumeUi? = null)
data class MangaBrowseUi(
    val loading: Boolean = false, val failed: Boolean = false, val tags: List<MangaTag> = emptyList(), val tag: String? = null,
    val ordering: String = DEFAULT_ORDERING, val items: List<MangaSummary> = emptyList(), val page: Int = 0, val hasMore: Boolean = false,
    val query: String = "") {
    companion object {
        const val DEFAULT_ORDERING = "-datetime_updated"
        val ORDERINGS: List<Pair<String, String>> = listOf("-datetime_updated" to "最近更新", "-popular" to "最热", "datetime_updated" to "最久未更新", "popular" to "小众")
    }
}
data class MangaSearchUi(val query: String = "", val loading: Boolean = false, val failed: Boolean = false, val done: Boolean = false, val items: List<MangaSummary> = emptyList())
data class MangaDetailUi(
    val active: Boolean = false, val loading: Boolean = false, val failed: Boolean = false, val manga: MangaSummary? = null,
    val chapters: List<MangaChapter> = emptyList(), val inShelf: Boolean = false, val introExpanded: Boolean = false,
    val resumeChapterIndex: Int? = null, val resumePageIndex: Int = 0, val suggestedMode: MangaReadingMode? = null)
data class MangaReaderUi(
    val active: Boolean = false, val loading: Boolean = false, val failed: Boolean = false, val ref: MangaRef? = null, val title: String = "",
    val cover: String? = null, val chapters: List<MangaChapter> = emptyList(), val chapterIndex: Int = 0, val pages: List<MangaPage> = emptyList(),
    val pageIndex: Int = 0, val mode: MangaReadingMode = MangaReadingMode.WEBTOON, val chromeVisible: Boolean = false, val inShelf: Boolean = false,
    val showPageNumber: Boolean = true, val keepScreenOn: Boolean = true, val darkPage: Boolean = false) {
    val chapterTitle: String get() = chapters.getOrNull(chapterIndex)?.title.orEmpty()
    val hasNextChapter: Boolean get() = chapterIndex < chapters.lastIndex
    val hasPreviousChapter: Boolean get() = chapterIndex > 0
}
data class MangaShelfItem(val ref: MangaRef, val title: String, val cover: String?, val lastChapterTitle: String?, val pageIndex: Int, val addedAt: Long, val readAt: Long)
data class MangaShelfUi(val shelf: List<MangaShelfItem> = emptyList(), val history: List<MangaShelfItem> = emptyList())
data class MangaUiState(
    val home: MangaHomeUi = MangaHomeUi(), val browse: MangaBrowseUi = MangaBrowseUi(), val search: MangaSearchUi = MangaSearchUi(),
    val detail: MangaDetailUi = MangaDetailUi(), val reader: MangaReaderUi = MangaReaderUi(), val shelf: MangaShelfUi = MangaShelfUi())
