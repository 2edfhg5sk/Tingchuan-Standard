package btm.m.auraplayer.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

class Merge149Test {
    @Test fun independentProviderOffsets() {
        val ids = listOf("netease","qq",KG,BD,KW,QS)
        val pages = listOf(50,1,30,30,0,30).map { CloudPage<Song>(emptyList(),it,true) }.toMutableList()
        pages[3] = pages[3].copy(hasMore=false)
        assertEquals(mapOf("netease" to 50,"qq" to 1,KG to 30,QS to 30),
            nextMixOffsets(ids,ids.associateWith { 0 },pages))
    }

    @Test fun alternateKuwoFields() {
        val song = KuwoClient.song(JSONObject().put("rid","12345678").put("name","Test")
            .put("artist","Artist").put("album","Album").put("albumId",54))!!
        assertEquals("Artist",song.artist)
        assertEquals("Album",song.album)
        assertEquals("54",song.albumRemoteId)
        assertEquals("aura://catalog/kuwo/12345678",song.uri)
    }

    @Test fun sectionFailureIsIsolated() = runBlocking {
        assertNull(cloudSection<String> { throw java.io.IOException() })
        assertEquals("OK",cloudSection { "OK" })
    }
}
