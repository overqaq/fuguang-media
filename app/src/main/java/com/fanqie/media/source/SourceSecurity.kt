package com.fanqie.media.source
import java.nio.charset.StandardCharsets
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
object SourceSignature {
    fun sign(body: String, key: String): String = SourceContract.SIGNATURE_PREFIX + hmacSha256Hex(body, key)
    fun verify(body: String, signatureHeader: String?, key: String): Boolean {
        if (key.isBlank()) return true
        if (signatureHeader.isNullOrBlank()) return false
        val candidate = signatureHeader.trim().removePrefix(SourceContract.SIGNATURE_PREFIX).removePrefix("sha256=").trim().lowercase()
        if (candidate.isEmpty()) return false
        return constantTimeEquals(candidate, hmacSha256Hex(body, key))
    }
    fun hmacSha256Hex(body: String, key: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
        val digest = mac.doFinal(body.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { byte -> (byte.toInt() and 0xff).toString(16).padStart(2, '0')
        }
    }
    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (index in a.indices) { diff = diff or (a[index].code xor b[index].code) }
        return diff == 0
    }
}
object SourceVersionPolicy {
    fun rejectReason(version: String, minClientVersion: String, clientVersion: String): String? {
        if (version.isBlank()) return "version_missing"
        if (minClientVersion.isNotBlank() && compareVersions(minClientVersion, clientVersion) > 0) { return "min_client_too_high" }
        return null
    }
    fun staleReject(incomingGeneratedAt: Long, lastAppliedGeneratedAt: Long): String? {
        if (incomingGeneratedAt <= 0L || lastAppliedGeneratedAt <= 0L) return null
        return if (incomingGeneratedAt < lastAppliedGeneratedAt) "stale_payload" else null
    }
    fun compareVersions(left: String, right: String): Int {
        val a = components(left)
        val b = components(right)
        for (index in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(index) { 0 }
            val y = b.getOrElse(index) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }
    private fun components(value: String): List<Int> = Regex("[0-9]+").findAll(value).mapNotNull { it.value.toIntOrNull() }.toList()
}
object SourceReportAuth {
    fun headers(sharedKey: String): Map<String, String> = if (sharedKey.isBlank()) {
            emptyMap()
        } else { mapOf(SourceContract.REPORT_KEY_HEADER to sharedKey) }
}
