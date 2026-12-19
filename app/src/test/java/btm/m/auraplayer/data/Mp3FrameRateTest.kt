package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class Mp3FrameRateTest {
    private fun frame(index: Int) = ByteArray(144000 * mapOf(7 to 96, 9 to 128, 11 to 192, 14 to 320).getValue(index) / 44100)
        .also { it[0] = -1; it[1] = -5; it[2] = (index shl 4).toByte() }

    private fun rate(bytes: ByteArray, ms: Long = 1045): Long? {
        val f = File.createTempFile("frame-check", ".mp3")
        try { f.writeBytes(bytes); return AudioQuality.measuredMp3Rate(f, ms) }
        finally { f.delete() }
    }
    private fun stream(i: Int, j: Int) = (1..20).fold(byteArrayOf()) { a, _ -> a + frame(i) + frame(j) }
    @Test fun variableFirstFrameIsNotTheAverage() {
        val actual = requireNotNull(rate(stream(7, 11)))
        assertTrue(actual in 143000L..145000L)
        assertTrue(AudioQuality.valid("128k","mp3",actual,0,1045,1045))
        assertFalse(AudioQuality.valid("320k","mp3",actual,0,1045,1045))
        assertEquals(actual,rate(stream(11,7)))
    }
    @Test fun tagsCannotInflateQuality() {
        val data = stream(7, 7)
        val tags = "ID3".toByteArray() + byteArrayOf(4,0,0,0,1,0,0) + ByteArray(16384)
        assertEquals(rate(data),rate(tags + data + "TAG".toByteArray() + ByteArray(125)))
        assertTrue(requireNotNull(rate(tags + data)) < 100000)
    }
    @Test fun invalidOrTruncatedFramesDoNotUpgrade() {
        assertNull(rate(stream(9,14).copyOf(5050)))
        assertNull(rate(stream(9,14), 60000))
        assertNull(rate(ByteArray(512)))
        assertNull(rate(stream(9,9).also { it[2] = -1 }))
    }
}
