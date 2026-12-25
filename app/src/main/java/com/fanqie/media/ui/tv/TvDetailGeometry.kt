package com.fanqie.media.ui.tv
import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.*
import com.fanqie.media.ui.theme.TvDimens
@Immutable class TvDetailGeometry(val dimens: TvDimens.Scaled, val canvasHeight: Dp) {
    val scale: Float get() = dimens.scale
    val canvasWidth: Dp get() = TvDimens.CanvasWidthDp.dp * scale
    val safeHorizontal: Dp get() = dimens.safeHorizontal
    val safeVertical: Dp get() = dimens.safeVertical
    val railWidth: Dp get() = dimens.railWidth
    val railGap: Dp get() = dimens.railGap
    val contentStartInset: Dp get() = safeHorizontal
    val contentEndInset: Dp get() = safeHorizontal
    val contentWidth: Dp get() = (canvasWidth - safeHorizontal * 2).coerceAtLeast(0.dp)
    val heroHeight: Dp get() = dimens.heroHeight(canvasHeight)
    val heroGradientFraction: Float get() = HERO_GRADIENT_FRACTION
    val posterWidth: Dp get() = dimens.posterWidth
    val posterHeight: Dp get() = dimens.posterHeight
    val posterInfoGap: Dp get() = TvDimens.SpaceXl * scale
    val infoWidth: Dp
        get() = (contentWidth - posterWidth - posterInfoGap).coerceAtMost(dimens.detailIntroMaxWidth).coerceAtLeast(0.dp)
    val gutter: Dp get() = dimens.gridGutter
    val episodeGap: Dp get() = dimens.detailEpisodeGap
    val sectionGap: Dp get() = dimens.sectionGap
    val gapXs: Dp get() = TvDimens.SpaceXs * scale
    val gapS: Dp get() = TvDimens.SpaceS * scale
    val gapM: Dp get() = TvDimens.SpaceM * scale
    val gapL: Dp get() = TvDimens.SpaceL * scale
    val gapXl: Dp get() = TvDimens.SpaceXl * scale
    val gapXxl: Dp get() = TvDimens.SpaceXxl * scale
    val controlHeight: Dp get() = dimens.controlHeight
    val controlMinWidth: Dp get() = dimens.controlMinWidth
    val controlPadding: Dp get() = TvDimens.SpaceXl * scale
    val controlGap: Dp get() = TvDimens.SpaceM * scale
    val episodeColumns: Int get() = TvDimens.EpisodeColumns
    val episodeWidth: Dp
        get() = (contentWidth - episodeGap * (episodeColumns - 1)) / episodeColumns
    val episodeHeight: Dp get() = dimens.detailEpisodeHeight
    val episodeRowWidth: Dp
        get() = episodeWidth * episodeColumns + episodeGap * (episodeColumns - 1)
    val relatedWidth: Dp get() = posterWidth
    val relatedHeight: Dp get() = posterHeight
    val relatedRowWidth: Dp
        get() = relatedWidth * TvDimens.PosterColumns + gutter * (TvDimens.PosterColumns - 1)
    private companion object { const val HERO_GRADIENT_FRACTION = 0.45f }
}
