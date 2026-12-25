// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import org.junit.Assert.*
import org.junit.Test
import btm.m.auraplayer.data.IntroTiming

class IntroMotionTest {
    @Test fun startupPolicyIsIndependentOfThemeAndPreset() {
        for (bits in 0 until 32) {
            fun bit(index: Int) = bits and (1 shl index) != 0
            val actual = shouldStartIntro(bit(0), bit(1), bit(2), bit(3), bit(4))
            val blocked = bit(2) || !bit(3) || !bit(4) || (bit(0) && !bit(1))
            assertEquals("mask=$bits", !blocked, actual)
        }
    }

    @Test fun startAndEndMatchNativeScreensExactly() = with(IntroMotion) {
        assertEquals(1f, mark(0f), 0f)
        assertEquals(0f, material(0f), 0f)
        assertEquals(0f, title(0f), 0f)
        assertEquals(0f, reveal(0f), 0f)
        assertEquals(0f, mark(1f) + material(1f) + caption(1f) + undocked(1f), 0f)
        assertEquals(1f, title(1f), 0f)
        assertEquals(1f, travel(1f), 0f)
        assertEquals(1f, rise(1f), 0f)
        assertEquals(1f, reveal(1f), 0f)
        for (ms in listOf(500, 3500, 30_000)) {
            assertEquals(0f, customOpacity(1f, ms), 0f)
            assertEquals(1f, customOpacity(0.7f, ms), 0f)
        }
        assertTrue(IntroTiming.NATIVE_MS < IntroTiming.defaultMs(IntroTiming.INK))
    }

    @Test fun noEmptyFramesOrOverbrightChannels() = with(IntroMotion) {
        for (index in 0..1000) {
            val t = index / 1000f
            listOf(mark(t), unfold(t), material(t), title(t), caption(t), travel(t), reveal(t),
                rise(t), undocked(t), fold(t), customOpacity(t, 5000)).forEach { assertTrue(it in 0f..1f) }
            assertTrue("empty frame at $t", mark(t) + material(t) + title(t) * undocked(t) + reveal(t) > .55f)
        }
    }

    @Test fun titleCannotBounceOrOvershootAtAnyRefreshRate() = with(IntroMotion) {
        for (hz in listOf(15, 24, 30, 60, 90, 120, 144, 165)) {
            val frames = IntroTiming.NATIVE_MS * hz / 1000
            var previous = 0f
            repeat(frames + 1) { i ->
                val u = travel(i.toFloat() / frames)
                assertTrue("$hz Hz, $i", u >= previous - .000001f && u <= 1f)
                previous = u
            }
            assertEquals(1f, previous, 0f)
        }
    }
    @Test fun timeAndWelcomeHandoffRemainStableOnSlowDisplays() = with(IntroMotion) {
        for(ms in listOf(500,2640,3740,30000)) {
            assertEquals(0f,clock(-1,ms),0f)
            assertEquals(.5f,clock(ms*500000L,ms),.000001f)
            assertEquals(1f,clock(ms*1000000L+17_000_000L,ms),0f)
        }
        assertEquals(1f,welcomeHero(.5f),0f)
        for(i in 68..84) assertEquals(0f,welcomeHero(i/100f)+welcomeLabel(i/100f),0f)
        assertEquals(1f,welcomeLabel(1f),0f)
    }
}
