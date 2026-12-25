package com.fanqie.media.source
import com.fanqie.media.core.SharedHttpClient
import java.util.concurrent.TimeUnit
import okhttp3.Request
data class SourceHttpResponse(val body: String, val headers: Map<String, String>)
fun interface SourceFetchTransport { fun fetch(url: String, timeoutMs: Long): Result<SourceHttpResponse> }
class OkHttpSourceTransport : SourceFetchTransport {
    private val client = SharedHttpClient.newBuilder().connectTimeout(SourceContract.TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(SourceContract.TIMEOUT_MS, TimeUnit.MILLISECONDS).callTimeout(SourceContract.TIMEOUT_MS, TimeUnit.MILLISECONDS).retryOnConnectionFailure(false)
        .build()
    override fun fetch(url: String, timeoutMs: Long): Result<SourceHttpResponse> = runCatching {
        val request = Request.Builder().url(url).header("Accept", "application/json").get().build()
        val callClient = if (timeoutMs == SourceContract.TIMEOUT_MS) {
            client
        } else { client.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build() }
        callClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            val body = response.body?.string() ?: error("empty body")
            val headers = buildMap {
                response.headers.forEach { (name, value) -> put(name, value) }
            }
            SourceHttpResponse(body, headers)
        }
    }
}
