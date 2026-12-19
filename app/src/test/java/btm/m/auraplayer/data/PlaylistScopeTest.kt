package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class PlaylistScopeTest {
    private fun song(id: Int, provider:String) = Song(id.toLong(),"s$id","a","b",uri="aura://catalog/$provider/$id",cloud=true,provider=provider)
    @Test fun sixLibrariesRemainIndependentAfterPageThree() {
        for (source in nativeSources) {
            val rows = (1..235).map { song(it,source) }
            val local = listOf(rows.last(),song(400,source))
            val pages = rows.chunked(100)
            val remote = (pages.first()+pages[1]+pages[1]+pages.last()).distinctBy { it.key }
            assertEquals(235,scopedTracks(TrackScope.CLOUD,local,remote).size)
            assertEquals(local,scopedTracks(TrackScope.DEVICE,local,remote))
            val all = scopedTracks(TrackScope.ALL,local,remote)
            assertEquals(236,all.size)
            assertEquals(local,all.take(2))
            assertEquals("本机与云端",playlistOrigin(rows.last(),remote.map { it.key }.toSet(),local.map { it.key }.toSet()))
        }
    }
    @Test fun deletedLocallyIsStillInAccount() {
        val cloud = listOf(song(1,"qq"),song(2,"qq"))
        val muted = setOf(cloud.first().key)
        assertEquals(cloud,scopedTracks(TrackScope.CLOUD,emptyList(),cloud,muted))
        assertEquals(cloud.drop(1),scopedTracks(TrackScope.ALL,emptyList(),cloud,muted))
        assertTrue(scopedTracks(TrackScope.DEVICE,emptyList(),cloud,muted).isEmpty())
    }
    @Test fun likesRequireAnActualPlaylist() {
        for (id in nativeSources) {
            val a = AccountList("7","x",true,123,true)
            val basic = id in listOf("netease","qq")
            val ref = PlaylistRef(id,"2",if (basic) "7" else a.key)
            val native = CloudPlaylist(7,"x",123,"",5,2)
            assertTrue(ref.matchesLike(native,a))
            assertFalse(ref.matchesLike(native.copy(specialType=0),a.copy(liked=false)))
            assertNotEquals(ref.storageKey,ref.copy(owner="3").storageKey)
            assertNotEquals(ref.storageKey,ref.copy(remote="8").storageKey)
        }
    }
    @Test fun unknownTotalIsNotFirstPageLength() {
        assertTrue(qqNextPage(0,100,100,null,false))
        assertFalse(qqNextPage(100,0,100,230,true))
        assertFalse(qqNextPage(200,35,100,235,false))
        assertEquals("云端共 235 首 · 已加载 100 首",scopeSummary(TrackScope.CLOUD,235,100,100))
        assertEquals("仅本机 · 2 首",scopeSummary(TrackScope.DEVICE,235,235,2))
        assertEquals("已加载 100 首",scopeSummary(TrackScope.CLOUD,null,100,100))
        assertEquals("云端共 235 首 · 合并后 236 首",scopeSummary(TrackScope.ALL,235,235,236))
    }
    @Test fun qqDirectoryFallback() {
        assertEquals(235,qqPlaylistTotal(JSONObject().put("total_song_num",0).put("dirinfo",JSONObject().put("songnum",235))))
        assertNull(qqPlaylistTotal(JSONObject().put("song_num",100)))
    }
}
