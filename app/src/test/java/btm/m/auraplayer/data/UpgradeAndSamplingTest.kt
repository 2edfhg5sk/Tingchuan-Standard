package btm.m.auraplayer.data

import btm.m.auraplayer.playback.StreamInfo
import btm.m.auraplayer.playback.StreamQuality
import btm.m.auraplayer.lyrics.lyricFallback
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class UpgradeAndSamplingTest {
    private fun row(id: Long) = Song(id,"Track","Singer","Record",uri="aura://netease/$id",cloud=true)
    @Test fun neverTrustAnAdvertisedTierOverMeasuredAudio() {
        assertEquals(-1, DefaultUpgrade.rank(StreamInfo("hires","AAC",95000,44100)))
        assertEquals(2, DefaultUpgrade.rank(StreamInfo("lossless","MP3",320000,44100)))
        assertNull(DefaultUpgrade.rank(StreamInfo("standard","MP3",128000,44100,isTrial=true)))
        assertNull(DefaultUpgrade.rank(StreamInfo("dolby","AAC",320000,44100)))
        assertNull(DefaultUpgrade.rank(StreamInfo("","AAC",0,44100)))
    }
    @Test fun noLateralMovesOrUpgradesPastPreference() {
        for (target in StreamQuality.entries) {
            val max = if (target.ordinal < 5) target.ordinal else 3
            for (base in -1..4) for (choice in -1..4)
                assertEquals(choice > base && choice <= max, DefaultUpgrade.improves(base, choice, target))
        }
    }
    @Test fun useServerCursorAndStopOnStall() = runBlocking {
        val calls = mutableListOf<Int>()
        val (rows,complete) = favoritePages { offset ->
            calls.add(offset)
            if (offset == 0) CloudPage(listOf(row(1)),50,true)
            else CloudPage(listOf(row(1),row(2)),50,true)
        }
        assertFalse(complete)
        assertEquals(listOf(0,50),calls)
        assertEquals(listOf(1L,2L),rows.map { it.id })
    }
    @Test fun previewDoesNotEraseFullSampleOrResetCooldown() {
        val store = FavoriteSamples()
        store.bind(mapOf("netease" to "a"))
        store.put("netease","a",listOf(row(1),row(2)),100L)
        store.preview("netease","a",listOf(row(3)))
        assertEquals(3,store.all(null).size)
        assertTrue(store.due("netease",900100L))
        store.put("netease","a",emptyList(),900100L,false)
        assertEquals(3,store.all(null).size)
        assertFalse(store.due("netease",960099L))
        assertTrue(store.due("netease",960100L))
        store.bind(mapOf("netease" to "b"))
        store.preview("netease","a",listOf(row(8)))
        assertTrue(store.all(null).isEmpty())
    }
    @Test fun keepPerformanceNamesInLyrics() {
        val original = row(1).copy(title="歌曲（完整版）",artist="甲 & 乙")
        assertEquals("歌曲",lyricFallback(original)?.title)
        assertEquals("甲/乙",lyricFallback(original)?.artist)
        assertNull(lyricFallback(row(1).copy(title="歌曲 (Live)")))
    }
    @Test fun localLyricFallbackKeepsEditionAndNeverUsesAPath() {
        val track=row(1).copy(cloud=false,title="甲 - 候鸟 (Live)",artist="<unknown>",fileName="secret.mp3")
        assertEquals("候鸟 (Live)",lyricFallback(track)?.title)
        assertEquals("甲",lyricFallback(track)?.artist)
        assertNull(lyricFallback(track.copy(title="/private/name - 候鸟")))
        assertNull(lyricFallback(track.copy(artist="乙")))
        assertNull(lyricFallback(track.copy(cloud=true)))
    }
}
