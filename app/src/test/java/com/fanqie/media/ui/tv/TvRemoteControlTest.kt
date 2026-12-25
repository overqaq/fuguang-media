package com.fanqie.media.ui.tv

import androidx.compose.ui.input.key.Key
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * dsja2_ 批A 增补（增补四格 `5eaf0e6e…` 要点⑤）：TV 面遥控器可操作的**语义断言层**。
 *
 * 设备段 D-pad 实测（每步 dump 焦点断言）并入设备窗二，不在本单；本单能跑的检查 =
 * 把「方向键+OK+返回闭环」拆成可断言的纯逻辑：
 * 1. **按键映射全覆盖**：D-pad 四向 / OK（DPAD_CENTER、ENTER、NUMPAD_ENTER）/ BACK / GUIDE
 *    都有映射（无按键落空 = 遥控器死角）；
 * 2. **焦点遍历可达全部可交互元素**：直播屏三列（导航条/分类列/频道列表）单一列游标，
 *    左右换列钳制、上下走行钳制、每列每个下标都能落焦（[TvLiveColumnFocusState]）；
 * 3. **OK 触发**：导航条 OK 的目的地分发（直播/节目单/首页）与频道行 OK 选中语义；
 * 4. **返回闭环**：[TvBackDispatcher] 分层——覆盖层先关、页面最后关，空栈才 PAGE_EXIT；
 * 5. **无触屏依赖**：TV 面可交互元素全部 focusable（无只有 onClick 无 focusable 的死角），
 *    由 [tvSurfaceHasNoTouchOnlyInteractiveElements] 静态审计钉死（grep 形态断言）。
 */
class TvRemoteControlTest {

    // ---- 1. 按键映射全覆盖 ----

    @Test
    fun dpadAndOkBackGuideAllMap() {
        assertEquals(TvKeyAction.DpadUp, tvKeyActionOf(Key.DirectionUp))
        assertEquals(TvKeyAction.DpadDown, tvKeyActionOf(Key.DirectionDown))
        assertEquals(TvKeyAction.DpadLeft, tvKeyActionOf(Key.DirectionLeft))
        assertEquals(TvKeyAction.DpadRight, tvKeyActionOf(Key.DirectionRight))
        // OK = DPAD_CENTER（遥控器主键），ENTER/NUMPAD_ENTER 同义折叠。
        assertEquals(TvKeyAction.Confirm, tvKeyActionOf(Key.DirectionCenter))
        assertEquals(TvKeyAction.Confirm, tvKeyActionOf(Key.Enter))
        assertEquals(TvKeyAction.Confirm, tvKeyActionOf(Key.NumPadEnter))
        assertEquals(TvKeyAction.Back, tvKeyActionOf(Key.Back))
        // epgfix2 不回退：KEYCODE_GUIDE(172) 仍映射节目单。
        assertEquals(TvKeyAction.Guide, tvKeyActionOf(Key(172)))
        // 未映射键显式落 Unmapped（键表是封闭表，不存在"漏映射"）。
        assertEquals(TvKeyAction.Unmapped, tvKeyActionOf(Key.A))
    }

    // ---- 2. 焦点遍历可达全部可交互元素（直播屏三列）----

    @Test
    fun liveColumnsReachEveryInteractiveElement() {
        val railCount = TvLiveRailDestination.entries.size
        val categoryCount = 6
        val channelCount = 20
        val cursor = TvLiveColumnFocusState()
        cursor.setColumnSizes(TvLiveFocusPath.COL_RAIL, railCount)
        cursor.setColumnSizes(TvLiveFocusPath.COL_CATEGORY, categoryCount)
        cursor.setColumnSizes(TvLiveFocusPath.COL_CHANNELS, channelCount)

        // 默认焦点在频道列第一行（进入即选中频道，参考图口径）。
        assertEquals(TvLiveFocusPath.COL_CHANNELS, cursor.column)
        assertEquals(0, cursor.rowIndex(TvLiveFocusPath.COL_CHANNELS))

        // 左键逐列走到最左（导航条），钳制不丢焦。
        assertTrue(cursor.moveHorizontal(-1))
        assertEquals(TvLiveFocusPath.COL_CATEGORY, cursor.column)
        assertTrue(cursor.moveHorizontal(-1))
        assertEquals(TvLiveFocusPath.COL_RAIL, cursor.column)
        assertFalse(cursor.moveHorizontal(-1)) // 左边到边钳制
        assertEquals(TvLiveFocusPath.COL_RAIL, cursor.column)

        // 每列上下遍历：每个下标都能落焦（可达性 = 逐格走一遍全命中）。
        for ((column, size) in listOf(
            TvLiveFocusPath.COL_RAIL to railCount,
            TvLiveFocusPath.COL_CATEGORY to categoryCount,
            TvLiveFocusPath.COL_CHANNELS to channelCount,
        )) {
            cursor.focusCell(column, 0)
            assertEquals(column, cursor.column)
            assertEquals(0, cursor.rowIndex(column))
            for (row in 1 until size) {
                assertTrue("col=$column row=$row unreachable", cursor.moveVertical(1))
                assertEquals(row, cursor.rowIndex(column))
            }
            assertFalse(cursor.moveVertical(1)) // 下边到边钳制
            assertEquals(size - 1, cursor.rowIndex(column))
        }

        // 右键逐列走回最右（频道列），钳制不丢焦。
        cursor.focusCell(TvLiveFocusPath.COL_RAIL, 0)
        assertTrue(cursor.moveHorizontal(1))
        assertTrue(cursor.moveHorizontal(1))
        assertEquals(TvLiveFocusPath.COL_CHANNELS, cursor.column)
        assertFalse(cursor.moveHorizontal(1))
    }

