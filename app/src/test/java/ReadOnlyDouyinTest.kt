package btm.m.auraplayer.data
import org.json.*
import org.junit.Assert.*
import org.junit.Test
class ReadOnlyDouyinTest {
    @Test fun readOnlyDouyinTabRequiresTypeFour() {
        val lists=AccountWire.qishuiLists(JSONArray().apply {
            for(i in listOf(1,2,4)) put(JSONObject().put("playlist_id","123456789"+i).put("type",i)
                .put("is_owner",true).put("name","抖音收藏").put("is_liked_playlist",i==4))
        })
        val tabs=catalogLibraryTabs(QS,lists)
        assertEquals(3,tabs.first().second.size)
        val favorites=tabs.single { it.first=="抖音收藏" }.second.single()
        assertTrue(favorites.douyinFavorites && !favorites.own && !favorites.liked)
        assertEquals("1234567894",favorites.id)
        assertEquals(1,catalogLibraryTabs(QS,lists.take(2)).size)
    }
}
