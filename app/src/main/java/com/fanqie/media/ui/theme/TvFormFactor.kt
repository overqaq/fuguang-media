package com.fanqie.media.ui.theme
import android.content.res.Configuration
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
enum class TvFormFactor {
    Phone,
    Tablet,
    Television,
}
fun tvFormFactorOf(uiMode: Int, smallestScreenWidthDp: Int): TvFormFactor = when {
    (uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION -> TvFormFactor.Television
    smallestScreenWidthDp >= TvSizeTokens.TV_TABLET_MIN_WIDTH_DP -> TvFormFactor.Tablet
    else -> TvFormFactor.Phone
}
fun Configuration.tvFormFactor(): TvFormFactor = tvFormFactorOf(uiMode, smallestScreenWidthDp)
val LocalTvFormFactor: ProvidableCompositionLocal<TvFormFactor> = staticCompositionLocalOf { TvFormFactor.Phone }
@Composable fun rememberTvFormFactor(): TvFormFactor = LocalConfiguration.current.tvFormFactor()
