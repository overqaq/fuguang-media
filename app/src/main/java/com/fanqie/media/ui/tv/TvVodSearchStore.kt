package com.fanqie.media.ui.tv
import android.content.Context
import com.fanqie.media.vod.*
class TvVodSearchStore(context: Context) {
    private val store = VodSearchHistoryStore(context)
    fun load(): List<String> = store.load()
    fun add(raw: String): List<String> = store.add(raw)
}
