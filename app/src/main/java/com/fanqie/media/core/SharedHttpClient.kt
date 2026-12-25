package com.fanqie.media.core
import java.net.InetAddress
import java.util.concurrent.*
import okhttp3.*
object SharedHttpClient {
    private const val DNS_TTL_MS = 60_000L
    private const val DNS_MAX_ENTRIES = 256
    private data class DnsEntry(val addresses: List<InetAddress>, val expiresAtMs: Long)
    internal class CachingDns(
        private val delegate: Dns = Dns.SYSTEM,
        private val nowMs: () -> Long = { System.currentTimeMillis() },
        private val ttlMs: Long = DNS_TTL_MS,
    ) : Dns {
        private val cache = ConcurrentHashMap<String, DnsEntry>()
        override fun lookup(hostname: String): List<InetAddress> {
            val now = nowMs()
            cache[hostname]?.let { cached ->
                if (now < cached.expiresAtMs && cached.addresses.isNotEmpty()) { return cached.addresses }
            }
            val resolved = delegate.lookup(hostname)
            if (resolved.isNotEmpty()) {
                if (cache.size >= DNS_MAX_ENTRIES) { evictExpired(now); if (cache.size >= DNS_MAX_ENTRIES) cache.clear() }
                cache[hostname] = DnsEntry(resolved, now + ttlMs)
            }
            return resolved
        }
        fun clear() = cache.clear()
        private fun evictExpired(now: Long) {
            val iter = cache.entries.iterator()
            while (iter.hasNext()) { if (now >= iter.next().value.expiresAtMs) iter.remove() }
        }
    }
    private val sharedDns = CachingDns()
    private val sharedConnectionPool = ConnectionPool(maxIdleConnections = 24, keepAliveDuration = 5, timeUnit = TimeUnit.MINUTES)
    private val sharedDispatcher = Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 12 }
    val baseClient: OkHttpClient = OkHttpClient.Builder().connectionPool(sharedConnectionPool).dispatcher(sharedDispatcher).dns(sharedDns)
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).followRedirects(true).followSslRedirects(true).retryOnConnectionFailure(true).build()
    val imageClient: OkHttpClient = baseClient.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS)
        .build()
    fun newBuilder(): OkHttpClient.Builder = baseClient.newBuilder()
}
