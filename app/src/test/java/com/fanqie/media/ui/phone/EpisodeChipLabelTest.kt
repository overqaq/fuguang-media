package com.fanqie.media.ui.phone

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 选集弹层每格显示的字：能安全降级成数字就只留数字，认不出的原样显示。
 */
class EpisodeChipLabelTest {

    @Test
    fun `第 N 集只留数字`() {
        assertEquals("1", episodeChipLabel("第1集"))
        assertEquals("12", episodeChipLabel("第 12 集"))
        assertEquals("3", episodeChipLabel("第3话"))
        assertEquals("7", episodeChipLabel("第7期"))
        assertEquals("9", episodeChipLabel("EP9"))
    }

    @Test
    fun `认不出的集名原样显示不硬截`() {
        assertEquals("正片", episodeChipLabel("正片"))
        assertEquals("HD", episodeChipLabel("HD"))
        assertEquals("更新至20集", episodeChipLabel("更新至20集"))
        assertEquals("第1集 预告片", episodeChipLabel("第1集 预告片"))
    }

    @Test
    fun `前后空格不影响判断`() {
        assertEquals("5", episodeChipLabel("  第5集  "))
    }
}
