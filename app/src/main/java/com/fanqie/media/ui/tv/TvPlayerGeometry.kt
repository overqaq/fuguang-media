package com.fanqie.media.ui.tv
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import com.fanqie.media.ui.theme.TvDimens
@Immutable class TvPlayerGeometry(val dimens: TvDimens.Scaled, val canvasWidth: Dp, val canvasHeight: Dp) {
    val scale: Float get() = dimens.scale
    val safeHorizontal: Dp get() = dimens.safeHorizontal
    val safeVertical: Dp get() = dimens.safeVertical
    val bottomSafeInset: Dp get() = dimens.safeHorizontal
    val contentWidth: Dp get() = canvasWidth - safeHorizontal * 2
    val controlHeight: Dp get() = dimens.controlHeight
    val controlMinSize: Dp get() = dimens.controlHeight
    val controlPadding: Dp get() = TvDimens.SpaceXl * scale
    val controlGap: Dp get() = TvDimens.SpaceM * scale
    val progressHeight: Dp get() = TvDimens.SpaceXs * scale
    val progressFocusedHeight: Dp get() = (TvDimens.SpaceXs + TvDimens.FocusRingWidth) * scale
    val progressThumb: Dp get() = dimens.playerProgressThumb
    val gapXs: Dp get() = TvDimens.SpaceXs * scale
    val gapS: Dp get() = TvDimens.SpaceS * scale
    val gapM: Dp get() = TvDimens.SpaceM * scale
    val gapL: Dp get() = TvDimens.SpaceL * scale
    val gapXl: Dp get() = TvDimens.SpaceXl * scale
    val gapXxl: Dp get() = TvDimens.SpaceXxl * scale
    val gutter: Dp get() = dimens.gridGutter
    val sectionGap: Dp get() = dimens.sectionGap
    val episodeColumns: Int get() = TvDimens.EpisodeColumns
    val episodeWidth: Dp
        get() = (contentWidth - gutter * (episodeColumns - 1)) / episodeColumns
    val episodeHeight: Dp get() = episodeWidth / TvDimens.LandscapeAspectRatio
    val episodeRowWidth: Dp
        get() = episodeWidth * episodeColumns + gutter * (episodeColumns - 1)
    val drawerMinHeight: Dp get() = dimens.controlHeight
    val drawerPadding: Dp get() = TvDimens.SpaceXl * scale
}
@Composable fun rememberTvPlayerGeometry(canvasWidth: Dp, canvasHeight: Dp): TvPlayerGeometry {
    val configuration = LocalConfiguration.current
    val canvasWidthDp = configuration.screenWidthDp
    val scaled = TvDimens.LocalTvScaled.current
    return remember(canvasWidthDp, canvasWidth, canvasHeight, scaled) { TvPlayerGeometry(scaled, canvasWidth, canvasHeight) }
}
