package com.fanqie.media.feedback

import android.content.Context
import android.os.Build
import android.util.Log
import com.fanqie.media.BuildConfig
import com.fanqie.media.core.SharedHttpClient
import com.fanqie.media.source.SourceBuildConfig
import com.fanqie.media.source.SourceReportAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

class FeedbackClient(
    context: Context,
    private val baseUrl: String = BuildConfig.SOURCES_BASE_URL,
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val httpClient by lazy {
        SharedHttpClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    /** Per-installation private random token so each user can only view their own replies. */
    fun clientToken(): String {
        val existing = prefs.getString(KEY_CLIENT_TOKEN, null)?.trim().orEmpty()
        if (existing.length >= 16) return existing
        val bytes = ByteArray(12)
        SecureRandom().nextBytes(bytes)
        val created = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString(KEY_CLIENT_TOKEN, created).apply()
        return created
    }

    fun lastSeenReplyAt(): String = prefs.getString(KEY_LAST_SEEN_REPLY_AT, "").orEmpty()

    fun markRepliesSeen(records: List<FeedbackRecord>) {
        val latest = FeedbackContract.latestReplyTimestamp(records)
        if (latest.isNotBlank() && latest > lastSeenReplyAt()) {
            prefs.edit().putString(KEY_LAST_SEEN_REPLY_AT, latest).apply()
        }
    }

    suspend fun submit(draft: FeedbackDraft, platform: String): FeedbackSubmitState {
        FeedbackContract.validate(draft)?.let { return FeedbackSubmitState.Error(it) }
        val now = System.currentTimeMillis()
        val lastSent = prefs.getLong(KEY_LAST_SENT_MS, 0L)
        val waitSec = FeedbackContract.cooldownRemainingSec(lastSent, now)
        if (waitSec > 0) {
            return FeedbackSubmitState.Error("提交太频繁了，请 ${waitSec} 秒后再试")
        }
        val url = FeedbackContract.resolveSubmitUrl(baseUrl)
        if (url.isEmpty()) {
            return FeedbackSubmitState.Error("未配置反馈服务器地址")
        }
        val token = clientToken()
        val model = listOf(Build.MANUFACTURER, Build.MODEL)
            .map { it.orEmpty().trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(" ")
        val payload = FeedbackContract.buildPayloadJson(
            draft = draft,
            appVersion = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE,
            platform = platform,
            deviceModel = model.ifBlank { "Android" },
            androidSdk = Build.VERSION.SDK_INT,
            clientToken = token,
        )
        return withContext(Dispatchers.IO) {
            runCatching {
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Fuguang/${BuildConfig.VERSION_NAME}")
                    .header(FeedbackContract.TOKEN_HEADER, token)
                    .post(payload.toRequestBody(jsonMediaType))
                SourceReportAuth.headers(SourceBuildConfig.reportSharedKey()).forEach { (k, v) ->
                    reqBuilder.header(k, v)
                }
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val serverErr = runCatching { JSONObject(body).optString("error") }.getOrNull().orEmpty()
                        error(serverErr.ifBlank { "服务器响应异常（HTTP ${resp.code}）" })
                    }
                    val id = runCatching { JSONObject(body).optString("id") }.getOrNull().orEmpty()
                    prefs.edit().putLong(KEY_LAST_SENT_MS, System.currentTimeMillis()).apply()
                    Log.i(TAG, "FEEDBACK_SENT platform=$platform category=${draft.category.wire} id=$id")
                    FeedbackSubmitState.Success(id)
                }
            }.getOrElse { err ->
                Log.w(TAG, "FEEDBACK_FAIL err=${err.message}")
                FeedbackSubmitState.Error(err.message ?: "发送失败，请检查网络后重试")
            }
        }
    }

    suspend fun fetchMine(): Result<List<FeedbackRecord>> {
        val url = FeedbackContract.resolveMineUrl(baseUrl)
        if (url.isEmpty()) return Result.success(emptyList())
        val token = clientToken()
        return withContext(Dispatchers.IO) {
            runCatching {
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Fuguang/${BuildConfig.VERSION_NAME}")
                    .header(FeedbackContract.TOKEN_HEADER, token)
                    .get()
                SourceReportAuth.headers(SourceBuildConfig.reportSharedKey()).forEach { (k, v) ->
                    reqBuilder.header(k, v)
                }
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    FeedbackContract.parseMineResponse(resp.body?.string().orEmpty())
                }
            }
        }
    }

    companion object {
        private const val TAG = "FanqieFeedback"
        private const val PREFS_NAME = "fanqie_feedback"
        private const val KEY_LAST_SENT_MS = "last_sent_ms"
        private const val KEY_CLIENT_TOKEN = "client_token"
        private const val KEY_LAST_SEEN_REPLY_AT = "last_seen_reply_at"
    }
}
