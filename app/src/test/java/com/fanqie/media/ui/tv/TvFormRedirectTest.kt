package com.fanqie.media.ui.tv

import android.content.res.Configuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * dsja2_ 批A 增补（增补四格 `5eaf0e6e…`）：TV 形态自动重定向的判定逻辑单测。
 *
 * 判定被刻意纯函数化（[shouldRedirectToTv] 及三条口径探测函数只吃布尔/Int），
 * JVM 单测不需要 Android 运行时，逐笔钉死增补四格的三条要求：
 * 1. **TV 判定在前**：TV 口径触发即重定向，与宽度无关（p230 sw=720dp≥600dp，
 *    若先按宽度判会被吞进平板形态——[tvBeatsTabletWidth] 钉死这一点）；
 * 2. **手机不重定向**：三条口径全 false（有触屏/非 TV uiMode）→ false；
 * 3. **平板不重定向**：sw≥600dp 但 TV 口径不触发（有触摸屏）→ false，
 *    留在 MainActivity 现有平板形态（批C，不动）。
 */
class TvFormRedirectTest {

    // ---- 口径 1：Leanback system feature ----

    @Test
    fun leanbackFeatureIsProbedWithTheStandardConstant() {
        val probed = mutableListOf<String>()
        val present = leanbackFeaturePresent { feature ->
            probed.add(feature)
            feature == android.content.pm.PackageManager.FEATURE_LEANBACK
        }
        assertTrue(present)
        // 只探测标准口径常量，不发明第二个字符串。
        assertEquals(
            listOf(android.content.pm.PackageManager.FEATURE_LEANBACK),
            probed,
        )
        assertFalse(leanbackFeaturePresent { false })
    }

    // ---- 口径 2：UiModeManager TV 模式 ----

    @Test
    fun televisionUiModeIsTheMaskedUiModeValue() {
        assertTrue(uiModeIsTelevision(Configuration.UI_MODE_TYPE_TELEVISION))
        assertFalse(uiModeIsTelevision(Configuration.UI_MODE_TYPE_NORMAL))
        assertFalse(uiModeIsTelevision(Configuration.UI_MODE_TYPE_CAR))
        // 与 tvFormFactorOf 同一掩码口径（UI_MODE_TYPE_MASK=0x0f，android-34 android.jar 现查：
        // TELEVISION=4、DESK=2、APPLIANCE=5）：低位修饰位（键盘/导航/触屏位 ≥0x10）不影响判定，
        // 掩码后仍判 TV；与 DESK(2) 组合掩码后 =6，落回非 TV。
        assertTrue(uiModeIsTelevision(Configuration.UI_MODE_TYPE_TELEVISION or 0x10))
        assertFalse(
            uiModeIsTelevision(Configuration.UI_MODE_TYPE_TELEVISION or Configuration.UI_MODE_TYPE_DESK),
        )
    }

    // ---- 口径 3：兜底启发式（无触屏 + 横屏 + sw≥600dp）----

    @Test
    fun heuristicNeedsAllThreeSignals() {
        val big = 720
        assertTrue(
            touchscreenAbsentHeuristic(
                hasTouchscreen = false,
                orientation = Configuration.ORIENTATION_LANDSCAPE,
                smallestScreenWidthDp = big,
            ),
        )
        // 有触摸屏（手机/平板）→ 不触发。
        assertFalse(
            touchscreenAbsentHeuristic(
                hasTouchscreen = true,
                orientation = Configuration.ORIENTATION_LANDSCAPE,
                smallestScreenWidthDp = big,
            ),
        )
        // 无触屏但窄屏（非盒子画布）→ 不触发。
        assertFalse(
            touchscreenAbsentHeuristic(
                hasTouchscreen = false,
                orientation = Configuration.ORIENTATION_LANDSCAPE,
                smallestScreenWidthDp = 360,
            ),
        )
        // 无触屏但竖屏 → 不触发。
        assertFalse(
            touchscreenAbsentHeuristic(
                hasTouchscreen = false,
                orientation = Configuration.ORIENTATION_PORTRAIT,
                smallestScreenWidthDp = big,
            ),
        )
    }

    // ---- 汇总判定：TV 在前 / 手机 / 平板 ----

    @Test
    fun anyTvSignalRedirects() {
        assertTrue(shouldRedirectToTv(leanback = true, televisionUiMode = false, noTouchLandscapeBig = false))
        assertTrue(shouldRedirectToTv(leanback = false, televisionUiMode = true, noTouchLandscapeBig = false))
        assertTrue(shouldRedirectToTv(leanback = false, televisionUiMode = false, noTouchLandscapeBig = true))
    }

    @Test
    fun phoneNeverRedirects() {
        // 手机：有触摸屏、uiMode normal、无 Leanback —— 三条全 false。
        assertFalse(shouldRedirectToTv(leanback = false, televisionUiMode = false, noTouchLandscapeBig = false))
    }

    @Test
    fun tabletNeverRedirects() {
        // 平板（批C 形态 = sw≥600dp 的手机 UI）：TV 口径全不触发，判定不重定向；
        // 平板形态本身由 tvFormFactorOf(sw≥600) 在 MainActivity 现有路径里出，本增补不动。
        val tabletUiMode = Configuration.UI_MODE_TYPE_NORMAL
        assertFalse(uiModeIsTelevision(tabletUiMode))
        assertFalse(
            touchscreenAbsentHeuristic(
                hasTouchscreen = true,
                orientation = Configuration.ORIENTATION_LANDSCAPE,
                smallestScreenWidthDp = 600,
            ),
        )
        assertFalse(shouldRedirectToTv(leanback = false, televisionUiMode = false, noTouchLandscapeBig = false))
    }

    @Test
    fun tvBeatsTabletWidth() {
        // 增补四格要点①：p230 实测 sw=720dp/宽 1280dp 都 ≥600dp。
        // 只要 TV 口径触发，重定向为 true —— 判定在前，宽度不参与否决。
        assertTrue(shouldRedirectToTv(leanback = true, televisionUiMode = false, noTouchLandscapeBig = false))
        // p230 实物口径（设备段现查为准）：Leanback feature 在 p230 上是否触发由设备段 dump
        // `TVREDIRECT leanback=… television=… heuristic=…` 原句入证据；本断言钉的是逻辑：
        // 三条口径任意一条为真即重定向，全假即不重定向，没有第四条件。
        assertFalse(shouldRedirectToTv(leanback = false, televisionUiMode = false, noTouchLandscapeBig = false))
    }
}
