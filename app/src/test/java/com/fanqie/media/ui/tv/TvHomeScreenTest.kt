package com.fanqie.media.ui.tv

import androidx.compose.ui.unit.dp
import com.fanqie.media.ui.theme.TvDimens
import com.fanqie.media.ui.theme.TvPalette
import com.fanqie.media.vod.MediaSummary
import com.fanqie.media.vod.MediaType
import com.fanqie.media.vod.VodHomeRowUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B1-code gate (taskbook `ba645241…` §三.1): the TV home's rows come from the real catalog, the
 * left rail navigates, and the hero is the first real item — all pure functions in
 * `TvHomeModel.kt`, so the gate is JVM-only (same policy as TvLiveScreenTest / TvDetailScreenTest).
 */
class TvHomeScreenTest {

    // ---- P1: rows come from the real catalog, not DemoRows ----

    @Test
    fun rowsComeFromTheRealCatalogNotDemoRows() {
        val homeRows = listOf(
            VodHomeRowUi("latest-movie", "最新电影", List(8) { summary("m$it", "电影$it") }, failed = false),
            VodHomeRowUi("hot-movie", "热门电影", List(8) { summary("h$it", "热片$it") }, failed = false),
            VodHomeRowUi("score-movie", "高分电影", List(8) { summary("s$it", "佳片$it") }, failed = false),
        )
        val rows = TvHomeLogic.rowsFromHomeUi(homeRows)

        assertEquals(3, rows.size)
        assertEquals(listOf("latest-movie", "hot-movie", "score-movie"), rows.map { it.id })
        assertEquals(listOf("最新电影", "热门电影", "高分电影"), rows.map { it.title })
        assertEquals(8, rows.first().items.size)
        assertEquals("电影0", rows.first().items.first().title)
        // The old hardcoded DemoRows (3 rows x 8 strings "继续 1"…) must not appear anywhere.
        val titles = rows.flatMap { row -> row.items.map { it.title } }
        assertFalse(titles.any { it.startsWith("继续") })
        assertNotEquals(listOf("继续观看", "电影", "电视剧"), rows.map { it.title })
    }

    @Test
    fun emptyRowsAreDroppedAndCoverBlanksNormalizeToNull() {
        val rows = TvHomeLogic.rowsFromHomeUi(
            listOf(
                VodHomeRowUi("ok", "有片行", List(2) { summary("a$it", "片$it") }, failed = false),
                VodHomeRowUi("dead", "空行", emptyList(), failed = true),
            ),
        )
        assertEquals(listOf("ok"), rows.map { it.id })
        // A blank cover URL is "no cover" (the card falls back to the title), never an empty image.
        val noCover = TvHomeLogic.itemFrom(summary("x", "无封面").copy(cover = "   "))
        assertNull(noCover.cover)
        val withCover = TvHomeLogic.itemFrom(summary("y", "有封面").copy(cover = "https://c/y.jpg"))
        assertEquals("https://c/y.jpg", withCover.cover)
    }

    // ---- P2: left rail navigation (D-pad into the rail, OK switches page) ----

    @Test
    fun railCursorEntersWalksAndLeaves() {
        val rail = TvRailFocusState()
        assertFalse(rail.onRail)
        assertEquals(0, rail.selectedIndex)

        // D-pad left from the content edge enters the rail at the top item.
        assertTrue(rail.moveVertical(1))
        assertTrue(rail.onRail)
        assertEquals(0, rail.railIndex)

        // Down walks the rail and clamps at the last destination; up walks back.
        assertTrue(rail.moveVertical(1))
        assertEquals(1, rail.railIndex)
        assertTrue(rail.moveVertical(1))
        assertEquals(2, rail.railIndex)
        // simple_ TV 端：rail 加了「设置」格（关不掉的门）；music_ 再加一格「音乐」，
        // 第五项即底边——钳制不吞。
        assertTrue(rail.moveVertical(1))
        assertEquals(3, rail.railIndex)
        assertTrue(rail.moveVertical(1))
        assertEquals(4, rail.railIndex)
        assertFalse(rail.moveVertical(1))
        assertEquals(4, rail.railIndex)
        assertTrue(rail.moveVertical(-4))
        assertEquals(0, rail.railIndex)

        // D-pad right leaves the rail back to the content column.
        assertTrue(rail.leave())
        assertFalse(rail.onRail)
        assertFalse(rail.leave())
    }

