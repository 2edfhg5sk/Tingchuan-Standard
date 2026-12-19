package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test

class PlaylistRenameTest {
    private val rows = listOf(LocalPlaylist("one", "原名", listOf("cloud:1", "local:3", "cloud:4")),
        LocalPlaylist("two", "Jazz", emptyList()))
    @Test fun onlyNameChanges() {
        val changed = rows.renamedLocalPlaylist("one", "  听川 夜曲  ")!!
        assertEquals(rows[0].copy(name = "听川 夜曲"), changed[0])
        assertSame(rows[1], changed[1])
    }
    @Test fun rejectInvalid() {
        listOf("", "  ", "jazz ", "原名", "a\nb").forEach { assertNull(rows.renamedLocalPlaylist("one", it)) }
        assertNull(rows.renamedLocalPlaylist("missing", "已删除"))
    }
    @Test fun renameUsesLatestContents() {
        val latest = rows + LocalPlaylist("new", "今天", listOf("last"))
        assertEquals(latest.last(), latest.renamedLocalPlaylist("two", "流行")!!.last())
    }
}
