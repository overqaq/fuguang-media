package com.fanqie.media.source
import android.content.Context
import android.provider.Settings
import java.io.File
import java.util.UUID
object BootMarker {
    private val processFallback: String by lazy { "process-" + UUID.randomUUID().toString() }
    @Volatile private var cached: String? = null
    fun current(context: Context? = null): String {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val marker = readProcBootId() ?: readBootCount(context) ?: processFallback
            cached = marker
            return marker
        }
    }
    private fun readProcBootId(): String? = runCatching {
        val value = File("/proc/sys/kernel/random/boot_id").readText().trim()
        value.takeIf { it.isNotEmpty() }?.let { "boot-id:$it" }
    }.getOrNull()
    private fun readBootCount(context: Context?): String? {
        if (context == null) return null
        return runCatching {
            val count = Settings.Global.getInt(context.applicationContext.contentResolver, "boot_count", 0)
            count.takeIf { it > 0 }?.let { "boot-count:$it" }
        }.getOrNull()
    }
    internal fun resetForTests() { cached = null }
}
