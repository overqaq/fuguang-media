package com.fanqie.media.ui.tv.epg

import com.fanqie.media.iptv.EpgIndexParser
import com.fanqie.media.iptv.EpgIndexStore
import com.fanqie.media.iptv.datesInZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** epgfix2: epoch millis of an ISO UTC instant without java.time (API25-safe on main sources). */
private fun utcMillis(iso: String): Long =
    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }
        .parse(iso)!!.time

/**
 * epgui (item 134): JVM gate for the programme-guide lane.
 *
 * Fixtures: the real VPS payload `app/src/test/resources/epg_index_vps_20261214.json`
 * (2026-12-14 现拉落盘, 4,581B) plus small synthetic payloads for the defect paths.
 * Every assertion names the taskbook criterion it protects.
 */
class TvEpgGuideTest {

    @Test fun lateNightCanPageBackAndTomorrowStartsAtLocalMidnight() {
        val now = utcMillis("2026-12-25T15:30:00Z")
        fun window(date: String, page: Int) = EpgGuideLogic.windowForDate(now, date, "Asia/Shanghai", page, 6)
        assertEquals(utcMillis("2026-12-25T10:00:00Z"), window("2026-12-25", 0))
        assertEquals(utcMillis("2026-12-25T07:00:00Z"), window("2026-12-25", -1))
        assertEquals(utcMillis("2026-12-25T16:00:00Z"), window("2026-12-26", 0))
        assertEquals(window("2026-12-26", 0), window("2026-12-26", -1))
        assertEquals(utcMillis("2026-12-26T10:00:00Z"), window("2026-12-26", 8))
    }

    private fun fixtureText(): String = checkNotNull(
        javaClass.classLoader?.getResource("epg_index_vps_20261214.json"),
    ) { "fixture epg_index_vps_20261214.json missing" }.readText()

    private fun fixtureIndex(): EpgIndexParser.Index =
        checkNotNull(EpgIndexParser.parse(fixtureText())) { "fixture must parse" }

    // ---- 判据 1: 真实 fixture 全解析 + 数守恒 + 当日/次日日期字段 ----

    @Test
    fun realFixtureParsesAll27ChannelsAndConservesCount() {
        val index = fixtureIndex()
        // 契约台数 = 27（index.json channel_count），解析频道数与之守恒。
        assertEquals(27, index.declaredChannelCount)
        assertEquals(27, index.channels.size)
        assertTrue(index.countConserved)
        // 当日 + 次日两个 ISO 日期字段。
        assertEquals(listOf("2026-12-14", "2026-12-15"), index.dates)
        assertEquals("Asia/Shanghai", index.timezone)
        // 全部 27 台在 fixture 里都是 ok 且两日有节目。
        assertEquals(27, index.channels.count { it.hasSchedule })
        val cctv1 = index.channel("cctv1")
        assertNotNull(cctv1)
        assertEquals(36, cctv1!!.day("2026-12-14").count)
        assertEquals(35, cctv1.day("2026-12-15").count)
        assertEquals(EpgIndexParser.DayStatus.Ok, cctv1.day("2026-12-14").status)
    }

    @Test
    fun missingDayAndEmptyDayDegradeToPlaceholdersNotCrash() {
        val index = fixtureIndex()
        // 契约外日期 → Missing 占位，count 0，不抛。
        val ghost = index.channel("cctv1")!!.day("2030-01-01")
        assertEquals(EpgIndexParser.DayStatus.Missing, ghost.status)
        assertEquals(0, ghost.count)

        val degraded = EpgIndexParser.parse(
            """
            {"channel_count":3,"dates":["2026-12-14","2026-12-15"],"tz":"Asia/Shanghai",
             "channels":{
               "ok1":{"name":"OK台","status":"ok","days":{"2026-12-14":{"status":"ok","count":5}}},
               "empty1":{"name":"空单台","status":"ok","days":{"2026-12-14":{"status":"ok","count":0}}},
               "nodays":{"name":"缺字段台","status":"no_schedule"}
             }}
            """.trimIndent(),
        )
        assertNotNull(degraded)
        assertEquals(3, degraded!!.channels.size)
        assertTrue(degraded.channel("ok1")!!.hasSchedule)
        // count=0 → Empty（有单但当日无节目），不是 Ok。
        assertEquals(EpgIndexParser.DayStatus.Empty, degraded.channel("empty1")!!.day("2026-12-14").status)
        assertFalse(degraded.channel("empty1")!!.hasSchedule)
        // days 缺失 → 每个契约日期都是 Missing 占位。
        val noDays = degraded.channel("nodays")!!
        assertEquals(EpgIndexParser.DayStatus.Missing, noDays.day("2026-12-14").status)
        assertEquals(EpgIndexParser.DayStatus.Missing, noDays.day("2026-12-15").status)
        assertFalse(noDays.hasSchedule)
    }

