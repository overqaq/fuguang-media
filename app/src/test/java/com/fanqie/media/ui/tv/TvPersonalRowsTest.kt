package com.fanqie.media.ui.tv

import com.fanqie.media.data.FavoriteEntity
import com.fanqie.media.data.HistoryEntity
import com.fanqie.media.vod.LiveFavorite
import com.fanqie.media.vod.VodProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * persb-1（四格 `f6164c06…` §怎么算做完.2）：两行个人化内容的 JVM 单测。
 *
 * 覆盖四件：① normalize 口径断言（全半角/大小写/首尾空格，PLANNER_RULINGS Q1）；
 * ② 进度写入→「继续看」出现→看完→消失链路（Q3 写入路径 + 读路径过滤）；
 * ③ 直播收藏增删→「在追直播」行随之增减（Q1 favorite 复用）；
 * ④ Lazy key 同名反例（§24③，个人化行与订阅行同名同 stableKey 的撞 key 场景）。
 */
class TvPersonalRowsTest {

    // ---- ① normalize 口径（Q1：trim + 全半角统一 + 大小写统一）----

    @Test
    fun liveFavoriteKeyNormalizesCaseWidthAndSpaces() {
        // 大小写统一
        assertEquals(
            LiveFavorite.stableKey("CCTV1"),
            LiveFavorite.stableKey("cctv1"),
        )
        // 首尾空格 trim
        assertEquals(
            LiveFavorite.stableKey("  CCTV1  "),
            LiveFavorite.stableKey("CCTV1"),
        )
        // 全半角统一（NFKC：全角 ＣＣＴＶ１ → 半角）
        assertEquals(
            LiveFavorite.stableKey("ＣＣＴＶ１"),
            LiveFavorite.stableKey("CCTV1"),
        )
        // 分隔符口径同源（ChannelNormalizer：CCTV-1 与 CCTV1 并一条，裁定 Q1「同名撞车=并一条」）
        assertEquals(
            LiveFavorite.stableKey("CCTV-1"),
            LiveFavorite.stableKey("CCTV1"),
        )
        // 不同台不并
        assertNotEquals(
            LiveFavorite.stableKey("CCTV1"),
            LiveFavorite.stableKey("CCTV2"),
        )
    }

    @Test
    fun liveFavoriteReusesFavoriteTableWithLiveCategory() {
        // Q1 硬约束：复用 favorite 表 category_id="live"，不新建 live_favorite。
        val fav = LiveFavorite.entity("CCTV-1 综合", cover = null, updatedAt = 100L)
        assertEquals("live", fav.categoryId)
        assertEquals(LiveFavorite.stableKey("CCTV-1 综合"), fav.stableKey)
        // title 存 trim 后显示名（用户所见），键面才是 normalize 口径。
        assertEquals("CCTV-1 综合", fav.title)
        assertTrue(LiveFavorite.isLive(fav))
        assertFalse(LiveFavorite.isLive(fav.copy(categoryId = "movie")))
    }

    // ---- ② 进度链路：写入→「继续看」出现→看完→消失 ----

    private fun historyRow(
        key: String,
        title: String = "某剧",
        positionMs: Long = 600_000L,
        finished: Boolean = false,
        updatedAt: Long = 1L,
    ) = HistoryEntity(
        categoryId = "tv",
        stableKey = key,
        title = title,
        cover = null,
        lastEpisode = 3,
        positionMs = positionMs,
        isFinished = finished,
        updatedAt = updatedAt,
    )

    @Test
    fun progressMakesResumeRowAppearThenFinishRemovesIt() {
        // 播一段（有进度、未看完）→ 「继续看」出现。
        val watching = listOf(historyRow("s1", positionMs = 600_000L, finished = false))
        val resume = TvPersonalRowLogic.resumeRow(watching)
        assertEquals(1, resume.size)
        assertEquals("s1", resume.first().item.stableKey)
        assertEquals(600_000L, resume.first().positionMs)
        assertEquals(3, resume.first().episode)

        // 看完（is_finished 写入路径置 true）→ 「继续看」消失。
        val finished = listOf(historyRow("s1", positionMs = 2_400_000L, finished = true))
        assertTrue(TvPersonalRowLogic.resumeRow(finished).isEmpty())

        // 零进度（没看过）也不出现。
        assertTrue(TvPersonalRowLogic.resumeRow(listOf(historyRow("s2", positionMs = 0L))).isEmpty())
    }

