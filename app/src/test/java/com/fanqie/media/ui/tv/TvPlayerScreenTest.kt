package com.fanqie.media.ui.tv

import androidx.compose.ui.unit.dp
import com.fanqie.media.ui.theme.DesignTokens
import com.fanqie.media.ui.theme.TvDimens
import com.fanqie.media.iptv.SwitchCoverPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S-A5 phase two P4 structure-first gate.
 *
 * JVM tests on purpose: geometry, BACK layering, the switch-cover contract and the drawer column
 * count are pure functions, so the gate does not need a device. Every assertion names the taskbook
 * line / token it protects.
 */
class TvPlayerScreenTest {

    // ---- 几何：全屏口径（不扣左轨），单一因子 s = 画布宽 / 960 ----

    @Test
    fun playerGeometryIsFullScreenCaliberAt960() {
        val geometry = geometry(960f, 540f)

        assertEquals(1f, geometry.scale, 0f)
        // 安全区 58/28 × s
        assertEquals(58f, geometry.safeHorizontal.value, 0f)
        assertEquals(28f, geometry.safeVertical.value, 0f)
        // 全屏口径：960 − 58×2 = 844，**不扣** 64 左轨 + 16 轨隔（那是三张浏览屏的 764）。
        assertEquals(844f, geometry.contentWidth.value, 0.01f)
        assertEquals(960f, (geometry.contentWidth + geometry.safeHorizontal * 2).value, 0.01f)
        // 控制条：底距 58×s、高 48×s、焦点靶 48×s、内边距 24×s、间距 12×s
        assertEquals(58f, geometry.bottomSafeInset.value, 0f)
        assertEquals(48f, geometry.controlHeight.value, 0f)
        assertEquals(48f, geometry.controlMinSize.value, 0f)
        assertEquals(24f, geometry.controlPadding.value, 0f)
        assertEquals(12f, geometry.controlGap.value, 0f)
        // 进度杆：常态 4×s = space.xs，焦点态 6×s = 4 + 2 描边
        assertEquals(4f, geometry.progressHeight.value, 0f)
        assertEquals(6f, geometry.progressFocusedHeight.value, 0f)
        assertEquals(TvDimens.SpaceXs.value, geometry.progressHeight.value, 0f)
        assertEquals(
            TvDimens.SpaceXs.value + TvDimens.FocusRingWidth.value,
            geometry.progressFocusedHeight.value,
            0f,
        )
        // 间距档
        assertEquals(16f, geometry.gutter.value, 0f)
        assertEquals(24f, geometry.sectionGap.value, 0f)
        // 选集抽屉：6 列（G17 唯一常量），格宽 (844 − 16×5)/6 = 127.33，格高 16:9 = 71.63
        assertEquals(6, TvDimens.EpisodeColumns)
        assertEquals(TvDimens.EpisodeColumns, geometry.episodeColumns)
        assertEquals(127.33f, geometry.episodeWidth.value, 0.02f)
        assertEquals(71.63f, geometry.episodeHeight.value, 0.02f)
        assertEquals(844f, geometry.episodeRowWidth.value, 0.02f)
        assertEquals(
            844f,
            (geometry.episodeWidth * 6 + geometry.gutter * 5).value,
            0.02f,
        )
        // 每一格都高于 48×s 的焦点靶
        assertTrue(geometry.episodeHeight >= geometry.drawerMinHeight)
        assertTrue(geometry.controlHeight.value >= 48f)
    }

