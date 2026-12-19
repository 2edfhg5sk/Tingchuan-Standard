package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test

class RoutePolicyTest {
    @Test fun sodaUnknownOriginsYieldEarlyWithoutChangingSourcePriority() {
        fun budget(policy:RoutePolicy,declared:Boolean=false,fast:Boolean=false,origin:String=QS)=
            FusionSearch.originBudget(origin,policy,declared,fast)
        assertEquals(4800L,budget(RoutePolicy.SOURCE,fast=true))
        assertEquals(4800L,budget(RoutePolicy.PLATFORM))
        assertEquals(4800L,budget(RoutePolicy.SMART,declared=true))
        assertEquals(4800L,budget(RoutePolicy.SMART,origin=KG))
        assertEquals(1450L,budget(RoutePolicy.SMART))
        assertEquals(1200L,budget(RoutePolicy.SMART,declared=true,fast=true))
    }
    @Test fun sodaGuestCanPreheatAnIndependentPublicRecordingOnly() {
        val a=Song(1,"Song","Artist","Album",duration=126000L,uri="aura://catalog/qishui/1",provider=QS,cloud=true)
        val b=a.copy(id=2,provider=BD,uri="aura://catalog/bodian/2",duration=125000L)
        val kw=b.copy(provider=KW,uri="aura://catalog/kuwo/2")
        fun pick(vararg rows:Song)=FusionSearch.guestCandidate(a,rows.toList(),emptySet())
        assertEquals(b,pick(b,b))
        assertEquals(kw,FusionSearch.guestCandidate(a,listOf(kw),emptySet(),KW))
        assertNull(pick(b,b.copy(id=3,uri="aura://catalog/bodian/3")))
        assertNull(pick(b.copy(title="Song (Live)"),b.copy(vip=true),b.copy(artist="Other"),kw))
        assertNull(FusionSearch.guestCandidate(a.copy(vip=true),listOf(b),emptySet()))
        assertNull(FusionSearch.guestCandidate(a,listOf(b),setOf(b.key)))
        assertNull(FusionSearch.guestCandidate(a.copy(provider=KW,uri=kw.uri),listOf(b),emptySet()))
    }
    @Test fun smartGuestPrefetchUsesOnlyOneIndependentPublicRecording() {
        val a=Song(1,"Song","Artist","Album",duration=126000L,uri="aura://qqmusic/1",provider="qq",cloud=true)
        val b=a.copy(id=2,provider=KW,uri="aura://catalog/kuwo/2",duration=125000L)
        val n=b.copy(provider="",uri="aura://netease/2")
        fun pick(vararg rows:Song)=FusionSearch.guestCandidate(a,rows.toList(),emptySet(),KW)
        assertEquals(b,pick(b,b))
        assertEquals(n,FusionSearch.guestCandidate(a,listOf(n),emptySet(),"netease"))
        assertNull(pick(b,b.copy(id=3,uri="aura://catalog/kuwo/3")))
        assertNull(pick(b.copy(title="Song (Live)"),n,b.copy(vip=true),b.copy(uri=n.uri)))
        assertNull(FusionSearch.guestCandidate(a.copy(vip=true),listOf(b),emptySet(),KW))
        assertNull(FusionSearch.guestCandidate(a,listOf(b),setOf(b.key),KW))
    }
    @Test fun smartLargePoolDoesNotStarveTheLastFewCandidates() {
        for(p in RoutePolicy.entries)assertEquals(DownloadBudget.RESOLVE_MS,p.downloadProbeMs(3))
        assertTrue(RoutePolicy.SMART.downloadProbeMs(46)<RoutePolicy.SOURCE.downloadProbeMs(46))
        assertTrue(RoutePolicy.SMART.refineMs()<RoutePolicy.PLATFORM.refineMs())
    }
    @Test fun preparedGuestRejectsChangedVersionPermissionsAndRetriedKeys() {
        val a=Song(1,"Song","Artist","",duration=126000L,uri="aura://catalog/kugou/1/hash",provider=KG,cloud=true)
        val b=a.copy(id=2,provider=BD,uri="aura://catalog/bodian/2",duration=125000L)
        val invalid=listOf(b.copy(title="Song (Live)"),b.copy(artist="Other"),b.copy(vip=true),
            b.copy(duration=90000),b.copy(cloud=false),b.copy(uri="aura://catalog/kuwo/2"))
        for(row in invalid)assertNull(FusionSearch.guestCandidate(a,listOf(row),emptySet()))
        assertEquals(b,FusionSearch.guestCandidate(a,listOf(b),emptySet()))
        assertNull(FusionSearch.guestCandidate(a,listOf(b),setOf(b.key)))
        assertNull(FusionSearch.guestCandidate(a.copy(vip=true),listOf(b),emptySet()))
    }
    @Test fun quickStartRequiresUniquePublicRecordingOnTheChosenPlatform() {
        val a=Song(1,"Song","Artist","Album",duration=180000L,uri="aura://catalog/qishui/1",provider=QS,cloud=true)
        val b=a.copy(id=2,provider=BD,uri="aura://catalog/bodian/2")
        fun hit(vararg rows:Song)=FusionSearch.quickCandidate(a,BD,rows.toList())
        assertEquals(b,hit(b,b))
        assertNull(hit(b.copy(vip=true)))
        assertNull(hit(b.copy(provider=KG)))
        assertNull(hit(b.copy(duration=90000)))
        assertNull(hit(b.copy(title="Song (Live)")))
        assertNull(hit(b.copy(artist="Other")))
        assertNull(hit(b,b.copy(id=3,uri="aura://catalog/bodian/3")))
        assertNull(FusionSearch.quickCandidate(a.copy(vip=true),BD,listOf(b)))
    }
    @Test fun quickStartDoesNotMixManualTiersOrMeteredCache() {
        val window=TierWindow<String>()
        val k=TierWindow.Key("a",1234,"one","auto:hires:follow")
        window.remember(k,"yes",10)
        window.remember(k.copy(level="320k"),"manual",20)
        window.remember(k.copy(source="other"),"other",30)
        window.remember(k.copy(duration=4321),"wrong",40)
        assertEquals("yes",window.anyAuto("a",1234,"one","follow",50))
        assertEquals(null,window.anyAuto("a",1234,"one","standard",50))
        assertEquals(null,window.anyAuto("a",1234,"one","follow",60010))
    }
    @Test fun smartDefaultAndOldValues() {
        for (v in listOf(null,"","legacy")) assertEquals(RoutePolicy.SMART,RoutePolicy.parse(v))
        for (p in RoutePolicy.entries) assertEquals(p,RoutePolicy.parse(p.name))
    }
    @Test fun unavailableCannotBePromoted() {
        for(p in RoutePolicy.entries) for(hit in listOf(true,false)) assertFalse(p.tryInput(false,hit))
    }
    @Test fun warmAndColdDecisions() {
        assertTrue(RoutePolicy.SMART.tryInput(true,true))
        assertFalse(RoutePolicy.SMART.tryInput(true,false))
        for(hit in listOf(true,false)) {
            assertFalse(RoutePolicy.PLATFORM.tryInput(true,hit))
            assertTrue(RoutePolicy.SOURCE.tryInput(true,hit))
        }
    }
}
