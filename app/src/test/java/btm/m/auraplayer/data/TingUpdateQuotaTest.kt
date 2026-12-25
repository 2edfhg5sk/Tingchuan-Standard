package btm.m.auraplayer.data

import btm.m.auraplayer.update.TingAnnouncements
import btm.m.auraplayer.update.TingUpdate
import org.junit.Assert.*
import org.junit.Test
import java.util.Calendar

class TingUpdateQuotaTest {
    @Test fun automaticCheckIsCappedPerDayAndSpaced() {
        val sixHours = 6 * 60 * 60 * 1000L
        val cal = Calendar.getInstance()
        cal.set(2026, Calendar.DECEMBER, 20, 10, 0, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val now = cal.timeInMillis
        val today = TingUpdate.dayKey(now)
        assertTrue(TingUpdate.autoDue("", 0, 0L, now))
        assertFalse(TingUpdate.autoDue(today, 1, now, now + 1000L))
        assertFalse(TingUpdate.autoDue(today, 1, now, now + sixHours - 1))
        assertTrue(TingUpdate.autoDue(today, 1, now, now + sixHours))
        assertFalse(TingUpdate.autoDue(today, 2, now, now + 12 * 60 * 60 * 1000L))
        assertTrue(TingUpdate.autoDue("old-day", 2, 0L, now + sixHours))
    }

    @Test fun announcementParserKeepsSafeContentAndHttpsLinks() {
        val parsed = TingAnnouncements.parse(
            """{"ok":true,"items":[{"id":7,"title":"重要公告","content":"内容说明","kind":"warning","linkUrl":"https://example.com/note","publishedAt":"2026-12-20T10:00:00Z"},{"id":8,"title":"危险链接","content":"x","linkUrl":"javascript:alert(1)"},{"id":0,"title":"bad","content":"x"}]}"""
        )
        assertEquals(2, parsed.size)
        assertEquals(7L, parsed[0].id)
        assertEquals("https://example.com/note", parsed[0].linkUrl)
        assertEquals("warning", parsed[0].kind)
        assertEquals("", parsed[1].linkUrl)
    }
}
