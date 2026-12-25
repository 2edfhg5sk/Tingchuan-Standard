// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class AudioPrefixDurationTest {
    private fun check(ms: Long = 180000L) = requireNotNull(AudioPrefixDuration.forRead(AudioPrefixDuration.key("cloud:kw:45", ms), 0))
    private fun mp3(frames: Int, tag: Int = -1, mono: Boolean = false): ByteArray {
        val position = if (tag < 0) 0 else 10 + tag
        val b = ByteArray(48 + position)
        if (tag >= 0) {
            "ID3".toByteArray().copyInto(b)
            for (i in 6..9) b[i] = ((tag shr (7 * (9-i))) and 127).toByte()
        }
        b[position] = -1; b[position + 1] = -5; b[position + 2] = 0x10
        if (mono) b[position + 3] = -64
        val x = position + if (mono) 21 else 36
        (if (mono) "Info" else "Xing").toByteArray().copyInto(b, x)
        b[x+7] = 1
        ByteBuffer.wrap(b).putInt(x+8, frames)
        return b
    }
    private fun flac(seconds: Int): ByteArray = ByteArray(42).also {
        "fLaC".toByteArray().copyInto(it)
        it[7] = 34
        ByteBuffer.wrap(it).putLong(18, (44100L shl 44) or (15L shl 36) or (44100L * seconds))
    }
    @Test fun frameCountsSurviveArbitraryReadBoundaries() {
        for (n in listOf(1, 2, 7, 15, 32, 64, 3500, 4096)) for (tag in listOf(-1,0,33,1790,4038)) {
            val original = mp3(241, tag, n % 2 == 0)
            val b = ByteArray(11) + original
            val probe = check()
            val failure = assertThrows(PreviewAudio::class.java) {
                for (i in 11 until b.size step n) assertFalse(probe.inspect(b, i, minOf(n, b.size-i)))
            }
            assertEquals(6295L, failure.actualMs)
            assertEquals(180000L, failure.expectedMs)
            assertSame(failure, IllegalStateException(java.io.IOException(failure)).previewAudio())
        }
    }
    @Test fun streamInfoNeedsValidDeclaredSamples() {
        assertEquals(4000L, assertThrows(PreviewAudio::class.java) { check().inspect(flac(4),0,42) }.actualMs)
        for (v in listOf(0, 180, 230)) assertTrue(check().inspect(flac(v),0,42))
        assertTrue(check().inspect(flac(8).apply { this[7] = 1 },0,42))
    }
    @Test fun unknownPartialLargeOrLowBitrateIsNotAReasonToReject() {
        for (head in listOf(mp3(0), mp3(1), mp3(6889), mp3(5600), mp3(160, 4039), mp3(124, 0).apply { this[9] = -1 },
            mp3(155).apply { this[43] = 0 }, mp3(241).apply { this[2] = 12 }, ByteArray(300))) {
            assertTrue(check().inspect(head, 0, head.size))
        }
        val guard = check()
        assertFalse(guard.inspect(mp3(200), 0, 45))
        assertFalse(guard.inspect(byteArrayOf(), 0, 0))
        assertTrue(guard.inspect(byteArrayOf(), 0, -1))
    }
    @Test fun onlyKnownCloudDurationOnInitialRead() {
        val key = AudioPrefixDuration.key("cloud:13", 34000L)
        assertNotNull(AudioPrefixDuration.forRead(key,0))
        assertNull(AudioPrefixDuration.forRead(key, 52))
        assertNull(AudioPrefixDuration.forRead("tc-duration:34000:local:test", 0))
        assertNull(AudioPrefixDuration.forRead("other:34000:cloud:42", 0))
        assertNull(AudioPrefixDuration.key("local:13", 34000L))
        for (ms in listOf(-1L,0L,28000L,Long.MAX_VALUE)) assertNull(AudioPrefixDuration.key("cloud:13", ms))
    }
    @Test fun previewNeedsRecoveryAndAVerifiedReplacement() {
        assertTrue(shouldMatchPlayback(PlaybackFault.LENGTH,false,true,true,true,true,0))
        assertTrue(PlaybackFault.LENGTH.trackSpecific())
        assertFalse(canCommitCandidate(false,true,true,false))
    }
    @Test fun sameMediaUriNeedsTheSameEffectiveHeadersToBeADuplicate() {
        val row = Song(1,"a","b","c",uri="sample")
        fun signature(vararg pairs: Pair<String,String>) = FusionScript.routeDigest(row.copy(audioRequest=AudioRequestHeaders(mapOf(*pairs))))
        assertEquals(FusionScript.routeDigest(row), signature())
        assertEquals(signature("a" to "1", "b" to "2"), signature("B" to "2", "a" to "1"))
        assertNotEquals(signature("a" to "1"), signature("a" to "2"))
        assertNotEquals(signature("a" to "1"), signature())
    }
}
