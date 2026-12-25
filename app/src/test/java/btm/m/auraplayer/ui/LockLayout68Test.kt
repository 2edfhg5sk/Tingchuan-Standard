// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import btm.m.auraplayer.data.*
import btm.m.auraplayer.playback.*
import btm.m.auraplayer.ui.player.LockEffects
import org.junit.Test
import org.junit.Assert.*

class LockLayout68Test {
    private val mirror=ScreenPlayerConfig().withLayout(LockLayout.FULL)
    private val visual=NowPlayingConfig(coverTheme=CoverTheme.SLEEVE,lyricTheme=LyricTheme.INK_RIVER,
        glowProgress=GlowProgressStyle.COMET,listeningScene=1,sceneMotion=5,keepLyricsAwake=true,
        immersiveLyrics=true,swipeTracks=true,spatialCover=true,spatialLyrics=true,coverflowCaptions=true)
    @Test fun separateLayoutSurvivesReloadAndAlwaysRespectsPrivacy() {
        assertTrue(mirror.mirrorPlayer && mirror.motion && mirror.canSwitchPage)
        assertEquals(mirror,SurfaceCodec.screen(SurfaceCodec.encode(mirror)))
        assertFalse(mirror.copy(privateMode=true).mirrorPlayer)
        assertFalse(mirror.copy(showTitle=false).mirrorPlayer)
        assertFalse(mirror.copy(showCover=false).mirrorPlayer)
        assertFalse(mirror.copy(showLyrics=false).canSwitchPage)
        assertFalse(mirror.copy(privateMode=true).canSwitchPage)
        assertFalse(mirror.withLayout(LockLayout.QUIET).canSwitchPage)
        assertFalse(mirror.withLayout(LockLayout.ART).mirrorPlayer)
        assertEquals(LockLayout.ART,SurfaceCodec.screen("{}").layout)
    }
    @Test fun presentationFollowsThemeAndNeverEnablesMainActivityGestures() {
        val effect=LockEffects.resolve(mirror,visual,false,true)
        val p=effect.player
        assertTrue(effect.scene && effect.moving && !effect.lyrics)
        assertEquals(visual.glowProgress,p.glowProgress)
        assertEquals(visual.coverTheme,p.coverTheme)
        assertEquals(visual.lyricTheme,p.lyricTheme)
        assertFalse(p.keepLyricsAwake || p.immersiveLyrics || p.swipeTracks || p.spatialCover || p.spatialLyrics)
        val page=LockEffects.resolve(mirror,visual,false,true,true)
        assertTrue(page.lyrics && !page.scene)
        assertFalse(LockEffects.resolve(mirror,visual,false,false).moving)
    }
    @Test fun hiddenLyricsAndEconomyOverridePlayerPreferences() {
        val hidden=LockEffects.resolve(mirror.copy(showLyrics=false),visual,false,true,true)
        assertFalse(hidden.lyrics || hidden.player.coverflowCaptions)
        assertEquals(LyricTheme.BLUR,hidden.player.lyricTheme)
        val eco=LockEffects.resolve(mirror,visual,true,true,true)
        assertFalse(eco.lyrics || eco.scene || eco.moving)
        assertEquals(GlowProgressStyle.OFF,eco.player.glowProgress)
    }
}
