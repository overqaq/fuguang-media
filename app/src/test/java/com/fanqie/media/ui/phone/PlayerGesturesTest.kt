package com.fanqie.media.ui.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerGesturesTest {

    @Test
    fun `左半边调亮度右半边调音量`() {
        assertEquals(GestureZone.BRIGHTNESS, gestureZoneOf(x = 100f, width = 1080))
        assertEquals(GestureZone.BRIGHTNESS, gestureZoneOf(x = 539f, width = 1080))
        assertEquals(GestureZone.VOLUME, gestureZoneOf(x = 541f, width = 1080))
        assertEquals(GestureZone.VOLUME, gestureZoneOf(x = 1000f, width = 1080))
    }

    @Test
    fun `往上拖变大往下拖变小`() {
        // 整屏高 2000，从 0.5 起：往上拖 1000（dy=-1000）应该到 1.0
        assertEquals(1.0f, levelFromDrag(0.5f, deltaY = -1000f, heightPx = 2000f), 0.001f)
        assertEquals(0.0f, levelFromDrag(0.5f, deltaY = 1000f, heightPx = 2000f), 0.001f)
    }

    @Test
    fun `档位不会拖出界`() {
        assertEquals(1.0f, levelFromDrag(0.9f, deltaY = -5000f, heightPx = 2000f), 0.001f)
        assertEquals(0.0f, levelFromDrag(0.1f, deltaY = 5000f, heightPx = 2000f), 0.001f)
        // 屏幕高度拿不到时保持原样，不乱跳
        assertEquals(0.4f, levelFromDrag(0.4f, deltaY = -999f, heightPx = 0f), 0.001f)
    }

    @Test
    fun `竖向明显才算拖动_横向留给进度条`() {
        assertTrue(isVerticalDrag(dx = 5f, dy = -100f))
        assertTrue(isVerticalDrag(dx = -40f, dy = 100f))
        assertFalse("横着拖不算", isVerticalDrag(dx = 300f, dy = 10f))
        assertFalse("没超过阈值不算", isVerticalDrag(dx = 2f, dy = 10f))
        assertFalse("斜着但横向占优不算", isVerticalDrag(dx = 200f, dy = 100f))
    }

    @Test
    fun `底部进度条那块不抢手势`() {
        assertTrue(inBottomReservedZone(y = 1900f, height = 2000))
        assertFalse(inBottomReservedZone(y = 800f, height = 2000))
        assertFalse("拿不到高度时不拦", inBottomReservedZone(y = 1900f, height = 0))
    }

    @Test
    fun `双击要够近够快`() {
        assertTrue(isDoubleTap(elapsedMs = 180L, distancePx = 10f))
        assertTrue(isDoubleTap(elapsedMs = DOUBLE_TAP_WINDOW_MS, distancePx = 0f))
        assertFalse("太久就是两次单击", isDoubleTap(elapsedMs = 450L, distancePx = 0f))
        assertFalse("离太远是两只手同时点", isDoubleTap(elapsedMs = 100L, distancePx = 300f))
    }

    @Test
    fun `显示值换算`() {
        assertEquals(100, brightnessPercent(1f))
        assertEquals(0, brightnessPercent(0f))
        assertEquals(65, brightnessPercent(0.65f))
        assertEquals(8, volumeStep(0.5f, maxStep = 15))
        assertEquals(15, volumeStep(2f, maxStep = 15))
    }

    @Test
    fun `横向滑动快进快退识别与位移换算`() {
        assertTrue(isHorizontalDrag(dx = 120f, dy = 15f))
        assertTrue(isHorizontalDrag(dx = -100f, dy = 20f))
        assertFalse(isHorizontalDrag(dx = 20f, dy = 100f))
        assertFalse(isHorizontalDrag(dx = 10f, dy = 2f))

        val deltaRight = seekDeltaFromDrag(dx = 540f, widthPx = 1080f, durationMs = 3_600_000L)
        assertEquals(45_000L, deltaRight)
        val deltaLeft = seekDeltaFromDrag(dx = -540f, widthPx = 1080f, durationMs = 3_600_000L)
        assertEquals(-45_000L, deltaLeft)
        assertEquals(0L, seekDeltaFromDrag(dx = 200f, widthPx = 0f, durationMs = 3_600_000L))
        assertEquals(0L, seekDeltaFromDrag(dx = 200f, widthPx = 1080f, durationMs = 0L))
    }

    @Test
    fun `双击左中右三区分区准确`() {
        assertEquals(DoubleTapRegion.LEFT, doubleTapRegionOf(x = 150f, width = 1000))
        assertEquals(DoubleTapRegion.CENTER, doubleTapRegionOf(x = 500f, width = 1000))
        assertEquals(DoubleTapRegion.RIGHT, doubleTapRegionOf(x = 850f, width = 1000))
        assertEquals(DoubleTapRegion.CENTER, doubleTapRegionOf(x = 100f, width = 0))
    }

    @Test
    fun `短剧竖屏中区上下滑切集判断准确`() {
        assertFalse(isCenterSwipeZone(x = 150f, width = 1000))
        assertTrue(isCenterSwipeZone(x = 500f, width = 1000))
        assertFalse(isCenterSwipeZone(x = 850f, width = 1000))
        assertFalse(isCenterSwipeZone(x = 500f, width = 0))

        assertEquals(1, portraitEpisodeSwipeDirection(deltaY = -180f))
        assertEquals(-1, portraitEpisodeSwipeDirection(deltaY = 180f))
        assertEquals(0, portraitEpisodeSwipeDirection(deltaY = -80f))
        assertEquals(0, portraitEpisodeSwipeDirection(deltaY = 80f))
    }
}
