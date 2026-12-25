// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import btm.m.auraplayer.data.*
import btm.m.auraplayer.playback.*

/** Lock screen reuses the active player's renderer without requesting location, video, or adjacent tracks. */
internal data class LockEffects(
    val reduced:Boolean,
    val moving:Boolean,
    val scene:Boolean,
    val lyrics:Boolean,
    val glow:GlowProgressStyle,
    val water:Boolean,
    val player:NowPlayingConfig,
) {
    companion object {
        fun resolve(c:ScreenPlayerConfig,p:NowPlayingConfig,lowPower:Boolean,playing:Boolean,
                    lyricsPage:Boolean=c.layout==LockLayout.LYRICS):LockEffects {
            val reduced=lowPower || c.layout==LockLayout.QUIET || c.privateMode
            val follow=c.tone==LockTone.FOLLOW && c.revealArt && !reduced
            val moving=!reduced && c.motion && playing
            val lyricLayer=follow && lyricsPage && c.revealWords && c.lyricBackdrop && p.lyricTheme!=LyricTheme.BLUR
            val showScene=follow && !lyricLayer && c.showScenes
            val weather=follow && !reduced && c.motion && c.showWeather
            val glow=if(!reduced && c.motion && c.progressStyle==LockProgress.FOLLOW) p.glowProgress else GlowProgressStyle.OFF
            return LockEffects(reduced,moving,showScene,lyricLayer,glow,
                !reduced && c.progressStyle!=LockProgress.LINE && glow==GlowProgressStyle.OFF,
                p.copy(
                    weather=if(weather) p.weather else PlayerWeather.NONE,
                    weatherSettings=p.weatherSettings.copy(enabled=weather && p.weatherSettings.enabled,
                        mode=if(p.weatherSettings.mode==WeatherMode.LIVE) WeatherMode.CLOCK else p.weatherSettings.mode),
                    lyricTheme=if(lyricLayer || c.mirrorPlayer && follow && c.lyricBackdrop && c.revealWords)p.lyricTheme else LyricTheme.BLUR,
                    glowProgress=glow,swipeTracks=false,keepLyricsAwake=false,immersiveLyrics=false,
                    showAudioInfo=c.audioInfo && p.showAudioInfo,coverflowCaptions=c.revealWords && p.coverflowCaptions,
                    coverflowParallax=false,tiledParallax=false,
                    spatialLyrics=false, spatialCover=false, albumAnimatedCover=false, appleMusicAnimatedCover=false,
                    listeningScene=if(showScene)p.listeningScene else 0,sceneMotion=if(showScene)p.sceneMotion else 0,
                ))
        }
    }
}