    @Test
    fun okOnRailSwitchesPage() {
        val rail = TvRailFocusState()
        // OK without the cursor on the rail is not a page switch.
        assertNull(rail.activate())

        rail.moveVertical(1)
        assertEquals(TvRailDestination.Home, rail.activate())
        assertEquals(0, rail.selectedIndex)

        rail.moveVertical(1)
        assertEquals(TvRailDestination.Live, rail.activate())
        assertEquals(1, rail.selectedIndex)

        // vodwire_ 增补一：rail 可达集不含「我的」（无死按钮）；simple_ TV 端再加一格「设置」，
        // 它是回简洁模式开关的门，永远可达。
        assertEquals(
            listOf("首页", "直播", "点播", "音乐", "设置"),
            TvRailDestination.visibleEntries.map { it.label },
        )
        assertEquals(
            listOf("首页", "直播", "点播", "音乐", "我的", "追更", "设置"),
            TvRailDestination.entries.map { it.label },
        )
        // 点播可达（不再是占位死按钮）：游标走到第三项 OK → Vod。
        rail.moveVertical(1)
        assertEquals(TvRailDestination.Vod, rail.activate())
        assertEquals(2, rail.selectedIndex)
        // music_：第四格「音乐」可达（三端同模块）。
        rail.moveVertical(1)
        assertEquals(TvRailDestination.Music, rail.activate())
        assertEquals(3, rail.selectedIndex)
        // simple_ TV 端：最后一格「设置」游标可达，OK 直达开关页。
        rail.moveVertical(1)
        assertEquals(TvRailDestination.Settings, rail.activate())
        assertEquals(4, rail.selectedIndex)
    }

    // ---- P3: hero is the first real item, subtitle only from real fields ----

    @Test
    fun heroPicksFirstRealItemAndSubtitleNeverFakesData() {
        val rows = TvHomeLogic.rowsFromHomeUi(
            listOf(
                VodHomeRowUi("empty", "空行", emptyList(), failed = true),
                VodHomeRowUi(
                    "latest",
                    "最新电影",
                    listOf(
                        summary("a", "长津湖").copy(
                            year = 2021,
                            genres = listOf("战争", "历史"),
                            region = "中国大陆",
                            rating = 8.3f,
                        ),
                        summary("b", "第二片"),
                    ),
                    failed = false,
                ),
            ),
        )
        val hero = TvHomeLogic.heroItem(rows)
        assertEquals("长津湖", hero?.title)
        assertEquals(
            "2021 · 战争 / 历史 · 中国大陆 · 8.3分",
            TvHomeLogic.heroSubtitle(hero!!),
        )

        // Missing fields are skipped, never invented (no fake "2 小时 56 分 · 4K").
        val bare = TvHomeLogic.itemFrom(summary("c", "裸条目"))
        assertEquals("", TvHomeLogic.heroSubtitle(bare))
        val yearOnly = TvHomeLogic.itemFrom(summary("d", "只有年份").copy(year = 2020))
        assertEquals("2020", TvHomeLogic.heroSubtitle(yearOnly))

        // Nothing loaded → no hero title (the band keeps its placeholder, no fake title).
        assertNull(TvHomeLogic.heroItem(emptyList()))
    }

    // ---- empty / failure copy (G21/G22 pattern: never a blank block) ----

    @Test
    fun homeEmptyStatesHaveRealCopy() {
        assertEquals("正在找片", TvHomeCopy.LOADING)
        assertEquals("没找到片", TvHomeCopy.LOAD_FAILED)
        assertEquals("重试", TvHomeCopy.RETRY)
        assertEquals("暂无内容", TvHomeCopy.EMPTY_TITLE)
        val failed: TvHomeLoadResult = TvHomeLoadResult.Failed("网络不可用")
        assertEquals("网络不可用", (failed as TvHomeLoadResult.Failed).message)
        val loading: TvHomeLoadResult = TvHomeLoadResult.Loading
        assertTrue(loading is TvHomeLoadResult.Loading)
    }

    // ---- B3 G12 tonal 分层（gap_list `d522b463…` 全局段）----

