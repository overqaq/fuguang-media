package com.fanqie.media.ui.tv

import com.fanqie.media.vod.Episode
import com.fanqie.media.vod.LineRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P0 三端能力对齐（电视端点播）：详情页换源/选线真实生效 + 播放器手动换源 + 自动连播。
 * 全部跑纯逻辑，不依赖设备/网络。
 */
class TvSyncP0Test {

    private fun ep(sourceId: String, index: Int): Episode = Episode(
        stableKey = "$sourceId-$index",
        index = index,
        name = "第 $index 集",
        playUrl = "https://cdn.example.com/$sourceId-$index.m3u8",
        lineRef = LineRef(sourceId = sourceId, lineName = "线路一"),
    )

    private fun line(name: String, vararg eps: Episode): TvDetailLineRow =
        TvDetailLineRow(
            lineName = name,
            episodeCount = eps.size,
            healthScore = null,
            latencyMs = null,
            episodes = eps.toList(),
        )

    private fun detail(
        sources: List<TvDetailSourceRow>,
        selectedSourceId: String?,
        episodes: List<Episode>,
        lines: List<TvDetailLineRow> = emptyList(),
        selectedLineIndex: Int = 0,
        sourceLines: Map<String, List<TvDetailLineRow>> = emptyMap(),
    ): TvDetailContent = TvDetailContent(
        request = TvDetailRequest(
            stableKey = "demo",
            title = "示例剧集",
            mediaType = com.fanqie.media.vod.MediaType.TV,
        ),
        title = "示例剧集",
        mediaType = com.fanqie.media.vod.MediaType.TV,
        year = 2023,
        region = "中国大陆",
        genres = listOf("剧情"),
        intro = null,
        cover = null,
        sources = sources,
        selectedSourceId = selectedSourceId,
        episodes = episodes,
        related = emptyList(),
        lines = lines,
        selectedLineIndex = selectedLineIndex,
        sourceLines = sourceLines,
    )

    // ---- 详情页换源/选线真实生效 ----

    @Test
    fun detailSwitchSourceSwapsLinesAndEpisodes() {
        val s1Eps = listOf(ep("s1", 1), ep("s1", 2))
        val s2Eps = listOf(ep("s2", 1), ep("s2", 2), ep("s2", 3))
        val s1Lines = listOf(line("线路一", s1Eps[0], s1Eps[1]))
        val s2Lines = listOf(line("线路A", s2Eps[0], s2Eps[1], s2Eps[2]))
        val content = detail(
            sources = listOf(
                TvDetailSourceRow("s1", "源一", 2, null),
                TvDetailSourceRow("s2", "源二", 3, null),
            ),
            selectedSourceId = "s1",
            episodes = s1Eps,
            lines = s1Lines,
            sourceLines = mapOf("s1" to s1Lines, "s2" to s2Lines),
        )
        val targets = TvDetailSwitchLogic.targets(content)
        assertEquals(
            listOf(
                TvDetailSwitchTarget.Source("s1"),
                TvDetailSwitchTarget.Source("s2"),
            ),
            targets,
        )
        assertTrue(TvDetailSwitchLogic.canSwitch(content))
        assertEquals(0, TvDetailSwitchLogic.initialIndex(content, targets))

        val switched = TvDetailSwitchLogic.apply(content, targets[1])
        assertEquals("s2", switched?.selectedSourceId)
        assertEquals(s2Eps, switched?.episodes)
        assertEquals(s2Lines, switched?.lines)
        assertEquals(0, switched?.selectedLineIndex)
        // 再选回源一也成立（幂等，不发请求）。
        val back = TvDetailSwitchLogic.apply(switched!!, targets[0])
        assertEquals("s1", back?.selectedSourceId)
        assertEquals(s1Eps, back?.episodes)
    }

    @Test
    fun detailSwitchLineSwapsEpisodesWithinSameSource() {
        val epA = listOf(ep("s1", 1), ep("s2", 2))
        val epB = listOf(ep("s1", 10), ep("s1", 11), ep("s1", 12))
        val content = detail(
            sources = listOf(TvDetailSourceRow("s1", "源一", 5, null)),
            selectedSourceId = "s1",
            episodes = epA,
            lines = listOf(line("线路一", *epA.toTypedArray()), line("线路二", *epB.toTypedArray())),
        )
        val targets = TvDetailSwitchLogic.targets(content)
        assertEquals(
            listOf(
                TvDetailSwitchTarget.Line(0),
                TvDetailSwitchTarget.Line(1),
            ),
            targets,
        )
        assertEquals(0, TvDetailSwitchLogic.initialIndex(content, targets))
        val switched = TvDetailSwitchLogic.apply(content, targets[1])
        assertEquals("s1", switched?.selectedSourceId)
        assertEquals(1, switched?.selectedLineIndex)
        assertEquals(epB, switched?.episodes)
    }

