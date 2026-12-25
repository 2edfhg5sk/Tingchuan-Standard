// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import btm.m.auraplayer.data.*
import org.junit.Assert.*
import org.junit.Test

class CapsuleExit69Test {
    @Test fun lateFirstFrameRetainsArtworkAndPanelGesturesStillStartAtRest() {
        assertTrue(CapsuleMotion.handoffAlpha(0f,16)<.15f)
        assertTrue(CapsuleMotion.handoffAlpha(0f,340)>.8f)
        for(delay in listOf(0L,32L,100L,300L,700L)) {
            val opacity=(0..100).map { CapsuleMotion.handoffAlpha(it*.01f,delay) }
            assertTrue(opacity.zipWithNext().all { (a,b) -> a<=b && b<=1f })
            assertEquals(1f,opacity[12],.0001f)
            assertEquals(0f,CapsuleTime().advance(1500L+delay,720),0f)
        }
    }
    @Test fun existingPreferencesMigrateOnceAndDurationIsIndependent() {
        assertFalse(SurfaceCodec.pill(null).collapseOnExit)
        val upgraded=SurfaceCodec.pill("""{"collapseOnExit":true,"transition":365}""")
        assertTrue(upgraded.foldCover && upgraded.foldPage)
        assertEquals(320,upgraded.foldDuration)
        assertEquals(365,upgraded.transition)
        val explicit=SurfaceCodec.pill("""{"collapseOnExit":true,"foldCover":false}""")
        assertFalse(explicit.collapseOnExit)
        assertEquals(180,upgraded.copy(foldDuration=1).safe().foldDuration)
        assertEquals(1200,upgraded.copy(foldDuration=5000).safe().foldDuration)
    }
    @Test fun independentFlagsRoundTripWithPresetAndSurviveStyleChange() {
        for(cover in listOf(false,true)) for(page in listOf(false,true)) {
            val c=CapsuleConfig(enabled=true,hideInApp=false,motion=PillMotion.NONE,foldDuration=950)
                .withExit(cover,page).styled(PillStyle.GLASS)
            assertEquals(c,SurfaceCodec.pill(SurfaceCodec.encode(c)))
            assertEquals(cover,c.foldCover);assertEquals(page,c.foldPage)
            assertEquals(cover || page,CapsuleMotion.exitAllowed(c,true,true,false,true,false,true))
            assertEquals(950,c.foldDuration)
        }
    }
    @Test fun protectedRoutesUseTheSameMotionWithoutReadingPixels() {
        for(route in listOf(null,"appearance_settings","about","music_search","collection:abc","lyric_capsule","settings"))
            assertTrue(CapsuleMotion.allowPageImage(route))
        for(route in listOf("login","catalog_login:kg","qq_switch_user","llm_translation","other_login","switch_user"))
            assertFalse(CapsuleMotion.allowPageImage(route))
    }
    @Test fun trajectoryStartsMovingAndSlowsAtTheCapsule() {
        assertTrue(CapsuleMotion.squeeze(.12f)>CapsuleMotion.lift(.12f))
        assertTrue(CapsuleMotion.reveal(.56f)>.08f)
        val curves=listOf<(Float)->Float>(CapsuleMotion::travelX,CapsuleMotion::travelY,CapsuleMotion::squeeze,CapsuleMotion::reveal)
        for(f in curves) {
            val path=(0..1000).map { f(it*.001f) }
            assertEquals(0f,path.first(),.0001f);assertEquals(1f,path.last(),.0001f)
            assertTrue(path.zipWithNext().all { (a,b)->b>=a-.00001f && b<=1.00001f })
        }
        for(ms in listOf(180,240,320,400,720,1200))for(rate in listOf(30,60,90,120,144)) {
            val time=CapsuleExitClock().apply { start(1000L,ms) }
            var at=0L
            for(n in 0..(rate*2)) {
                at=1000L*n/rate
                if(time.advance(1000L+at)>=1f)break
            }
            assertTrue(at in ms.toLong()..(ms+1000L/rate+2))
        }
    }
}
