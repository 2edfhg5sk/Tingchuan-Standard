package btm.m.auraplayer.playback

import btm.m.auraplayer.data.*
import btm.m.auraplayer.playback.StreamQuality.*
import org.junit.Assert.*
import org.junit.Test

class ReplayRule71Test {
    private val lossless=StreamInfo("lossless","FLAC",0,44100,16)
    private val aac=StreamInfo("higher","AAC",256000,44100,0)
    private fun score(policy:RoutePolicy,source:Boolean,info:StreamInfo=lossless,target:StreamQuality=LOSSLESS,
                      requested:String=target.level,manual:Boolean=false,strict:Boolean=false,
                      cap:StreamQuality?=null,offline:Boolean=false)=ReplayRule.score(target,requested,info,
        policy,if(strict) ListeningGoal.EXACT else ListeningGoal.QUALITY,source,manual,cap,true,offline)
    @Test fun sameRulesForFourPolicies() {
        for(policy in RoutePolicy.entries) {
            assertNotNull(score(policy,true))
            assertEquals(policy.allowsPlatform,score(policy,false)!=null)
            for (script in listOf(false,true)) {
                assertNull(score(policy,script,lossless.copy(isTrial=true)))
                assertNull(score(policy,script,aac,manual=true))
                assertNull(score(policy,script,aac,strict=true))
                assertNull(score(policy,script,cap=HIGH))
            }
        }
    }
    @Test fun cachedLowerTierNeverOutranksVerifiedLosslessOrHidesAnExplicitChange() {
        for(policy in RoutePolicy.entries) {
            assertTrue(score(policy,true)!! < score(policy,true,aac)!!)
            assertTrue(score(policy,true,lossless,target=MASTER)!! < score(policy,true,aac,target=MASTER)!!)
            assertNotNull(score(policy,true,aac,requested="standard"))
            assertNull(score(policy,true,aac,requested="standard",manual=true))
            assertNotNull(score(policy,true,aac,requested="standard",offline=true))
            assertNull(score(policy,true,aac,requested="standard",offline=true,strict=true))
            assertNull(score(policy,true,lossless,target=HIGH,manual=true))
            assertNull(score(policy,true,lossless,target=MASTER,requested="lossless",strict=true))
        }
    }
    @Test fun onlyFillHolesInsideFullyBufferedPlayback() {
        assertEquals(listOf(8288L..10147L),ReplayRule.holes(15270,listOf(0L..8287L,10148L..15269L)))
        assertEquals(listOf(0L..3L,10L..11L),ReplayRule.holes(20,listOf(4L..9L,12L..19L)))
        assertTrue(ReplayRule.holes(15270,listOf(0L..8287L)).isEmpty())
        assertTrue(ReplayRule.holes(15270,listOf(0L..15269L)).isEmpty())
        assertTrue(ReplayRule.holes(-1,listOf(0L..15269L)).isEmpty())
        assertTrue(ReplayRule.holes(30,listOf(1L..16L,15L..29L)).isEmpty())
        assertTrue(ReplayRule.holes(30,emptyList()).isEmpty())
    }
    @Test fun refusesFragmentsAndOtherEditions() {
        assertFalse(ReplayRule.sameLength(227960,30000))
        assertFalse(ReplayRule.sameLength(227960,-1))
        assertFalse(ReplayRule.sameLength(8000,3000))
        assertTrue(ReplayRule.sameLength(8000,8023))
        assertTrue(ReplayRule.sameLength(227960,227990))
    }
}
