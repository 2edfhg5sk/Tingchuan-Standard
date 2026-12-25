package btm.m.auraplayer.ui

import btm.m.auraplayer.data.*
import btm.m.auraplayer.playback.*
import btm.m.auraplayer.ui.player.LockEffects
import org.junit.Assert.*
import org.junit.Test

class LockWake67Test {
    @Test fun staleProgressIsHeldOnlyDuringTheSameSeek() {
        val hold=SurfaceSeekHold("a",82_000,1_000)
        assertEquals(82_000L,hold.position("a",12_330,100_000,1_208))
        assertNull(hold.position("a",82_001,100_000,1_210))
        assertNull(hold.position("b",12_330,100_000,1_208))
        assertNull(hold.position("a",12_330,15_000,1_208))
        assertNull(hold.position("a",12_330,100_000,1_550))
    }
    @Test fun eachWakeMustBeConfirmedIndependently() {
        val cycle=LockCycle()
        assertTrue(cycle.sleep(LockEntry.AUTO,false,true,true,false,false,false))
        val first=cycle.id
        assertTrue(cycle.wake())
        assertTrue(cycle.finish(first))
        assertFalse(cycle.sleep(LockEntry.AUTO,false,false,true,false,true,false))
        assertTrue(cycle.wake())
        assertFalse(cycle.finish(first))
        assertFalse(cycle.tryStart(cycle.id,LockEntry.AUTO,true,true,true,false,true))
        assertTrue(cycle.finish(cycle.id))
    }
    @Test fun oneStartWhileKeyguardArrivesLate() {
        val cycle=LockCycle()
        assertFalse(cycle.sleep(LockEntry.AUTO,false,false,true,false,false,false))
        val token=cycle.id
        assertTrue(cycle.wake()); assertFalse(cycle.wake())
        fun start(locked:Boolean,showing:Boolean=false)=cycle.tryStart(token,LockEntry.AUTO,locked,true,true,false,showing)
        assertFalse(start(false));assertFalse(start(true,true));assertTrue(start(true));assertFalse(start(true))
        assertTrue(cycle.receive(token,LockEntry.AUTO,false))
        assertTrue(cycle.finish(token));assertFalse(cycle.finish(token));assertFalse(start(true))
        assertFalse(cycle.receive(token,LockEntry.AUTO,false))
    }
    @Test fun foregroundPlayerPreparesButNoStaleIntents() {
        val cycle=LockCycle()
        assertTrue(cycle.sleep(LockEntry.PLAYER,true,true,true,false,false,false))
        val old=cycle.id
        assertTrue(cycle.receive(old,LockEntry.PLAYER,true));assertFalse(cycle.receive(old,LockEntry.AUTO,true))
        assertTrue(cycle.wake());assertFalse(cycle.tryStart(old,LockEntry.PLAYER,true,true,true,false,true))
        cycle.reset();assertFalse(cycle.receive(old,LockEntry.PLAYER,true));assertFalse(cycle.finish(old))
        assertFalse(cycle.sleep(LockEntry.PLAYER,false,true,true,false,false,false));assertFalse(cycle.wake())
        assertTrue(cycle.sleep(LockEntry.AUTO,false,true,true,false,false,false));assertFalse(cycle.finish(old))
    }
    @Test fun noAutomaticLaunchFromPreviewCallPauseOrManual() {
        val cycle=LockCycle()
        for(mode in LockEntry.entries) for(call in listOf(true,false)) for(preview in listOf(true,false)) for(play in listOf(true,false)) {
            val intent=(mode==LockEntry.AUTO || mode==LockEntry.PLAYER) && !call && !preview && play
            assertEquals(intent,cycle.sleep(mode,true,true,play,call,false,preview))
            assertEquals(intent,cycle.wake())
        }
    }
    @Test fun privateAndReducedModesDropEffectsAndPreventWeatherFetch() {
        val p=NowPlayingConfig(listeningScene=1,sceneMotion=6,lyricTheme=LyricTheme.INK_RIVER,
            glowProgress=GlowProgressStyle.COMET,weatherSettings=WeatherSettings(enabled=true,mode=WeatherMode.LIVE))
        val c=ScreenPlayerConfig(motion=true)
        val art=LockEffects.resolve(c,p,false,true)
        assertTrue(art.scene && art.moving && !art.lyrics);assertEquals(GlowProgressStyle.COMET,art.glow)
        assertEquals(WeatherMode.CLOCK,art.player.weatherSettings.mode)
        val lyric=LockEffects.resolve(c.copy(layout=LockLayout.LYRICS),p,false,true)
        assertTrue(lyric.lyrics && !lyric.scene)
        assertFalse(LockEffects.resolve(c,p,false,false).moving)
        for(light in listOf(LockEffects.resolve(c.copy(layout=LockLayout.QUIET),p,false,true),
            LockEffects.resolve(c.copy(privateMode=true),p,false,true),LockEffects.resolve(c,p,true,true))) {
            assertFalse(light.scene || light.moving || light.lyrics || light.water || light.player.weatherSettings.enabled)
            assertEquals(GlowProgressStyle.OFF,light.glow)
        }
    }
    @Test fun permissionsRemainManualAndScoped() {
        for(brand in FloatingLyricsBrand.entries) {
            val g=LockGuide.forPhone(brand)
            assertTrue(g.permission.isNotBlank() && g.battery.isNotBlank() && g.card.isNotBlank())
        }
        val state=LockAccess(false,true,true,true,true,false)
        assertTrue(state.canNotify)
        assertFalse(state.copy(notifications=false).canNotify)
        assertFalse(state.copy(channel=false).canNotify)
        assertFalse(state.copy(lockAllowed=false).canNotify)
        assertTrue(state.recommendation(true,LockResult.UNCONFIRMED)!!.contains("悬浮窗"))
        val active=state.copy(overlay=true,restricted=false)
        assertNull(active.recommendation(true,LockResult.NONE))
        assertNotNull(active.copy(channel=false).recommendation(true,LockResult.UNCONFIRMED))
        assertNull(active.copy(notifications=false).recommendation(false,LockResult.NONE))
    }
    @Test fun configSurvivesUpgradeAndCustomGesture() {
        val legacy=SurfaceCodec.pill("""{"doubleTap":"PLAY","height":45,"enabled":true}""")
        assertEquals(PillAction.PLAYER,legacy.doubleTap);assertEquals(45,legacy.height)
        assertFalse(legacy.collapseOnExit)
        assertEquals(PillAction.LIKE,SurfaceCodec.pill("""{"doubleTap":"LIKE"}""").doubleTap)
        val saved=legacy.copy(doubleTap=PillAction.PLAY,foldPage=true).styled(PillStyle.DOUBLE)
        assertEquals(saved,SurfaceCodec.pill(SurfaceCodec.encode(saved)));assertTrue(saved.collapseOnExit)
        val disabled=SurfaceCodec.screen("""{"ripple":false}""")
        assertEquals(LockProgress.LINE,disabled.progressStyle)
        val cfg=ScreenPlayerConfig(showScenes=false,showWeather=false,notice=false,motion=true,lyricBackdrop=false,rotateRecord=false)
        assertEquals(cfg,SurfaceCodec.screen(SurfaceCodec.encode(cfg)))
    }
}
