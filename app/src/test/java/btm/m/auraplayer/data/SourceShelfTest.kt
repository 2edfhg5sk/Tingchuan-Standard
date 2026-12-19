package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test

class SourceShelfTest {
    @Test fun slowRequestedTierStillLeavesTimeForFallback() = kotlinx.coroutines.runBlocking {
        var clock=0L
        val b=DownloadBudget { clock }
        b.reserveFallback(true)
        repeat(2) { b.resolve(false) { clock+=9000L } }
        assertTrue(b.exhausted(false))
        repeat(2) { b.resolve(true) { clock+=8500L } }
        assertTrue(b.exhausted(true))
        b.reserveFallback(false)
        assertEquals(1,b.resolve(false) { clock+=6000L; 1 })
        assertEquals(2,b.resolve(true) { clock+=4000L; 2 })
        assertTrue(b.exhausted(true))
    }

    @Test fun sharedResolutionBudgetDoesNotChargeTransferTime() = kotlinx.coroutines.runBlocking {
        var now=0L
        val budget=DownloadBudget { now }
        repeat(3) { assertEquals(1,budget.resolve(false) { now+=8000L; 1 }) }
        assertNull(budget.resolve(false) { 2 })
        now+=180000L
        repeat(3) { assertEquals(3,budget.resolve(true) { now+=7000L; 3 }) }
        assertTrue(budget.exhausted(true))
        assertNull(budget.resolve(true) { 4 })
    }
    @Test fun isolatedProbeFailuresAndCancellation() = kotlinx.coroutines.runBlocking {
        var now=0L
        val b=DownloadBudget { now }
        assertNull(b.resolve<Int>(false,"a") { throw IllegalArgumentException() })
        assertNull(b.resolve(true,"a") { 1 })
        repeat(3) { b.resolve(false,"b$it") { now+=3000L } }
        assertNull(b.resolve(true,"c") { 1 })
        assertEquals(2,b.resolve(true) { 2 })
        try {
            b.resolve<Int>(true) { throw kotlinx.coroutines.CancellationException() }
            fail("cancel swallowed")
        } catch (_:kotlinx.coroutines.CancellationException) { }
    }

    @Test fun onlyRelevantInputsMayRoute() {
        val play=FusionScript.Levels(listOf("128k"),null)
        assertFalse(FusionScript.supportsActive(emptyMap(),nativeSources))
        assertFalse(FusionScript.supportsActive(mapOf("mg" to play),nativeSources))
        assertFalse(FusionScript.supportsActive(mapOf("kw" to play),listOf(BD)))
        assertTrue(FusionScript.supportsActive(mapOf("kw" to play),listOf(BD,KW)))
        assertTrue(FusionScript.supportsActive(mapOf("mf" to play),listOf(BD)))
        assertTrue(FusionScript.supportsActive(null,listOf(BD)))
        assertFalse(FusionScript.supportsActive(null,emptyList()))
    }
    @Test fun officialPriorityAndNoSource() {
        for (member in listOf(false,true)) for (ready in listOf(false,true)) {
            assertEquals(member || !ready,ManualQuality.preferOfficial(member,ready))
            assertEquals(!member && ready,ManualQuality.automaticAllowed(member,ready))
            assertEquals(ready,ManualQuality.automaticAllowed(member,ready,temporarySource=true))
        }
    }
    @Test fun playbackOnlyCannotTriggerDownloadSearch() {
        val play=FusionScript.Levels(listOf("128k"),null)
        val save=play.copy(save=listOf("128k"))
        for ((i,k) in listOf("wy","tx","kg","qs","bodian","kw").withIndex()) {
            val origin=nativeSources[(i+1)%6]
            assertTrue(FusionScript.downloadTargets(mapOf(k to play),origin,nativeSources,null).isEmpty())
            assertTrue(FusionScript.downloadTargets(mapOf(k to save),origin,nativeSources,"flac").isEmpty())
            assertEquals(setOf(nativeSources[i]),FusionScript.downloadTargets(mapOf(k to save),origin,nativeSources,"128k"))
            assertTrue(FusionScript.downloadTargets(mapOf(k to save),nativeSources[i],nativeSources,null).isEmpty())
            assertTrue(FusionScript.downloadTargets(mapOf(k to save),origin,listOf(origin),null).isEmpty())
            assertTrue(FusionScript.downloadTargets(null,origin,nativeSources,null).isEmpty())
        }
    }

    @Test fun multiKeywordAndAlias() {
        val a = FusionScript.Source("a","万象音乐源 v1.5.0","洛雪",true)
        val b = FusionScript.Source("b","星海","MusicFree",false)
        val reports = mapOf("a" to listOf("酷我 · 播放 FLAC"))
        fun search(text:String) = FusionScript.filterSources(listOf(a,b),text,0,reports,emptySet())
        assertEquals(listOf(a),search("LX　wanxiang 酷我 Flac"))
        assertEquals(listOf(b),search("mf 星海"))
        assertTrue(search("MF 酷我").isEmpty())
    }
    @Test fun sameTrackRetryKeepsQueueIdentityAndRejectsLive() {
        val a = Song(1,"劫","王雨桐","劫",duration=225000,uri="bd://song/1",cloud=true,provider=BD)
        val b = a.copy(id=2,provider=KW,uri="kw://song/2")
        val c = a.copy(id=3,provider=KG,uri="kg://song/3",duration=225500)
        val rows = listOf(c,b,b,a,b.copy(id=4,uri="kw://song/4",title="劫 (Live)"),a.copy(id=5,uri="bd://song/5"))
        assertEquals(listOf(b,c),FusionSearch.playbackCandidates(a,rows,emptySet()))
        assertEquals(listOf(c),FusionSearch.playbackCandidates(a,rows,setOf(b.key)))
        assertTrue(FusionSearch.playbackCandidates(a,rows,setOf(b.key,c.key)).isEmpty())
    }
}
