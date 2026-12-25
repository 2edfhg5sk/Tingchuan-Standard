package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class Release155Test {
    @Test fun commonFormatsOnlyByDefault() {
        for (name in listOf("a.mp3", "b.FLAC", "c.m4a", "d.aac", "e.ogg", "h.wav")) {
            assertTrue(name, AudioScanFormats.accepts(name, false))
            assertTrue(name, AudioScanFormats.accepts(name, true))
        }
        for (name in listOf("a.aiff", "b.caf", "c.dsf", "d.mka", "e.wma", "f.wv", "g.ape", "f.oga", "g.opus", "i.wave", "h.dff", "i.ac3", "j.mp4")) {
            assertFalse(name, AudioScanFormats.accepts(name, false))
            assertTrue(name, AudioScanFormats.accepts(name, true))
        }
        assertFalse(AudioScanFormats.accepts("no-extension", true))
        assertEquals(AudioScanFormats.common, AudioScanFormats.allowed(false))
        assertTrue(AudioScanFormats.allowed(true).containsAll(AudioScanFormats.common))
        assertTrue(AudioScanFormats.allowed(true).containsAll(AudioScanFormats.complex))
    }

    @Test fun extraPerformerCreditMatchesPlaybackOnly() {
        val qishui = Song(1, "回忆格式化", "M3mo / 浅眠社", "回忆格式化", duration = 133074,
            uri = "aura://catalog/qishui/1", cloud = true, provider = QS)
        val netease = qishui.copy(id = 2, provider = "netease", uri = "aura://catalog/netease/2", artist = "M3mo")
        assertNull(Recording.playbackScore(netease, qishui))
        assertNotNull(Recording.crossPlaybackScore(netease, qishui))
        assertEquals(listOf(netease), FusionSearch.playbackCandidates(qishui, listOf(netease), emptySet()))
        assertNotNull(Recording.crossPlaybackScore(qishui, netease))
        // Downloads and recording identity stay strict.
        assertNull(Recording.bodianScore(qishui, netease))
        assertFalse(Recording.same(qishui, netease))
        // Extra unrelated performer, version or distant duration must not match.
        for (wrong in listOf(
            netease.copy(artist = "M3mo / 嘉宾"),
            netease.copy(artist = "另一个歌手 / 浅眠社"),
            netease.copy(duration = 140000),
            netease.copy(title = "回忆格式化 (Remix)"),
            netease.copy(album = "现场"),
            netease.copy(title = "回忆格式化", album = "另一个专辑", duration = 136000),
        )) assertNull(Recording.crossPlaybackScore(qishui, wrong))
    }
}
