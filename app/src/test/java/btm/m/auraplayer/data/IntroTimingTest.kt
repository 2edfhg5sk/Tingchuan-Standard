// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class IntroTimingTest {
    @Test fun upgradeKeepsDefaultLengths() {
        val a = Appearance()
        assertEquals(listOf(2280, 2280, 2280, 5000, 3200), a.introDurationsMs)
        assertEquals(2280, a.copy(introDurationsMs = emptyList()).introTime(2))
        assertEquals(5000, a.copy(introDurationsMs = listOf(0, -1, 90_000, -1)).introTime(3))
        assertEquals(5, (0..4).map(IntroTiming::key).toSet().size)
    }

    @Test fun inkDoesNotReplaceExistingCustomAnimation() {
        val choices = IntroTiming.choices(true)
        assertEquals(listOf(0, 1, 2, 4, 3), choices.map { it.first })
        assertEquals(4, IntroTiming.choices(false).last().first)
        val ink = Appearance(introStyle = 4).withIntroTime(4, 4270).withMotion(5, "")
        assertEquals(4, ink.introStyle)
        assertEquals(4270, ink.introTime(4))
    }

    @Test fun independentDurationsSurviveImportAndRemoval() {
        val first = Appearance().withIntroTime(0, 1520).withIntroTime(1, 2860).withIntroTime(3, 10_500)
        val custom = first.withMotion(5, "a".repeat(32) + ".mp4")
        assertEquals(3, custom.introStyle)
        assertEquals(10_500, custom.introTime(custom.introStyle))
        val removed = custom.withMotion(5, "")
        assertEquals(listOf(1520, 2860, 2280, 10_500, 3200), removed.introDurationsMs)
        assertEquals(removed, removed.withIntroTime(5, 5500))
        assertEquals(1520, removed.introTime(removed.introStyle))
    }

    @Test fun decimalsAndBoundsDoNotTruncate() {
        assertEquals(500, IntroTiming.fromSeconds(.1f))
        assertEquals(1920, IntroTiming.fromSeconds(1.92f))
        assertEquals(2730, IntroTiming.fromSeconds(2.726f))
        assertEquals(30_000, IntroTiming.fromSeconds(32f))
        assertEquals("0.5 秒", IntroTiming.display(500))
        assertEquals("1.92 秒", IntroTiming.display(1920))
        assertEquals("30 秒", IntroTiming.display(30_000))
    }
}
