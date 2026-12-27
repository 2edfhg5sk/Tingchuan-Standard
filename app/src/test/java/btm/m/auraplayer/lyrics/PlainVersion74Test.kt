package btm.m.auraplayer.lyrics

import org.junit.Assert.*
import org.junit.Test

class PlainVersion74Test {
    @Test fun plainPreviewHasNoFakeTiming() {
        val rows = (1..44).map { "测试文本第" + it + "行" }
        val version = RecordingLyrics.parseVersion(195256L, "[ti:试验]\n" + rows.joinToString("\r\n"))
        assertEquals(rows, version.plainLines)
        assertTrue(version.readable)
        assertTrue(version.primaryLines.isEmpty())
    }

    @Test fun noErrorBodiesOrBrokenTimelineAsPlainText() {
        for (s in listOf("暂无歌词\n歌词获取失败", "<html>\n错误信息\n</html>", "[12:20.00]超时\n[12:23.00]末行",
            "[ar:歌手]\n[ti:标题]", "{\n错误信息\n}", "请求失败\n请稍后再试", "\n")) {
            assertFalse(s, RecordingLyrics.parseVersion(195256L, s).readable)
        }
    }

    @Test fun lineFallbackWinsOverOutOfBoundsOrUntimedPrimary() {
        for (bad in listOf("[10:00.00]越界\n[10:01.00]异常", "示例甲\n示例乙")) {
            val version = RecordingLyrics.parseVersion(195256L, bad, fallback = "[00:01.00]甲\n[00:05.00]乙")
            assertEquals(2, version.primaryLines.size)
            assertTrue(version.plainLines.isEmpty())
        }
    }

    @Test fun textFallbackRemainsReadableWhenTimingIsUnavailable() {
        val version = RecordingLyrics.parseVersion(10000L, "", fallback = "段落甲\n\n段落乙")
        assertEquals(listOf("段落甲", "段落乙"), version.plainLines)
    }
}
