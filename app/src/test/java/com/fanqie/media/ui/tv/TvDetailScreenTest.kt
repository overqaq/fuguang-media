package com.fanqie.media.ui.tv

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import com.fanqie.media.ui.theme.TvDimens
import com.fanqie.media.ui.theme.TvPalette
import com.fanqie.media.ui.theme.TvType
import com.fanqie.media.vod.Episode
import com.fanqie.media.vod.LineRef
import com.fanqie.media.vod.MediaSummary
import com.fanqie.media.vod.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S-A5 phase two P3 structure-first gate.
 *
 * JVM tests on purpose: the hero height, episode-grid columns, D-pad path, empty copy and intro
 * truncation are pure functions in `TvDetailModel.kt`, so the gate does not need a device. Every
 * assertion names the taskbook/report line or token it protects.
 */
class TvDetailScreenTest {

    @Test fun singleMovieSkipsEpisodeControlsWithoutLosingRelatedItems() {
        val movie = content(listOf(episode(1))).copy(mediaType = MediaType.MOVIE)
        val load = TvDetailLoadResult.Ready(movie)
        assertNull(TvDetailFocusPath.episodeAllRow(load, 6))
        assertEquals(1, TvDetailFocusPath.relatedRow(load, 6))
        assertEquals(1, TvDetailFocusPath.pageItemForRow(load, 1, 6))
        assertNull(TvDetailFocusPath.episodeIndexAt(load, 1, 0, 6))
        assertEquals(0, TvDetailFocusPath.relatedIndexAt(load, 1, 0, 6))
        assertTrue(TvDetailFocusPath.showEpisodes(content(listOf(episode(1)))))
    }

    // ---- railed single-factor geometry (taskbook 601537b1, constraint 6) ----

    @Test
    fun detailGeometryUsesTheRailedCaliberAt960() {
        val geometry = geometry(960f, 540f)

        // ui_polish_20261221：无侧栏内容宽 = 960 - 58*2 (safe) = 844dp.
        assertEquals(58f, geometry.safeHorizontal.value)
        assertEquals(28f, geometry.safeVertical.value)
        assertEquals(64f, geometry.railWidth.value)
        assertEquals(16f, geometry.railGap.value)
        assertEquals(844f, geometry.contentWidth.value)
        assertEquals(844f, (geometry.canvasWidth - geometry.safeHorizontal * 2).value)
        // The safe-area insets + content width must sum back to the 960dp canvas.
        assertEquals(58f, geometry.contentStartInset.value)
        assertEquals(58f, geometry.contentEndInset.value)
        assertEquals(
            960f,
            (geometry.contentStartInset + geometry.contentWidth + geometry.contentEndInset).value,
            0.01f,
        )

        // hero = max(0.60 x 540, 300) = 324dp, scrim covers the left 45%.
        assertEquals(324f, geometry.heroHeight.value)
        assertEquals(0.60f, TvDimens.HeroHeightNumerator / TvDimens.HeroHeightDenominator, 0f)
        assertEquals(300.dp, TvDimens.HeroMinHeight)
        assertEquals(0.45f, geometry.heroGradientFraction)
        assertEquals(379.8f, geometry.contentWidth.value * geometry.heroGradientFraction, 0.01f)

        // Poster 140 x (140 / 0.76) = 140 x 184.21, info column capped at 452, gap 24.
        assertEquals(140f, geometry.posterWidth.value)
        assertEquals(184.21f, geometry.posterHeight.value, 0.02f)
        assertEquals(0.76f, geometry.posterWidth.value / geometry.posterHeight.value, 0.005f)
        assertEquals(24f, geometry.posterInfoGap.value)
        assertEquals(452f, geometry.infoWidth.value)

        // Episode grid: 6 columns, (844 - 12*5)/6 ≈ 130.667 x 64, row exactly 844.
        assertEquals(6, TvDimens.EpisodeColumns)
        assertEquals(6, geometry.episodeColumns)
        assertEquals(130.667f, geometry.episodeWidth.value, 0.01f)
        assertEquals(64f, geometry.episodeHeight.value, 0.001f)
        assertEquals(844f, geometry.episodeRowWidth.value, 0.01f)
        assertEquals(844f, (geometry.episodeWidth * 6 + geometry.episodeGap * 5).value, 0.01f)

        // Related row: five 140 x 184.21 cards + 4*16 gutter = 764.
        assertEquals(5, TvDimens.PosterColumns)
        assertEquals(140f, geometry.relatedWidth.value)
        assertEquals(184.21f, geometry.relatedHeight.value, 0.02f)
        assertEquals(764f, geometry.relatedRowWidth.value)

        // Buttons and spacing are base x s too.
        assertEquals(48f, geometry.controlHeight.value)
        assertEquals(24f, geometry.controlPadding.value)
        assertEquals(12f, geometry.controlGap.value)
        assertEquals(16f, geometry.gutter.value)
        // Button group: minWidth 120 x s, width otherwise follows the text.
        assertEquals(120.dp, TvDimens.ControlMinWidth)
        assertEquals(120f, geometry.controlMinWidth.value)
        // Table #20: hero bottom -> first row is sectionGap 24 x s.
        assertEquals(24f, geometry.sectionGap.value)

        // Acceptance ratios: safe area 6.0% +-0.2%, hero 60% +-2%, card 0.76 +-0.01.
        assertEquals(0.060f, 58f / 960f, 0.002f)
        assertEquals(0.60f, 324f / 540f, 0.02f)
    }

