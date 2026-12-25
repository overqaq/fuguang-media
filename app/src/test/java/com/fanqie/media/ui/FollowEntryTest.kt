package com.fanqie.media.ui

import com.fanqie.media.vod.MediaSummary
import com.fanqie.media.vod.MediaType
import org.junit.Assert.*
import org.junit.Test

class FollowEntryTest {
    private val show = MediaSummary("key", "merge", "剧集", 2026, MediaType.TV,
        null, null, null, null, 1, null, emptyList())
    private val entry = FollowEntry(show, acknowledged = 4, latest = 4, checked = 0)

    @Test fun newEpisodesStayUnreadUntilOpened() {
        val update = entry.observed(6, opened = false)
        assertTrue(update.changed)
        assertEquals(4, update.acknowledged)
        assertFalse(update.observed(6, opened = true).changed)
    }

    @Test fun shorterSourceCannotClearOrRollBackAnUpdate() {
        val update = entry.observed(6, opened = false)
        assertEquals(update, update.observed(0, opened = false))
        assertEquals(update, update.observed(2, opened = true))
        assertTrue(update.observed(5, opened = true).changed)
    }

    @Test fun openingAnUpdatedDetailCountsAsSeen() {
        val opened = entry.observed(8, opened = true)
        assertEquals(8, opened.latest)
        assertEquals(8, opened.acknowledged)
        assertFalse(opened.changed)
    }
}
