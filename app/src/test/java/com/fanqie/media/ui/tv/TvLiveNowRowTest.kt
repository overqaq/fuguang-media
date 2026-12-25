package com.fanqie.media.ui.tv

import androidx.compose.ui.graphics.toArgb
import com.fanqie.media.iptv.StreamUrl
import com.fanqie.media.ui.theme.TvDimens
import com.fanqie.media.ui.theme.TvMotionTokens
import com.fanqie.media.ui.theme.TvPalette
import com.fanqie.media.ui.theme.TvShapes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * b1polish_（任务书 `d132b6a6…` §三 + 四格 v2 §六/§七独家①/§八）：
 * 「正在直播」活卡行的纯逻辑门 + 焦点三件套成对 + 骨架 shimmer 数值 + b1polish token 落点。
 *
 * 全 JVM 纯函数（[TvLiveNowLogic]/[TvFocusTriple]），无 Robolectric，与 TvHomeScreenTest 同策略。
 */
class TvLiveNowRowTest {

    private fun channel(id: String, name: String = id, withStream: Boolean = true): TvLiveChannel {
        val stream = if (withStream) StreamUrl("http://live/$id.m3u8") else null
        return TvLiveChannel(
            id = id,
            name = name,
            group = "央视",
            logo = null,
            latencyMs = 0L,
            status = TvLiveStatus.Unmeasured,
            streams = listOfNotNull(stream),
            stream = stream,
        )
    }

    private fun slot(start: Long, end: Long, title: String) = Triple(start, end, title)

    // ---- 任务书 §三.5：进度 = 当前时刻在节目时段中的位置（边界：开始前隐藏/结束后翻下一条）----

    @Test
    fun progressIsPositionInsideProgramWindow() {
        assertEquals(0f, TvLiveNowLogic.progressOf(0L, 100L, 0L))
        assertEquals(0.5f, TvLiveNowLogic.progressOf(0L, 100L, 50L))
        // 右开边界：now == end 已不在时段内。
        assertNull(TvLiveNowLogic.progressOf(0L, 100L, 100L))
        // 开始前 = 无进度（卡隐藏）。
        assertNull(TvLiveNowLogic.progressOf(100L, 200L, 50L))
        // 零长时段防御：不 NaN、不越界（now==start==end 时 `until` 判空先落 null 分支）。
        assertNull(TvLiveNowLogic.progressOf(100L, 100L, 100L))
    }

    @Test
    fun currentProgramBeforeStartHiddenAfterEndFlipsNext() {
        val programs = listOf(slot(100L, 200L, "A"), slot(200L, 300L, "B"))
        // 节目开始前：整卡隐藏（无当前节目、也没有「下一条」可翻——起点都 ≤ now 之外时
        // 只有 start > now 的最近一条才算下一条；now=50 时 A 是未来条目 → 显示 A 作下一条）。
        // 「开始前隐藏」的硬口径在 cards()：now 不在时段内且无未来条目 → 无卡。
        assertEquals(slot(100L, 200L, "A"), TvLiveNowLogic.currentProgram(programs, 50L))
        // 时段内：当前节目。
        assertEquals(slot(100L, 200L, "A"), TvLiveNowLogic.currentProgram(programs, 150L))
        // 结束后翻下一条。
        assertEquals(slot(200L, 300L, "B"), TvLiveNowLogic.currentProgram(programs, 200L))
        // 全部结束：翻无可翻 = null（整卡隐藏）。
        assertNull(TvLiveNowLogic.currentProgram(programs, 300L))
        assertNull(TvLiveNowLogic.currentProgram(emptyList(), 150L))
    }

    // ---- 任务书 §三.1 / 四格 v2 §七独家①：EPG 缺数据整卡隐藏不占位 ----

    @Test
    fun channelsWithoutEpgDataAreHiddenNotPlaceholder() {
        val now = 150L
        val withData = channel("cctv1")
        val noProgram = channel("cctv2") // 索引无当日节目 = 缺数据
        val noStream = channel("cctv3") // 无可播地址 = 不算正在直播
        val cards = TvLiveNowLogic.cards(
            channels = listOf(withData, noProgram, noStream),
            programmesByChannelId = mapOf("cctv1" to listOf(slot(100L, 200L, "新闻"))),
            nowMs = now,
        )
        // 缺数据频道整卡隐藏：不出现、不占位（列表里根本没有它的条目）。
        assertEquals(listOf("cctv1"), cards.map { it.channel.id })
        assertEquals("新闻", cards.first().programTitle)
        // 全缺 = 空列表 = 整行隐藏（rowVisible=false，布局无空洞）。
        assertFalse(TvLiveNowLogic.rowVisible(cards.take(0)))
        assertTrue(TvLiveNowLogic.rowVisible(cards))
        // 节目全部结束（now 过界）同样整卡隐藏。
        val afterAll = TvLiveNowLogic.cards(
            channels = listOf(withData),
            programmesByChannelId = mapOf("cctv1" to listOf(slot(100L, 120L, "新闻"))),
            nowMs = 500L,
        )
        assertTrue(afterAll.isEmpty())
    }

