// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.ui.graphics.toArgb
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.lyrics.LyricPreferences
import btm.m.auraplayer.lyrics.LyricSize
import btm.m.auraplayer.ui.player.floorInk
import btm.m.auraplayer.ui.player.lyricThemeSpec
import btm.m.auraplayer.ui.player.resolveActiveCoverTheme
import org.json.JSONArray
import org.json.JSONObject

internal data class CastNeighbor(val title: String, val cover: Bitmap? = null)

internal data class CastLook(
    val config: NowPlayingConfig, val appDark: Boolean, val scale: Float,
    val translation: Boolean, val pronunciation: Boolean,
) {
    val dark = config.resolveDarkTheme(appDark)
    val spec = lyricThemeSpec(config.lyricTheme)
    val titleSpec = lyricThemeSpec(config.resolvedTitleTheme)
    val ink = floorInk(spec.inkColor.toArgb(), dark)
    val accent = floorInk(spec.accentArgb, dark)
    val secondary = floorInk(spec.secondaryInkColor.toArgb(), dark)
    val mainSize = (scale * lyricScaleMultiplier(config.mainLyricScalePercent)).coerceIn(.6f, 1.65f)
    val subSize = (scale * lyricScaleMultiplier(config.bgLyricScalePercent)).coerceIn(.55f, 1.55f)
    val movieTheme = resolveActiveCoverTheme(config.coverTheme, true, config.landscapeAutoCoverflow)
    val palette = when (config.listeningScene) {
        1 -> if (dark) intArrayOf(0x092437,0x075761,0x071128) else intArrayOf(0xb4e3ed,0xd1f5e6,0xbacfed)
        2 -> if (dark) intArrayOf(0x471932,0x853d30,0x1f1124) else intArrayOf(0xf5c2c7,0xffe2b6,0xebcbd9)
        3 -> if (dark) intArrayOf(0x1a173b,0x41336a,0x0b1128) else intArrayOf(0xccccf6,0xf7e1fc,0xc1d4f1)
        else -> if (dark) intArrayOf(0x242836,0x182025,0x10141c) else intArrayOf(0xf5f7ff,0xeeeef6,0xdce8ef)
    }.map { it or (255 shl 24) }.toIntArray()

    fun json(): JSONObject {
        fun css(color: Int) = "#" + (color and 0xffffff).toString(16).padStart(6, '0')
        val w = config.weatherSettings
        return JSONObject().apply {
            put("theme", if (config.theme == PlayerTheme.MATERIAL) config.materialBackground.name else config.theme.name)
            put("player",config.theme.name)
            put("mix",config.materialColorMix)
            put("coverTheme", config.coverTheme.name)
            put("auto", config.landscapeAutoCoverflow)
            put("art",config.usesArtworkBackground)
            put("glass",config.fullscreenGlass)
            put("blur",config.blurRadius.toInt())
            put("effect",config.coverAnimation.name)
            put("glow",config.glowProgress.name)
            put("scene",config.listeningScene)
            put("motion",config.sceneMotion)
            put("weather",if(w.enabled)w.style.name else "OFF")
            put("density",w.density)
            put("speed",w.speed)
            put("wind",w.wind)
            put("scale",w.size)
            put("opacity",w.opacity)
            put("dark",dark)
            put("palette",JSONArray().apply { palette.forEach { put(css(it)) } })
            put("lyricTheme",config.lyricTheme.name)
            put("titleTheme",config.resolvedTitleTheme.name)
            put("captions",config.coverflowCaptions)
            put("pv",spec.pvEffect.name)
            put("namePv",titleSpec.pvEffect.name)
            put("second",css(floorInk(spec.secondaryAccentArgb,dark)))
            put("nameAccent",css(floorInk(titleSpec.accentArgb,dark)))
            put("nameSecond",css(floorInk(titleSpec.secondaryAccentArgb,dark)))
            put("nightInk",css(floorInk(spec.inkColor.toArgb(),true)))
            put("nightAccent",css(floorInk(spec.accentArgb,true)))
            put("nightSecond",css(floorInk(spec.secondaryAccentArgb,true)))
            put("lyricsOpen",PlayerFrames.lyricPage)
            put("foreground",PlayerFrames.foreground)
            put("nameInk",css(floorInk(titleSpec.secondaryInkColor.toArgb(),dark)))
            put("nameWeight",titleSpec.subWeight)
            put("nameFont",titleSpec.fontFamilyName)
            put("nameItalic",titleSpec.italicSub)
            put("nameSpacing",titleSpec.letterSpacing.toDouble())
            put("hero",spec.heroScale.toDouble())
            put("ink",css(ink))
            put("accent",css(accent))
            put("secondary",css(secondary))
            put("font",spec.fontFamilyName)
            put("weight",spec.mainWeight)
            put("subWeight",spec.subWeight)
            put("italic",spec.italicMain)
            put("spacing",spec.letterSpacing.toDouble())
            put("main",mainSize.toDouble())
            put("sub",subSize.toDouble())
            put("translation",translation)
            put("pronunciation",pronunciation)
            put("volume",config.showVolume)
            put("swipe",config.swipeTracks)
            put("flow",config.flowingLyrics)
            put("immersive",config.immersiveLyrics)
            put("seconds",config.immersiveSeconds)
            put("coverFull",config.immersiveCover)
        }
    }
}

internal fun castLook(context: Context, previous: CastLook? = null): CastLook {
    val app = context.applicationContext as? AuraApplication
    val config = app?.nowPlaying?.state?.value ?: NowPlayingConfig()
    val dark = when (app?.settings?.value?.theme) {
        "dark" -> true
        "light" -> false
        else -> context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }
    val prefs = LyricPreferences(context)
    val playback = PlaybackPreferences(context)
    val scale = if (prefs.usesCustomScale) LyricSize.REGULAR.scale * prefs.customScale else prefs.size.scale
    val translation=playback.translation
    val pronunciation=playback.pronunciation
    if (previous!=null && previous.config==config && previous.appDark==dark && previous.scale==scale &&
        previous.translation==translation && previous.pronunciation==pronunciation) return previous
    return CastLook(config, dark, scale, translation, pronunciation)
}
