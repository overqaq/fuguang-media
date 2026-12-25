package com.fanqie.media.core

import com.fanqie.media.iptv.NowClock
import com.fanqie.media.iptv.RankingStore
import java.io.File
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import okhttp3.Dns

class PerformanceInfraTest {
    @Test
    fun sharedHttpClientReusesSinglePoolAndDispatcher() {
        val derived = SharedHttpClient.newBuilder().build()
        assertSame(SharedHttpClient.baseClient.connectionPool, derived.connectionPool)
        assertSame(SharedHttpClient.baseClient.dispatcher, derived.dispatcher)
        assertSame(SharedHttpClient.baseClient.connectionPool, SharedHttpClient.imageClient.connectionPool)
        assertSame(SharedHttpClient.baseClient.dispatcher, SharedHttpClient.imageClient.dispatcher)
        assertTrue(SharedHttpClient.baseClient.dispatcher.maxRequests >= 64)
        assertTrue(SharedHttpClient.baseClient.dispatcher.maxRequestsPerHost >= 12)
    }

    @Test
    fun cachingDnsHitsWithinTtlAndRefreshesAfterExpiry() {
        var now = 1_000L
        val calls = AtomicInteger(0)
        val addr = InetAddress.getByAddress("example.test", byteArrayOf(127, 0, 0, 1))
        val delegate = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                calls.incrementAndGet()
                return listOf(addr)
            }
        }
        val dns = SharedHttpClient.CachingDns(delegate = delegate, nowMs = { now }, ttlMs = 5_000L)

        assertEquals(listOf(addr), dns.lookup("example.test"))
        assertEquals(1, calls.get())

        now += 4_999L
        assertEquals(listOf(addr), dns.lookup("example.test"))
        assertEquals(1, calls.get())

        now += 2L
        assertEquals(listOf(addr), dns.lookup("example.test"))
        assertEquals(2, calls.get())

        dns.clear()
        assertEquals(listOf(addr), dns.lookup("example.test"))
        assertEquals(3, calls.get())
    }

    @Test
    fun rankingStoreLazyLoadsAndPersistsMutations() {
        val tmp = File.createTempFile("rank-lazy-test", ".json").apply { delete() }
        try {
            val store = RankingStore(tmp, NowClock { 123_456L })
            assertTrue(store.load().channels.isEmpty())
            assertTrue(store.markSourceAlive("cctv1", "CCTV-1", "http://example.test/live.m3u8"))
            val reloaded = RankingStore(tmp, NowClock { 123_500L })
            val row = reloaded.channel("cctv1")
            assertEquals(1, row?.sources?.size)
            assertEquals(true, row?.sources?.first()?.ok)
        } finally {
            tmp.delete()
        }
    }
}