    @Test
    fun playerGeometryScalesByFourThirdsAt1280() {
        val geometry = geometry(1280f, 720f)

        assertEquals(1280f / 960f, geometry.scale, 0.0001f)
        // 安全区 77.33/37.33、内容宽 1280 − 2×77.33 = 1125.33（全屏口径，不扣左轨）
        assertEquals(77.33f, geometry.safeHorizontal.value, 0.02f)
        assertEquals(37.33f, geometry.safeVertical.value, 0.02f)
        assertEquals(1125.33f, geometry.contentWidth.value, 0.02f)
        // 控制条 48→64、内边距 24→32、间距 12→16
        assertEquals(64f, geometry.controlHeight.value, 0f)
        assertEquals(64f, geometry.controlMinSize.value, 0f)
        assertEquals(32f, geometry.controlPadding.value, 0f)
        assertEquals(16f, geometry.controlGap.value, 0f)
        assertEquals(77.33f, geometry.bottomSafeInset.value, 0.02f)
        // 进度杆 4→5.33，焦点态 6→8
        assertEquals(5.33f, geometry.progressHeight.value, 0.02f)
        assertEquals(8f, geometry.progressFocusedHeight.value, 0.02f)
        // 选集：6 列不变，格宽 (1125.33 − 5×21.33)/6 = 169.78，格高 95.5
        assertEquals(6, geometry.episodeColumns)
        assertEquals(21.33f, geometry.gutter.value, 0.02f)
        assertEquals(169.78f, geometry.episodeWidth.value, 0.05f)
        assertEquals(95.5f, geometry.episodeHeight.value, 0.05f)
        assertEquals(1125.33f, geometry.episodeRowWidth.value, 0.05f)
        assertTrue(geometry.episodeHeight >= geometry.drawerMinHeight)
        // 1/3 的画布差必须逐项体现在同一个因子上（抓漏乘）
        assertEquals(
            geometry.controlHeight.value / geometry.progressHeight.value,
            48f / 4f,
            0.0001f,
        )
    }

    @Test
    fun playerGeometryGrowsMonotonicallyBetweenCanvases() {
        val at960 = geometry(960f, 540f)
        val at1280 = geometry(1280f, 720f)
        listOf(
            at960.contentWidth to at1280.contentWidth,
            at960.controlHeight to at1280.controlHeight,
            at960.progressHeight to at1280.progressHeight,
            at960.progressFocusedHeight to at1280.progressFocusedHeight,
            at960.episodeWidth to at1280.episodeWidth,
            at960.episodeHeight to at1280.episodeHeight,
        ).forEach { (small, large) ->
            assertTrue("$small !< $large", small.value < large.value)
        }
    }

    // ---- BACK 三层：覆盖层 → 播放页 → Activity ----

    @Test
    fun backPopsControlsThenPlayerThenActivity() {
        var state = TvPlayerUiState(
            visible = true,
            phase = TvPlayerPhase.Playing,
            controlsVisible = true,
            drawerOpen = false,
        )
        assertEquals(
            listOf(
                TvPlayerBack.LAYER_CONTROLS,
                TvPlayerBack.LAYER_PLAYER,
                TvPlayerBack.LAYER_ACTIVITY,
            ),
            TvPlayerBack.layers(state),
        )

        // 第一层：覆盖层（控制条）—— 播放页仍在。
        val first = TvPlayerBack.next(state)
        assertEquals(TvPlayerBackAction.HideControls, first)
        state = TvPlayerBack.after(state, first)
        assertTrue("第一层 BACK 后播放页必须还在", state.visible)
        assertFalse(state.controlsVisible)

        // 第二层：退出播放回详情。
        val second = TvPlayerBack.next(state)
        assertEquals(TvPlayerBackAction.ExitPlayer, second)
        state = TvPlayerBack.after(state, second)
        assertFalse("第二层 BACK 后播放页关闭（回详情）", state.visible)
        assertFalse(state.controlsVisible)
        assertFalse(state.drawerOpen)

        // 第三层：播放页已关，再按交还给 Activity（宿主 callback）。
        assertEquals(TvPlayerBackAction.ExitActivity, TvPlayerBack.next(state))
        assertEquals(TvPlayerBack.LAYER_ACTIVITY, TvPlayerBack.topLayer(state))
        assertEquals(
            TvPlayerBackAction.ExitActivity,
            TvPlayerBack.next(TvPlayerBack.after(state, TvPlayerBackAction.ExitActivity)),
        )
    }