    @Test
    fun detailSingleSourceSingleLineHasNoSwitchEntry() {
        val eps = listOf(ep("s1", 1))
        val content = detail(
            sources = listOf(TvDetailSourceRow("s1", "源一", 1, null)),
            selectedSourceId = "s1",
            episodes = eps,
            lines = listOf(line("线路一", eps[0])),
        )
        assertFalse(TvDetailSwitchLogic.canSwitch(content))
        assertFalse(TvDetailSwitchLogic.canSwitch(null))
        assertEquals(
            2,
            TvDetailFocusPath.actionCount(false, TvDetailSwitchLogic.canSwitch(content)),
        )
    }

    // ---- 播放器手动换源：展开可播线路、保留集号 ----

    @Test
    fun playSourcePlanCyclesSourcesAndKeepsEpisodeIndex() {
        val s1Eps = listOf(ep("s1", 1), ep("s1", 2))
        val s2Eps = listOf(ep("s2", 1), ep("s2", 2), ep("s2", 3))
        val s1Lines = listOf(line("线路一", *s1Eps.toTypedArray()))
        val s2Lines = listOf(line("线路A", *s2Eps.toTypedArray()))
        val content = detail(
            sources = listOf(
                TvDetailSourceRow("s1", "源一", 2, null),
                TvDetailSourceRow("s2", "源二", 3, null),
            ),
            selectedSourceId = "s1",
            episodes = s1Eps,
            lines = s1Lines,
            sourceLines = mapOf("s1" to s1Lines, "s2" to s2Lines),
        )
        val tracks = TvPlaySourcePlan.tracks(content)
        assertEquals(listOf("s1", "s2"), tracks.map { it.sourceId })
        assertEquals(0, TvPlaySourcePlan.currentIndex(tracks, content))
        val next = TvPlaySourcePlan.next(content, tracks)
        assertEquals("s2", next?.sourceId)
        assertEquals("源二", next?.sourceLabel)
        // 同集号保留：第 2 集在源二存在。
        val episode = TvPlaySourcePlan.episodeFor(next!!, 2)
        assertEquals("s2", episode?.lineRef?.sourceId)
        assertEquals(2, episode?.index)
        // 目标源没有该集号时落到第一集。
        assertEquals(1, TvPlaySourcePlan.episodeFor(next, 9)?.index)

        val switched = TvPlaySourcePlan.apply(content, next)
        assertEquals("s2", switched.selectedSourceId)
        assertEquals(s2Eps, switched.episodes)
        assertEquals(s2Lines, switched.lines)
        assertEquals(1, TvPlaySourcePlan.currentIndex(tracks, switched))
        // 再换一路回到源一（环形）。
        assertEquals("s1", TvPlaySourcePlan.next(switched, tracks)?.sourceId)
    }

    @Test
    fun playSourcePlanCyclesLinesWithinOneSource() {
        val epA = listOf(ep("s1", 1))
        val epB = listOf(ep("s1", 2), ep("s1", 3))
        val lines = listOf(
            line("线路一", *epA.toTypedArray()),
            line("线路二", *epB.toTypedArray()),
        )
        val content = detail(
            sources = listOf(TvDetailSourceRow("s1", "源一", 3, null)),
            selectedSourceId = "s1",
            episodes = epA,
            lines = lines,
            sourceLines = mapOf("s1" to lines),
        )
        val tracks = TvPlaySourcePlan.tracks(content)
        assertEquals(2, tracks.size)
        val next = TvPlaySourcePlan.next(content, tracks)
        assertEquals(1, next?.lineIndex)
        assertEquals(epB, next?.episodes)
        val switched = TvPlaySourcePlan.apply(content, next!!)
        assertEquals(1, switched.selectedLineIndex)
        assertEquals(epB, switched.episodes)
        assertEquals(0, TvPlaySourcePlan.next(switched, tracks)?.lineIndex)
    }

    @Test
    fun playSourcePlanIgnoresUnresolvedSourceWithoutEpisodes() {
        // 只有当前源带回线路（旧夹具/其余源无剧集）时，不画只能空转的换源键。
        val eps = listOf(ep("s1", 1))
        val content = detail(
            sources = listOf(
                TvDetailSourceRow("s1", "源一", 1, null),
                TvDetailSourceRow("s2", "源二", 0, null),
            ),
            selectedSourceId = "s1",
            episodes = eps,
            lines = listOf(line("线路一", eps[0])),
            sourceLines = mapOf("s1" to listOf(line("线路一", eps[0]))),
        )
        val tracks = TvPlaySourcePlan.tracks(content)
        assertEquals(1, tracks.size)
        assertNull(TvPlaySourcePlan.next(content, tracks))
    }

