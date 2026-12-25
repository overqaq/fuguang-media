package com.fanqie.media.core

import org.junit.Assert.assertEquals
import org.junit.Test

class AppCacheStoreTest {
    @Test
    fun formatsByteSizesHumanReadably() {
        assertEquals("0 B", AppCacheStore.formatBytes(-50L))
        assertEquals("512 B", AppCacheStore.formatBytes(512L))
        assertEquals("1.5 KB", AppCacheStore.formatBytes(1_536L))
        assertEquals("12.5 MB", AppCacheStore.formatBytes((12.5 * 1_024 * 1_024).toLong()))
        assertEquals("1.25 GB", AppCacheStore.formatBytes((1.25 * 1_024 * 1_024 * 1_024).toLong()))
    }
}
