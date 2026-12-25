package com.fanqie.media.ui.tv

import com.fanqie.media.data.HistoryDao
import com.fanqie.media.data.HistoryEntity
import com.fanqie.media.iptv.StreamUrl
import com.fanqie.media.vod.LiveMemoryStation
import com.fanqie.media.vod.RoomLiveMemoryStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * livfull_ 段3（四格 `945a2f47…` 目标①接线 + 计划员钉①②③）：接线层单测。
 *
 * 三组覆盖（验收判据⑤ + 钉①③的源级钉）：
 * 1. **启动选择**（[TvLiveStartupLogic.startupChannel]）：有记忆台播记忆台、无记忆兜底
 *    CCTV-1 等价台 → 首台（委托段2 同一份规则，这里钉的是接线层调用口径）；
 * 2. **记忆台「换台成功即写」**（计划员钉②，persb-1 同款语义）：首帧成功判定 +
 *    **进程死亡反例**——换台成功写入后**不退出、不 release**，直接新建 store 模拟进程被强杀，
 *    重开仍读到记忆台；
 * 3. **三栏独有功能 → 新面等价路径映射表**（计划员钉③）：逐条源级实物指针（文件:内容），
 *    外加旧三栏入口退役的源级断言（钉①：不留双入口）。
 *
 * Room DAO 无 Robolectric，[FakeDao] 等价复刻 live 分区 SQL 语义（与段1
 * LiveMemoryStationTest 的假件同一口径，独立一份避免测试间耦合）。
 */
class TvLiveWiringTest {

    private fun channel(id: String, name: String, group: String = "央视"): TvLiveChannel =
        TvLiveChannel(
            id = id,
            name = name,
            group = group,
            logo = null,
            latencyMs = 0L,
            status = TvLiveStatus.Unmeasured,
            stream = StreamUrl("http://example/$id"),
        )

    private fun channels(vararg names: String): List<TvLiveChannel> =
        names.mapIndexed { index, name -> channel("id$index", name) }

    /** live 分区语义假件（REPLACE / clearLiveMemoryExcept / lastLiveMemory）。 */
    private class FakeDao : HistoryDao {
        val rows = LinkedHashMap<Pair<String, String>, HistoryEntity>()
        var clock = 1_000L

        override suspend fun upsert(history: HistoryEntity) {
            rows[history.categoryId to history.stableKey] = history
        }

        override suspend fun find(categoryId: String, stableKey: String): HistoryEntity? =
            rows[categoryId to stableKey]

        override suspend fun delete(categoryId: String, stableKey: String) {
            rows.remove(categoryId to stableKey)
        }

        override suspend fun clearVodHistory() {
            rows.keys.filter { it.first != LiveMemoryStation.CATEGORY_ID && it.first != "music" }
                .forEach { rows.remove(it) }
        }

        override suspend fun clearLiveMemoryExcept(keepKey: String) {
            rows.keys.filter { it.first == LiveMemoryStation.CATEGORY_ID && it.second != keepKey }
                .forEach { rows.remove(it) }
        }

        override suspend fun musicRecent(limit: Int): List<HistoryEntity> = rows.values
            .filter { it.categoryId == "music" }
            .sortedByDescending { it.updatedAt }
            .take(limit)

        override suspend fun clearMusicHistory() {
            rows.keys.filter { it.first == "music" }.forEach { rows.remove(it) }
        }

        override suspend fun recent(limit: Int): List<HistoryEntity> = rows.values
            .filter { it.categoryId != LiveMemoryStation.CATEGORY_ID }
            .sortedByDescending { it.updatedAt }
            .take(limit)

        override suspend fun unfinished(limit: Int): List<HistoryEntity> = rows.values
            .filter { !it.isFinished && it.positionMs > 0L && it.categoryId != LiveMemoryStation.CATEGORY_ID }
            .sortedByDescending { it.updatedAt }
            .take(limit)

