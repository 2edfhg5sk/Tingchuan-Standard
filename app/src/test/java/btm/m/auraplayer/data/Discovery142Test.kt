package btm.m.auraplayer.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class Discovery142Test {
    private fun rows(n:Int) = JSONArray().apply {
        repeat(n) { put(JSONObject().put("id",it+1).put("name","S$it").put("duration",179)
            .put("file_hash",(it+1).toString(16).padStart(32,'0'))) }
    }
    @Test fun dailyIsNotSearch() {
        val json=JSONObject().put("data", JSONObject().put("song_list",rows(30)))
        assertEquals(24,conceptSongs(json,0).items.size)
        val full=conceptSongs(json,0,true)
        assertEquals(30,full.total); assertFalse(full.hasMore); assertEquals(30,full.items.size)
    }
    @Test fun kuwoPagingAndCover() {
        val json=JSONObject().put("musiclist",rows(72)).put("num",300).put("v9_pic2","http://img4.kuwo.cn/a.jpg")
        val page=KuwoClient.chartPage(json,0,72)
        assertEquals(72,page.items.size);assertEquals(300,page.total);assertEquals(72,page.nextOffset)
        assertEquals("https://img4.kuwo.cn/a.jpg",page.items.first().artwork)
        assertEquals("kuwo-cover://2",page.items[1].artwork)
        assertTrue(page.canAdvance(0,72));assertFalse(page.canAdvance(0,0))
        assertEquals("kuwo-cover://1",KuwoClient.chartPage(json,72,72).items.first().artwork)
    }
    @Test fun correctCdnAndSize() {
        assertEquals("https://img1.kuwo.cn/x.jpg",catalogArt("http://img1.kwcdn.kuwo.cn/x.jpg"))
        assertEquals("",catalogArt("https://user@example.com/a.jpg"))
        val song=KuwoClient.song(JSONObject().put("MUSICRID","MUSIC_1").put("NAME","a").put("web_albumpic_short","120/77/73/376741506.jpg"))
        assertEquals("https://img1.kuwo.cn/star/albumcover/500/77/73/376741506.jpg",song?.artwork)
    }
    @Test fun bodianServerAlreadyPaged() {
        val page=BodianClient.trackPage(JSONObject().put("total",261),rows(24),24,24)
        assertEquals(24,page.items.size);assertEquals(48,page.nextOffset);assertTrue(page.hasMore)
        val end=BodianClient.trackPage(JSONObject().put("total",261),rows(21),240,24)
        assertFalse(end.hasMore);assertEquals(21,end.items.size);assertEquals(261,end.total)
    }
    @Test fun routingUsesLatencyHealthAndRequestedQuality() {
        val good=SourceRoute.cost(0,true,-1,0,600)
        assertTrue(good<SourceRoute.cost(0,true,-1,0,4000))
        assertTrue(good<SourceRoute.cost(0,false,-1,0,300))
        assertTrue(SourceRoute.cost(1,false,0,0,0)<SourceRoute.cost(0,true,1,0,500))
        assertEquals(1250L,SourceRoute.smooth(1000,2000))
        assertTrue(FusionScript.parseLevels(JSONObject("""{"bodian":{"play":["128k"],"save":[]}}""")).getValue("bodian").save!!.isEmpty())
    }
    @Test fun rejectTruncatedOrWrongMedia() {
        val head="ID3abcdefghijk".toByteArray()
        assertFalse(SourceRoute.plausible(head,450000,220000));assertTrue(SourceRoute.plausible(head,3520240,220000))
        assertFalse(SourceRoute.plausible(head,3520240,220000,"flac24bit"));assertFalse(SourceRoute.plausible("<html>stream</html>".toByteArray(),-1,0))
        assertTrue(SourceRoute.plausible(head,450000,30000))
    }
    @Test fun batchKeepsAllKeysForBothSources() {
        val page=BodianClient.trackPage(JSONObject().put("total",100),rows(72),0,72)
        val kw=KuwoClient.chartPage(JSONObject().put("musiclist",rows(72)),0,72)
        for(items in listOf(page.items,kw.items)) {
            assertEquals(items,HomeSingles.ordered(items,null,72))
            assertEquals(items.map { it.key }.toSet(),HomeSingles.ordered(items,ListeningTaste(emptyList(),0),72).map { it.key }.toSet())
        }
    }

    @Test fun rejectAmbiguousAndRestrictedMatches() {
        val original=Song(5,"轨迹","艺术家","专辑",duration=179000,uri="aura://catalog/bodian/5",provider=BD,cloud=true)
        val match=original.copy(id=22,uri="aura://catalog/kuwo/22",provider=KW)
        assertEquals(match,SourceRoute.uniqueRecording(original,listOf(match)))
        assertNull(SourceRoute.uniqueRecording(original,listOf(match,match.copy(uri="aura://catalog/kuwo/23"))))
        for(bad in listOf(match.copy(album="其他"),match.copy(vip=true),match.copy(duration=30000),match.copy(title="轨迹 (Live)")))
            assertNull(SourceRoute.uniqueRecording(original,listOf(bad)))
        assertNull(SourceRoute.uniqueRecording(original.copy(vip=true),listOf(match)))
        assertFalse(SourceRoute.publicTrack(null)); assertFalse(SourceRoute.publicTrack(JSONObject()))
        val rights=JSONObject("""{"paytype":0,"cannotDownload":"0","listen_fragment":"0","cannotOnlinePlay":0,"local_encrypt":"0"}""")
        assertTrue(SourceRoute.publicTrack(rights)); assertFalse(SourceRoute.publicTrack(rights.put("cannotDownload",1)))
    }

    @Test fun shortMiddlePageDoesNotDropLaterSongs() {
        val info=JSONObject().put("total",261).put("hasNextPage",true)
        val middle=BodianClient.trackPage(info,rows(23),96,24)
        assertTrue(middle.hasMore);assertEquals(120,middle.nextOffset)
        assertTrue(BodianClient.trackPage(JSONObject().put("total",261),rows(23),144,24).hasMore)
        assertFalse(BodianClient.trackPage(info,rows(0),96,24).hasMore)
        assertFalse(BodianClient.trackPage(info,rows(21),240,24).hasMore)
        assertTrue(BodianClient.trackPage(info.put("hasNextPage",false).put("pages",0),rows(23),96,24).hasMore)
    }
    @Test fun moduleNameAndSongOrderAreNotInferredFromCounts() {
        val tracks = rows(15).put(rows(1).getJSONObject(0))
        val dto = JSONObject().put("moduleName","偶遇心动单曲").put("musicList", tracks)
        val module = requireNotNull(BodianClient.decodeModule(dto))
        assertEquals("偶遇心动单曲",module.title)
        assertEquals((1L..15L).toList(),module.songs.map { it.id })
        assertNull(BodianClient.decodeModule(JSONObject().put("musicList",rows(30))))
        assertNull(BodianClient.decodeModule(dto.put("musicList",JSONArray())))
    }
    @Test fun playlistLinksRequireSelectionAndAreIsolated() {
        val slot = RecommendationSlot.KUWO_DAILY
        val row = AccountList("73",slot.title,true,30)
        val me = MemberProfile("user","name",listOf(row,row.copy(id="74")))
        assertNull(slot.resolve(me,null)); assertNull(slot.resolve(null,row.key))
        assertNull(slot.resolve(me,"true:75")); assertEquals(row,slot.resolve(me,row.key))
        assertNull(slot.resolve(me.copy(lists=listOf(row.copy(liked=true))),row.key))
        assertNotEquals(slot.preference("user"),slot.preference("another"))
        assertEquals(2,RecommendationSlot.entries.map { it.preference("user") }.distinct().size)
        assertEquals(2,RecommendationSlot.forPlatform(KW).size);assertTrue(RecommendationSlot.forPlatform(BD).isEmpty())
        assertTrue(RecommendationSlot.forPlatform(KG).isEmpty())
    }

    @Test fun groupPreviewIsNotTheDailyPlaylist() {
        val groups = JSONArray().put(JSONObject()).put(JSONObject().put("title","潮趣日推").put("songs",rows(3)))
        val day = BodianClient.decodeGroups(JSONObject().put("songList",groups)).single()
        assertEquals(1,day.index)
        val data = JSONObject().put("title","潮趣日推").put("musicList",rows(30))
        assertEquals((1L..30L).toList(),BodianClient.decodeGroupDetail(day,data).map { it.id })
        assertTrue(BodianClient.decodeGroupDetail(day,data.put("title","新歌大赏")).isEmpty())
        assertTrue(runCatching { PlatformPage.Feed(BD,"a",day) }.isFailure)
        assertTrue(runCatching { PlatformPage.Feed(KW,"a") }.isFailure)
        val radio = PlatformPage.Feed(KG,"a")
        assertTrue(radio.accepts(MemberProfile("a","a",null)))
        assertFalse(radio.accepts(MemberProfile("b","b",null)))
        assertFalse(radio.accepts(null))
    }
    @Test fun editorialsRespectRidTotalAndPermissions() {
        val row = JSONObject().put("rid",128).put("name","E").put("duration",152).put("pay",1)
        val data=JSONObject().put("musicList",JSONArray().put(row)).put("total",687)
        val page=KuwoClient.chartPage(data,24)
        assertTrue(page.hasMore); assertEquals(687,page.total); assertEquals(48,page.nextOffset)
        assertEquals(128L,page.items.single().id);assertTrue(page.items.single().vip)
    }
    @Test fun localRefreshDoesNotTouchProviderEdition() {
        val original = BodianClient.trackPage(JSONObject(),rows(30),0,30).items
        val before = original.toList()
        val taste = ListeningTaste(emptyList(),0)
        val first = HomeSingles.localEdition(listOf(original),taste,0)
        val second = HomeSingles.localEdition(listOf(original),taste,1)
        assertEquals(25,second.size); assertNotEquals(first,second); assertEquals(before,original)
        val mix = HomeSingles.localEdition(listOf(original,emptyList()),taste,1)
        assertTrue(mix.all { it in original }); assertEquals(before,original)
        assertTrue(HomeSingles.localEdition(listOf(emptyList()),taste,2).isEmpty())
    }
}
