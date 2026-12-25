package com.fanqie.media.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Contract field mapping and the all-or-nothing validation rule. */
class SourceParserTest {

    private fun json(
        version: String = "20261209",
        minClient: String = "0.4.0",
        sources: String = """{"sourceId":"src-a","url":"http://a.example/1.m3u8"}""",
    ) = """{"version":$version,"min_client_version":"$minClient","categories":{"iptv":{"url":"asset://iptv/cn_prefiltered.m3u","epg":"http://epg.example/e.xml","sources":[$sources]}}}"""

    @Test
    fun parsesAllContractFields() {
        val payload = SourceParser.parseNetwork(
            json(
                sources = """{"sourceId":"src-a","url":"http://a.example/1.m3u8","channelId":"cctv1","name":"CCTV-1","state":"frozen","retryAfterMs":1800000,"retryAt":1796600000000,"regionMedianMs":138,"sampleCount":17,"lastVerifiedAt":1796500000000,"hot":true}""",
            ),
        ).getOrThrow()
        val row = payload.sources.single()

        assertEquals("20261209", payload.version)
        assertEquals("0.4.0", payload.minClientVersion)
        assertEquals("src-a", row.sourceId)
        assertEquals("cctv1", row.channelId)
        assertEquals("CCTV-1", row.name)
        assertEquals(SourceState.FROZEN, row.state)
        assertEquals(1_800_000L, row.retryAfterMs)
        assertEquals(1_796_600_000_000L, row.retryAt)
        assertEquals(138L, row.regionMedianMs)
        assertEquals(17, row.sampleCount)
        assertEquals(1_796_500_000_000L, row.lastVerifiedAt)
        assertEquals(true, row.hot)
    }

    @Test
    fun missingStateMeansAliveAndMissingRetryMeansZero() {
        val row = SourceParser.parseNetwork(json()).getOrThrow().sources.single()
        assertEquals(SourceState.ALIVE, row.state)
        assertEquals(0L, row.retryAfterMs)
        assertEquals(0L, row.retryAt)
    }

    @Test
    fun sampleCountAcceptsLegacySamplesName() {
        val row = SourceParser.parseNetwork(
            json(sources = """{"sourceId":"src-a","url":"http://a.example/1.m3u8","samples":6}"""),
        ).getOrThrow().sources.single()
        assertEquals(6, row.sampleCount)
    }

    @Test
    fun sampleCountWinsOverLegacySamplesWhenBothExist() {
        val row = SourceParser.parseNetwork(
            json(
                sources = """{"sourceId":"src-a","url":"http://a.example/1.m3u8","sampleCount":9,"samples":6}""",
            ),
        ).getOrThrow().sources.single()
        assertEquals(9, row.sampleCount)
    }

    @Test
    fun unknownStateFallsBackToAliveWithAWarningWithoutDroppingThePackage() {
        val warnings = mutableListOf<String>()
        val payload = SourceParser.parseNetwork(
            json(
                sources = """{"sourceId":"src-a","url":"http://a.example/1.m3u8","state":"weird"}""",
            ),
            onUnknownState = { warnings += it },
        ).getOrThrow()

        assertEquals(1, payload.sources.size)
        assertEquals(SourceState.ALIVE, payload.sources.single().state)
        assertEquals(listOf("weird"), warnings)
    }

    @Test
    fun degradedStateIsParsedAsItsOwnValue() {
        val warnings = mutableListOf<String>()
        val payload = SourceParser.parseNetwork(
            json(
                sources = """{"sourceId":"src-a","url":"http://a.example/1.m3u8","state":"degraded","retryAfterMs":900000}""",
            ),
            onUnknownState = { warnings += it },
        ).getOrThrow()

        val row = payload.sources.single()
        assertEquals(SourceState.DEGRADED, row.state)
        assertEquals(900_000L, row.retryAfterMs)
        assertTrue("known state must not warn", warnings.isEmpty())
    }

    @Test
    fun unknownStateInChannelsShapeAlsoFallsBackToAlive() {
        val warnings = mutableListOf<String>()
        val json = """{"version":"20260034","categories":{"iptv":{"channels":[{"id":"cctv4","urls":[{"rank":1,"url":"http://a.example/1.m3u8","state":"future_state"}]}]}}}"""
        val payload = SourceParser.parseNetwork(json, onUnknownState = { warnings += it }).getOrThrow()

        assertEquals(SourceState.ALIVE, payload.sources.single().state)
        assertEquals(listOf("future_state"), warnings)
    }

