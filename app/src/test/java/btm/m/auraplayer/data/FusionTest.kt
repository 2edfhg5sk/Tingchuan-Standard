package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class FusionTest {
    private val track = Song(1, "青花瓷", "周杰伦", "我很忙", duration=239000, uri="content://local/1")
    @Test fun durationTolerance() {
        assertTrue(Recording.same(track,track.copy(duration=241500)))
        assertFalse(Recording.same(track,track.copy(duration=241501)))
        assertFalse(Recording.same(track,track.copy(duration=0)))
    }
    @Test fun protectVersions() {
        for (suffix in listOf(" (Live)","·翻唱"," Remix","伴奏","现场")) {
            assertFalse(Recording.same(track,track.copy(title=track.title+suffix)))
            assertFalse(Recording.same(track,track.copy(album=track.album+suffix)))
        }
        assertFalse(Recording.same(track,track.copy(artist="其他人")))
    }
    @Test fun captionIgnoresShareTracking() {
        assertEquals("青花瓷 周杰伦",Recording.caption("分享周杰伦的单曲《青花瓷》 https://qishui.com/track/12345678912?ref=foo"))
        assertEquals("12345678912",Recording.sodaId("https://qishui.com/track/12345678912?ref=foo"))
        assertNull(Recording.sodaId("https://qishui.com.example.org/track/12345678912"))
        assertEquals("12345678912",Recording.sodaId("qs:12345678912"))
        assertNull(Recording.sodaId("qs:123"))
    }
    @Test fun normalizeCjkAndLatin() {
        assertEquals("abc123",Recording.canonical("ＡＢ C １２３"))
        assertTrue(Recording.same(track,track.copy(title="青 花 瓷")))
    }
}
