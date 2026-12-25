package btm.m.auraplayer.playback
import org.junit.Assert.*
import org.junit.Test
class CastIdleTest {
    @Test fun monitorCannotReapPeerBeforeIoResumes(){
        val lease=CastActivityWindow(1000)
        assertFalse(lease.expired(145000,3000,true))
        assertFalse(lease.expired(174999,3000,true))
        assertTrue(lease.expired(175000,3000,true))
        assertTrue(CastActivityWindow(0).expired(120000,0,false,270000))
    }
    @Test fun bufferedTrackHasBoundedLease(){
        val lease=CastActivityWindow(121000)
        assertFalse(lease.expired(122000,1000,true,250000))
        // Model the normal monitor cadence independently of the suspension test.
        for(t in 125000L..370999L step 3000L) assertFalse(lease.expired(t,1000,true,250000))
        assertTrue(lease.expired(371000,1000,true,250000))
        assertTrue(CastActivityWindow(1999000).expired(2000000,1000,true,Long.MAX_VALUE))
    }
    @Test fun staleRequestsCannotUndoNewerState(){
        val order=CastOrder()
        assertTrue(order.accept(12))
        assertFalse(order.accept(10))
        assertFalse(order.accept(12))
        assertTrue(order.accept(15))
    }
    @Test fun longRunningSession(){
        val now=15L*3600000
        assertFalse(castIdle(now,now-119999))
        assertTrue(castIdle(now,now-120000))
        assertFalse(castIdle(now,now))
    }
}