    @Test
    fun unknownStateDoesNotRelaxStructuralValidation() {
        val result = SourceParser.parseNetwork(
            json(sources = """{"sourceId":"src-a","url":"not-a-url","state":"weird"}"""),
            onUnknownState = { },
        )
        assertTrue("a bad URL must still reject the package", result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("url") == true)
    }

    @Test
    fun nullAndBlankStatesStayAliveWithoutWarning() {
        val warnings = mutableListOf<String>()
        val rows = listOf(
            """{"sourceId":"null","url":"http://a.example/1.m3u8","state":null}""",
            """{"sourceId":"blank","url":"http://b.example/1.m3u8","state":"  "}""",
        ).joinToString(",")
        val payload = SourceParser.parseNetwork(json(sources = rows), onUnknownState = { warnings += it })
            .getOrThrow()

        assertEquals(listOf(SourceState.ALIVE, SourceState.ALIVE), payload.sources.map { it.state })
        assertTrue("missing/blank is the documented default, not an unknown", warnings.isEmpty())
    }

    @Test
    fun negativeRetryRejectsTheWholePackage() {
        assertTrue(
            SourceParser.parseNetwork(
                json(sources = """{"sourceId":"src-a","url":"http://a.example/1.m3u8","retryAfterMs":-1}"""),
            ).isFailure,
        )
    }

    @Test
    fun duplicateSourceIdIsTolerated() {
        // A registry id is a provider, not a per-URL key; two channels may share
        // one id.  The URL remains the policy key.
        val rows = listOf(
            """{"sourceId":"same","url":"http://a.example/1.m3u8"}""",
            """{"sourceId":"same","url":"http://b.example/1.m3u8"}""",
        ).joinToString(",")
        val payload = SourceParser.parseNetwork(json(sources = rows)).getOrThrow()
        assertEquals(2, payload.sources.size)
        assertEquals(listOf("same", "same"), payload.sources.map { it.sourceId })
    }

    @Test
    fun missingUrlOrVersionRejectsTheWholePackage() {
        assertTrue(
            SourceParser.parseNetwork(
                json(sources = """{"sourceId":"src-a"}"""),
            ).isFailure,
        )
        assertTrue(SourceParser.parseNetwork(json(version = "null")).isFailure)
    }

    @Test
    fun topLevelSourcesArrayIsAcceptedForBackendVariants() {
        val payload = SourceParser.parseNetwork(
            """{"version":20261209,"sources":[{"sourceId":"src-a","url":"http://a.example/1.m3u8"}]}""",
        ).getOrThrow()
        assertEquals(1, payload.sources.size)
    }

    @Test
    fun sourceIdIsDerivedDeterministicallyWhenServerOmitsIt() {
        val text = json(sources = """{"url":"http://a.example/1.m3u8"}""")
        val first = SourceParser.parseNetwork(text).getOrThrow().sources.single().sourceId
        val second = SourceParser.parseNetwork(text).getOrThrow().sources.single().sourceId
        assertTrue(first.startsWith("src-"))
        assertEquals(first, second)
    }

    @Test
    fun builtinWithoutSourcesIsAValidEmptyRegistry() {
        val payload = SourceParser.parseBuiltin(
            """{"version":20261206,"min_client":"0.5.0","categories":{"iptv":{"url":"asset://iptv/cn_prefiltered.m3u","epg":"http://epg"}}}""",
        )
        assertEquals("20261206", payload.version)
        assertTrue(payload.sources.isEmpty())
        assertEquals("asset://iptv/cn_prefiltered.m3u", payload.subscription.assetUrl)
    }

    @Test
    fun brokenBuiltinFallsBackToHardcodedSubscription() {
        val payload = SourceParser.parseBuiltin("{not json")
        assertEquals("0", payload.version)
        assertTrue(payload.sources.isEmpty())
        assertEquals(SourceContract.DEFAULT_IPTV.assetUrl, payload.subscription.assetUrl)
    }

    @Test
    fun versionAndRegionMetadataAreParsed() {
        val payload = SourceParser.parseNetwork(
            """{"version":"20261209","min_client":"0.4.0","generatedAt":1796600000,"expiresAt":1796700000,"region":{"province":"广东","carrier":"电信"},"alive":100,"deadCount":2,"categories":{"iptv":{"sources":[{"sourceId":"src-a","url":"http://a.example/1.m3u8"}]}}}""",
        ).getOrThrow()
        assertEquals("20261209", payload.version)
        assertEquals(1_796_600_000L, payload.generatedAt)
        assertEquals("广东/电信", payload.region)
        assertEquals(100, payload.alive)
        assertEquals(2, payload.deadCount)
        assertEquals(1, payload.sources.size)
    }

