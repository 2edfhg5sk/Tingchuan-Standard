package btm.m.auraplayer.data

import btm.m.auraplayer.playback.AudioDetails
import btm.m.auraplayer.playback.CloudQuality
import btm.m.auraplayer.playback.StreamQuality
import btm.m.auraplayer.playback.StreamQuality.*
import btm.m.auraplayer.ui.player.qualityDropdownItems
import org.junit.Assert.*
import org.junit.Test

class SourceQualityTest {
    @Test fun inFlightPreferenceAndCapStayBoundToTheOriginalRequest() {
        val first = SourceQuality.Automatic(STANDARD, null)
        val second = SourceQuality.Automatic(HIGH, null)
        val capped = SourceQuality.Automatic(HIGH, STANDARD)
        assertEquals(STANDARD, capped.target)
        assertEquals(HIGH, second.target)
        assertEquals(STANDARD, first.target)
        assertNotEquals(first.key, capped.key)
        assertNotEquals(second.key, capped.key)
        assertNotEquals(first.key, second.key)
        val hints = TierWindow<String>()
        val key = TierWindow.Key("song",64000L,"first",first.key)
        hints.remember(key, "128k", 20)
        assertNull(hints.hit(key.copy(level=second.key), 21))
        assertNull(hints.hit(key.copy(level=capped.key), 21))
        assertEquals("128k", hints.hit(key, 21))
    }

    @Test fun nearestAdvertisedTierIsNotAnExactHit() {
        assertTrue(SourceQuality.probeAlternative(HIRES,"320k",null,false))
        assertTrue(SourceQuality.probeAlternative(SURROUND,"flac",null,false))
        assertTrue(SourceQuality.probeAlternative(HIGHER,"high",null,false))
        assertFalse(SourceQuality.probeAlternative(HIGH,"high",null,false))
        assertFalse(SourceQuality.probeAlternative(STANDARD,"128k",null,false))
        assertTrue(SourceQuality.probeAlternative(HIGH,"320k",0,true))
        assertTrue(SourceQuality.probeGap(HIRES,3)<SourceQuality.probeGap(HIRES,0))
    }
    private fun lx(target: StreamQuality, vararg types: String) = SourceQuality.choices(target, false, types.toList(), null)
    @Test fun hiresFallsBackInOrder() {
        assertEquals(listOf("flac24bit", "flac", "320k", "128k"), lx(HIRES))
        assertEquals(listOf("flac", "320k", "128k"), lx(HIRES, "320k", "128k", "flac"))
        assertEquals(listOf("128k"), lx(HIRES, "128k", "unknown", "128k"))
    }
    @Test fun musicFreeUsesOwnVocabulary() {
        assertEquals(listOf("super", "high", "standard", "low"), SourceQuality.choices(HIRES,true,emptyList(),null))
        assertEquals(listOf("high", "standard"), SourceQuality.choices(HIRES,true,listOf("standard","high","flac"),null))
    }
    @Test fun otherTiersPreferNearbyFormats() {
        assertEquals("320k", lx(HIGHER).first())
        assertEquals("128k", lx(HIGHER,"flac","128k").first())
        assertEquals("flac", lx(HIGH,"128k","flac").first())
        assertEquals("320k", lx(STANDARD,"320k","flac").first())
        assertEquals("flac", lx(SURROUND).first())
    }
    @Test fun missingIntermediateTierUsesTheSameOrderForProbingAndPlayback() {
        val advertised = listOf(MusicQuality.K128, MusicQuality.K320, MusicQuality.FLAC)
        val order = musicSourceQualityFallbacks(MusicQuality.K192, advertised).filter { it in advertised }
        assertEquals(listOf(MusicQuality.K320, MusicQuality.K128, MusicQuality.FLAC), order)
        assertEquals(lx(HIGHER, "128k", "320k", "flac"), order.map { it.code })
        assertEquals(order.map { it.code }, AudioQuality.nearest("192k", advertised.map { it.code }))
        assertEquals(listOf("128k"), SourceQuality.choices(HIGHER, false, advertised.map { it.code }, HIGHER))
    }
    @Test fun noFallbackAboveMeteredCap() {
        assertEquals(listOf("128k"),SourceQuality.choices(HIRES,false,emptyList(),STANDARD))
        assertTrue(SourceQuality.choices(STANDARD,false,listOf("flac","320k"),STANDARD).isEmpty())
        assertEquals(listOf("standard","low"),SourceQuality.choices(HIGHER,true,emptyList(),HIGHER))
    }
    @Test fun stalePlatformTrialDoesNotDefineTemporaryStream() {
        val info=SourceQuality.stream(AudioDetails("FLAC",96000,24))
        assertFalse(info.isTrial)
        assertEquals("hires",info.level)
        assertEquals(96000,info.sampleRate)
        assertEquals(0,info.bitrate)
    }
    @Test fun losslessDoesNotProveHires() {
        assertEquals(LOSSLESS, SourceQuality.measured(AudioDetails("FLAC",44100,16)))
        assertEquals(LOSSLESS, SourceQuality.measured(AudioDetails("FLAC",48000,24)))
        assertEquals(LOSSLESS, SourceQuality.measured(AudioDetails("ALAC",96000,0)))
        assertEquals(HIRES, SourceQuality.measured(AudioDetails("ALAC",96000,24)))
    }
    @Test fun actualLossyTierNotRequest() {
        assertEquals(STANDARD, SourceQuality.measured(AudioDetails("MP3",48000,bitrate=128000)))
        assertEquals(HIGHER, SourceQuality.measured(AudioDetails("AAC",44100,bitrate=192000)))
        assertEquals(HIGH, SourceQuality.measured(AudioDetails("MP3",44100,bitrate=320000)))
        assertNull(SourceQuality.measured(AudioDetails("AAC",44100,bitrate=64000)))
        assertNull(SourceQuality.measured(AudioDetails("PCM",192000,32)))
    }
    @Test fun missingInformationNeverChecksRequestedTier() {
        assertNull(SourceQuality.measured(AudioDetails("MP3")))
        val menu=qualityDropdownItems(StreamQuality.entries.map { CloudQuality(it,AudioDetails()) },null,{ it.quality.level }) {}
        assertFalse(menu.any { it.selected })
        assertEquals("音质待确认",SourceQuality.detail(AudioDetails()))
    }
    @Test fun smallAacIsNotAnInferredStandardOrHiresTier() {
        val audio = AudioDetails("AAC", 44100, bitrate = 95000)
        assertNull(SourceQuality.measured(audio))
        assertEquals("AAC · 44.1\u00a0kHz · 95\u00a0kb/s", SourceQuality.specs(audio))
        assertEquals("AAC · 95\u00a0kb/s", SourceQuality.badge(audio, null))
    }

    @Test fun compactDetailsPreservePrecisionAndNeverInventUnknownFields() {
        assertEquals("FLAC · 24\u00a0bit · 96\u00a0kHz", SourceQuality.specs(AudioDetails("FLAC", 96000, 24)))
        assertEquals("22.05\u00a0kHz", SourceQuality.specs(AudioDetails(sampleRate = 22050)))
        assertEquals("320\u00a0kb/s", SourceQuality.rate(319999))
        assertEquals("", SourceQuality.specs(AudioDetails("", -1, -1, -1)))
        assertEquals("标准 · 128\u00a0kb/s", SourceQuality.badge(AudioDetails("MP3", bitrate = 128000), "标准"))
    }
}
