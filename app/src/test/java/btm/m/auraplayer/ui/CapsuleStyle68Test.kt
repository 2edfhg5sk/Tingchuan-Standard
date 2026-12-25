// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import btm.m.auraplayer.data.*
import org.junit.Assert.*
import org.junit.Test

class CapsuleStyle68Test {
    @Test fun transferWaitFitsInsideTheMotionBudget() {
        for(ms in listOf(180,240,320,720,1200)) {
            assertTrue(CapsuleMotion.waitForPage(8,8,ms))
            assertTrue(CapsuleMotion.waitForPage(8,25,ms))
            assertFalse(CapsuleMotion.waitForPage(8,32,ms))
            assertFalse(CapsuleMotion.waitForPage(54,54,ms))
            assertFalse(CapsuleMotion.waitForPage(118,118,ms))
        }
        assertFalse(CapsuleMotion.waitForPage(36,36,180))
    }
    @Test fun firstTapOnlySpeculatesOnAReversibleExpansion() {
        val cfg=CapsuleConfig()
        assertTrue(CapsuleMotion.earlyExpand(cfg,false))
        assertFalse(CapsuleMotion.earlyExpand(cfg,true))
        assertTrue(CapsuleMotion.earlyExpand(cfg.copy(coverTap=PillAction.NONE),true))
        assertFalse(CapsuleMotion.earlyExpand(cfg.copy(doubleTap=PillAction.PLAY),false))
        assertFalse(CapsuleMotion.earlyExpand(cfg.copy(tap=PillAction.LIKE),false))
    }
    @Test fun pageTravelKeepsItsShapeUntilTheFinalTurn() {
        var previousW=901f;var previousH=2001f
        for(i in 0..100) {
            val t=i*.01f
            val w=126f+774f*(1-CapsuleMotion.squeeze(t))
            val h=126f+1874f*(1-CapsuleMotion.lift(t))
            assertTrue(w<=previousW && h<=previousH)
            assertTrue(h/w<=3.10f)
            previousW=w;previousH=h
        }
        assertEquals(126f,previousW,.001f);assertEquals(126f,previousH,.001f)
    }
    @Test fun droppedFrameKeepsAnIntermediateStageAndRetargetsFromThere() {
        val morph=CapsuleMorph()
        morph.begin(true,450f,120f,60f,2.625f,1048,300,15)
        morph.update(1000,1048f,470f,84f)
        morph.update(1320,1048f,470f,84f)
        assertTrue(morph.running && morph.card==0f && morph.width in 255f..449f)
        repeat(11) { morph.update(1337+it*17L,1048f,470f,84f) }
        val previous=morph.width
        morph.begin(false,previous,morph.height,morph.radius,2.625f,1048,300,15)
        morph.update(1530,450f,120f,60f)
        assertEquals(previous,morph.width,.01f)
        repeat(40) { morph.update(1547+it*17L,450f,120f,60f) }
        assertFalse(morph.running);assertEquals(1f,morph.compact,.001f)
        assertEquals(450f,morph.width,.01f)
    }
    @Test fun consistentShapeAtDifferentRefreshRates() {
        for(fps in listOf(30,60,90,120,144)) {
            val m=CapsuleMorph()
            m.begin(true,420f,110f,55f,2.625f,1048,300,15)
            var narrow=420f
            repeat(fps) { n ->
                m.update(1000+1000L*n/fps,1048f,470f,84f)
                narrow=minOf(narrow,m.width)
                assertFalse(m.compact>.01f && m.card>.01f)
            }
            assertTrue(narrow in 248f..280f)
            assertEquals(1048f,m.width,.001f);assertEquals(1f,m.card,.001f)
            assertFalse(m.running)
        }
    }
    @Test fun allLightAndMotionChoicesAndCustomGesturesPersist() {
        for(a in PillAmbience.entries)for(l in PillLight.entries) {
            val cfg=CapsuleConfig(ambience=a,light=l,lightSpeed=137,lightStrength=71,doubleTap=PillAction.LIKE)
            assertEquals(cfg,SurfaceCodec.pill(SurfaceCodec.encode(cfg)))
            assertEquals(a!=PillAmbience.NONE || l!=PillLight.NONE,cfg.hasLighting)
            assertFalse(cfg.copy(lightStrength=0).hasLighting)
        }
        val old=SurfaceCodec.pill("""{"style":"RIVER","light":"CUSTOM","lightStrength":-12,"lightSpeed":999}""")
        assertFalse(old.hasLighting)
        assertEquals(200,old.lightSpeed)
        assertFalse(CapsuleConfig().styled(PillStyle.MINIMAL).hasLighting)
        assertTrue(SurfaceCodec.initialCapsule().hasLighting)
    }
    @Test fun roundedCornersAndOutsideDismissOnlyTheInteractivePanel() {
        fun hit(x:Float,y:Float)=CapsuleMotion.inside(x,y,300f,135f,25f)
        assertTrue(hit(150f,25f));assertTrue(hit(298f,85f));assertTrue(hit(25f,135f))
        assertFalse(hit(1f,1f));assertFalse(hit(299f,132f));assertFalse(hit(310f,55f))
        assertTrue(CapsuleMotion.outside(true,false))
        assertFalse(CapsuleMotion.outside(false,false))
        assertFalse(CapsuleMotion.outside(true,true))
    }
    @Test fun flightAndReversalAreContinuous() {
        val p=(0..100).map { CapsuleMotion.ease(it/100f) }
        assertTrue(p.all { it in 0f..1f });assertTrue(p.zipWithNext().all { it.first<=it.second })
        assertTrue(p[1]<.0001f && p[99]>.9999f)
        val start=CapsuleMotion.panelDuration(300,true)
        val end=CapsuleMotion.panelDuration(300,false)
        assertTrue(start>end)
        for(fps in listOf(60,90,120)) {
            val spring=CapsuleSpring()
            spring.snap(50f);spring.target(148f,0L,start,14)
            val t=1000L*9/fps
            val at=spring.sample(t)
            spring.target(50f,t,end,14)
            assertEquals(at,spring.sample(t),.001f)
            assertEquals(50f,spring.sample(1300),.001f)
        }
    }
}
