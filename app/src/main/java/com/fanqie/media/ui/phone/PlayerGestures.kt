package com.fanqie.media.ui.phone

import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.roundToInt

enum class GestureZone {
    BRIGHTNESS,
    VOLUME,
}

enum class DoubleTapRegion {
    LEFT,
    CENTER,
    RIGHT,
}

const val DOUBLE_TAP_WINDOW_MS = 300L
const val DOUBLE_TAP_SLOP_PX = 80f
const val DRAG_SLOP_PX = 24f
const val BOTTOM_RESERVED_RATIO = 0.82f
const val DOUBLE_TAP_SEEK_MS = 10_000L
const val FULL_WIDTH_SEEK_MS = 90_000L

fun gestureZoneOf(x: Float, width: Int): GestureZone = if (x < width / 2f) GestureZone.BRIGHTNESS else GestureZone.VOLUME

fun doubleTapRegionOf(x: Float, width: Int): DoubleTapRegion {
    if (width <= 0) return DoubleTapRegion.CENTER
    val ratio = x / width.toFloat()
    return when {
        ratio < 0.30f -> DoubleTapRegion.LEFT
        ratio > 0.70f -> DoubleTapRegion.RIGHT
        else -> DoubleTapRegion.CENTER
    }
}

fun inBottomReservedZone(y: Float, height: Int): Boolean = height > 0 && y > height * BOTTOM_RESERVED_RATIO

fun levelFromDrag(startLevel: Float, deltaY: Float, heightPx: Float): Float {
    if (heightPx <= 0f) return startLevel.coerceIn(0f, 1f)
    return (startLevel - deltaY / heightPx).coerceIn(0f, 1f)
}

fun isVerticalDrag(dx: Float, dy: Float, slopPx: Float = DRAG_SLOP_PX): Boolean {
    val absX = abs(dx)
    val absY = abs(dy)
    return absY > slopPx && absY > absX
}

fun isHorizontalDrag(dx: Float, dy: Float, slopPx: Float = DRAG_SLOP_PX): Boolean {
    val absX = abs(dx)
    val absY = abs(dy)
    return absX > slopPx && absX > absY * 1.15f
}

fun seekDeltaFromDrag(dx: Float, widthPx: Float, durationMs: Long): Long {
    if (widthPx <= 0f || durationMs <= 0L) return 0L
    val spanMs = minOf(FULL_WIDTH_SEEK_MS.toFloat(), maxOf(30_000f, durationMs * 0.25f))
    return ((dx / widthPx) * spanMs).roundToLong()
}

fun isDoubleTap(elapsedMs: Long, distancePx: Float, windowMs: Long = DOUBLE_TAP_WINDOW_MS, slopPx: Float = DOUBLE_TAP_SLOP_PX): Boolean =
    elapsedMs in 0L..windowMs && distancePx <= slopPx

fun distancePx(dx: Float, dy: Float): Float = kotlin.math.sqrt(dx * dx + dy * dy)
fun brightnessPercent(level: Float): Int = (level.coerceIn(0f, 1f) * 100f).roundToInt()
fun volumeStep(level: Float, maxStep: Int): Int = (level.coerceIn(0f, 1f) * maxStep).roundToInt().coerceIn(0, maxStep)

const val BRIGHTNESS_FALLBACK_START = 0.5f
const val PORTRAIT_EPISODE_SWIPE_THRESHOLD_PX = 140f

fun isCenterSwipeZone(x: Float, width: Int): Boolean {
    if (width <= 0) return false
    val ratio = x / width.toFloat()
    return ratio in 0.28f..0.72f
}

/** Returns +1 (swipe up -> next episode), -1 (swipe down -> previous episode), or 0 if below threshold. */
fun portraitEpisodeSwipeDirection(deltaY: Float, thresholdPx: Float = PORTRAIT_EPISODE_SWIPE_THRESHOLD_PX): Int = when {
    deltaY <= -thresholdPx -> 1
    deltaY >= thresholdPx -> -1
    else -> 0
}

data class GestureHud(val title: String, val percent: Int)
data class SeekPreviewHud(val targetMs: Long, val durationMs: Long, val deltaMs: Long)
