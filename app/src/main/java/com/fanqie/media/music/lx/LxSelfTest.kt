package com.fanqie.media.music.lx
import android.content.Context
import android.util.Log
import kotlinx.coroutines.*
import org.json.JSONObject
object LxSelfTest {
    private const val TAG = "FanqieRoute"
    private const val DIR = "lx"
    private const val VIP_TITLE = "晴天"
    private const val VIP_ARTIST = "周杰伦"
    private const val VIP_SOURCE_ID = "186016"
    suspend fun run(context: Context): List<String> = withContext(Dispatchers.IO) {
        val names = context.assets.list(DIR)?.sorted().orEmpty()
        Log.i(TAG, "MUSIC_LX_TEST scripts=${names.joinToString(",")}")
        names.mapNotNull { name ->
            if (!name.endsWith(".js")) return@mapNotNull null
            val raw = runCatching { context.assets.open("$DIR/$name").reader().readText() }.getOrNull() ?: return@mapNotNull null
            val script = LxScript.parse(name.removeSuffix(".js"), raw) ?: return@mapNotNull null.also { Log.w(TAG, "MUSIC_LX_TEST script=$name 不是洛雪脚本") }
            val runtime = LxRuntime(script)
            val outcome = runCatching {
                runtime.init().getOrThrow()
                val info = JSONObject().put("type", "320k").put("quality", "320k").put("source", "wy").put(
                    "musicInfo",
                    JSONObject().put("name", VIP_TITLE).put("singer", VIP_ARTIST).put("source", "wy").put("id", VIP_SOURCE_ID).put("mid", "").put("albumName", "叶惠美")
                ).toString()
                runtime.musicUrl("wy", info).getOrThrow()
            }
            runtime.close()
            val url = outcome.getOrNull()?.musicUrl()
            Log.i(
                TAG,
                "MUSIC_LX_TEST script=${script.id} ok=${if (url != null) 1 else 0} " + "err=${outcome.exceptionOrNull()?.message?.take(120) ?: ""} " + "url=${url?.take(120) ?: ""}"
            )
            "$name -> ${url?.take(60) ?: outcome.exceptionOrNull()?.message?.take(60)}"
        }
    }
}
