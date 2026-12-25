package com.fanqie.media.iptv

import com.fanqie.media.source.SourceMeta
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Item 18 persistence traps: region median must never become `latency_ms`, the
 * snapshot version stays 1, and the new channel→source map is written.
 */
class RankingStoreSourceMetaTest {

    private val url = "http://a.example/1.m3u8"
    private val file: File = File.createTempFile("item18-ranks", ".json").apply { delete() }
    private val clock = NowClock { 5_000L }
    private val channel = IptvChannel(
        id = "cctv1",
        name = "CCTV-1",
        group = "央视",
        urls = listOf(StreamUrl(url = url, source = "test", rank = 1)),
    )
    private val meta = mapOf(url to SourceMeta("src-a", regionMedianMs = 138L, samples = 17))

    @After
    fun cleanUp() {
        file.delete()
        File(file.parentFile, "${file.name}.tmp").delete()
    }

    @Test
    fun regionMedianNeverEntersLatency() {
        val ranking = RankingEngine.rankMeasured(
            channel = channel,
            previous = null,
            outcomes = emptyMap(),
            measuredAt = 1_000L,
            meta = meta,
        )
        val row = ranking.sources.single()
        assertEquals(0L, row.latencyMs)
        assertEquals(138L, row.regionMedianMs)
        assertEquals(RankOrigin.REGION, row.origin)
        assertEquals(17, row.samples)
        assertEquals("src-a", row.sourceId)

        val applied = RankingEngine.applyChannel(channel, ranking)
        assertEquals(0L, applied.urls.single().latencyMs)

        RankingStore(file, clock).merge(listOf(ranking), fullScan = true)
        val text = file.readText()
        assertTrue(text.contains("\"latency_ms\":0"))
        assertTrue(text.contains("\"region_median_ms\":138"))
        assertTrue(text.contains("\"version\":1"))
        assertTrue(text.contains("\"source_id\":\"src-a\""))
        assertTrue(text.contains("\"origin\":\"region\""))
        assertTrue(text.contains("\"samples\":17"))
    }

    @Test
    fun localMeasurementWinsAndRegionMedianStaysSeparate() {
        val ranking = RankingEngine.rankMeasured(
            channel = channel,
            previous = null,
            outcomes = mapOf(
                url to ProbeOutcome(
                    ok = true,
                    code = 200,
                    contentType = "video/mp2t",
                    contentLength = 0L,
                    latencyMs = 42L,
                ),
            ),
            measuredAt = 2_000L,
            meta = meta,
        )
        val row = ranking.sources.single()
        assertEquals(42L, row.latencyMs)
        assertEquals(138L, row.regionMedianMs)
        assertEquals(RankOrigin.LOCAL, row.origin)
        assertFalse(row.latencyMs == row.regionMedianMs)
        assertEquals(42L, RankingEngine.applyChannel(channel, ranking).urls.single().latencyMs)
    }

    @Test
    fun channelSourceMapIsPersistedAndIdempotent() {
        val store = RankingStore(file, clock)
        assertTrue(store.annotateSources(meta, mapOf("cctv1" to listOf("src-a"))))

        val reopened = RankingStore(file, clock)
        assertEquals(listOf("src-a"), reopened.load().channelSources["cctv1"])
        assertEquals(RankingStore.SNAPSHOT_VERSION, reopened.load().version)
        assertFalse(reopened.annotateSources(meta, mapOf("cctv1" to listOf("src-a"))))
        val text = file.readText()
        assertTrue(text.contains("\"channel_sources\""))
        assertTrue(text.contains("src-a"))
    }

    @Test
    fun firstFrameLocalProofPersistsForAServerDeadRow() {
        val store = RankingStore(file, clock)
        store.merge(
            listOf(
                ChannelRanking(
                    channelId = "cctv1",
                    channelName = "CCTV-1",
                    sources = listOf(
                        RankedSource(
                            url = url,
                            ok = false,
                            latencyMs = 0L,
                            measuredAt = 0L,
                            origin = RankOrigin.NONE,
                        ),
                    ),
                    updatedAt = 0L,
                ),
            ),
            fullScan = false,
        )

        assertTrue(store.markSourceAlive("cctv1", "CCTV-1", url))

        val row = RankingStore(file, clock).load().channels.getValue("cctv1").sources.single()
        assertTrue(row.ok)
        assertEquals(5_000L, row.measuredAt)
        assertEquals(RankOrigin.NONE, row.origin)
        // Already proven locally: no redundant write.
        assertFalse(store.markSourceAlive("cctv1", "CCTV-1", url))
    }

    @Test
    fun firstFrameOverrideCreatesAColdChannelRow() {
        val store = RankingStore(file, clock)
        assertTrue(store.markSourceAlive("cctv9", "CCTV-9", url))

        val row = RankingStore(file, clock)
            .load()
            .channels
            .getValue("cctv9")
            .sources
            .single()
        assertTrue(row.ok)
        assertEquals(5_000L, row.measuredAt)
        assertEquals(RankOrigin.NONE, row.origin)
    }

    @Test
    fun firstFrameOverrideKeepsExistingMeasuredLatency() {
        val store = RankingStore(file, clock)
        store.merge(
            listOf(
                ChannelRanking(
                    channelId = "cctv1",
                    channelName = "CCTV-1",
                    sources = listOf(
                        RankedSource(
                            url = url,
                            ok = false,
                            latencyMs = 42L,
                            measuredAt = 1_000L,
                            origin = RankOrigin.LOCAL,
                        ),
                    ),
                    updatedAt = 1_000L,
                ),
            ),
            fullScan = false,
        )

        assertTrue(store.markSourceAlive("cctv1", "CCTV-1", url))

        val row = RankingStore(file, clock).load().channels.getValue("cctv1").sources.single()
        assertTrue(row.ok)
        assertEquals(42L, row.latencyMs)
        assertEquals(5_000L, row.measuredAt)
        assertEquals(RankOrigin.LOCAL, row.origin)
    }

