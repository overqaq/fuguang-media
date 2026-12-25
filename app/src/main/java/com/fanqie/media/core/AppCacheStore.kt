package com.fanqie.media.core

import android.content.Context
import coil.Coil
import coil.annotation.ExperimentalCoilApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

object AppCacheStore {
    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1_024L -> "$safe B"
            safe < 1_024L * 1_024L -> String.format(Locale.US, "%.1f KB", safe / 1_024.0)
            safe < 1_024L * 1_024L * 1_024L -> String.format(Locale.US, "%.1f MB", safe / (1_024.0 * 1_024.0))
            else -> String.format(Locale.US, "%.2f GB", safe / (1_024.0 * 1_024.0 * 1_024.0))
        }
    }

    suspend fun cacheSizeBytes(context: Context): Long = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        dirSize(app.cacheDir) + (app.externalCacheDir?.let(::dirSize) ?: 0L)
    }

    @OptIn(ExperimentalCoilApi::class)
    suspend fun clearCache(context: Context): Long = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val before = dirSize(app.cacheDir) + (app.externalCacheDir?.let(::dirSize) ?: 0L)
        runCatching {
            val loader = Coil.imageLoader(app)
            loader.memoryCache?.clear()
            loader.diskCache?.clear()
        }
        deleteChildren(app.cacheDir)
        app.externalCacheDir?.let(::deleteChildren)
        val after = dirSize(app.cacheDir) + (app.externalCacheDir?.let(::dirSize) ?: 0L)
        (before - after).coerceAtLeast(0L)
    }

    private fun dirSize(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(dir)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            val children = current.listFiles() ?: continue
            for (child in children) {
                if (child.isDirectory) stack.addLast(child)
                else total += child.length()
            }
        }
        return total
    }

    private fun deleteChildren(dir: File?) {
        val children = dir?.listFiles() ?: return
        for (child in children) {
            runCatching { child.deleteRecursively() }
        }
    }
}