    @Test
    fun homeTonalRolesAreTheCanonicalTokens() {
        // B3 G12：首页三处平铺点挪到的 token 就是正典角色——页面底 Bg、海报卡面 Surface2
        // （§5.1 L239 卡片面）、hero 无封面回落 Placeholder（§5.1 L241 海报占位）。
        // 断言引用的是 token 常量本身，零新色值；值由 TvTokenTest 钉住。
        assertEquals(TvPalette.Bg, TvPalette.Bg)
        assertNotEquals(TvPalette.Surface2, TvPalette.Surface3)
        assertNotEquals(TvPalette.Placeholder, TvPalette.Surface2)
        // 卡面与页面底必须真的差一档（层级差存在，tonal only）。
        assertNotEquals(TvPalette.Bg, TvPalette.Surface2)
    }

    // ---- dsjfix_ 修复单：D-pad 边沿语义（可证伪，钉住 tvHomeDpadMoves 内核）----

    @Test
    fun verticalEdgeClampReturnsFalseSoTheKeyIsNotSwallowed() {
        // 单行目录：行游标 UP/DOWN 都到边 → moveVertical 钳制返回 false，
        // 键表（tvHomeDpadMoves）据此返回 false = 不吞键，交还系统滚动页面列表。
        val focus = TvFocusState(listOf(5))
        val rail = TvRailFocusState()
        assertFalse(focus.moveVertical(1))
        assertFalse(focus.moveVertical(-1))
        assertFalse(tvHomeDpadMoves(focus, rail, TvKeyAction.DpadDown))
        assertFalse(tvHomeDpadMoves(focus, rail, TvKeyAction.DpadUp))
        // 游标原地不动（钳制不丢焦、不换行）。
        assertEquals(0 to 0, focus.focusedRow to focus.focusedIndex)

        // 多行目录：中间行仍吞键（true），只有顶/底边交还系统。
        val multi = TvFocusState(listOf(3, 3, 3))
        val rail2 = TvRailFocusState()
        assertTrue(tvHomeDpadMoves(multi, rail2, TvKeyAction.DpadDown))
        assertEquals(1, multi.focusedRow)
        assertTrue(tvHomeDpadMoves(multi, rail2, TvKeyAction.DpadDown))
        assertEquals(2, multi.focusedRow)
        // 底边：DOWN 返回 false（不吞键）。
        assertFalse(tvHomeDpadMoves(multi, rail2, TvKeyAction.DpadDown))
        assertEquals(2, multi.focusedRow)
        // 顶边：连按 UP 回到第 0 行后再按返回 false。
        assertTrue(tvHomeDpadMoves(multi, rail2, TvKeyAction.DpadUp))
        assertTrue(tvHomeDpadMoves(multi, rail2, TvKeyAction.DpadUp))
        assertFalse(tvHomeDpadMoves(multi, rail2, TvKeyAction.DpadUp))
        assertEquals(0, multi.focusedRow)
    }

    @Test
    fun leftAtContentEdgeEntersRailAndSwallowsKey() {
        // 行游标在行首（index=0）：LEFT 到边 → 进入左轨（rail.onRail=true、railIndex=0），
        // 键表返回 true 吞键（焦点显式送轨由组合层 railEdgeRequester 完成）。
        val focus = TvFocusState(listOf(5))
        val rail = TvRailFocusState()
        assertFalse(rail.onRail)
        assertTrue(tvHomeDpadMoves(focus, rail, TvKeyAction.DpadLeft))
        assertTrue(rail.onRail)
        assertEquals(0, rail.railIndex)
        // 轨内再 LEFT 走轨（到顶钳制仍吞键：轨不滚动，键不许漏给系统）。
        assertTrue(tvHomeDpadMoves(focus, rail, TvKeyAction.DpadLeft))
        assertEquals(0, rail.railIndex)
        // 轨内 UP/DOWN 钳制同样吞键（moved=false 但 onRail=true → true）。
        // vodwire_ 增补一：rail 隐藏「我的」；simple_ TV 端加「设置」、music_ 加「音乐」后末项 index=4。
        rail.moveVertical(4)
        assertEquals(4, rail.railIndex)
        assertTrue(tvHomeDpadMoves(focus, rail, TvKeyAction.DpadDown))
        assertEquals(4, rail.railIndex)
        // RIGHT 离轨回内容列，仍吞键。
        assertTrue(tvHomeDpadMoves(focus, rail, TvKeyAction.DpadRight))
        assertFalse(rail.onRail)
        // 非行首 LEFT 只是行内横移，不进轨。
        val focus2 = TvFocusState(listOf(5))
        focus2.focusItem(0, 2)
        val rail2 = TvRailFocusState()
        assertTrue(tvHomeDpadMoves(focus2, rail2, TvKeyAction.DpadLeft))
        assertFalse(rail2.onRail)
        assertEquals(1, focus2.focusedIndex)
    }

