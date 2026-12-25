package btm.m.auraplayer.ui

import org.junit.Assert.*
import org.junit.Test

class SourceReorder66Test {
    @Test fun aHeldPointerKeepsScrollingInBothDirections() {
        fun step(y:Float,ms:Float=16f)=SourceDragPolicy.step(y,60f,740f,-500f,1500f,1f,ms)
        assertTrue(step(72f)<0);assertTrue(step(720f)>0)
        assertTrue(step(730f)>step(685f));assertEquals(0f,step(410f),0f)
        assertEquals(step(709f,16f),step(709f,8f)*2,.01f)
        assertTrue((1..30).sumOf { step(734f).toDouble() }>160.0)
    }
    @Test fun neverRunIntoAnotherWorkshopSectionOrScrollPastBounds() {
        assertEquals(0f,SourceDragPolicy.step(50f,60f,720f,90f,1300f,2f,32f),0f)
        assertEquals(0f,SourceDragPolicy.step(709f,60f,720f,20f,710f,2f,32f),0f)
        assertEquals(3f,SourceDragPolicy.step(720f,60f,720f,20f,723f,2f,32f),0f)
        assertEquals(0f,SourceDragPolicy.step(300f,580f,520f,-100f,700f,2f,20f),0f)
    }
    @Test fun measuredRowsAndRealScrollBothContributeToTheDrop() {
        val centers=listOf(40f,160f,285f,377f)
        fun target(y:Float,scroll:Float)=SourceDragPolicy.target(1,y,centers.indices){centers[it]-scroll}
        assertEquals(1,target(252f,0f));assertEquals(2,target(252f,37f))
        assertEquals(3,target(252f,152f));assertEquals(0,target(24f,0f))
        assertEquals(1,SourceDragPolicy.target(1,900f,0..3){ if(it==2) null else centers[it] })
    }
    @Test fun crossingPageBoundariesOnlyExtendsWhenApproachingTheEnds() {
        assertEquals(0..19,SourceDragPolicy.extend(10..19,10,-1,26))
        assertEquals(10..25,SourceDragPolicy.extend(10..19,19,1,26))
        assertEquals(10..19,SourceDragPolicy.extend(10..19,15,1,26))
        assertEquals(0..9,SourceDragPolicy.extend(0..9,9,1,10))
        assertEquals(0..9,SourceDragPolicy.extend(0..9,0,-1,20))
    }
}
