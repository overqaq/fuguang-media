package com.fanqie.media.feedback

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedbackModelsTest {
    @Test
    fun resolvesSubmitMineAndFormUrlsCleanly() {
        assertEquals("https://api.example.com/v1/feedback", FeedbackContract.resolveSubmitUrl("https://api.example.com/"))
        assertEquals("https://api.example.com/v1/feedback/mine", FeedbackContract.resolveMineUrl("https://api.example.com/"))
        assertEquals("", FeedbackContract.resolveSubmitUrl(""))
        assertEquals(
            "https://api.example.com/v1/feedback/form?p=tv&v=0.4.3&t=0123456789abcdef01234567",
            FeedbackContract.resolveFormUrl("https://api.example.com/", "tv", "0.4.3", "0123456789abcdef01234567"),
        )
    }

    @Test
    fun validatesDraftBoundsAndCooldown() {
        assertNotNull(FeedbackContract.validate(FeedbackDraft(FeedbackCategory.SUGGESTION, "a")))
        assertNull(FeedbackContract.validate(FeedbackDraft(FeedbackCategory.SUGGESTION, "希望增加倍速记忆")))
        assertNotNull(FeedbackContract.validate(FeedbackDraft(FeedbackCategory.OTHER, "x".repeat(801))))

        assertEquals(0, FeedbackContract.cooldownRemainingSec(0L, 100_000L))
        assertEquals(10, FeedbackContract.cooldownRemainingSec(95_000L, 100_000L))
        assertEquals(0, FeedbackContract.cooldownRemainingSec(80_000L, 100_000L))
    }

    @Test
    fun buildsExpectedPayloadJsonWithPrivateToken() {
        val raw = FeedbackContract.buildPayloadJson(
            draft = FeedbackDraft(FeedbackCategory.PLAYBACK, "  晚高峰偶尔卡顿  ", "wx123"),
            appVersion = "0.4.3",
            versionCode = 7,
            platform = "phone",
            deviceModel = "Xiaomi 14",
            androidSdk = 34,
            clientToken = "abcdef0123456789abcdef01",
        )
        val obj = JSONObject(raw)
        assertEquals("playback", obj.getString("category"))
        assertEquals("播放卡顿", obj.getString("categoryLabel"))
        assertEquals("晚高峰偶尔卡顿", obj.getString("content"))
        assertEquals("wx123", obj.getString("contact"))
        assertEquals("abcdef0123456789abcdef01", obj.getString("clientToken"))
        assertEquals("0.4.3", obj.getString("appVersion"))
        assertEquals(7, obj.getInt("versionCode"))
        assertEquals("phone", obj.getString("platform"))
        assertEquals("Xiaomi 14", obj.getString("deviceModel"))
        assertEquals(34, obj.getInt("androidSdk"))
    }

    @Test
    fun parsesPrivateMineRecordsAndCountsUnreadReplies() {
        val json = """
            {
              "items": [
                {
                  "id": "fb001",
                  "createdAt": "2026-12-25 20:00:00",
                  "category": "suggestion",
                  "categoryLabel": "功能建议",
                  "content": "希望能加小窗",
                  "replyText": "已经加上画中画小窗啦，更新到新版即可体验！",
                  "repliedAt": "2026-12-25 21:30:00",
                  "status": "done"
                },
                {
                  "id": "fb002",
                  "createdAt": "2026-12-25 21:40:00",
                  "category": "playback",
                  "categoryLabel": "播放卡顿",
                  "content": "CCTV5有点卡",
                  "replyText": "",
                  "repliedAt": "",
                  "status": "open"
                }
              ]
            }
        """.trimIndent()
        val records = FeedbackContract.parseMineResponse(json)
        assertEquals(2, records.size)
        assertTrue(records[0].hasReply)
        assertFalse(records[1].hasReply)
        assertEquals("2026-12-25 21:30:00", FeedbackContract.latestReplyTimestamp(records))
        assertEquals(1, FeedbackContract.countUnreadReplies(records, ""))
        assertEquals(1, FeedbackContract.countUnreadReplies(records, "2026-12-25 21:00:00"))
        assertEquals(0, FeedbackContract.countUnreadReplies(records, "2026-12-25 21:30:00"))
    }

    @Test
    fun qrMatrixEncodesTokenizedFeedbackUrlCleanly() {
        val url = "https://api.example.com/v1/feedback/form?p=tv&v=0.4.3&t=0123456789abcdef01234567"
        val qr = QrMatrix.encode(url)
        // 77 bytes fits Version 5 ECC-M (size = 37x37)
        assertEquals(37, qr.size)
        assertTrue(qr.get(0, 0))
        assertTrue(qr.get(6, 0))
        assertTrue(qr.get(3, 3))
        assertTrue(qr.get(qr.size - 4, 3))
        assertTrue(qr.get(3, qr.size - 4))
        assertTrue(qr.get(8, qr.size - 8))
    }
}
