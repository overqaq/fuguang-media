package com.fanqie.media.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 倍速与长按加速的纯逻辑单测（主人 2026-12-21 定档：0.5 / 0.7 / 1 / 1.5 / 2 / 3，
 * 长按加速 2 倍，加速保持人声）。
 *
 * 钉死四件事：档位不许漂、加速固定 2 倍且抬手回用户档、pitch 恒 1、脏值吸附。
 */
class PlaybackSpeedsTest {

    @Test
    fun `档位就是主人定的六档`() {
        assertEquals(listOf(0.5f, 0.7f, 1f, 1.5f, 2f, 3f), PlaybackSpeeds.STEPS)
    }

    @Test
    fun `长按加速固定2倍`() {
        assertEquals(2f, PlaybackSpeeds.BOOST, 0f)
        assertEquals(2f, PlaybackSpeeds.effective(1f, boosting = true), 0f)
        // 用户已经选了 3 倍，按住加速仍然按 2 倍（加速是"按住才快"，不是叠加）。
        assertEquals(2f, PlaybackSpeeds.effective(3f, boosting = true), 0f)
    }

    @Test
    fun `抬手回到用户自己选的倍速`() {
        assertEquals(1.5f, PlaybackSpeeds.effective(1.5f, boosting = false), 0f)
        assertEquals(0.5f, PlaybackSpeeds.effective(0.5f, boosting = false), 0f)
    }

    @Test
    fun `加速不改人声音高`() {
        // pitch 恒 1：这是"保持人声"的硬口径。
        assertEquals(1f, PlaybackSpeeds.parameters(1f, boosting = true).pitch, 0f)
        assertEquals(2f, PlaybackSpeeds.parameters(1f, boosting = true).speed, 0f)
        assertEquals(1f, PlaybackSpeeds.parameters(3f, boosting = false).pitch, 0f)
    }

    @Test
    fun `脏值吸附到最近档`() {
        assertEquals(1f, PlaybackSpeeds.normalize(null), 0f)
        assertEquals(1f, PlaybackSpeeds.normalize(0f), 0f)
        assertEquals(1f, PlaybackSpeeds.normalize(-2f), 0f)
        assertEquals(1f, PlaybackSpeeds.normalize(Float.NaN), 0f)
        // 旧版本可能存过 1.25，吸附到最近的 1。
        assertEquals(1f, PlaybackSpeeds.normalize(1.25f), 0f)
        assertEquals(1.5f, PlaybackSpeeds.normalize(1.4f), 0f)
        assertEquals(3f, PlaybackSpeeds.normalize(99f), 0f)
    }

    @Test
    fun `文案1倍写正常其余写几倍`() {
        assertEquals("正常", PlaybackSpeeds.label(1f))
        assertEquals("1.5倍", PlaybackSpeeds.label(1.5f))
        assertEquals("0.5倍", PlaybackSpeeds.label(0.5f))
        assertEquals("2倍", PlaybackSpeeds.label(2f))
        assertEquals("3倍", PlaybackSpeeds.label(3f))
    }

    @Test
    fun `上下档不越界`() {
        assertEquals(1.5f, PlaybackSpeeds.faster(1f), 0f)
        assertEquals(3f, PlaybackSpeeds.faster(3f), 0f)
        assertEquals(0.5f, PlaybackSpeeds.slower(0.5f), 0f)
        assertEquals(1f, PlaybackSpeeds.slower(1.5f), 0f)
    }

    @Test
    fun `档位下标给UI用`() {
        assertEquals(2, PlaybackSpeeds.indexOf(1f))
        assertEquals(5, PlaybackSpeeds.indexOf(3f))
        // 表外的值落到「正常」那一格，UI 不会崩。
        assertEquals(2, PlaybackSpeeds.indexOf(1.23f))
        assertFalse(PlaybackSpeeds.STEPS.isEmpty())
    }
}