    @Test
    fun finishedWritePathUsesToleranceAndUnknownDurationStaysUnfinished() {
        // Q3 补写入路径的判定口径：进度到达片尾容差带内 = 看完。
        assertTrue(VodProgress.isFinishedAt(positionMs = 2_398_000L, durationMs = 2_400_000L))
        assertTrue(VodProgress.isFinishedAt(positionMs = 2_400_000L, durationMs = 2_400_000L))
        assertFalse(VodProgress.isFinishedAt(positionMs = 1_200_000L, durationMs = 2_400_000L))
        // 时长未知不猜：宁可在「继续看」多留一条，不误删续播入口。
        assertFalse(VodProgress.isFinishedAt(positionMs = 600_000L, durationMs = 0L))
        assertFalse(VodProgress.isFinishedAt(positionMs = 0L, durationMs = 2_400_000L))
    }

    @Test
    fun resumeRowSortsNewestFirstAndCapsAtLimit() {
        val rows = listOf(
            historyRow("old", updatedAt = 1L),
            historyRow("new", updatedAt = 9L),
            historyRow("mid", updatedAt = 5L),
        )
        val resume = TvPersonalRowLogic.resumeRow(rows)
        assertEquals(listOf("new", "mid", "old"), resume.map { it.item.stableKey })
        assertEquals(2, TvPersonalRowLogic.resumeRow(rows, limit = 2).size)
    }

    // ---- ③ 直播收藏增删 → 「在追直播」行随之增减 ----

    private fun liveFav(displayName: String, order: Int = 0) =
        LiveFavorite.entity(displayName, sortOrder = order, updatedAt = 100L + order)

    @Test
    fun liveFollowRowGrowsAndShrinksWithFavorites() {
        // 收藏两个台 → 行出现两张卡。
        val two = listOf(liveFav("CCTV-1", 1), liveFav("湖南卫视", 2))
        val row = TvPersonalRowLogic.liveFollowRow(two)
        assertEquals(2, row.size)
        assertEquals(listOf("CCTV-1", "湖南卫视"), row.map { it.title })
        // 卡片 stableKey = normalize(显示名)（Q1 口径贯穿到卡片身份）。
        assertEquals(LiveFavorite.stableKey("CCTV-1"), row.first().stableKey)

        // 取消收藏一个 → 行同步少一张卡。
        val one = listOf(liveFav("CCTV-1", 1))
        assertEquals(1, TvPersonalRowLogic.liveFollowRow(one).size)

        // 全删 → 空行（personalRows 里整行消失）。
        assertTrue(TvPersonalRowLogic.liveFollowRow(emptyList()).isEmpty())
        assertTrue(TvPersonalRowLogic.personalRows(emptyList(), emptyList()).isEmpty())

        // vod 收藏不混进直播行（category 分区隔离）。
        val vodFav = FavoriteEntity("movie", "m1", "电影", null, 1, 1L)
        assertTrue(TvPersonalRowLogic.liveFollowRow(listOf(vodFav)).isEmpty())
    }

    // ---- ④ 两行分行 + OK 语义分流（Q4：混一行 = FAIL）----

    @Test
    fun twoPersonalRowsAreSeparateRowsWithDifferentOkSemantics() {
        val resume = TvPersonalRowLogic.resumeRow(listOf(historyRow("s1")))
        val live = TvPersonalRowLogic.liveFollowRow(listOf(liveFav("CCTV-1")))
        val rows = TvPersonalRowLogic.personalRows(resume, live)

        // 分行：两个独立行、两个行 id、两个标题，绝不合并成一行。
        assertEquals(2, rows.size)
        assertEquals(
            listOf(TvPersonalRowIds.RESUME, TvPersonalRowIds.LIVE_FOLLOW),
            rows.map { it.id },
        )
        assertEquals(listOf("继续看", "在追的直播"), rows.map { it.title })

        // OK 语义不同：继续看 = 进详情续播；在追直播 = 直接切台。
        assertEquals(
            TvPersonalRowLogic.EnterAction.EnterDetail,
            TvPersonalRowLogic.enterAction(TvPersonalRowIds.RESUME),
        )
        assertEquals(
            TvPersonalRowLogic.EnterAction.SwitchLiveChannel,
            TvPersonalRowLogic.enterAction(TvPersonalRowIds.LIVE_FOLLOW),
        )
        // 订阅行保持进详情。
        assertEquals(
            TvPersonalRowLogic.EnterAction.EnterDetail,
            TvPersonalRowLogic.enterAction("latest-movie"),
        )
    }

    // ---- Lazy key 同名反例（§24③）----