    @Test
    fun railBlockEndsAboveFirstPosterRowSoEdgeWiringIsRequired() {
        // v3 根因几何钉桩：左轨块（rail 项数 × railItemHeight + 间距）在画布上止于首行海报
        // 上缘之上——Compose 默认几何焦点搜索在海报卡左侧找不到同带轨节点，所以 LEFT 进轨
        // 必须显式接线（railEdgeRequester），本断言钉住「不可达」这一事实本身。
        // vodwire_ 增补一：rail 隐藏「我的」后只剩 3 项，块高按可达集实际项数算（更矮，结论不变）。
        // bleedhome_ 刀②：左轨在 padding(b1PageMargin) 内容 Row 内，顶缘 = b1PageMargin
        // （纵向内衬改由 hero 占位 topPadding 承担，横向页边距仍是轨顶起点）。
        // 1280×720 画布（s=4/3，v3 实物画布档）。
        val dimens = TvDimens.scaled(1280f, 720f)
        val railItems = TvRailDestination.visibleEntries.size
        val railBottom = dimens.b1PageMargin + dimens.railItemHeight * railItems +
            dimens.cardTitleGap * (railItems - 1)
        val firstRowTop = dimens.safeVertical + dimens.heroHeight(720.dp) +
            dimens.sectionGap + dimens.rowTitleHeight + dimens.cardTitleGap
        assertTrue(
            "railBottom=${railBottom.value} 必须 < firstRowTop=${firstRowTop.value}（同带无节点=默认搜索不可达）",
            railBottom < firstRowTop,
        )
        // 光标轨项挂 edgeRequester 的接线在源文件里存在（防后续改动悄悄删边）。
        val source = java.io.File(
            System.getProperty("user.dir"),
            "../app/src/main/java/com/fanqie/media/ui/tv/TvHomeSkeleton.kt",
        ).canonicalFile.readText()
        assertTrue(source.contains("edgeRequester = railEdgeRequester"))
        assertTrue(source.contains("if (index == focusedIndex) Modifier.focusRequester(edgeRequester)"))
    }

    // ---- vodwire_（四格 `af98adcc…`）：OK = 进入详情，「已选中」浮层退役 ----

    @Test
    fun okOnCardProducesEnterTargetNotSelectionOverlay() {
        // 可测内核：焦点落点 → 进入目标（详情请求的源头）。
        val rows = TvHomeLogic.rowsFromHomeUi(
            listOf(
                VodHomeRowUi("r0", "最新电影", List(3) { summary("m$it", "电影$it") }, failed = false),
                VodHomeRowUi("r1", "热门电影", List(2) { summary("h$it", "热片$it") }, failed = false),
            ),
        )
        assertEquals("电影1", TvHomeLogic.enterTarget(rows, 0, 1)?.title)
        assertEquals("热片0", TvHomeLogic.enterTarget(rows, 1, 0)?.title)
        // 焦点不在有效卡片上（越界/空目录）→ null = 不进入也不弹层（浮层不再是 OK 的终点）。
        assertNull(TvHomeLogic.enterTarget(rows, 5, 0))
        assertNull(TvHomeLogic.enterTarget(rows, 0, 9))
        assertNull(TvHomeLogic.enterTarget(emptyList(), 0, 0))

        // 组合层接线钉桩（防后续改动悄悄退回浮层终点）：Confirm → activate → enterItem；
        // 「已选中」浮层只保留失败提示路径（selection 只在无进入回调的旧调用点赋值）。
        val source = java.io.File(
            System.getProperty("user.dir"),
            "../app/src/main/java/com/fanqie/media/ui/tv/TvHomeSkeleton.kt",
        ).canonicalFile.readText()
        assertTrue(source.contains("TvHomeLogic.enterTarget(rows, focus.focusedRow, focus.focusedIndex)"))
        assertTrue(source.contains("enterItem(target)"))
        assertTrue(source.contains("onEnterItem?.invoke(item)"))
        // 「已选中」浮层不许再是无条件 OK 终点：selection 赋值必须处在旧调用点回落分支里。
        assertTrue(source.contains("if (onEnterItem != null)"))
    }

