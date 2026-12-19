// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MvUxTest {
    private fun video(qualities: List<MvQuality>) = MusicVideo(
        provider = "qq",
        id = "vid",
        title = "晴天",
        qualities = qualities,
    )

    @Test
    fun fallbackPicksNextLowerRendition() {
        val v = video(listOf(
            MvQuality("1080P", "https://cdn.example/1080.mp4", 1080),
            MvQuality("720P", "https://cdn.example/720.mp4", 720),
            MvQuality("480P", "https://cdn.example/480.mp4", 480),
        ))
        assertEquals("720P", nextLowerMvQuality(v, "https://cdn.example/1080.mp4")?.label)
        assertEquals("480P", nextLowerMvQuality(v, "https://cdn.example/720.mp4")?.label)
        assertNull(nextLowerMvQuality(v, "https://cdn.example/480.mp4"))
        assertNull(nextLowerMvQuality(v, "https://cdn.example/unknown.mp4"))
    }

    @Test
    fun sessionSnapshotDefaultsToAutoPlayAndZeroPosition() {
        val s = MvSessionSnapshot(
            routeKey = "cloud:qq:1",
            video = video(listOf(MvQuality("720P", "https://cdn.example/720.mp4", 720))),
        )
        assertEquals("cloud:qq:1", s.routeKey)
        assertEquals(0L, s.positionMs)
        assertTrue(s.wasPlaying)
        assertNull(s.selectedQuality)
    }
}
