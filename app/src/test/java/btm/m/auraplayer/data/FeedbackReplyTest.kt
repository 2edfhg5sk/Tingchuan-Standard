package btm.m.auraplayer.data

import btm.m.auraplayer.update.FeedbackClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FeedbackReplyTest {
    @Test fun discussionKeepsAuthorAndRoleForFollowups() {
        val raw = JSONObject(
            """{"feedback":{"id":12,"content":"原问题","status":"read"},"replies":[
                {"id":41,"content":"请补充日志","author":"开发者","role":"dev","createdAt":"2026-01-01"},
                {"id":42,"content":"日志已上传","author":"用户","role":"user","createdAt":"2026-01-02"}
            ]}"""
        )
        val d = FeedbackClient.parse(12, raw)
        assertEquals(listOf("dev", "user"), d.replies.map { it.role })
        assertEquals("开发者", d.replies[0].author)
        assertEquals("用户", d.replies[1].author)
        assertEquals(listOf(41L, 42L), d.replies.map { it.id })
        assertEquals(listOf("请补充日志", "日志已上传"), d.replies.map { it.answer })
    }

    @Test fun replyPopupParsesOnlyCompleteItems() {
        val raw = """{"ok":true,"items":[
            {"id":31,"feedbackId":12,"content":"已修复这个问题","author":"开发者","createdAt":"2026-12-20T10:00:00Z"},
            {"id":0,"feedbackId":12,"content":"bad"},
            {"id":32,"feedbackId":0,"content":"bad"},
            {"id":33,"feedbackId":12,"content":" "}
        ]}"""
        val items = FeedbackClient.parseRepliesPopup(raw)
        assertEquals(1, items.size)
        assertEquals(31L, items[0].id)
        assertEquals(12L, items[0].feedbackId)
        assertEquals("已修复这个问题", items[0].content)
        assertEquals("开发者", items[0].author)
    }

    @Test fun feedbackBodyCarriesSharedDeviceIdWhenProvided() {
        val withDevice = FeedbackClient.body("bug", "问题重现步骤描述", null, "tc-abc123")
        assertEquals("tc-abc123", withDevice.getString("deviceId"))
        assertFalse(FeedbackClient.body("bug", "问题重现步骤描述", null).has("deviceId"))
    }
}