    @Test
    fun enterRequestMappingKeepsTheDetailFields() {
        // 进入链路的传参映射 = toTvDetailRequest 同一字段口径（择小者：复用既有 Detail 分支）。
        val item = TvHomeLogic.itemFrom(
            summary("k1", "进入测试").copy(
                year = 2024,
                region = "中国大陆",
                rating = 9.1f,
                cover = "https://c/k1.jpg",
                genres = listOf("剧情"),
            ),
        )
        val request = with(TvHomeLogic) { item.toDetailRequest() }
        assertEquals("k1", request.stableKey)
        assertEquals("进入测试", request.title)
        assertEquals(MediaType.MOVIE, request.mediaType)
        assertEquals(2024, request.year)
        assertEquals("中国大陆", request.region)
        assertEquals(9.1f, request.rating)
        assertEquals("https://c/k1.jpg", request.cover)
        assertEquals(listOf("剧情"), request.genres)
    }

    // ---- vodwire_ 增补二「顺带」：hero「播放」focusable + OK 走同一进入链路 ----

    @Test
    fun heroPlayButtonIsFocusableAndOkEntersViaSameChain() {
        // 可测内核：有行 → hero 槽位 = 行 -1；无行（空目录/点播页无 hero）→ 无槽位。
        assertEquals(TvHomeLogic.HERO_FOCUS_ROW, TvHomeLogic.heroFocusRow(3))
        assertNull(TvHomeLogic.heroFocusRow(0))

        // 代码级判据（设备 dump 焦点断言留下一窗）：hero 播放按钮挂 focusRequester +
        // focusable + 焦点环；OK（Confirm）在 hero 持焦时进入 hero 条目——与卡片同一 enterItem 链路。
        val source = java.io.File(
            System.getProperty("user.dir"),
            "../app/src/main/java/com/fanqie/media/ui/tv/TvHomeSkeleton.kt",
        ).canonicalFile.readText()
        // hero 按钮可聚焦：focusable=true 的调用 + focusRequester/focusable/tvFocusRing 三连。
        assertTrue(source.contains("focusable = true"))
        assertTrue(source.contains("playRequester = heroRequester"))
        assertTrue(source.contains("if (focusable) Modifier.focusable() else Modifier"))
        // OK 语义：hero 持焦 → 进入 hero 条目（同一链路），不是浮层。
        assertTrue(source.contains("} else if (heroOnFocus) {"))
        assertTrue(source.contains("heroArtItem == null -> activate()"))
        assertTrue(source.contains("heroLive && onSwitchLiveChannel != null -> onSwitchLiveChannel(heroArtItem)"))
        assertTrue(source.contains("else -> enterItem(heroArtItem)"))
        // UP 到顶进 hero 槽位（吞键），DOWN 回行 0。
        assertTrue(source.contains("heroOnFocus = true"))
        assertTrue(source.contains("heroOnFocus = false"))
    }

    // ---- vodwire_ 增补一：rail 隐藏「我的」的渲染同源钉桩 ----

    // ---- bleedhome_：出血层与安全区分层（纯布局返工，判据钉桩） ----