    @Test
    fun cardKeysStayUniqueWhenPersonalRowSharesStableKeyWithCatalogRow() {
        // 反例场景：「继续看」里的条目本来就来自订阅目录（同 stableKey 同显示名），
        // 裸 stableKey 当 Lazy key 会撞 key 崩溃（p0fix_「地方」同族事故）。
        val sharedKey = "abc123"
        val resumeKey = TvPersonalRowLogic.cardKey(TvPersonalRowIds.RESUME, sharedKey)
        val catalogKey = TvPersonalRowLogic.cardKey("latest-movie", sharedKey)
        assertNotEquals("同名同 stableKey 跨行必须不同键", resumeKey, catalogKey)

        // 行内不同条目仍不同键；同输入幂等（Lazy 重组稳定）。
        assertNotEquals(resumeKey, TvPersonalRowLogic.cardKey(TvPersonalRowIds.RESUME, "other"))
        assertEquals(resumeKey, TvPersonalRowLogic.cardKey(TvPersonalRowIds.RESUME, sharedKey))

        // 源级可证伪判据：海报卡 itemsIndexed 的 key 必须走 cardKey，不得回退裸 stableKey。
        val source = java.io.File(
            System.getProperty("user.dir"),
            "../app/src/main/java/com/fanqie/media/ui/tv/TvHomeSkeleton.kt",
        ).canonicalFile.readText()
        assertTrue(
            "海报卡 Lazy key 必须含行 id 前缀（cardKey），否则个人化行与订阅行同名撞 key",
            source.contains("key = { _, item -> TvPersonalRowLogic.cardKey(row.id, item.stableKey) }"),
        )
        assertFalse(
            "禁止回退裸 stableKey 作卡 key",
            source.contains("key = { _, item -> item.stableKey }"),
        )
    }

    // ---- 空行丢弃 + 首页装配口径 ----

    @Test
    fun emptyPersonalRowsAreDroppedAndOnlyLoadedOnesPrepend() {
        val resume = TvPersonalRowLogic.resumeRow(listOf(historyRow("s1")))
        // 只有继续看有数据 → 只出「继续看」一行。
        val onlyResume = TvPersonalRowLogic.personalRows(resume, emptyList())
        assertEquals(listOf(TvPersonalRowIds.RESUME), onlyResume.map { it.id })
        // 只有直播收藏 → 只出「在追的直播」一行。
        val live = TvPersonalRowLogic.liveFollowRow(listOf(liveFav("CCTV-1")))
        val onlyLive = TvPersonalRowLogic.personalRows(emptyList(), live)
        assertEquals(listOf(TvPersonalRowIds.LIVE_FOLLOW), onlyLive.map { it.id })
    }

    // ---- 源级接线钉桩：两行只在首页装配、OK 分流在键表内 ----

    @Test
    fun homeWiresPersonalSourceAndLiveSwitch() {
        val skeleton = java.io.File(
            System.getProperty("user.dir"),
            "../app/src/main/java/com/fanqie/media/ui/tv/TvHomeSkeleton.kt",
        ).canonicalFile.readText()
        // 两行在订阅行之前、同一份 rows（分行装配，不新建第二个列表组件）。
        assertTrue(
            skeleton.contains("val rows = TvPersonalRowLogic.personalRows(personal.resume, personal.liveFollow) + followRows + catalog.rows"),
        )
        // OK 分流：在追直播 → onSwitchLiveChannel（直接切台），其余进详情。
        assertTrue(skeleton.contains("onSwitchLiveChannel ?: onEnterItem"))
        assertTrue(skeleton.contains("EnterAction.SwitchLiveChannel"))

        val host = java.io.File(
            System.getProperty("user.dir"),
            "../app/src/main/java/com/fanqie/media/ui/tv/TvMainActivity.kt",
        ).canonicalFile.readText()
        // 宿主：首页注入 personalSource + 切台回调（切直播页）；点播 Browse 页不放个人化行。
        assertTrue(host.contains("personalSource = personalSource"))
        assertTrue(host.contains("onSwitchLiveChannel = { item ->"))
        val homeBlock = host.substringAfter("TvStartScreen.Home -> TvHomeSkeleton(").substringBefore("TvStartScreen.Browse")
        assertTrue(homeBlock.contains("personalSource = personalSource"))
        val browseBlock = host.substringAfter("TvStartScreen.Browse -> androidx.compose.runtime.key(browsePage)").substringBefore("TvStartScreen.Live")
        assertFalse("点播页（Browse 形态）不放个人化行", browseBlock.contains("personalSource = personalSource"))
    }
}
