package com.fanqie.media.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The three-round bug: P5 handed the chosen source to P6 without telling it the
 * tap was explicit, so `VOD_SOURCE_PREF_SKIP` demoted a manually picked source.
 * These tests pin the request that MainActivity now forwards.
 */
class VodDetailPlayRequestTest {

    private fun summary() = MediaSummary(
        stableKey = "stable-1",
        mergeKey = "流浪地球:2019",
        title = "流浪地球",
        year = 2019,
        mediaType = MediaType.MOVIE,
        cover = null,
        rating = null,
        region = null,
        remarks = null,
        sourceCount = 1,
        bestLine = null,
        genres = emptyList(),
    )

    private fun detail(manualPick: Boolean, sourceId: String? = "src-modu") = VodDetailUi(
        active = true,
        summary = summary(),
        selectedSourceId = sourceId,
        selectedEpisodeIndex = 2,
        manualSourcePick = manualPick,
    )

    @Test
    fun autoSelectedSourceIsNotExplicit() {
        val request = detail(manualPick = false).playRequest()!!
        assertEquals("src-modu", request.sourceId)
        assertFalse(request.explicitSource)
    }

    @Test
    fun userTappedSourceIsExplicit() {
        val request = detail(manualPick = true).playRequest()!!
        assertEquals(2, request.episodeIndex)
        assertTrue(request.explicitSource)
    }

    @Test
    fun manualFlagWithoutASelectedSourceCannotBeExplicit() {
        val request = detail(manualPick = true, sourceId = null).playRequest()!!
        assertNull(request.sourceId)
        assertFalse(request.explicitSource)
    }

    @Test
    fun noSummaryMeansNoPlayRequest() {
        assertNull(VodDetailUi(active = true).playRequest())
    }
}
