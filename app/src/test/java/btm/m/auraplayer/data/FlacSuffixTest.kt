package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class FlacSuffixTest {
    private val header = byteArrayOf(2, 0, 3, 127, 61)
    private fun candidate(bytes: ByteArray) = unknownBinarySuffix(header + bytes, header.size)
    @Test fun rejectEmptyOrUnboundedChanges() {
        assertFalse(candidate(byteArrayOf()))
        assertFalse(candidate(ByteArray(10)))
        assertFalse(candidate("legitimate text".toByteArray()))
        assertFalse(candidate("附加信息".toByteArray()))
        assertFalse(candidate(ByteArray(65537) { 3 }))
        assertFalse(unknownBinarySuffix(header, -1))
    }
    @Test fun keepStandardTagsAndPossibleExtraAudio() {
        assertFalse(candidate("TAG".toByteArray() + ByteArray(125)))
        assertFalse(candidate("ID3".toByteArray() + ByteArray(29)))
        assertFalse(candidate(byteArrayOf(4, 0) + "APETAGEX".toByteArray() + ByteArray(24)))
        assertFalse(candidate(byteArrayOf(4, 0) + "LYRICS200".toByteArray()))
        assertFalse(candidate(byteArrayOf(0, -1, -8, 2)))
        assertFalse(candidate("fLaC".toByteArray() + ByteArray(11)))
    }
    @Test fun classifyOnlyBytesBeyondFrame() {
        for (n in listOf(8, 19, 31, 4103, 65536)) {
            val suffix = ByteArray(n) { if (it % 5 == 0) 0 else 65 }
            assertTrue(candidate(suffix))
        }
    }
}
