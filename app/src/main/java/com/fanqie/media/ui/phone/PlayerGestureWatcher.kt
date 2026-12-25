package com.fanqie.media.ui.phone

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager

class PlayerGestureWatcher(
    private val context: Context,
    private val onLevel: (GestureZone, Float) -> Unit,
    private val onDragStart: (GestureZone) -> Unit,
    private val onDoubleTap: () -> Unit,
    private val onSingleTap: () -> Unit,
    private val isLocked: () -> Boolean = { false },
    private val onDoubleTapRegion: ((DoubleTapRegion) -> Unit)? = null,
    private val onSeekStart: () -> Unit = {},
    private val onSeekDrag: (dx: Float, widthPx: Float) -> Unit = { _, _ -> },
    private val onSeekEnd: (commit: Boolean) -> Unit = {},
    private val enablePortraitEpisodeSwipe: () -> Boolean = { false },
    private val onVerticalEpisodeSwipePreview: (deltaY: Float) -> Unit = {},
    private val onVerticalEpisodeSwipeEnd: (direction: Int) -> Unit = {},
) {
    private enum class DragMode { NONE, VERTICAL, HORIZONTAL, EPISODE_SWIPE }

    private val handler = Handler(Looper.getMainLooper())
    private var downX = 0f
    private var downY = 0f
    private var startLevel = 0f
    private var zone: GestureZone? = null
    private var dragMode = DragMode.NONE
    private var zoneActive = false
    private var lastTapAt = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private val singleTapRunnable = Runnable { lastTapAt = 0L; onSingleTap() }

    fun onTouch(view: View, event: MotionEvent): Boolean {
        if (isLocked()) {
            return when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (distancePx(event.x - downX, event.y - downY) < DRAG_SLOP_PX * 1.5f) {
                        onSingleTap()
                    }
                    true
                }
                else -> true
            }
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                dragMode = DragMode.NONE
                zoneActive = !inBottomReservedZone(event.y, view.height)
                zone = if (zoneActive) gestureZoneOf(event.x, view.width) else null
                startLevel = when (zone) {
                    GestureZone.BRIGHTNESS -> brightnessOf(context)
                    GestureZone.VOLUME -> volumeLevelOf(context)
                    null -> 0f
                }
                return zoneActive
            }
            MotionEvent.ACTION_MOVE -> {
                if (!zoneActive || zone == null) return false
                val dx = event.x - downX
                val dy = event.y - downY
                if (dragMode == DragMode.NONE) {
                    when {
                        isVerticalDrag(dx, dy) -> {
                            dragMode = if (enablePortraitEpisodeSwipe() && isCenterSwipeZone(downX, view.width)) {
                                DragMode.EPISODE_SWIPE
                            } else {
                                DragMode.VERTICAL
                            }
                            onDragStart(zone!!)
                        }
                        isHorizontalDrag(dx, dy) -> {
                            dragMode = DragMode.HORIZONTAL
                            onSeekStart()
                        }
                    }
                }
                when (dragMode) {
                    DragMode.VERTICAL -> {
                        onLevel(zone!!, levelFromDrag(startLevel, dy, view.height.toFloat()))
                        return true
                    }
                    DragMode.EPISODE_SWIPE -> {
                        onVerticalEpisodeSwipePreview(dy)
                        return true
                    }
                    DragMode.HORIZONTAL -> {
                        onSeekDrag(dx, view.width.toFloat())
                        return true
                    }
                    DragMode.NONE -> return false
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!zoneActive) return false
                if (dragMode == DragMode.VERTICAL) {
                    dragMode = DragMode.NONE
                    return true
                }
                if (dragMode == DragMode.EPISODE_SWIPE) {
                    dragMode = DragMode.NONE
                    onVerticalEpisodeSwipeEnd(portraitEpisodeSwipeDirection(event.y - downY))
                    return true
                }
                if (dragMode == DragMode.HORIZONTAL) {
                    dragMode = DragMode.NONE
                    onSeekEnd(true)
                    return true
                }
                val now = SystemClock.uptimeMillis()
                val dist = distancePx(event.x - lastTapX, event.y - lastTapY)
                if (isDoubleTap(now - lastTapAt, dist)) {
                    handler.removeCallbacks(singleTapRunnable)
                    lastTapAt = 0L
                    val region = doubleTapRegionOf(event.x, view.width)
                    if (onDoubleTapRegion != null) onDoubleTapRegion.invoke(region) else onDoubleTap()
                } else {
                    lastTapAt = now
                    lastTapX = event.x
                    lastTapY = event.y
                    handler.removeCallbacks(singleTapRunnable)
                    handler.postDelayed(singleTapRunnable, DOUBLE_TAP_WINDOW_MS)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (dragMode == DragMode.HORIZONTAL) onSeekEnd(false)
                if (dragMode == DragMode.EPISODE_SWIPE) onVerticalEpisodeSwipeEnd(0)
                dragMode = DragMode.NONE
                return zoneActive
            }
        }
        return false
    }
}

fun brightnessOf(context: Context): Float {
    val attributes = context.findActivityForGestures()?.window?.attributes
    val value = attributes?.screenBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    return if (value == null || value < 0f) BRIGHTNESS_FALLBACK_START else value.coerceIn(0f, 1f)
}

fun setBrightnessOf(context: Context, level: Float) {
    val window = context.findActivityForGestures()?.window ?: return
    val attributes = window.attributes
    attributes.screenBrightness = level.coerceIn(0f, 1f)
    window.attributes = attributes
}

fun resetBrightnessOf(context: Context) {
    val window = context.findActivityForGestures()?.window ?: return
    val attributes = window.attributes
    attributes.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    window.attributes = attributes
}

fun volumeMaxOf(context: Context): Int = audioManagerOf(context)?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15

fun volumeLevelOf(context: Context): Float {
    val manager = audioManagerOf(context) ?: return 0f
    val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    return manager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max.toFloat()
}

fun setVolumeOf(context: Context, level: Float) {
    val manager = audioManagerOf(context) ?: return
    val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    manager.setStreamVolume(AudioManager.STREAM_MUSIC, volumeStep(level, max), 0)
}

private fun audioManagerOf(context: Context): AudioManager? = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

private fun Context.findActivityForGestures(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}