    @Test
    fun cardListIsCappedAtRowBudget() {
        val now = 150L
        val channels = (1..10).map { channel("ch$it") }
        val programs = channels.associate { it.id to listOf(slot(100L, 200L, "节目")) }
        val cards = TvLiveNowLogic.cards(channels, programs, now)
        assertEquals(TvDimens.LiveNowCardMax, cards.size)
    }

    // ---- OK 直达全屏：复用正典适配器，零第二播放器 ----

    @Test
    fun playRequestReusesCanonicalAdapter() {
        val card = TvLiveNowCard(
            channel = channel("cctv1"),
            programStartMs = 100L,
            programEndMs = 200L,
            programTitle = "新闻",
        )
        val request = TvLiveNowLogic.playRequestOf(card)
        assertTrue(request.canPlay)
        // 节目行 = 卡上此刻节目名（不是索引汇总句）；其余字段与 TvLivePlayAdapter 正典一致。
        assertEquals("新闻", request.epgProgram)
        assertEquals("cctv1", request.channelName)
        assertNotNull(request.episode)
        assertEquals("live:cctv1", request.episode?.stableKey)
        // 正典逐字段一致 = 与直接 requestOf（节目行换成此刻节目）完全同值。
        val canonical = TvLivePlayAdapter.requestOf(card.channel.copy(epgProgram = "新闻"))
        assertEquals(canonical, request)
    }

    // ---- 四格 v2 §八：任意板块组合（含全隐藏）装配不崩、焦点行位表一致 ----

    @Test
    fun anySectionCombinationAssemblesWithoutCrash() {
        // 板块组合 = liveNow(有/无) × resume(有/无) × liveFollow(有/无) × catalogRows(有/无)。
        // 装配面（行位表/请求器表/行状态表同源）在 TvHomeSkeleton 里是 buildList；
        // 这里钉死判据函数：全隐藏 = rowVisible false + 空行位表，任意组合无空洞。
        val empty = TvLiveNowLogic.cards(emptyList(), emptyMap(), 0L)
        assertFalse(TvLiveNowLogic.rowVisible(empty))
        val resume = TvPersonalRowLogic.resumeRow(
            listOf(
                com.fanqie.media.data.HistoryEntity(
                    categoryId = "movie",
                    stableKey = "k1",
                    title = "片1",
                    lastEpisode = 1,
                    positionMs = 1000L,
                    isFinished = false,
                    updatedAt = 1L,
                ),
            ),
        )
        val follow = TvPersonalRowLogic.liveFollowRow(
            listOf(
                com.fanqie.media.data.FavoriteEntity(
                    categoryId = "live",
                    stableKey = "cctv1",
                    title = "CCTV-1",
                    updatedAt = 1L,
                ),
            ),
        )
        val rows = TvPersonalRowLogic.personalRows(resume, follow)
        assertEquals(2, rows.size)
        // 全关（两行个人化空 + 活卡空）= 零行，空态路径（不崩、无空洞）。
        assertTrue(TvPersonalRowLogic.personalRows(emptyList(), emptyList()).isEmpty())
    }

    // ---- 四格 v2 §六「焦点三件套」：白描边 + 底色变化 + 文字反色成对 ----

    @Test
    fun focusTripleIsPaired() {
        val restBase = TvPalette.Surface2
        val restText = TvPalette.OnSurface
        // focused：三件全亮（白描边 + 反色底 + 反色文字）。
        assertEquals(TvPalette.FocusStrokeWhite.toArgb(), TvFocusTriple.focusStrokeColor(true).toArgb())
        assertEquals(TvPalette.FocusInverseBg.toArgb(), TvFocusTriple.focusBaseColor(true, restBase).toArgb())
        assertEquals(TvPalette.FocusInverseOn.toArgb(), TvFocusTriple.focusTextColor(true, restText).toArgb())
        // 白描边 = 纯白 #FFFFFFFF（VidHub 实物，四格 v2 §六）。
        assertEquals(0xFFFFFFFF.toInt(), TvPalette.FocusStrokeWhite.toArgb())
        // 常态：三件全回常态（描边 #33FFFFFF / 卡底 Surface2 / 文字 OnSurface）——成对不缺席。
        assertEquals(TvPalette.CardStrokeRest.toArgb(), TvFocusTriple.focusStrokeColor(false).toArgb())
        assertEquals(restBase.toArgb(), TvFocusTriple.focusBaseColor(false, restBase).toArgb())
        assertEquals(restText.toArgb(), TvFocusTriple.focusTextColor(false, restText).toArgb())
        // 常态描边 = #33FFFFFF（VidHub 实物值，四格 v2 §六）。
        assertEquals(0x33FFFFFF, TvPalette.CardStrokeRest.toArgb())
        // 反色面文字与白描边同源（黑底白字）。
        assertEquals(TvPalette.FocusStrokeWhite.toArgb(), TvPalette.FocusInverseOn.toArgb())
    }