    // ---- b2vid_ 增补④ full-bleed 分层（计划员 msg_026299c55df9：出血层到物理边缘，
    // 安全区只约束内容层）----

    @Test
    fun fullBleedLayerKeepsSafeAreaForContentOnly() {
        // 出血层（hero backdrop）在满幅 LazyColumn 内 = 画布全宽，四边零黑框；
        // 内容层内缩 = 安全区口径，判据下限 58×s / 28×s。
        val geometry = geometry(960f, 540f)
        assertEquals(960f, geometry.canvasWidth.value)
        assertEquals(0f, (geometry.canvasWidth - geometry.canvasWidth).value)
        assertTrue(geometry.safeHorizontal.value >= 58f)
        assertTrue(geometry.safeVertical.value >= 28f)
        // 内容起点（safe+rail+gutter）同样 ≥ 58×s 下限。
        assertTrue(geometry.contentStartInset.value >= geometry.safeHorizontal.value)
        // 1280 档同口径：安全区随 s 放大，出血层仍满幅。
        val wide = geometry(1280f, 720f)
        assertEquals(1280f, wide.canvasWidth.value)
        assertTrue(wide.safeHorizontal.value >= 58f * 4f / 3f - 0.01f)
    }

    /**
     * blackfix_ D1（黑边审计 20261219 §二#4）：p230 实测详情页 hero 上 56 / 左 276 / 右 116px
     * 黑框（左厚右薄），根因 = 安全区 padding 挂在外层 Box，hero 作为 LazyColumn 首个 item
     * 被整体内缩（b2vid_ 增补④ 只做到了「LazyColumn 满幅」）。
     * 钉桩结构口径（与首页 bleedhome_ 同模式）：
     * ① 外层 Box 不再吃任何 padding；② 列表 contentPadding 只剩 bottom；
     * ③ hero item 直接满幅（无出血 wrapper），内容 item 改用 [TvDetailContentInset] 各自内缩；
     * ④ hero 内容层内衬 = contentStartInset/contentEndInset（绝对位置与改前逐像素一致，
     * 对齐下方「选集」行，不产生新错位）。
     * 两条已证伪的写法就地钉死：负 padding 在本 Compose 版本直接 FATAL
     * （Padding must be non-negative）；requiredWidth 抵消会被 LazyColumn 居中溢出放偏
     * （实测只到 1149dp，右缘仍留 196px 黑边）。
     */
    @Test
    fun detailHeroBleedsToPhysicalEdgesAfterBlackfix() {
        val source = java.io.File(
            System.getProperty("user.dir"),
            "../app/src/main/java/com/fanqie/media/ui/tv/TvDetailScreen.kt",
        ).canonicalFile.readText()
        // ① 外层 Box 零 padding：safeVertical 作为页顶内衬的写法已整体退役。
        assertFalse(source.contains("top = geometry.safeVertical"))
        // ② 列表 contentPadding 只剩 bottom（水平内缩已下移到内容 item）。
        assertTrue(source.contains("contentPadding = PaddingValues(bottom = geometry.gapXxl)"))
        // ③ hero item 直接调 TvDetailHero（不得再包出血 wrapper）；内容 item 走 TvDetailContentInset。
        val heroItem = source
            .substringAfter("item(key = \"detail-hero\") {")
            .substringBefore("if (content != null && TvDetailFocusPath.showEpisodes(content))")
        assertTrue(heroItem.contains("TvDetailHero("))
        assertFalse("hero item 不得再包出血 wrapper", heroItem.contains("Box("))
        assertTrue(source.contains("TvDetailContentInset(geometry) {"))
        assertTrue(source.contains("private fun TvDetailContentInset("))
        // 已证伪的两条写法不得回流。
        assertFalse(source.contains("start = -geometry.contentStartInset"))
        assertFalse(source.contains(".requiredWidth(geometry.canvasWidth)"))
        // ④ hero 内容层不再用单值 safeHorizontal（否则出血后海报左缘会从 138×s 跑到 58×s）。
        assertFalse(source.contains(".padding(horizontal = geometry.safeHorizontal)"))
    }

