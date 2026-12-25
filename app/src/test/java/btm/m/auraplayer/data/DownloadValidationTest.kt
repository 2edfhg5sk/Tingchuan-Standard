package btm.m.auraplayer.data

import btm.m.auraplayer.download.platformDownloadTier
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadValidationTest {
    @get:Rule val folder = TemporaryFolder()
    private fun mp3(n: Int) = ByteArray(417 * n).apply {
        repeat(n) { val p = 417 * it; this[p] = -1; this[p+1] = -5; this[p+2] = 0x90.toByte() }
    }
    @Test fun interruptedLastFrameCannotFallBackToMetadataRate() {
        val song = folder.newFile()
        song.writeBytes(mp3(40).copyOf(40*417-87))
        assertThrows(SourceFailure::class.java) { AudioQuality.measuredMp3Rate(song,1045,true) }
    }
    @Test fun knownFramesOverrideStaleDurationHints() {
        val song = folder.newFile()
        song.writeBytes(mp3(40))
        var duration=0L
        val actual=AudioQuality.measuredMp3Rate(song, 120000L, true) { duration=it }
        assertEquals(1044L,duration)
        assertNotNull(AudioQuality.fileIssue("128k","mp3",actual!!,0,120000L,duration,false))
    }
    @Test fun platformDownloadsUseActualFileQuality() {
        for (level in listOf("higher", "exhigh", "lossless", "hires")) {
            assertNotNull(AudioQuality.fileIssue(platformDownloadTier(level),"mp3",128000,0,12000,12000,false))
        }
        assertNull(AudioQuality.fileIssue(platformDownloadTier("standard"),"mp3",128000,0,12000,12000,false))
        assertNull(AudioQuality.fileIssue(platformDownloadTier("lossless"),"flac",0,16,12000,12000,false))
        assertNotNull(AudioQuality.fileIssue(platformDownloadTier("hires"),"flac",0,16,12000,12000,false))
    }
}