        override suspend fun lastLiveMemory(): HistoryEntity? = rows.values
            .filter { it.categoryId == LiveMemoryStation.CATEGORY_ID }
            .sortedWith(
                compareByDescending<HistoryEntity> { it.updatedAt }.thenByDescending { it.stableKey },
            )
            .firstOrNull()
    }

    // ---- 1. 启动选择（四格目标①：有记忆台播记忆台，无则 CCTV-1 等价台） ----

    @Test
    fun startupPlaysMemoryStationWhenPresent() {
        val list = channels("CCTV-1", "CCTV-2", "湖南卫视")
        assertEquals("id2", TvLiveStartupLogic.startupChannel(list, "湖南卫视")?.id)
    }

    @Test
    fun startupWithoutMemoryFallsBackToCctv1EquivalentThenFirst() {
        // 无字面 CCTV-1，只有等价键 CCTV1高清（段1 stableKey 键面同源）。
        val list = channels("CCTV1高清", "湖南卫视")
        assertEquals("id0", TvLiveStartupLogic.startupChannel(list, null)?.id)
        // 无等价台 → 清单第一台；空清单 → null（宿主走空态，不硬造台）。
        assertEquals("id0", TvLiveStartupLogic.startupChannel(channels("湖南卫视", "北京卫视"), null)?.id)
        assertNull(TvLiveStartupLogic.startupChannel(emptyList(), null))
    }

    @Test
    fun startupDelegatesToFullscreenLogicSingleRule() {
        // 接线层不造第二套启动规则：同一输入，产物与段2 TvLiveFullscreenLogic 逐字段一致。
        val list = channels("CCTV-1", "湖南卫视")
        listOf(null, "湖南卫视", "已下架台").forEach { memory ->
            assertEquals(
                TvLiveFullscreenLogic.startupChannel(list, memory),
                TvLiveStartupLogic.startupChannel(list, memory),
            )
        }
    }

    // ---- 2. 记忆台「换台成功即写」（计划员钉②，persb-1 同款语义） ----

    @Test
    fun successGateWritesOnlyAfterFirstFrame() {
        // 成功判定 = 首帧已出（Playing/Paused）；窗内 Loading 与窗尽 Error/NoSource 不写。
        assertTrue(TvLiveStartupLogic.firstFrameSuccess(TvPlayerUiState(phase = TvPlayerPhase.Playing)))
        assertTrue(TvLiveStartupLogic.firstFrameSuccess(TvPlayerUiState(phase = TvPlayerPhase.Paused)))
        assertFalse(TvLiveStartupLogic.firstFrameSuccess(TvPlayerUiState(phase = TvPlayerPhase.Loading)))
        assertFalse(TvLiveStartupLogic.firstFrameSuccess(TvPlayerUiState(phase = TvPlayerPhase.Error)))
        assertFalse(TvLiveStartupLogic.firstFrameSuccess(TvPlayerUiState(phase = TvPlayerPhase.NoSource)))
    }

    @Test
    fun switchSuccessWritesMemoryImmediatelyWithoutExit() = runTest {
        val dao = FakeDao()
        val store = RoomLiveMemoryStore(historyDao = dao, nowMs = { dao.clock })
        // 换台到湖南卫视，首帧成功（判定为 true）→ **当场写**，没有任何退出/释放动作。
        val switched = TvPlayerUiState(
            visible = true,
            phase = TvPlayerPhase.Playing,
            channelName = "湖南卫视",
        )
        if (TvLiveStartupLogic.firstFrameSuccess(switched)) {
            store.remember(switched.channelName)
        }
        // 写入即时可见：分区单行、键面 = 段1 normalize 口径。
        assertEquals(1, dao.rows.keys.count { it.first == LiveMemoryStation.CATEGORY_ID })
        assertEquals(
            LiveMemoryStation.stableKey("湖南卫视"),
            dao.lastLiveMemory()?.stableKey,
        )
    }

