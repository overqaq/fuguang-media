package com.fanqie.media.music

import org.junit.Assert.assertEquals
import org.junit.Test

class MusicSearchRankTracksTest {

    private fun track(id: String, title: String, artist: String, album: String = ""): MusicTrack =
        MusicTrack(
            stableKey = "k_$id",
            sourceId = "kg",
            extId = id,
            title = title,
            artist = artist,
            album = album,
            durationMs = 180_000L,
            cover = null,
        )

    @Test
    fun relevantTitleMatchesRankAboveUnrelatedFallbackSongs() {
        val raw = listOf(
            track("1", "我的天空", "南征北战NZBZ", "青春派"),
            track("2", "CCTV新闻联播片头", "孟卫东", ""),
            track("3", "青花瓷", "周杰伦", "我很忙"),
            track("4", "CCTV", "CCTV Allstars", ""),
        )
        val ranked = MusicSearchRank.rankTracks(raw, "CCTV")
        assertEquals("CCTV", ranked[0].title)
        assertEquals("CCTV新闻联播片头", ranked[1].title)
    }

    @Test
    fun preservesOriginalOrderAmongEqualScores() {
        val raw = listOf(
            track("1", "晴天", "周杰伦", "叶惠美"),
            track("2", "晴天", "翻唱歌手", ""),
        )
        val ranked = MusicSearchRank.rankTracks(raw, "晴天")
        assertEquals("周杰伦", ranked[0].artist)
    }
}