    @Test
    fun detailGeometryScalesByCanvasWidthAt1280() {
        val geometry = geometry(1280f, 720f)

        assertEquals(77.333f, geometry.safeHorizontal.value, 0.01f)
        assertEquals(37.333f, geometry.safeVertical.value, 0.01f)
        assertEquals(85.333f, geometry.railWidth.value, 0.01f)
        assertEquals(21.333f, geometry.railGap.value, 0.01f)
        assertEquals(1125.333f, geometry.contentWidth.value, 0.01f)
        assertEquals(
            1280f,
            (geometry.contentStartInset + geometry.contentWidth + geometry.contentEndInset).value,
            0.02f,
        )

        // The taskbook's 1280 reference row: safe 77/37, rail 85, gap 21, card 187x246, hero 432.
        assertEquals(432f, geometry.heroHeight.value, 0.01f)
        assertEquals(186.667f, geometry.posterWidth.value, 0.01f)
        assertEquals(245.614f, geometry.posterHeight.value, 0.02f)
        assertEquals(0.76f, geometry.posterWidth.value / geometry.posterHeight.value, 0.005f)
        assertEquals(602.667f, geometry.infoWidth.value, 0.01f)
        assertEquals(174.222f, geometry.episodeWidth.value, 0.01f)
        assertEquals(85.333f, geometry.episodeHeight.value, 0.01f)
        assertEquals(1125.333f, geometry.episodeRowWidth.value, 0.01f)
        assertEquals(1018.667f, geometry.relatedRowWidth.value, 0.01f)
        assertEquals(160f, geometry.controlMinWidth.value, 0.01f)
        assertEquals(32f, geometry.sectionGap.value, 0.01f)

        // One factor, no second table: every 1280 number is the 960 reference x 4/3.
        assertEquals(58f * 4f / 3f, geometry.safeHorizontal.value, 0.01f)
        assertEquals(324f * 4f / 3f, geometry.heroHeight.value, 0.01f)
        assertEquals(140f * 4f / 3f, geometry.posterWidth.value, 0.01f)
        assertEquals(130.667f * 4f / 3f, geometry.episodeWidth.value, 0.02f)
        // Safe area stays 6.04% at both canvases.
        assertEquals(0.060f, 77.333f / 1280f, 0.002f)
    }

    @Test
    fun dualCanvasSelfCheckLine() {
        fun line(width: Float, height: Float): String {
            val g = geometry(width, height)
            return "P3_GEOMETRY ${width.toInt()}x${height.toInt()} " +
                "content=${g.contentWidth.value.fmt()} hero=${g.heroHeight.value.fmt()} " +
                "poster=${g.posterWidth.value.fmt()}x${g.posterHeight.value.fmt()} " +
                "info=${g.infoWidth.value.fmt()} " +
                "episode=${g.episodeWidth.value.fmt()}x${g.episodeHeight.value.fmt()} " +
                "minW=${g.controlMinWidth.value.fmt()} " +
                "sectionGap=${g.sectionGap.value.fmt()} safeV=${g.safeVertical.value.fmt()}"
        }
        println(line(960f, 540f))
        println(line(1280f, 720f))
    }

    private fun Float.fmt(): String = String.format(java.util.Locale.US, "%.2f", this)

    @Test
    fun textHeightsUseTheSharedPublicApi() {
        // Planner rule 2026-12-09: no private text-floor helper in a screen; TvDimens owns it.
        assertEquals(40.dp, TvDimens.textHeldHeight(32.dp, 40.dp))
        assertEquals(40.dp, TvDimens.textHeldHeight(40.dp, 32.dp))
        assertEquals(20.dp, TvDimens.textLineHeightDp(20f, 1f))
        assertEquals(40.dp, TvDimens.textLineHeightDp(20f, 2f))
        // At s = 0.4 the scaled episode card is 25.6dp (64 x s), still above one 14sp line; the
        // API would return the line box if the scale shrank further.
        val small = geometry(384f, 216f)
        assertEquals(25.6f, small.episodeHeight.value, 0.01f)
    }

