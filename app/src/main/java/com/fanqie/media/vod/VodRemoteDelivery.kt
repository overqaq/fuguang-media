package com.fanqie.media.vod
import com.fanqie.media.source.*
import org.json.JSONObject
data class VodRemotePayload(override val version: String, override val minClientVersion: String, val subscription: VodSubscription, override val generatedAt: Long = 0L) : TieredDocument {
    override val entryCount: Int get() = subscription.sources.size
}
object VodWireParser : TieredWireParser<VodRemotePayload> {
    override fun parseNetwork(json: String): Result<VodRemotePayload> = runCatching {
        val root = JSONObject(json)
        val subscription = VodSubscription.parseRemote(json)
        VodRemotePayload(
            version = subscription.version.toString(),
            minClientVersion = root.optString("min_client_version").ifBlank { root.optString("min_client") }.trim(),
            subscription = subscription,
            generatedAt = root.optLong("generatedAt", 0L),)
    }
    override fun parseBuiltin(json: String?): VodRemotePayload {
        val subscription = if (json.isNullOrBlank()) {
            VodSubscription(version = 0, sources = emptyList(), hitProbes = emptyList())
        } else { VodSubscription.parse(json) }
        return VodRemotePayload(version = subscription.version.toString(), minClientVersion = "", subscription = subscription)
    }
}
