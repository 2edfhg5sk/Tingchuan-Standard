// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PlatformCompatibilityTest {
    private fun song(id: Long, provider: String = QS) = Song(id, "title$id", "artist", "album", cloud = true,
        uri = "aura://catalog/$provider/$id", provider = provider)

    @Test fun differentOldKeysForOneTrackYieldOneRowAndPreserveNewestMetadata() {
        val recent = song(17)
        val old = recent.copy(title = "old", uri = recent.uri + "?archived=1")
        val db = mapOf("one" to recent, "two" to old, "other" to song(17, KG))
        val result = restoreLibraryRows(listOf("one", "two", "broken", "other"), db::get)
        assertEquals(listOf(recent, song(17, KG)), result)
        assertEquals(2, buildQueueDisplayItems(listOf(recent, old)).size)
    }

    @Test fun skipInvalidEmptyCatalogIds() {
        assertTrue(restoreLibraryRows(listOf("a", "b")) { song(1).copy(uri = if (it == "a") "" else "aura://catalog/qishui/") }.isEmpty())
    }

    @Test fun brokenPlaylistDoesNotHideNeighbors() {
        val lists = decodeLocalPlaylists("""[{"id":"a","name":"A","songs":["one",null,"two"]},null,{},
            {"id":"a","name":"old","songs":[]},{"id":"b","name":"B","songs":[]}]""")
        assertEquals(listOf("a", "b"), lists.map { it.id })
        assertEquals(listOf("one", "two"), lists.first().songKeys)
        assertTrue(decodeLocalPlaylists("truncated").isEmpty())
    }

    @Test fun oldHomeLayoutSkipsUnknownOrRepeatedSections() {
        for (target in listOf(HomeSectionTarget.KUGOU, HomeSectionTarget.SODA)) {
            val layout = AuraSettings.decodeHomeSectionLayout("""{"order":["recent","recent","removed"],"hidden":["charts","other"]}""", target)
            assertEquals("recent", layout.order.first())
            assertEquals(defaultHomeSectionOrder(target).size, layout.order.size)
            assertEquals(defaultHomeSectionOrder(target).toSet(), layout.order.toSet())
            assertEquals(setOf("charts"), layout.hidden)
        }
    }

    @Test fun restoreOnlySameOwnerAndCurrentList() {
        val row = AccountList("list", "old", true, 1)
        val page = PlatformPage.Library(KG, "account", row.key)
        val owner = MemberProfile("account", "member", listOf(row.copy(name = "renamed")))
        assertEquals("renamed", page.resolve(owner)?.name)
        assertNull(page.resolve(owner.copy(id = "other")))
        assertNull(page.resolve(owner.copy(lists = listOf(row.copy(own = false)))))
        assertNull(page.resolve(null))
    }

    @Test fun stopRepeatingServerPages() {
        val page = CloudPage(listOf(song(3)), 48, true)
        assertTrue(page.canAdvance(24, 1))
        assertFalse(page.canAdvance(24, 0))
        assertFalse(page.canAdvance(48, 1))
        assertFalse(page.copy(hasMore = false).canAdvance(24, 1))
    }

    private fun line(second: Int, tag: String = "AuraJournal") = "12-15 15:09:%02d.000 100 101 I %s: OPEN_CLOUD qishui".format(java.util.Locale.US, second, tag)

    @Test fun noSystemLogStillShowsJournal() {
        val logs = AppLogManager.mergeLogLines(emptyList(), listOf(line(0), line(1), line(2)), 2)
        assertEquals(listOf(line(1), line(2)), logs.map { it.rawLine })
        assertEquals(2, AppLogManager.filterEntries(logs, null, "CLOUD", true, null).size)
        assertTrue(AppLogManager.mergeLogLines(listOf(line(0)), listOf(line(1)), 0).isEmpty())
    }

    @Test fun mergedEventsAreSequentialAndUnique() {
        val logs = AppLogManager.mergeLogLines(listOf(line(1, "AudioTrack"), line(3)), listOf(line(0), line(2)), 4)
        assertEquals(listOf(1, 2, 3, 4), logs.map { it.id })
        assertEquals(listOf(line(0), line(1, "AudioTrack"), line(2), line(3)), logs.map { it.rawLine })
    }

    @Test fun journalRotationKeepsCompleteLinesAndNewestEvent() {
        val file = File.createTempFile("sovelynthra-journal-", ".log")
        val journal = JournalFile(file, 200)
        (0..10).forEach { journal.append(listOf(line(it))) }
        assertTrue(file.length() <= 200)
        assertEquals(line(10), journal.read().last())
        journal.append((11..21).map { line(it) })
        assertTrue(file.length() <= 200)
        assertEquals(line(21), journal.read().last())
        assertTrue(journal.read().all { it.startsWith("12-15 ") })
        journal.clear()
        assertEquals(emptyList<String>(), journal.read())
    }
}
