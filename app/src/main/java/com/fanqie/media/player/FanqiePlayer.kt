package com.fanqie.media.player
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.*
import androidx.media3.exoplayer.*
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.*
import kotlinx.coroutines.flow.*
@androidx.annotation.OptIn(UnstableApi::class)
class FanqiePlayer(private val context: Context) {
    private var primary: ExoPlayer? = null
    private var secondary: ExoPlayer? = null
    private var primaryHttp: HeaderHttpFactory? = null
    private var secondaryHttp: HeaderHttpFactory? = null
    private val _playerFlow = MutableStateFlow<ExoPlayer?>(null)
    private val _secondaryPlayerFlow = MutableStateFlow<ExoPlayer?>(null)
    private val _raceVisible = MutableStateFlow(false)
    val playerFlow: StateFlow<ExoPlayer?> = _playerFlow
    val secondaryPlayerFlow: StateFlow<ExoPlayer?> = _secondaryPlayerFlow
    val raceVisible: StateFlow<Boolean> = _raceVisible
    var sessionErrorListener: ((String) -> Unit)? = null
    private class Session(val url: String, val onFirstFrame: () -> Unit, val onError: (String) -> Unit) {
        var firstFrameReached = false
    }
    private var primarySession: Session? = null
    private var secondarySession: Session? = null
    @Volatile private var activeSlot = SLOT_PRIMARY
    private val swapLedger = PlayerSwapLedger()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val primaryListener = newListener(SLOT_PRIMARY)
    private val secondaryListener = newListener(SLOT_SECONDARY)
    private fun newListener(slot: Int): Player.Listener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            val session = sessionOf(slot) ?: return
            if (session.firstFrameReached) return
            session.firstFrameReached = true
            Log.i(TAG, "PLAYER_FIRST_FRAME url=${session.url} slot=$slot")
            session.onFirstFrame()
            if (slot == SLOT_PRIMARY && secondary == null) {
                mainHandler.post { if (primary != null && secondary == null) ensureSecondaryPlayer() }
            }
        }
        override fun onPlayerError(error: PlaybackException) {
            val session = sessionOf(slot)
            val message = "${error.errorCodeName}: ${error.message}"
            if (session != null && !session.firstFrameReached) {
                session.firstFrameReached = true
                Log.w(TAG, "PLAYER_ERROR url=${session.url} slot=$slot err=${error.errorCodeName} ${error.message}")
                session.onError(message)
            } else {
                Log.w(TAG, "PLAYER_ERROR_MID url=${session?.url ?: "unbound"} slot=$slot" + " err=${error.errorCodeName} ${error.message}")
                if (slot == activeSlot) sessionErrorListener?.invoke(message)
            }
        }
    }
    private fun sessionOf(slot: Int): Session? = if (slot == SLOT_SECONDARY) secondarySession else primarySession
    private fun playerOf(slot: Int): ExoPlayer? = if (slot == SLOT_SECONDARY) secondary else primary
    private fun httpOf(slot: Int): HeaderHttpFactory? = if (slot == SLOT_SECONDARY) secondaryHttp else primaryHttp
    private fun buildExoPlayer(http: HeaderHttpFactory): ExoPlayer {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(MIN_BUFFER_MS, MAX_BUFFER_MS, BUFFER_FOR_PLAYBACK_MS, BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
            .setPrioritizeTimeOverSizeThresholds(true).build()
        val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        return ExoPlayer.Builder(context, renderers).setLoadControl(loadControl).setMediaSourceFactory(FastMediaSourceFactory(http)).build()
    }
    private fun ensurePrimaryPlayer() {
        if (primary == null) {
            val http = HeaderHttpFactory()
            primaryHttp = http
            primary = buildExoPlayer(http).also {
                    it.addListener(primaryListener)
                    primary = it
                    _playerFlow.value = it
                    Log.i(TAG, "PLAYER_CREATE slot=0")
                }
        }
        applySpeed()
    }
    private fun ensureSecondaryPlayer() {
        if (secondary == null) {
            val http = HeaderHttpFactory()
            secondaryHttp = http
            secondary = buildExoPlayer(http).also {
                    it.addListener(secondaryListener)
                    it.volume = 0f
                    secondary = it
                    _secondaryPlayerFlow.value = it
                    Log.i(TAG, "PLAYER_CREATE slot=1")
                }
        }
        applySpeed()
    }
    private fun ensurePlayers() { ensurePrimaryPlayer(); ensureSecondaryPlayer() }
    private var userSpeed: Float = PlaybackSpeeds.NORMAL
    private var boosting: Boolean = false
    fun userSpeed(): Float = userSpeed
    fun setUserSpeed(speed: Float) {
        userSpeed = PlaybackSpeeds.normalize(speed)
        applySpeed()
        Log.i(TAG, "PLAYER_SPEED user=$userSpeed boosting=$boosting")
    }
    fun setSpeedBoost(on: Boolean) {
        if (boosting == on) return
        boosting = on
        applySpeed()
        Log.i(TAG, "PLAYER_SPEED_BOOST on=$on user=$userSpeed")
    }
    private fun applySpeed() {
        val params = PlaybackSpeeds.parameters(userSpeed, boosting)
        primary?.playbackParameters = params
        secondary?.playbackParameters = params
    }
    private fun prepare(
        slot: Int, url: String, headers: Map<String, String>, mimeType: String?, connectTimeoutMs: Int, readTimeoutMs: Int, onFirstFrame: () -> Unit,
        onError: (String) -> Unit) {
        val exo = playerOf(slot) ?: return
        val http = httpOf(slot) ?: return
        val session = Session(url, onFirstFrame, onError)
        if (slot == SLOT_SECONDARY) secondarySession = session else primarySession = session
        http.headers = headers
        http.connectTimeoutMs = connectTimeoutMs
        http.readTimeoutMs = readTimeoutMs
        val itemBuilder = MediaItem.Builder().setUri(url)
        (mimeType ?: inferMimeType(url))?.let { itemBuilder.setMimeType(it) }
        exo.setMediaItem(itemBuilder.build())
        exo.prepare()
        exo.playWhenReady = true
    }
    fun play(
        url: String, headers: Map<String, String>, mimeType: String? = null, connectTimeoutMs: Int = 5_000, readTimeoutMs: Int = 5_000,
        onFirstFrame: () -> Unit, onError: (String) -> Unit
    ): ExoPlayer {
        ensurePrimaryPlayer()
        secondarySession = null
        secondary?.let {
            it.pause()
            it.stop()
            it.volume = 0f
        }
        primary?.volume = 1f
        _raceVisible.value = false
        activeSlot = SLOT_PRIMARY
        val existed = swapLedger.creates() > 0
        swapLedger.onPlay(reused = existed)
        prepare(
            slot = SLOT_PRIMARY, url = url, headers = headers, mimeType = mimeType, connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs, onFirstFrame = onFirstFrame, onError = onError)
        Log.i(TAG, "PLAYER_SWAP url=$url reused=$existed ${swapLedger.summary()}")
        return primary!!
    }
    fun startRace(
        primaryUrl: String, primaryHeaders: Map<String, String>, primaryMimeType: String?, primaryOnFirstFrame: () -> Unit,
        primaryOnError: (String) -> Unit, secondaryUrl: String, secondaryHeaders: Map<String, String>, secondaryMimeType: String?,
        secondaryOnFirstFrame: () -> Unit, secondaryOnError: (String) -> Unit, connectTimeoutMs: Int = 5_000, readTimeoutMs: Int = 5_000) {
        ensurePlayers()
        _raceVisible.value = false
        activeSlot = SLOT_PRIMARY
        primary?.volume = 1f
        secondary?.volume = 0f
        prepare(
            slot = SLOT_PRIMARY, url = primaryUrl, headers = primaryHeaders, mimeType = primaryMimeType, connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs, onFirstFrame = primaryOnFirstFrame, onError = primaryOnError)
        prepare(
            slot = SLOT_SECONDARY, url = secondaryUrl, headers = secondaryHeaders, mimeType = secondaryMimeType, connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs, onFirstFrame = secondaryOnFirstFrame, onError = secondaryOnError)
        Log.i(TAG, "PLAYER_RACE primary=$primaryUrl secondary=$secondaryUrl")
    }
    fun activatePrimary() {
        activeSlot = SLOT_PRIMARY
        _raceVisible.value = false
        secondarySession = null
        secondary?.let { it.volume = 0f; it.stop() }
        primary?.volume = 1f
        Log.i(TAG, "PLAYER_RACE_ACTIVATE slot=0")
    }
    fun activateSecondary() {
        activeSlot = SLOT_SECONDARY
        _raceVisible.value = true
        primarySession = null
        primary?.let { it.volume = 0f; it.stop() }
        secondary?.volume = 1f
        Log.i(TAG, "PLAYER_RACE_ACTIVATE slot=1")
    }
    fun stopPrimary() {
        primarySession = null
        primary?.stop()
        Log.i(TAG, "PLAYER_RACE_STOP slot=0 reason=rank1_timeout")
    }
    fun stopRace() {
        primarySession = null
        secondarySession = null
        primary?.stop()
        secondary?.let { it.volume = 0f; it.stop() }
        _raceVisible.value = false
        activeSlot = SLOT_PRIMARY
    }
    fun abandonPendingSession() {
        if (primarySession?.firstFrameReached != true) primarySession = null
        if (secondarySession?.firstFrameReached != true) secondarySession = null
    }
    fun stop() {
        primarySession = null
        secondarySession = null
        _raceVisible.value = false
        activeSlot = SLOT_PRIMARY
        primary?.volume = 1f
        secondary?.volume = 0f
        primary?.let { runCatching { it.stop() } }
        secondary?.let { runCatching { it.stop() } }
    }
    fun release() {
        primarySession = null
        secondarySession = null
        primary?.let {
            runCatching { it.removeListener(primaryListener) }
            runCatching { it.release() }
        }
        secondary?.let {
            runCatching { it.removeListener(secondaryListener) }
            runCatching { it.release() }
        }
        primary = null
        secondary = null
        _playerFlow.value = null
        _secondaryPlayerFlow.value = null
        _raceVisible.value = false
    }
    private fun activePlayer(): ExoPlayer? = if (activeSlot == SLOT_SECONDARY) secondary else primary
    fun playbackState(): Int = activePlayer()?.playbackState ?: Player.STATE_IDLE
    fun isPlaying(): Boolean = activePlayer()?.isPlaying == true
    @MainThread fun isPlayingOnMain(): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper()) { "雷 593: isPlaying 必须在主线程读" }
        return isPlaying()
    }
    fun positionMs(): Long = activePlayer()?.currentPosition ?: 0L
    fun lengthMs(): Long = activePlayer()?.duration?.takeIf { it > 0L } ?: 0L
    fun seekTo(positionMs: Long) {
        activePlayer()?.let { player -> player.seekTo(positionMs.coerceAtLeast(0L))
            player.playWhenReady = true
        }
    }
    fun inferMimeType(url: String, contentType: String? = null): String? {
        val lower = url.lowercase()
        val type = contentType?.lowercase().orEmpty()
        return when {
            type.contains("mpegurl") || lower.contains(".m3u8") || lower.contains(".m3u") || lower.contains("/hls/") -> MimeTypes.APPLICATION_M3U8
            type.contains("mp2t") || lower.endsWith(".ts") -> MimeTypes.VIDEO_MP2T
            type.contains("mp4") || lower.contains(".mp4") -> MimeTypes.VIDEO_MP4
            else -> null
        }
    }
    private class HeaderHttpFactory : HttpDataSource.Factory {
        @Volatile var headers: Map<String, String> = emptyMap()
        @Volatile var connectTimeoutMs: Int = 5_000
        @Volatile var readTimeoutMs: Int = 5_000
        private var factoryDefaults: Map<String, String> = emptyMap()
        override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): HttpDataSource.Factory {
            factoryDefaults = defaultRequestProperties
            return this
        }
        override fun createDataSource(): HttpDataSource = DefaultHttpDataSource.Factory().setDefaultRequestProperties(factoryDefaults + headers)
                .setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(connectTimeoutMs).setReadTimeoutMs(readTimeoutMs).createDataSource()
    }
    private class FastMediaSourceFactory(http: HttpDataSource.Factory) : MediaSource.Factory {
        private val hlsFactory = HlsMediaSource.Factory(http).setAllowChunklessPreparation(true)
        private val defaultFactory = DefaultMediaSourceFactory(http)
        override fun setDrmSessionManagerProvider(drmSessionManagerProvider: androidx.media3.exoplayer.drm.DrmSessionManagerProvider): MediaSource.Factory {
            hlsFactory.setDrmSessionManagerProvider(drmSessionManagerProvider)
            defaultFactory.setDrmSessionManagerProvider(drmSessionManagerProvider)
            return this
        }
        override fun setLoadErrorHandlingPolicy(loadErrorHandlingPolicy: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy): MediaSource.Factory {
            hlsFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
            defaultFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
            return this
        }
        override fun getSupportedTypes(): IntArray = defaultFactory.supportedTypes
        override fun createMediaSource(mediaItem: MediaItem): MediaSource {
            val mime = mediaItem.localConfiguration?.mimeType
            val uri = mediaItem.localConfiguration?.uri?.toString()?.lowercase().orEmpty()
            return if (mime == MimeTypes.APPLICATION_M3U8 || uri.contains(".m3u8")) {
                hlsFactory.createMediaSource(mediaItem)
            } else { defaultFactory.createMediaSource(mediaItem) }
        }
    }
    companion object {
        const val TAG = "FanqieRoute"
        private const val SLOT_PRIMARY = 0
        private const val SLOT_SECONDARY = 1
        private const val MIN_BUFFER_MS = 15_000
        private const val MAX_BUFFER_MS = 50_000
        private const val BUFFER_FOR_PLAYBACK_MS = 500
        private const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 1_500
    }
}