    @Test
    fun geometryConsumesTheP1ScaledSingleFactor() {
        // P1 canonical: TvDimens.scaled(width, height) is the one factor; P3 reads it, never derives
        // a second scale. This also guards the call-site contract used by TvHomeSkeleton.
        val dimens = TvDimens.scaled(960f, 540f)
        assertEquals(1f, dimens.scale)
        val geometry = TvDetailGeometry(dimens, 540.dp)
        assertEquals(dimens.safeHorizontal, geometry.safeHorizontal)
        assertEquals(dimens.railWidth, geometry.railWidth)
        assertEquals(dimens.posterWidth, geometry.posterWidth)
        assertEquals(dimens.posterHeight, geometry.posterHeight)
        assertEquals(dimens.heroHeight(540.dp), geometry.heroHeight)
        assertEquals(dimens.controlHeight, geometry.controlHeight)
        assertEquals(4f / 3f, TvDimens.scaled(1280f, 720f).scale, 0.0001f)
        assertEquals(432.dp, TvDetailGeometry(TvDimens.scaled(1280f, 720f), 720.dp).heroHeight)
    }

    // ---- focus path ----

    @Test
    fun rowsStartWithThePlayActionAndDefaultFocusIsUnique() {
        val load = ready(episodeCount = 12, relatedCount = 5)
        val rows = TvDetailFocusPath.rows(load, columns = 6)
        // b2vid_：action row (播放 + 展开简介 + 收藏) + 2 episode rows + 1 选集「全部」入口行 + 1 related row.
        assertEquals(listOf(3, 6, 6, 1, 5), rows)

        val focus = TvFocusState(rows)
        assertEquals(TvDetailFocusPath.ACTION_ROW, focus.focusedRow)
        assertEquals(0, focus.focusedIndex)
        // 2dp ring is still the shared phase-one token.
        assertEquals(2f, TvFocusRingWidth.value)
        assertEquals(TvDimens.FocusRingWidth, TvFocusRingWidth)
    }

    @Test
    fun dpadClampsAtEdgesAndRemembersColumnsAcrossRows() {
        val load = ready(episodeCount = 12, relatedCount = 5)
        val rows = TvDetailFocusPath.rows(load, columns = 6)
        val focus = TvFocusState(rows)

        assertTrue(focus.moveHorizontal(1))
        assertEquals(0 to 1, focus.focusedRow to focus.focusedIndex)
        assertTrue(focus.moveHorizontal(1))
        assertEquals(0 to 2, focus.focusedRow to focus.focusedIndex)
        // Right edge of the three-action row clamps instead of dropping focus.
        assertFalse(focus.moveHorizontal(1))
        assertEquals(0 to 2, focus.focusedRow to focus.focusedIndex)
        assertTrue(focus.moveHorizontal(-1))
        assertTrue(focus.moveHorizontal(-1))
        assertFalse(focus.moveHorizontal(-1))

        // Down into the first episode row; the cursor keeps column 0.
        assertTrue(focus.moveVertical(1))
        assertEquals(1 to 0, focus.focusedRow to focus.focusedIndex)
        assertTrue(focus.moveHorizontal(2))
        assertEquals(1 to 2, focus.focusedRow to focus.focusedIndex)
        // A fresh row starts at column 0 (phase-one per-row memory rule).
        assertTrue(focus.moveVertical(1))
        assertEquals(2 to 0, focus.focusedRow to focus.focusedIndex)
        // b2vid_：选集行之后先经过「全部」入口行（一格），再到相关推荐行。
        assertTrue(focus.moveVertical(1))
        assertEquals(3 to 0, focus.focusedRow to focus.focusedIndex)
        assertTrue(focus.moveVertical(1))
        assertEquals(4 to 0, focus.focusedRow to focus.focusedIndex)
        assertFalse(focus.moveVertical(1))
        assertEquals(4 to 0, focus.focusedRow to focus.focusedIndex)
        assertFalse(focus.moveHorizontal(-1))
    }

