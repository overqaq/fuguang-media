package com.fanqie.media.consent

import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Compliance contract: the first launch has no consent marker and the crowd
 * toggle defaults to on, yet the gate must still refuse every upload until the
 * user agrees. Pure JVM tests; no DataStore or Android needed.
 */
class ConsentGateTest {

    private class FakeConsentState(
        private val granted: Boolean,
        private val crowdEnabled: Boolean,
    ) : ConsentState {
        override suspend fun consentGranted(): Boolean = granted

        override suspend fun crowdReportEnabled(): Boolean = crowdEnabled
    }

    @Test
    fun defaultsAreNoConsentAndCrowdReportingOn() {
        assertFalse(ConsentDefaults.CONSENT_GRANTED)
        assertTrue(ConsentDefaults.CROWD_REPORT_ENABLED)

        val freshInstall = ConsentUiState()
        assertFalse(freshInstall.granted)
        assertTrue(freshInstall.crowdReportEnabled)
    }

    @Test
    fun gateBlocksUploadsBeforeConsentEvenWhenTheToggleIsOn() = runBlocking {
        assertFalse(CrowdReportGate.mayReport(FakeConsentState(granted = false, crowdEnabled = true)))
    }

    @Test
    fun gateHonoursTheSettingsSwitchAfterConsent() = runBlocking {
        assertTrue(CrowdReportGate.mayReport(FakeConsentState(granted = true, crowdEnabled = true)))
        assertFalse(CrowdReportGate.mayReport(FakeConsentState(granted = true, crowdEnabled = false)))
    }

    @Test
    fun consentDateIsStoredAsTheLocalIsoDay() {
        // 2026-12-07T00:00:00Z is still the 7th in UTC.
        assertEquals(
            "2026-12-07",
            consentDate(1_796_601_600_000L, TimeZone.getTimeZone("UTC")),
        )
    }
}
