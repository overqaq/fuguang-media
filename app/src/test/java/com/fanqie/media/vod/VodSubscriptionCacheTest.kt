package com.fanqie.media.vod

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * Item 19 ④: subscription.json must be parsed once, off the main thread, and
 * shared by the catalog / detail / play / pool coordinators.
 */
class VodSubscriptionCacheTest {

    private fun subscription() = VodSubscription(
        version = 7,
        sources = emptyList(),
        hitProbes = emptyList(),
    )

    @After
    fun tearDown() {
        VodSubscriptionCache.resetForTest()
    }

    @Test
    fun loadsOnceAndReusesTheSameInstance() = runTest {
        VodSubscriptionCache.resetForTest()
        val loads = AtomicInteger()
        val expected = subscription()

        val first = VodSubscriptionCache.get {
            loads.incrementAndGet()
            expected
        }
        val second = VodSubscriptionCache.get {
            loads.incrementAndGet()
            expected
        }

        assertSame(expected, first)
        assertSame(expected, second)
        assertEquals(1, loads.get())
    }

    @Test
    fun concurrentCallersShareOneLoad() = runTest {
        VodSubscriptionCache.resetForTest()
        val loads = AtomicInteger()
        val expected = subscription()

        val results = coroutineScope {
            (1..8).map {
                async {
                    VodSubscriptionCache.get {
                        delay(20)
                        loads.incrementAndGet()
                        expected
                    }
                }
            }.awaitAll()
        }

        assertEquals(1, loads.get())
        results.forEach { assertSame(expected, it) }
    }

    @Test
    fun failedLoadIsNotCachedForever() = runTest {
        VodSubscriptionCache.resetForTest()
        val loads = AtomicInteger()

        val missing = VodSubscriptionCache.get {
            loads.incrementAndGet()
            null
        }
        val recovered = VodSubscriptionCache.get {
            loads.incrementAndGet()
            subscription()
        }

        assertNull(missing)
        assertEquals(subscription().version, recovered?.version)
        assertEquals(2, loads.get())
    }
}
