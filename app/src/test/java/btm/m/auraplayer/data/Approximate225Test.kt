package btm.m.auraplayer.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class Approximate225Test {
    private val head="ID3abcdefghijklmnop".toByteArray()
    @Test fun playbackEstimateIsNotRequest() {
        assertEquals(-1,SourceRoute.approximateRank(head,1528136,125000))
        assertEquals(1,SourceRoute.approximateRank(head,3043907,125000))
        assertEquals(2,SourceRoute.approximateRank(head,5006404,125000))
        assertNull(SourceRoute.approximateRank(head,22000,125000))
        assertNull(SourceRoute.approximateRank("not audio".toByteArray(),1528136,125000))
    }
    @Test fun preserveStrictIntegrity() {
        for(level in listOf("128k","320k","flac","flac24bit","standard","high","super")){
            assertNull(AudioQuality.fileIssue(level,"m4a",97000,0,125000,125075,true))
            assertNotNull(AudioQuality.fileIssue(level,"m4a",97000,0,125000,30000,true))
        }
        assertNotNull(AudioQuality.fileIssue("128k","mp3",97000,0,125000,125075,false))
        assertNotNull(AudioQuality.fileIssue("320k","mp3",0,0,125000,125075,true))
        assertNull(AudioQuality.fileIssue("flac24bit","flac",0,16,125000,125075,true))
        assertNotNull(AudioQuality.fileIssue("flac24bit","flac",0,0,125000,125075,true))
        assertNotNull(AudioQuality.fileIssue("flac24bit","mp3",97000,0,0,30000,true))
        assertNotNull(AudioQuality.fileIssue("bad","mp3",97000,0,125000,125075,true))
    }
    @Test fun compareWithinTierAndRejectUnknownRates()=runBlocking {
        val a=DownloadSelection.Pick(1,"kbps:162")
        val b=DownloadSelection.Pick(2,"kbps:256")
        assertEquals(b,DownloadSelection.refine("320k","320k",a){b})
        assertEquals(b,DownloadSelection.refine("flac","320k",a){b})
        assertEquals(a,DownloadSelection.refine("128k","128k",b){a})
        for(code in listOf("low","high","super","standard"))
            assertNotNull(AudioQuality.fileIssue(code,"m4a",0,0,125000,125075,true))
    }
    @Test fun sameSourceCanStillOfferCloserTier() {
        assertEquals("flac",DownloadSelection.nearerTier("flac24bit","flac24bit","kbps:97",listOf("flac24bit","flac","320k")))
        assertEquals("128k",DownloadSelection.nearerTier("320k","320k","kbps:97",listOf("128k","high")))
        assertNull(DownloadSelection.nearerTier("320k","320k","kbps:193",listOf("128k","high")))
    }
    @Test fun noFabricatedTier() {
        val level=AudioQuality.measuredCode("128k","aac",97309,0)
        assertEquals("约 97 kbps",AudioQuality.description(level))
        assertEquals(-1,AudioQuality.observedRank(level))
        assertEquals(1,AudioQuality.observedRank(AudioQuality.measuredCode("320k","m4a",193003,0)))
        assertFalse(level in AudioQuality.labels)
        assertEquals("kbps:148",AudioQuality.measuredCode("standard","aac",148032,0))
        assertEquals("kbps:304",AudioQuality.measuredCode("high","ogg",304000,0))
        assertEquals("320k",AudioQuality.measuredCode("high","mp3",319998,0))
    }
    @Test fun selectClosestAndKeepOnTimeout()=runBlocking {
        val low=DownloadSelection.Pick(1,"kbps:97")
        val medium=DownloadSelection.Pick(2,"kbps:193")
        val exact=DownloadSelection.Pick(3,"320k")
        assertEquals(medium,DownloadSelection.refine("320k","320k",low){medium})
        assertEquals(exact,DownloadSelection.refine("320k","320k",low){exact})
        assertEquals(low,DownloadSelection.refine("128k","128k",low){null})
    }
}
