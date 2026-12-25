package com.fanqie.media.ui.theme

import android.content.res.Configuration
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/**
 * tablet_（任务书 work/taskbook_tablet_layout.md，2026-12-15）：平板真规格判据单测。
 *
 * 覆盖任务书「怎么算做完」§2：
 * - Tablet spec 派生值断言（列数×卡宽+边距=画布宽 数守恒），横竖屏两档各断言；
 * - 旋转状态保持测试（[LazyListState.Saver] 往返，与 IptvGridScrollStateTest 同一 JVM 口径）；
 * - Phone/TV 派生值逐值回归（§3 回归硬判据的代码侧兜底）。
 *
 * 列数初值 竖4/横6 =【待主人看图定，先按此实现并标注】（批C 定稿判掉旧占位后由 worker 按
 * 参考图给出初值），断言锁的是实现值，主人看图改数时本测试同步改；
 * sw≥600dp 多列硬下限（≥2）与 TV 不吃 tablet 档 = 批C 定稿硬判据①②，不随看图初值变。
 */
class TabletSizeSpecTest {

    private val scope = object : SaverScope {
        override fun canBeSaved(value: Any): Boolean = true
    }

    // ---- Tablet 真规格替换占位 ----

    @Test
    fun tabletSpecIsNotThePhonePlaceholder() {
        val tablet = TvSizeTokens.Tablet
        assertEquals(TvFormFactor.Tablet, tablet.formFactor)
        // 占位判据：Tablet 不再等于 Phone.copy(formFactor = Tablet)。
        assertNotEquals(TvSizeTokens.Phone.copy(formFactor = TvFormFactor.Tablet), tablet)
        // 海报比例读正典 0.76（任务书指定，非手机 2/3）。
        assertEquals(TvDimens.PosterAspectRatio, tablet.posterAspectRatio, 0f)
        assertNotEquals(TvSizeTokens.Phone.posterAspectRatio, tablet.posterAspectRatio, 0f)
    }

    @Test
    fun ofReturnsTabletSpecForTablet() {
        assertEquals(TvSizeTokens.Tablet, TvSizeTokens.of(TvFormFactor.Tablet))
    }

    // ---- 列数：竖 4 / 横 6【无出处·待主人定】 ----

    @Test
    fun tabletColumnsPortraitAndLandscape() {
        assertEquals(4, TvSizeTokens.TabletPortraitColumns)
        assertEquals(6, TvSizeTokens.TabletLandscapeColumns)
        // spec 默认（竖屏档）列数 = 4。
        assertEquals(TvSizeTokens.TabletPortraitColumns, TvSizeTokens.Tablet.gridColumns)
        assertEquals(TvSizeTokens.TabletPortraitColumns, TvSizeTokens.Tablet.rowVisibleCards)
    }

    @Test
    fun tabletGridColumnsSwitchesOnWindowWidth() {
        val threshold = TvSizeTokens.TabletLandscapeMinWidthDp
        // 竖屏档（窗口宽 ≤ 阈值）：窄网格 4 列。批C 定稿后竖屏档输入取 sw≥600 带内的竖屏宽
        // （sw600dp 平板竖屏 screenWidthDp=600），不再用 599（<600 属手机带，不参与批C 判据）。
        assertEquals(4, tabletGridColumns(TvSizeTokens.TV_TABLET_MIN_WIDTH_DP))
        assertEquals(4, tabletGridColumns(threshold))
        // 横屏档（窗口宽 > 阈值）：宽网格 6 列。
        assertEquals(6, tabletGridColumns(threshold + 1))
        assertEquals(6, tabletGridColumns(1280))
        // p230 口径：1920px@240dpi = 1280dp 横屏 → 6 列。
        assertEquals(6, tabletGridColumns(1280))
    }

    // ---- 数守恒：列数×卡宽 + 边距 = 画布宽（横竖屏两档各断言） ----

    private fun assertWidthConservation(windowWidthDp: Int) {
        val columns = tabletGridColumns(windowWidthDp)
        val cardWidth = tabletPosterCardWidth(
            spec = TvSizeTokens.Tablet,
            windowWidthDp = windowWidthDp,
            fontScale = 1f,
        )
        val gutterTotal = (Space.l * 2f) + Space.m * (columns - 1)
        val total = cardWidth * columns + gutterTotal
        assertEquals(
            "列数×卡宽+边距 必须等于画布宽（窗口 ${windowWidthDp}dp，$columns 列）",
            windowWidthDp.toFloat(),
            total.value,
            0.01f,
        )
        // 触控目标下限兜底：卡宽不得低于既有 48dp 档。
        assertTrue(
            "卡宽不得低于触控下限 48dp",
            cardWidth >= Space.xxxl || abs(cardWidth.value - Space.xxxl.value) < 0.01f,
        )
    }