    @Test
    fun structurallyBrokenPayloadsParseToNullNotThrow() {
        assertNull(EpgIndexParser.parse("not json at all"))
        assertNull(EpgIndexParser.parse("""{"channel_count":27}"""))
        assertNull(EpgIndexParser.parse("[]"))
    }

    // ---- 判据 2: 网格 / 高亮 / now-next 三要素 ----

    @Test
    fun guideStateSplitsScheduledAndPlaceholderChannelsPerDay() {
        val index = fixtureIndex()
        val state = EpgGuideLogic.stateFor(index, "2026-12-14")
        assertEquals("2026-12-14", state.selectedDate)
        assertEquals(27, state.scheduledChannelIds.size)
        assertTrue(state.placeholderChannelIds.isEmpty())

        // 默认日期 = 索引首日（当日）。
        assertEquals(index.dates.first(), EpgGuideLogic.stateFor(index).selectedDate)

        val degraded = EpgIndexParser.parse(
            """
            {"channel_count":2,"dates":["2026-12-14"],"tz":"Asia/Shanghai",
             "channels":{
               "a":{"name":"A","status":"ok","days":{"2026-12-14":{"status":"ok","count":3}}},
               "b":{"name":"B","status":"no_schedule","days":{"2026-12-14":{"status":"empty","count":0}}}
             }}
            """.trimIndent(),
        )!!
        val mixed = EpgGuideLogic.stateFor(degraded, "2026-12-14")
        assertEquals(listOf("a"), mixed.scheduledChannelIds)
        assertEquals(listOf("b"), mixed.placeholderChannelIds)
    }

    @Test
    fun dayTabsLabelTodayAndTomorrowInIndexZone() {
        val index = fixtureIndex()
        // 2026-12-14 15:00 Asia/Shanghai = 07:00 UTC.
        val nowMs = utcMillis("2026-12-14T07:00:00Z")
        val tabs = EpgGuideLogic.dayTabs(index, nowMs, index.timezone)
        assertEquals(
            listOf("2026-12-14" to "今天", "2026-12-15" to "明天"),
            tabs,
        )
        assertEquals("2026-12-14", EpgGuideLogic.today("Asia/Shanghai", nowMs))
    }

    /**
     * epgdate_（四格 a43fc47b… 判据 1）：页签标签四分支钉死——真今天=「今天」、真明天=「明天」、
     * 后天=「12-16」、昨天=「12-14」（原二值逻辑把昨天错标「明天」= 页签日期倒挂根因）。
     */
    @Test
    fun dayTabsLabelOnlyRealTodayAndTomorrowOthersUseMonthDay() {
        val nowMs = utcMillis("2026-12-14T07:00:00Z") // 2026-12-14 15:00 Asia/Shanghai
        val index = EpgIndexParser.parse(
            """
            {
              "generated_at": "2026-12-14T15:00:00+08:00",
              "tz": "Asia/Shanghai",
              "dates": ["2026-12-14", "2026-12-15", "2026-12-16", "2026-12-13"],
              "channel_count": 1,
              "channels": {
                "cctv1": {"name": "CCTV-1综合", "days": {"2026-12-14": {"status": "ok", "count": 36}}}
              }
            }
            """.trimIndent(),
        )!!
        val tabs = EpgGuideLogic.dayTabs(index, nowMs, index.timezone)
        // 页签顺序 = 索引 dates 原序（12-13 在末位），标签按真日判定。
        assertEquals(
            listOf(
                "2026-12-14" to "今天",
                "2026-12-15" to "明天",
                "2026-12-16" to "12-16",   // 后天：MM-dd
                "2026-12-13" to "12-13",   // 昨天：不再挂「明天」
            ),
            tabs,
        )
        // 索引时区口径：同一 UTC 时刻在 UTC 时区是 12-14 07:00（今天仍是 12-14），
        // 在 UTC+12 已是 12-15（12-14 变昨天）——标签跟着索引时区走。
        val utcTabs = EpgGuideLogic.dayTabs(index, nowMs, "UTC")
        assertEquals(
            mapOf("2026-12-14" to "今天", "2026-12-15" to "明天", "2026-12-16" to "12-16", "2026-12-13" to "12-13"),
            utcTabs.toMap(),
        )
    }

