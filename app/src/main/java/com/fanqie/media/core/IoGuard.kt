package com.fanqie.media.core
import android.os.Looper
import android.util.Log
object IoGuard {
    const val MAIN_THREAD_ASSET_READ = "MAIN_THREAD_ASSET_READ"
    fun warnIfMainThread(tag: String, asset: String) {
        val main = Looper.getMainLooper() ?: return
        if (Looper.myLooper() == main) { Log.w(tag, "$MAIN_THREAD_ASSET_READ asset=$asset", Throwable("main-thread asset read")) }
    }
}
