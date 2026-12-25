package com.fanqie.media.core
import java.text.Normalizer
data class ChannelEntry(val name: String, val url: String)
data class MergeStats(val input: Int, val groups: Int, val dedup: Int) {
    fun line(): String = "merge input=$input groups=$groups dedup=$dedup"
}
object ChannelNormalizer {
    private val traditionalToSimplified = mapOf(
        '頻' to '频', '視' to '视', '衛' to '卫', '臺' to '台', '灣' to '湾', '東' to '东', '廣' to '广', '電' to '电', '劇' to '剧', '綜' to '综', '藝' to '艺',
        '紀' to '纪', '實' to '实', '際' to '际', '聞' to '闻', '農' to '农', '業' to '业', '軍' to '军', '兒' to '儿', '動' to '动', '畫' to '画', '華' to '华',
        '國' to '国', '語' to '语', '樂' to '乐', '點' to '点', '時' to '时', '間' to '间', '開' to '开', '關' to '关', '雲' to '云', '龍' to '龙', '鳳' to '凤',
        '線' to '线', '網' to '网', '體' to '体', '財' to '财', '經' to '经', '戲' to '戏', '錄' to '录', '場' to '场', '標' to '标', '測' to '测', '備' to '备',
        '頻' to '频', '萬' to '万', '峽' to '峡', '縣' to '县', '陽' to '阳', '陰' to '阴', '寧' to '宁', '遼' to '辽', '蘇' to '苏', '滬' to '沪', '粵' to '粤',
        '閩' to '闽', '贛' to '赣', '陝' to '陕', '貴' to '贵', '慶' to '庆')
    private val aliases = mapOf(
        "brtv北京卫视" to "北京卫视", "黑龙卫视" to "黑龙江卫视", "cgtndocumentary" to "cgtn纪录", "cgtnspanish" to "cgtn西语", "cgtnfrench" to "cgtn法语",
        "cgtnrussian" to "cgtn俄语", "cgtnarabic" to "cgtn阿语", "上海东方卫视" to "东方卫视")
    private val qualitySuffixes = listOf(
        "超高清", "高清版", "高清", "超清", "蓝光", "標清", "标清", "流畅", "流暢", "4k", "8k", "uhd", "fhd", "hd", "sd", "1080p", "1080i", "720p", "576p", "480p",
        "360p", "h265", "hevc", "直播", "在線", "在线", "測試", "测试", "備用", "备用", "频道", "頻道")
    private val cctvDescriptors = listOf(
        "综合", "綜合", "财经", "財經", "综艺", "綜藝", "体育赛事", "体育", "體育", "电影", "電影", "电视剧", "電視劇", "纪录", "紀錄", "科教", "戏曲", "戲曲", "社会与法", "社會與法", "新闻", "新聞",
        "少儿", "少兒", "音乐", "音樂", "农业", "農業", "军事", "軍事", "中文国际", "中文國際", "外语", "外語")
    private val bracketRegex = Regex("[\\[\\(（【][^\\]\\)）】]*[\\]\\)）】]")
    private val separatorRegex = Regex("[\\s\\-_./·、,，:：;；'\"“”‘’]+")
    private val cctvPrefixRegex = Regex("^cctv\\d+")
    private val bareCctvRegex = Regex("^cctv\\d*$")
    fun normalize(name: String): String {
        var s = Normalizer.normalize(name, Normalizer.Form.NFKC).lowercase()
        s = buildString(s.length) { for (ch in s) append(traditionalToSimplified[ch] ?: ch) }
        s = bracketRegex.replace(s, "")
        s = separatorRegex.replace(s, "")
        var changed = true
        while (changed) {
            changed = false
            for (suffix in qualitySuffixes) {
                if (s.endsWith(suffix) && s.length > suffix.length) {
                    val stem = s.dropLast(suffix.length)
                    if ((suffix == "4k" || suffix == "8k") && bareCctvRegex.matches(stem)) { continue }
                    s = stem
                    changed = true
                    break
                }
            }
            if (changed) continue
            if (cctvPrefixRegex.containsMatchIn(s)) {
                for (descriptor in cctvDescriptors) {
                    if (s.endsWith(descriptor) && s.length > descriptor.length) {
                        s = s.dropLast(descriptor.length)
                        changed = true
                        break
                    }
                }
            }
        }
        val trimmed = s.trim()
        return aliases[trimmed] ?: trimmed
    }
    fun merge(entries: List<ChannelEntry>): MergeStats {
        val pairs = entries.map { normalize(it.name) to it.url }.filter { it.first.isNotEmpty() }
        return MergeStats(
            input = entries.size,
            groups = pairs.map { it.first }.toSet().size,
            dedup = pairs.distinct().size,)
    }
    fun stableGroupKey(name: String): String = normalize(name)
}