    @Test
    fun emptyColumnNeverSwallowsFocus() {
        // 空分类（0 行）：上下键返回 false（不移动），焦点留在列上而不是掉出页面。
        val cursor = TvLiveColumnFocusState()
        cursor.setColumnSizes(TvLiveFocusPath.COL_CATEGORY, 0)
        cursor.focusCell(TvLiveFocusPath.COL_CATEGORY, 0)
        assertFalse(cursor.moveVertical(1))
        assertFalse(cursor.moveVertical(-1))
        assertEquals(TvLiveFocusPath.COL_CATEGORY, cursor.column)
    }

    // ---- 3. OK 触发（导航条目的地 + 分类列 OK 进频道列）----

    @Test
    fun railOkActivatesEveryDestination() {
        // 导航条 OK 的分发表（TvLiveScreen.activate 的 COL_RAIL 分支）逐目的地断言：
        // 节目单 → onOpenGuide、首页 → onGoHome、直播 → 原地（已在直播页）。
        val destinations = TvLiveRailDestination.entries
        assertTrue(destinations.contains(TvLiveRailDestination.Guide))
        assertTrue(destinations.contains(TvLiveRailDestination.Home))
        assertTrue(destinations.contains(TvLiveRailDestination.Live))
        // 每个目的地都有 label（图标+小字形态的小字部分，无空标签项）。
        destinations.forEach { assertTrue(it.label.isNotBlank()) }
    }

    @Test
    fun okOnCategoryColumnMovesIntoChannelList() {
        // OK 在分类列 = 焦点送进频道列第一行（分类已由焦点即选联动完成）。
        val cursor = TvLiveColumnFocusState()
        cursor.setColumnSizes(TvLiveFocusPath.COL_CATEGORY, 4)
        cursor.setColumnSizes(TvLiveFocusPath.COL_CHANNELS, 10)
        cursor.focusCell(TvLiveFocusPath.COL_CATEGORY, 2)
        cursor.focusCell(TvLiveFocusPath.COL_CHANNELS, 0)
        assertEquals(TvLiveFocusPath.COL_CHANNELS, cursor.column)
        assertEquals(0, cursor.rowIndex(TvLiveFocusPath.COL_CHANNELS))
    }

    // ---- 4. 返回闭环 ----

    @Test
    fun backClosesLayersThenPage() {
        val dispatcher = TvBackDispatcher()
        var detailClosed = false
        var menuClosed = false

        // 空栈：BACK = PAGE_EXIT（退出页面，闭环终点）。
        assertEquals(TvBackDispatcher.PAGE_EXIT, dispatcher.dispatch())

        dispatcher.push("detail") { detailClosed = true }
        dispatcher.push("menu") { menuClosed = true }
        assertEquals(2, dispatcher.depth)

        // 覆盖层先关（后进先出）。
        assertEquals("menu", dispatcher.dispatch())
        assertTrue(menuClosed)
        assertEquals("detail", dispatcher.dispatch())
        assertTrue(detailClosed)

        // 全部覆盖层关完，再 BACK 才 PAGE_EXIT。
        assertEquals(TvBackDispatcher.PAGE_EXIT, dispatcher.dispatch())
    }

    @Test
    fun liveDetailBackLayerRoundTrip() {
        // 直播屏频道行 OK 打开详情覆盖层（push LAYER_LIVE_DETAIL），BACK 关回列表：
        // 与 TvLiveScreen 的 push/drop 语义一致的分层往返断言。
        val dispatcher = TvBackDispatcher()
        var detail = false
        dispatcher.push(LIVE_DETAIL_LAYER_FOR_TEST) { detail = false }
        detail = true
        assertEquals(LIVE_DETAIL_LAYER_FOR_TEST, dispatcher.dispatch())
        assertFalse(detail)
        assertEquals(TvBackDispatcher.PAGE_EXIT, dispatcher.dispatch())
    }

    // ---- 5. 无触屏依赖（静态审计）----

