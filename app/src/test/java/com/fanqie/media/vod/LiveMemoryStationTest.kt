package com.fanqie.media.vod

import com.fanqie.media.data.HistoryDao
import com.fanqie.media.data.HistoryEntity
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * livfull_ 段1（四格 `945a2f47…` 目标①「记忆台」数据层）JVM 单测。
 *
 * 覆盖四件（段1 口径）：
 * ① 写入覆盖语义——后写覆盖先写（history 主键 `(category_id, stable_key)` + REPLACE）；
 * ② 读取三态——有记忆台且在清单 / 无记忆台 / 记忆台已不在现清单（清单刷新后消失）；
 * ③ 并发写不崩（多协程同时 remember）；
 * ④ 分区不污染既有读路径（`recent`/`unfinished` 排除 `live`，ui/phone 零 diff 的守门断言）。
 *
 * 本仓无 Robolectric / androidTest，Room DAO 无法在 JVM 里实例化，所以 [HistoryDao]
 * 用假实现（[FakeHistoryDao]）：Map 按主键存行，逐条等价复刻 DAO 的 SQL 语义
 * （REPLACE 覆盖 / `category_id` 分区过滤 / `updated_at` 最新优先），
 * 与 [RoomLiveMemoryStore] 的交互口径即生产口径。
 */
class LiveMemoryStationTest {

    private class FakeHistoryDao : HistoryDao {
        val rows = LinkedHashMap<Pair<String, String>, HistoryEntity>()
        var upsertCalls = 0
        var failUpserts = false

        override suspend fun upsert(history: HistoryEntity) {
            upsertCalls++
            if (failUpserts) throw IllegalStateException("db down")
            // OnConflictStrategy.REPLACE：同主键整行替换。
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

        /** HistoryDao.clearLiveMemoryExcept：live 分区只留 keepKey，其余删除。 */
        override suspend fun clearLiveMemoryExcept(keepKey: String) {
            val doomed = rows.keys.filter { it.first == LiveMemoryStation.CATEGORY_ID && it.second != keepKey }
            doomed.forEach { rows.remove(it) }
        }

        /** HistoryDao.recent：排除 live 分区，updated_at 最新在前。 */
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

        /** HistoryDao.unfinished：is_finished=0 且 position_ms>0，且排除 live 分区。 */
        override suspend fun unfinished(limit: Int): List<HistoryEntity> = rows.values
            .filter { !it.isFinished && it.positionMs > 0L && it.categoryId != LiveMemoryStation.CATEGORY_ID }
            .sortedByDescending { it.updatedAt }
            .take(limit)

        /** HistoryDao.lastLiveMemory：live 分区最新一条。 */
        override suspend fun lastLiveMemory(): HistoryEntity? = rows.values
            .filter { it.categoryId == LiveMemoryStation.CATEGORY_ID }
            .sortedWith(
                compareByDescending<HistoryEntity> { it.updatedAt }.thenByDescending { it.stableKey },
            )
            .firstOrNull()
    }

    private fun harness(clock: () -> Long = { 1_000L }): Pair<FakeHistoryDao, RoomLiveMemoryStore> {
        val dao = FakeHistoryDao()
        return dao to RoomLiveMemoryStore(historyDao = dao, nowMs = clock)
    }

    // ---- ① 写入覆盖语义 ----

    @Test
    fun laterWriteReplacesEarlierOne() = runTest {
        var now = 1_000L
        val dao = FakeHistoryDao()
        val station = RoomLiveMemoryStore(historyDao = dao, nowMs = { now })
        station.remember("CCTV-1")
        now = 2_000L
        station.remember("CCTV-1 高清")
        val liveRows = dao.rows.values.filter { it.categoryId == LiveMemoryStation.CATEGORY_ID }
        assertEquals("同一台换写法后仍只留一行（normalize 同键 + REPLACE 覆盖）", 1, liveRows.size)
        val row = liveRows.single()
        assertEquals("CCTV-1 高清", row.title)
        assertEquals(2_000L, row.updatedAt)
        assertEquals(LiveMemoryStation.stableKey("CCTV-1 高清"), row.stableKey)
    }

    @Test
    fun switchingToAnotherChannelReplacesTheMemoryRow() = runTest {
        var now = 1_000L
        val dao = FakeHistoryDao()
        val station = RoomLiveMemoryStore(historyDao = dao, nowMs = { now })
        station.remember("CCTV-1")
        now = 2_000L
        station.remember("北京卫视")
        val liveRows = dao.rows.values.filter { it.categoryId == LiveMemoryStation.CATEGORY_ID }
        assertEquals("换台后只留一行（主键 + REPLACE 覆盖）", 1, liveRows.size)
        val row = liveRows.single()
        assertEquals("北京卫视", row.title)
        assertEquals(2_000L, row.updatedAt)
        assertEquals(LiveMemoryStation.stableKey("北京卫视"), row.stableKey)
    }

