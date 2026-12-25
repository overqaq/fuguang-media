package com.fanqie.media.ui.tv

import com.fanqie.media.iptv.IptvChannel
import com.fanqie.media.iptv.StreamUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * livplay_（P0：TV 三栏直播面选台 OK 后播放器从不打开）适配层单测。
 *
 * 缺陷根因：`TvMainActivity` 构造 `TvLiveScreen` 时没传 `onPlayChannel`（默认空 lambda），
 * OK 只落 `TVLIVE_OK` 日志，播放器没有任何后续。这里钉死补上的那条链路：
 * **频道 → 播放器入参的映射**（四格判据②「频道→播放器入参映射断言」）与
 * **url 缺失频道的兜底不崩**（四格判据②后半句）。
 *
 * 纯 JVM：适配层在 `TvLiveModel.kt` 里不碰 Android API，所以闸门不需要设备。
 */
class TvLivePlayAdapterTest {

    // ---- 频道 → 播放器入参映射（四格判据②） ----

    @Test
    fun channelMapsToPlayerEpisodeWithItsOwnStreamUrl() {
        val channel = liveChannel("cctv1", "CCTV-1", "央视", "http://live.test/cctv1.m3u8")
        val episode = TvLivePlayAdapter.episodeOf(channel)

        assertNotNull("有地址的频道必须映射出播放器入参", episode)
        val mapped = episode!!
        assertEquals("http://live.test/cctv1.m3u8", mapped.playUrl)
        assertEquals("CCTV-1", mapped.name)
        // 直播只有一个"当前节目"：集数恒为 1，播放器选集抽屉因此不画。
        assertEquals(TvLivePlayAdapter.LIVE_EPISODE_INDEX, mapped.index)
        assertEquals(1, mapped.index)
        // 稳定键带 live: 前缀，与点播 stableKey 不撞。
        assertEquals("live:cctv1", mapped.stableKey)
        // lineRef.sourceId 用频道 id（日志归因键），lineName 用清洗后的分组。
        assertEquals("cctv1", mapped.lineRef.sourceId)
        assertEquals("央视", mapped.lineRef.lineName)
    }

    @Test
    fun requestCarriesLiveInfoLayerFieldsNotVodTitle() {
        val channel = liveChannel("hunan", "湖南卫视", "卫视", "http://live.test/hunan.ts")
            .copy(epgProgram = "歌手 2026", latencyMs = 320L)
        val request = TvLivePlayAdapter.requestOf(channel)

        assertTrue(request.canPlay)
        // 覆盖层信息层：直播形态只填 channelName，title 留空（否则同一句频道名会画两遍）。
        assertEquals("湖南卫视", request.channelName)
        assertEquals("歌手 2026", request.epgProgram)
        // 角标沿用直播面既有口径（存活/延时/冻结 + 延时毫秒）。
        assertEquals(channel.status.label, request.qualityLabel)
        assertEquals("320 ms", request.latencyLabel)
        // 原始流随请求下发，播放器用它自带的请求头，不再查点播订阅头。
        assertEquals("http://live.test/hunan.ts", request.stream?.url)
    }

    @Test
    fun latencyBadgeIsAbsentWhenNeverMeasured() {
        // §23 配套④：未测不写成 0 —— 没有测量值时不画 "0 ms" 角标。
        val unmeasured = liveChannel("cctv9", "CCTV-9", "央视", "http://live.test/cctv9")
        assertNull(request(unmeasured).latencyLabel)
        assertNull(TvLivePlayAdapter.latencyLabelOf(unmeasured.copy(latencyMs = -1L)))

        val measured = unmeasured.copy(latencyMs = 150L)
        assertEquals("150 ms", TvLivePlayAdapter.latencyLabelOf(measured))
    }

    @Test
    fun programLineFallsBackToG22CopyWhenChannelHasNoProgramme() {
        val noProgram = liveChannel("cctv2", "CCTV-2", "央视", "http://live.test/cctv2")
        assertNull(request(noProgram).epgProgram)
        // G22 那一句仍然只在 TvLiveCopy 一处，适配层不复制字面量。
        assertEquals("暂无节目单", noProgram.epgLine)
    }

