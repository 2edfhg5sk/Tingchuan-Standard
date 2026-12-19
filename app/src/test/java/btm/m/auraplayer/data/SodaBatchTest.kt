// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SodaBatchTest {
    private fun song(n: Int): Song {
        val id = 10000000000L + n
        return Song(id, "song", "artist", "album", uri = "aura://catalog/qishui/$id", provider = QS, cloud = true)
    }
    private fun page(vararg ids: Int, more: Boolean = true) =
        SodaFeedPage(ids.map(::song), more, "", 0, "")

    @Test fun skipsOneDuplicateBatchAndPreservesServerOrder() = runBlocking {
        val calls = mutableListOf<Int>()
        val result = nextSodaBatch(1, setOf(song(1).key)) { _, count ->
            calls.add(count)
            if (count == 2) page(1) else page(3, 1, 2, 3)
        }
        assertEquals(listOf(2, 3), calls)
        assertEquals(listOf(song(3), song(2)), result.items)
        assertEquals(3, result.nextOffset)
        assertTrue(result.hasMore)
    }
    @Test fun stopsWhenServerSignalsEnd() = runBlocking {
        val result = nextSodaBatch(3, emptySet()) { _, count ->
            assertEquals(4, count)
            page(more = false)
        }
        assertFalse(result.hasMore)
    }
    @Test fun repeatedEmptyBatchesAreBounded() = runBlocking {
        var calls = 0
        val result = nextSodaBatch(0, emptySet()) { _, _ -> calls++; page() }
        assertEquals(2, calls)
        assertFalse(result.hasMore)
    }
    @Test fun boundedRecentWindowStillFiltersOlderDuplicates() = runBlocking {
        val seen = (1..36).mapTo(linkedSetOf()) { song(it).key }
        val result = nextSodaBatch(6, seen) { ids, _ ->
            assertEquals((7..36).map { song(it).id.toString() }, ids)
            page(1, 37, more = false)
        }
        assertEquals(listOf(song(37)), result.items)
        assertFalse(result.hasMore)
    }
    @Test(expected = IllegalStateException::class)
    fun serverFailureDoesNotBecomeACompletedQueue() {
        runBlocking { nextSodaBatch(5, emptySet()) { _, _ -> page().copy(status = -1) } }
    }

    @Test fun modeRefreshSkipsRepeatsAndKeepsCursor() = runBlocking {
        val history = SodaModeHistory()
        val calls = mutableListOf<Int>()
        val batches = mutableListOf<CloudPage<Song>>()
        repeat(2) {
            assertTrue(history.enter("a", 1, "fresh", true, { true }, { error("guest") },
                { ids, n ->
                    calls.add(n)
                    if (n > 1) assertEquals(listOf(song(1).id.toString()), ids)
                    if (n == 3) page(1,2,2,3) else page(1)
                }) { batches.add(it) })
        }
        assertEquals(listOf(1,2,3), calls)
        assertEquals(3,batches.last().nextOffset)
        assertEquals(listOf(song(2),song(3)),batches.last().items)
    }
    @Test fun reuseIsScopedToModeAccountAndLogin() = runBlocking {
        val h = SodaModeHistory()
        var calls = 0
        suspend fun enter(id: String, epoch: Int, mode: String) =
            h.enter(id,epoch,mode,false,{true},{error("guest")},{_,_ -> page(++calls)}) { true }
        enter("a",1,""); enter("a",1,"familiar"); enter("a",1,"scene:2"); enter("a",1,"")
        assertEquals(3,calls)
        enter("b",1,""); enter("b",2,""); h.clear(); enter("b",2,"")
        assertEquals(6,calls)
    }
    @Test fun staleOrFailedPagesNeverReplaceThePreviousSeed() = runBlocking {
        val h = SodaModeHistory()
        var valid = true
        suspend fun enter(refresh:Boolean, load:()->SodaFeedPage, start:(CloudPage<Song>)->Boolean) =
            h.enter("a",1,"",refresh,{valid},{error("guest")},{_,_->load()},start)
        assertTrue(enter(true,{page(1)}) { true })
        assertFalse(enter(true,{page(1)}) { error("duplicate") })
        assertFalse(enter(true,{valid=false;page(2)}) { error("stale") })
        valid=true
        assertFalse(enter(true,{page(2)}) { false })
        assertTrue(enter(false,{error("no request")}) { it.items==listOf(song(1)) })
    }
    @Test fun guestRotatesWithoutDuplicatesAndOffReusesTheSeed() = runBlocking {
        val h = SodaModeHistory()
        val seeds = mutableListOf<List<Song>>()
        var loads = 0
        for (refresh in listOf(true,true,false)) {
            assertTrue(h.enter(null,0,"",refresh,{true},{loads++; (1..80).map(::song)+song(1)},
                {_,_->error("signed-in feed")}) { seeds.add(it.items) })
        }
        assertEquals(2,loads)
        assertEquals(80,seeds.first().size)
        assertTrue(seeds.first().take(30).intersect(seeds[1].take(30).toSet()).isEmpty())
        assertEquals(seeds[1],seeds[2])
    }
    @Test fun smallGuestPoolChangesFirstSongAndEmptyDoesNotPlay() = runBlocking {
        val h = SodaModeHistory()
        var last: Song? = null
        repeat(5) {
            assertTrue(h.enter(null,0,"",true,{true},{listOf(song(1),song(2))},{_,_->error("feed")}) {
                assertNotEquals(last,it.items.first()); last=it.items.first(); true
            })
        }
        assertFalse(h.enter(null,0,"",true,{true},{emptyList()},{_,_->error("feed")}) { error("empty") })
    }
}
