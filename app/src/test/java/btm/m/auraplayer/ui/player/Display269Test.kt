package btm.m.auraplayer.ui.player

import androidx.compose.ui.unit.dp
import btm.m.auraplayer.lyrics.LyricLine
import btm.m.auraplayer.playback.*
import btm.m.auraplayer.ui.*
import org.junit.Assert.*
import org.junit.Test

class Display269Test {
    private val plain = LyricLine("一二三四", null, 100, 2100, false, null, null, null)
    private val timed = LyricLine("今夜", null, 100, 1800, false, intArrayOf(100,1000), intArrayOf(500,1800), intArrayOf(1,2))
    @Test fun holdsAcrossVocalPause() {
        for ((ms,n) in listOf(0L to 0f,300L to .5f,950L to 1f,1400L to 1.5f,1800L to 2f))
            assertEquals(n,floorChars(timed,null,ms),.001f)
    }
    @Test fun lineFallbackHonorsNextStart() {
        assertEquals(2f,floorChars(plain,null,1100),.001f)
        val next=LyricLine("春",null,1100,1100,false,null,null,null)
        assertEquals(2f,floorChars(plain,next,600),.001f)
        assertEquals(5600L,floorEnd(next,null))
    }
    @Test fun gapsAndSeekAreReversible() {
        assertEquals(-1,floorIndex(emptyList(),900))
        assertEquals(-1,floorIndex(listOf(timed),1801))
        assertEquals(0,floorIndex(listOf(timed),1750))
        assertEquals(-1,floorIndex(listOf(timed),99))
        assertEquals(1,floorIndex(listOf(timed,plain),100))
    }
    @Test fun compactSheetsStayInsideSafeArea() {
        for (height in listOf(280,320,390,580,780,1024)) for (nav in listOf(0,24,48)) {
            val room=compactPanelHeight(height.dp,24.dp,nav.dp,true)
            assertTrue(room+24.dp+nav.dp+88.dp<=height.dp)
        }
    }
    @Test fun shortWindowsRetainControlBudget() {
        for(h in listOf(280,320,380,412,600,768)) {
            val m=computeCoverflowMetrics(900.dp,h.dp,0.dp,24.dp,0.dp,20.dp,true)
            assertTrue(m.cardSize+m.reflectionHeight+m.carouselTopPadding+8.dp+
                (if(m.dockCompact)120.dp else 154.dp)<=h.dp-43.dp)
        }
    }
    @Test fun narrowSplitDoesNotForceTwoLists() {
        assertEquals(1,AuraLayoutInfo(480f,330f).listColumns)
        assertEquals(2,AuraLayoutInfo(630f,320f).listColumns)
        assertEquals(3,AuraLayoutInfo(1080f,750f).listColumns)
    }
    @Test fun screenUsesCurrentThemeAndExplicitTiledChoice() {
        for(t in LyricTheme.entries) for (dark in listOf(true,false)) {
            val v=NowPlayingConfig(lyricTheme=t,coverTheme=CoverTheme.TILED,landscapeAutoCoverflow=true)
            val look=CastLook(v,dark,1f,true,true)
            assertEquals(CoverTheme.TILED,look.movieTheme)
            assertEquals(floorInk(lyricThemeSpec(t).accentArgb,dark),look.accent)
            assertNotEquals(look.accent,CastLook(v,!dark,1f,true,true).accent)
        }
    }
    @Test fun autoFlowAndPerThemeDarkOverride() {
        val v=NowPlayingConfig(landscapeAutoCoverflow=true, mainLyricScalePercent=200f,
            bgLyricScalePercent=-100f).withColorTheme(PlayerColorTheme.LIGHT)
        val look=CastLook(v,true,1f,true,false)
        assertFalse(look.dark)
        assertEquals(CoverTheme.COVERFLOW,look.movieTheme)
        assertEquals(1.65f,look.mainSize,.001f)
        assertEquals(.55f,look.subSize,.001f)
    }
    @Test fun reportedScreenIgnoresIconDimensions() {
        assertNull(Dlna.declaredDisplay("<icon><width>128</width><height>128</height></icon>"))
        assertNull(Dlna.declaredDisplay("<ScreenResolution>9999x99</ScreenResolution>"))
        assertEquals(ScreenSize(1920,1080),Dlna.declaredDisplay("<x:X_ScreenResolution>1920x1080</x:X_ScreenResolution>"))
    }
    @Test fun videoAspectAndAlignment() {
        for ((w,h) in listOf(1920 to 1080,1024 to 768,1080 to 1920,2560 to 1080)) {
            val size=videoSize(w,h)
            assertEquals(0,size.width%16)
            assertEquals(0,size.height%16)
            assertEquals(w.toFloat()/h,size.width.toFloat()/size.height,.045f)
        }
        assertEquals(ScreenSize(960,544),videoSize(0,0))
    }
    @Test fun titlesFollowExistingSettingsAndUnknownModes() {
        for (s in listOf("{}", """{"coverflowTitleTheme":"unknown"}""")) {
            val value = NowPlayingCodec.decode(s)
            assertNull(value.coverflowTitleTheme)
            for (choice in LyricTheme.entries) {
                assertEquals(choice, value.copy(lyricTheme = choice).resolvedTitleTheme)
            }
        }
    }
    @Test fun titleChoiceRoundTripsIndependentlyOfLyrics() {
        for (theme in LyricTheme.entries) {
            val choice = NowPlayingConfig(lyricTheme = LyricTheme.AFTERGLOW_SHORE, coverflowTitleTheme = theme)
            val value = NowPlayingCodec.decode(NowPlayingCodec.encode(choice))
            val look = CastLook(value, true, 1f, true, true)
            assertEquals(lyricThemeSpec(theme), look.titleSpec)
            assertEquals(lyricThemeSpec(LyricTheme.AFTERGLOW_SHORE), look.spec)
            assertEquals(look.titleSpec.subWeight, look.json().getInt("nameWeight"))
            val reset = NowPlayingCodec.decode(NowPlayingCodec.encode(value.copy(coverflowTitleTheme = null)))
            assertEquals(reset.lyricTheme, reset.resolvedTitleTheme)
        }
    }
    @Test fun viewerBudgetAndInsets() {
        for ((w,h) in listOf(1920 to 1080,3840 to 2160,390 to 844,800 to 600,600 to 900)) {
            val s=screenSize(w,h)
            assertTrue(s.width*s.height <= 923000)
            assertTrue(s.inset>0)
            assertEquals(w.toFloat()/h,s.width.toFloat()/s.height,.01f)
            assertEquals(w>h,isLandscapePlayerLayout((s.width/s.density).dp,(s.height/s.density).dp))
        }
    }
}
