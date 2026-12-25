package com.fanqie.media.ui.phone
import android.util.Log
import androidx.compose.animation.core.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import com.fanqie.media.ui.theme.DesignTokens
import kotlin.math.abs
internal const val MOTION_LOG_TAG = "FanqieIptvMotion"
internal object SmoothBMotion {
    const val FOCUS_ENABLED = true
    const val PRESS_ENABLED = true
    const val ENTER_ENABLED = true
    const val EXPAND_ENABLED = true
    const val EVIDENCE_LOG = true
    const val FOCUS_SCALE = 1.03f
    const val PRESS_SCALE = 0.97f
    const val ENTER_TRANSLATE_DP = 8f
    const val FLING_MIN_VELOCITY_PX_PER_SEC = 1_200f
}
internal class FlingMotionGate(private val minVelocityPxPerSec: Float = SmoothBMotion.FLING_MIN_VELOCITY_PX_PER_SEC) {
    enum class Phase { IDLE, FLINGING }
    var phase: Phase = Phase.IDLE
        private set
    val shouldAnimateEnter: Boolean
        get() = phase != Phase.FLINGING
    fun onGestureEnd(velocityPxPerSec: Float): Phase {
        if (abs(velocityPxPerSec) >= minVelocityPxPerSec) { phase = Phase.FLINGING }
        return phase
    }
    fun onScrollStopped(): Phase { phase = Phase.IDLE; return phase }
}
internal class LiftVelocityTracker {
    private var lastY = 0f
    private var lastTimeMillis = 0L
    private var velocityY = 0f
    fun addPosition(y: Float, timeMillis: Long) {
        if (lastTimeMillis != 0L) {
            val deltaMs = timeMillis - lastTimeMillis
            if (deltaMs in 1..MAX_SAMPLE_GAP_MILLIS) {
                val instant = (y - lastY) / deltaMs * 1_000f
                velocityY = if (velocityY == 0f) {
                    instant
                } else { velocityY * VELOCITY_SMOOTHING + instant * (1f - VELOCITY_SMOOTHING) }
            }
        }
        lastY = y
        lastTimeMillis = timeMillis
    }
    fun velocityPxPerSec(): Float = velocityY
    private companion object { const val MAX_SAMPLE_GAP_MILLIS = 150L; const val VELOCITY_SMOOTHING = 0.55f }
}
@Composable internal fun Modifier.cardFocusPressMotion(focused: Boolean, pressed: Boolean, enterProgress: State<Float>? = null): Modifier {
    val focusScale = animateFloatAsState(
        targetValue = if (SmoothBMotion.FOCUS_ENABLED && focused) SmoothBMotion.FOCUS_SCALE else 1f,
        animationSpec = tween(DesignTokens.Motion.MEDIUM_MS), label = "card-focus-scale")
    val pressScale = animateFloatAsState(
        targetValue = if (SmoothBMotion.PRESS_ENABLED && pressed) SmoothBMotion.PRESS_SCALE else 1f,
        animationSpec = tween(DesignTokens.Motion.SHORT_MS), label = "card-press-scale")
    return graphicsLayer {
        val enter = enterProgress?.value ?: 1f
        val scale = focusScale.value * pressScale.value
        alpha = enter
        scaleX = scale
        scaleY = scale
        translationY = (1f - enter) * SmoothBMotion.ENTER_TRANSLATE_DP * density
    }
}
@Composable internal fun rememberEnterAnimationState(animate: Boolean): State<Float> {
    val progress = remember { Animatable(if (animate && SmoothBMotion.ENTER_ENABLED) 0f else 1f) }
    LaunchedEffect(animate) {
        if (SmoothBMotion.EVIDENCE_LOG) { Log.d(MOTION_LOG_TAG, "CARD_ENTER animate=$animate") }
        if (animate && SmoothBMotion.ENTER_ENABLED) {
            progress.animateTo(1f, tween(DesignTokens.Motion.LONG_MS))
        } else { progress.snapTo(1f) }
    }
    return progress.asState()
}
