package btm.m.auraplayer.ui

import btm.m.auraplayer.data.*
import org.junit.Assert.*
import org.junit.Test

class CapsuleMotion67Test {
    @Test fun pressFeedbackDoesNotSnapAtSmallScaleDifferences() {
        val s=CapsuleSpring()
        s.snap(1f)
        s.target(.963f,0L,155,6)
        assertTrue(s.sample(28L) in .964f.. .999f)
        val interrupted=s.sample(45L)
        s.target(1f,45L,280,22)
        assertEquals(interrupted,s.sample(45L),.0001f)
        assertEquals(1f,s.sample(430L),.0001f)
    }
    @Test fun retargetKeepsPositionAndVelocity() {
        val spring=CapsuleSpring()
        spring.snap(100f);spring.target(300f,0,300,20)
        val value=spring.sample(120)
        val speed=spring.velocity
        assertTrue(value>100 && value<300);assertTrue(speed>0)
        spring.target(110f,120,300,20)
        assertEquals(value,spring.sample(120),.001f)
        assertEquals(speed,spring.velocity,.002f)
        assertEquals(110f,spring.sample(540),.001f);assertEquals(0f,spring.velocity,.001f)
    }
    @Test fun springsAreFrameRateIndependent() {
        for(bounce in 0..40) {
            val a=CapsuleSpring();val b=CapsuleSpring()
            for(s in listOf(a,b)){s.snap(225f);s.target(500f,0,280,bounce)}
            (0L..209L step 9).forEach {a.sample(it)}
            assertEquals(a.sample(210L),b.sample(210L),.0001f)
            assertTrue(a.value in 210f..529f)
            assertEquals(500f,a.sample(350L),.0001f)
        }
        val ratios=(0..100).map {CapsuleMotion.reveal(it/100f)}
        assertTrue(ratios.zipWithNext().all { it.first<=it.second })
        assertEquals(0f,ratios[34],.001f);assertEquals(1f,ratios[99],.001f)
    }
    @Test fun neverTransfersOnLockOrWhileDisabled() {
        val c=CapsuleConfig(enabled=true,foldCover=true)
        fun enter(config:CapsuleConfig=c,active:Boolean=true,screen:Boolean=true,locked:Boolean=false,playing:Boolean=true,eco:Boolean=false,animation:Boolean=true)=
            CapsuleMotion.exitAllowed(config,active,screen,locked,playing,eco,animation)
        assertTrue(enter());assertFalse(enter(c.copy(foldCover=false)));assertFalse(enter(c.copy(hideInApp=false)))
        assertFalse(enter(c.copy(enabled=false)));assertFalse(enter(c.copy(motion=PillMotion.NONE)))
        assertFalse(enter(locked=true));assertFalse(enter(playing=false));assertFalse(enter(screen=false))
        assertFalse(enter(animation=false));assertFalse(enter(eco=true));assertFalse(enter(active=false))
    }
}
