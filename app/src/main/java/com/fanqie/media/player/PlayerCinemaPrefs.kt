package com.fanqie.media.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import java.util.Locale

enum class VideoAspectMode(val key: String, val label: String, val shortLabel: String) {
    FIT("fit", "自适应（原比例）", "适应"),
    FILL("fill", "铺满裁切（去黑边）", "铺满"),
    STRETCH("stretch", "全屏拉伸", "拉伸"),
    ;

    @OptIn(UnstableApi::class)
    fun resizeMode(): Int = when (this) {
        FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        STRETCH -> AspectRatioFrameLayout.RESIZE_MODE_FILL
    }

    fun next(): VideoAspectMode = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromKey(key: String?): VideoAspectMode = entries.firstOrNull { it.key == key } ?: FIT
    }
}

enum class SleepTimerOption(val label: String, val durationMs: Long, val endOfEpisode: Boolean = false) {
    OFF("关闭", 0L),
    END_OF_EPISODE("播完本集", 0L, endOfEpisode = true),
    MIN_15("15 分钟", 15 * 60_000L),
    MIN_30("30 分钟", 30 * 60_000L),
    MIN_60("60 分钟", 60 * 60_000L),
    ;

    fun next(): SleepTimerOption = entries[(ordinal + 1) % entries.size]
}

object SkipSegmentOptions {
    val INTRO_SECONDS: List<Int> = listOf(0, 30, 60, 90, 120)
    val OUTRO_SECONDS: List<Int> = listOf(0, 60, 90, 120, 150)

    fun format(seconds: Int): String {
        if (seconds <= 0) return "关"
        val min = seconds / 60
        val sec = seconds % 60
        return if (min > 0 && sec > 0) "${min}分${sec}秒"
        else if (min > 0) "${min}分钟"
        else "${sec}秒"
    }

    fun nextIntro(current: Int): Int {
        val idx = INTRO_SECONDS.indexOf(current)
        return INTRO_SECONDS[(idx + 1) % INTRO_SECONDS.size]
    }

    fun nextOutro(current: Int): Int {
        val idx = OUTRO_SECONDS.indexOf(current)
        return OUTRO_SECONDS[(idx + 1) % OUTRO_SECONDS.size]
    }

    fun shouldAutoSkipIntro(introSeconds: Int, positionMs: Long, durationMs: Long): Boolean {
        if (introSeconds <= 0) return false
        val targetMs = introSeconds * 1_000L
        if (durationMs > 0L && targetMs >= durationMs - 15_000L) return false
        return positionMs in 0L..12_000L && positionMs < targetMs
    }

    fun shouldTriggerOutroSkip(outroSeconds: Int, positionMs: Long, durationMs: Long): Boolean {
        if (outroSeconds <= 0 || durationMs <= 0L) return false
        val remainingMs = durationMs - positionMs
        val thresholdMs = outroSeconds * 1_000L
        return remainingMs in 1L..thresholdMs && positionMs > 30_000L
    }
}

object PlayerCinemaPrefs {
    private const val FILE = "fanqie_player_cinema"
    private const val KEY_ASPECT = "aspect_mode"
    private const val KEY_SKIP_INTRO = "skip_intro_sec"
    private const val KEY_SKIP_OUTRO = "skip_outro_sec"

