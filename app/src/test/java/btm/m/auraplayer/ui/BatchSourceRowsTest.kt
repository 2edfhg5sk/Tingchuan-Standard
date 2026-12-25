package btm.m.auraplayer.ui

import btm.m.auraplayer.data.FusionScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchSourceRowsTest {
    private fun sources(enabledCount: Int) = (1..10).map { n ->
        FusionScript.Source("id$n", "Source $n", "洛雪", enabled = n <= enabledCount)
    }

    private val keys = (1..10).map { "id$it" }.toSet()

    @Test fun sixEnabledFourDisabledKeepFullListNumbers() {
        val list = sources(6)
        val enable = batchSourceRows(list, keys, turnOn = true)
        assertEquals(listOf(7, 8, 9, 10), enable.map { it.index + 1 })
        assertEquals(list.drop(6), enable.map { it.value })
        val disable = batchSourceRows(list, keys, turnOn = false)
        assertEquals(list.take(6).withIndex().toList(), disable)
    }

    @Test fun allDisabledOrAllEnabledNeedNoOppositeGroup() {
        for (turnOn in listOf(true, false)) {
            val list = sources(if (turnOn) 0 else 10)
            assertEquals(list.withIndex().toList(), batchSourceRows(list, keys, turnOn))
            assertTrue(batchSourceRows(list, keys, !turnOn).isEmpty())
        }
    }

    @Test fun filteredRowsFollowCurrentOrderAndSkipStaleOrUnconfiguredTargets() {
        val list = sources(6).toMutableList()
        val selected = setOf("id10", "id7", "id9", "id2", "removed")
        list[8] = list[8].copy(kind = "洛雪 · 待配置")
        assertEquals(listOf(6, 9), batchSourceRows(list, selected, true).map { it.index })
        list[6] = list[6].copy(enabled = true)
        list.removeAt(8)
        assertEquals(listOf(IndexedValue(8, list.last())), batchSourceRows(list, selected, true))
        assertTrue(batchSourceRows(emptyList(), selected, true).isEmpty())
    }
}
