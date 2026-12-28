package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

class SearchPaging64Test {
    private val song = Song(1,"Test","Artist","Album",uri="aura://netease/1",cloud=true)
    @Test fun aPartialTimeoutCanResumeTheMissingProviderOnceWithoutRewindingOthers() {
        val ids = listOf("netease", "qq", KG, KW)
        val offsets = mapOf("netease" to 50,"qq" to 1,KG to 30, KW to 60)
        val pages = listOf(CloudPage(listOf(song), 100, true), null, CloudPage(listOf(song),60,false),CloudPage(listOf(song),60,true))
        assertEquals(mapOf("netease" to 100,"qq" to 1), nextMixOffsets(ids, offsets, pages))
        assertEquals(mapOf("netease" to 100), nextMixOffsets(ids, offsets, pages, setOf("qq")))
    }
    @Test fun emptyLyricsPageCanLeadToAHitAndNeverSpins() = runBlocking {
        val calls = mutableListOf<Int>()
        val page = advanceSearchPage(0) { offset ->
            calls.add(offset)
            CloudPage(if (offset == 1) listOf(MusicSearchHit(song.id,SearchCategory.LYRICS,"Test","Artist",song=song)) else emptyList(), offset+1, true)
        }
        assertEquals(1,page.items.size)
        assertEquals(listOf(0,1), calls)
        assertEquals(3,advanceSearchPage(0) { CloudPage(emptyList(),it+1,true) }.nextOffset)
        assertFalse(advanceSearchPage(2) { CloudPage(emptyList(),it,true) }.hasMore)
    }
    @Test fun transientEmptyTerminalPageIsRetriedBeforeNoResults() = runBlocking {
        var calls = 0
        val page = advanceSearchPage(0) {
            calls++
            if (calls == 1) CloudPage(emptyList(), 0, false)
            else CloudPage(listOf(MusicSearchHit(song.id,SearchCategory.SONG,"recovered","Artist",song=song)), 1, false)
        }
        assertEquals(2, calls)
        assertEquals("recovered", page.items.single().title)
        assertFalse(page.hasMore)
    }
    @Test fun groupRowsAreExtendedWithoutLosingLaterTracksOrDuplicatingResults() {
        val another = song.copy(id=2,title="Test 2", uri="aura://netease/2")
        for (category in listOf(SearchCategory.ALBUM,SearchCategory.ARTIST)) {
            val a = mergedHits(listOf("netease"),listOf(listOf(song)),category).items
            val b = mergedHits(listOf("netease"),listOf(listOf(song,another)),category).items
            val result = combineSearchHits(a, b).single()
            assertEquals(listOf(song,another),result.group)
            assertTrue(result.subtitle.contains("2 首"))
        }
    }
    @Test fun shortAndPartiallyFilteredPagesRespectTheTotal() {
        assertTrue(searchWindowHasMore(23,30,30,43))
        assertFalse(searchWindowHasMore(0,30,30,43))
        assertFalse(searchWindowHasMore(18,60,30,50))
        assertFalse(searchWindowHasMore(30,30,30,55,false))
        assertTrue(searchWindowHasMore(30,30,30,null))
    }
}
