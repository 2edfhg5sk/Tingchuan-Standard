// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import btm.m.auraplayer.data.*
import org.junit.Assert.*
import org.junit.Test

class LockAndExit70Test {
    @Test fun prepareLateGuardOnceWhileAsleepAndNeverAfterWakeOrSettingsChange() {
        val cycle=LockCycle()
        val entry=LockEntry.AUTO
        fun sleep():Long {
            assertFalse(cycle.sleep(entry,false,false,true,false,false,false))
            return cycle.id
        }
        fun check(id:Long,locked:Boolean=true,screenOn:Boolean=false,overlay:Boolean=true,playing:Boolean=true,
                  call:Boolean=false,owner:Boolean=false,mode:LockEntry=entry)=
            cycle.prepareAfterLock(id,mode,locked,screenOn,overlay,playing,call,owner)
        val id=sleep()
        assertFalse(check(id,locked=false));assertFalse(check(id,screenOn=true));assertFalse(check(id,overlay=false))
        assertFalse(check(id,playing=false));assertFalse(check(id,call=true));assertFalse(check(id,owner=true))
        assertFalse(check(id,mode=LockEntry.MANUAL))
        assertTrue(check(id));assertFalse(check(id));assertTrue(cycle.receive(id,entry,true))
        val next=sleep()
        assertFalse(check(id));assertTrue(cycle.wake());assertFalse(check(next))
        val disabled=sleep();cycle.reset();assertFalse(check(disabled))
    }
    @Test fun restingFrameKeepsLayoutAndPrivacyWithoutStartingEffects() {
        for(layout in LockLayout.entries)for(private in listOf(true,false))for(cover in listOf(true,false)) {
            val awake=ScreenPlayerConfig(entry=LockEntry.AUTO,layout=layout,motion=true,
                privateMode=private,showCover=cover,showLyrics=true)
            val idle=awake.atRest()
            assertEquals(awake.layout,idle.layout)
            assertEquals(awake.revealArt,idle.revealArt)
            assertEquals(awake.mirrorPlayer,idle.mirrorPlayer)
            assertEquals(awake.revealTitle,idle.revealTitle)
            assertEquals(awake.revealWords,idle.revealWords)
            assertFalse(idle.motion || idle.rotateRecord || idle.sweep || idle.ripple || idle.seek)
            assertTrue(awake.motion && awake.seek)
        }
    }
    @Test fun oldMinimumAndDefaultMigrateOnceWithoutChangingOtherValuesOrSwitches() {
        for((old,now) in listOf(400 to 240,720 to 320,401 to 401,515 to 515,950 to 950,1200 to 1200)) {
            val c=SurfaceCodec.pill("""{"foldDuration":$old,"foldPage":true,"foldCover":false,"transition":205}""")
            assertEquals(now,c.foldDuration)
            assertTrue(c.foldPage && !c.foldCover)
            assertEquals(205,c.transition)
            assertEquals(c,SurfaceCodec.pill(SurfaceCodec.encode(c)))
            val custom=c.copy(foldDuration=old)
            assertEquals(custom,SurfaceCodec.pill(SurfaceCodec.encode(custom)))
        }
        assertEquals(320,SurfaceCodec.pill(null).foldDuration)
    }
    @Test fun firstBufferAndStallsConsumeTheSameBudget() {
        val clock=CapsuleExitClock()
        for(ms in listOf(180,240,320,400,1200)) for(late in listOf(0,9,33,82,120,202,365,1721)) {
            clock.start(52_000L,ms)
            assertEquals(0,clock.frames)
            assertEquals(-1L,clock.firstBufferMs)
            for(delay in listOf(late,late+21,late+120,late+243,late+ms)) {
                assertEquals((delay.toFloat()/ms).coerceAtMost(1f),clock.advance(52_000L+delay),.00001f)
                assertEquals(late.toLong(),clock.firstBufferMs)
            }
            assertEquals(5,clock.frames)
        }
    }
    @Test fun lyricAndCapsuleBeginOpeningAsTheArtworkArrives() {
        assertTrue(CapsuleMotion.reveal(.6f)>.16f)
        assertTrue(CapsuleMotion.caption(.7f)>.35f)
        assertEquals(1f,CapsuleMotion.travelY(.64f),.0001f)
        assertEquals(1f,CapsuleMotion.caption(.92f),.0001f)
        assertEquals(1f,CapsuleMotion.reveal(.96f),.0001f)
    }
    @Test fun onlyAutomaticPlaybackCanPrepareFromAnAlreadyLockedBackground() {
        val cycle=LockCycle()
        for(entry in LockEntry.entries) for(overlay in listOf(true,false)) for(playing in listOf(true,false))
            for(call in listOf(true,false)) for(preview in listOf(true,false)) for(owner in listOf(true,false)) {
                val canWake=entry==LockEntry.AUTO && playing && !call && !preview
                val canPrepare=canWake && overlay && !owner
                assertEquals(canPrepare,cycle.sleep(entry,false,false,playing,call,owner,preview,overlay))
                assertEquals(canPrepare,cycle.receive(cycle.id,entry,true))
                assertEquals(canWake,cycle.wake())
            }
    }
    @Test fun wakeCanStartImmediatelyOrOnceAfterTheGuardArrives() {
        for(guardReady in listOf(true,false)) {
            val cycle=LockCycle()
            assertFalse(cycle.sleep(LockEntry.AUTO,false,false,true,false,false,false))
            val id=cycle.id
            assertTrue(cycle.wake())
            fun start(locked:Boolean)=cycle.tryStart(id,LockEntry.AUTO,locked,true,true,false,false)
            assertEquals(guardReady,start(guardReady))
            assertEquals(!guardReady,start(true))
            assertFalse(start(true))
            assertTrue(cycle.finish(id))
            assertFalse(cycle.receive(id,LockEntry.AUTO,false))
        }
    }
}
