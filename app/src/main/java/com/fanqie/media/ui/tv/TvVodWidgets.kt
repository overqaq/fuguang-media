package com.fanqie.media.ui.tv
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.Dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.fanqie.media.ui.theme.*
import com.fanqie.media.vod.MediaSummary
import java.util.Locale
@Composable internal fun TvVodPill(label: String, fill: Color, textColor: Color, focused: Boolean, modifier: Modifier = Modifier, minWidth: Boolean = true) {
    val dimens = TvDimens.LocalTvScaled.current
    val pillHeight = TvDimens.rememberTextHeldHeight(dimens.controlHeight, TvType.Label)
    Box(
        modifier = modifier.then(if (minWidth) Modifier.widthIn(min = dimens.controlMinWidth) else Modifier).height(pillHeight)
            .tvFocusRing(focused = focused, width = dimens.focusRingWidth, shape = TvShapes.Control)
            .clip(TvShapes.Control).background(fill)
            .border(TvDimens.MusicGlassBorder, TvPalette.CinemaGlassBorder, TvShapes.Control)
            .padding(horizontal = TvDimens.SpaceXl * dimens.scale),
        contentAlignment = Alignment.Center
    ) { Text(text = label, style = TvType.Label, color = textColor, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}
@Composable internal fun TvVodPosterCard(item: MediaSummary, width: Dp, height: Dp, focused: Boolean, modifier: Modifier = Modifier) {
    val dimens = TvDimens.LocalTvScaled.current
    val posterShape = remember(dimens.scale) { TvShapes.poster(dimens.scale) }
    val title = item.title.trim().ifEmpty { TvVodCopy.UNKNOWN_TITLE }
    Column(modifier = modifier.width(width)) {
        Box(
            modifier = Modifier.width(width).height(height).tvFocusBase(focused = focused, restBase = TvPalette.Surface2, shape = posterShape)
                .tvFocusStroke(focused = focused, width = dimens.focusStrokeB1, shape = posterShape).clip(posterShape),) {
            val cover = item.cover?.takeIf { it.isNotBlank() }
            if (cover != null) {
                val context = LocalContext.current
                val density = LocalDensity.current
                val widthPx = remember(width, density) { with(density) { width.roundToPx().coerceAtLeast(1) } }
                val heightPx = remember(height, density) { with(density) { height.roundToPx().coerceAtLeast(1) } }
                val request = remember(context, cover, widthPx, heightPx) {
                    ImageRequest.Builder(context).data(cover).size(widthPx, heightPx).precision(Precision.INEXACT).build()
                }
                AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Box(
                    modifier = Modifier.fillMaxSize().background(TvPalette.Surface2).then(
                            if (focused) {
                                Modifier.background(TvPalette.SelectionEmber)
                            } else { Modifier },),
                    contentAlignment = Alignment.Center,) {
                    val monogram = remember(title) {
                        title.take(1).uppercase().ifEmpty { "·" }
                    }
                    Text(
                        text = monogram,
                        style = TvType.SectionTitle,
                        color = TvPalette.OnSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.clearAndSetSemantics { },)
                }
            }
            val rating = item.rating?.takeIf { it > 0f }
            if (rating != null) {
                Box(
                    modifier = Modifier.align(Alignment.TopEnd).padding(TvDimens.SpaceS * dimens.scale).clip(TvShapes.Control).background(TvPalette.ScrimCard)
                        .padding(horizontal = TvDimens.SpaceS * dimens.scale, vertical = TvDimens.SpaceXs * dimens.scale),
                ) { Text(text = String.format(Locale.US, "%.1f", rating), style = TvType.Badge, color = TvPalette.Primary, maxLines = 1) }
            }
        }
        Spacer(modifier = Modifier.height(dimens.cardTitleGap))
        Text(text = title, style = TvType.CardTitle, color = TvPalette.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
@Composable
internal fun TvVodEmptyPanel(title: String, hint: String, actionLabel: String?, focused: Boolean, modifier: Modifier = Modifier, extraHint: String? = null) {
    val dimens = TvDimens.LocalTvScaled.current
    Column(
        modifier = modifier.widthIn(max = TvDimens.SettingMenuWidth * dimens.scale)
            .background(TvPalette.CinemaGlass, TvShapes.Card)
            .border(TvDimens.MusicGlassBorder, TvPalette.CinemaGlassBorder, TvShapes.Card)
            .padding(dimens.sectionGap),
        horizontalAlignment = Alignment.CenterHorizontally,) {
        Text(text = title, style = TvType.SectionTitle, color = TvPalette.OnSurface, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(modifier = Modifier.height(TvDimens.SpaceS * dimens.scale))
        Text(text = hint, style = TvType.BodySecondary, color = TvPalette.OnSurfaceVariant, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        extraHint?.takeIf { it.isNotBlank() }?.let { line -> Spacer(modifier = Modifier.height(TvDimens.SpaceXs * dimens.scale))
            Text(text = line, style = TvType.Aux, color = TvPalette.Warning, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        actionLabel?.takeIf { it.isNotBlank() }?.let { label -> Spacer(modifier = Modifier.height(TvDimens.SpaceXl * dimens.scale))
            val actionHeight = TvDimens.rememberTextHeldHeight(dimens.controlHeight, TvType.Label)
            Box(
                modifier = Modifier.widthIn(min = dimens.controlMinWidth).height(actionHeight).tvFocusRing(focused = focused, width = dimens.focusRingWidth, shape = TvShapes.Control).clip(TvShapes.Control).background(TvPalette.Primary).padding(horizontal = TvDimens.SpaceXl * dimens.scale),
                contentAlignment = Alignment.Center
            ) { Text(text = label, style = TvType.Label, color = TvPalette.OnPrimary, maxLines = 1) }
        }
    }
}
