package com.fanqie.media.source

import com.fanqie.media.iptv.IptvChannel
import com.fanqie.media.iptv.StreamUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Static review: channel_sources must be rank-ordered, not playback-ordered. */
class SourceMappingTest {

    private fun entry(channelId: String, rank: Int, url: String) = SourceEntry(
        sourceId = "$channelId#$rank",
        url = url,
        channelId = channelId,
        rank = rank,
        state = SourceState.ALIVE,
    )

    @Test
    fun mapsByRankEvenWhenPlaybackOrderIsReversed() {
        val first = "http://a.example/1.m3u8"
        val second = "http://b.example/1.m3u8"
        val policy = SourcePolicy(
            version = "20260034",
            fetchedElapsedMs = 1L,
            entries = listOf(
                entry("cctv4", 1, first),
                entry("cctv4", 2, second),
            ),
        )
        val channel = IptvChannel(
            id = "cctv4",
            name = "CCTV-4",
            group = "央视",
            urls = listOf(
                StreamUrl(url = second, rank = 1), // playback/ranking order
                StreamUrl(url = first, rank = 2),
            ),
        )

        assertEquals(
            listOf("cctv4#1", "cctv4#2"),
            SourceMapping.channelSources(listOf(channel), policy)["cctv4"],
        )
    }

    @Test
    fun unmatchedChannelsDoNotCreateAnEmptyMapping() {
        val policy = SourcePolicy("20260034", 1L, listOf(entry("cctv4", 1, "http://a.example/1.m3u8")))
        val unmatched = IptvChannel(
            id = "cctv9",
            name = "CCTV-9",
            group = "央视",
            urls = listOf(StreamUrl(url = "http://other.example/1.m3u8")),
        )
        assertTrue(SourceMapping.channelSources(listOf(unmatched), policy).isEmpty())
    }

    @Test
    fun duplicateUrlsCollapseToOneSourceId() {
        val url = "http://a.example/1.m3u8"
        val policy = SourcePolicy("20260034", 1L, listOf(entry("cctv4", 1, url)))
        val channel = IptvChannel(
            id = "cctv4",
            name = "CCTV-4",
            group = "央视",
            urls = listOf(StreamUrl(url = url), StreamUrl(url = url)),
        )
        assertEquals(
            listOf("cctv4#1"),
            SourceMapping.channelSources(listOf(channel), policy)["cctv4"],
        )
    }
}