    @Test
    fun emptyNetworkSourcesRejectsWholePackage() {
        val result = SourceParser.parseNetwork(
            """{"version":20261209,"categories":{"iptv":{"sources":[]}}}""",
        )
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("empty") == true)
    }

    private fun realFixture(): String =
        checkNotNull(javaClass.classLoader?.getResource("item18_vps_payload_sample.json")) {
            "missing real payload fixture"
        }.readText()

    /**
     * Current real /v1/sources snapshot captured 2026-12-09 15:43:53 GMT
     * (340 channels / 1020 URLs / 253 alive / 767 frozen).  The S2 backend now
     * emits the same rows with `state=degraded`; rewriting only that token
     * gives the exact 253 alive / 767 degraded / 0 dead payload from the
     * taskbook, so this guards both the live structure and forward-compatible
     * state parsing.
     */
    private fun realLiveFixture(): String =
        checkNotNull(javaClass.classLoader?.getResource("state_compat_live_1020.json")) {
            "missing live real payload fixture"
        }.readText()

    /**
     * A deliberately "ahead of the client" payload: unknown top-level/nested
     * fields, unknown enum values (`zombie`, `hologram`) and one channel with
     * 50 URLs.  It must parse as a whole with WARNs, not fall back.
     */
    private fun futureFixture(): String =
        checkNotNull(javaClass.classLoader?.getResource("state_compat_future_payload.json")) {
            "missing future payload fixture"
        }.readText()

    @Test
    fun parsesTheCurrentRealPayloadWithDegradedStates() {
        val live = realLiveFixture()
        val degraded = live.replace("\"state\":\"frozen\"", "\"state\":\"degraded\"")
        assertEquals(
            "the rewritten fixture must differ only in the state token",
            767,
            live.split("\"state\":\"frozen\"").size - 1,
        )

        val liveFieldWarnings = mutableListOf<String>()
        val livePayload = SourceParser.parseNetwork(
            live,
            onUnknownField = { scope, name -> liveFieldWarnings += "$scope.$name" },
        ).getOrThrow()
        assertEquals(340, livePayload.sources.map { it.channelId }.distinct().size)
        assertEquals(1020, livePayload.sources.size)
        assertEquals(253, livePayload.sources.count { it.state == SourceState.ALIVE })
        assertEquals(767, livePayload.sources.count { it.state == SourceState.FROZEN })
        assertTrue(
            "known-but-unused live fields (logo/group/evidence) must not WARN: $liveFieldWarnings",
            liveFieldWarnings.isEmpty(),
        )

        val warnings = mutableListOf<String>()
        val payload = SourceParser.parseNetwork(
            degraded,
            onUnknownState = { warnings += it },
            onUnknownField = { scope, name -> liveFieldWarnings += "$scope.$name" },
        ).getOrThrow()

        assertEquals(340, payload.sources.map { it.channelId }.distinct().size)
        assertEquals(1020, payload.sources.size)
        val byState = payload.sources.groupingBy { it.state }.eachCount()
        assertEquals(253, byState[SourceState.ALIVE])
        assertEquals(767, byState[SourceState.DEGRADED])
        assertEquals(null, byState[SourceState.DEAD])
        assertEquals(null, byState[SourceState.FROZEN])
        assertTrue("degraded is a known state now", warnings.isEmpty())
        assertTrue(
            "degraded wire must not warn on known fields: $liveFieldWarnings",
            liveFieldWarnings.isEmpty(),
        )
    }

    @Test
    fun futurePayloadUnknownsWarnButStillParseAllFiftyUrls() {
        val stateWarnings = mutableListOf<String>()
        val fieldWarnings = mutableListOf<String>()
        val payload = SourceParser.parseNetwork(
            futureFixture(),
            onUnknownState = { stateWarnings += it },
            onUnknownField = { scope, name -> fieldWarnings += "$scope.$name" },
        ).getOrThrow()

        // Whole package survived: 1 channel x 50 URLs, ranks intact.
        assertEquals("20300101", payload.version)
        assertEquals(50, payload.sources.size)
        assertEquals((1..50).toList(), payload.sources.map { it.rank })
        assertEquals("future1#1", payload.sources.first().sourceId)
        assertEquals("future1#50", payload.sources.last().sourceId)
        assertEquals(setOf("future1"), payload.hotChannelIds)
        assertEquals("广东/电信", payload.region)

        // Unknown enum values degrade to ALIVE with one WARN each.
        assertEquals(SourceState.ALIVE, payload.sources.single { it.rank == 1 }.state)
        assertEquals(SourceState.ALIVE, payload.sources.single { it.rank == 3 }.state)
        assertEquals(SourceState.DEGRADED, payload.sources.single { it.rank == 2 }.state)
        assertEquals(listOf("zombie", "hologram"), stateWarnings)

        // Unknown fields are ignored with a WARN at every parsed level.
        assertEquals(
            setOf(
                "root.futureField",
                "root.future_enum",
                "categories.futureCategory",
                "categories.iptv.futureIptvField",
                "channels[0].futureChannelField",
                "channels[0].urls[0].futureUrlField",
                "channels[0].urls[4].futureUrlField2",
            ),
            fieldWarnings.toSet(),
        )
        // The 49 healthy rows stay ALIVE; only the explicit degraded row is
        // deprioritised, and no row becomes unusable.
        assertEquals(49, payload.sources.count { it.state == SourceState.ALIVE })
        assertEquals(1, payload.sources.count { it.state == SourceState.DEGRADED })
    }

    @Test
    fun parsesRealChannelsShapeAndDerivesStableSourceIds() {
        val payload = SourceParser.parseNetwork(realFixture()).getOrThrow()

        assertEquals("20260034", payload.version)
        assertEquals("0.4.3", payload.minClientVersion)
        assertEquals(6, payload.sources.size)
        assertEquals(setOf("cctv4"), payload.hotChannelIds)
        assertEquals(
            listOf("cctv4#1", "cctv4#2", "cctv4#3", "cctv16#1", "cctv16#2", "cctv16#3"),
            payload.sources.map { it.sourceId },
        )
        val first = payload.sources.first()
        assertEquals("cctv4", first.channelId)
        assertEquals(1, first.rank)
        assertEquals("tvbox-live", first.name)
        assertEquals(SourceState.ALIVE, first.state)
        assertEquals(0L, first.retryAfterMs)
        assertEquals(0, first.sampleCount)
        assertNull(first.regionMedianMs)
        assertEquals(true, first.hot)
        // cctv16 is explicitly non-hot in the real payload.
        assertEquals(false, payload.sources.last().hot)
        assertEquals("asset://iptv/cn_prefiltered.m3u", payload.subscription.assetUrl)
    }

    @Test
    fun realChannelsShapeBadUrlRejectsWholePackage() {
        val broken = realFixture().replace(
            "http://221.226.51.220:50081/newlive/live/hls/4/live.m3u8",
            "not-a-url",
        )
        assertTrue(SourceParser.parseNetwork(broken).isFailure)
    }

    @Test
    fun realChannelsShapeEmptyUrlsRejectsWholePackage() {
        val broken = """{"version":"20260034","categories":{"iptv":{"channels":[{"id":"cctv4","hot":true,"urls":[]}]}}}"""
        assertTrue(SourceParser.parseNetwork(broken).isFailure)
    }

    @Test
    fun realChannelsShapeDuplicateRankRejectsWholePackage() {
        val broken = """{"version":"20260034","categories":{"iptv":{"channels":[{"id":"cctv4","urls":[{"rank":1,"url":"http://a.example/1.m3u8"},{"rank":1,"url":"http://b.example/1.m3u8"}]}]}}}"""
        assertTrue(SourceParser.parseNetwork(broken).isFailure)
    }

    @Test
    fun realChannelsShapeDuplicateChannelIdRejectsWholePackage() {
        val broken = """{"version":"20260034","categories":{"iptv":{"channels":[{"id":"cctv4","urls":[{"rank":1,"url":"http://a.example/1.m3u8"}]},{"id":"cctv4","urls":[{"rank":1,"url":"http://b.example/1.m3u8"}]}]}}}"""
        assertTrue(SourceParser.parseNetwork(broken).isFailure)
    }

    @Test
    fun realChannelsShapeMissingStateIsAliveAndMissingRetryIsZero() {
        val json = """{"version":"20260034","categories":{"iptv":{"channels":[{"id":"cctv4","urls":[{"rank":1,"url":"http://a.example/1.m3u8"}]}]}}}"""
        val row = SourceParser.parseNetwork(json).getOrThrow().sources.single()
        assertEquals(SourceState.ALIVE, row.state)
        assertEquals(0L, row.retryAfterMs)
        assertNull(row.regionMedianMs)
        assertEquals(0, row.sampleCount)
    }

    @Test
    fun missingEpgFallsBackToTheBuiltinDefault() {
        val payload = SourceParser.parseNetwork(
            """{"version":20261209,"categories":{"iptv":{"url":"asset://iptv/cn_prefiltered.m3u","sources":[{"sourceId":"src-a","url":"http://a.example/1.m3u8"}]}}}""",
        ).getOrThrow()
        assertEquals(SourceContract.DEFAULT_IPTV.epgUrl, payload.subscription.epgUrl)
    }
}