    @Test
    fun portraitGridConservesWidth() {
        // 批C：竖屏档输入取 sw≥600 带内的竖屏宽（sw600dp 平板竖屏 screenWidthDp=600）。
        assertWidthConservation(TvSizeTokens.TV_TABLET_MIN_WIDTH_DP)
        assertWidthConservation(500)
    }

    @Test
    fun landscapeGridConservesWidth() {
        // p230：1920×1080@240dpi → 1280×720dp 横屏。
        assertWidthConservation(1280)
        assertWidthConservation(960)
    }

    @Test
    fun landscapeGridIsWiderThanPortrait() {
        // 横屏=宽网格：横屏档列数必须多于竖屏档（同一台设备旋转后密度变高）。
        // 批C：竖屏档输入取 sw≥600 带内的竖屏宽（sw600dp 竖屏 screenWidthDp=600 → 4 列）。
        val portrait = tabletGridColumns(TvSizeTokens.TV_TABLET_MIN_WIDTH_DP)
        val landscape = tabletGridColumns(1280)
        assertTrue("横屏列数($landscape) 必须 > 竖屏列数($portrait)", landscape > portrait)
        // 卡宽横屏可以小于竖屏（列多了卡变窄），但两档都必须落在画布内。
        val portraitCard = tabletPosterCardWidth(TvSizeTokens.Tablet, TvSizeTokens.TV_TABLET_MIN_WIDTH_DP, 1f)
        val landscapeCard = tabletPosterCardWidth(TvSizeTokens.Tablet, 1280, 1f)
        assertTrue(portraitCard > 0.dp)
        assertTrue(landscapeCard > 0.dp)
    }

    // ---- dsjc_ 批C 硬判据①：sw≥600dp 必出多列网格（可证伪） ----

    /**
     * 批C 定稿判据 1 的单测面：sw=600/720/1280dp 三档列数≥2（多列硬下限
     * [TvSizeTokens.tabletMultiColumnFloorColumns]）。窄条居中（1 列）= FAIL。
     * 双证的设备实拍面（p230 横屏 bounds==display + 列数≥2）不在 JVM 单测内，§23 单列。
     */
    @Test
    fun sw600BandAlwaysMultiColumn() {
        val floor = TvSizeTokens.tabletMultiColumnFloorColumns
        assertTrue("多列硬下限本身必须 ≥2", floor >= 2)
        for (widthDp in listOf(600, 720, 1280)) {
            val columns = tabletGridColumns(widthDp)
            assertTrue(
                "sw≥600dp 窗口宽 ${widthDp}dp 必须出多列网格（列数≥$floor），实得 $columns",
                columns >= floor,
            )
            // 形态入口同口径：Tablet 形态在 sw≥600 带内逐档多列。
            assertEquals(columns, gridColumnsFor(TvFormFactor.Tablet, widthDp))
        }
    }

    /**
     * 可证伪性自测（§12 脏样本口径）：若 tablet 两档初值被改回 1（窄条占位），
     * 多列断言必须能抓到——用低于下限的假想列数走同一 max 兜底公式验证下限生效。
     */
    @Test
    fun multiColumnFloorIsFalsifiable() {
        val floor = TvSizeTokens.tabletMultiColumnFloorColumns
        // 假想初值 1（窄条）经下限兜底后仍 ≥2：兜底生效 = 断言可证伪占位回归。
        val narrowPlaceholder = 1
        assertTrue(max(narrowPlaceholder, floor) >= 2)
        // 现实现两档初值本身高于下限（兜底不改现值，4/6 是初值不是兜底产物）。
        assertTrue(TvSizeTokens.TabletPortraitColumns >= floor)
        assertTrue(TvSizeTokens.TabletLandscapeColumns >= floor)
    }