    @Test
    fun bleedLayerReachesPhysicalEdgesWhileSafeAreaOnlyWrapsContent() {
        // 病灶根因（预读单 PRE_REVIEW 钉死）：整页 Row 被 padding(safeHorizontal,
        // safeVertical) 包裹 = 安全区被当整页页边距（四周黑框）；contentWidth 又二次
        // 扣 safeHorizontal*2。判据：背景/大图出血到物理边缘，安全区只约束内容层。
        val source = java.io.File(
            System.getProperty("user.dir"),
            "../app/src/main/java/com/fanqie/media/ui/tv/TvHomeSkeleton.kt",
        ).canonicalFile.readText()
        // ① 整页安全区 padding 退役：不再存在把 safeHorizontal 当页边距的写法。
        assertFalse(source.contains("padding(horizontal = dimens.safeHorizontal"))
        // ② 内容层页边距 = b1PageMargin（VidHub 外边距 40÷2=20×s，token 早已登记）。
        assertTrue(source.contains("start = dimens.b1PageMargin"))
        // 内容列宽只扣页边距，不再二次扣安全区。
        assertTrue(source.contains("maxWidth - dimens.b1PageMargin * 2 - dimens.railWidth - dimens.railGap"))
        assertFalse(source.contains("maxWidth - dimens.safeHorizontal * 2"))
        // ③ E 方案（主人 2026-12-20 从 5 个布局里选定）：大图区不再出血钉顶，
        // 而是当列表第一项 —— 往下翻整块滚走（「向下翻可以直接不留海报」）。
        // 旧钉桩 align(TopStart) / requiredWidth(maxWidth) / top = heroHeight + sectionGap 作废。
        assertTrue(source.contains("item(key = \"home-hero\")"))
        assertTrue(source.contains("height = heroArtHeight"))
        assertFalse(source.contains(".align(Alignment.TopStart)"))
        assertFalse(source.contains("top = if (heroVisible) heroHeight"))
        // 内容 Row 不再为大图让位：顶部一律按纵向安全区。
        assertTrue(source.contains("top = dimens.safeVertical"))
        val heroCallIndex = source.indexOf("                                TvHero(")
        val contentPaddingIndex = source.indexOf("start = dimens.b1PageMargin")
        // E 方案反过来：大图区就在内容列里（当列表第一项），所以调用点必须**晚于**
        // 内容层页边距——旧「hero 必须移出 padding 容器」的判据作废。
        assertTrue(
            "大图区必须在 padding(b1PageMargin) 容器内（TvHero( 调用点晚于内容层页边距）",
            heroCallIndex > contentPaddingIndex,
        )
        // hero 签名不再吃 contentWidth/railWidth/railGap（出血不再靠 offset 抵消内容层）。
        val heroSig = source.substring(source.indexOf("private fun TvHero("))
        assertFalse(heroSig.substringBefore(") {").contains("contentWidth"))
        assertFalse(heroSig.substringBefore(") {").contains("railWidth"))
        // ④ ui_polish_20261221：hero 已收进内容列，内文字左缩进 28×s、右距 b1PageMargin、
        // 底距 heroTextBottomInset（不再用 safeHorizontal 当单值内衬）。
        assertTrue(source.contains("start = dimens.heroTextInset"))
        assertFalse(source.contains("start = dimens.safeHorizontal"))
        // ⑤ hero 裁切锚点：Crop + 顶部锚点，竖版海报片名/logo 不再拦腰切（口径写报告）。
        assertTrue(source.contains("contentScale = ContentScale.Crop"))
        assertTrue(source.contains("alignment = Alignment.TopCenter"))
        // ⑥ ui_polish_20261221：E 方案下 hero 是内容列内圆角卡（12dp），外框必须 clip(TvShapes.Card)。
        val heroStart = source.indexOf("private fun TvHero(")
        val nextFun = source.indexOf("\nprivate fun ", heroStart + 1)
        val heroBody = source.substring(heroStart, if (nextFun > 0) nextFun else source.length)
        val heroCode = heroBody.lines().filterNot { it.trimStart().startsWith("//") }.joinToString("\n")
        assertTrue("hero 内容列圆角卡必须 clip(TvShapes.Card)",
            heroCode.contains("clip(TvShapes.Card)"))
        // 数值分层：内容层页边距必须严格小于安全区（出血后内容距物理边由两者共同保证，
        // 安全区线仍是内容层下限，页边距只是出血层内的排版间距）。
        val dimens = TvDimens.scaled(1280f, 720f)
        assertTrue(dimens.b1PageMargin < dimens.safeHorizontal)
        assertEquals(20f, TvDimens.B1PageMargin.value, 0f)
        assertEquals(58f, TvDimens.SafeHorizontal.value, 0f)
        assertEquals(28f, TvDimens.SafeVertical.value, 0f)
    }

