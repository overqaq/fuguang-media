package com.fanqie.media.player
import android.content.Context
object PlaybackSpeedPrefs {
    private const val PREFS = "player"
    private const val KEY_SPEED = "speed"
    fun load(context: Context): Float = PlaybackSpeeds.normalize(
            if (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(KEY_SPEED)) {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat(KEY_SPEED, 1f)
            } else { null },)
    fun save(context: Context, speed: Float) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putFloat(KEY_SPEED, PlaybackSpeeds.normalize(speed)).apply()
    }
}