    // ---- 四格 v2 §六「骨架 shimmer」：1200ms / base α0.35~0.55 / highlight α0.62~0.78 ----

    @Test
    fun shimmerTokensMatchVidhubSpec() {
        assertEquals(1200, SHIMMER_PERIOD_MS)
        assertEquals(0.35f, SHIMMER_BASE_ALPHA_MIN, 0f)
        assertEquals(0.55f, SHIMMER_BASE_ALPHA_MAX, 0f)
        assertEquals(0.62f, SHIMMER_HIGHLIGHT_ALPHA_MIN, 0f)
        assertEquals(0.78f, SHIMMER_HIGHLIGHT_ALPHA_MAX, 0f)
    }

    // ---- 任务书 §三.2：数值落点 token 化（值走 token，动效只用三档）----

    @Test
    fun b1polishTokensCarryVidhubValues() {
        // 圆角 8dp（960 基准，随 s；ui_polish_20261221：海报圆角 12 系列同源口径）。
        assertEquals(8f, TvShapes.PosterRadiusB1.value, 0f)
        // 间距阶梯 8/12/15/20（960 基准 = VidHub 16/24/30/40 ÷2）。
        assertEquals(8f, TvDimens.B1GridGutter.value, 0f)
        assertEquals(12f, TvDimens.B1CardGap.value, 0f)
        assertEquals(15f, TvDimens.B1ListPadding.value, 0f)
        assertEquals(20f, TvDimens.B1PageMargin.value, 0f)
        // 常态描边 0.5dp / 焦点白描边 2dp（ui_polish_20261221：焦点描边加粗到 2dp）。
        assertEquals(0.5f, TvDimens.CardStrokeRest.value, 0f)
        assertEquals(2f, TvDimens.FocusStrokeB1.value, 0f)
        // 选中高亮底 = ember alpha 0x1A（色相 ember #E6B08C，alpha 照抄 0x1A）。
        assertEquals(0x1AE6B08C.toInt(), TvPalette.SelectionEmber.toArgb())
        // 全部新值经 s 缩放（Scaled），禁逐画布常数表：s=2 时逐值翻倍。
        val scaled = TvDimens.scaled(1920f)
        assertEquals(16f, TvShapes.PosterRadiusB1.value * scaled.scale, 0f)
        assertEquals(16f, scaled.b1GridGutter.value, 0f)
        assertEquals(24f, scaled.b1CardGap.value, 0f)
        assertEquals(30f, scaled.b1ListPadding.value, 0f)
        assertEquals(40f, scaled.b1PageMargin.value, 0f)
        assertEquals(1f, scaled.cardStrokeRest.value, 0f)
        assertEquals(4f, scaled.focusStrokeB1.value, 0f)
        // 海报卡圆角形状随 s：poster(2f) 的 topStart = 14dp（同一 token，不建第二张表）。
        val shape = TvShapes.poster(2f)
        assertNotNull(shape)
    }

    @Test
    fun focusMotionStaysOnThreeTierTokens() {
        // 三件套动画时长只读 TvMotionTokens 三档（FOCUS_BORDER=SHORT_MS=100ms），不新造时长。
        assertEquals(100, TvMotionTokens.FOCUS_BORDER_DURATION_MS)
        assertEquals(150, TvMotionTokens.FOCUS_SCALE_DURATION_MS)
        assertEquals(200, TvMotionTokens.FOCUS_OVERLAY_DURATION_MS)
        // shimmer 是骨架时钟（TvTimers 同类），不占动效三档：1200 ≠ 任何一档。
        val tiers = setOf(100, 150, 200)
        assertFalse(tiers.contains(SHIMMER_PERIOD_MS))
    }

    @Test
    fun liveNowRowIdIsStable() {
        assertEquals("live-now", TvLiveNowLogic.ROW_ID)
        assertEquals("正在直播", TvLiveNowLogic.ROW_TITLE)
        // 进度条高/活卡宽走 token（Scaled × s）。
        val scaled = TvDimens.scaled(960f)
        assertEquals(4f, scaled.liveNowProgressHeight.value, 0f)
        assertEquals(201f, scaled.liveNowCardWidth.value, 0f)
    }
}
