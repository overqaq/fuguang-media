package com.fanqie.media.crowd
import com.fanqie.media.core.SharedHttpClient
import com.fanqie.media.source.*
import java.io.File
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.*
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
object CrowdApi {
    val BASE_URL: String
        get() = com.fanqie.media.BuildConfig.SOURCES_BASE_URL.trimEnd('/')
    const val REPORTS_PATH = "/v1/reports"
    const val RANKING_PATH = "/v1/ranking"
    const val HEALTH_PATH = "/healthz"
    const val RANKING_TIMEOUT_MS = 5_000L
    const val REPORTS_TIMEOUT_MS = 10_000L
}
interface CrowdReportTransport {
    fun postReports(payloadJson: String): Result<Int>
    fun fetchRanking(): Result<String>
}
class HttpCrowdTransport(baseUrl: String = CrowdApi.BASE_URL) : CrowdReportTransport {
    private val base = baseUrl.trimEnd('/')
    private val json = "application/json; charset=utf-8".toMediaType()
    private val reportClient = SharedHttpClient.newBuilder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(CrowdApi.REPORTS_TIMEOUT_MS, TimeUnit.MILLISECONDS).retryOnConnectionFailure(true).build()
    private val rankingClient = reportClient.newBuilder().callTimeout(CrowdApi.RANKING_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
    override fun postReports(payloadJson: String): Result<Int> = runCatching {
        val builder = Request.Builder().url("$base${CrowdApi.REPORTS_PATH}").post(payloadJson.toRequestBody(json))
        SourceReportAuth.headers(SourceBuildConfig.reportSharedKey()).forEach { (name, value) -> builder.header(name, value)
        }
        reportClient.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            val body = response.body?.string().orEmpty()
            JSONObject(body).optInt("accepted", 0)
        }
    }
    override fun fetchRanking(): Result<String> = runCatching {
        val request = Request.Builder().url("$base${CrowdApi.RANKING_PATH}").get().build()
        rankingClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            response.body?.string().orEmpty()
        }
    }
}
interface CrowdLastSuccessStore {
    fun lastSuccessAtMs(): Long?
    fun setLastSuccessAtMs(value: Long)
}
class FileCrowdLastSuccessStore(private val file: File) : CrowdLastSuccessStore {
    override fun lastSuccessAtMs(): Long? = runCatching {
        if (!file.isFile) return null
        val value = JSONObject(file.readText()).optLong("lastSuccessAtMs", 0L)
        value.takeIf { it > 0L }
    }.getOrNull()
    override fun setLastSuccessAtMs(value: Long) {
        runCatching { file.parentFile?.mkdirs(); file.writeText(JSONObject().put("lastSuccessAtMs", value).toString()) }
    }
}
