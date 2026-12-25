package com.fanqie.media.player
import androidx.media3.common.PlaybackParameters
object PlaybackSpeeds {
    val STEPS: List<Float> = listOf(0.5f, 0.7f, 1f, 1.5f, 2f, 3f)
    const val NORMAL: Float = 1f
    const val BOOST: Float = 2f
    const val PITCH: Float = 1f
    fun normalize(stored: Float?): Float {
        if (stored == null || stored.isNaN() || stored <= 0f) return NORMAL
        return STEPS.minByOrNull { kotlin.math.abs(it - stored) } ?: NORMAL
    }
    fun effective(userSpeed: Float, boosting: Boolean): Float = if (boosting) BOOST else normalize(userSpeed)
    fun parameters(userSpeed: Float, boosting: Boolean): PlaybackParameters = PlaybackParameters(effective(userSpeed, boosting), PITCH)
    fun label(speed: Float): String {
        val s = normalize(speed)
        if (s == NORMAL) return "正常"
        val text = if (s * 10f % 10f == 0f) s.toInt().toString() else s.toString()
        return "${text}倍"
    }
    fun indexOf(speed: Float): Int {
        val s = normalize(speed)
        val i = STEPS.indexOfFirst { kotlin.math.abs(it - s) < 0.001f }
        return if (i >= 0) i else STEPS.indexOf(NORMAL)
    }
    fun faster(speed: Float): Float = STEPS.lastOrNull { it <= normalize(speed) }?.let { current -> STEPS.firstOrNull { it > current } ?: current } ?: NORMAL
    fun slower(speed: Float): Float {
        val current = normalize(speed)
        return STEPS.lastOrNull { it < current } ?: current
    }
}
