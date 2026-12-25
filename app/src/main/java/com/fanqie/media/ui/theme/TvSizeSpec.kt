package com.fanqie.media.ui.theme
import androidx.compose.ui.unit.*
import kotlin.math.max
data class TvSizeSpec(
    val formFactor: TvFormFactor, val minFontSp: Int, val minFontScale: Float, val overscanFraction: Float, val overscanMinDp: Int,
    val gridColumns: Int, val rowVisibleCards: Int, val posterAspectRatio: Float, val topChromeHeightDp: Int, val miniPlayerWidthDp: Int,
    val miniPlayerHeightDp: Int, val touchTargetMinDp: Int = 0) {
    fun overscanHorizontalDp(screenWidthDp: Int): Float = max(screenWidthDp * overscanFraction, overscanMinDp.toFloat())
    fun overscanVerticalDp(screenHeightDp: Int): Float = max(screenHeightDp * overscanFraction, overscanMinDp.toFloat())
}
object TvSizeTokens {
    const val TV_MIN_FONT_SP: Int = 13
    val POSTER_ASPECT_RANGE: ClosedFloatingPointRange<Float> = 0.75f..0.78f
    val Phone = TvSizeSpec(
        formFactor = TvFormFactor.Phone, minFontSp = 12, minFontScale = 1f, overscanFraction = 0f, overscanMinDp = 0, gridColumns = 3,
        rowVisibleCards = 3, posterAspectRatio = 2f / 3f, topChromeHeightDp = 140, miniPlayerWidthDp = 128, miniPlayerHeightDp = 72)
    val Television = TvSizeSpec(
        formFactor = TvFormFactor.Television, minFontSp = TV_MIN_FONT_SP, minFontScale = 1f, overscanFraction = 0.05f, overscanMinDp = 24,
        gridColumns = TvDimens.PosterColumns, rowVisibleCards = TvDimens.PosterColumns, posterAspectRatio = TvDimens.PosterAspectRatio,
        topChromeHeightDp = 96, miniPlayerWidthDp = 320, miniPlayerHeightDp = 180)
    const val TV_TABLET_MIN_WIDTH_DP: Int = 600
    const val tabletMultiColumnFloorColumns: Int = 2
    const val TabletPortraitColumns: Int = 4
    const val TabletLandscapeColumns: Int = 6
    const val TabletLandscapeMinWidthDp: Int = TV_TABLET_MIN_WIDTH_DP
    val TOUCH_TARGET_MIN_DP: Int = TvDimens.SpaceXxxl.value.toInt()
    val Tablet = TvSizeSpec(
        formFactor = TvFormFactor.Tablet, minFontSp = Phone.minFontSp, minFontScale = Phone.minFontScale, overscanFraction = 0f, overscanMinDp = 0,
        gridColumns = TabletPortraitColumns, rowVisibleCards = TabletPortraitColumns, posterAspectRatio = TvDimens.PosterAspectRatio,
        topChromeHeightDp = Phone.topChromeHeightDp, miniPlayerWidthDp = Phone.miniPlayerWidthDp, miniPlayerHeightDp = Phone.miniPlayerHeightDp,
        touchTargetMinDp = TOUCH_TARGET_MIN_DP)
    fun of(formFactor: TvFormFactor): TvSizeSpec = when (formFactor) {
        TvFormFactor.Television -> Television
        TvFormFactor.Tablet -> Tablet
        TvFormFactor.Phone -> Phone
    }
}
fun tabletGridColumns(windowWidthDp: Int): Int {
    val columns = if (windowWidthDp > TvSizeTokens.TabletLandscapeMinWidthDp) {
        TvSizeTokens.TabletLandscapeColumns
    } else { TvSizeTokens.TabletPortraitColumns }
    return max(columns, TvSizeTokens.tabletMultiColumnFloorColumns)
}
fun gridColumnsFor(formFactor: TvFormFactor, windowWidthDp: Int): Int = when (formFactor) {
    TvFormFactor.Tablet -> tabletGridColumns(windowWidthDp)
    TvFormFactor.Television -> TvSizeTokens.Television.gridColumns
    TvFormFactor.Phone -> TvSizeTokens.Phone.gridColumns
}
fun tabletPosterCardWidth(spec: TvSizeSpec, windowWidthDp: Int, fontScale: Float): Dp {
    val columns = tabletGridColumns(windowWidthDp)
    val gutterTotal = (Space.l * 2f) + Space.m * (columns - 1)
    val base = ((windowWidthDp.dp - gutterTotal) / columns).coerceAtLeast(Space.xxxl)
    return if (fontScale >= PhonePosterMetrics.LARGE_FONT_SCALE) {
        base * PhonePosterMetrics.LARGE_FONT_WIDTH_FACTOR
    } else { base }
}