    @Test
    fun backPopsDrawerBeforeControls() {
        var state = TvPlayerUiState(
            visible = true,
            phase = TvPlayerPhase.Playing,
            controlsVisible = true,
            drawerOpen = true,
        )
        assertEquals(
            listOf(
                TvPlayerBack.LAYER_DRAWER,
                TvPlayerBack.LAYER_CONTROLS,
                TvPlayerBack.LAYER_PLAYER,
                TvPlayerBack.LAYER_ACTIVITY,
            ),
            TvPlayerBack.layers(state),
        )

        val order = buildList {
            repeat(4) {
                val action = TvPlayerBack.next(state)
                add(action)
                state = TvPlayerBack.after(state, action)
            }
        }
        assertEquals(
            listOf(
                TvPlayerBackAction.CloseDrawer,
                TvPlayerBackAction.HideControls,
                TvPlayerBackAction.ExitPlayer,
                TvPlayerBackAction.ExitActivity,
            ),
            order,
        )
        assertFalse(state.visible)
    }

    @Test
    fun backOnHiddenPlayerGoesStraightToActivity() {
        val state = TvPlayerUiState(visible = false, controlsVisible = false, drawerOpen = false)
        assertEquals(TvPlayerBackAction.ExitActivity, TvPlayerBack.next(state))
        assertEquals(listOf(TvPlayerBack.LAYER_ACTIVITY), TvPlayerBack.layers(state))
    }

    // ---- 第三处 G22 空态（播放器错误/无源） ----

    @Test
    fun playerEmptyStateUsesTheOneG22Copy() {
        assertEquals("暂无节目单", TvLiveCopy.NO_EPG)
        assertEquals(TvLiveCopy.NO_EPG, TvPlayerCopy.NO_EPG)

        val error = TvPlayerUiState(
            visible = true,
            phase = TvPlayerPhase.Error,
            error = "403 Forbidden",
        )
        assertTrue(error.emptyVisible)
        assertEquals("403 Forbidden", TvPlayerCopy.emptyDetail(error.phase, error.error))

        val noSource = TvPlayerUiState(visible = true, phase = TvPlayerPhase.NoSource)
        assertTrue(noSource.emptyVisible)
        assertEquals(TvPlayerCopy.NO_SOURCE_TITLE, TvPlayerCopy.emptyDetail(noSource.phase, null))

        // 正常播放时不能显示空态行（G22 只在无源/错误时出现）。
        val playing = TvPlayerUiState(visible = true, phase = TvPlayerPhase.Playing)
        assertFalse(playing.emptyVisible)
        // 播放页关闭后也不画空态（回详情）。
        assertFalse(error.copy(visible = false).emptyVisible)
    }

    // ---- 换源转场：直接消费 smooth-a-perf ②⑧ 正典（TV 侧无第二份实现） ----

    @Test
    fun switchCoverContractMatchesSmoothALine() {
        // 200ms 只有一处：smooth-a-perf 定稿的 DesignTokens.Motion.SWITCH_FADE_MS。
        assertEquals(200, DesignTokens.Motion.SWITCH_FADE_MS)
        assertTrue(SwitchCoverPolicy.KEEP_LAST_FRAME)

        val begin = SwitchCoverPolicy.begin("第 2 集")
        assertTrue(begin.switching)
        assertEquals("第 2 集", begin.switchingTo)
        assertTrue(SwitchCoverPolicy.overlayVisible(begin.switching, playerAvailable = true))
        // 没有播放器 surface 时不画遮罩。
        assertFalse(SwitchCoverPolicy.overlayVisible(begin.switching, playerAvailable = false))

        val end = SwitchCoverPolicy.end()
        assertFalse(end.switching)
        assertNull(end.switchingTo)
        assertFalse(SwitchCoverPolicy.overlayVisible(end.switching, playerAvailable = true))
    }

    @Test
    fun switchingLabelNamesTheTargetAndSwitchingDisablesTheCoverFlag() {
        assertTrue(TvPlayerCopy.switchingLabel(null).startsWith("正在换源"))
        assertTrue(TvPlayerCopy.switchingLabel("第 3 集").contains("第 3 集"))
        // 换源开始/结束走同一对字段，UI 不需要第二个状态位。
        val state = TvPlayerUiState(visible = true, phase = TvPlayerPhase.Loading)
            .copy(
                switching = SwitchCoverPolicy.begin("第 3 集").switching,
                switchingTo = SwitchCoverPolicy.begin("第 3 集").switchingTo,
            )
        assertTrue(state.switching)
        assertEquals("第 3 集", state.switchingTo)
    }

