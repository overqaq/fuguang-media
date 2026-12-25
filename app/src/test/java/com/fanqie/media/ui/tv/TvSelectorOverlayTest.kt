package com.fanqie.media.ui.tv

import com.fanqie.media.vod.Episode
import com.fanqie.media.vod.LineRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * b2vid_ 融合独家③/②：唯一叠层组件 [TvSelectorOverlay] 的三数据源参数化 + 信号条无数据隐藏。
 *
 * 判据（taskbook 验收③「新增：叠层三数据源参数化用例、信号条无数据隐藏用例」）：
 * - 频道 / 选集 / 线路三种数据源喂进**同一个** Row 产出器，行语义（徽标/主标/高亮）各自正确；
 * - 信号条只消费既有下发/实测字段，无数据 = null = 整条不显示（禁灰条装样子）。
 */
class TvSelectorOverlayTest {

    // ---- 三数据源参数化（独家③：一个组件，三种数据源） ----

    @Test
    fun channelRowsCarryNumberBadgeNameLabelAndHighlight() {
        val channels = List(3) {
            TvLiveChannel(
                id = "ch-$it",
                name = "频道$it",
                group = "央视",
                logo = null,
                latencyMs = 100L + it,
                status = TvLiveStatus.Alive,
                number = 10 + it,
            )
        }
        val rows = TvSelectorOverlayLogic.channelRows(channels, highlightIndex = 1)
        assertEquals(3, rows.size)
        assertEquals("10", rows[0].badge)
        assertEquals("频道1", rows[1].label)
        // 高亮 = 唯一一行（换台游标语义：移高亮，不即时生效）。
        assertEquals(listOf(false, true, false), rows.map { it.highlighted })
        // 频道行没有信号条（直播侧不显示，无数据）。
        assertNull(rows[0].signalBars)
    }

    @Test
    fun episodeRowsCarryIndexBadgeEpisodeLabelAndHighlight() {
        val episodes = List(4) { episode(it + 1) }
        val rows = TvSelectorOverlayLogic.episodeRows(episodes, highlightIndex = 3)
        assertEquals(4, rows.size)
        // 徽标 = 集号，主标 = 既有 episodeLabel 口径（与选集卡同一份 label 逻辑）。
        assertEquals("1", rows[0].badge)
        assertEquals(TvDetailLogic.episodeLabel(episodes[0]), rows[0].label)
        assertEquals(listOf(false, false, false, true), rows.map { it.highlighted })
        // 行 key 稳定且唯一（LazyColumn itemsIndexed key 纪律）。
        assertEquals(rows.map { it.key }.distinct().size, rows.size)
    }

    @Test
    fun lineRowsCarryOrdinalBadgeNameCountLabelAndSignal() {
        val lines = listOf(
            TvDetailLineRow(lineName = "线路一", episodeCount = 46, healthScore = 0.9f, latencyMs = null),            TvDetailLineRow(lineName = null, episodeCount = 12, healthScore = null, latencyMs = 120L),
            TvDetailLineRow(lineName = "线路三", episodeCount = 3, healthScore = null, latencyMs = null),
        )
        val rows = TvSelectorOverlayLogic.lineRows(lines, highlightIndex = 0)
        assertEquals(3, rows.size)
        // 徽标 = 1 基序号；主标 = `线名 · 共 N 集`（既有 lineLabel 口径）。
        assertEquals("1", rows[0].badge)
        assertEquals(TvDetailLogic.lineLabel("线路一", 1, 46), rows[0].label)
        assertEquals("线路一 · 共 46 集", rows[0].label)
        // 线名缺失回落 线路N，不渲染 "null"。
        assertEquals("线路2 · 共 12 集", rows[1].label)
        assertEquals(listOf(true, false, false), rows.map { it.highlighted })
        // 信号条：健康分优先，回落本机实测延迟；两者皆无 = null（第三行整条不显示）。
        assertEquals(5, rows[0].signalBars)
        assertEquals(5, rows[1].signalBars)
        assertNull(rows[2].signalBars)
    }

    // ---- 信号条（独家②：既有字段分档，无数据 = 隐藏） ----

    @Test
    fun signalBarsHiddenWithoutDataNeverGrayDummy() {
        // 无数据 = null = 隐藏（「有就有没有就没有」硬判据，禁 0 格灰条占位）。
        assertNull(TvSelectorOverlayLogic.signalFromLatency(null))
        assertNull(TvSelectorOverlayLogic.signalFromLatency(0L))
        assertNull(TvSelectorOverlayLogic.signalFromLatency(-1L))
        assertNull(TvSelectorOverlayLogic.signalFromHealth(null))
        assertNull(TvSelectorOverlayLogic.signalFromHealth(0f))
        assertNull(TvSelectorOverlayLogic.signalFromHealth(-0.5f))
        assertNull(TvSelectorOverlayLogic.signalFromHealth(Float.NaN))
    }

