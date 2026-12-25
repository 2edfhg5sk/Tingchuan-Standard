package btm.m.auraplayer.data

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 1.4.48: Kugou Concept Edition search / album sources. */
class KugouCatalogFixTest {
    private val hash = "b3f38bb094ec04eb9d2683f4d003fbf4"

    private fun searchRow(albumId: String = "971783", album: String = "七里香") = JSONObject()
        .put("MixSongID", 32144418L).put("FileHash", "9218d81686c6ac681bc7ca621958ad6d")
        .put("SongName", "<em>七里香</em>").put("SingerName", "<em>周杰伦</em>")
        .put("AlbumName", album).put("AlbumID", albumId).put("Duration", 299).put("PayType", 3).put("Privilege", 10)
        .put("Image", "http://imge.kugou.com/stdmusic/{size}/20250125/20250125121745628430.jpg")

    private fun info() = JSONObject().put("status", 1).put("data", JSONObject()
        .put("albumid", "971783").put("albumname", "七里香").put("singername", "周杰伦")
        .put("imgurl", "http://imge.kugou.com/stdmusic/{size}/20250125/20250125121745628430.jpg"))

    private fun albumRow(name: String = "周杰伦 - 我的地盘", id: Long = 32144417L) = JSONObject()
        .put("filename", name).put("duration", 244).put("hash", hash.uppercase())
        .put("album_audio_id", id).put("album_id", "971783").put("audio_id", 43826)
        .put("privilege", 10).put("pay_type", 3).put("feetype", 0)
        .put("trans_param", JSONObject().put("union_cover", "http://imge.kugou.com/stdmusic/{size}/20250125/20250125121745628430.jpg"))

    private fun song(provider: String = KG, id: Long = 32144418L) = Song(id, "七里香", "周杰伦", "七里香",
        uri = "aura://catalog/$provider/32144418/9218d81686c6ac681bc7ca621958ad6d", provider = provider, cloud = true,
        duration = 299000, albumRemoteId = "971783", artwork = "https://imge.kugou.com/cover.jpg")

    @Test fun publicSearchSendsTheWebFieldsThatKeepOfficialRecordings() {
        val params = CatalogClient.kugouSearchParams.toMap()
        assertEquals("WebFilter", params["platform"])
        assertEquals("10", params["filter"])
        assertEquals("1", params["iscorrection"])
        assertEquals("0", params["privilege_filter"])
        assertEquals("-1", params["userid"])
        assertEquals("2000", params["clientver"])
        assertEquals("1", params["area_code"])
        assertEquals("em", params["tag"])
        val source = java.io.File("src/main/java/btm/m/auraplayer/data/CatalogClient.kt").readText(Charsets.UTF_8)
        assertTrue(source.contains("kugouSearchParams.toTypedArray()"))
        // The official row still decodes as before: tags stripped, album id kept, hash lower-cased.
        val page = CatalogClient.decode(JSONObject().put("data", JSONObject().put("lists", JSONArray().put(searchRow())).put("total", 480)), KG, 0)
        val decoded = page.items.single()
        assertEquals("七里香", decoded.title); assertEquals("周杰伦", decoded.artist)
        assertEquals("七里香", decoded.album); assertEquals("971783", decoded.albumRemoteId)
        assertEquals("aura://catalog/kugou/32144418/9218d81686c6ac681bc7ca621958ad6d", decoded.uri)
        assertEquals("https://imge.kugou.com/stdmusic/400/20250125/20250125121745628430.jpg", decoded.artwork)
        assertEquals(299000L, decoded.duration); assertTrue(decoded.vip)
        // Short, filtered pages still advance by the requested window when the server has more.
        assertEquals(480, page.total)
        assertEquals(CatalogClient.SIZE, page.nextOffset)
        assertTrue(page.hasMore)
        val last = JSONObject().put("lists", JSONArray().put(searchRow())).put("total", 480)
        assertFalse(CatalogClient.decode(last, KG, 480 - CatalogClient.SIZE).hasMore)
        assertFalse(CatalogClient.decode(last.put("lists", JSONArray()), KG, 0).hasMore)
    }

    @Test fun albumInfoAndSongsParseIntoTracksWithTheSeedKey() {
        val info = CatalogClient.kugouAlbumInfo(info())!!
        assertEquals("七里香", info.name); assertEquals("周杰伦", info.artist)
        assertEquals("https://imge.kugou.com/stdmusic/400/20250125/20250125121745628430.jpg", info.artwork)
        assertNull(CatalogClient.kugouAlbumInfo(JSONObject().put("data", JSONObject())))
        val track = CatalogClient.kugouAlbumSong(albumRow(), info, "971783")!!
        assertEquals("我的地盘", track.title); assertEquals("周杰伦", track.artist); assertEquals("七里香", track.album)
        assertEquals("971783", track.albumRemoteId); assertEquals(244000L, track.duration)
        assertEquals("aura://catalog/kugou/32144417/$hash", track.uri)
        assertEquals("cloud:kugou:$hash", track.key)
        assertTrue(track.isCatalog); assertEquals(KG, track.provider); assertTrue(track.vip)
        assertEquals("https://imge.kugou.com/stdmusic/400/20250125/20250125121745628430.jpg", track.artwork)
        // A single without "歌手 - " in filename falls back to the album's singer; a bad hash is dropped.
        val single = CatalogClient.kugouAlbumSong(albumRow(name = "晴天").put("singername", "周杰伦"), info, "971783")!!
        assertEquals("晴天", single.title); assertEquals("周杰伦", single.artist)
        assertNull(CatalogClient.kugouAlbumSong(albumRow().put("hash", "bad"), info, "971783"))
    }

