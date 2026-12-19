// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class QueueToolsTest {
    private fun song(id: Int, title: String = "Track $id") = Song(id.toLong(), title,
        "Artist ${id % 3}", "Record $id", uri = "content://library/$id", fileName = "part$id.flac")
    private val a = song(1, "日落 Sunset")
    private val b = song(2, "雨夜")
    private val tracks = listOf(a, b, b, a, song(4))
    private val rows = buildQueueDisplayItems(tracks)

    @Test fun preservesDuplicateOccurrencesAndIndices() {
        assertEquals(rows.size, rows.distinctBy { it.id }.size)
        assertEquals(listOf(0, 3), searchQueue(rows, "日落").map { it.originalIndex })
        assertEquals(listOf(1, 2), searchQueue(rows, "雨夜").map { it.originalIndex })
    }
    @Test fun multiTermSearchSpansFieldsAndWhitespace() {
        assertEquals(listOf(rows[4]), searchQueue(rows, "   track　Artist   part4.FLAC "))
        assertEquals(listOf(rows[0], rows[3]), searchQueue(rows, "sunSET record 1"))
        assertTrue(searchQueue(rows, "sunset part4").isEmpty())
        assertSame(rows, searchQueue(rows, " \t "))
    }
    @Test fun positionsAreOneBasedAndNotSubstringMatches() {
        assertEquals(listOf(rows[3]), searchQueue(rows, "#4 日落"))
        assertTrue(searchQueue(rows, "#0").isEmpty())
        assertTrue(searchQueue(rows, "#10").isEmpty())
    }
    @Test fun emptyAndSingleQueues() {
        assertTrue(uniqueQueueIndices(emptyList(), -1).isEmpty())
        assertEquals(listOf(0), uniqueQueueIndices(listOf("a"), 0))
        assertTrue(searchQueue(emptyList(), "any").isEmpty())
    }
    @Test fun retainsPlayingOccurrenceInsteadOfFirstCopy() {
        assertEquals(listOf(1, 3, 4), uniqueQueueIndices(tracks.map(Song::key), 3))
        assertEquals(listOf(0, 2, 4), uniqueQueueIndices(tracks.map(Song::key), 2))
        assertEquals(listOf(2), uniqueQueueIndices(List(5) { "a" }, 2))
    }
    @Test fun differentServicesAndLocalVersionsNeverMergeByName() {
        val items = listOf(a, a.copy(uri="content://library/alternate"), a.copy(cloud=true),
            a.copy(cloud=true, provider=PROVIDER_QQ), a.copy(cloud=true, provider=KG), a.copy(cloud=true, provider=QS))
        assertEquals(items.indices.toList(), uniqueQueueIndices(items.map(Song::key), 1))
    }
    @Test fun malformedOrChangingQueueDoesNotCollapse() {
        assertEquals(listOf(0, 1), uniqueQueueIndices(listOf("a", "a"), -1))
        assertEquals(listOf(0, 1, 2), uniqueQueueIndices(listOf("a", "", ""), 0))
    }
    private fun checkPatches(source: List<Int>, target: List<Int>, active: Int) {
        val output = source.toMutableList()
        val changes = queuePatches(source, target, active)
        assertTrue(changes.size <= 2)
        for (change in changes) {
            assertFalse(output.indexOf(active) in change.from until change.until)
            assertFalse(active in change.insert)
            output.subList(change.from, change.until).clear()
            output.addAll(change.from, change.insert)
        }
        assertEquals(target, output)
    }
    @Test fun roundTripEveryShortRemovalPatternEvenAfterTrackChange() {
        for (length in 1..8) {
            val all = (0 until length).toList()
            for (mask in 1 until (1 shl length)) {
                val keep = all.filter { mask and (1 shl it) != 0 }
                for (current in keep) {
                    checkPatches(all, keep, current)
                    checkPatches(keep, all, current)
                }
            }
        }
    }
    @Test fun largeQueueUsesAtMostTwoChanges() {
        val all = (0 until 10000).toList()
        val keep = uniqueQueueIndices(all.map { "id${it % 2001}" }, 5981)
        assertEquals(2001, keep.size)
        checkPatches(all, keep, 5981)
        checkPatches(keep, all, keep.first())
        assertEquals(9999, searchQueue(buildQueueDisplayItems(all.map { song(it) }), "#10000").single().originalIndex)
    }
    @Test(expected = IllegalArgumentException::class) fun cannotReplaceActiveEntry() {
        queuePatches(listOf(1, 2), listOf(1), 2)
    }
    @Test fun localPlaylistOnlyKeepsRecoverableTracksInFirstSeenOrder() {
        val n = a.copy(cloud = true, uri = "aura://netease/1")
        val q = n.copy(provider = PROVIDER_QQ, uri = "aura://qqmusic/mid")
        val k = n.copy(provider = KG, uri = "aura://catalog/kugou/1/hash")
        val s = n.copy(provider = QS, uri = "aura://catalog/qishui/111")
        val plugin = b.copy(provider = "workshop:demo")
        val list = listOf(a, n, q, k, s, n, plugin, plugin, a)
        assertEquals(listOf(a, n, q, k, s, plugin), queuePlaylistSongs(list, setOf(a.key), setOf("demo"), true))
        assertEquals(listOf(a), queuePlaylistSongs(list, setOf(a.key), emptySet(), false))
    }
    @Test fun transientOrNonNativeRemoteUrlsAreSkipped() {
        val cloud = a.copy(cloud = true, uri = "https://example.org/file")
        val candidates = listOf(cloud, cloud.copy(provider = KG), cloud.copy(provider = QS),
            cloud.copy(uri = "aura://netease/1?quality=high"), cloud.copy(provider = QS, uri = "aura://catalog/qishui/1?x=y"))
        assertTrue(queuePlaylistSongs(candidates, emptySet(), emptySet(), true).isEmpty())
    }
}
