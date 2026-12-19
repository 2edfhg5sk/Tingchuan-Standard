// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MvAvailabilityTest {
    private fun cloudSong(key: String, provider: String, id: Long = 1L) = Song(
        id = id,
        title = "title",
        artist = "artist",
        album = "album",
        uri = "https://example.com/$key.mp3",
        provider = provider,
        cloud = true,
    )

    @Test
    fun cacheStoresOnlyDefinitiveAnswers() {
        val cache = MvAvailabilityCache()
        cache.put("a", MvAvailability.CHECKING)
        cache.put("b", MvAvailability.UNKNOWN)
        assertNull(cache.peek("a"))
        assertNull(cache.peek("b"))
        cache.put("c", MvAvailability.AVAILABLE)
        cache.put("d", MvAvailability.UNAVAILABLE)
        assertEquals(MvAvailability.AVAILABLE, cache.peek("c"))
        assertEquals(MvAvailability.UNAVAILABLE, cache.peek("d"))
        assertEquals(2, cache.size)
    }

    @Test
    fun cacheEvictsLeastRecentlyUsedBeyondLimit() {
        val cache = MvAvailabilityCache(limit = 3)
        cache.put("a", MvAvailability.AVAILABLE)
        cache.put("b", MvAvailability.AVAILABLE)
        cache.put("c", MvAvailability.AVAILABLE)
        assertEquals(MvAvailability.AVAILABLE, cache.peek("a"))
        cache.put("d", MvAvailability.UNAVAILABLE)
        assertNull(cache.peek("b"))
        assertEquals(MvAvailability.AVAILABLE, cache.peek("a"))
        assertEquals(MvAvailability.AVAILABLE, cache.peek("c"))
        assertEquals(MvAvailability.UNAVAILABLE, cache.peek("d"))
        assertEquals(3, cache.size)
    }

    @Test
    fun badgeStateRejectsMissingAndUnsupportedSongs() {
        assertEquals(MvAvailability.UNAVAILABLE, mvBadgeState(null, MvAvailability.AVAILABLE))
        val local = Song(id = 0L, title = "t", artist = "a", album = "b", uri = "file:///x.mp3", cloud = false)
        assertEquals(MvAvailability.UNAVAILABLE, mvBadgeState(local, MvAvailability.AVAILABLE))
        val unsupported = cloudSong("unsupported", "apple")
        assertEquals(MvAvailability.UNAVAILABLE, mvBadgeState(unsupported, MvAvailability.AVAILABLE))
    }

    @Test
    fun badgeStateShowsBadgeForSixSupportedPlatforms() {
        val providers = listOf("qq", "", "netease", "kugou", "kuwo", "bodian", "qishui")
        providers.forEach { provider ->
            val song = cloudSong("k-$provider", provider)
            assertEquals(provider, MvAvailability.CHECKING, mvBadgeState(song, null))
            assertEquals(provider, MvAvailability.AVAILABLE, mvBadgeState(song, MvAvailability.AVAILABLE))
            assertEquals(provider, MvAvailability.UNAVAILABLE, mvBadgeState(song, MvAvailability.UNAVAILABLE))
        }
    }

    @Test
    fun probeResultMappingKeepsFailuresRetryable() {
        val video = MusicVideo(provider = "qq", id = "mid", title = "t")
        assertEquals(MvAvailability.AVAILABLE, mvAvailabilityOf(MvResult.Ready(video)))
        assertEquals(MvAvailability.UNAVAILABLE, mvAvailabilityOf(MvResult.Unsupported))
        assertEquals(MvAvailability.UNKNOWN, mvAvailabilityOf(MvResult.Failed("HTTP 500")))
    }
}
