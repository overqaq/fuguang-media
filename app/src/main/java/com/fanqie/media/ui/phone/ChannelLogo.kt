package com.fanqie.media.ui.phone
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.fanqie.media.core.IoGuard
import com.fanqie.media.ui.theme.FanqieColors
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
@Composable fun ChannelLogo(name: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val logos by produceState(initialValue = ChannelLogoAssets.peek(), context.applicationContext) {
        if (value == null) value = ChannelLogoAssets.load(context.applicationContext)
    }
    val url = logos?.get(name)
    Box(modifier = modifier.clip(MaterialTheme.shapes.small).background(FanqieColors.SurfaceHigh), contentAlignment = Alignment.Center) {
        if (url == null) {
            LogoInitial(name)
        } else {
            val request = remember(context, url) { ImageRequest.Builder(context).data(url).size(168, 152).precision(Precision.INEXACT).build() }
            SubcomposeAsyncImage(
                model = request,
                contentDescription = null,
                modifier = Modifier.fillMaxSize().padding(4.dp),
                contentScale = ContentScale.Fit,
                loading = { LogoInitial(name) },
                error = { LogoInitial(name) },)
        }
    }
}
@Composable private fun LogoInitial(name: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = name.trim().take(1).uppercase(), style = MaterialTheme.typography.titleSmall, color = FanqieColors.OnSurfaceVariant, maxLines = 1,
            overflow = TextOverflow.Clip)
    }
}
internal object ChannelLogoAssets {
    private const val TAG = "FanqieRoute"
    private const val ASSET = "iptv/logos.json"
    @Volatile private var cache: Map<String, String>? = null
    private val mutex = Mutex()
    fun peek(): Map<String, String>? = cache
    suspend fun load(context: Context): Map<String, String> {
        cache?.let { return it }
        return mutex.withLock {
            cache ?: withContext(Dispatchers.IO) { parse(context) }.also { cache = it }
        }
    }
    private fun parse(context: Context): Map<String, String> {
        IoGuard.warnIfMainThread(TAG, ASSET)
        return runCatching {
            context.assets.open(ASSET).bufferedReader().use { reader -> val root = JSONObject(reader.readText())
                buildMap {
                    val keys = root.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val value = root.optString(key)
                        if (value.isNotBlank()) put(key, value)
                    }
                }
            }
        }.getOrDefault(emptyMap())
    }
}
