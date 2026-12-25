package com.fanqie.media.music
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
@androidx.annotation.OptIn(UnstableApi::class)
class MusicPlaybackService : MediaSessionService() {
    private var player: ExoPlayer? = null
    private var session: MediaSession? = null
    override fun onCreate() {
        super.onCreate()
        val exoPlayer = ExoPlayer.Builder(this).setAudioAttributes(AudioAttributes.DEFAULT,  true).setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(SEEK_INCREMENT_MS).setSeekForwardIncrementMs(SEEK_INCREMENT_MS)
            .setMediaSourceFactory(ProgressiveMediaSource.Factory(DefaultHttpDataSource.Factory().setUserAgent(USER_AGENT).setAllowCrossProtocolRedirects(true),))
            .build()
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        session = MediaSession.Builder(this, exoPlayer).apply {
                if (launchIntent != null) {
                    setSessionActivity(PendingIntent.getActivity(this@MusicPlaybackService, 0, launchIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,))
                }
            }.build()
        player = exoPlayer
        Log.i(TAG, "MUSIC_SERVICE_READY")
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session
    override fun onTaskRemoved(rootIntent: Intent?) {
        val current = player
        if (current == null || !current.playWhenReady || current.currentMediaItem == null) { stopSelf() }
        super.onTaskRemoved(rootIntent)
    }
    override fun onDestroy() {
        session?.release()
        session = null
        player?.release()
        player = null
        super.onDestroy()
    }
    companion object {
        private const val TAG = "FanqieRoute"
        const val SEEK_INCREMENT_MS = 10_000L
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) Fuguang/0.5"
    }
}
fun musicSessionToken(context: android.content.Context) =
    androidx.media3.session.SessionToken(context.applicationContext, ComponentName(context.applicationContext, MusicPlaybackService::class.java))