    @Test
    fun nowNextPicksContainingAndFollowingProgramme() {
        val nowMs = 1_000_000L
        val programmes = listOf(
            Triple(500_000L, 900_000L, "上一场"),
            Triple(1_000_000L, 1_800_000L, "正在播"),
            Triple(1_800_000L, 2_600_000L, "下一场"),
            Triple(3_000_000L, 3_600_000L, "更晚"),
        )
        val pair = EpgGuideLogic.nowNext(programmes, nowMs)
        assertEquals("正在播", pair.now)
        assertEquals("下一场", pair.next)

        // 空档期：now=null，next 仍取最近的未来节目。
        val gap = EpgGuideLogic.nowNext(programmes, 950_000L)
        assertNull(gap.now)
        assertEquals("正在播", gap.next)

        // 无节目 → 两档皆 null（视图层落 G22 占位）。
        assertTrue(EpgGuideLogic.nowNext(emptyList(), nowMs).isEmpty)
    }

    @Test
    fun gridCellsClipToWindowAndHighlightOnlyTheCurrentProgramme() {
        val windowStart = 3_600_000L // 01:00
        val windowEnd = windowStart + 6 * EpgGuideLogic.HOUR_MS
        val nowMs = 5 * EpgGuideLogic.HOUR_MS // 05:00，落在当前节目原始区间内
        val cells = EpgGuideLogic.cellsFor(
            channelId = "cctv1",
            channelName = "CCTV-1",
            programmes = listOf(
                Triple(0L, 2 * EpgGuideLogic.HOUR_MS, "跨窗口左界的节目"),
                Triple(4 * EpgGuideLogic.HOUR_MS, 5 * EpgGuideLogic.HOUR_MS + 1_800_000L, "当前节目"),
                Triple(20 * EpgGuideLogic.HOUR_MS, 21 * EpgGuideLogic.HOUR_MS, "窗口外节目"),
            ),
            windowStartMs = windowStart,
            windowEndMs = windowEnd,
            nowMs = nowMs,
        )
        // 窗口外节目被裁掉；跨界的裁到窗口边界。
        assertEquals(2, cells.size)
        val clipped = cells.first()
        assertEquals(windowStart, clipped.startMs)
        assertEquals(2 * EpgGuideLogic.HOUR_MS, clipped.endMs)
        // 高亮唯一：只有包含 now 的节目 isNow=true（裁剪不改变原始区间判定）。
        assertEquals(1, cells.count { it.isNow })
        assertEquals("当前节目", cells.first { it.isNow }.title)
    }

    @Test
    fun timelineRowsCoverScheduledChannelsAndHourLabelsAlignToWindow() {
        val index = fixtureIndex()
        val state = EpgGuideLogic.stateFor(index, "2026-12-14")
        val nowMs = utcMillis("2026-12-14T07:30:00Z") // 15:30 CST
        val windowStart = EpgGuideLogic.windowStartMs(nowMs, index.timezone)
        // 窗口起点向下取整到整点（索引时区）。
        assertEquals(
            "2026-12-14 15:00:00",
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
                .apply { timeZone = TimeZone.getTimeZone("Asia/Shanghai") }
                .format(Date(windowStart)),
        )
        val programmes = mapOf(
            "cctv1" to listOf(
                Triple(windowStart - 60_000L, windowStart + 3_600_000L, "新闻直播间"),
            ),
        )
        val rows = EpgGuideLogic.timelineRows(
            state = state,
            programmesByChannel = programmes,
            windowStartMs = windowStart,
            windowHours = 6,
            nowMs = nowMs,
            timezone = index.timezone,
        )
        // 27 台全有行（无节目单的行由视图渲染 G22 占位，网格形状不塌）。
        assertEquals(27, rows.size)
        // 行序 = 索引序（channels 按 id 排序，anhui 是字典首台）。
        assertEquals("anhui", rows.first().channelId)
        val row = rows.first { it.channelId == "cctv1" }
        assertEquals(1, row.cells.size)
        assertTrue(row.cells.single().isNow)
        assertEquals(windowStart, row.cells.single().startMs)
        // 小时刻度：整点起连续 6 格。
        assertEquals(
            listOf("15:00", "16:00", "17:00", "18:00", "19:00", "20:00"),
            EpgGuideLogic.hourLabels(windowStart, 6, index.timezone),
        )
    }

