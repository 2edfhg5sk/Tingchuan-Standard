// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import btm.m.auraplayer.data.PillAction
import org.junit.Assert.*
import org.junit.Test

class Capsule69Test {
    @Test fun pinnedPillHasOnlyOneDirectActionAndExplicitControls() {
        assertEquals(listOf(PillAction.EXPAND),PillAction.entries.filter { CapsuleMotion.lockedAction(it,false) })
        val allowed=setOf(PillAction.EXPAND,PillAction.PLAYER,PillAction.PREVIOUS,PillAction.PLAY,PillAction.NEXT,PillAction.LIKE)
        for(a in PillAction.entries)assertEquals(a in allowed,CapsuleMotion.lockedAction(a,true))
        assertTrue(CapsuleMotion.outside(true,false))
        assertFalse(CapsuleMotion.outside(true,true))
    }
    @Test fun glassFallbackOnlyIncreasesCoverageAndDissolvesWithoutOvershoot() {
        for(p in 30..100) {
            val clear=CapsuleMotion.backingOpacity(p,0f,0f)
            assertEquals(p/100f,clear,.0001f)
            assertTrue(CapsuleMotion.backingOpacity(p,0f,1f)>=.90f)
            assertEquals(1f,CapsuleMotion.backingOpacity(p,1f,.67f),.0001f)
            val samples=(0..100).map {CapsuleMotion.backingOpacity(p,0f,1f-it*.01f)}
            assertTrue(samples.zipWithNext().all { (x,y) -> x>=y && y>=clear })
        }
    }
    @Test fun artworkSurvivesReversalsAndThereIsNoBlackPause() {
        for(rate in listOf(30,60,90,120,144)) {
            val m=CapsuleMorph()
            for(open in listOf(true,false,true)) {
                val w=if(open)1060f else 537f
                val h=if(open)482f else 112f
                m.begin(open,if(open)537f else 1060f,if(open)112f else 482f,56f,2.6f,1060,300,20)
                var minOpacity=1f
                var last=m.artwork
                for(i in 0..rate) {
                    m.update(1000+1000L*i/rate,w,h,56f)
                    assertTrue(m.artwork in 0f..1f)
                    if(open)assertTrue(m.artwork>=last) else assertTrue(m.artwork<=last)
                    last=m.artwork
                    minOpacity=minOf(minOpacity,maxOf(m.compact,m.card))
                    assertTrue(m.width>0 && m.height>0)
                    if(m.compact<.04f && m.card<.04f) assertTrue(m.black<.85f)
                }
                assertFalse(m.running)
                assertEquals(if(open)1f else 0f,m.artwork,.001f)
                assertTrue(minOpacity<.20f)
            }
        }
    }
    @Test fun rapidDismissalUsesDisplayedCoverAndGeometry() {
        val m=CapsuleMorph()
        m.begin(true,440f,104f,52f,2.6f,1024,300,16)
        repeat(16){m.update(1000+it*16L,1024f,475f,88f)}
        val art=m.artwork;val width=m.width;val height=m.height
        assertTrue(art>.05f && art<.95f)
        m.begin(false,width,height,m.radius,2.6f,1024,300,16)
        m.update(1260,440f,104f,52f)
        assertEquals(art,m.artwork,.001f);assertEquals(width,m.width,.001f);assertEquals(height,m.height,.001f)
    }
}