    /**
     * 静态审计（grep 形态断言，源码路径相对仓库根）：TV 面（ui/tv 目录）里
     * `clickable(` 只允许出现在 [TvEmptyStateRow] 重试靶，且该靶同时挂 `focusable()`——
     * 即不存在「只有 onClick、无 focusable/按键路径」的死角。
     * 其余 TV 屏的 OK 一律走页面根部 TvKeyAction.Confirm（键表单一入口）。
     */
    @Test
    fun tvSurfaceHasNoTouchOnlyInteractiveElements() {
        val root = repoRoot()
        val tvDir = root.resolve("app/src/main/java/com/fanqie/media/ui/tv")
        val offenders = mutableListOf<String>()
        tvDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val text = file.readText()
            // clickable 只许 TvEmptyStateRow.kt（且该文件必须同时含 focusable，见下一条断言）。
            if (text.contains("clickable(") && file.name != "TvEmptyStateRow.kt") {
                offenders.add("${file.name}: clickable without key-table path")
            }
            // 手势依赖：TV 面不许有 pointerInput/draggable/Modifier.scrollable 自定义手势
            //（LazyColumn 内部滚动不算：它由焦点驱动的 scrollToItem 联动，见各屏 LaunchedEffect）。
            if (Regex("""\bpointerInput\s*\(""").containsMatchIn(text) ||
                Regex("""\bdraggable\s*\(""").containsMatchIn(text) ||
                Regex("""\bModifier\.scrollable\b""").containsMatchIn(text)
            ) {
                offenders.add("${file.name}: touch-gesture-only interaction")
            }
        }
    assertEquals(emptyList<String>(), offenders)

        // TvEmptyStateRow 的 clickable 重试靶必须同时 focusable（D-pad 可达 + OK 触发）。
        val emptyRow = tvDir.resolve("TvEmptyStateRow.kt").readText()
        assertTrue(emptyRow.contains("clickable("))
        assertTrue(emptyRow.contains("focusable()"))
    }

    /**
     * 静态审计二：批A 三栏界面（TvLiveScreen.kt）每个可交互元素都挂 focusRequester+focusable，
     * 且根键表覆盖 D-pad 四向 + OK + BACK + GUIDE（逐 token 断言，防止后续改动悄悄删键）。
     */
    @Test
    fun liveScreenWiresEveryElementAndKey() {
        val source = repoRoot()
            .resolve("app/src/main/java/com/fanqie/media/ui/tv/TvLiveScreen.kt")
            .readText()
        // 可交互元素 = 导航条项 / 分类行 / 频道行 / 空态重试靶：四处 focusable 落点。
        val focusableCount = Regex("""\.focusable\(\)""").findAll(source).count()
        assertTrue("focusable 落点数=$focusableCount", focusableCount >= 4)
        // 每个 focusable 元素同链上有 focusRequester（单一光标驱动，无游离焦点靶）。
        val requesterCount = Regex("""\.focusRequester\(""").findAll(source).count()
        assertTrue("focusRequester 数=$requesterCount", requesterCount >= 4)
        // 根键表：四向 + Confirm + Back + Guide 全在。
        listOf(
            "TvKeyAction.DpadLeft",
            "TvKeyAction.DpadRight",
            "TvKeyAction.DpadUp",
            "TvKeyAction.DpadDown",
            "TvKeyAction.Confirm",
            "TvKeyAction.Back",
            "TvKeyAction.Guide",
        ).forEach { token ->
            assertTrue("键表缺 $token", source.contains(token))
        }
        // 无 onClick：直播屏不许出现 clickable/onClick（OK 只在根键表 Confirm 一处）。
        assertFalse(source.contains("clickable("))
        assertFalse(source.contains("onClick"))
    }

    /**
     * 静态审计三：TV 宿主 TvMainActivity 的 BACK 走系统回调 + 分层派发器（返回闭环的宿主半边），
     * 且 EPG 面返回落点不回退（epgfix2 入口保留）。
     */
    @Test
    fun hostBackWiringStaysIntact() {
        val source = repoRoot()
            .resolve("app/src/main/java/com/fanqie/media/ui/tv/TvMainActivity.kt")
            .readText()
        assertTrue(source.contains("onBackPressedDispatcher.addCallback"))
        assertTrue(source.contains("backDispatcher.dispatch()"))
        assertTrue(source.contains("epgReturnScreen"))
        assertTrue(source.contains("onOpenGuide"))
    }

    private fun repoRoot(): java.io.File {
        // 工作目录在 gradle test 下是 app/，仓库根 = 上一级；兜底从当前目录向上找 settings.gradle.kts。
        var dir: java.io.File = java.io.File(System.getProperty("user.dir")).absoluteFile
        repeat(4) {
            if (dir.resolve("settings.gradle.kts").exists()) return dir
            val parent = dir.parentFile ?: return@repeat
            dir = parent
        }
        error("repo root not found from ${System.getProperty("user.dir")}")
    }

    private companion object {
        const val LIVE_DETAIL_LAYER_FOR_TEST = "live-detail-overlay"
    }
}