    fun loadAspect(context: Context): VideoAspectMode =
        VideoAspectMode.fromKey(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_ASPECT, null))

    fun saveAspect(context: Context, mode: VideoAspectMode) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY_ASPECT, mode.key).apply()
    }

    fun loadSkipIntroSeconds(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(KEY_SKIP_INTRO, 0)
            .takeIf { it in SkipSegmentOptions.INTRO_SECONDS } ?: 0

    fun saveSkipIntroSeconds(context: Context, seconds: Int) {
        val normalized = if (seconds in SkipSegmentOptions.INTRO_SECONDS) seconds else 0
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putInt(KEY_SKIP_INTRO, normalized).apply()
    }

    fun loadSkipOutroSeconds(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(KEY_SKIP_OUTRO, 0)
            .takeIf { it in SkipSegmentOptions.OUTRO_SECONDS } ?: 0

    fun saveSkipOutroSeconds(context: Context, seconds: Int) {
        val normalized = if (seconds in SkipSegmentOptions.OUTRO_SECONDS) seconds else 0
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putInt(KEY_SKIP_OUTRO, normalized).apply()
    }
}

data class MediaTrackChoice(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val selected: Boolean,
)

data class PlayerStreamStats(
    val width: Int = 0,
    val height: Int = 0,
    val fps: Float = 0f,
    val videoCodec: String = "",
    val audioCodec: String = "",
    val audioChannels: Int = 0,
    val bitrateKbps: Int = 0,
    val bufferedPercent: Int = 0,
    val bufferedPositionMs: Long = 0L,
) {
    val resolutionBadge: String?
        get() = when {
            height >= 2000 || width >= 3600 -> "4K"
            height >= 1400 || width >= 2500 -> "2K"
            height >= 1000 || width >= 1800 -> "1080P"
            height >= 680 || width >= 1200 -> "720P"
            height > 0 -> "${height}P"
            else -> null
        }

    val fpsBadge: String?
        get() = if (fps >= 48f) "${fps.toInt()}fps" else null

    val compactSummary: String
        get() = listOfNotNull(
            resolutionBadge,
            fpsBadge,
            videoCodec.takeIf { it.isNotBlank() },
        ).joinToString(" · ")

    val resolutionText: String
        get() = if (width > 0 && height > 0) "${width}×${height}" else "检测中"

    val codecText: String
        get() = listOf(videoCodec, audioCodec).filter { it.isNotBlank() }.joinToString(" / ").ifBlank { "自动" }
}

object PlayerRuntimeInspector {
    @OptIn(UnstableApi::class)
    fun inspectStats(player: Player?): PlayerStreamStats {
        if (player == null) return PlayerStreamStats()
        var width = player.videoSize.width
        var height = player.videoSize.height
        var fps = 0f
        var vCodec = ""
        var aCodec = ""
        var channels = 0
        var bitrate = 0
        val tracks = runCatching { player.currentTracks }.getOrNull()
        if (tracks != null) {
            for (group in tracks.groups) {
                if (!group.isSelected) continue
                for (i in 0 until group.length) {
                    if (!group.isTrackSelected(i)) continue
                    val fmt = group.getTrackFormat(i)
                    when (group.type) {
                        C.TRACK_TYPE_VIDEO -> {
                            if (width <= 0 && fmt.width > 0) width = fmt.width
                            if (height <= 0 && fmt.height > 0) height = fmt.height
                            if (fmt.frameRate > 0f) fps = fmt.frameRate
                            if (vCodec.isBlank()) vCodec = prettyCodec(fmt.sampleMimeType, fmt.codecs)
                            if (fmt.bitrate > 0) bitrate += fmt.bitrate
                        }
                        C.TRACK_TYPE_AUDIO -> {
                            if (aCodec.isBlank()) aCodec = prettyCodec(fmt.sampleMimeType, fmt.codecs)
                            if (fmt.channelCount > 0) channels = fmt.channelCount
                            if (fmt.bitrate > 0) bitrate += fmt.bitrate
                        }
                    }
                }
            }
        }
        return PlayerStreamStats(
            width = width,
            height = height,
            fps = fps,
            videoCodec = vCodec,
            audioCodec = aCodec,
            audioChannels = channels,
            bitrateKbps = if (bitrate > 0) bitrate / 1000 else 0,
            bufferedPercent = player.bufferedPercentage.coerceIn(0, 100),
            bufferedPositionMs = player.bufferedPosition.coerceAtLeast(0L),
        )
    }

    fun listTracks(player: Player?, trackType: Int): List<MediaTrackChoice> {
        if (player == null) return emptyList()
        val tracks = runCatching { player.currentTracks }.getOrNull() ?: return emptyList()
        val out = mutableListOf<MediaTrackChoice>()
        tracks.groups.forEachIndexed { gIdx, group ->
            if (group.type != trackType) return@forEachIndexed
            for (tIdx in 0 until group.length) {
                if (!group.isTrackSupported(tIdx)) continue
                val fmt = group.getTrackFormat(tIdx)
                val label = formatTrackLabel(fmt, trackType, out.size + 1)
                out += MediaTrackChoice(
                    groupIndex = gIdx,
                    trackIndex = tIdx,
                    label = label,
                    selected = group.isTrackSelected(tIdx),
                )
            }
        }
        return out
    }

    fun selectTrack(player: Player?, trackType: Int, choice: MediaTrackChoice?) {
        if (player == null) return
        val tracks = runCatching { player.currentTracks }.getOrNull() ?: return
        val builder = player.trackSelectionParameters.buildUpon()
        if (choice == null) {
            builder.setTrackTypeDisabled(trackType, true)
            builder.clearOverridesOfType(trackType)
        } else {
            val group = tracks.groups.getOrNull(choice.groupIndex) ?: return
            builder.setTrackTypeDisabled(trackType, false)
            builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, listOf(choice.trackIndex)))
        }
        player.trackSelectionParameters = builder.build()
    }

    fun formatDuration(ms: Long): String {
        val total = ms.coerceAtLeast(0L) / 1000L
        val hours = total / 3600L
        val minutes = (total % 3600L) / 60L
        val seconds = total % 60L
        return if (hours > 0L) String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        else String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
    }

    fun formatRemainingTimer(remainingMs: Long): String {
        val totalSec = (remainingMs.coerceAtLeast(0L) + 999L) / 1000L
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return String.format(Locale.ROOT, "%02d:%02d", min, sec)
    }

    private fun formatTrackLabel(fmt: Format, trackType: Int, index: Int): String {
        val custom = fmt.label?.trim().orEmpty()
        val lang = fmt.language?.trim().orEmpty().let(::prettyLanguage)
        val channels = if (trackType == C.TRACK_TYPE_AUDIO && fmt.channelCount > 0) {
            when (fmt.channelCount) {
                1 -> "单声道"
                2 -> "立体声"
                6 -> "5.1声道"
                8 -> "7.1声道"
                else -> "${fmt.channelCount}声道"
            }
        } else ""
        val parts = listOf(custom, lang, channels).filter { it.isNotBlank() }.distinct()
        val prefix = if (trackType == C.TRACK_TYPE_AUDIO) "音轨" else "字幕"
        return if (parts.isNotEmpty()) parts.joinToString(" · ") else "$prefix $index"
    }

    private fun prettyLanguage(code: String): String = when (code.lowercase(Locale.ROOT)) {
        "zh", "zho", "chi", "zh-cn", "zh-hans" -> "中文"
        "zh-tw", "zh-hk", "zh-hant" -> "繁体中文"
        "yue" -> "粤语"
        "en", "eng" -> "英语"
        "ja", "jpn" -> "日语"
        "ko", "kor" -> "韩语"
        "und", "" -> ""
        else -> code.uppercase(Locale.ROOT)
    }

    private fun prettyCodec(mime: String?, codecs: String?): String {
        val raw = "${mime.orEmpty()} ${codecs.orEmpty()}".lowercase(Locale.ROOT)
        return when {
            "hevc" in raw || "hvc1" in raw || "hev1" in raw || "h265" in raw -> "H.265"
            "avc" in raw || "h264" in raw -> "H.264"
            "av01" in raw || "av1" in raw -> "AV1"
            "vp9" in raw -> "VP9"
            "eac3" in raw || "ec-3" in raw -> "Dolby+"
            "ac3" in raw || "ac-3" in raw -> "Dolby"
            "mp4a" in raw || "aac" in raw -> "AAC"
            "opus" in raw -> "Opus"
            "flac" in raw -> "FLAC"
            else -> ""
        }
    }
}