    @Test
    fun controlsShowAutoNextAndSwitchSourceOnlyWhenAvailable() {
        val episodes = listOf(TvPlayerEpisode(1, "第 1 集"), TvPlayerEpisode(2, "第 2 集"))
        val plain = TvPlayerUiState(visible = true, episodes = episodes)
        assertEquals(
            listOf(
                TvPlayerControl.Progress,
                TvPlayerControl.Previous,
                TvPlayerControl.PlayPause,
                TvPlayerControl.Next,
                TvPlayerControl.Episodes,
                TvPlayerControl.AutoNext,
                TvPlayerControl.Speed,
            ),
            controlsFor(plain),
        )
        val switchable = plain.copy(canSwitchSource = true)
        val controls = controlsFor(switchable)
        assertTrue(controls.contains(TvPlayerControl.SwitchSource))
        assertTrue(
            controls.indexOf(TvPlayerControl.SwitchSource) < controls.indexOf(TvPlayerControl.Speed),
        )
        // 无选集仍不出现自动连播/上下集。
        val noEpisodes = TvPlayerUiState(visible = true, canSwitchSource = false)
        assertEquals(
            listOf(TvPlayerControl.Progress, TvPlayerControl.PlayPause, TvPlayerControl.Speed),
            controlsFor(noEpisodes),
        )
    }

    // ---- 自动连播：与手机同一套片尾判定 ----

    @Test
    fun autoNextTriggersAtEpisodeEndOnlyWhenNextExistsAndEnabled() {
        val episodes = listOf(
            TvPlayerEpisode(1, "第 1 集"),
            TvPlayerEpisode(2, "第 2 集"),
            TvPlayerEpisode(3, "第 3 集"),
        )
        assertEquals(2, TvAutoNextLogic.nextIndex(episodes, 1))
        assertNull(TvAutoNextLogic.nextIndex(episodes, 3))

        // 600s 时长，片尾容差 5s：595s 算看完。
        assertTrue(
            TvAutoNextLogic.shouldTrigger(
                enabled = true,
                episodes = episodes,
                current = 1,
                positionMs = 595_000L,
                durationMs = 600_000L,
            ),
        )
        assertFalse(
            TvAutoNextLogic.shouldTrigger(
                enabled = true,
                episodes = episodes,
                current = 1,
                positionMs = 500_000L,
                durationMs = 600_000L,
            ),
        )
        // 最后一集不接；开关关闭不接；时长未知不猜。
        assertFalse(
            TvAutoNextLogic.shouldTrigger(
                enabled = true,
                episodes = episodes,
                current = 3,
                positionMs = 600_000L,
                durationMs = 600_000L,
            ),
        )
        assertFalse(
            TvAutoNextLogic.shouldTrigger(
                enabled = false,
                episodes = episodes,
                current = 1,
                positionMs = 600_000L,
                durationMs = 600_000L,
            ),
        )
        assertFalse(
            TvAutoNextLogic.shouldTrigger(
                enabled = true,
                episodes = episodes,
                current = 1,
                positionMs = 0L,
                durationMs = 0L,
            ),
        )
        assertEquals(
            "第 2 集 · 5 秒后自动播放",
            TvPlayerCopy.autoNextLine("第 2 集", 5),
        )
        assertEquals(TvAutoNextLogic.POLL_MS, 5_000L)
        assertEquals(TvAutoNextLogic.FAST_POLL_MS, 1_000L)
    }

    @Test
    fun switchRowsCombineSourcesThenCurrentLinesWithHighlightAndPlaying() {
        val s1Eps = listOf(ep("s1", 1))
        val s1Lines = listOf(
            line("线路一", *s1Eps.toTypedArray()),
            line("线路二", ep("s1", 2)),
        )
        val s2Eps = listOf(ep("s2", 1))
        val s2Lines = listOf(line("线路A", *s2Eps.toTypedArray()))
        val content = detail(
            sources = listOf(
                TvDetailSourceRow("s1", "源一", 2, null),
                TvDetailSourceRow("s2", "源二", 1, null),
            ),
            selectedSourceId = "s1",
            episodes = s1Eps,
            lines = s1Lines,
            sourceLines = mapOf("s1" to s1Lines, "s2" to s2Lines),
        )
        val targets = TvDetailSwitchLogic.targets(content)
        assertEquals(4, targets.size)
        val rows = TvSelectorOverlayLogic.switchRows(
            content = content,
            targets = targets,
            highlightIndex = 1,
        )
        assertEquals(
            listOf("sel-src-s1", "sel-src-s2", "sel-line-0", "sel-line-1"),
            rows.map { it.key },
        )
        assertEquals(listOf("1", "2", "1", "2"), rows.map { it.badge })
        assertEquals(
            listOf(false, true, false, false),
            rows.map { it.highlighted },
        )
        // 正在播 = 当前选中源 + 当前线路（各一处）。
        assertEquals(listOf(true, false, true, false), rows.map { it.playing })
        assertEquals("源一", rows[0].label)
        assertEquals("源二", rows[1].label)
    }
}