    @Test
    fun processDeathAfterSwitchStillReadsMemory() = runTest {
        // 验收判据⑤反例：换台成功即写后**不退出**——模拟进程死亡 = 不 release、不额外落盘，
        // 直接新建 store（= 进程重启后的新实例）读记忆，仍读到换到的台。
        val dao = FakeDao()
        val firstProcess = RoomLiveMemoryStore(historyDao = dao, nowMs = { dao.clock })
        firstProcess.remember("湖南卫视")
        // 进程被强杀：没有「退出时写」这一步（本仓根本没有退出写路径），直接重开。
        dao.clock += 60_000L
        val secondProcess = RoomLiveMemoryStore(historyDao = dao, nowMs = { dao.clock })
        val list = channels("CCTV-1", "湖南卫视")
        assertEquals("湖南卫视", secondProcess.lastChannel(list.map { it.name }))
        // 且启动选择吃的就是这份产物 → 重开直接播回湖南卫视（记忆台优先）。
        val memory = secondProcess.lastChannel(list.map { it.name })
        assertEquals("id1", TvLiveStartupLogic.startupChannel(list, memory)?.id)
    }

    @Test
    fun switchingBetweenChannelsKeepsSingleMemoryRow() = runTest {
        // 连续换台（每次都首帧成功即写）：分区恒单行，记忆 = 最后成功的那个台。
        val dao = FakeDao()
        val store = RoomLiveMemoryStore(historyDao = dao, nowMs = { dao.clock })
        store.remember("CCTV-1")
        dao.clock += 1L
        store.remember("湖南卫视")
        dao.clock += 1L
        store.remember("北京卫视")
        assertEquals(1, dao.rows.keys.count { it.first == LiveMemoryStation.CATEGORY_ID })
        assertEquals("北京卫视", store.lastChannel(listOf("CCTV-1", "湖南卫视", "北京卫视")))
    }

    // ---- 3. 三栏独有功能 → 新面等价路径（计划员钉③映射表，源级实物指针） ----

    private fun mainSource(): String = java.io.File(
        System.getProperty("user.dir"),
        "../app/src/main/java/com/fanqie/media/ui/tv/TvMainActivity.kt",
    ).canonicalFile.readText()

    private fun screenSource(): String = java.io.File(
        System.getProperty("user.dir"),
        "../app/src/main/java/com/fanqie/media/ui/tv/TvLiveFullscreenScreen.kt",
    ).canonicalFile.readText()

    @Test
    fun mappingCategoryBrowseHasOverlayEquivalent() {
        // 三栏「分类列」→ 叠层分类行：宿主装配 categories/分类切换（实物指针 = 这两处调用），
        // 组件侧渲染分类行 + LEFT/RIGHT 切换。
        val host = mainSource()
        assertTrue(host.contains("categories = overlayCategories"))
        assertTrue(host.contains("onCategoryChange = { index ->"))
        assertTrue(host.contains("TvLiveCatalogLogic.forCategory(catalog, category)"))
        val screen = screenSource()
        assertTrue(screen.contains("categories: List<TvLiveCategory>? = null"))
        assertTrue(screen.contains("onCategoryChange(next)"))
        // §24③ 同名反例守门：叠层分类行剔除与「全部」同名的兜底 tab「地方」（宿主装配口径），
        // 分类条目键面走 listKey（裸 label 在「地方」重名下撞 key，p0fix_ 原案）。
        assertTrue(
            "宿主分类装配必须剔除兜底 tab「地方」",
            host.contains("filterNot { it.group == null && it.tab == TvLiveTab.Local }"),
        )
        val overlayCategories = listOf(
            TvLiveCategory(TvLiveTab.Cctv, group = "全部"),
            TvLiveCategory(TvLiveTab.Local),
            TvLiveCategory(TvLiveTab.Local, group = "地方"),
        )
        assertEquals(
            overlayCategories.size,
            overlayCategories.map { it.listKey }.distinct().size,
        )
    }

