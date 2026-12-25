package com.fanqie.media.core
import android.os.SystemClock
import android.util.Log
import com.fanqie.media.BuildConfig
object ColdStartTrace {
    const val TAG = "FanqieCold"
    private val processStartMs = SystemClock.elapsedRealtime()
    @Volatile private var firstFrameProcessMs = 0L
    fun mark(event: String, detail: String = "") {
        if (!BuildConfig.DEBUG) return
        val now = SystemClock.elapsedRealtime()
        val suffix = if (detail.isBlank()) "" else " $detail"
        Log.i(TAG, "COLD_METRIC event=$event t_ms=${now - processStartMs} up_ms=$now$suffix")
    }
    fun markFirstFrame(bootElapsedMs: Long, detail: String = "") {
        if (!BuildConfig.DEBUG) return
        val now = SystemClock.elapsedRealtime()
        firstFrameProcessMs = now
        val suffix = if (detail.isBlank()) "" else " $detail"
        Log.i(TAG, "COLD_METRIC event=iptv_first_frame t_ms=${now - processStartMs}" + " up_ms=$now boot_elapsed_ms=$bootElapsedMs$suffix")
    }
    fun sinceFirstFrameMs(): Long { val first = firstFrameProcessMs; return if (first == 0L) -1L else SystemClock.elapsedRealtime() - first }
}