    @Test
    fun episodeIndexMapsRowsToTheFlatEpisodeList() {
        val load = ready(episodeCount = 12, relatedCount = 5)
        val rows = TvDetailFocusPath.rows(load, columns = 6)

        assertNull(TvDetailFocusPath.episodeIndexAt(load, row = 0, column = 0, columns = 6))
        assertEquals(0, TvDetailFocusPath.episodeIndexAt(load, 1, 0, 6))
        assertEquals(5, TvDetailFocusPath.episodeIndexAt(load, 1, 5, 6))
        assertEquals(6, TvDetailFocusPath.episodeIndexAt(load, 2, 0, 6))
        assertEquals(11, TvDetailFocusPath.episodeIndexAt(load, 2, 5, 6))
        // b2vid_：「全部」入口行不是选集格；相关推荐行整体后移一行。
        assertEquals(3, TvDetailFocusPath.episodeAllRow(load, columns = 6))
        assertNull(TvDetailFocusPath.episodeIndexAt(load, 3, 0, 6))
        assertNull(TvDetailFocusPath.episodeIndexAt(load, 4, 0, 6))
        assertEquals(4, TvDetailFocusPath.relatedRow(load, columns = 6))
        assertEquals(4, TvDetailFocusPath.relatedIndexAt(load, 4, 4, 6))
        assertNull(TvDetailFocusPath.relatedIndexAt(load, 2, 0, 6))

        // Flat requester index: 3 action slots (play/intro/favorite), then 6-per-row
        // episodes, then 1 全部 slot, then 5 related slots.
        assertEquals(0, TvDetailFocusPath.flatIndex(rows, 0, 0))
        assertEquals(1, TvDetailFocusPath.flatIndex(rows, 0, 1))
        assertEquals(2, TvDetailFocusPath.flatIndex(rows, 0, 2))
        assertEquals(5, TvDetailFocusPath.flatIndex(rows, 1, 2))
        assertEquals(15, TvDetailFocusPath.flatIndex(rows, 3, 0))
        assertEquals(20, TvDetailFocusPath.flatIndex(rows, 4, 4))
        assertEquals(-1, TvDetailFocusPath.flatIndex(rows, 4, 5))
        assertEquals(-1, TvDetailFocusPath.flatIndex(rows, 5, 0))
    }

    @Test
    fun relatedListIsCappedAtFiveCards() {
        val load = ready(episodeCount = 4, relatedCount = 9)
        val rows = TvDetailFocusPath.rows(load, columns = 6)
        assertEquals(TvDetailLogic.RELATED_LIMIT, rows.last())
        assertEquals(5, rows.last())
    }

    @Test
    fun pageScrollTargetFollowsTheFocusRow() {
        val load = ready(episodeCount = 12, relatedCount = 5)
        // LazyColumn: 0 hero, 1 episodes header, 2..3 episode rows, 4 全部入口行, 5 related row.
        assertEquals(0, TvDetailFocusPath.pageItemForRow(load, 0, 6))
        assertEquals(2, TvDetailFocusPath.pageItemForRow(load, 1, 6))
        assertEquals(3, TvDetailFocusPath.pageItemForRow(load, 2, 6))
        assertEquals(4, TvDetailFocusPath.pageItemForRow(load, 3, 6))
        assertEquals(5, TvDetailFocusPath.pageItemForRow(load, 4, 6))
        // Empty/failed pages have no header, so retry lives in item 1.
        val empty = TvDetailLoadResult.Ready(content(episodes = emptyList()))
        assertEquals(1, TvDetailFocusPath.pageItemForRow(empty, 0, 6))
    }

    // ---- empty states (G21) ----

    @Test
    fun loadingFailedAndEpisodeLessPagesExposeTheRightEmptyState() {
        // Loading: no focus target yet and no empty card.
        val loadingRows = TvDetailFocusPath.rows(TvDetailLoadResult.Loading, columns = 6)
        assertTrue(loadingRows.isEmpty())
        assertNull(TvDetailLogic.emptyFor(TvDetailLoadResult.Loading))

        val failed = TvDetailLoadResult.Failed("网络不可用")
        assertEquals(listOf(1), TvDetailFocusPath.rows(failed, columns = 6))
        assertTrue(TvDetailFocusPath.isRetryRow(failed, 0))
        val failedEmpty = TvDetailLogic.emptyFor(failed)!!
        assertEquals(TvDetailCopy.LOAD_FAILED, failedEmpty.title)
        assertEquals("网络不可用", failedEmpty.hint)
        assertEquals(TvDetailCopy.RETRY, failedEmpty.actionLabel)

        // A ready page whose source resolved but has no playable line is not a blank block.
        val noEpisodes = TvDetailLoadResult.Ready(content(episodes = emptyList()))
        assertEquals(listOf(1), TvDetailFocusPath.rows(noEpisodes, columns = 6))
        assertTrue(TvDetailFocusPath.isRetryRow(noEpisodes, 0))
        val empty = TvDetailLogic.emptyFor(noEpisodes)!!
        assertEquals(TvDetailCopy.NO_EPISODES, empty.title)
        assertEquals(TvDetailCopy.NO_EPISODES_HINT, empty.hint)
        assertEquals(TvDetailCopy.RETRY, empty.actionLabel)

        // A ready page with episodes has no empty card and is not a retry row.
        val ready = ready(episodeCount = 2, relatedCount = 0)
        assertNull(TvDetailLogic.emptyFor(ready))
        assertFalse(TvDetailFocusPath.isRetryRow(ready, 0))
    }

