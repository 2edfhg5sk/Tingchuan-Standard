package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test

class PlaylistShelfTest {
    private fun row(id:String, owner:String="u", key:String="1") = PlaylistTarget(PlaylistRef(id,owner,key),"同名","",null)
    private val rows = nativeSources.map { row(it) }
    @Test fun sevenProvidersDoNotCollide() {
        assertEquals(rows,playlistShelf(rows+rows,nativeSources,null,emptySet()))
        for (r in rows) assertEquals(listOf(r),playlistShelf(rows,nativeSources,r.ref.platform,emptySet()))
    }
    @Test fun inactiveOrUnknownIsNotShown() {
        assertTrue(playlistShelf(rows,emptyList(),null,emptySet()).isEmpty())
        assertTrue(playlistShelf(rows,nativeSources-"qq","qq",emptySet()).isEmpty())
        assertTrue(playlistShelf(rows,nativeSources,"bad",emptySet()).isEmpty())
    }
    @Test fun pinIsAccountScopedAndAllPagesRemain() {
        val pin=cloudPinKey("kuwo","u","1")
        val many=List(90){row("qq",key=(it+2).toString())}
        val all=playlistShelf(rows+many,nativeSources,null,setOf(pin))
        assertEquals(many.size+rows.size,all.size)
        assertEquals("kuwo",all.first().ref.platform)
        assertNotEquals(pin,cloudPinKey("kuwo","other","1"))
    }
}
