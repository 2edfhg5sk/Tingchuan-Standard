// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import btm.m.auraplayer.lyrics.LyricLine
import btm.m.auraplayer.lyrics.traceCursor
import btm.m.auraplayer.playback.*
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class PlayerPresetTest {
    @Test fun rainFallsThenExpandsOnlyOnTheWaterAndLoopsContinuously() {
        var airborne = 0
        var impacts = 0
        for (id in 0 until 268) {
            val drop = RiverDrop(id)
            drop.sample(0f)
            val startX = drop.x
            val startHead = drop.head
            val startRing = drop.ring
            if (startRing == 0f) airborne++ else impacts++
            for (frame in 1..480) {
                drop.sample(frame/480f)
                assertTrue(drop.y in .666f..1f)
                assertTrue(drop.head in -.046f..(drop.y+.00001f))
                assertTrue(drop.ring in 0f..1f)
                if (drop.ring > 0) assertEquals(drop.y,drop.head,.00001f)
            }
            assertEquals(startX,drop.x,.0001f)
            assertEquals(startHead,drop.head,.0001f)
            assertEquals(startRing,drop.ring,.0001f)
        }
        assertTrue(airborne > 150 && impacts > 35)
    }
    @Test fun waterfrontMeshDoesNotMoveBuildingsOrTearInLandscape() {
        for ((w,h) in listOf(1080f to 2400f, 2400f to 1080f, 920f to 920f)) {
            val r=sceneryCrop(w,h,941,1672,Scenery.SKYLINE.horizon,Scenery.SKYLINE.anchor)
            val mesh = RiverMesh()
            fun draw(t: Float) = mesh.place(r.x,r.y,r.width,r.height,h,min(w,h),t)
            draw(0f)
            val start = mesh.vertices.copyOf()
            draw(1.32f)
            var moved = 0
            for (i in start.indices step 2) {
                if (start[i+1] <= h*.666f) {
                    assertEquals(start[i],mesh.vertices[i],0f)
                    assertEquals(start[i+1],mesh.vertices[i+1],0f)
                } else if (abs(start[i]-mesh.vertices[i])>.2f) moved++
                if (i/2 % (mesh.cols+1) != 0) assertTrue(mesh.vertices[i]>mesh.vertices[i-2])
                if (i>=2*(mesh.cols+1)) assertTrue(mesh.vertices[i+1]>mesh.vertices[i+1-2*(mesh.cols+1)])
            }
            assertTrue(moved>48)
            draw(6.2831855f)
            assertArrayEquals(start,mesh.vertices,.002f)
        }
    }

    @Test fun captionRoundsTheCoverWithoutEverCrossingItsCorner() {
        var last=0f
        for(i in -10..112) {
            val p=i/100f
            val side=captionBeside(p)
            val rise=captionRise(p)
            assertTrue(side in last..1f)
            assertTrue(rise in 0f..1f)
            assertTrue(rise==0f || side==1f)
            last=side
        }
        assertEquals(0f,captionBeside(0f),0f)
        assertEquals(1f,captionRise(1f),0f)
    }
    @Test fun reelsConserveWoundTapeAndRespondToReverseSeek() {
        var taken=0f
        for(i in 0..1000){
            val a=tapeRadius(i/1000f,true); val b=tapeRadius(i/1000f,false)
            assertEquals(147f*147f+74f*74f,a*a+b*b,.01f)
            assertTrue(a>=taken);assertEquals(b,tapeRadius(1f-i/1000f,true),.0001f);taken=a
        }
        assertEquals(74f,tapeRadius(Float.NaN,true),0f)
        assertEquals(147f,tapeRadius(1.2f,true),0f)
    }
    @Test fun sceneArtworkNeverStretchesAndTheRiverHorizonIsInvariant() {
        for (width in listOf(180,360,720,1080,2048,2960)) for (height in listOf(240,720,1710,2400)) {
            for (scene in Scenery.entries) {
                val r=sceneryCrop(width.toFloat(),height.toFloat(),941,1672,scene.horizon,scene.anchor)
                assertTrue(r.width>=width && r.height>=height)
                assertEquals(941f/1672f,r.width/r.height,.0001f)
                assertEquals(height*scene.horizon,r.y+r.height*scene.horizon,.001f)
                assertEquals(width*scene.anchor,r.x+r.width*scene.anchor,.001f)
            }
        }
        for (theme in LyricTheme.entries) {
            val src=agslShaderSourceForLyricTheme(theme,true).orEmpty()
            assertEquals(Scenery.lyrics(theme)!=null,src.contains("uScenery.eval"))
        }
    }
    @Test fun spectrumSettlesWithoutDriftAndHasNoIdleSource() {
        assertTrue(spectrumIsFresh(1_000L,1_000L))
        assertFalse(spectrumIsFresh(1_000L,1_001L))
        assertFalse(spectrumIsFresh(280_000_000L,0L))
        for (time in listOf(0f,-1f,Float.NaN)) assertEquals(0f,spectrumSmoothing(time,true),0f)
        for (x in listOf(0f,-1f,Float.NaN)) assertEquals(0f,spectrumHeight(x),0f)
        assertTrue(spectrumSmoothing(.016f,true)>spectrumSmoothing(.016f,false))
        for (rising in listOf(false,true)) {
            val residual = 1f - spectrumSmoothing(1f/120, rising)
            assertEquals(1f-spectrumSmoothing(1f/30,rising),residual.pow(4),.00001f)
        }
        assertEquals(listOf(GlowProgressStyle.ONE,GlowProgressStyle.SPECTRUM),GlowProgressStyle.entries.filter{it.usesSpectrum})
    }

    @Test fun lowPowerKeepsTheSelectionAndOnlyChangesRuntimeEffects() {
        val original = NowPlayingConfig(spatialLyrics=true,spatialCover=true,coverflowParallax=true,tiledParallax=true,
            appleMusicAnimatedCover=true,weatherSettings=WeatherSettings(enabled=true,mode=WeatherMode.LIVE),
            coverTheme=CoverTheme.CASSETTE,lyricTheme=LyricTheme.INK_RIVER,glowProgress=GlowProgressStyle.SPECTRUM)
        val light = original.forPowerMode(true)
        assertFalse(light.spatialCover || light.spatialLyrics || light.coverflowParallax || light.tiledParallax || light.appleMusicAnimatedCover || light.weatherSettings.enabled)
        assertEquals(original.coverTheme,light.coverTheme); assertEquals(original.lyricTheme,light.lyricTheme)
        assertEquals(original.glowProgress,light.glowProgress); assertSame(original,original.forPowerMode(false))
        assertTrue(original.spatialCover && original.weatherSettings.enabled)
    }
    @Test fun trackUsesUnmodifiedSeekCoordinatesEvenAtTheEnds() {
        for (width in listOf(0f,5f,41f,307.75f,1200f)) {
            assertEquals(0f,progressDistance(width, Float.NaN),0f)
            assertEquals(0f,progressDistance(width,-.5f),0f)
            assertEquals(width,progressDistance(width,1.7f),0f)
            for(i in 0..1000)assertEquals(width*i/1000f,progressDistance(width,i*.001f),.0003f)
        }
    }

    @Test fun shortAndLongNotesFollowTheActualSungCharactersAndHoldDuringRests() {
        val sample=LyricLine("时钟响了",null,500,6000,true,
            intArrayOf(500,900,4000),intArrayOf(780,2400,5000),intArrayOf(1,3,4))
        for((ms,cursor) in listOf(0 to 0f,640 to .5f,800 to 1f,1650 to 2f,3900 to 3f,
            4500 to 3.5f,5000 to 4f,5800 to 4f,12000 to 4f,600 to 100f/280f)) {
            assertEquals(cursor,traceCursor(sample,ms),.0001f)
        }
    }

    @Test fun lineTimedLyricsAdvanceAcrossTheWholeVerseAndDoNotUseTranslationLength() {
        val text="这是一句比普通歌词长上许多的句子，窗外的风一直没有停。"
        for(reverse in listOf(false,true)) {
            val line=LyricLine(text,"When the wind blows",1000,3000,reverse,null,null,null)
            assertEquals(0f,traceCursor(line,999),0f)
            assertEquals(text.length*.5f,traceCursor(line,2000),0f)
            assertEquals(text.length.toFloat(),traceCursor(line,3001),0f)
            assertEquals(0f,traceCursor(LyricLine("",null,0,0,reverse,null,null,null),0),0f)
        }
    }

    @Test fun framedArtworkNeverTakesOverTheStageOrClipsWhenGoingBackToMini() {
        val framed = CoverTheme.entries.filter { it.framed }
        assertEquals(5,framed.size)
        assertEquals(setOf(CoverTheme.COVERFLOW,CoverTheme.TILED),CoverTheme.entries.filter{it.usesStage}.toSet())
        for(theme in framed) {
            assertFalse(theme.usesStage)
            assertEquals(theme,resolveActiveCoverTheme(theme,true,true))
            assertEquals(ArtPose(1f,0f,0f,0f),artPose(theme,0f).let { ArtPose(it.scale, it.x+0f, it.y+0f, it.angle+0f) })
            for(i in 0..100) {
                val pose=artPose(theme,i*.01f)
                val rad=Math.toRadians(pose.angle.toDouble())
                val half=(abs(cos(rad))+abs(sin(rad)))*pose.scale*.5
                assertTrue("$theme at $i",half+max(abs(pose.x),abs(pose.y)) <= .501)
            }
        }
    }

    @Test fun allThemesHaveShareTemplateAndKeepOriginalOrdinalOrder() {
        assertEquals(listOf("SQUARE","COVERFLOW","TILED"),CoverTheme.entries.take(3).map{it.name})
        assertEquals(listOf("OFF","HYPER","ONE"),GlowProgressStyle.entries.take(3).map{it.name})
        assertEquals(listOf("NONE","SNOW","RAIN"),PlayerWeather.entries.take(3).map{it.name})
        assertEquals(11,LyricTheme.TOKYO_CITYSCAPE.ordinal)
        for(theme in LyricTheme.entries)assertEquals(theme,lyricThemeForShareTemplate(shareTemplateForLyricTheme(theme)))
    }
}
