package com.fanqie.media.ui.tv

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 观感返工（主人 p230 真机判「正在直播那边全都是黑的」）：
 * 台标图取不到时的兜底字。台标原来全挂在 i.imgur.com，国内盒子连不上
 * （DNS 污染 + 443 不通），于是整排 16:9 黑块。现在图打进包里，
 * 没图的台走这档文字兜底，永远不是空白。
 */
class TvChannelLogoTest {

    @Test
    fun `带数字的台用数字兜底`() {
        assertEquals("4", logoFallbackText("CCTV-4"))
        assertEquals("5", logoFallbackText("CCTV-5+"))
        assertEquals("13", logoFallbackText("CCTV-13"))
    }

    @Test
    fun `没数字的台用首字兜底`() {
        assertEquals("湖", logoFallbackText("湖南卫视"))
        assertEquals("H", logoFallbackText(" hbo "))
    }

    @Test
    fun `空名字不会崩`() {
        assertEquals("", logoFallbackText("   "))
    }
}
