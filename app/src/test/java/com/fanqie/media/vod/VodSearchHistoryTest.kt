package com.fanqie.media.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 三端共享点播搜索历史/热词口径的纯逻辑回归。 */
class VodSearchHistoryTest {

    @Test
    fun normalizeQueryTrimsCollapsesWhitespaceAndCapsLength() {
        assertEquals("狂 飙", VodSearchHistory.normalizeQuery("  狂   飙  "))
        assertEquals("", VodSearchHistory.normalizeQuery("   "))
        val long = "一".repeat(VodSearchHistory.QUERY_MAX_CHARS + 10)
        assertEquals(VodSearchHistory.QUERY_MAX_CHARS, VodSearchHistory.normalizeQuery(long).length)
    }

    @Test
    fun rememberMovesQueryToFrontDedupesAndCapsAtLimit() {
        var history = emptyList<String>()
        history = VodSearchHistory.remember(history, " 狂飙 ")
        history = VodSearchHistory.remember(history, "繁花")
        history = VodSearchHistory.remember(history, "狂飙")
        assertEquals(listOf("狂飙", "繁花"), history)
        repeat(12) { index -> history = VodSearchHistory.remember(history, "剧 $index") }
        assertEquals(VodSearchHistory.LIMIT, history.size)
        assertEquals("剧 11", history.first())
        // 空白查询不新增条目，只做既有条目的归一化去重。
        assertEquals(history, VodSearchHistory.remember(history, "   "))
    }

    @Test
    fun textRoundTripKeepsDistinctValidQueriesWithinLimit() {
        val history = listOf(" 狂飙 ", "繁花", "狂飙", "")
        assertEquals("狂飙\n繁花", VodSearchHistory.toText(history))
        assertEquals(listOf("狂飙", "繁花"), VodSearchHistory.fromText(" 狂飙 \n繁花\n狂飙\n"))
        assertTrue(VodSearchHistory.fromText(null).isEmpty())
        assertTrue(VodSearchHistory.fromText("   ").isEmpty())
        val many = (1..12).map { "剧$it" }
        val stored = VodSearchHistory.fromText(VodSearchHistory.toText(many))
        assertEquals(VodSearchHistory.LIMIT, stored.size)
        assertEquals(many.take(VodSearchHistory.LIMIT), stored)
        // 兜底热词与电视端原有口径一致。
        assertEquals(listOf("狂飙", "繁花", "庆余年"), VodSearchHistory.DEFAULT_HOT)
    }
}