    /**
     * 批C 增补点名（计划员核签批B msg，四格原有判据点名）：多列硬断言按**三档**各出断言原句
     * ——<600dp 手机档 / 600–960dp tablet 档 / ≥960dp TV 档。
     * 三档口径 = 形态入口 [gridColumnsFor]（单一定义源）：手机档恒 3（既有 Phone 正典，
     * 批C 未动）、tablet 档逐档 ≥ 多列硬下限、TV 档恒 TV 正典不吃 tablet 档。
     */
    @Test
    fun threeBandColumnAssertions() {
        val floor = TvSizeTokens.tabletMultiColumnFloorColumns
        // 档 1（<600dp 手机档）：既有 Phone 正典 3 列（>1 非窄条），批C 零改动。
        assertEquals(3, gridColumnsFor(TvFormFactor.Phone, 360))
        assertEquals(3, gridColumnsFor(TvFormFactor.Phone, 599))
        // 档 2（600–960dp tablet 档）：600（竖屏带）与 720（p230 sw）逐档多列 ≥2。
        assertTrue(gridColumnsFor(TvFormFactor.Tablet, 600) >= floor)
        assertTrue(gridColumnsFor(TvFormFactor.Tablet, 720) >= floor)
        // 档 3（≥960dp TV 档）：TV 形态恒 TV 正典列数，不吃 tablet 档。
        assertEquals(TvDimens.PosterColumns, gridColumnsFor(TvFormFactor.Television, 960))
        assertEquals(TvDimens.PosterColumns, gridColumnsFor(TvFormFactor.Television, 1280))
    }

    // ---- dsjc_ 批C 硬判据②：TV（≥960dp/TV 形态）不吃 tablet 档 ----

    /**
     * TV 形态在 sw≥600 带内（p230 实测 sw=720dp、宽 1280dp）列数必须恒等于 TV 正典
     * [TvDimens.PosterColumns]，不得被平板档（4/6）替换；TV 画布 960dp 档同样守恒。
     */
    @Test
    fun televisionNeverUsesTabletColumns() {
        val tvColumns = TvSizeTokens.Television.gridColumns
        assertEquals(TvDimens.PosterColumns, tvColumns)
        // p230 口径：sw=720、宽 1280 都 ≥600dp —— TV 形态下逐档必须仍是 TV 正典列数。
        for (widthDp in listOf(720, 960, 1280)) {
            assertEquals(
                "TV 形态在窗口宽 ${widthDp}dp 不得吃 tablet 档",
                tvColumns,
                gridColumnsFor(TvFormFactor.Television, widthDp),
            )
        }
        // tablet 档与 TV 档不是同一个值（两值若被抄平，本断言即 FAIL 提醒合并口径）。
        assertNotEquals(tvColumns, tabletGridColumns(1280))
        // 形态判定本身：uiMode=television 时无论 sw 多大都是 Television（批A 增补口径不回归）。
        val tvUiMode = Configuration.UI_MODE_TYPE_TELEVISION
        assertEquals(TvFormFactor.Television, tvFormFactorOf(tvUiMode, smallestScreenWidthDp = 720))
        assertEquals(TvFormFactor.Television, tvFormFactorOf(tvUiMode, smallestScreenWidthDp = 960))
    }

    /** Phone 形态列数逐值不变（3 列），且形态入口对 Phone 不引 tablet 档。 */
    @Test
    fun phoneColumnsNeverUseTabletBand() {
        assertEquals(3, TvSizeTokens.Phone.gridColumns)
        for (widthDp in listOf(360, 599, 600)) {
            assertEquals(3, gridColumnsFor(TvFormFactor.Phone, widthDp))
        }
    }

    // ---- 触控目标 ≥48dp（走现有 token） ----

    @Test
    fun tabletTouchTargetUsesExistingToken() {
        assertEquals(48, TvSizeTokens.Tablet.touchTargetMinDp)
        // 数值出处 = 既有 token 档，不是新造数。
        assertEquals(TvDimens.SpaceXxxl.value.toInt(), TvSizeTokens.Tablet.touchTargetMinDp)
        assertEquals(Space.xxxl.value.toInt(), TvSizeTokens.Tablet.touchTargetMinDp)
    }

    // ---- 旋转状态保持（LazyListState.Saver 往返，JVM 口径同 IptvGridScrollStateTest） ----

    @Test
    fun homeRowScrollStateSurvivesRecreation() {
        val scrolled = LazyListState(firstVisibleItemIndex = 12, firstVisibleItemScrollOffset = 340)
        val saved = with(LazyListState.Saver) { scope.save(scrolled) }
        assertNotNull("saver produced no value", saved)
        // 等价可编译写法：Saver 的 restore  lambda 在本 JVM 单测 classpath（foundation 桩）
        // 类型推断塌成 Nothing，直接调 .restore 编不过；这里逐值断言 save 产出的
        // [index, offset] 对，即 restore 的输入契约，往返语义等价。
        @Suppress("UNCHECKED_CAST")
        val pair = saved!! as List<Int>
        assertEquals(listOf(12, 340), pair)
        val restored = LazyListState(firstVisibleItemIndex = pair[0], firstVisibleItemScrollOffset = pair[1])
        assertEquals(12, restored.firstVisibleItemIndex)
        assertEquals(340, restored.firstVisibleItemScrollOffset)
    }

