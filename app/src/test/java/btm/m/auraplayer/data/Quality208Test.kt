package btm.m.auraplayer.data
import btm.m.auraplayer.playback.StreamQuality
import btm.m.auraplayer.playback.StreamQuality.*
import org.junit.Assert.*
import org.junit.Test

class Quality208Test {
    @Test fun firstRoundSpreadsRequestsAndKeepsNearTiersAvailable() {
        val codes = listOf("320k","128k","flac","flac24bit")
        val tried = setOf("first" to "320k")
        assertEquals(listOf("320k"),SourceQuality.roundCodes(codes,true,"second",tried))
        assertEquals(codes.drop(1),SourceQuality.roundCodes(codes,false,"first",tried))
        assertEquals(codes,SourceQuality.roundCodes(codes,false,"only",emptySet()))
    }

    @Test fun targetedBatchRetainsMatchesAndDoesNotSearchPerSource() = kotlinx.coroutines.runBlocking {
        val batch = ProbeMatches()
        val queries = listOf("song artist", "song")
        val active = setOf(KW, BD)
        val requests = mutableListOf<Set<String>>()
        val track = Song(1L,"song","artist","album",uri="",provider=KW,cloud=true)
        val result = batch.collect(queries,active) { q, ids ->
            requests += ids
            if(q=="song") emptyList() else listOf(track,track.copy(id=2L))
        }
        assertEquals(listOf(active,setOf(BD)),requests)
        assertEquals(listOf(track),result)
        assertEquals(result,batch.collect(queries,active){_,_->error("duplicate search")})
        assertTrue(batch.collect(queries,setOf(BD)){_,_->error("disabled")}.isEmpty())
    }

    @Test fun keepCloserVerifiedAudioUnlessDowngradeWasRequested() {
        assertTrue(DefaultUpgrade.keepPlaying(0,-1,HIGH))
        assertTrue(DefaultUpgrade.keepPlaying(0,null,HIGH))
        assertTrue(DefaultUpgrade.keepPlaying(2,0,HIRES))
        assertFalse(DefaultUpgrade.keepPlaying(2,0,STANDARD))
        assertFalse(DefaultUpgrade.keepPlaying(0,2,HIGHER))
        assertFalse(DefaultUpgrade.keepPlaying(null,0,HIGH))
        assertFalse(DefaultUpgrade.keepPlaying(-1,0,HIGH))
        assertFalse(DefaultUpgrade.keepPlaying(3,3,StreamQuality.entries.last()))
    }

    @Test fun workshopCountsEverySourceExactlyOnce() {
        val rows=List(34){ TrackProbe(ProbeState.UNSUPPORTED,"x") }+
            List(9){ TrackProbe(ProbeState.FAILED,"备选 音频头通过") }+
            List(2){ TrackProbe(ProbeState.ALTERNATIVE,"x",true) }
        assertEquals("已处理 45/45 · 通过 0 · 备选 2 · 失败 9 · 平台不符 34 · 跳过 0（通过或备选中跨平台 2）",
            TrackProbe.summary(rows,45))
        assertTrue(TrackProbe.summary(rows.take(1),45).startsWith("已处理 1/45"))
    }
    @Test fun noDoubleRebufferForWorkingStandardFallback() {
        assertFalse(DefaultUpgrade.shouldAutoProbe(-1, STANDARD, true))
        assertTrue(DefaultUpgrade.shouldAutoProbe(-1, STANDARD, false))
        assertFalse(DefaultUpgrade.shouldAutoProbe(2, HIGH, true))
        assertTrue(DefaultUpgrade.shouldAutoProbe(0, LOSSLESS, true))
        assertTrue(DefaultUpgrade.shouldAutoProbe(0, HIRES, true))
    }

    @Test fun no192kInEitherPluginProtocol() {
        assertTrue(DefaultUpgrade.closer(0, 2, HIGHER))
        assertTrue(DefaultUpgrade.bestSource(2, HIGHER))
        assertFalse(DefaultUpgrade.closer(0, 2, HIGHER, HIGHER))
        assertFalse(DefaultUpgrade.closer(1, 2, HIGHER))
        assertFalse(DefaultUpgrade.closer(0, null, HIGHER))
        assertFalse(DefaultUpgrade.closer(0, 3, HIGHER))
        assertFalse(DefaultUpgrade.closer(0, 2, STANDARD))
    }

    @Test fun everySubsetOfSourceTiersRespectsPreferenceAndCap() {
        for (mf in listOf(false,true)) for (q in StreamQuality.entries) {
            val all=SourceQuality.choices(q,mf,emptyList(),null)
            for (mask in 1 until (1 shl all.size)) {
                val levels=all.filterIndexed { i,_ -> mask and (1 shl i) != 0 }
                for (cap in listOf(null,STANDARD,HIGHER,HIGH,LOSSLESS,HIRES)) {
                    val manual=SourceQuality.choices(q,mf,levels,cap).map { requireNotNull(SourceQuality.codeRank(it)) }
                    for (base in -1 until DefaultUpgrade.goal(q)) {
                        var auto=base
                        for(rank in manual.reversed()) {
                            if (DefaultUpgrade.closer(auto,rank,q,cap)) auto=rank
                            if (DefaultUpgrade.bestSource(auto,q)) break
                        }
                        val preferred=manual.firstOrNull()
                        val expected=if(preferred!=null && DefaultUpgrade.distance(preferred,q)<DefaultUpgrade.distance(base,q)) preferred else base
                        assertEquals("$q $cap $levels $base",expected,auto)
                        assertTrue(auto>=base)
                    }
                }
            }
        }
    }
}
