package btm.m.auraplayer.ui

import btm.m.auraplayer.data.*
import btm.m.auraplayer.lyrics.LyricLine
import org.junit.Test
import org.junit.Assert.*

class Surfaces65Test {
    @Test fun optInAndIndependentPrivacy() {
        val p=SurfaceCodec.pill(null)
        val s=SurfaceCodec.screen("malformed")
        assertFalse(p.enabled);assertFalse(p.locked);assertFalse(s.enabled)
        assertEquals(PillStyle.RIVER,p.style);assertTrue(p.ripple)
        assertEquals(PillStyle.CLASSIC,SurfaceCodec.pill("""{"style":"CLASSIC"}""").style)
        assertFalse(s.allowQuality);assertFalse(s.favorite)
        val mode=s.copy(entry=LockEntry.PLAYER,layout=LockLayout.LYRICS,privateMode=true,changeTrack=false)
        assertEquals(mode,SurfaceCodec.screen(SurfaceCodec.encode(mode)))
        assertFalse(mode.revealArt || mode.revealWords || mode.revealTitle)
        assertEquals(LockEntry.OFF,SurfaceCodec.screen("""{"entry":"unknown"}""").entry)
    }
    @Test fun looksDoNotResetGestureOrPositionAndSurviveSave() {
        val initial=CapsuleConfig(enabled=true,top=21,portraitPos=370,landscapePos=802,locked=true,
            longPress=PillAction.PLAYER,coexist=true,hideLandscape=true)
        for(style in PillStyle.entries) {
            val c=initial.styled(style)
            assertTrue(c.enabled && c.locked && c.coexist && c.hideLandscape)
            assertEquals(initial.longPress,c.longPress);assertEquals(802,c.landscapePos)
            assertEquals(370,c.portraitPos);assertEquals(c,SurfaceCodec.pill(SurfaceCodec.encode(c)))
        }
        assertTrue(initial.styled(PillStyle.RIVER).ripple)
        val bad=SurfaceCodec.pill("""{"enabled":false,"locked":true,"top":99999,"minWidth":99,"maxWidth":1,"tap":"obsolete"}""")
        assertFalse(bad.locked);assertEquals(160,bad.top);assertEquals(52,bad.minWidth);assertEquals(PillAction.EXPAND,bad.tap)
    }
    @Test fun centerGrowthAndSafeArea() {
        val c=CapsuleConfig(minWidth=25,maxWidth=85)
        assertEquals(100,SurfacePolicy.width(400,490,33,c,false,false))
        assertEquals(230,SurfacePolicy.width(400,490,230,c,false,false))
        assertEquals(340,SurfacePolicy.width(400,490,4000,c,false,false))
        assertEquals(490,SurfacePolicy.width(1300,490,900,c,false,false))
        assertEquals(245,SurfacePolicy.width(245,490,310,c,true,false))
        assertEquals(77,SurfacePolicy.width(400,490,77,c,false,true))
        assertEquals(50,SurfacePolicy.top(42,600,8,-1))
        assertEquals(300,SurfacePolicy.top(30,540,8,SurfacePolicy.fraction(300,30,540)))
        assertEquals(34,SurfacePolicy.top(34,-1,99,230))
    }
    @Test fun lockWakeRequiresUserChoiceAndAnActivePlayer() {
        fun allow(entry:LockEntry=LockEntry.AUTO,visible:Boolean=false,guard:Boolean=true,playing:Boolean=true,
            interactive:Boolean=true,calling:Boolean=false,open:Boolean=false)=
            SurfacePolicy.canAuto(entry,visible,guard,playing,interactive,calling,open)
        assertFalse(allow(LockEntry.OFF,true));assertFalse(allow(LockEntry.MANUAL,true))
        assertFalse(allow(LockEntry.PLAYER));assertTrue(allow(LockEntry.PLAYER,true));assertTrue(allow())
        assertFalse(allow(guard=false));assertFalse(allow(playing=false));assertFalse(allow(interactive=false))
        assertFalse(allow(calling=true));assertFalse(allow(open=true))
    }
    @Test fun openedPageMustStillBeSafeToResumeAfterSleep() {
        assertTrue(SurfacePolicy.canResumePage(true,true,true,false))
        assertFalse(SurfacePolicy.canResumePage(false,true,true,false))
        assertFalse(SurfacePolicy.canResumePage(true,false,true,false))
        assertFalse(SurfacePolicy.canResumePage(true,true,false,false))
        assertFalse(SurfacePolicy.canResumePage(true,true,true,true))
    }
    @Test fun desktopNeverCoversKeyguardOrPausedSessionBeyondGrace() {
        val cfg=CapsuleConfig(enabled=true,hideLandscape=true,pauseSeconds=5)
        fun visible(inside:Boolean=false,wide:Boolean=false,locked:Boolean=false,screen:Boolean=true,paused:Long=0)=
            SurfacePolicy.showCapsule(cfg,inside,wide,locked,screen,paused==0L,paused,true)
        assertTrue(visible());assertFalse(visible(inside=true));assertFalse(visible(wide=true))
        assertFalse(visible(locked=true));assertFalse(visible(screen=false))
        assertTrue(visible(paused=4999));assertFalse(visible(paused=5000))
        assertFalse(SurfacePolicy.pausedOut(0,99999))
    }
    @Test fun accurateLineBoundariesFallbackAndStaleSeekProtection() {
        fun line(start:Int)=LyricLine("a",null,"read",start,start+500,false,null,null,null)
        val lines=listOf(line(500),line(1200),line(2200))
        assertEquals(-1,SurfacePolicy.index(lines,40));assertEquals(0,SurfacePolicy.index(lines,500))
        assertEquals(1,SurfacePolicy.index(lines,2199));assertEquals(2,SurfacePolicy.index(lines,2200))
        assertEquals("read",SurfacePolicy.second(CapsuleConfig(),lines.first(),"next","artist"))
        assertEquals("1:04:01",SurfacePolicy.time(3841000L))
        assertNull(SurfacePolicy.seek(200000,.7f,"b","a"));assertNull(SurfacePolicy.seek(0,.8f,"b","b"))
        assertEquals(13000L,SurfacePolicy.seek(26000,.5f,"a","a"))
    }
}
