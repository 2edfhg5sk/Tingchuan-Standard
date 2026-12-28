// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import org.junit.Assert.*
import org.junit.Test

class SessionSeek80Test {
    private val guard = SessionSeekContinuity()
    private fun playing() = guard.hold(0, "A", 3, true, true, false, false)
    private fun seek(at: Long = 0L) = guard.hold(at, "A", 3, true, false, true, true)

    @Test fun traceFromSpeakerPlayback() {
        for (ms in listOf(44L,105L,79L,62L,53L,39L,53L,79L,56L)) {
            assertFalse(playing())
            assertTrue(seek())
            assertTrue(guard.hold(ms-1, "A", 3, true, false, true, false))
            assertFalse(guard.hold(ms, "A", 3, true, true, false, false))
            assertEquals(0L,guard.expiresAt)
        }
    }

    @Test fun neverExtendsStall() {
        playing(); assertTrue(seek(100))
        assertTrue(seek(339)); assertEquals(340L,guard.expiresAt)
        assertFalse(seek(340)); assertFalse(seek(341))
    }

    @Test fun startsAndNetworkRebuffersAreReal() {
        assertFalse(seek()); playing()
        assertFalse(guard.hold(1,"A",3,true,false,true,false))
        assertFalse(seek(2))
    }

    @Test fun transitionsAndDuplicateEntriesHaveSeparateSlots() {
        playing(); assertFalse(guard.hold(1,"B",3,true,false,true,true))
        playing(); assertFalse(guard.hold(1,"A",4,true,false,true,true))
    }

    @Test fun pauseErrorSuppressionAndCastInvalidateImmediately() {
        playing(); assertTrue(seek())
        assertFalse(guard.hold(1,"A",3,false,false,true,true)); assertFalse(seek(2))
        playing(); assertTrue(seek()); assertFalse(guard.hold(1,"A",3,true,false,false,false))
        assertEquals(0L,guard.expiresAt)
    }
}