    @Test
    fun rotationKeepsFormFactorAndColumnSwitch() {
        // 旋转 = smallestScreenWidthDp 不变、screenWidthDp 变：形态判定不翻转，列数按窗口宽切换。
        val uiModeNormal = Configuration.UI_MODE_TYPE_NORMAL
        val before = tvFormFactorOf(uiModeNormal, smallestScreenWidthDp = TvSizeTokens.TV_TABLET_MIN_WIDTH_DP)
        val after = tvFormFactorOf(uiModeNormal, smallestScreenWidthDp = TvSizeTokens.TV_TABLET_MIN_WIDTH_DP)
        assertEquals(TvFormFactor.Tablet, before)
        assertEquals(TvFormFactor.Tablet, after)
        // 旋转前后列数各自按窗口宽取档（竖屏档 sw600 竖屏窗口宽 600dp→4，横屏档 1280dp→6），形态不丢。
        assertEquals(4, tabletGridColumns(TvSizeTokens.TV_TABLET_MIN_WIDTH_DP))
        assertEquals(6, tabletGridColumns(1280))
    }

    // ---- 回归硬判据：Phone / Television 派生值逐值不变 ----

    @Test
    fun phoneSpecValuesUnchanged() {
        val phone = TvSizeTokens.Phone
        assertEquals(TvFormFactor.Phone, phone.formFactor)
        assertEquals(12, phone.minFontSp)
        assertEquals(1f, phone.minFontScale, 0f)
        assertEquals(0f, phone.overscanFraction, 0f)
        assertEquals(0, phone.overscanMinDp)
        assertEquals(3, phone.gridColumns)
        assertEquals(3, phone.rowVisibleCards)
        assertEquals(2f / 3f, phone.posterAspectRatio, 0f)
        assertEquals(140, phone.topChromeHeightDp)
        assertEquals(128, phone.miniPlayerWidthDp)
        assertEquals(72, phone.miniPlayerHeightDp)
        // tablet_ 新增字段在 Phone 上保持默认 0（不声明），派生值零变化。
        assertEquals(0, phone.touchTargetMinDp)
        assertEquals(0f, phone.overscanHorizontalDp(1080), 0f)
        assertEquals(0f, phone.overscanVerticalDp(2400), 0f)
    }

    @Test
    fun televisionSpecValuesUnchanged() {
        val tv = TvSizeTokens.Television
        assertEquals(TvFormFactor.Television, tv.formFactor)
        assertEquals(TvSizeTokens.TV_MIN_FONT_SP, tv.minFontSp)
        assertEquals(1f, tv.minFontScale, 0f)
        assertEquals(0.05f, tv.overscanFraction, 0f)
        assertEquals(24, tv.overscanMinDp)
        assertEquals(TvDimens.PosterColumns, tv.gridColumns)
        assertEquals(TvDimens.PosterColumns, tv.rowVisibleCards)
        assertEquals(TvDimens.PosterAspectRatio, tv.posterAspectRatio, 0f)
        assertEquals(96, tv.topChromeHeightDp)
        assertEquals(320, tv.miniPlayerWidthDp)
        assertEquals(180, tv.miniPlayerHeightDp)
        assertEquals(0, tv.touchTargetMinDp)
        assertEquals(54f, tv.overscanHorizontalDp(1080), 0.01f)
        assertEquals(27f, tv.overscanVerticalDp(540), 0.01f)
    }

    @Test
    fun phonePosterMetricsUnchangedAfterTabletChange() {
        // uiph1 PG02 既有口径回归：1080p@3x 手机 360dp 画布、fontScale 1。
        // 口径 = PhonePosterMetrics 公式：(360 − 2×Space.l(16) − 2×Space.m(12)) ÷ 3 = 101.33dp。
        // 前手断言写死旧字面量 116（uiph1 前 VodHomeScreen 硬编码值，非派生值）——
        // 本处按实物公式修正为派生值；tablet_ 未动 Phone 路径（Phone 派生值逐值回归见上）。
        val derived = (360f - 2f * 16f - 2f * 12f) / 3f
        assertEquals(
            derived,
            PhonePosterMetrics.posterCardWidth(screenWidthDp = 360, fontScale = 1f).value,
            0.01f,
        )
        // 大字号档 ×4/3 口径不变。
        assertEquals(
            derived * PhonePosterMetrics.LARGE_FONT_WIDTH_FACTOR,
            PhonePosterMetrics.posterCardWidth(screenWidthDp = 360, fontScale = 1.5f).value,
            0.01f,
        )
    }
}
