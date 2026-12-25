package com.fanqie.media.ui.phone
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import coil.size.Precision
import com.fanqie.media.R
import com.fanqie.media.ui.theme.*
import com.fanqie.media.vod.MediaSummary
@Composable fun VodPosterCard(item: MediaSummary, modifier: Modifier = Modifier, titleMaxLines: Int = 2, onClick: (() -> Unit)? = null) {
    val playLabel = stringResource(R.string.vod_play_action)
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val clickable = if (onClick == null) {
        Modifier
    } else { Modifier.clickable(interactionSource = interactionSource, indication = LocalIndication.current, onClickLabel = playLabel, onClick = onClick) }
    Column(
        modifier = modifier.onFocusChanged { focused = it.isFocused }.then(clickable).cardFocusPressMotion(focused, pressed).semantics {
                contentDescription = buildString {
                    append(item.title)
                    item.year?.let { append("，").append(it) }
                }
            },) {
        Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(TvDimens.PosterAspectRatio).clip(MaterialTheme.shapes.medium)
                .background(FanqieColors.SurfaceContainer).border(1.dp, FanqieColors.CinemaGlassBorder, MaterialTheme.shapes.medium),
        ) {
            PosterImage(item.cover, widthPx = 360, heightPx = 480) { MonogramPoster(item.title) }
        }
        Spacer(Modifier.height(Space.s))
        Text(text = item.title, style = MaterialTheme.typography.titleSmall, color = FanqieColors.OnSurface, maxLines = titleMaxLines, overflow = TextOverflow.Ellipsis)
        item.year?.let { year -> Spacer(Modifier.height(2.dp))
            Text(
                text = year.toString(), style = MaterialTheme.typography.labelSmall.copy(lineHeight = 18.sp), color = FanqieColors.OnSurfaceVariant,
                maxLines = if (LocalDensity.current.fontScale >= PhonePosterMetrics.LARGE_FONT_SCALE) 2 else 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
@Composable fun MonogramPoster(title: String, modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize().background(FanqieColors.SurfaceHigh), contentAlignment = Alignment.Center) {
        Text(text = monogram(title), style = MaterialTheme.typography.headlineSmall, color = FanqieColors.Primary)
    }
}
@Composable fun PosterSkeleton(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxSize().background(FanqieColors.SurfaceContainer),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.size(36.dp).clip(MaterialTheme.shapes.small).background(FanqieColors.SurfaceHigh),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "浮", style = MaterialTheme.typography.labelLarge, color = FanqieColors.Outline)
        }
    }
}
fun monogram(title: String): String = title.firstOrNull { it.isLetterOrDigit() }?.toString() ?: "影"
@Composable fun VodHomeSkeletonRow() {
    val fontScale = LocalDensity.current.fontScale
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier.padding(horizontal = Space.l).width(96.dp).height(16.dp).clip(MaterialTheme.shapes.extraSmall)
                .background(FanqieColors.SurfaceContainer),)
        Spacer(Modifier.height(Space.m))
        Row(modifier = Modifier.padding(horizontal = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            repeat(4) {
                Column(modifier = Modifier.width(PhonePosterMetrics.posterCardWidth(screenWidthDp, fontScale))) {
                    Box(modifier = Modifier.fillMaxWidth().aspectRatio(TvDimens.PosterAspectRatio).clip(MaterialTheme.shapes.medium).background(FanqieColors.SurfaceContainer))
                    Spacer(Modifier.height(Space.s))
                    Box(modifier = Modifier.fillMaxWidth(0.8f).height(12.dp).clip(MaterialTheme.shapes.extraSmall).background(FanqieColors.SurfaceContainer))
                }
            }
        }
    }
}