    // ---- 频道匹配（§24 显示名键 + 别名表） ----

    @Test
    fun matcherMapsFixtureIdsOntoLiveChannelIds() {
        val index = fixtureIndex()
        // 直播频道 id = ChannelNormalizer.normalize(显示名) 的产物（IptvRepository.groupEntries）。
        val liveIds = listOf("cctv1", "cctv5", "cctv5", "hunan", "zhejiang", "unknown1")
        val names = mapOf(
            "cctv1" to "CCTV-1",
            "cctv5" to "CCTV-5+",
            "hunan" to "湖南卫视",
            "zhejiang" to "浙江卫视",
            "unknown1" to "某无单台",
        )
        val mapping = EpgGuideLogic.epgIdsForChannels(index, liveIds, names)
        // CCTV-1 ↔ cctv1（显示名归一化命中）。
        assertEquals("cctv1", mapping["cctv1"])
        // CCTV-5+ ↔ cctv5plus（别名表命中，而不是错配 cctv5）。
        assertEquals("cctv5plus", mapping["cctv5"])
        // 湖南卫视 ↔ hunan / 浙江卫视 ↔ zhejiang（拼音 id 别名表）。
        assertEquals("hunan", mapping["hunan"])
        assertEquals("zhejiang", mapping["zhejiang"])
        assertNull(mapping["unknown1"])
        // 无索引 → 空映射（首启兜底）。
        assertTrue(EpgGuideLogic.epgIdsForChannels(null, liveIds, names).isEmpty())
    }

    @Test
    fun programLineUsesIndexAndFallsBackToNullForUnmatched() {
        val index = fixtureIndex()
        val line = EpgGuideLogic.programLineFromIndex(index, "cctv1", "2026-12-14")
        assertNotNull(line)
        assertTrue(line!!.contains("36"))
        assertNull(EpgGuideLogic.programLineFromIndex(index, null, "2026-12-14"))
        assertNull(EpgGuideLogic.programLineFromIndex(index, "ghost", "2026-12-14"))
        // 契约外日期 → Missing → null（G22 兜底在视图层）。
        assertNull(EpgGuideLogic.programLineFromIndex(index, "cctv1", "2030-01-01"))
        assertNull(EpgGuideLogic.programLineFromIndex(null, "cctv1", "2026-12-14"))
    }

    // ---- 持久化（EpgIndexStore 写读往返） ----

