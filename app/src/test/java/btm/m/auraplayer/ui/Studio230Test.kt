package btm.m.auraplayer.ui

import btm.m.auraplayer.data.SourceQuality
import btm.m.auraplayer.playback.StreamQuality.*
import org.junit.Assert.*
import org.junit.Test

class Studio230Test {
    @Test fun sparseHistoryAndBranching() {
        val h = StudioHistory(2)
        val a = mapOf("off:fields.playback:speed" to "1")
        val b = a + ("name:entry:logs" to "记录")
        val c = b + ("order:group.help" to "logs|updates")
        h.remember(emptyMap());h.remember(a);h.remember(b)
        assertEquals(b,h.undo(c))
        assertEquals(a,h.undo(b))
        assertFalse(h.canUndo)
        assertEquals(a,h.undo(a))
        assertEquals(b,h.redo(a))
        h.remember(b)
        assertFalse(h.canRedo)
        assertEquals(a,h.redo(a))
        h.clear()
        assertFalse(h.canUndo || h.canRedo)
    }

    @Test fun temporaryAbsenceDoesNotEraseOrder() {
        val ids=listOf("theme","help","vip","local")
        val visible=ids-"vip"
        val merged=StudioOrder.merge(ids.joinToString("|"),StudioOrder.move(visible,"local",-1))
        assertEquals(listOf("theme","local","vip","help"),StudioOrder.normalize(merged,ids))
    }
    @Test fun warmupDoesNotCrossPrefsOrCellularPolicy() {
        val tiers = btm.m.auraplayer.playback.StreamQuality.entries
        val ids = tiers.flatMap { target -> (tiers + null).map { cap -> SourceQuality.autoKey(target, cap) } }
        assertEquals(tiers.size*(tiers.size+1),ids.distinct().size)
        assertTrue(ids.none { SourceQuality.codeRank(it)!=null })
    }

    @Test fun proximityDoesNotOverrideMeteredLimit() {
        assertEquals(1,SourceQuality.priorityGap(HIRES,true,listOf("super"),null))
        assertEquals(0,SourceQuality.priorityGap(HIRES,false,listOf("flac24bit"),null))
        assertEquals(10,SourceQuality.priorityGap(HIRES,false,listOf("flac24bit"),HIGH))
        assertEquals(0,SourceQuality.priorityGap(DOLBY,false,listOf("flac"),null))
    }
}