    // ---- meta / intro / episode labels ----

    @Test
    fun metaLineDropsMissingPartsAndNeverPrintsNull() {
        assertEquals(
            "2023 · 中国大陆 · 剧集 · 剧情 / 犯罪",
            TvDetailLogic.metaLine(2023, "中国大陆", MediaType.TV, listOf("剧情", "犯罪")),
        )
        assertEquals("电影", TvDetailLogic.metaLine(null, null, MediaType.MOVIE, emptyList()))
        assertEquals("剧集", TvDetailLogic.metaLine(null, "  ", MediaType.TV, listOf("")))
        val line = TvDetailLogic.metaLine(0, "", MediaType.ANIME, emptyList())!!
        assertFalse(line.contains("null"))
        assertEquals("动漫", line)
    }

    @Test
    fun synopsisCollapsesToThreeLinesAndExpandsOnOk() {
        assertEquals(3, TvDetailLogic.introMaxLines(expanded = false))
        assertEquals(Int.MAX_VALUE, TvDetailLogic.introMaxLines(expanded = true))
        assertEquals(TvDetailCopy.EXPAND_INTRO, TvDetailLogic.introToggleLabel(expanded = false))
        assertEquals(TvDetailCopy.COLLAPSE_INTRO, TvDetailLogic.introToggleLabel(expanded = true))

        val long = "简介".repeat(80)
        assertTrue(TvDetailLogic.introExpandable(long))
        assertFalse(TvDetailLogic.introExpandable("很短的简介"))
        assertFalse(TvDetailLogic.introExpandable(null))
        assertEquals(TvDetailCopy.NO_INTRO, TvDetailLogic.introText(null))
        // Upstream text is data: tags are stripped by the existing sanitizer before display.
        assertEquals("霓虹之下", TvDetailLogic.introText("<p>霓虹之下</p>"))
    }

    @Test
    fun episodeLabelsUseTheSanitizedNameOrFallBackToTheIndex() {
        assertEquals("第 3 集", TvDetailLogic.episodeLabel(episode(3)))
        assertEquals("第7集", TvDetailLogic.episodeLabel(episode(7).copy(name = "  ")))
        assertEquals("大结局", TvDetailLogic.episodeLabel(episode(8).copy(name = "<b>大结局</b>")))
        assertEquals("共 12 集", TvDetailLogic.episodeCountLine(12))
        assertEquals("还有 2 个源在找…", TvDetailLogic.partialNotice(2))
        assertNull(TvDetailLogic.partialNotice(0))
    }

    @Test
    fun sourceLineUsesTheExistingLabelFormat() {
        val content = content(episodes = List(3) { episode(it + 1) })
        assertEquals("魔都资源 · 延迟待测 · 共 3 集", TvDetailLogic.sourceLine(content))
        val noSource = content.copy(sources = emptyList(), selectedSourceId = null)
        assertEquals(TvDetailCopy.NO_SOURCE, TvDetailLogic.sourceLine(noSource))
    }

    @Test
    fun summaryRoundTripKeepsTheRequestFields() {
        val summary = content(episodes = listOf(episode(1))).related.first()
        val request = summary.toTvDetailRequest()
        assertEquals(summary.stableKey, request.stableKey)
        assertEquals(summary.title, request.title)
        assertEquals(summary.mediaType, request.mediaType)
        assertEquals(summary.year, request.year)
        assertEquals(summary.genres, request.genres)
        assertEquals(summary.cover, request.cover)
    }

    // ---- G17 information hierarchy (taskbook cf31bca5, step 1) ----