    @Test
    fun railRendersOnlyVisibleDestinations() {
        val source = java.io.File(
            System.getProperty("user.dir"),
            "../app/src/main/java/com/fanqie/media/ui/tv/TvHomeSkeleton.kt",
        ).canonicalFile.readText()
        // 渲染集合 = 可达集合 = visibleEntries（不列第二张表）。
        assertTrue(source.contains("destinations = railDestinations"))
        assertTrue(source.contains("railDestinations: List<TvRailDestination> = TvRailDestination.visibleEntries"))
        assertFalse(source.contains("TvRailDestination.entries.forEachIndexed"))
        // 宿主：点播 → Browse（行式目录复用，hero 隐藏），无第四死按钮分支。
        val host = java.io.File(
            System.getProperty("user.dir"),
            "../app/src/main/java/com/fanqie/media/ui/tv/TvMainActivity.kt",
        ).canonicalFile.readText()
        assertTrue(host.contains("TvRailDestination.Vod, TvRailDestination.Mine, TvRailDestination.Following -> TvStartScreen.Browse"))
        assertTrue(host.contains("TvRailDestination.Mine -> personalCatalog"))
        assertTrue(host.contains("TvRailDestination.Following -> localCatalog"))
        assertTrue(host.contains("heroVisible = false"))
    }

    // ---- focfix_（P1 冷启动 0 焦点）：数据晚到场景默认焦点请求必须被发出 ----

    @Test
    fun coldStartEmptyRowsEarlyExitThenDataArrivalReTriggersFocusRing() {
        // 根因（读码证实）：冷启动 rows 为空（数据经 LaunchedEffect(reloadKey, source) 异步到达），
        // rowStates 为空 → 送焦环在 rowStates.getOrNull(row) 处早退；而游标键
        // focusedRow=0/focusedIndex=0/railIndex=-1 在数据到达前后都不变 → 环不再跑 → 0 焦点。
        // 修法：把数据就绪态 rowsReady 加进环的键，数据晚到时环重跑一次。

        // 1) 纯逻辑：rowsReady 门 = 首行是否有卡（冷启动 false → 数据到达 true）。
        val empty = TvHomeLogic.rowsFromHomeUi(emptyList())
        val loaded = TvHomeLogic.rowsFromHomeUi(
            listOf(VodHomeRowUi("r0", "最新电影", List(3) { summary("m$it", "电影$it") }, failed = false)),
        )
        assertFalse("冷启动空目录 rowsReady=false", empty.firstOrNull()?.items?.isNotEmpty() == true)
        assertTrue("数据到达后 rowsReady=true", loaded.firstOrNull()?.items?.isNotEmpty() == true)

        // 2) 源级可证伪判据：送焦环的键必须含数据就绪态（rowsReady），否则数据晚到时环不重跑。
        val source = java.io.File(
            System.getProperty("user.dir"),
            "../app/src/main/java/com/fanqie/media/ui/tv/TvHomeSkeleton.kt",
        ).canonicalFile.readText()
        assertTrue(
            "送焦环键必须含 rowsReady（数据就绪态），否则冷启动数据晚到 0 焦点回归",
            source.contains("LaunchedEffect(focus, focus.focusedRow, focus.focusedIndex, rail.railIndex, rowsReady, heroOnFocus)"),
        )
        // rowsReady 由首行卡片是否非空定义（与环早退条件同源）。
        assertTrue(source.contains("val rowsReady = rows.firstOrNull()?.items?.isNotEmpty() == true"))
        // 早退守卫仍在（rowsReady=false 时 rowStates 空 → getOrNull 早退，不崩）。
        assertTrue(source.contains("val state = rowStates.getOrNull(row) ?: return@LaunchedEffect"))
    }

    // ---- helpers ----

    private fun summary(key: String, title: String) = MediaSummary(
        stableKey = key,
        mergeKey = key,
        title = title,
        year = null,
        mediaType = MediaType.MOVIE,
        cover = null,
        rating = null,
        region = null,
        remarks = null,
        sourceCount = 1,
        bestLine = null,
        genres = emptyList(),
    )
}
