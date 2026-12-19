package btm.m.auraplayer.data
import btm.m.auraplayer.playback.StreamQuality
import org.junit.Assert.*
import org.junit.Test

class ProbeRegression260Test {
    @Test fun recentInitializationMissGetsAnotherChanceInFullRound() {
        val now=5000000L
        fun deferred(ms:Long=2100L,first:Boolean=false,pin:Boolean=false,known:Boolean=false,miss:Long=-4999000L)=
            FusionScript.deferColdProbe(ms,first,pin,known,miss,now)
        assertTrue(deferred())
        assertTrue(deferred(4750L,true))
        assertFalse(deferred(4750L))
        assertFalse(deferred(pin=true))
        assertFalse(deferred(known=true))
        assertFalse(deferred(miss=-1000L))
        assertFalse(deferred(miss=0L))
    }
    @Test fun requestedTierCannotStandInForDecoder() {
        val audio=btm.m.auraplayer.playback.AudioDetails(codec="AAC",bitrate=95608)
        val info=SourceQuality.stream(audio).copy(level=StreamQuality.HIGH.level)
        assertNull(SourceQuality.decoded(null))
        assertNull(SourceQuality.decoded(info))
        assertEquals(StreamQuality.STANDARD,SourceQuality.decoded(info.copy(bitrate=128400)))
        assertEquals(StreamQuality.HIGH,SourceQuality.decoded(info.copy(bitrate=320000)))
    }
    @Test fun distinguishMissingDeclarationsFromServiceErrors() {
        assertTrue(FusionScript.initializationIssue(null).contains("超时"))
        assertTrue(FusionScript.initializationIssue("脚本未返回可播放地址").contains("声明"))
        assertEquals("HTTP 403",FusionScript.initializationIssue("HTTP 403"))
    }
    @Test fun noItemsDisappearFromPartialOrFinalSummary() {
        val states=ProbeState.entries
        val rows=List(46) { TrackProbe(states[it%states.size],"",cross=it%2==0) }
        for(n in 0..rows.size){
            val summary=TrackProbe.summary(rows.take(n),rows.size)
            assertTrue(summary.startsWith("已处理 $n/46"))
            val counts=Regex("(?:通过|备选|失败|平台不符|跳过) ([0-9]+)").findAll(summary).map{it.groupValues[1].toInt()}.toList()
            assertEquals(5,counts.size)
            assertEquals(n,counts.sum())
        }
    }
    @Test fun preserveDecodedOriginalWhenSelectionDoesNotImprove() {
        val low=StreamQuality.STANDARD
        val high=StreamQuality.HIGH
        assertTrue(DefaultUpgrade.keepPlaying(high.ordinal,high.ordinal,low))
        assertTrue(DefaultUpgrade.keepPlaying(high.ordinal,null,low))
        assertFalse(DefaultUpgrade.keepPlaying(high.ordinal,low.ordinal,low))
        assertFalse(DefaultUpgrade.keepPlaying(low.ordinal,high.ordinal,high))
    }
    @Test fun neverAssignAQualityBasedOnlyOnRequestedCode() {
        assertTrue(SourceQuality.probeAlternative(StreamQuality.STANDARD,"128k",2,true))
        assertTrue(SourceQuality.probeAlternative(StreamQuality.HIGH,"320k",0,true))
        assertFalse(SourceQuality.probeAlternative(StreamQuality.HIGH,"320k",null,false))
    }
    @Test fun smartRoutingRejectsNonPublicAndDisabledRecords() {
        val track=Song(1,"Title","Artist","Record",duration=152000,uri="aura://qqmusic/1",cloud=true,provider="qq")
        val item=track.copy(id=2,provider=KW,uri="aura://catalog/kuwo/2")
        fun accept(s:Song,skip:Set<String> = emptySet())=FusionSearch.guestCandidate(track,listOf(s),skip,KW)
        assertEquals(item,accept(item))
        assertNull(accept(item.copy(vip=true)))
        assertNull(accept(item,setOf(item.key)))
        assertNull(accept(item.copy(uri="file:///not-public.mp3")))
        assertNull(accept(item.copy(provider=KG)))
    }
}