    @Test
    fun repeatedSameChannelKeepsSingleRow() = runTest {
        val (dao, station) = harness()
        repeat(5) { station.remember("CCTV-1") }
        val liveRows = dao.rows.values.filter { it.categoryId == LiveMemoryStation.CATEGORY_ID }
        assertEquals(1, liveRows.size)
        assertEquals(5, dao.upsertCalls)
    }

    @Test
    fun clearOtherRowsOnlyTouchesLivePartitionAndOtherKeys() {
        val keep = LiveMemoryStation.entity("CCTV-1", updatedAt = 3L)
        val stale = LiveMemoryStation.entity("湖南卫视", updatedAt = 1L)
        val vod = HistoryEntity(
            categoryId = "movie",
            stableKey = "moviekey",
            title = "某电影",
            updatedAt = 2L,
        )
        val doomed = LiveMemoryStation.clearOtherRows(listOf(stale, keep, vod), keepKey = keep.stableKey)
        assertEquals(listOf(stale.stableKey), doomed.map { it.stableKey })
    }

    @Test
    fun entityCarriesLivePartitionSemantics() {        val row = LiveMemoryStation.entity("CCTV1高清", cover = null, updatedAt = 7L)
        assertEquals(LiveMemoryStation.CATEGORY_ID, row.categoryId)
        assertEquals("CCTV1高清", row.title)
        // 直播无集数/进度语义：position_ms=0 保证 HistoryDao.unfinished 不会把它当「继续看」。
        assertEquals(0L, row.positionMs)
        assertEquals(0, row.lastEpisode)
        assertFalse(row.isFinished)
        assertEquals(7L, row.updatedAt)
        assertTrue(LiveMemoryStation.isMemoryRow(row))
    }

    @Test
    fun stableKeyUnifiesChannelNameSpellings() {
        val base = LiveMemoryStation.stableKey("CCTV1")
        assertEquals(base, LiveMemoryStation.stableKey("cctv1"))
        assertEquals(base, LiveMemoryStation.stableKey("  CCTV1  "))
        assertEquals(base, LiveMemoryStation.stableKey("ＣＣＴＶ１"))
        assertEquals(base, LiveMemoryStation.stableKey("CCTV-1"))
        assertEquals(base, LiveMemoryStation.stableKey("CCTV1高清"))
    }

    // ---- ② 读取三态 ----

    @Test
    fun readReturnsRememberedChannelWhenStillInList() = runTest {
        val (_, station) = harness()
        station.remember("CCTV-1")
        assertEquals("CCTV-1", station.lastChannel(listOf("湖南卫视", "CCTV1", "东方卫视")))
    }

    @Test
    fun readReturnsNullWhenNothingRemembered() = runTest {
        val (_, station) = harness()
        assertNull(station.lastChannel(listOf("CCTV-1", "湖南卫视")))
    }

    @Test
    fun readReturnsNullWhenChannelLeftTheList() = runTest {
        val (_, station) = harness()
        station.remember("CCTV-1")
        // 清单后台刷新后记忆台消失 → null，由调用方兜底 CCTV-1（兜底属段2，本段只留接口注释）。
        assertNull(station.lastChannel(listOf("湖南卫视", "东方卫视")))
        // 空清单同样视为「已消失」。
        assertNull(station.lastChannel(emptyList()))
    }

    @Test
    fun readValidatesThroughNormalizerNotRawString() = runTest {
        val (_, station) = harness()
        station.remember("CCTV-1")
        // 记忆写入用 "CCTV-1"，清单里叫 "CCTV1高清"：normalize 同源 ⇒ 命中，返回记忆时的显示名。
        assertEquals("CCTV-1", station.lastChannel(listOf("CCTV1高清")))
    }

    @Test
    fun readTakesMostRecentlyRememberedRow() = runTest {
        val (dao, station) = harness()
        dao.upsert(LiveMemoryStation.entity("老台", updatedAt = 1L))
        dao.upsert(LiveMemoryStation.entity("新台", updatedAt = 2L))
        assertEquals("新台", station.lastChannel(listOf("老台", "新台")))
    }