    @Test
    fun mappingChannelListAndNumberBadgeHaveOverlayEquivalent() {
        // 三栏「频道列 + 号列」→ 叠层列表（渲染序 = 号序，批B 1 基序号同一份编号）。
        val screen = screenSource()
        assertTrue(screen.contains("TvLiveFullscreenLogic.numberedChannels(channels)"))
        val raw = channels("CCTV-1", "湖南卫视")
        val numbered = TvLiveFullscreenLogic.numberedChannels(raw)
        assertEquals(
            TvLiveCatalogLogic.withNumbers(raw).map { it.number },
            numbered.map { it.number },
        )
        // 数字键台号直达 = 三栏「按号选台」的等价路径（段2 既有，接线后仍可达）。
        assertEquals("id1", TvLiveFullscreenLogic.resolveNumberTarget(numbered, "2")?.id)
    }

    @Test
    fun mappingGuideEntryAndHomeReturnHaveHostEquivalents() {
        // 三栏「节目单」按钮/GUIDE 键 → 全屏面 MENU/GUIDE 透传宿主（onOpenGuide 接线）；
        // 三栏导航条「首页」→ BACK 第二层退全屏回首页（不一步退 app）。
        val host = mainSource()
        assertTrue(host.contains("onOpenGuide = {"))
        assertTrue(host.contains("epgReturnScreen = TvStartScreen.LiveFullscreen"))
        assertTrue(host.contains("activeScreen = TvStartScreen.Home"))
        val screen = screenSource()
        assertTrue(screen.contains("onOpenGuide"))
        assertTrue(screen.contains("TvKeyAction.Guide"))
        assertTrue(screen.contains("action == TvKeyAction.Menu || action == TvKeyAction.Guide"))
    }

    @Test
    fun mappingFavoriteMineTabKeptViaPersonalRowAndCategories() {
        // 三栏「我的」tab（收藏过滤）→ 首页「在追的直播」个人化行（persb-1 既有）+
        // 分类条目 TvLiveCategory(TvLiveTab.Mine)（categories() 产物，叠层分类行含它）。
        val categories = TvLiveCatalogLogic.categories(
            TvLiveCatalog(channels = channels("CCTV-1"), favoriteIds = setOf("id0")),
        )
        assertTrue(categories.contains(TvLiveCategory(TvLiveTab.Mine)))
        assertEquals(
            listOf("id0"),
            TvLiveCatalogLogic.forCategory(
                TvLiveCatalog(channels = channels("CCTV-1"), favoriteIds = setOf("id0")),
                TvLiveCategory(TvLiveTab.Mine),
            ).map { it.id },
        )
    }

    // ---- 4. 旧三栏入口退役（计划员钉①：不留双入口） ----

    @Test
    fun oldThreeColumnEntryRetiredFromHost() {
        val host = mainSource()
        // 宿主不再渲染三栏旧面（组件文件保留可复用，只断入口路径）。
        assertFalse("宿主仍调用 TvLiveScreen(", host.contains("TvLiveScreen("))
        // rail「直播」= 直接全屏开播（openLive 接线口），不再映射三栏页。
        assertTrue(host.contains("if (dest == TvRailDestination.Live) {"))
        assertTrue(host.contains("activeScreen = TvStartScreen.LiveFullscreen"))
        assertFalse(
            "screenForDestination 仍映射 Live→三栏页",
            Regex("""TvRailDestination\.Live\s*->\s*TvStartScreen\.Live(?![A-Za-z])""")
                .containsMatchIn(host),
        )
        // openLive 接线口 = 既有 TvPlayerSession.openLive（播放内核零改动，接线级调用）。
        assertTrue(host.contains("session.openLive(request)"))
        assertTrue(host.contains("TvLivePlayAdapter.requestOf(channel)"))
    }
}
