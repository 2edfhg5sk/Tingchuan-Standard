// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.lyrics

import btm.m.auraplayer.playback.LyricTheme
import org.junit.Assert.*
import org.junit.Test

class VerseCompositionTest {
    @Test fun materialCellsDoNotSplitShapedRunsAndNeverCloseCompletely() {
        assertTrue(independentCjk("河流 走过窗前，月在水中央"))
        for(t in listOf("", "Water", "船🚢", "川\n川", "غروب", "á", "آب", "海".repeat(113)))assertFalse(independentCjk(t))
        for(i in 0..16)for(k in 0..180) {
            val cursor=k*.1f
            assertTrue(flapHeight(cursor,i) in .559f..1.001f)
            assertTrue(cellPulse(cursor,i) in 0f..1f)
            assertEquals(cellPulse(cursor,i),cellPulse(cursor+1,i+1),.00001f)
        }
    }

    @Test fun sandLivesOnlyOnActualInkAndHasABoundedCost() {
        assertArrayEquals(floatArrayOf(3f,1f,1f,3f), sampledInk(intArrayOf(0,-1,Int.MIN_VALUE,0),2,.5f),.001f)
        assertTrue(sampledInk(IntArray(32),8,1f).isEmpty())
        assertEquals(2120,sampledInk(IntArray(90_000){-1},300,.2f).size)
    }
    @Test fun verticalReadingUsesContinuousPassagesAndRespectsVisibleTranslationsAndDuets() {
        fun line(i:Int, text:String="晚风", translation:String?=null, duet:Boolean=false, length:Int=3000) =
            LyricLine(text,translation,i*3000,i*3000+length,duet,null,null,null)
        val lines=listOf(line(0,"Intro"),line(1),line(2,"English"),line(3),line(4,translation="Breeze"),
            line(5),line(6),line(7,duet=true))
        assertEquals(listOf(3,4,5,6),columnPassages(lines,0,10).withIndex().filter{it.value}.map{it.index})
        assertFalse(columnPassages(lines,1,10).any{it})
        assertFalse(columnPassages(lines,0,1).any{it})
        assertFalse(columnPassages(listOf(line(0,length=3450),line(1)),0,8).any{it})
        assertTrue(columnPassages(listOf(line(0),line(1)),0,8).all{it})
    }

    @Test fun stopsStayOnOneRouteAndWrapAtTheSameDpWidth() {
        val score=VerseComposition.STOPS
        for(i in 0..60)assertEquals(0f,score.lane(i,.68f,1f,.92f),0f)
        for(kind in VerseComposition.entries)for(density in 1..5){
            assertEquals(kind.textWidth(235,1f).toFloat(),kind.textWidth(235*density,1f,density.toFloat())/density.toFloat(),.83f)
        }
    }
    @Test fun sixScoresKeepDifferentReadingStructuresAndAnOriginalFallback() {
        val designs=LyricTheme.entries.filter{it.followsPlayback}.map(VerseComposition::of)
        assertEquals(6,designs.size);assertEquals(6,designs.distinct().size)
        assertTrue(designs.all{it.ornate})
        for (t in LyricTheme.entries.take(12)) assertEquals(VerseComposition.ORIGINAL,VerseComposition.of(t))
        assertTrue(VerseComposition.CORONA.center)
        assertEquals("00:03",verseTimestamp(3000)); assertEquals("02:09",verseTimestamp(129123))
    }
    @Test fun textAndGuttersRespectTheAvailableWidthAtAllSizes() {
        for (kind in VerseComposition.entries) for (w in listOf(1,121,269,580,720,1333)) {
            for (scale in listOf(.1f,.8f,1f,1.68f,2f,3.6f)) {
                val width=kind.textWidth(w,scale)
                assertTrue(width in 1..w)
                assertTrue(width+kind.gutter(w.toFloat(),3f)<=w+.51f)
            }
            for(k in -8..8) {
                assertTrue(kind.lane(k+8,k*.19f,41.3f,.38f) in 0f..1f)
                assertTrue(kind.alpha(k*.15f,.04f) in 0f..1f)
                assertEquals(1f,kind.alpha(k*.15f,1f),.001f)
            }
        }
    }
    @Test fun aSimultaneousVerseMayGrowUpOrDownAndStillFit() {
        for (kind in VerseComposition.entries.filter{it.ornate}) {
            for(h in listOf(200f,440f,964f)) for (k in 1..7) {
                val span=h*k/10f;val through=span*.73f
                val anchor=kind.anchor(h,span,through)
                assertTrue(anchor-through>=h*.107f)
                assertTrue(anchor-through+span<=h*.894f)
            }
        }
    }
    @Test fun verticalChinesePreservesNonHanWritingAndWrapCursorHasContinuousBrightness() {
        assertTrue(columnText("灯火阑珊，月沉西楼"))
        for (s in listOf("A river", "船🚢", "海\n风", "風の音", "川".repeat(33), "e\u0301", "", "水 A"))assertFalse(columnText(s))
        assertTrue(verticalCapacity(600f,40f) in 9..12)
        assertTrue(verticalCapacity(340f,140f)<5)
        assertEquals(1f,wrapEnvelope(0f,0,6,10),0f)
        assertEquals(0f,wrapEnvelope(6f,0,6,10),0f)
        assertEquals(0f,wrapEnvelope(6f,6,10,10),0f)
        assertEquals(1f,wrapEnvelope(10f,6,10,10),0f)
    }
}