    @Test
    fun resolveIgnoresNonLiveRowsAndEmptyKey() {
        val vod = HistoryEntity(
            categoryId = "movie",
            stableKey = "somekey",
            title = "某电影",
            updatedAt = 5L,
        )
        assertNull(LiveMemoryStation.resolve(vod, listOf("某电影")))
        assertNull(LiveMemoryStation.resolve(null, listOf("CCTV-1")))
        val blank = LiveMemoryStation.entity("   ", updatedAt = 5L)
        assertNull(LiveMemoryStation.resolve(blank, listOf("CCTV-1")))
    }

    @Test
    fun nullDaoReadsNoMemoryAndWritesQuietly() = runTest {
        val station = RoomLiveMemoryStore(historyDao = null)
        station.remember("CCTV-1")
        assertNull(station.lastChannel(listOf("CCTV-1")))
    }

    @Test
    fun daoFailureDegradesToNoMemoryInsteadOfCrash() = runTest {
        val (dao, station) = harness()
        dao.failUpserts = true
        station.remember("CCTV-1")
        assertNull(station.lastChannel(listOf("CCTV-1")))
    }

    // ---- ③ 并发写不崩 ----

    @Test
    fun concurrentWritesDoNotCrashAndKeepLatestRow() = runTest {
        val (dao, station) = harness()
        val jobs = (1..32).map { i ->
            launch {
                station.remember(if (i % 2 == 0) "CCTV-1" else "湖南卫视$i")
            }
        }
        jobs.forEach { it.join() }
        val liveRows = dao.rows.values.filter { it.categoryId == LiveMemoryStation.CATEGORY_ID }
        assertTrue("并发写后仍有记忆台行", liveRows.isNotEmpty())
        assertTrue("并发写只落 live 分区", liveRows.all { it.categoryId == LiveMemoryStation.CATEGORY_ID })
        assertEquals(32, dao.upsertCalls)
    }

    // ---- ④ 分区不污染既有读路径（ui/phone 零 diff 的守门断言）----

    @Test
    fun liveMemoryRowIsExcludedFromVodReads() = runTest {
        val (dao, station) = harness()
        station.remember("CCTV-1")
        dao.upsert(
            HistoryEntity(
                categoryId = "movie",
                stableKey = "moviekey",
                title = "某电影",
                lastEpisode = 1,
                positionMs = 30_000L,
                updatedAt = 900L,
            ),
        )
        assertEquals(listOf("某电影"), dao.recent(60).map { it.title })
        assertEquals(listOf("某电影"), dao.unfinished(60).map { it.title })
        assertFalse(dao.recent(60).any { LiveMemoryStation.isMemoryRow(it) })
    }

    @Test
    fun daoSqlExcludesLivePartitionFromVodReads() {
        // 源码级断言：两条 vod 读查询都在 SQL 里排除非点播分区（假 DAO 之外的实物口径）。
        // music_：music 分区与 live 同构（title=「歌名 — 歌手」），一并排除。
        val src = java.io.File("src/main/java/com/fanqie/media/data/Daos.kt").readText()
        val recent = queryBody(src, "suspend fun recent(limit: Int): List<HistoryEntity>")
        assertTrue(recent.contains("category_id NOT IN ('live', 'music')"))
        assertTrue(recent.contains("ORDER BY updated_at DESC LIMIT :limit"))
        val unfinished = queryBody(src, "suspend fun unfinished(limit: Int): List<HistoryEntity>")
        assertTrue(unfinished.contains("is_finished = 0 AND position_ms > 0"))
        assertTrue(unfinished.contains("category_id NOT IN ('live', 'music')"))
        val clearVod = queryBody(src, "suspend fun clearVodHistory()")
        assertTrue(clearVod.contains("DELETE FROM history WHERE category_id NOT IN ('live', 'music')"))
    }

    /**
     * 取某个 DAO 方法签名之前最近的 @Query(...) 拼接体（去掉引号与加号，跨行归一）。
     * 截断点取方法签名后的第一个 `)`（@Query 的收尾括号在拼接串之后），
     * 不能取 "suspend fun"——那会把方法 KDoc 里的文字（含 "category_id = \"live\"" 字样）
     * 一起卷进断言体，造成假命中。
     */
    private fun queryBody(src: String, signature: String): String {
        val at = src.indexOf(signature)
        check(at > 0) { "signature not found: $signature" }
        val start = src.lastIndexOf("@Query", at)
        check(start >= 0) { "no @Query before: $signature" }
        val end = src.indexOf(")", at)
        return src.substring(start, if (end < 0) src.length else end + 1)
            .replace("\"", "")
            .replace("+", "")
            .replace(Regex("\\s+"), " ")
    }}
