package com.fanqie.media.consent
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.*
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
private val Context.consentDataStore: DataStore<Preferences> by preferencesDataStore(name = "user_consent")
object ConsentDefaults {
    const val CONSENT_GRANTED = false
    const val CROWD_REPORT_ENABLED = true
}
data class ConsentUiState(
    val granted: Boolean = ConsentDefaults.CONSENT_GRANTED, val consentDate: String? = null,
    val crowdReportEnabled: Boolean = ConsentDefaults.CROWD_REPORT_ENABLED)
interface ConsentState {
    suspend fun consentGranted(): Boolean
    suspend fun crowdReportEnabled(): Boolean
}
object CrowdReportGate {
    suspend fun mayReport(state: ConsentState): Boolean = state.consentGranted() && state.crowdReportEnabled()
}
fun consentDate(nowMillis: Long, zone: TimeZone = TimeZone.getDefault()): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = zone }
        .format(Date(nowMillis))
class ConsentStore(context: Context) : ConsentState {
    private val dataStore: DataStore<Preferences> = context.applicationContext.consentDataStore
    val state: Flow<ConsentUiState> = dataStore.data.catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }.map { prefs -> ConsentUiState(
            granted = prefs[CONSENT_GRANTED] ?: ConsentDefaults.CONSENT_GRANTED, consentDate = prefs[CONSENT_DATE],
            crowdReportEnabled = prefs[CROWD_REPORT_ENABLED] ?: ConsentDefaults.CROWD_REPORT_ENABLED)
        }
    suspend fun grantConsent(date: String = consentDate(System.currentTimeMillis())) {
        dataStore.edit { prefs -> prefs[CONSENT_GRANTED] = true
            prefs[CONSENT_DATE] = date
        }
    }
    suspend fun setCrowdReportEnabled(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[CROWD_REPORT_ENABLED] = enabled
        }
    }
    override suspend fun consentGranted(): Boolean = state.first().granted
    override suspend fun crowdReportEnabled(): Boolean = state.first().crowdReportEnabled
    private companion object {
        val CONSENT_GRANTED = booleanPreferencesKey("consent_granted")
        val CONSENT_DATE = stringPreferencesKey("consent_date")
        val CROWD_REPORT_ENABLED = booleanPreferencesKey("crowd_report_enabled")
    }
}