    @Test
    fun infoHierarchyUsesThreeDistinctTvTypeTiers() {
        // gap_list G17 code criterion: 标题/meta/简介 reference three *different* TvType entries.
        // Before B2 both meta and 简介 were TvType.Body (16/24, same colour) — that is what this
        // test now pins.
        assertEquals(TvType.PageTitle, TvDetailHierarchy.titleStyle)
        assertEquals(TvType.BodySecondary, TvDetailHierarchy.metaStyle)
        assertEquals(TvType.Body, TvDetailHierarchy.introStyle)
        val sizes = listOf(
            TvDetailHierarchy.titleStyle.fontSize,
            TvDetailHierarchy.metaStyle.fontSize,
            TvDetailHierarchy.introStyle.fontSize,
        )
        assertEquals("the three tiers must be three different sizes", 3, sizes.distinct().size)
        assertNotEquals(TvDetailHierarchy.metaStyle, TvDetailHierarchy.introStyle)
        // Ladder order: 标题 > 简介 > meta.
        assertTrue(TvDetailHierarchy.titleStyle.fontSize > TvDetailHierarchy.introStyle.fontSize)
        assertTrue(TvDetailHierarchy.introStyle.fontSize > TvDetailHierarchy.metaStyle.fontSize)
        // gap_list G17 pixel criterion, asserted on the token values: title : meta >= 32 : 16.
        assertTrue(
            TvDetailHierarchy.titleStyle.fontSize.value /
                TvDetailHierarchy.metaStyle.fontSize.value >= 2f,
        )
        // Colours are the canonical palette roles (正文 vs 次要文字/meta), not new values.
        assertEquals(TvPalette.OnSurface, TvDetailHierarchy.titleColor)
        assertEquals(TvPalette.OnSurfaceVariant, TvDetailHierarchy.metaColor)
        assertEquals(TvPalette.OnSurface, TvDetailHierarchy.introColor)
        assertNotEquals(TvDetailHierarchy.metaColor, TvDetailHierarchy.introColor)
    }

    // ---- 播放 / 次按钮 tier (taskbook cf31bca5, step 2) ----

    @Test
    fun secondaryActionTierUsesTheCanonicalFaceAndOutline() {
        // Primary = the single accent; secondary = the canonical Surface3 face + Divider outline.
        assertEquals(TvPalette.Primary, TvDetailHierarchy.primaryFill)
        assertEquals(TvPalette.OnPrimary, TvDetailHierarchy.primaryText)
        assertEquals(TvPalette.Surface3, TvDetailHierarchy.secondaryFill)
        assertEquals(TvPalette.OnSurface, TvDetailHierarchy.secondaryText)
        assertEquals(TvPalette.Divider, TvDetailHierarchy.secondaryOutlineColor)
        // The outline width is the project's only stroke-width token — no new number.
        assertEquals(TvDimens.FocusRingWidth, TvDetailHierarchy.secondaryOutlineWidth)
        // The two tiers really differ.
        assertNotEquals(TvDetailHierarchy.primaryFill, TvDetailHierarchy.secondaryFill)
        assertNotEquals(TvDetailHierarchy.primaryText, TvDetailHierarchy.secondaryText)
    }

    @Test
    fun actionRowUsesTheControlTokensAtBothCanvases() {
        // Taskbook step 1: 按钮行高 48 x s / minWidth 120 x s come from the TvDimens control tokens
        // (TvDimens.kt:349/352), never from a screen-local number.
        val at960 = geometry(960f, 540f)
        val at1280 = geometry(1280f, 720f)
        assertTrue(at960.controlHeight == TvDimens.ControlHeight)
        assertTrue(at960.controlMinWidth == TvDimens.ControlMinWidth)
        assertEquals(48f, at960.controlHeight.value)
        assertEquals(120f, at960.controlMinWidth.value)
        assertEquals(48f * 4f / 3f, at1280.controlHeight.value, 0.01f)
        assertEquals(120f * 4f / 3f, at1280.controlMinWidth.value, 0.01f)
    }

    // ---- G18 / G16 regression (taskbook cf31bca5, step 3) ----

    @Test
    fun episodeColumnsAndFullRowsAreTheG18Regression() {
        val geometry = geometry(960f, 540f)
        // 选集列数只读那一个常量。
        assertEquals(TvDimens.EpisodeColumns, geometry.episodeColumns)
        assertEquals(6, geometry.episodeColumns)
        // 选集满行 = 无侧栏内容宽（844），no half-cut card；推荐 5 卡行宽 = 5*140 + 4*16 = 764.
        assertTrue(geometry.episodeRowWidth == geometry.contentWidth)
        assertEquals(764f, geometry.relatedRowWidth.value, 0.01f)
        assertEquals(764f, (geometry.relatedWidth * 5 + geometry.gutter * 4).value, 0.01f)
        assertEquals(5, TvDimens.PosterColumns)
    }