    @Test
    fun emptyMappingKeepsExistingChannelSources() {
        val store = RankingStore(file, clock)
        assertTrue(store.annotateSources(meta, mapOf("cctv1" to listOf("src-a"))))

        // Cache/builtin tier has no matching URLs; empty input must not wipe.
        assertFalse(store.annotateSources(emptyMap(), emptyMap()))
        assertEquals(
            listOf("src-a"),
            RankingStore(file, clock).load().channelSources["cctv1"],
        )

        // Metadata can refresh while the old map is preserved.
        store.annotateSources(meta, emptyMap())
        assertEquals(
            listOf("src-a"),
            RankingStore(file, clock).load().channelSources["cctv1"],
        )
    }

    @Test
    fun incrementalRankWithNullMedianClearsOldPrior() {
        val previous = ChannelRanking(
            channelId = "cctv1",
            channelName = "CCTV-1",
            sources = listOf(
                RankedSource(
                    url = url,
                    ok = true,
                    latencyMs = 42L,
                    measuredAt = 1_000L,
                    sourceId = "old-id",
                    origin = RankOrigin.LOCAL,
                    samples = 17,
                    regionMedianMs = 138L,
                ),
            ),
            updatedAt = 1_000L,
        )
        val ranking = RankingEngine.rankMeasured(
            channel = channel,
            previous = previous,
            outcomes = emptyMap(),
            measuredAt = 2_000L,
            meta = mapOf(url to SourceMeta("cctv4#1", regionMedianMs = null, samples = 0)),
        )
        val row = ranking.sources.single()
        assertEquals(42L, row.latencyMs)
        assertEquals(1_000L, row.measuredAt)
        assertEquals("cctv4#1", row.sourceId)
        assertEquals(0, row.samples)
        assertNull(row.regionMedianMs)
        assertEquals(RankOrigin.LOCAL, row.origin)
    }

    @Test
    fun annotateNullMedianClearsOldRegionPriorAndOrigin() {
        val ranking = ChannelRanking(
            channelId = "cctv1",
            channelName = "CCTV-1",
            sources = listOf(
                RankedSource(
                    url = url,
                    ok = false,
                    latencyMs = 0L,
                    measuredAt = 0L,
                    sourceId = "old-id",
                    origin = RankOrigin.REGION,
                    samples = 17,
                    regionMedianMs = 138L,
                ),
            ),
            updatedAt = 0L,
        )
        RankingStore(file, clock).merge(listOf(ranking), fullScan = false)
        RankingStore(file, clock).annotateSources(
            mapOf(url to SourceMeta("cctv4#1", regionMedianMs = null, samples = 0)),
            mapOf("cctv1" to listOf("cctv4#1")),
        )

        val row = RankingStore(file, clock).load().channels.getValue("cctv1").sources.single()
        assertEquals("cctv4#1", row.sourceId)
        assertEquals(0, row.samples)
        assertNull(row.regionMedianMs)
        assertEquals(RankOrigin.NONE, row.origin)
    }

    @Test
    fun mappingUpdatesEvenWhenVersionDidNotChange() {
        val store = RankingStore(file, clock)
        store.annotateSources(meta, mapOf("cctv1" to listOf("cctv1#1")))
        store.annotateSources(meta, mapOf("cctv1" to listOf("cctv1#2")))
        assertEquals(
            listOf("cctv1#2"),
            RankingStore(file, clock).load().channelSources["cctv1"],
        )
    }

    @Test
    fun annotateDoesNotInventAMeasurement() {
        val ranking = ChannelRanking(
            channelId = "cctv1",
            channelName = "CCTV-1",
            sources = listOf(
                RankedSource(
                    url = url,
                    ok = false,
                    latencyMs = 0L,
                    measuredAt = 0L,
                    origin = RankOrigin.NONE,
                ),
            ),
            updatedAt = 0L,
        )
        RankingStore(file, clock).merge(listOf(ranking), fullScan = false)
        RankingStore(file, clock).annotateSources(meta, mapOf("cctv1" to listOf("src-a")))

        val row = RankingStore(file, clock).load().channels.getValue("cctv1").sources.single()
        assertEquals(0L, row.latencyMs)
        assertEquals(0L, row.measuredAt)
        assertEquals(138L, row.regionMedianMs)
        assertEquals(RankOrigin.REGION, row.origin)
        assertEquals(17, row.samples)
    }

    @Test
    fun legacySnapshotWithoutNewFieldsStillLoads() {
        file.writeText(
            """{"version":1,"updated_at":123,"channels":{"cctv1":{"channel_id":"cctv1","channel_name":"CCTV-1","updated_at":123,"sources":[{"url":"$url","ok":true,"latency_ms":120,"measured_at":1000}]}}}""",
        )
        val store = RankingStore(file, clock)
        val snapshot = store.load()
        val row = snapshot.channels.getValue("cctv1").sources.single()

        assertEquals(RankingStore.SNAPSHOT_VERSION, snapshot.version)
        assertEquals(120L, row.latencyMs)
        assertEquals("", row.sourceId)
        assertEquals(RankOrigin.LOCAL, row.origin)
        assertEquals(0, row.samples)
        assertNull(row.regionMedianMs)
        assertTrue(snapshot.channelSources.isEmpty())
    }

    @Test
    fun snapshotVersionConstantStaysOne() {
        assertEquals(1, RankingStore.SNAPSHOT_VERSION)
    }
}
