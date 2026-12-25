package com.fanqie.media.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Static review F-01: only the bundled asset M3U is consumed this round. */
class SourceM3uPolicyTest {

    @Test
    fun assetUrlsStayAsRequested() {
        val asset = "asset://iptv/cn_prefiltered.m3u"
        assertTrue(SourceM3uPolicy.isBundled(asset))
        assertEquals(asset, SourceM3uPolicy.effectiveAssetUrl(asset))
    }

    @Test
    fun remoteOrBlankUrlsAreIgnoredAndFallBackToTheBundledAsset() {
        assertFalse(SourceM3uPolicy.isBundled("http://evil.example/test.m3u"))
        assertEquals(
            SourceM3uPolicy.BUNDLED_M3U,
            SourceM3uPolicy.effectiveAssetUrl("http://evil.example/test.m3u"),
        )
        assertEquals(
            SourceM3uPolicy.BUNDLED_M3U,
            SourceM3uPolicy.effectiveAssetUrl("https://cdn.example/live.m3u"),
        )
        assertEquals(
            SourceM3uPolicy.BUNDLED_M3U,
            SourceM3uPolicy.effectiveAssetUrl(""),
        )
    }

    @Test
    fun hostIsExtractedForAReadableIgnoreLog() {
        assertEquals("evil.example", SourceM3uPolicy.hostOf("http://evil.example/test.m3u"))
        assertEquals("cdn.example", SourceM3uPolicy.hostOf("https://cdn.example/live.m3u"))
        assertNull(SourceM3uPolicy.hostOf("not a url"))
    }
}