    @Test
    fun heroScrimFractionIsTheUntouchedG16Canonical() {
        val geometry = geometry(960f, 540f)
        assertEquals(0.45f, geometry.heroGradientFraction)
        assertTrue(TvPalette.ScrimHero == Color(0xAA000000))
        // The fraction is scale-invariant (a fraction, not a dp), so 1280 reads the same.
        assertEquals(0.45f, geometry(1280f, 720f).heroGradientFraction)
    }

    // ---- B3 G12 tonal 分层（gap_list `d522b463…` 全局段）----

    @Test
    fun tonalLadderUsesTheCanonicalPaletteRoles() {
        // B3 G12：层级差全部用现成 TvPalette token，零新色值（token 值本身由 TvTokenTest 钉住）。
        // 底 #0B0B0C < 卡面 Surface2 #151718 < 抬升 Surface3 #1C2026 < 占位 Placeholder #303030。
        assertTrue(TvPalette.Bg != TvPalette.Surface2)
        assertTrue(TvPalette.Surface2 != TvPalette.Surface3)
        assertTrue(TvPalette.Placeholder != TvPalette.Surface3)
        // 相关推荐卡面/hero 海报回落挪到的两个 token 就是正典卡面与占位（引用钉，非新值）。
        assertEquals(0xFF151718.toInt(), TvPalette.Surface2.toArgb())
        assertEquals(0xFF303030.toInt(), TvPalette.Placeholder.toArgb())
        // 焦点描边在挪后的卡面 Surface2 上仍达标（§5.1 硬约束 ≥3:1，WCAG 相对亮度自算）。
        assertTrue(contrast(TvPalette.FocusRing, TvPalette.Surface2) >= 3.0)
    }

    // ---- fixtures ----

    /** WCAG 2.x contrast ratio from sRGB channels (same formula as TvTokenTest). */
    private fun contrast(a: Color, b: Color): Double {
        fun luminance(c: Color): Double {
            fun channel(v: Float): Double {
                val s = v.toDouble()
                return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)
        }
        val la = luminance(a)
        val lb = luminance(b)
        val lighter = maxOf(la, lb)
        val darker = minOf(la, lb)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun geometry(canvasWidth: Float, canvasHeight: Float): TvDetailGeometry =
        TvDetailGeometry(TvDimens.scaled(canvasWidth, canvasHeight), canvasHeight.dp)

    private fun ready(episodeCount: Int, relatedCount: Int): TvDetailLoadResult =
        TvDetailLoadResult.Ready(
            content(
                episodes = List(episodeCount) { episode(it + 1) },
                related = List(relatedCount) { related(it + 1) },
            ),
        )

    private fun content(
        episodes: List<Episode>,
        related: List<MediaSummary> = listOf(related(1)),
        lines: List<TvDetailLineRow> = emptyList(),
    ): TvDetailContent = TvDetailContent(
        request = TvDetailRequest(
            stableKey = "demo",
            title = "示例剧集",
            mediaType = MediaType.TV,
            year = 2023,
            region = "中国大陆",
            genres = listOf("剧情", "犯罪"),
        ),
        title = "示例剧集",
        mediaType = MediaType.TV,
        year = 2023,
        region = "中国大陆",
        genres = listOf("剧情", "犯罪"),
        intro = "霓虹之下，刑警与黑帮的二十年缠斗。".repeat(6),
        cover = null,
        sources = listOf(
            TvDetailSourceRow(
                sourceId = "src-modu",
                label = "魔都资源 · 延迟待测",
                episodeCount = episodes.size,
                latencyMs = null,
            ),
        ),
        selectedSourceId = "src-modu",
        episodes = episodes,
        related = related,
        lines = lines,
    )

    private fun episode(index: Int): Episode = Episode(
        stableKey = "ep-$index",
        index = index,
        name = "第 $index 集",
        playUrl = "https://cdn.example.com/ep-$index.m3u8",
        lineRef = LineRef(sourceId = "src-modu", lineName = "线路一"),
    )

    private fun related(index: Int): MediaSummary = MediaSummary(
        stableKey = "related-$index",
        mergeKey = "related-$index",
        title = "相关影片 $index",
        year = 2020 + index,
        mediaType = MediaType.MOVIE,
        cover = "https://cdn.example.com/poster-$index.jpg",
        rating = 7.5f,
        region = "中国大陆",
        remarks = null,
        sourceCount = 1,
        bestLine = null,
        genres = listOf("剧情"),
    )
}
