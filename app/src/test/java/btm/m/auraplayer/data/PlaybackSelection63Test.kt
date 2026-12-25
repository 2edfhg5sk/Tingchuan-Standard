package btm.m.auraplayer.data

import btm.m.auraplayer.playback.AudioDetails
import btm.m.auraplayer.playback.CloudQuality
import btm.m.auraplayer.playback.StreamQuality
import btm.m.auraplayer.playback.StreamQuality.*
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class PlaybackSelection63Test {
    private val rule=PlaybackSelection
    private fun accepts(target:StreamQuality, actual:Int?, base:Int?, manual:Boolean=true,
                        strict:Boolean=false, cap:StreamQuality?=null) =
        rule.accepts(target,actual,base,manual,false,strict,cap)

    @Test fun platformMenuKeepsSpecsAndShowsOnlyDeclaredSourceRows() {
        val spec=AudioDetails("AAC",44100,0,320000)
        val existing=listOf(CloudQuality(HIGH,spec))
        val rows=rule.menu(existing,listOf(HIGH,LOSSLESS,HIRES,HIRES,MASTER),HIGH)
        assertEquals(listOf(HIGH,LOSSLESS,HIRES,MASTER),rows.map { it.quality })
        assertEquals(existing.single(),rows.first())
        assertTrue(rows.drop(1).all { it.sourceOption && it.audio==AudioDetails() })
        assertEquals(existing,rule.menu(existing,emptyList(),HIGH))
        assertFalse(rule.menu(emptyList(),emptyList(),LOSSLESS).single().sourceOption)
    }

    @Test fun exactPlaybackTriesHiResThen24BitWithoutChangingDownloadRules() {
        val offered=listOf(MusicQuality.FLAC,MusicQuality.FLAC24BIT,MusicQuality.HIRES,MusicQuality.MASTER)
        assertEquals(listOf(MusicQuality.HIRES,MusicQuality.FLAC24BIT),
            rule.candidates(MusicQuality.HIRES,offered,true,false,null))
        assertTrue(rule.candidates(MusicQuality.HIRES,offered,true,false,3).isEmpty())
        assertEquals(listOf(MusicQuality.FLAC),rule.candidates(MusicQuality.FLAC,offered,true,false,null))
        assertFalse(AudioQuality.sameTier("hires","flac24bit"))
        assertNull(AudioQuality.equivalent("hires",listOf("flac24bit")))
        assertNull(ResolvedMusicUrl("test",MusicQuality.HIRES).reported)
    }

    @Test fun effectsNeverSubstituteAnUnrelatedEffectOrBorrowOrdinaryFlac() {
        for (tier in listOf(SPATIAL,VIVID)) {
            assertNull(rule.sourceTier(tier))
            assertTrue(rule.passes(tier,2,true,false,ListeningGoal.QUALITY,null).isEmpty())
            assertFalse(accepts(tier,3,2))
        }
        for (tier in listOf(SURROUND,DOLBY,MASTER)) {
            val code=requireNotNull(rule.sourceTier(tier))
            assertEquals(tier,rule.level(code))
            assertEquals(listOf(code),rule.candidates(code,MusicQuality.entries,true,false,null))
            assertFalse(accepts(tier,2,3))
            assertFalse(accepts(tier,3,4))
        }
        assertTrue(rule.candidates(MusicQuality.FLAC,MusicQuality.entries,false,false,null)
            .none { rule.level(it)>HIRES })
    }

    @Test fun manualAndSmartRejectBadSamplesAndAcceptTheNextLosslessRoute() {
        for (manual in listOf(false,true)) {
            assertFalse(accepts(LOSSLESS,null,2,manual))
            assertFalse(accepts(LOSSLESS,2,2,manual))
            assertTrue(accepts(LOSSLESS,3,2,manual))
            assertTrue(accepts(HIRES,4,3,manual))
            assertFalse(accepts(HIRES,3,3,manual))
            assertFalse(accepts(HIRES,4,3,manual,cap=LOSSLESS))
        }
        assertFalse(accepts(HIRES,3,1))
        assertFalse(accepts(LOSSLESS,2,1))
        assertFalse(accepts(HIRES,3,1,false,true))
        assertTrue(accepts(HIRES,3,1,false,false))
        assertTrue(accepts(HIGH,2,4))
        assertTrue(accepts(STANDARD,0,2))
        assertTrue(accepts(HIGHER,2,0))
        assertTrue(rule.accepts(LOSSLESS,3,3,true,true,false,null))
    }

    @Test fun passesGiveEachPlatformATargetTurnBeforeLoweringQuality() {
        assertEquals(listOf(HIRES),rule.passes(HIRES,1,true,false,ListeningGoal.QUALITY,null))
        assertEquals(listOf(HIRES,LOSSLESS),rule.passes(HIRES,2,false,false,ListeningGoal.QUALITY,null))
        assertEquals(listOf(LOSSLESS),rule.passes(LOSSLESS,2,false,false,ListeningGoal.QUALITY,null))
        assertEquals(listOf(HIRES),rule.passes(HIRES,1,false,false,ListeningGoal.EXACT,null))
        assertTrue(rule.passes(HIRES,2,false,false,ListeningGoal.EXACT,HIGH).isEmpty())
        assertTrue(rule.window(8000L,3) in 2300L..3000L)
        assertTrue(rule.window(700L,4)<=700L)
    }

    @Test fun aShortPreloadDoesNotCoolTheForegroundAnd403IsNotABadKey() {
        val timeout=SourceHealth.Problem.TIMEOUT
        for(ms in listOf(250L,820L,1100L,2600L))assertFalse(rule.penalize(timeout,false,ms))
        assertFalse(rule.penalize(timeout,true,5200L))
        assertTrue(rule.penalize(timeout,false,4100L))
        assertEquals("未知错误",SourceHealth.resolutionError(null,"未知错误"))
        assertEquals(SourceHealth.Problem.FORBIDDEN,SourceHealth.classify(SourceHealth.resolutionError(403,"未知错误")))
        assertEquals(SourceHealth.Problem.LIMIT,SourceHealth.classify(SourceHealth.resolutionError(429,"未知错误")))
        val health=SourceHealth { 10L }
        val wy=SourceHealth.Route("plugin","wy","flac")
        health.fail(wy,SourceHealth.Problem.FORBIDDEN)
        assertNull(health.blocked(wy.copy(platform="kw")))
        assertNull(health.blocked(wy.copy(tier="320k")))
        assertNull(health.blocked(wy.copy(source="backup")))
    }

    @Test fun rejectOnlyBadAddressAndPreferPreviouslyWorkingRoute() {
        var now=100L
        val health=SourceHealth { now }
        val invalid=SourceHealth.Route("plugin","tx","flac")
        health.fail(invalid,SourceHealth.Problem.INVALID)
        health.reject("unreadable")
        health.success("plugin","kw","flac")
        assertTrue(health.invalid("unreadable"))
        assertFalse(health.invalid("fresh"))
        assertNull(health.blocked(invalid))
        assertTrue(health.healthyOrder("plugin","kw")<health.healthyOrder("plugin","tx"))
        now+=60001L
        assertFalse(health.invalid("unreadable"))
    }

    @Test fun emptyCoverIsScopedToFileVersionAndExpires() {
        var now=12L
        val cache=LocalAudioArtwork.MissingCovers { now }
        cache.remember("song-v1")
        assertTrue(cache.recent("song-v1"))
        assertFalse(cache.recent("song-v2"))
        assertFalse(cache.recent("other-v1"))
        now+=60000L
        assertFalse(cache.recent("song-v1"))
    }

    @Test fun explicit24BitAllows24At48ButNeverOrdinary16BitFlac() {
        val rows=rule.menu(listOf(CloudQuality(LOSSLESS,AudioDetails())),listOf(HIRES),LOSSLESS,true)
        assertEquals(listOf(false,true,false),rows.map { it.require24Bit })
        assertTrue(rule.accepts(LOSSLESS,3,3,true,false,false,null,true,24))
        assertFalse(rule.accepts(LOSSLESS,3,2,true,false,false,null,true,16))
        assertFalse(rule.accepts(LOSSLESS,3,2,true,false,false,LOSSLESS,true,24))
        assertFalse(rule.confirmedPass(HIRES,3))
        assertTrue(rule.confirmedPass(HIRES,4))
        assertTrue(DefaultUpgrade.shouldAutoProbe(3,MASTER,false))
    }

    @Test fun noHiResFromLabelOrBitDepthAlone() {
        for ((bits,hz) in listOf(16 to 44100, 24 to 44100,24 to 48000,16 to 96000,24 to 96000)) {
            val header=ByteArray(42)
            "fLaC".toByteArray().copyInto(header)
            header[7]=34
            ByteBuffer.wrap(header,18,8).putLong((hz.toLong() shl 44) or ((bits-1L) shl 36) or (hz*180L))
            val actual=SourceQuality.measured(AudioDetails("FLAC",hz,bits))
            assertEquals(if (bits>=24 && hz>48000) HIRES else LOSSLESS, actual)
            assertEquals(actual?.ordinal,SourceRoute.approximateRank(header,22000000L,180000L))
        }
        assertNull(SourceRoute.approximateRank(ByteArray(90),17227856L,180000L))
        assertEquals(HIGH,SourceQuality.measured(AudioDetails("AAC",44100,0,322000)))
    }
}
