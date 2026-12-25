package com.fanqie.media.iptv
import android.util.Log
import com.fanqie.media.core.SharedHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
class EpgLoader {
    private val client = SharedHttpClient.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(com.fanqie.media.core.CoreConstants.EPG_LOAD_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
    fun load(url: String?): Result<EpgIndexParser.Index> {
        if (url.isNullOrBlank()) { Log.i(TAG, "EPG_LOAD skip reason=no_url"); return Result.failure(IllegalArgumentException("no_url")) }
        return runCatching {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) error("http=${response.code}")
                val body = response.body?.string() ?: error("empty_body")
                val index = EpgIndexParser.parse(body) ?: error("parse_fail")
                Log.i(
                    TAG,
                    "EPG_LOAD ok bytes=${body.toByteArray().size} channels=${index.channels.size} " + "declared=${index.declaredChannelCount} conserved=${index.countConserved} " + "dates=${index.dates} url=$url"
                )
                index
            }
        }.onFailure {
            Log.w(TAG, "EPG_LOAD fail err=${it.message} url=$url")
        }
    }
    companion object { const val TAG = "FanqieBoot" }
}
