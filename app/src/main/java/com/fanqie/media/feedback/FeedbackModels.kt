package com.fanqie.media.feedback

import org.json.JSONObject
import java.net.URLEncoder

enum class FeedbackCategory(val wire: String, val label: String, val tvQuickMessage: String) {
    SUGGESTION("suggestion", "功能建议", "电视端功能建议：希望持续优化体验"),
    PLAYBACK("playback", "播放卡顿", "电视端播放反馈：播放卡顿或加载较慢"),
    MISSING_CONTENT("missing_content", "片源缺失", "电视端片源反馈：想看的内容搜不到或暂无可用源"),
    UI_BUG("ui_bug", "界面/操作问题", "电视端界面或遥控器操作体验问题"),
    OTHER("other", "其他意见", "电视端其他使用意见"),
}

data class FeedbackDraft(
    val category: FeedbackCategory,
    val content: String,
    val contact: String = "",
)

data class FeedbackRecord(
    val id: String,
    val createdAt: String,
    val category: String,
    val categoryLabel: String,
    val content: String,
    val replyText: String = "",
    val repliedAt: String = "",
    val status: String = "open",
) {
    val hasReply: Boolean get() = replyText.isNotBlank()
}

sealed interface FeedbackSubmitState {
    data object Idle : FeedbackSubmitState
    data object Submitting : FeedbackSubmitState
    data class Success(val receiptId: String = "") : FeedbackSubmitState
    data class Error(val message: String) : FeedbackSubmitState
}

object FeedbackContract {
    const val SUBMIT_PATH = "/v1/feedback"
    const val MINE_PATH = "/v1/feedback/mine"
    const val FORM_PATH = "/v1/feedback/form"
    const val TOKEN_HEADER = "X-Feedback-Token"
    const val MIN_CONTENT_CHARS = 2
    const val MAX_CONTENT_CHARS = 800
    const val MAX_CONTACT_CHARS = 120
    const val COOLDOWN_MS = 15_000L

    fun resolveSubmitUrl(baseUrl: String): String {
        val base = baseUrl.trim().trimEnd('/')
        return if (base.isEmpty()) "" else "$base$SUBMIT_PATH"
    }

    fun resolveMineUrl(baseUrl: String): String {
        val base = baseUrl.trim().trimEnd('/')
        return if (base.isEmpty()) "" else "$base$MINE_PATH"
    }

    fun resolveFormUrl(baseUrl: String, platform: String, versionName: String, clientToken: String = ""): String {
        val base = baseUrl.trim().trimEnd('/')
        if (base.isEmpty()) return ""
        val p = URLEncoder.encode(platform, "UTF-8")
        val v = URLEncoder.encode(versionName, "UTF-8")
        val tokenPart = if (clientToken.isNotBlank()) "&t=${URLEncoder.encode(clientToken, "UTF-8")}" else ""
        return "$base$FORM_PATH?p=$p&v=$v$tokenPart"
    }

    fun validate(draft: FeedbackDraft): String? {
        val trimmed = draft.content.trim()
        if (trimmed.length < MIN_CONTENT_CHARS) return "请至少输入 $MIN_CONTENT_CHARS 个字的建议内容"
        if (trimmed.length > MAX_CONTENT_CHARS) return "内容请控制在 $MAX_CONTENT_CHARS 字以内"
        if (draft.contact.trim().length > MAX_CONTACT_CHARS) return "联系方式过长，请精简后再试"
        return null
    }

    fun cooldownRemainingSec(lastSentMs: Long, nowMs: Long): Int {
        if (lastSentMs <= 0L) return 0
        val elapsed = nowMs - lastSentMs
        if (elapsed < 0L || elapsed >= COOLDOWN_MS) return 0
        return ((COOLDOWN_MS - elapsed + 999L) / 1_000L).toInt()
    }

    fun buildPayloadJson(
        draft: FeedbackDraft,
        appVersion: String,
        versionCode: Int,
        platform: String,
        deviceModel: String,
        androidSdk: Int,
        clientToken: String = "",
    ): String {
        return JSONObject()
            .put("category", draft.category.wire)
            .put("categoryLabel", draft.category.label)
            .put("content", draft.content.trim().take(MAX_CONTENT_CHARS))
            .put("contact", draft.contact.trim().take(MAX_CONTACT_CHARS))
            .put("appVersion", appVersion)
            .put("versionCode", versionCode)
            .put("platform", platform)
            .put("deviceModel", deviceModel)
            .put("androidSdk", androidSdk)
            .put("clientToken", clientToken)
            .toString()
    }

    fun parseMineResponse(json: String): List<FeedbackRecord> = runCatching {
        val root = JSONObject(json)
        val arr = root.optJSONArray("items") ?: return emptyList()
        buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").trim()
                val content = obj.optString("content", "").trim()
                if (id.isEmpty() || content.isEmpty()) continue
                add(
                    FeedbackRecord(
                        id = id,
                        createdAt = obj.optString("createdAt", obj.optString("created_at", "")).trim(),
                        category = obj.optString("category", "other").trim(),
                        categoryLabel = obj.optString("categoryLabel", obj.optString("category_label", "其他意见")).trim(),
                        content = content,
                        replyText = obj.optString("replyText", obj.optString("reply_text", "")).trim(),
                        repliedAt = obj.optString("repliedAt", obj.optString("replied_at", "")).trim(),
                        status = obj.optString("status", "open").trim(),
                    ),
                )
            }
        }
    }.getOrDefault(emptyList())

    fun latestReplyTimestamp(records: List<FeedbackRecord>): String =
        records.filter { it.hasReply && it.repliedAt.isNotBlank() }
            .maxOfOrNull { it.repliedAt }
            .orEmpty()

    fun countUnreadReplies(records: List<FeedbackRecord>, lastSeenReplyAt: String): Int =
        records.count { rec ->
            rec.hasReply && (lastSeenReplyAt.isBlank() || rec.repliedAt > lastSeenReplyAt)
        }
}
