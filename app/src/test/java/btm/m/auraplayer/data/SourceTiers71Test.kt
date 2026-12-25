package btm.m.auraplayer.data

import btm.m.auraplayer.playback.AudioDetails
import btm.m.auraplayer.playback.StreamQuality
import btm.m.auraplayer.playback.StreamQuality.*
import org.junit.Assert.*
import org.junit.Test

class SourceTiers71Test {
    @Test fun allDeclaredSourceOnlyMenuRowsCanActuallyReachTheirAdvertisedRequest() {
        for(code in MusicQuality.entries) {
            val level=PlaybackSelection.level(code)
            val extra=code==MusicQuality.FLAC24BIT
            val rows=PlaybackSelection.menu(emptyList(),if(extra) emptyList() else listOf(level),null,extra)
            val row=rows.single { it.sourceOption }
            val request=if(row.require24Bit) MusicQuality.FLAC24BIT else requireNotNull(PlaybackSelection.sourceTier(row.quality))
            assertEquals(code.code,listOf(code),PlaybackSelection.candidates(request,listOf(code),true,false,null))
        }
    }
    @Test fun losslessPlaybackCanUseDeclaredWavOrApeButDownloadsKeepExactFormat() {
        val declared=listOf(MusicQuality.WAV,MusicQuality.APE,MusicQuality.FLAC,MusicQuality.K320)
        val candidates=PlaybackSelection.candidates(MusicQuality.FLAC,declared,true,false,null)
        assertEquals(MusicQuality.FLAC,candidates.first())
        assertEquals(setOf(MusicQuality.WAV,MusicQuality.APE,MusicQuality.FLAC),candidates.toSet())
        assertFalse(AudioQuality.sameTier("ape","flac"))
        assertFalse(AudioQuality.sameTier("wav","flac"))
        assertTrue(PlaybackSelection.candidates(MusicQuality.FLAC,declared,true,false,2).isEmpty())
    }
    @Test fun aDeclaredUpperTierIsConsideredWhenThePreferredAndLowerTiersMiss() {
        assertEquals(listOf(HIGH,STANDARD,LOSSLESS,HIRES),ListeningGoal.QUALITY.passes(HIGH,setOf(0,2,3,4)))
        assertEquals(listOf(HIGH,STANDARD),ListeningGoal.QUALITY.passes(HIGH,setOf(0,2,3,4),HIGH))
        assertEquals(listOf(HIGH),ListeningGoal.EXACT.passes(HIGH,setOf(0,2,3,4)))
        assertEquals(listOf(HIGH),ListeningGoal.SPEED.passes(HIGH,setOf(0,2,3,4)))
        assertFalse(ListeningGoal.QUALITY.passes(HIGH,setOf(2,6,7,9)).any { it>HIRES })
    }
    @Test fun losslessMeasurementsRequireActualAudioEvidence() {
        assertEquals(LOSSLESS,SourceQuality.measured(AudioDetails("PCM",44100,16)))
        assertEquals(HIRES,SourceQuality.measured(AudioDetails("PCM",96000,24)))
        assertNull(SourceQuality.measured(AudioDetails("PCM",44100,8)))
        assertNull(SourceQuality.measured(AudioDetails("PCM")))
        assertEquals(LOSSLESS,SourceQuality.measured(AudioDetails("APE",44100,16)))
    }
    @Test fun failedMasterCanUseSameFlacThatManualSelectionFound() {
        val available=listOf(MusicQuality.MASTER,MusicQuality.FLAC24BIT,MusicQuality.FLAC,MusicQuality.K320)
        val attempts=mutableListOf<String>()
        val passes=PlaybackSelection.passes(MASTER,0,false,false,ListeningGoal.QUALITY,null)
        assertEquals(listOf(MASTER,HIRES,LOSSLESS),passes)
        val selected=passes.firstNotNullOfOrNull { tier ->
            PlaybackSelection.playbackCodes(PlaybackSelection.sourceTier(tier)!!,available,true,false,null,true).firstOrNull { code ->
                attempts+=code.code
                val sample=when(code) {
                    MusicQuality.MASTER -> AudioDetails("PCM",48000)
                    MusicQuality.FLAC24BIT -> AudioDetails("AAC",44100,0,321000)
                    MusicQuality.FLAC -> AudioDetails("FLAC",44100,16)
                    else -> AudioDetails()
                }
                val rank=SourceQuality.measured(sample)?.ordinal
                PlaybackSelection.confirmedPass(tier,rank) && PlaybackSelection.accepts(MASTER,rank,0,false,false,false,null)
            }
        }
        assertEquals(MusicQuality.FLAC,selected)
        assertEquals(listOf("master","flac24bit","flac"),attempts)
        assertEquals(listOf(MASTER),PlaybackSelection.passes(MASTER,0,true,false,ListeningGoal.QUALITY,null))
        assertEquals(listOf(MASTER),PlaybackSelection.passes(MASTER,0,false,false,ListeningGoal.EXACT,null))
        assertTrue(PlaybackSelection.passes(MASTER,0,false,false,ListeningGoal.QUALITY,HIGH).isEmpty())
    }
    @Test fun firstPlayAndPreloadKeepTheSameLosslessPassesAfterMaster() {
        val ranks=setOf(0,2,3,4,9)
        assertEquals(listOf(MASTER,HIRES,LOSSLESS,HIGH,STANDARD),ListeningGoal.QUALITY.passes(MASTER,ranks))
        assertEquals(listOf(MASTER,HIRES,LOSSLESS),ListeningGoal.QUALITY.passes(MASTER).take(3))
        assertEquals(listOf(LOSSLESS,HIRES,HIGH,STANDARD),ListeningGoal.QUALITY.passes(LOSSLESS,ranks))
        assertEquals(listOf(LOSSLESS,HIGH,STANDARD),ListeningGoal.QUALITY.passes(LOSSLESS,ranks,LOSSLESS))
        val hi=listOf(MusicQuality.HIRES)
        assertEquals(hi,PlaybackSelection.playbackCodes(MusicQuality.FLAC,hi,true,false,null,true))
        assertTrue(PlaybackSelection.playbackCodes(MusicQuality.FLAC,hi,true,false,3,true).isEmpty())
    }
    @Test fun ordinaryLosslessExhausts24BitBeforeFallingBackToLossy() {
        for (base in 0..2) {
            val order=PlaybackSelection.passes(LOSSLESS,base,false,false,ListeningGoal.QUALITY,null)
            val offered=listOf(MusicQuality.FLAC,MusicQuality.FLAC24BIT,MusicQuality.HIRES,MusicQuality.K320)
            val candidates=order.flatMap { tier ->
                PlaybackSelection.playbackCodes(PlaybackSelection.sourceTier(tier)!!,offered,true,false,null,true)
            }
            assertEquals(offered.take(3),candidates.take(3))
            assertEquals(candidates.distinct(),candidates)
            assertEquals(listOf(LOSSLESS,HIGH),PlaybackSelection.requestPasses(LOSSLESS,listOf(LOSSLESS,HIRES,HIGH)))
            assertTrue(PlaybackSelection.accepts(LOSSLESS,HIRES.ordinal,base,false,false,false,null))
            assertFalse(HIRES in PlaybackSelection.passes(LOSSLESS,base,false,false,ListeningGoal.QUALITY,LOSSLESS))
        }
        assertEquals(listOf(LOSSLESS),PlaybackSelection.passes(LOSSLESS,0,true,false,ListeningGoal.QUALITY,null))
        assertTrue(PlaybackSelection.encodingWindow(4600L,2) in 1000L..3000L)
        assertEquals(510L,PlaybackSelection.encodingWindow(510L,3))
        assertEquals(4000L,PlaybackSelection.encodingWindow(4000L,1))
    }
    @Test fun actual24Bit44100IsAnEligibleLosslessFallback() {
        val options=listOf(MusicQuality.FLAC24BIT)
        assertEquals(options,PlaybackSelection.playbackCodes(MusicQuality.FLAC,options,true,false,null,true))
        assertTrue(PlaybackSelection.playbackCodes(MusicQuality.FLAC,options,true,false,3,true).isEmpty())
        assertEquals(LOSSLESS,SourceQuality.measured(AudioDetails("FLAC",44100,24)))
    }
}