    // ---- url 缺失兜底（四格判据②后半句：不崩） ----

    @Test
    fun channelWithoutAnyUrlMapsToNullEpisodeNotACrash() {
        val empty = liveChannel("broken", "坏频道", "地方", null)
        assertNull(TvLivePlayAdapter.episodeOf(empty))
        assertFalse(request(empty).canPlay)

        val blank = liveChannel("blank", "空串频道", "地方", "")
        assertNull(TvLivePlayAdapter.episodeOf(blank))
        assertFalse(request(blank).canPlay)

        val whitespace = liveChannel("ws", "空白频道", "地方", "   ")
        assertFalse(request(whitespace).canPlay)
    }

    @Test
    fun missingUrlRequestStillCarriesChannelIdentityForTheEmptyState() {
        // 兜底不是静默吞键：请求对象仍带频道名/角标，播放器据此画 G22 空态行。
        val empty = liveChannel("broken", "坏频道", "地方", null)
        val mapped = request(empty)
        assertFalse(mapped.canPlay)
        assertEquals("坏频道", mapped.channelName)
        assertEquals(empty.status.label, mapped.qualityLabel)
        assertNull(mapped.episode)
    }

    // ---- 播放地址来源：与直播面渲染同源，不二次择优 ----

    @Test
    fun playUrlIsTheFirstNonBlankStreamOfTheChannel() {
        val raw = IptvChannel(
            id = "multi",
            name = "多地址台",
            group = "地方",
            urls = listOf(
                StreamUrl(url = "http://live.test/a.ts", rank = 1),
                StreamUrl(url = "http://live.test/b.ts", rank = 2),
            ),
        )
        val channel = TvLiveCatalogLogic.build(listOf(raw)).channels.single()
        // ranking 层已排好序，直播面取首个（firstUrl），不自己再排一遍。
        assertEquals("http://live.test/a.ts", channel.playUrl)
        assertEquals("http://live.test/a.ts", request(channel).episode?.playUrl)
        assertTrue(channel.canPlay)
    }

    @Test
    fun buildPassesTheRawStreamThroughSoTheRowCanActuallyPlay() {
        val raw = IptvChannel(
            id = "cctv1",
            name = "CCTV-1",
            group = "央视",
            urls = listOf(StreamUrl(url = "http://live.test/cctv1", headers = mapOf("User-Agent" to "ua"), rank = 1)),
        )
        val channel = TvLiveCatalogLogic.build(listOf(raw)).channels.single()
        // 行模型此前没有地址字段（直播面从不播放），livplay_ 必须把它透传出来。
        assertEquals("http://live.test/cctv1", channel.stream?.url)
        assertEquals("ua", channel.stream?.headers?.get("User-Agent"))
        // 请求头随频道走，适配层原样带进请求，播放器不再查点播订阅头。
        assertEquals("ua", request(channel).stream?.headers?.get("User-Agent"))
    }

    @Test
    fun channelWithNoUrlsAtAllBuildsToANonPlayableRow() {
        val raw = IptvChannel(id = "nourl", name = "无地址台", group = "央视", urls = emptyList())
        val channel = TvLiveCatalogLogic.build(listOf(raw)).channels.single()
        assertNull(channel.stream)
        assertFalse(channel.canPlay)
        assertFalse(request(channel).canPlay)
    }

    // ---- helpers ----

    private fun liveChannel(
        id: String,
        name: String,
        group: String,
        url: String?,
    ): TvLiveChannel = TvLiveChannel(
        id = id,
        name = name,
        group = group,
        logo = null,
        latencyMs = 0L,
        status = TvLiveStatus.Unmeasured,
        stream = url?.let { StreamUrl(url = it, rank = 1) },
    )

    private fun request(channel: TvLiveChannel): TvLivePlayRequest =
        TvLivePlayAdapter.requestOf(channel)
}
