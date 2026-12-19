package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class SourceDeadlineTest {
    @Test fun slowPairCannotStarveThirdOnAnyPlatform() {
        assertEquals(6,nativeSources.size)
        for ((i,id) in nativeSources.withIndex()) {
            val song=Song(i.toLong(),"A","B","C",duration=100000L,uri="aura://catalog/$id/1",cloud=true,provider=id,vip=true)
            assertEquals(id,MixRank.source(song))
            for (budget in listOf(3500L,4000L,8000L)) {
                var left=budget
                for (n in 3 downTo 2) left-=SourceRoute.slice(left,n)+15L
                assertTrue(id, SourceRoute.slice(left,1)>=1000L)
            }
        }
    }
    @Test fun capAndRedistribution() {
        assertEquals(0L,SourceRoute.slice(8000,0))
        assertEquals(0L,SourceRoute.slice(-1,5))
        assertEquals(7900L,SourceRoute.slice(8000,1))
        assertEquals(1580L,SourceRoute.slice(8000,46))
        assertTrue(SourceRoute.slice(7900,2)>SourceRoute.slice(8000,3))
        for (ms in 0L..8000L step 73L) assertTrue(SourceRoute.slice(ms,46) in 0L..ms)
    }
    @Test fun retryOnlyOnceAndNeverForDenialOrUserPause() {
        val gate=ConnectionRetry()
        PlaybackFault.values().filterNot { it==PlaybackFault.NETWORK }.forEach { assertFalse(gate.take(it,true,true,true)) }
        val net=PlaybackFault.NETWORK
        assertFalse(gate.take(net,false,true,true))
        assertFalse(gate.take(net,true,false,true))
        assertFalse(gate.take(net,true,true,false))
        assertTrue(gate.take(net,true,true,true))
        assertFalse(gate.take(net,true,true,true))
        gate.reset()
        assertTrue(gate.take(net,true,true,true))
    }
    @Test fun hintsKeepUnknownDistinctFromNoMatch() {
        val states=listOf(SourceRoute.downloadHint(7,false,true,true),SourceRoute.downloadHint(0,false,true,true),
            SourceRoute.downloadHint(0,true,false,true),SourceRoute.downloadHint(0,true,true,false),SourceRoute.downloadHint(0,true,true,true))
        assertEquals(5,states.distinct().size)
    }
}
