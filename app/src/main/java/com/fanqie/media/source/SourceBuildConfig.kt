package com.fanqie.media.source
import com.fanqie.media.BuildConfig
object SourceBuildConfig {
    fun current(): SourceConfig = SourceConfig(baseUrl = BuildConfig.SOURCES_BASE_URL, hmacKey = BuildConfig.SOURCES_HMAC_KEY, clientVersion = BuildConfig.VERSION_NAME)
    fun currentVod(): SourceConfig = SourceConfig(baseUrl = BuildConfig.SOURCES_BASE_URL, hmacKey = BuildConfig.SOURCES_HMAC_KEY, clientVersion = BuildConfig.VERSION_NAME, path = SourceContract.VOD_PATH)
    fun currentMusic(): SourceConfig = SourceConfig(baseUrl = BuildConfig.SOURCES_BASE_URL, hmacKey = BuildConfig.SOURCES_HMAC_KEY, clientVersion = BuildConfig.VERSION_NAME, path = SourceContract.MUSIC_PATH)
    fun currentManga(): SourceConfig = SourceConfig(baseUrl = BuildConfig.SOURCES_BASE_URL, hmacKey = BuildConfig.SOURCES_HMAC_KEY, clientVersion = BuildConfig.VERSION_NAME, path = SourceContract.MANGA_PATH)
    fun reportSharedKey(): String = BuildConfig.REPORTS_SHARED_KEY
}
