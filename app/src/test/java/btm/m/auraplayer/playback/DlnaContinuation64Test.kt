package btm.m.auraplayer.playback

import org.junit.Assert.*
import org.junit.Test

class DlnaContinuation64Test {
    @Test fun honorsRepeatShuffleAndEndWithoutGuessingTheNextIndex() {
        assertEquals(19,nextCastSlot(LIST_LOOP,18,19,true))
        assertEquals(0,nextCastSlot(LIST_LOOP,198,0,true))
        assertEquals(19,nextCastSlot(TRACK_LOOP,19,20,true))
        assertEquals(51,nextCastSlot(SHUFFLE,19,51,true))
        assertNull(nextCastSlot(SEQUENTIAL,198,-1,true))
        assertNull(nextCastSlot(LIST_LOOP,19,20,false))
        assertNull(nextCastSlot(TRACK_LOOP,-1,0,true))
    }
    @Test fun screenGapIsNotAPlaybackFailureOrAReasonToRestartAStoppedSpeaker() {
        val guard = DlnaContinuation()
        guard.gap(90000,70092)
        fun check(state: String, owned: Boolean = true, active: Boolean = true) =
            guard.recover(91_500, state, owned, active, 70_092, 40_000, 140_000, 70_000)
        repeat(5) {
            assertFalse(check("PAUSED_PLAYBACK"))
            assertFalse(check("STOPPED"))
            assertFalse(check("PLAYING", owned = false))
            assertFalse(check("PLAYING", active = false))
        }
        assertTrue(finishedRemotely(140000,40000,140000))
        assertFalse(check("PLAYING"))
        assertFalse(check("PLAYING"))
        assertTrue(check("PLAYING"))
        repeat(4) { assertFalse(check("PLAYING")) }
    }
    @Test fun seekAndRecoveryAreBoundToRealSamplesAndTheSameSlot() {
        val guard = DlnaContinuation()
        guard.gap(90000,70092)
        guard.reset()
        repeat(4) { assertFalse(guard.recover(91000,"PLAYING",true,true,12000,10000,140000,10000)) }
        assertEquals(40000L,castResumeAt(140000,0,40000))
        assertEquals(15000L,castResumeAt(140000,15000,40000))
        assertNull(CastInterruption(2,"track",15000L).forItem(3,"track",false))
        assertEquals("audio/flac",localCastMime("audio/x-flac",null))
        assertEquals("audio/mpeg",localCastMime(null,"example.MP3"))
        assertNull(localCastMime("video/mp4","clip.mp3"))
        assertNull(localCastMime(null,"4423"))
    }
}