    @Test
    fun indexStoreSaveThenLoadKeepsContractFields() {
        val dir = createTempDir("epg-store-test")
        try {
            val file = File(dir, "epg_index.json")
            val store = EpgIndexStore(file)
            val index = fixtureIndex()
            store.save(index)
            val reloaded = EpgIndexStore(file).load()
            assertNotNull(reloaded)
            assertEquals(27, reloaded!!.channels.size)
            assertEquals(27, reloaded.declaredChannelCount)
            assertTrue(reloaded.countConserved)
            assertEquals(index.dates, reloaded.dates)
            assertEquals(
                index.channel("cctv1")!!.day("2026-12-14").count,
                reloaded.channel("cctv1")!!.day("2026-12-14").count,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---- d2epgmatch_ 断点①回归锁：索引重读时序（归因 da1fc95a… §6 建议 3） ----

    /** 任务书判据 3 正例：store **先构造、后落盘**（直播面冷启 → 网格/boot 车道拉新落盘的真实时序），
     * 同一实例的 `load()` 必须读到新索引——旧实现构造时读一次永不重读，恰好测不到这条。 */
    @Test
    fun indexStoreRereadsFileAfterConstructionWhenNewIndexLands() {
        val dir = createTempDir("epg-store-reload")
        try {
            val file = File(dir, "epg_index.json")
            val store = EpgIndexStore(file)
            // 构造时盘上无文件 → null（冷启直播面首见状态）。
            assertNull(store.load())
            // 构造之后别的车道落盘新索引（save 走另一个实例 = 直播面/网格面各自 store 的实物形态）。
            EpgIndexStore(file).save(fixtureIndex())
            val seen = store.load()
            assertNotNull("构造后落盘的新索引必须被同一实例 load() 读到（d2epgmatch_ 断点①）", seen)
            assertEquals(27, seen!!.channels.size)
            assertEquals(fixtureIndex().dates, seen.dates)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** 任务书判据 3 兜底例：拉新失败/盘上文件缺失或损坏 → `load()` 不崩；
     * 有陈旧内存值则保留（陈旧快照兜底），没有则回 null 由调用方走 G22 占位。 */
    @Test
    fun indexStoreSurvivesMissingAndCorruptFileWithoutCrash() {
        val dir = createTempDir("epg-store-fallback")
        try {
            val file = File(dir, "epg_index.json")
            val store = EpgIndexStore(file)
            // 盘上什么都没有（拉新失败 + 从未落盘）→ null，不抛。
            assertNull(store.load())
            // 先有一份好索引（陈旧快照），随后盘上文件被写坏（半截落盘/损坏）。
            store.save(fixtureIndex())
            assertNotNull(store.load())
            file.writeText("{ this is not json")
            val kept = store.load()
            assertNotNull("文件损坏时 load() 必须保留上次成功值，不崩不空", kept)
            assertEquals(27, kept!!.channels.size)
            // 文件被删同理：保留陈旧快照。
            file.delete()
            assertNotNull(store.load())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun zoneOfFallsBackToSystemDefaultOnGarbage() {        assertEquals(TimeZone.getDefault(), EpgGuideLogic.zoneOf("Not/AZone"))
        assertEquals(TimeZone.getTimeZone("Asia/Shanghai"), EpgGuideLogic.zoneOf("Asia/Shanghai"))
    }

    // ---- epgfix2 判据 3: java.time 替换后的日期边界断言（跨月/跨年各 1） ----

    @Test
    fun dateBoundaryMonthRollsInIndexZone() {
        // 跨月：2026-11-30 23:30 Asia/Shanghai（= 15:30 UTC）当天仍是 11-30，
        // 同一瞬间在 UTC 时区也是 11-30；到 12-01 00:30 CST 才翻月。
        val beforeMidnight = utcMillis("2026-11-30T15:30:00Z")
        assertEquals("2026-11-30", EpgGuideLogic.today("Asia/Shanghai", beforeMidnight))
        val afterMidnight = utcMillis("2026-11-30T16:30:00Z") // 12-01 00:30 CST
        assertEquals("2026-12-01", EpgGuideLogic.today("Asia/Shanghai", afterMidnight))
        // 索引时区外的同一瞬间日期不同（时区语义保持，不是按 UTC 截断）。
        assertEquals("2026-11-30", EpgGuideLogic.today("UTC", afterMidnight))
        // datesInZone 的次日字段跨月正确。
        val index = fixtureIndex()
        assertEquals(
            listOf("2026-11-30", "2026-12-01"),
            index.copy(timezone = "Asia/Shanghai")
                .datesInZone(Date(beforeMidnight)),
        )
    }

    @Test
    fun dateBoundaryYearRollsInIndexZone() {
        // 跨年：2026-12-31 23:00 Asia/Shanghai（= 15:00 UTC）还在 2026，
        // 16:30 UTC = 2027-01-01 00:30 CST 翻年。
        val beforeMidnight = utcMillis("2026-12-31T15:00:00Z")
        assertEquals("2026-12-31", EpgGuideLogic.today("Asia/Shanghai", beforeMidnight))
        val afterMidnight = utcMillis("2026-12-31T16:30:00Z")
        assertEquals("2027-01-01", EpgGuideLogic.today("Asia/Shanghai", afterMidnight))
        assertEquals("2026-12-31", EpgGuideLogic.today("UTC", afterMidnight))
        val index = fixtureIndex()
        assertEquals(
            listOf("2026-12-31", "2027-01-01"),
            index.copy(timezone = "Asia/Shanghai")
                .datesInZone(Date(beforeMidnight)),
        )
        // 窗口整点对齐跨年后仍按索引时区取整（2027-01-01 00:30 CST → 00:00 CST）。
        val windowStart = EpgGuideLogic.windowStartMs(afterMidnight, "Asia/Shanghai")
        assertEquals("2027-01-01", EpgGuideLogic.today("Asia/Shanghai", windowStart))
        assertEquals(afterMidnight - 30 * 60_000L, windowStart)
    }

    // ---- dsjb_ 批B 判据 ①：「现在几点」竖直指示线（nowMs 位置映射） ----

    @Test
    fun nowLineFractionMapsNowToWindowPosition() {
        val windowStart = 10 * EpgGuideLogic.HOUR_MS
        val windowHours = 6
        // now = 窗口起点 → 0f（左缘）。
        assertEquals(0f, EpgGuideLogic.nowLineFraction(windowStart, windowStart, windowHours)!!, 1e-6f)
        // now = 窗口中点（+3h / 6h）→ 0.5f。
        assertEquals(
            0.5f,
            EpgGuideLogic.nowLineFraction(windowStart + 3 * EpgGuideLogic.HOUR_MS, windowStart, windowHours)!!,
            1e-6f,
        )
        // now = 窗口右缘 → 1f。
        assertEquals(
            1f,
            EpgGuideLogic.nowLineFraction(windowStart + 6 * EpgGuideLogic.HOUR_MS, windowStart, windowHours)!!,
            1e-6f,
        )
        // 半点映射：15:30 在 15:00 起 6h 窗口 = 0.5/6 = 1/12。
        val shWindow = EpgGuideLogic.windowStartMs(utcMillis("2026-12-14T07:30:00Z"), "Asia/Shanghai")
        assertEquals(
            0.5f / 6f,
            EpgGuideLogic.nowLineFraction(utcMillis("2026-12-14T07:30:00Z"), shWindow, 6)!!,
            1e-6f,
        )
        // 翻页后 now 越出窗口：纯已播段钳 0f（now 在窗口左外侧，线贴左缘），
        // 纯未来段钳 1f（now 在窗口右外侧，线贴右缘）；贴边判定由 nowLineInsideWindow 给出。
        assertEquals(
            0f,
            EpgGuideLogic.nowLineFraction(windowStart - EpgGuideLogic.HOUR_MS, windowStart, windowHours)!!,
            1e-6f,
        )
        assertEquals(
            1f,
            EpgGuideLogic.nowLineFraction(windowStart + 9 * EpgGuideLogic.HOUR_MS, windowStart, windowHours)!!,
            1e-6f,
        )
        // 窗口内 = true；窗口外（左/右）= false。
        assertTrue(EpgGuideLogic.nowLineInsideWindow(windowStart + 3 * EpgGuideLogic.HOUR_MS, windowStart, windowHours))
        assertFalse(EpgGuideLogic.nowLineInsideWindow(windowStart - EpgGuideLogic.HOUR_MS, windowStart, windowHours))
        assertFalse(EpgGuideLogic.nowLineInsideWindow(windowStart + 9 * EpgGuideLogic.HOUR_MS, windowStart, windowHours))
    }

    // ---- dsjb_ 批B 判据 ②：时间翻页（窗口 ±3h 平移，日翻页保留） ----

    @Test
    fun timePageShiftsWindowByThreeHoursWithClampedBounds() {
        val nowMs = utcMillis("2026-12-14T07:30:00Z") // 15:30 CST
        val defaultStart = EpgGuideLogic.windowStartMs(nowMs, "Asia/Shanghai") // 15:00 CST
        val step = 3 * EpgGuideLogic.HOUR_MS
        // 步长 = ±3h（gap doc 补法①）。
        assertEquals(3, EpgGuideLogic.PAGE_STEP_HOURS)
        // 左翻一档 = 窗口起点 −3h（可回看已播段）。
        assertEquals(defaultStart - step, EpgGuideLogic.pagedWindowStartMs(nowMs, "Asia/Shanghai", -1))
        // 右翻一档 = +3h。
        assertEquals(defaultStart + step, EpgGuideLogic.pagedWindowStartMs(nowMs, "Asia/Shanghai", 1))
        // 0 档 = 默认窗口（now 整点），日翻页语义不受影响（日 tab 仍走 dayTabs/stateFor）。
        assertEquals(defaultStart, EpgGuideLogic.pagedWindowStartMs(nowMs, "Asia/Shanghai", 0))
        // 档位钳制：±MAX_PAGE_OFFSET 档（±9h）为界，越界回边界档，不产生半档。
        assertEquals(-EpgGuideLogic.MAX_PAGE_OFFSET, EpgGuideLogic.clampPageOffset(-9))
        assertEquals(EpgGuideLogic.MAX_PAGE_OFFSET, EpgGuideLogic.clampPageOffset(9))
        assertEquals(-2, EpgGuideLogic.clampPageOffset(-2))
        assertEquals(
            defaultStart - EpgGuideLogic.MAX_PAGE_OFFSET * step,
            EpgGuideLogic.pagedWindowStartMs(nowMs, "Asia/Shanghai", EpgGuideLogic.clampPageOffset(-9)),
        )
        // 翻页窗口跨日界仍按索引时区整点对齐（15:00 CST 左翻 6 档 = 03:00 CST 同日；
        // 再左翻越界钳到 −9 档 = 06:00 CST）。
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
            .apply { timeZone = TimeZone.getTimeZone("Asia/Shanghai") }
        assertEquals(
            "2026-12-14 06:00",
            fmt.format(Date(EpgGuideLogic.pagedWindowStartMs(nowMs, "Asia/Shanghai", -3))),
        )
        // 右翻到跨日：15:00 + 9h = 2026-12-15 00:00。
        assertEquals(
            "2026-12-15 00:00",
            fmt.format(Date(EpgGuideLogic.pagedWindowStartMs(nowMs, "Asia/Shanghai", 3))),
        )
        // 翻页窗口喂进 timelineRows：窗口外的节目被裁掉、窗口内的保留（±3h 边界生效）。
        val index = fixtureIndex()
        val state = EpgGuideLogic.stateFor(index, "2026-12-14")
        val pagedStart = EpgGuideLogic.pagedWindowStartMs(nowMs, index.timezone, -1) // 12:00 CST
        val programmes = mapOf(
            "cctv1" to listOf(
                Triple(pagedStart - EpgGuideLogic.HOUR_MS, pagedStart, "窗口前已播"),
                Triple(pagedStart + EpgGuideLogic.HOUR_MS, pagedStart + 2 * EpgGuideLogic.HOUR_MS, "窗口内"),
            ),
        )
        val rows = EpgGuideLogic.timelineRows(
            state = state,
            programmesByChannel = programmes,
            windowStartMs = pagedStart,
            windowHours = 6,
            nowMs = nowMs,
            timezone = index.timezone,
        )
        val row = rows.first { it.channelId == "cctv1" }
        assertEquals(1, row.cells.size)
        assertEquals("窗口内", row.cells.single().title)
    }

    // ---- dsjb_ 批B 判据 ③：频道号列渲染断言（号 = 网格行 1 基序号） ----

    @Test
    fun timelineRowsCarryOneBasedChannelNumbersInIndexOrder() {
        val index = fixtureIndex()
        val state = EpgGuideLogic.stateFor(index, "2026-12-14")
        val nowMs = utcMillis("2026-12-14T07:30:00Z")
        val windowStart = EpgGuideLogic.windowStartMs(nowMs, index.timezone)
        val rows = EpgGuideLogic.timelineRows(
            state = state,
            programmesByChannel = emptyMap(),
            windowStartMs = windowStart,
            windowHours = 6,
            nowMs = nowMs,
            timezone = index.timezone,
        )
        // 27 台守恒不回归 + 每行都有号。
        assertEquals(27, rows.size)
        // 号 = 渲染顺序 1 基序号（与批A withNumbers 同源口径），首行 = 1。
        assertEquals(1, rows.first().number)
        assertEquals(27, rows.last().number)
        // 号与行序严格一致（索引序 anhui 在前）。
        assertEquals("anhui", rows.first().channelId)
        assertEquals(
            (1..27).toList(),
            rows.map { it.number },
        )
        // 号与频道 id 无耦合（纯序号，非源数据字段）。
        assertEquals(
            rows.map { it.channelId },
            state.scheduledChannelIds,
        )
    }

    // ---- epgdate2_（四格 2da0cbac… 根因修复）反例：索引日汇总 → 网格节目行 ----

    @Test
    fun programmesFromIndexBucketsDayCountIntoHourSegments() {
        val index = fixtureIndex()
        val programmes = EpgGuideLogic.programmesFromIndex(index, "2026-12-14")
        // 根因反例：旧接线从不传节目行（恒 emptyMap）→ 网格全「暂无节目单」；
        // 索引契约有当日 {status,count}（cctv1=36 期）→ 必须出节目行，不许空。
        assertTrue(programmes.isNotEmpty())
        val cctv1 = checkNotNull(programmes["cctv1"]) { "cctv1 当日 ok=36 期，必须有节目行" }
        // 小时桶口径：36 期 → 24 桶（每小时 1 期，前 12 桶各 +1）→ 24 条节目行。
        assertEquals(24, cctv1.size)
        // 桶起点 = 索引时区当日 00:00 起每小时一条，连续无缝。
        val midnight = utcMillis("2026-12-13T16:00:00Z") // 2026-12-14 00:00 CST
        assertEquals(midnight, cctv1.first().first)
        assertEquals(midnight + 23 * EpgGuideLogic.HOUR_MS, cctv1.last().first)
        cctv1.zipWithNext().forEach { (a, b) ->
            assertEquals(a.second, b.first) // 桶首尾相接
        }
        // 标题诚实呈现：不发明节目名，只报段序与总期数（契约里只有 count）。
        assertTrue(cctv1.first().third.contains("共 36 期"))
        // 全 27 台 ok 日都有节目行（键 = epg_channel_id，与 scheduledChannelIds 同源）。
        val state = EpgGuideLogic.stateFor(index, "2026-12-14")
        assertEquals(state.scheduledChannelIds.toSet(), programmes.keys)
    }

    @Test
    fun programmesFromIndexFallsBackToEmptyForMissingDayAndNullIndex() {
        val index = fixtureIndex()
        // 契约外日期（Missing）→ 空 map（视图按行落 G22 占位，不崩）。
        assertTrue(EpgGuideLogic.programmesFromIndex(index, "2030-01-01").isEmpty())
        // 无索引（首启未落盘）→ 空 map。
        assertTrue(EpgGuideLogic.programmesFromIndex(null, "2026-12-14").isEmpty())
        // 非法日期串 → 空 map（不抛）。
        assertTrue(EpgGuideLogic.programmesFromIndex(index, "not-a-date").isEmpty())
    }

    @Test
    fun timelineRowsWithIndexProgrammesRenderNonEmptyCellsInWindow() {
        val index = fixtureIndex()
        val state = EpgGuideLogic.stateFor(index, "2026-12-14")
        val nowMs = utcMillis("2026-12-14T07:30:00Z") // 15:30 CST
        val windowStart = EpgGuideLogic.windowStartMs(nowMs, index.timezone)
        val rows = EpgGuideLogic.timelineRows(
            state = state,
            programmesByChannel = EpgGuideLogic.programmesFromIndex(index, "2026-12-14"),
            windowStartMs = windowStart,
            windowHours = 6,
            nowMs = nowMs,
            timezone = index.timezone,
        )
        // 根因反例（设备判据 S4 的模型侧等价）：窗口内每台必须有节目格，不许全空。
        assertEquals(27, rows.size)
        assertTrue(rows.all { it.cells.isNotEmpty() })
        val cctv1 = rows.first { it.channelId == "cctv1" }
        // 15:00–21:00 窗口 = 6 个小时桶 → 6 格，含 now 高亮格。
        assertEquals(6, cctv1.cells.size)
        assertTrue(cctv1.cells.any { it.isNow })
    }

    @Test
    fun dayScheduleClassifiesPastLiveUpcomingAndFindsInitialFocus() {
        val t1800 = utcMillis("2026-12-25T10:00:00Z") // 18:00 CST
        val t1900 = utcMillis("2026-12-25T11:00:00Z") // 19:00 CST
        val t1930 = utcMillis("2026-12-25T11:30:00Z") // 19:30 CST
        val t2000 = utcMillis("2026-12-25T12:00:00Z") // 20:00 CST
        val now = utcMillis("2026-12-25T11:15:00Z")   // 19:15 CST

        val items = EpgGuideLogic.daySchedule(
            programmes = listOf(
                Triple(t1930, t2000, "焦点访谈"),
                Triple(t1800, t1900, "每日新闻"),
                Triple(t1900, t1930, "新闻联播"),
            ),
            nowMs = now,
            timezone = "Asia/Shanghai",
        )
        assertEquals(listOf("每日新闻", "新闻联播", "焦点访谈"), items.map { it.title })
        assertEquals(EpgProgramStatus.PAST, items[0].status)
        assertEquals(EpgProgramStatus.LIVE, items[1].status)
        assertEquals(EpgProgramStatus.UPCOMING, items[2].status)
        assertEquals("19:00 - 19:30", items[1].timeRange)
        assertEquals(0.5f, items[1].progress, 0.01f)
        assertEquals(1, EpgGuideLogic.initialProgramIndex(items))
        assertTrue(EpgGuideLogic.statusBadgeText(items[1], now).contains("15 分钟"))
        assertEquals("15 分钟后", EpgGuideLogic.statusBadgeText(items[2], now))
        assertEquals("已播完", EpgGuideLogic.statusBadgeText(items[0], now))
    }
}