    @Test fun albumPageUsesAlbumIdInsteadOfTextSearch() = runBlocking {
        val seed = song()
        val rows = listOf(
            CatalogClient.kugouAlbumSong(albumRow("周杰伦 - 我的地盘", 32144417L), CatalogClient.kugouAlbumInfo(info())!!, "971783")!!,
            CatalogClient.kugouAlbumSong(albumRow("周杰伦 - 七里香", 32144418L).put("hash", "9218d81686c6ac681bc7ca621958ad6d"), CatalogClient.kugouAlbumInfo(info())!!, "971783")!!,
        )
        val requested = mutableListOf<String>()
        val (resolved, page) = PlatformCatalog(seed, false).page(0, emptyList(), emptyList(), { id ->
            requested += id; rows
        }) { _, _ -> error("text search must not run when the album id answered") }
        assertEquals(listOf("971783"), requested)
        assertEquals(rows, page.items); assertEquals(2, page.items.size); assertFalse(page.hasMore)
        assertEquals("七里香", resolved.title)
    }

    @Test fun albumPageFallsBackToSearchWhenAlbumCallIsEmptyOrMissesTheSeed() = runBlocking {
        val seed = song()
        val searched = mutableListOf<String>()
        val (_, empty) = PlatformCatalog(seed, false).page(0, emptyList(), emptyList(), { emptyList() }) { term, _ ->
            searched += term; CloudPage<Song>(emptyList(), 24, false, 0)
        }
        // Old search path stays as the fallback: it ran the text search and still shows the seed track.
        assertEquals(listOf("七里香 周杰伦", "七里香"), searched)
        assertEquals(listOf(seed), empty.items)
        // Album endpoint answered with an unrelated release: keep the visible seed instead of a wrong album.
        val foreign = CatalogClient.kugouAlbumSong(albumRow("周杰伦 - 晴天", 999L).put("album_id", "966846"), CatalogClient.kugouAlbumInfo(info())!!, "966846")!!
        val (_, page) = PlatformCatalog(seed, false).page(0, emptyList(), emptyList(), { listOf(foreign) }) { _, _ ->
            CloudPage(listOf(seed), 24, false, 1)
        }
        assertEquals(listOf(seed), page.items)
    }

    @Test fun albumPageAlsoRewritesPlaceholderAlbumsWhenTheRecordingIsInTheAlbum() = runBlocking {
        val info = CatalogClient.kugouAlbumInfo(info())!!
        val hit = CatalogClient.kugouAlbumSong(albumRow("周杰伦 - 七里香", 32144418L).put("hash", "9218d81686c6ac681bc7ca621958ad6d"), info, "971783")!!
        val blank = Song(32144418L, "七里香", "周杰伦", "", uri = "aura://catalog/kugou/32144418/9218d81686c6ac681bc7ca621958ad6d",
            provider = KG, cloud = true, duration = 299000)
        assertEquals("查找所属专辑", blank.albumCaption)
        // Resolve local snapshot first (already-known row), then the album id branch takes over.
        val (resolved, page) = PlatformCatalog(blank, false).page(0, emptyList(), listOf(hit), { listOf(hit) }) { _, _ -> error("no") }
        assertEquals("七里香", resolved.title); assertEquals("971783", resolved.seed.albumRemoteId)
        assertEquals(listOf(hit), page.items)
    }

    @Test fun failedAlbumFallsBackToNameOnlyAndKeepsCover() = runBlocking {
        val seed = song().copy(provider=QS, albumRemoteId="123456789012", artwork="")
        val other = seed.copy(id=42, uri="aura://catalog/$QS/42", artwork="https://example.org/a.jpg")
        val (_,page) = PlatformCatalog(seed,false).page(0,emptyList(),emptyList(),
            { throw java.io.IOException() },
            { term,_ -> CloudPage(if(term==seed.album) listOf(other) else emptyList(),1,false) })
        assertEquals(2,page.items.size)
        assertEquals(other.artwork,page.items.first { it.key==seed.key }.artwork)
    }

    @Test fun groupedAlbumCanUseLaterCover() {
        val a=song().copy(artwork="")
        val b=a.copy(id=42,uri="aura://catalog/$KG/42",artwork="https://example.org/b.jpg")
        assertEquals(b.artwork,mergedHits(listOf(KG),listOf(listOf(a,b)),SearchCategory.ALBUM).items.single().artwork)
    }
}
