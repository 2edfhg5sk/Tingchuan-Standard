package btm.m.auraplayer.ui.player

import btm.m.auraplayer.playback.*
import org.junit.Assert.*
import org.junit.Test

class Display270Test {
    @Test fun englishPagesEndAtWords() {
        val text = "Leave the lights on for the last train"
        val ends = captionPages(text) { 12 }
        assertEquals(text.length, ends.last())
        for (n in ends.dropLast(1)) assertTrue(text[n-1].isWhitespace())
    }
    @Test fun tinyPagesAlwaysAdvanceByCharacter() {
        val text = "🎼春🌅ABC"
        val ends = captionPages(text) { 0 }
        assertEquals(listOf(2,3,5,6,7,8),ends)
    }
    @Test fun lightAccentsStayChromatic() {
        val a=floorInk(0xff9de6ff.toInt(),false)
        val b=floorInk(0xffd49bff.toInt(),false)
        assertTrue((a and 255) - ((a ushr 16) and 255)>80)
        assertTrue(((b ushr 16) and 255) - ((b ushr 8) and 255)>50)
        assertTrue((a and 255)<150)
    }
    @Test fun effectsAreIndependentOnTheWire() {
        val config=NowPlayingConfig(lyricTheme=LyricTheme.STREAMING_SHADOWS,coverflowTitleTheme=LyricTheme.NEON_CITY)
        val wire=CastLook(config,false,1f,true,false).json()
        assertEquals("PRISM_SLASH",wire.getString("pv"))
        assertEquals("CYBER_GLITCH",wire.getString("namePv"))
        assertNotEquals(wire.getString("accent"),wire.getString("nameAccent"))
        assertNotEquals(wire.getString("nameSecond"),wire.getString("nameAccent"))
    }
    @Test fun oldSettingsKeepCaptionsAndThemes() {
        assertFalse(NowPlayingCodec.decode("{}").coverflowCaptions)
        val initial=NowPlayingConfig(coverTheme=CoverTheme.COVERFLOW,lyricTheme=LyricTheme.STREAMING_SHADOWS,
            coverflowTitleTheme=LyricTheme.NEON_CITY)
        val closed=NowPlayingCodec.decode(NowPlayingCodec.encode(initial.copy(coverflowCaptions=false)))
        assertFalse(closed.coverflowCaptions)
        assertEquals(initial.lyricTheme,closed.lyricTheme)
        assertEquals(initial.coverflowTitleTheme,closed.coverflowTitleTheme)
        assertFalse(NowPlayingCodec.decode(NowPlayingCodec.encode(closed.copy(coverflowCaptions=true))).coverflowCaptions)
    }
    @Test fun disabledCaptionsReachTheViewerWithoutChangingLyrics() {
        for (on in listOf(false,true)) {
            val value=NowPlayingConfig(coverflowCaptions=on,lyricTheme=LyricTheme.STREAMING_SHADOWS)
            val wire=CastLook(value,false,1f,true,true).json()
            assertEquals(on,wire.getBoolean("captions"))
            assertEquals("STREAMING_SHADOWS",wire.getString("lyricTheme"))
        }
    }
    @Test fun scaleCaptionByActualImageBounds() {
        val c=CaptionBox(200f,300f,250f,55f,21f)
        assertEquals(listOf(200f,300f,250f,55f,21f),c.header().split(',').map { it.toFloat() })
    }
}
