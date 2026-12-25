package com.fanqie.media.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceSecurityTest {

    @Test
    fun hmacSignatureRoundTripsAndRejectsTampering() {
        val key = "dev-secret"
        val body = """{"version":20261209,"sources":[]}"""
        val signature = SourceSignature.sign(body, key)

        assertTrue(signature.startsWith(SourceContract.SIGNATURE_PREFIX))
        assertTrue(SourceSignature.verify(body, signature, key))
        assertTrue(SourceSignature.verify(body, signature.removePrefix(SourceContract.SIGNATURE_PREFIX), key))
        assertFalse(SourceSignature.verify(body.replace("20261209", "20261210"), signature, key))
        assertFalse(SourceSignature.verify(body, signature, "other-key"))
        assertFalse(SourceSignature.verify(body, null, key))
    }

    @Test
    fun signatureIsDisabledWhenNoKeyIsConfigured() {
        assertTrue(SourceSignature.verify("anything", null, ""))
        assertTrue(SourceSignature.verify("anything", "garbage", "  "))
    }

    @Test
    fun versionGateOnlyChecksMinClientNotAnUpperBound() {
        // 20260034 is the real content hash as a large integer; it must pass.
        assertNull(SourceVersionPolicy.rejectReason("20260034", "0.4.3", "0.4.3"))
        assertNull(SourceVersionPolicy.rejectReason("20279999", "0.4.3", "0.4.3"))
        assertNull(SourceVersionPolicy.rejectReason("99999999999999999999999999", "", "0.4.3"))
        assertNull(SourceVersionPolicy.rejectReason("ff4f1eaf7605e105", "0.4.3", "0.4.3"))
        assertNull(SourceVersionPolicy.rejectReason("sha256:ff4f1eaf", "0.4.3", "0.4.3"))
        assertEquals(
            "min_client_too_high",
            SourceVersionPolicy.rejectReason("20260034", "0.5.0", "0.4.3"),
        )
        assertEquals(
            "version_missing",
            SourceVersionPolicy.rejectReason("", "", "0.4.3"),
        )
    }

    @Test
    fun contentHashVersionSkipsNumericSizeComparison() {
        assertNull(SourceVersionPolicy.rejectReason("ff4f1eaf7605e105", "0.4.3", "0.4.3"))
        assertNull(SourceVersionPolicy.rejectReason("sha256:ff4f1eaf", "0.4.3", "0.4.3"))
    }

    @Test
    fun dottedVersionComparisonIsNumeric() {
        assertTrue(SourceVersionPolicy.compareVersions("0.5.0", "0.4.3") > 0)
        assertTrue(SourceVersionPolicy.compareVersions("0.4.10", "0.4.9") > 0)
        assertEquals(0, SourceVersionPolicy.compareVersions("0.4.3", "0.4.3.0"))
        assertTrue(SourceVersionPolicy.compareVersions("1.0", "0.9.9") > 0)
    }

    @Test
    fun reportSharedKeyHeaderIsWiredOnlyWhenConfigured() {
        assertTrue(SourceReportAuth.headers("").isEmpty())
        assertTrue(SourceReportAuth.headers("   ").isEmpty())
        assertEquals(
            mapOf(SourceContract.REPORT_KEY_HEADER to "shh"),
            SourceReportAuth.headers("shh"),
        )
    }
}
