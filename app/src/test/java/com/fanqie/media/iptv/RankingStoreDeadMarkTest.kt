package com.fanqie.media.iptv

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * rankfix_（P1 直播死线沉底）：播放结果必须能写回本地快照。
 *
 * 改前实况（p230 + AVD 双端 logcat 原句 `TVLIVE_LOAD channels=300 ranked=0`）：
 * 电视侧一条都不记，手机侧只记「出过帧」，失败从不落盘 → 死线永远排第一，
 * 用户每次都要白等完 8s×N 的首帧窗（手机/平板实测首帧 20s+）。
 *
 * 本文件钉死 [RankingStore.markSourceDead] 的四件事：
 * 1. 记死写 `ok=false` + 新鲜 `measured_at`，且**排在可用线之后**；
 * 2. 频道此前没测过时也能建行（冷频道第一次播放就失败是常态）；
 * 3. 死线后来出帧能被 [RankingStore.markSourceAlive] 翻活（死线自己翻身）；
 * 4. 同一时刻重复记死不重复写盘（换台风暴不放大 IO）。
 */
class RankingStoreDeadMarkTest {

    private val urlA = "http://a.example/1.m3u8"
    private val urlB = "http://b.example/1.m3u8"
    private val file: File = File.createTempFile("rankfix-dead", ".json").apply { delete() }
    private var now = 10_000L
    private val clock = NowClock { now }

    private val channel = IptvChannel(
        id = "cctv1",
        name = "CCTV-1",
        group = "央视",
        urls = listOf(
            StreamUrl(url = urlA, source = "s1", rank = 1),
            StreamUrl(url = urlB, source = "s2", rank = 2),
        ),
    )

    @After
    fun cleanUp() {
        file.delete()
        File(file.parentFile, "${file.name}.tmp").delete()
    }

    private fun store(): RankingStore = RankingStore(file, clock)

    @Test
    fun deadLineSinksBelowAliveLineAndSurvivesReload() {
        val store = store()
        // A 先出过帧（排第一），B 是列表里的第二条线
        assertTrue(store.markSourceAlive("cctv1", "CCTV-1", urlB, measuredAt = 9_000L))
        // A 这一窗没出画 → 记死
        assertTrue(store.markSourceDead("cctv1", "CCTv-1", urlA, measuredAt = 11_000L))

        val ranking = store.channel("cctv1")
        requireNotNull(ranking)
        assertFalse("记死必须落 ok=false", ranking.sources.first { it.url == urlA }.ok)
        assertTrue("没被记死的线保持可用", ranking.sources.first { it.url == urlB }.ok)
        // 排序：可用在前、死线在后（compareChannelOrder key 0/2）
        assertEquals(
            listOf(urlB, urlA),
            RankingEngine.orderStreams(channel.urls, ranking).map { it.url },
        )
        // 重新加载（新进程读盘）后排序结论不变
        val reloaded = store()
        assertEquals(
            listOf(urlB, urlA),
            RankingEngine.orderStreams(channel.urls, reloaded.channel("cctv1")).map { it.url },
        )
    }

    @Test
    fun deadMarkOnNeverMeasuredChannelCreatesRow() {
        val store = store()
        assertTrue(store.markSourceDead("cold", "冷门台", urlA, measuredAt = 12_000L))
        val ranking = requireNotNull(store.channel("cold"))
        assertEquals("冷门台", ranking.channelName)
        assertEquals(1, ranking.sources.size)
        assertFalse(ranking.sources.first().ok)
        assertEquals(12_000L, ranking.sources.first().measuredAt)
    }

    @Test
    fun aliveAfterDeadRevivesTheSameRow() {
        val store = store()
        store.markSourceDead("cctv1", "CCTV-1", urlA, measuredAt = 12_000L)
        now = 20_000L
        assertTrue(store.markSourceAlive("cctv1", "CCTV-1", urlA, measuredAt = now))
        val row = requireNotNull(store.channel("cctv1")).sources.first { it.url == urlA }
        assertTrue("出帧证据必须推翻旧的死记录", row.ok)
        assertEquals(now, row.measuredAt)
    }

    @Test
    fun repeatedDeadAtSameClockDoesNotRewrite() {
        val store = store()
        assertTrue(store.markSourceDead("cctv1", "CCTV-1", urlA, measuredAt = 12_000L))
        assertFalse(
            "同一时刻重复记死不该再写盘（换台风暴不放大 IO）",
            store.markSourceDead("cctv1", "CCTV-1", urlA, measuredAt = 12_000L),
        )
    }

    @Test
    fun unmeasuredChannelKeepsIncomingOrder() {
        // 没测过（无快照）时 orderStreams 原序返回 —— 与改动前逐字节一致，不引入新排序
        val store = store()
        assertEquals(
            channel.urls.map { it.url },
            RankingEngine.orderStreams(channel.urls, store.channel("cctv1"))
                .ifEmpty { channel.urls }
                .map { it.url },
        )
    }
}
