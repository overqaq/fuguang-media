package com.fanqie.media.iptv
object HotChannels {
    val BUILTIN_IDS: Set<String> = LiveScope.ALLOWED_IDS
    fun isHot(channel: IptvChannel): Boolean = channel.hot ?: (channel.id in BUILTIN_IDS)
    fun hotOnly(channelList: List<IptvChannel>): List<IptvChannel> = channelList.filter { isHot(it) && it.urls.isNotEmpty() }
}
