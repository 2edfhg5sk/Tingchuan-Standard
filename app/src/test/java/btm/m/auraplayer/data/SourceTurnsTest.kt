package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test

class SourceTurnsTest {
    private val pool=(0..44).map{FusionScript.Source(it.toString(),"test","洛雪",true)}
    @Test fun retriesReachTailAndSuccessResets() {
        val turns=SourceTurns()
        val visited=mutableSetOf<String>()
        repeat(15) {
            val batch=turns.order("play",pool,"0").take(3)
            batch.forEach{turns.start("play",it.key);visited.add(it.key)}
            assertEquals(pool,turns.order("save",pool,null))
        }
        assertEquals(45,visited.size)
        assertEquals(pool,turns.order("play",pool,null))
        turns.start("play","0")
        assertEquals("1",turns.order("play",pool,"0").first().key)
        turns.clear("play")
        assertEquals(pool,turns.order("play",pool,null))
    }
    @Test fun downloadHistoryIsMeasuredNotRequested(){
        assertTrue(AudioQuality.sameTier("high","320k"))
        assertFalse(AudioQuality.sameTier("flac24bit","flac"))
        assertFalse(AudioQuality.sameTier("128k","high"))
        assertFalse(AudioQuality.sameTier("unknown","unknown"))
    }
    @Test fun trackScopedEviction(){
        val store=TierWindow<String>()
        val a=TierWindow.Key("one",100L,"A","default")
        val b=a.copy(track="two")
        store.remember(a,"a",100L);store.remember(b,"b",100L)
        store.invalidateTrack("A","one")
        assertNull(store.hit(a,110L));assertEquals("b",store.hit(b,110L))
    }
    @Test fun samplesCannotClaimDownloads(){
        val hints=SampleHints()
        hints.mark("track","source","128k",500)
        assertEquals(9,hints.bonus("track","source","standard",501))
        assertEquals(5,hints.bonus("track","source","320k",501))
        assertEquals(0,hints.bonus("other","source","128k",502))
        assertEquals(0,hints.bonus("track","source","128k",601000))
        hints.forget("source")
        assertEquals(0,hints.bonus("track","source",null,502))
    }
    @Test fun sameTrackRanksBeforeUntriedEvenAfterOldMiss(){
        val untried=SourceRoute.cost(0,true,0,0,0)
        assertTrue(SourceRoute.sampleCost(0,true,1,0,4000,9)<untried)
        assertTrue(SourceRoute.sampleCost(0,true,1,0,4000,5)>untried)
        assertTrue(SourceRoute.sampleCost(0,false,1,0,4000,0)>untried)
    }
    @Test fun rangeMustCoverWholeFile(){
        assertTrue(AudioQuality.completeRange("bytes 0-999/1000",1000))
        assertFalse(AudioQuality.completeRange("bytes 0-999/1001",1000))
        assertFalse(AudioQuality.completeRange("bytes 1-999/1000",999))
        assertFalse(AudioQuality.completeRange("bytes 0-999/1000",999))
        assertFalse(AudioQuality.completeRange(null,-1))
    }
    @Test fun lowRateIsAPlaybackHintOnly(){
        val prefix="ID3abcdefghijklmnop".toByteArray()
        assertTrue(SourceRoute.tierWarning(prefix,1528136,125000,"128k")!!.contains("97 kbps"))
        assertNull(SourceRoute.tierWarning(prefix,5006404,125000,"320k"))
        assertNull(SourceRoute.tierWarning(prefix,120000,125000,"128k"))
        assertNull(SourceRoute.tierWarning("not audio".toByteArray(),1528136,125000,"128k"))
        val hints=SampleHints()
        hints.mark("a","s","",12L)
        assertEquals(9,hints.bonus("a","s",null,15))
        assertEquals(0,hints.bonus("a","s","128k",15))
    }
    @Test fun exportsStyle() {
        assertEquals("MusicFree",FusionScript.format("exports.getMediaSource = function(){}"))
    }
}