    // ---- 选集抽屉：列数只读 EpisodeColumns，一行满宽 ----

    @Test
    fun drawerColumnsComeFromTheOneG17Constant() {
        val at960 = geometry(960f, 540f)
        assertEquals(TvDimens.EpisodeColumns, at960.episodeColumns)
        // 12 集 → 2 行 × 6 列；第 7 集在第 2 行第 1 格
        val episodes = (1..12).map { TvPlayerEpisode(it, "第 ${it} 集") }
        val columns = at960.episodeColumns
        val rows = episodes.chunked(columns)
        assertEquals(2, rows.size)
        assertEquals(6, rows[0].size)
        assertEquals(6, rows[1].size)
        assertEquals(7, rows[1][0].index)
    }

    // ---- 遥控器焦点 / seek ----

    @Test
    fun controlsShrinkWhenThereAreNoEpisodes() {
        val withEpisodes = TvPlayerUiState(
            visible = true,
            phase = TvPlayerPhase.Playing,
            episodes = listOf(TvPlayerEpisode(1, "第 1 集")),
        )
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
            controlsFor(withEpisodes),
        )
        val withoutEpisodes = withEpisodes.copy(episodes = emptyList())
        assertEquals(
            listOf(TvPlayerControl.Progress, TvPlayerControl.PlayPause, TvPlayerControl.Speed),
            controlsFor(withoutEpisodes),
        )
    }

    @Test
    fun focusClampsInsideTheControlBarAndTheDrawer() {
        val state = TvPlayerUiState(
            visible = true,
            phase = TvPlayerPhase.Playing,
            drawerOpen = true,
            episodes = (1..8).map { TvPlayerEpisode(it, "第 $it 集") },
            currentEpisode = 1,
        )
        val controls = controlsFor(state)

        var focus = TvPlayerFocus(
            zone = TvPlayerZone.Controls,
            controlIndex = 0,
            episodeCount = state.episodes.size,
            columns = TvDimens.EpisodeColumns,
        )
        // 左边界夹住，不丢焦点。
        assertEquals(0, focus.moveControl(-1, controls.size).controlIndex)
        // 右边界夹住。
        assertEquals(
            controls.lastIndex,
            focus.copy(controlIndex = controls.lastIndex).moveControl(1, controls.size).controlIndex,
        )

        // 进抽屉：6 列，上下移动一行 ±6，右边界夹在最后一集。
        focus = focus.enterDrawer(state)
        assertEquals(TvPlayerZone.Drawer, focus.zone)
        assertEquals(0, focus.drawerIndex)
        assertEquals(6, focus.copy(drawerIndex = 0).moveDrawerVertical(1).drawerIndex)
        assertEquals(
            7,
            focus.copy(drawerIndex = 7).moveDrawerHorizontal(1).drawerIndex,
        )
        assertEquals(0, focus.copy(drawerIndex = 0).moveDrawerHorizontal(-1).drawerIndex)
        // 7 − 6 = 1（一行 6 列，上一行同一列）
        assertEquals(1, focus.copy(drawerIndex = 7).moveDrawerVertical(-1).drawerIndex)

        // 回控制条时停在"选集"那一格。
        val back = focus.exitDrawer(state)
        assertEquals(TvPlayerZone.Controls, back.zone)
        assertEquals(
            controls.indexOf(TvPlayerControl.Episodes),
            back.controlIndex,
        )

        // 抽屉关闭时 enterDrawer 不动。
        assertEquals(
            focus,
            focus.enterDrawer(state.copy(drawerOpen = false)),
        )
    }

    @Test
    fun seekStaysInsideTheClip() {
        assertEquals(0L, TvPlayerSeek.step(5_000L, -10_000L, 600_000L))
        assertEquals(600_000L, TvPlayerSeek.step(595_000L, 10_000L, 600_000L))
        assertEquals(315_000L, TvPlayerSeek.step(305_000L, 10_000L, 600_000L))
        // 时长未知时不产生假进度
        assertEquals(1_000L, TvPlayerSeek.step(1_000L, 10_000L, 0L))
    }

    @Test
    fun progressFractionIsHonest() {
        val playing = TvPlayerUiState(
            visible = true,
            phase = TvPlayerPhase.Playing,
            positionMs = 300_000L,
            durationMs = 600_000L,
        )
        assertEquals(0.5f, playing.progressFraction, 0.0001f)
        assertEquals(0f, playing.copy(durationMs = 0L).progressFraction, 0f)
        assertEquals(1f, playing.copy(positionMs = 900_000L).progressFraction, 0f)
    }

    @Test
    fun timeLabelsFormatAsMinutesAndSeconds() {
        assertEquals("00:00", TvPlayerCopy.formatTime(0L))
        assertEquals("01:05", TvPlayerCopy.formatTime(65_000L))
        assertEquals("59:59", TvPlayerCopy.formatTime(3_599_000L))
        assertEquals("1:00:00", TvPlayerCopy.formatTime(3_600_000L))
    }

    // ---- 换源遮罩全路径（照搬来的状态机，逐字段钉死） ----

    /** 进入换源这一刻：遮罩必须可见，且目标名带上；没有播放器 surface 时不许画。 */
    @Test
    fun switchCoverLifecycleShowsTheCoverOnEntry() {
        val base = TvPlayerUiState(
            visible = true,
            phase = TvPlayerPhase.Playing,
            title = "长津湖",
            episodeLabel = "正片",
            currentEpisode = 1,
            positionMs = 1_000L,
            durationMs = 60_000L,
        )
        val started = TvSwitchCoverFlow.onStart(
            state = base,
            target = "第 2 集",
            episodeLabel = "第 2 集",
            episodeIndex = 2,
            withCover = true,
        )

        assertTrue("进入换源必须置 switching", started.switching)
        assertEquals("第 2 集", started.switchingTo)
        assertEquals(TvPlayerPhase.Loading, started.phase)
        assertEquals(2, started.currentEpisode)
        assertEquals("第 2 集", started.episodeLabel)
        assertNull("进入换源必须清掉上一轮错误", started.error)
        // 遮罩可见性：有 surface 才画
        assertTrue(SwitchCoverPolicy.overlayVisible(started.switching, playerAvailable = true))
        assertFalse(SwitchCoverPolicy.overlayVisible(started.switching, playerAvailable = false))
        // 换源中不算首帧，"播放/暂停"按"播放"渲染
        assertFalse(started.firstFrameReached)
        assertFalse(started.emptyVisible)
    }

    /** 成功路径：新首帧 → 遮罩淡出（switching=false）+ 进入播放。 */
    @Test
    fun switchCoverLifecycleFadesOutOnFirstFrame() {
        val started = TvSwitchCoverFlow.onStart(
            state = TvPlayerUiState(visible = true, phase = TvPlayerPhase.Playing),
            target = "第 3 集",
            episodeLabel = "第 3 集",
            episodeIndex = 3,
            withCover = true,
        )
        val playing = TvSwitchCoverFlow.onFirstFrame(
            state = started,
            positionMs = 0L,
            durationMs = 90_000L,
        )

        assertFalse("首帧后遮罩必须淡出", playing.switching)
        assertNull(playing.switchingTo)
        assertEquals(TvPlayerPhase.Playing, playing.phase)
        assertEquals(90_000L, playing.durationMs)
        assertEquals(0L, playing.positionMs)
        assertTrue(playing.firstFrameReached)
        assertFalse(playing.emptyVisible)
        assertFalse(SwitchCoverPolicy.overlayVisible(playing.switching, playerAvailable = true))
        // 负位置/未知时长不许变成假进度
        val safe = TvSwitchCoverFlow.onFirstFrame(playing, positionMs = -5L, durationMs = -1L)
        assertEquals(0L, safe.positionMs)
        assertEquals(0L, safe.durationMs)
    }

    /**
     * 失败路径：遮罩结束 + 停在 Error（G22 空态行接管）。
     * "失败停留"= 停在失败态，不留一个永远转的遮罩、也不自动重试。
     */
    @Test
    fun switchCoverLifecycleEndsTheCoverAndStaysFailedOnError() {
        val started = TvSwitchCoverFlow.onStart(
            state = TvPlayerUiState(visible = true, phase = TvPlayerPhase.Playing),
            target = "第 1 集",
            episodeLabel = "第 1 集",
            episodeIndex = 1,
            withCover = true,
        )
        val failed = TvSwitchCoverFlow.onFailure(
            state = started,
            message = "ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT: Source error",
        )

        assertFalse("失败也要结束遮罩，不许永远转圈", failed.switching)
        assertNull(failed.switchingTo)
        assertEquals(TvPlayerPhase.Error, failed.phase)
        assertEquals(
            "ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT: Source error",
            failed.error,
        )
        assertTrue("失败态必须露出 G22 空态行", failed.emptyVisible)
        assertFalse(SwitchCoverPolicy.overlayVisible(failed.switching, playerAvailable = true))

        // 停在失败态：再失败一次仍然是 Error，不会自己回到 Loading/Playing。
        val again = TvSwitchCoverFlow.onFailure(failed, "again")
        assertEquals(TvPlayerPhase.Error, again.phase)
        assertFalse(again.switching)
        assertFalse(again.firstFrameReached)
    }

    /** 首播（没有"上一帧"可盖）：不显示遮罩，但仍然进入 Loading。 */
    @Test
    fun firstPlayDoesNotShowTheCover() {
        val started = TvSwitchCoverFlow.onStart(
            state = TvPlayerUiState(visible = true, phase = TvPlayerPhase.NoSource),
            target = null,
            episodeLabel = "正片",
            episodeIndex = 1,
            withCover = false,
        )
        assertFalse(started.switching)
        assertNull(started.switchingTo)
        assertEquals(TvPlayerPhase.Loading, started.phase)
        assertEquals(1, started.currentEpisode)
        assertFalse(SwitchCoverPolicy.overlayVisible(started.switching, playerAvailable = true))
    }

    /**
     * 正典契约钉子（还债后：TV 侧不再有第二份实现，这条改成钉住**正典本身**的行为）。
     *
     * 原先的"拷贝 vs 正典逐字段对拍"随拷贝一起删除；现在 TV 的 `TvSwitchCoverFlow` 直接消费
     * `iptv.SwitchCoverPolicy`，任何一方改行为都会从上面的生命周期测试先炸。
     */
    @Test
    fun tvSwitchCoverContractIsTheCanonicalOne() {
        assertEquals(true, SwitchCoverPolicy.KEEP_LAST_FRAME)

        val begin = SwitchCoverPolicy.begin("第 3 集")
        assertTrue(begin.switching)
        assertEquals("第 3 集", begin.switchingTo)

        val end = SwitchCoverPolicy.end()
        assertFalse(end.switching)
        assertNull(end.switchingTo)

        // 可见性真值表（switching × playerAvailable）逐格钉死
        assertEquals(true, SwitchCoverPolicy.overlayVisible(true, true))
        assertEquals(false, SwitchCoverPolicy.overlayVisible(true, false))
        assertEquals(false, SwitchCoverPolicy.overlayVisible(false, true))
        assertEquals(false, SwitchCoverPolicy.overlayVisible(false, false))

        // 空目标不造占位名
        assertEquals("", SwitchCoverPolicy.begin("").switchingTo)
    }

    /** 全项目只许有一个换源淡出数字：TV 遮罩读的就是 DesignTokens 的换源 token。 */
    @Test
    fun coverFadeUsesTheCanonicalSwitchFadeToken() {
        assertEquals(DesignTokens.Motion.LONG_MS, DesignTokens.Motion.SWITCH_FADE_MS)
        assertTrue(DesignTokens.Motion.SWITCH_FADE_MS <= DesignTokens.Motion.MAX_MS)
        // 长档 200ms 是换源的唯一值；TV 侧不再有第二个常量（grep 断言在提交说明里）。
        assertEquals(200, DesignTokens.Motion.SWITCH_FADE_MS)
    }

    private fun geometry(widthDp: Float, heightDp: Float): TvPlayerGeometry {
        val scaled = TvDimens.scaled(canvasWidthDp = widthDp, canvasHeightDp = heightDp)
        return TvPlayerGeometry(scaled, widthDp.dp, heightDp.dp)
    }
}
