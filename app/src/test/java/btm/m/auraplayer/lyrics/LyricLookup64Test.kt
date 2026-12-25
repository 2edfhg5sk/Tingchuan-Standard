package btm.m.auraplayer.lyrics

import btm.m.auraplayer.data.*
import org.junit.Assert.*
import org.junit.Test

class LyricLookup64Test {
    private val song = Song(42,"Light","May","Days",duration=180000L,uri="aura://qqmusic/Mid123?source=/nested/id",provider=PROVIDER_QQ,cloud=true)
    private fun line(text: String, at: Int = 0) = LyricLine(text,null,at,at + 1000,false,null,null,null)
    private fun match(title: String, artist: String, desired: String = "Light", length: Long = 180000L): Boolean {
        val wanted = LyricMatch.Wanted(NcmLyrics.Query(desired,"May","Days",180000L))
        return LyricMatch.best(listOf(LyricMatch.Candidate("42",title,artist,"Days",length,null)),wanted).passes()
    }
    @Test fun platformIdsIgnoreOnlyTheQueryAndFragment() {
        assertEquals("42",qqLyricId(song))
        assertNull(qqLyricId(song.copy(id="Mid123".hashCode().toLong() and 0x7fffffffL)))
        assertEquals("19",bodianLyricId(song.copy(provider=BD,uri="aura://catalog/bodian/19?quality=lossless#x")))
        assertNull(bodianLyricId(song.copy(provider=BD,uri="aura://catalog/kuwo/19?quality=high")))
        assertNull(qqLyricId(song.copy(uri="aura://qqmusic/a/b")))
    }
    @Test fun exactNamesFullWidthAliasesAndVersionMarkers() {
        assertTrue(match("Ｌｉｇｈｔ（完整版）","May；Other"))
        assertTrue(match("Light feat. Other","May feat. Other"))
        assertTrue(match("Light","另一个名字（May）"))
        assertTrue(match("Light (Live)","May","Light（现场版）"))
        assertFalse(match("Daylight","May"))
        assertFalse(match("Light","Maybe"))
        assertFalse(match("Light (Live)","Other","Light (Live)"))
        assertFalse(match("Light (Live)","May"))
        assertFalse(match("Light (伴奏)","May"))
        assertFalse(match("Light (Cover)","May"))
        assertFalse(match("Light (Live)","May","Light (Live)",187000L))
    }
    @Test fun rejectEmptyPlaceholderOrOutOfBoundsKeepInstrumentals() {
        for (word in listOf("本歌曲暂未收录歌词", "暂未收录该歌曲的歌词。", "暂无同步歌词", "No lyrics found", "  "))
            assertFalse(word, RecordingLyrics.usable(listOf(line(word)),180000))
        assertTrue(RecordingLyrics.usable(listOf(line("纯音乐，请欣赏")),180000))
        assertFalse(RecordingLyrics.usable(listOf(line("test",184000)),180000))
        assertTrue(RecordingLyrics.usable(listOf(line("test",1000)),0))
    }
    @Test fun additionalCreditRequiresTheSamePrimaryPerformerAndRelease() {
        val candidate = song.copy(provider=KW, artist="May / Studio", uri="aura://catalog/kuwo/19")
        assertNotNull(RecordingLyrics.score(song,candidate))
        assertNull(RecordingLyrics.score(song,candidate.copy(album="Other")))
        assertNull(RecordingLyrics.score(song,candidate.copy(title="Light (Live)")))
    }
}
