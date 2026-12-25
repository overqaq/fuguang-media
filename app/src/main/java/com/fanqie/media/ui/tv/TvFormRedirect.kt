package com.fanqie.media.ui.tv
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
fun leanbackFeaturePresent(hasFeature: (String) -> Boolean): Boolean = hasFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
fun uiModeIsTelevision(uiMode: Int): Boolean = (uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
fun touchscreenAbsentHeuristic(hasTouchscreen: Boolean, orientation: Int, smallestScreenWidthDp: Int): Boolean = !hasTouchscreen &&
    orientation == Configuration.ORIENTATION_LANDSCAPE && smallestScreenWidthDp >= com.fanqie.media.ui.theme.TvSizeTokens.TV_TABLET_MIN_WIDTH_DP
fun shouldRedirectToTv(leanback: Boolean, televisionUiMode: Boolean, noTouchLandscapeBig: Boolean): Boolean = leanback || televisionUiMode || noTouchLandscapeBig
fun detectRedirectToTv(context: Context): Boolean {
    val config = context.resources.configuration
    val leanback = runCatching {
        leanbackFeaturePresent { feature -> context.packageManager.hasSystemFeature(feature)
        }
    }.getOrElse {
        android.util.Log.w(TvRedirectTag, "TVREDIRECT_PROBE leanback_err=${it.message}")
        false
    }
    val television = runCatching {
        val manager = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        manager != null && uiModeIsTelevision(manager.currentModeType)
    }.getOrElse {
        android.util.Log.w(TvRedirectTag, "TVREDIRECT_PROBE uimode_err=${it.message}")
        false
    }
    val heuristic = runCatching {
        val touchscreen = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
        touchscreenAbsentHeuristic(hasTouchscreen = touchscreen, orientation = config.orientation, smallestScreenWidthDp = config.smallestScreenWidthDp)
    }.getOrElse {
        android.util.Log.w(TvRedirectTag, "TVREDIRECT_PROBE heuristic_err=${it.message}")
        false
    }
    val redirect = shouldRedirectToTv(leanback, television, heuristic)
    android.util.Log.i(TvRedirectTag, "TVREDIRECT leanback=$leanback television=$television" + " heuristic=$heuristic redirect=$redirect")
    return redirect
}
const val TvRedirectTag = "FanqieTvRedirect"
