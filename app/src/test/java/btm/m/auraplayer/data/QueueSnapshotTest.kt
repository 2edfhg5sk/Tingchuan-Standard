package btm.m.auraplayer.data

import btm.m.auraplayer.playback.QueueSnapshot
import org.junit.Assert.*
import org.junit.Test

class QueueSnapshotTest {
    private data class Row(val id: Int)
    private val snapshot = QueueSnapshot<Row>()
    private val rows = MutableList(1000) { Row(it) }
    private val written = mutableListOf<Int>()
    private fun persist() = snapshot.update(rows.size, true, rows::get) { index, _ -> written.add(index) }

    @Test fun seekPauseAndResumeDoNotEvenTraverseAThousandTracks() {
        persist()
        assertEquals(1000, written.size)
        repeat(60) {
            snapshot.update(rows.size, false, { error("Unexpected read") }) { _, _ -> fail() }
        }
        persist()
        assertEquals(1000, written.size)
    }
    @Test fun sameIdWithDifferentInstanceIsStillPersisted() {
        persist()
        written.clear()
        rows[407] = rows[407].copy()
        persist()
        assertEquals(listOf(407), written)
    }
    @Test fun reorderAndTruncateKeepCorrectIndices() {
        persist()
        written.clear()
        java.util.Collections.swap(rows, 2, 10)
        rows.removeAt(rows.lastIndex)
        persist()
        assertEquals(listOf(2, 10), written)
        rows.add(Row(999))
        persist()
        assertEquals(listOf(2, 10, 999), written)
    }
    @Test fun initialSaveAndChangedLengthForceRefresh() {
        snapshot.update(rows.size, false, rows::get) { index, _ -> written.add(index) }
        assertEquals(1000, written.size)
        rows.add(Row(1000))
        snapshot.update(rows.size, false, rows::get) { index, _ -> written.add(index) }
        assertEquals(1001, written.size)
    }
}