    @Test
    fun signalBarsBandTheExistingLatencyAndHealthFields() {
        val slow = TvLiveCatalogLogic.SLOW_LATENCY_MS
        // 延迟档：既有 SLOW_LATENCY_MS 阈值分档（快=满格 / 中=半格 / 慢=1格）。
        assertEquals(5, TvSelectorOverlayLogic.signalFromLatency(slow - 1))
        assertEquals(3, TvSelectorOverlayLogic.signalFromLatency(slow))
        assertEquals(3, TvSelectorOverlayLogic.signalFromLatency(slow * 2 - 1))
        assertEquals(1, TvSelectorOverlayLogic.signalFromLatency(slow * 2))
        assertEquals(1, TvSelectorOverlayLogic.signalFromLatency(9_999L))
        // 健康分档：5 格制，每格带宽 1/5（派生值），钳制 [1,5]：≥0.8 满格（1.0 闭界）…>0 一格。
        assertEquals(5, TvSelectorOverlayLogic.signalFromHealth(1f))
        assertEquals(5, TvSelectorOverlayLogic.signalFromHealth(0.9f))
        assertEquals(5, TvSelectorOverlayLogic.signalFromHealth(0.8f))
        assertEquals(4, TvSelectorOverlayLogic.signalFromHealth(0.7f))
        assertEquals(3, TvSelectorOverlayLogic.signalFromHealth(0.5f))
        assertEquals(2, TvSelectorOverlayLogic.signalFromHealth(0.3f))
        assertEquals(1, TvSelectorOverlayLogic.signalFromHealth(0.1f))
        assertNotNull(TvSelectorOverlayLogic.signalFromHealth(0.01f))
        // 格数上限 = SIGNAL_MAX_BARS（5 格制，不越界）。
        val bars = TvSelectorOverlayLogic.signalFromHealth(2f)
        assertNotNull(bars)
        assertEquals(true, bars!! in 1..TvSelectorOverlayLogic.SIGNAL_MAX_BARS)
    }

    // ---- 选线入口只在多线路内容出现（无数据不显示） ----

    @Test
    fun lineActionAppearsOnlyForMultiLineContent() {
        // 单线路（含无线路数据）：动作行没有选线槽（播放 + 收藏 + 可选展开简介）。
        assertEquals(3, TvDetailFocusPath.actionCount(introExpandable = true, multiLine = false))
        assertEquals(2, TvDetailFocusPath.actionCount(introExpandable = false, multiLine = false))
        assertEquals(4, TvDetailFocusPath.actionCount(introExpandable = true, multiLine = true))
        assertEquals(3, TvDetailFocusPath.actionCount(introExpandable = false, multiLine = true))
        val single = TvDetailLoadResult.Ready(
            content(
                episodeCount = 4,
                intro = "霓虹之下，刑警与黑帮的二十年缠斗。".repeat(6),
                lines = listOf(line("线路一", 4, 0.9f)),
            ),
        )
        // 单线路内容的 rows：动作行仍 3 格（播放 + 展开简介 + 收藏，无选线槽）。
        assertEquals(3, TvDetailFocusPath.rows(single, columns = 6).first())
        val multi = TvDetailLoadResult.Ready(
            content(
                episodeCount = 4,
                intro = "霓虹之下，刑警与黑帮的二十年缠斗。".repeat(6),
                lines = listOf(line("线路一", 4, 0.9f), line("线路二", 4, 0.4f)),
            ),
        )
        assertEquals(4, TvDetailFocusPath.rows(multi, columns = 6).first())
        assertEquals(2, TvDetailFocusPath.ACTION_LINE_INDEX)
    }

    // ---- fixtures ----

    private fun content(
        episodeCount: Int,
        lines: List<TvDetailLineRow>,
        intro: String? = null,
    ): TvDetailContent =
        TvDetailContent(
            request = TvDetailRequest(
                stableKey = "demo",
                title = "示例剧集",
                mediaType = com.fanqie.media.vod.MediaType.TV,
                year = 2023,
                region = "中国大陆",
                genres = listOf("剧情"),
            ),
            title = "示例剧集",
            mediaType = com.fanqie.media.vod.MediaType.TV,
            year = 2023,
            region = "中国大陆",
            genres = listOf("剧情"),
            intro = intro,
            cover = null,
            sources = emptyList(),
            selectedSourceId = null,
            episodes = List(episodeCount) { episode(it + 1) },
            related = emptyList(),
            lines = lines,
        )

    private fun line(name: String, episodeCount: Int, health: Float): TvDetailLineRow =
        TvDetailLineRow(
            lineName = name,
            episodeCount = episodeCount,
            healthScore = health,
            latencyMs = null,
        )

    private fun episode(index: Int): Episode = Episode(
        stableKey = "ep-$index",
        index = index,
        name = "第 $index 集",
        playUrl = "https://cdn.example.com/ep-$index.m3u8",
        lineRef = LineRef(sourceId = "src-modu", lineName = "线路一"),
    )
}
