package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

class RecommendationQueue64Test {
    private fun song(n: Int) = Song(n.toLong(), "Track $n", "Artist", "", duration=123000, uri="content://music/$n")
    private fun source(owner: String = "one", enabled: () -> Boolean = { true }) =
        RecommendationSource("singles", listOf(owner), 0, 25, enabled) { _, _ -> emptyList() }
    private val initial = (1..6).map(::song)
    private val keys = initial.map(Song::key)

    @Test fun manualKeepsEverythingThroughCurrentAndDoesNotDuplicate() {
        val session = RecommendationQueue(source(), initial)
        val change = session.plan(keys, 2, listOf(1, 7, 7, 3, 8, 9).map(::song), true, false)!!
        assertEquals(3, change.from)
        assertEquals(listOf(7, 8, 9).map(::song), change.additions)
        assertNull(session.plan(keys, 2, emptyList(), true, false))
        assertNull(session.plan(keys, 2, initial, true, false))
    }
    @Test fun tailOnlyFromActiveSourceAndNoLoopOrStaleResponse() {
        var enabled = true
        val session = RecommendationQueue(source { enabled }, initial)
        assertFalse(session.source.sameAs(source("two")))
        assertFalse(session.needsMore(2,6,keys[2],false,false))
        assertFalse(session.needsMore(5,6,keys[5],true,false))
        assertTrue(session.needsMore(5,6,keys[5],false,false))
        session.markAttempt(keys[5])
        assertFalse(session.needsMore(5,6,keys[5],false,false))
        val old = session.begin()
        val current = session.begin()
        assertFalse(session.accepts(old))
        assertTrue(session.accepts(current))
        enabled = false
        assertFalse(session.accepts(current))
    }
    @Test fun stalePlatformSelectionAndCancelledRequestDoNotBlockTheNextBatch() {
        val prefs = Appearance(mixSources = setOf("local", KG_APP, KG, "removed"), disabledPlatforms = setOf(KG_APP))
        assertEquals(setOf("local", KG), prefs.activeMixSources)
        assertEquals(setOf("local"), prefs.copy(cloudDisabled = true).activeMixSources)
        var enabled = true
        val queue = RecommendationQueue(source { enabled }, initial)
        val old = queue.begin()
        val active = queue.begin()
        queue.busy = true
        queue.finish(old)
        assertTrue(queue.busy)
        enabled = false
        assertFalse(queue.accepts(active))
        queue.finish(active)
        assertFalse(queue.busy)
    }
    @Test fun insertedSongAndShuffleOrderAreProtected() {
        val user = keys.toMutableList().apply { add(2, song(8).key) }
        val next = listOf(4, 6, 7, 8, 9).map(::song)
        val session = RecommendationQueue(source(), initial)
        val planned = session.plan(user, 1, next, true, false)!!
        assertEquals(7, planned.from)
        assertEquals(listOf(song(7), song(9)), planned.additions)
        assertEquals(6, RecommendationQueue(source(), initial).plan(keys, 1, next, true, true)!!.from)
        assertNull(session.plan(keys, 5, initial, false, false))
    }
    @Test fun sodaAdvancesFiveSixSongBatchesThenResumesFromTheRightCursor() = runBlocking {
        val seen = linkedSetOf<String>()
        var offset = 0
        repeat(6) { page ->
            val next = nextSodaBatch(offset, seen) { ids, count ->
                assertEquals(page + 1, count)
                assertEquals(minOf(30, page * 6), ids.size)
                val rows = (1..6).map { (page*6+it).let { n -> song(n).copy(cloud=true, provider=QS, uri="aura://catalog/$QS/${10000000000L+n}") } }
                SodaFeedPage(rows, page < 5, "", 0, "")
            }
            seen.addAll(next.items.map(Song::key))
            offset = next.nextOffset
            assertEquals((page + 1) * 6, seen.size)
            assertEquals(page < 5, next.hasMore)
        }
    }
}
