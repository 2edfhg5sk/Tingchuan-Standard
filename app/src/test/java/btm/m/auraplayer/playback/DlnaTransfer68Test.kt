// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import org.junit.Assert.*
import org.junit.Test

class DlnaTransfer68Test {
    @Test fun audioWindowIsBoundedAndHandlesUnknownSize() {
        assertEquals(3*1024*1024,DlnaTransfer.bufferHint(-1,243000))
        assertEquals(3*1024*1024,DlnaTransfer.bufferHint(30000,-1))
        assertEquals(512*1024,DlnaTransfer.bufferHint(2000,300000))
        assertEquals(3200000,DlnaTransfer.bufferHint(28500000,285000))
        assertEquals(8*1024*1024,DlnaTransfer.bufferHint(Long.MAX_VALUE,1))
    }
    @Test fun pollOnlyReceiverIsCheckedPromptlyAtBoundary() {
        assertEquals(330L,DlnaTransfer.pollDelay(196000,197000,false,true))
        assertEquals(800L,DlnaTransfer.pollDelay(281000,285000,false,true))
        assertEquals(1500L,DlnaTransfer.pollDelay(196000,197000,true,true))
        assertEquals(1500L,DlnaTransfer.pollDelay(196000,197000,false,false))
        assertEquals(1500L,DlnaTransfer.pollDelay(-1,-1,false,true))
    }
    @Test fun oldConnectionCannotMarkNewRangeAsFailed() {
        val h = DlnaTransferHealth()
        val first=h.opened()
        assertTrue(h.interrupted(first, 10000))
        assertEquals(1200L,h.disconnectedFor(11200))
        val second=h.opened()
        assertFalse(h.interrupted(first,13000))
        assertEquals(-1L,h.disconnectedFor(13000))
        assertTrue(h.interrupted(second,14000))
        assertEquals(-1L,h.disconnectedFor(45001))
    }
    @Test fun rendererRangeResumeGetsPriorityOverPhoneRecoveryForAllFourGaps() {
        for((gap,reget) in listOf(19976L to 3746L,26069L to 3833L,14694L to 1151L,17977L to 1870L)) {
            val g=DlnaContinuation()
            g.gap(50000,gap)
            for(t in 0L..reget step 500L) assertFalse(g.recover(50000+t,"PLAYING",true,true,gap+t,23000,285000,17566+t,t))
            for(t in 1L..4L) assertFalse(g.recover(54000+t*1500,"PLAYING",true,true,0,23000+t*1000,285000,300,-1))
        }
    }
    @Test fun abandonedStreamCanRecoverOnceWithoutAnOsSchedulingGap() {
        val guard=DlnaContinuation()
        fun check(t:Long,state:String="PLAYING",ours:Boolean=true,allow:Boolean=true)=
            guard.recover(10000+t,state,ours,allow,t,51000,285000,t,t)
        repeat(5){assertFalse(check(5000,"PAUSED_PLAYBACK"));assertFalse(check(6100,"STOPPED"))
            assertFalse(check(6200,ours=false));assertFalse(check(6300,allow=false))}
        assertFalse(check(6500));assertTrue(check(8000));repeat(5){assertFalse(check(10500))}
    }
}
