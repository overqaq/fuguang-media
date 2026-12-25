package com.fanqie.media.ui.phone
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.request.ImageRequest
import coil.size.Precision
@Composable internal fun PosterImage(
    url: String?,
    modifier: Modifier = Modifier.fillMaxSize(),
    contentDescription: String? = null,
    contentScale: ContentScale = ContentScale.Crop,
    widthPx: Int = 0,
    heightPx: Int = 0,
    allowHardware: Boolean = true,
    loading: (@Composable () -> Unit)? = { PosterSkeleton() },
    error: @Composable () -> Unit,) {
    if (url.isNullOrBlank()) {
        Box(modifier, contentAlignment = Alignment.Center) { error() }
        return
    }
    val context = LocalContext.current
    val request = remember(context, url, widthPx, heightPx, allowHardware) {
        ImageRequest.Builder(context).data(url).allowHardware(allowHardware).apply {
            if (widthPx > 0 && heightPx > 0) size(widthPx, heightPx)
            precision(Precision.INEXACT)
        }.build()
    }
    var state by remember(url) { mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty) }
    Box(modifier, contentAlignment = Alignment.Center) {
        AsyncImage(request, contentDescription, Modifier.fillMaxSize(), contentScale = contentScale, onState = { state = it })
        when (state) {
            is AsyncImagePainter.State.Error -> error()
            is AsyncImagePainter.State.Success -> Unit
            else -> loading?.invoke()
        }
    }
}
