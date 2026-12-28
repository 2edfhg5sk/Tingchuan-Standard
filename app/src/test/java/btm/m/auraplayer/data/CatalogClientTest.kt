package btm.m.auraplayer.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CatalogClientTest {
    private val hash = "1234567890abcdef1234567890abcdef"
    private val audio = "https://media.example.org/music.mp3"
    private fun kg(index: Int = 0) = JSONObject().put("MixSongID", 7654496187366426641L)
        .put("FileHash", hash.dropLast(2) + index.toString(16).padStart(2, '0'))
        .put("SongName", "<em>春</em>风").put("SingerName", "歌手").put("Duration", 181).put("PayType",1)
    private fun page(rows: JSONArray, total:Int = rows.length()) = JSONObject().put("data",
        JSONObject().put("lists", rows).put("total",total))
    @Test fun catalogsRemainSeparateEvenForSameNumericId() {
        val a = CatalogClient.decode(page(JSONArray().put(kg())),KG,0).items.single()
        val b = CatalogClient.sodaSong(JSONObject().put("id",a.id.toString()).put("name","春风"))!!
        assertEquals(a.id,b.id); assertNotEquals(a.key,b.key); assertNotEquals(b.copy(provider="").key,b.key)
        assertFalse(a.netease); assertFalse(b.isQq); assertTrue(a.vip); assertEquals(181000L,a.duration)
        assertEquals("春风",a.title); assertEquals(b.uri,catalogUriFromKey(b.key)); assertNull(catalogUriFromKey("cloud:qq:123"))
    }
    @Test fun deduplicateAndDropUnusableRows() {
        val rows = JSONArray().put(kg()).put(kg()).put(kg(1).put("FileHash","bad")).put(kg(2).put("SongName",""))
        val result = CatalogClient.decode(page(rows),KG,0)
        assertEquals(1,result.items.size); assertFalse(result.hasMore)
    }
    @Test fun pagesStopAtTotal() {
        val rows = JSONArray(); repeat(24) { rows.put(kg(it)) }
        val first = CatalogClient.decode(page(rows,48),KG,0)
        assertEquals(24,first.items.size); assertTrue(first.hasMore); assertEquals(24,first.nextOffset)
        assertFalse(CatalogClient.decode(page(rows,48),KG,24).hasMore)
    }
    @Test fun parseShareAndTimeUnits() {
        val html = """<script>window._ROUTER_DATA = {"loaderData":{"track_page":{"track_id":"7654496187366426641","trackName":"风","duration":133.594}}};</script>"""
        val song = CatalogClient.sodaSong(CatalogClient.pageData(html,"track"))!!
        assertEquals(133594L,song.duration); assertEquals("cloud:qishui:7654496187366426641",song.key)
        val other = CatalogClient.sodaSong(JSONObject().put("id",song.id).put("name","风").put("duration",133594))!!
        assertEquals(song.duration,other.duration); assertNull(CatalogClient.sodaSong(JSONObject().put("id","0").put("name","bad")))
    }
    @Test fun publicMediaRequiresAllPermissionsAndFullLength() {
        val data = JSONObject().put("url",audio).put("status_code",0).put("hasCopyright",true).put("encrypt",false)
            .put("group_playable_level","free").put("duration",180).put("previewStart",0).put("previewEnd",180)
        assertEquals(audio,CatalogClient.publicAudio(data))
        for ((k,v) in listOf("status_code" to 2,"encrypt" to true,"hasCopyright" to false,"group_playable_level" to "vip",
            "previewEnd" to 30,"previewStart" to 1,"url" to "http://media.example.org/file")) {
            assertNull(k,CatalogClient.publicAudio(JSONObject(data.toString()).put(k,v)))
        }
    }
    @Test fun denyExplicitTrialAndPurchaseFlagsInBothEnvelopes() {
        val data = JSONObject().put("url", JSONArray().put(audio))
        assertEquals(audio,CatalogClient.serviceAudio(data))
        for ((key,v) in listOf("preview" to 1,"isTrial" to true,"is_trial" to 1,"error_code" to 2,"fail_process" to JSONArray().put("buy"))) {
            assertNull(CatalogClient.serviceAudio(JSONObject().put("data",data).put(key,v)))
            assertNull(CatalogClient.serviceAudio(JSONObject(data.toString()).put(key,v)))
        }
    }
    @Test fun customEndpointValidation() {
        assertTrue(CatalogClient.validBase("")); assertTrue(CatalogClient.validBase("https://api.example.org/music"))
        for (raw in listOf("http://example.org","https://example.org/?x=3","https://a@example.org","https://localhost", "https://127.0.0.1","https://test.local"))
            assertFalse(raw,CatalogClient.validBase(raw))
    }
    @Test fun savedSourcesAndSearchCategory() {
        for (id in listOf(KG,QS)) {
            assertEquals(id, normalizeHomeContent(id)); assertEquals(id,AuraSettings.normalizeCloudSearchSource(id))
            val kinds = SearchSettingsConfig().categories(SearchContentScope.CLOUD,id)
            assertTrue(kinds.containsAll(listOf(SearchCategory.ALL,SearchCategory.SONG,SearchCategory.ARTIST,SearchCategory.ALBUM,SearchCategory.PLAYLIST)))
            assertEquals(id == KG, SearchCategory.MV in kinds)
        }
        assertEquals("netease",AuraSettings.normalizeCloudSearchSource("invalid"));assertEquals("local",normalizeHomeContent("invalid"))
    }
}
