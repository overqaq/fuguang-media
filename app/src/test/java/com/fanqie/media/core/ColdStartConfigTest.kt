package com.fanqie.media.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ColdStartConfigTest {
    @Test
    fun onValuesMapToTrue() {
        assertEquals(true, ColdStartConfig.parseLazyVodOrNull("1"))
        assertEquals(true, ColdStartConfig.parseLazyVodOrNull("true"))
        assertEquals(true, ColdStartConfig.parseLazyVodOrNull(" ON "))
        assertEquals(true, ColdStartConfig.parseLazyVodOrNull("yes"))
    }

    @Test
    fun offValuesMapToFalse() {
        assertEquals(false, ColdStartConfig.parseLazyVodOrNull("0"))
        assertEquals(false, ColdStartConfig.parseLazyVodOrNull("false"))
        assertEquals(false, ColdStartConfig.parseLazyVodOrNull(" OFF "))
        assertEquals(false, ColdStartConfig.parseLazyVodOrNull("no"))
    }

    @Test
    fun blankAndNullAreUnset() {
        assertNull(ColdStartConfig.parseLazyVodOrNull(null))
        assertNull(ColdStartConfig.parseLazyVodOrNull(""))
        assertNull(ColdStartConfig.parseLazyVodOrNull("   "))
    }

    @Test
    fun malformedValueFallsBackToBuildDefault() {
        assertEquals(true, ColdStartConfig.parseLazyVod("wat", fallback = true))
        assertEquals(false, ColdStartConfig.parseLazyVod("2", fallback = false))
    }

    @Test
    fun validOverrideBeatsBuildDefault() {
        assertEquals(false, ColdStartConfig.parseLazyVod("0", fallback = true))
        assertEquals(true, ColdStartConfig.parseLazyVod("1", fallback = false))
    }

    @Test
    fun rapidWindowOverrideRequiresAPositiveNumber() {
        assertEquals(1_500L, ColdStartConfig.parseWindowMsOrNull("1500"))
        assertEquals(900L, ColdStartConfig.parseWindowMsOrNull(" 900 "))
        assertNull(ColdStartConfig.parseWindowMsOrNull("0"))
        assertNull(ColdStartConfig.parseWindowMsOrNull("-5"))
        assertNull(ColdStartConfig.parseWindowMsOrNull("fast"))
        assertNull(ColdStartConfig.parseWindowMsOrNull(""))
        assertNull(ColdStartConfig.parseWindowMsOrNull(null))
    }
}
