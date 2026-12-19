package btm.m.auraplayer.data
import btm.m.auraplayer.playback.StreamQuality
import org.junit.Assert.*
import org.junit.Test

class Quality264Test {
    @Test fun earlyGuestTurnsLeaveTimeForIndependentRecordings() {
        assertEquals(1350L,FusionSearch.guestTurn(KG,true,RoutePolicy.SMART,4800L))
        assertEquals(1450L,FusionSearch.guestTurn(QS,true,RoutePolicy.SMART,4800L))
        assertEquals(1200L,FusionSearch.guestTurn(QS,true,RoutePolicy.SMART,1200L))
        assertEquals(4800L,FusionSearch.guestTurn(KG,false,RoutePolicy.SMART,4800L))
        assertEquals(4800L,FusionSearch.guestTurn(KG,true,RoutePolicy.SOURCE,4800L))
        assertEquals(4800L,FusionSearch.guestTurn(KG,true,RoutePolicy.PLATFORM,4800L))
    }
    @Test fun failedGuestDoesNotDisplaceANewerCandidateOrLoop() {
        val cache=TierWindow<Any>()
        val k=TierWindow.Key("song",120000L,"kw","recording")
        val first=Any()
        val second=Any()
        cache.remember(k,first,100L)
        cache.remember(k,second,101L)
        cache.reject(k,first,102L)
        assertSame(second,cache.hit(k,103L))
        cache.reject(k,second,104L)
        assertNull(cache.hit(k,105L))
        assertTrue(cache.cooling(k,105L))
        assertFalse(cache.cooling(k,30104L))
    }
    @Test fun verifiedKuwoTierDoesNotReloadOrTrustAClaim() {
        assertTrue(ManualQuality.alreadyPlaying(KW, StreamQuality.HIGH, 2, false))
        assertTrue(ManualQuality.alreadyPlaying(KW, StreamQuality.STANDARD, 0, false))
        assertFalse(ManualQuality.alreadyPlaying(KW, StreamQuality.HIGH, null, false))
        assertFalse(ManualQuality.alreadyPlaying(KW, StreamQuality.HIGH, 2, true))
        assertFalse(ManualQuality.alreadyPlaying(QS, StreamQuality.HIGH, 2, false))
        assertFalse(ManualQuality.acceptOfficial(0, null, StreamQuality.HIGH))
        assertFalse(ManualQuality.acceptOfficial(0, -1, StreamQuality.HIGH))
        assertFalse(ManualQuality.acceptOfficial(0, 0, StreamQuality.HIGH))
        assertTrue(ManualQuality.acceptOfficial(0, 2, StreamQuality.HIGH))
        assertFalse(ManualQuality.acceptOfficial(null, 0, StreamQuality.HIGH))
        assertFalse(ManualQuality.acceptOfficial(0, 3, StreamQuality.HIGH))
    }
    @Test fun bodianCannotCommitAnUnverifiedUpgrade() {
        assertTrue(ManualQuality.needsVerification(BD))
        assertTrue(ManualQuality.verifyFirst(BD,StreamQuality.HIGH,0))
        assertTrue(ManualQuality.verifyFirst(BD,StreamQuality.LOSSLESS,null))
        assertFalse(ManualQuality.acceptOfficial(0,0,StreamQuality.HIGH))
        assertFalse(ManualQuality.acceptOfficial(0,null,StreamQuality.HIGH))
        assertTrue(ManualQuality.acceptOfficial(0,2,StreamQuality.HIGH))
        assertTrue(DefaultUpgrade.keepPlaying(0,0,StreamQuality.HIGH))
    }
    @Test fun bodianDoesNotRestartTheCurrentTierOrBlockADowngrade() {
        assertTrue(ManualQuality.alreadyPlaying(BD,StreamQuality.STANDARD,0,false))
        assertFalse(ManualQuality.alreadyPlaying(BD,StreamQuality.STANDARD,0,true))
        assertFalse(ManualQuality.verifyFirst(BD,StreamQuality.STANDARD,2))
        assertFalse(ManualQuality.verifyFirst(BD,StreamQuality.HIGH,2))
        assertFalse(ManualQuality.needsVerification(QS))
        assertFalse(ManualQuality.needsVerification("netease"))
    }
    @Test fun keepVerifiedKuwoStreamDuringAnUpgrade() {
        assertTrue(ManualQuality.verifyFirst(KW, StreamQuality.HIGH, 0))
        assertTrue(ManualQuality.verifyFirst(KW, StreamQuality.HIGH, null))
        assertFalse(ManualQuality.verifyFirst(KW, StreamQuality.STANDARD, 2))
        assertFalse(ManualQuality.verifyFirst(KG, StreamQuality.HIGH, 0))
        assertTrue(DefaultUpgrade.keepPlaying(0, -1, StreamQuality.HIGH))
        assertTrue(DefaultUpgrade.keepPlaying(0, null, StreamQuality.HIGH))
        assertFalse(DefaultUpgrade.keepPlaying(0, 1, StreamQuality.HIGH))
    }
    @Test fun fastRecordingAcceptsReleaseSuffixOnlyOnAUniqueMatch() {
        val a=Song(1,"Song（完整版）","Artist","Album",duration=126000L,uri="aura://catalog/qishui/1",provider=QS,cloud=true)
        val b=a.copy(id=2,title="Song",album="Single",provider=BD,uri="aura://catalog/bodian/2",duration=125500L)
        fun pick(vararg rows:Song)=FusionSearch.fastRecording(a,BD,rows.toList(),emptySet())
        assertEquals(b,pick(b,b))
        assertNull(pick(b.copy(provider=KW,uri="aura://catalog/kuwo/2")))
        assertNull(pick(b.copy(cloud=false)))
        assertNull(pick(b.copy(album="重制版"), b.copy(album="伴奏"), b.copy(album="DJ版")))
        assertNull(pick(b.copy(title="Song（现场）"), b.copy(title="Song（加速版）")))
        assertNull(FusionSearch.fastRecording(a.copy(provider=KG),BD,listOf(b),emptySet()))
        assertNull(FusionSearch.fastRecording(a,QS,listOf(a.copy(id=5)),emptySet()))
        assertNull(pick(b,b.copy(id=3,uri="aura://catalog/bodian/3")))
        assertNull(pick(b.copy(title="Song (Live)"),b.copy(album="Remix"),b.copy(artist="Other"),b.copy(vip=true),b.copy(duration=120000)))
        assertNull(FusionSearch.fastRecording(a,BD,listOf(b),setOf(b.key)))
        assertNull(FusionSearch.fastRecording(a.copy(vip=true),BD,listOf(b),emptySet()))
    }
}
