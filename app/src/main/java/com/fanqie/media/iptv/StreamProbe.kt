package com.fanqie.media.iptv
import com.fanqie.media.core.SharedHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
class StreamProbe(private val timeoutMs: Long = com.fanqie.media.core.CoreConstants.STREAM_PROBE_TARGET_TIMEOUT_MS) {
    private val client = SharedHttpClient.newBuilder().connectTimeout(timeoutMs, TimeUnit.MILLISECONDS).readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .callTimeout(timeoutMs, TimeUnit.MILLISECONDS).followRedirects(true).followSslRedirects(true).retryOnConnectionFailure(false).build()
    fun probe(stream: StreamUrl): ProbeOutcome {
        val builder = Request.Builder().url(stream.url).header("User-Agent", stream.headers["User-Agent"] ?: DEFAULT_UA).header("Accept", "*/*")
        stream.headers.forEach { (key, value) ->
            if (!key.equals("User-Agent", true)) builder.header(key, value)
        }
        val started = System.nanoTime()
        return try {
            client.newCall(builder.build()).execute().use { response -> val code = response.code
                val contentType = response.header("Content-Type").orEmpty().lowercase()
                val length = response.body?.contentLength()?.takeIf { it >= 0 } ?: response.header("Content-Length")?.toLongOrNull() ?: -1L
                val snippet = runCatching { response.peekBody(128).string() }.getOrDefault("")
                val latencyMs = if (response.receivedResponseAtMillis > 0 && response.sentRequestAtMillis > 0) {
                    response.receivedResponseAtMillis - response.sentRequestAtMillis
                } else { (System.nanoTime() - started) / 1_000_000 }
                val alive = (code == 200 || code == 206) && !(contentType.startsWith("text/html") && !snippet.contains("#EXTM3U")) && (
                        contentType.startsWith("video/") || contentType.startsWith("audio/") ||
                            length > com.fanqie.media.core.CoreConstants.STREAM_PROBE_MIN_LENGTH_BYTES || contentType.contains("mpegurl") ||
                            snippet.contains("#EXTM3U"))
                ProbeOutcome(alive, code, contentType, length, latencyMs)
            }
        } catch (error: Exception) {
            ProbeOutcome(
                ok = false, code = 0, contentType = "", contentLength = -1, latencyMs = (System.nanoTime() - started) / 1_000_000,
                error = error.message ?: error.javaClass.simpleName)
        }
    }
    companion object { const val DEFAULT_UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36" }
}
