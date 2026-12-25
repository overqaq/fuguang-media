package com.fanqie.media.iptv
object LiveScope {
    val CCTV_MAIN_IDS: Set<String> = linkedSetOf(
        "cctv1", "cctv2", "cctv3", "cctv4", "cctv5", "cctv5+", "cctv6", "cctv7", "cctv8", "cctv9", "cctv10", "cctv11", "cctv12", "cctv13", "cctv14",
        "cctv15", "cctv16", "cctv17")
    val HOT_SATELLITE_IDS: Set<String> = linkedSetOf("湖南卫视", "浙江卫视", "江苏卫视", "东方卫视", "北京卫视", "广东卫视", "深圳卫视", "安徽卫视", "山东卫视")
    val ALLOWED_IDS: Set<String> = linkedSetOf<String>().apply { addAll(CCTV_MAIN_IDS); addAll(HOT_SATELLITE_IDS) }
    fun isAllowed(channel: IptvChannel): Boolean = channel.id in ALLOWED_IDS
    fun filter(channels: List<IptvChannel>): List<IptvChannel> = channels.filter(::isAllowed)
}
