package btm.m.auraplayer.playback

import org.junit.Assert.*
import org.junit.Test

class DlnaClockTest {
    @Test fun handoffDoesNotAdvanceUntilReceiverAcceptsPlay() {
        val pending = DlnaClock(0L, 1000L, true, preparing = true)
        assertTrue(pending.playing)
        assertEquals(0L, pending.at(1329L))
        assertEquals(0L, pending.at(9000L))
        val running = DlnaClock(0L, 9000L, true)
        assertEquals(95L, running.at(9095L))
    }

    @Test fun recordingWithIntegerSamplesNeverReverses() {
        var clock = DlnaClock(26_000, 1233, true)
        for ((at, ms) in listOf(2754L to 28000L, 4316L to 29000L, 5822L to 31000L)) {
            val before = clock.at(at)
            clock = clock.sample(ms, at, true)
            assertTrue(clock.at(at) >= before)
            assertTrue(clock.at(at + 100) - clock.at(at) in 85..115)
            assertTrue(kotlin.math.abs(clock.at(at) - ms) <= 1000)
        }
    }
    @Test fun pauseFreezesAndExplicitSeekCanGoBack() {
        val paused = DlnaClock(25000, 200, true).sample(26000, 1720, false)
        assertEquals(26520L, paused.at(10000))
        val seek = DlnaClock(5000, 10000, false)
        assertEquals(5000L, seek.at(20000))
        assertEquals(6000L, seek.sample(5000, 20000, true).at(21000))
    }
    @Test fun receiverSeekResetsButJitterIsSlewed() {
        val clock = DlnaClock(10000, 0, true)
        assertEquals(2000L, clock.sample(2000, 1500, true).at(1500))
        val delayed = clock.sample(10000, 1600, true)
        assertEquals(11600L, delayed.at(1600))
        assertTrue(delayed.at(2600) in 12450..12599)
        assertEquals(16000L, delayed.at(6600))
    }
    @Test fun invalidSamplesAndStalePollsAreBounded() {
        val clock = DlnaClock(1000, 100, true)
        assertEquals(2500L, clock.sample(-1,1600,true).at(1600))
        assertEquals(4500L, clock.at(6100, 4500))
        assertEquals(1000L, clock.at(50))
    }
}
