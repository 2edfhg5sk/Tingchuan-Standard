package btm.m.auraplayer.data

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetAddress

class QqMusicApiTest {
    private lateinit var server: MockWebServer
    private lateinit var customApi: QqMusicApi
    private lateinit var official: OfficialQqClient

    @Before
    fun setup() {
        server = MockWebServer().apply { start(InetAddress.getByName("127.0.0.1"), 0) }
        val base = "http://127.0.0.1:${server.port}"
        customApi = QqMusicApi({ base }, { "10086" }, { "uin=o10086; qqmusic_key=secret" })
        official = OfficialQqClient({ "uin=o10086; qqmusic_key=secret; pgv_pvid=987654" }, { "" }, OkHttpClient(), base, base)
    }

    @Test fun desktopDirectoryDistinguishesSingersAndAlbums() {
        for ((category,type) in listOf("singer" to 1,"album" to 2)) {
            reply("""{"req_0":{"code":0,"data":{"body":{"$category":{"list":[{"id":42,"name":"测试"}]}},"meta":{"sum":63}}}}""")
            val page=official.catalogSearch("测试",category,if(type==1) 9 else 8,2,30)
            assertEquals(63,page.getInt("total"))
            assertEquals(1,page.getJSONArray("list").length())
            val param=JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("req_0").getJSONObject("param")
            assertEquals(type,param.getInt("search_type"))
            assertEquals(2,param.getInt("page_num"))
        }
    }

    @Test fun mobileDirectoryAndContentMatches() {
        reply("""{"req_0":{"code":0,"data":{"body":{"item_songlist":[{"dissid":"12345","dissname":"beyond"}]},"meta":{"nextpage":2}}}}""")
        val lists=official.playlistSearch("beyond",1,30)
        assertTrue(lists.hasMore)
        assertEquals("12345",lists.items.single().playlist?.id)
        reply("""{"req_1":{"code":0,"data":{"body":{"item_song":[{"id":8,"mid":"001ABC","name":"Test","content":"beyond"}]}}}}""")
        assertEquals(8L,official.search("beyond",0,30,customApi::parseSongs,true).items.single().id)
    }
    @Test fun desktopPlaylistSearchKeepsShortPagesAndUsesNativeType() {
        reply("""{"req_0":{"code":0,"data":{"body":{"songlist":{"list":[{"dissid":"7576037559","dissname":"喜欢","imgurl":"http://qpic.y.qq.com/music_cover/a"}]}},"meta":{"nextpage":2,"sum":495}}}}""")
        val page = official.playlistSearch("喜欢",1,30)
        assertTrue(page.hasMore)
        assertEquals(495,page.total)
        assertEquals("https://qpic.y.qq.com/music_cover/a",page.items.single().artwork)
        val params = JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("req_0").getJSONObject("param")
        assertEquals(3,params.getInt("search_type"))
        assertEquals(1,params.getInt("page_num"))
        reply("""{"req_0":{"code":0,"data":{"body":{"songlist":{"list":[{"dissid":0,"tid":42,"diss_name":"收藏","song_cnt":12}]}},"meta":{"nextpage":-1,"sum":495}}}}""")
        val end = official.playlistSearch("喜欢",2,30)
        assertFalse(end.hasMore)
        assertEquals("42",end.items.single().playlist?.id)
        assertEquals(12,end.items.single().playlist?.count)
    }

    @Test(expected = IOException::class) fun missingPlaylistBodyIsNotAnEmptySuccess() {
        reply("""{"req_0":{"code":0,"data":{"body":{}}}}""")
        official.playlistSearch("喜欢",1,30)
    }

    @After
    fun cleanup() {
        server.shutdown()
    }

    private fun reply(json: String) {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(json))
    }

    @Test
    fun customSearchAndResolveMapSongsToQqProvider() = runBlocking {
        reply("""{"result":100,"data":{"list":[{"songid":77,"songmid":"001Mid","songname":"七里香","singer":[{"name":"周杰伦"}],"albummid":"002Alb","albumname":"七里香","interval":299}],"total":1}}""")
        val page = customApi.search("七里香")
        assertEquals(1, page.items.size)
        val song = page.items.first()
        assertTrue(song.cloud)
        assertTrue(song.isQq)
        assertFalse(song.netease)
        assertEquals("cloud:qq:77", song.key)
        assertEquals("aura://qqmusic/001Mid", song.uri)
        assertEquals("周杰伦", song.artist)
        assertEquals(299_000L, song.duration)
        assertEquals("/search?key=%E4%B8%83%E9%87%8C%E9%A6%99&pageNo=1&pageSize=30&t=0", server.takeRequest().path)

        reply("""{"result":100,"data":"http://isure.stream.qqmusic.qq.com/M500001Mid.mp3?vkey=abc"}""")
        val resolved = customApi.resolveBlocking("001Mid")
        assertEquals("https://isure.stream.qqmusic.qq.com/M500001Mid.mp3?vkey=abc", resolved)
    }

    @Test
    fun customChartUsesThePublishedPeriodAndAdvancesPastUnplayableRows() = runBlocking {
        reply("""{"result":100,"data":[{"title":"巅峰榜","list":[{"topId":26,"label":"热歌榜","period":"2026-12-07","picUrl":"http://example.test/chart.jpg"}]}]}""")
        val chart = customApi.charts().single().charts.single()
        assertEquals(PROVIDER_QQ, chart.playlist.provider)
        assertEquals("https://example.test/chart.jpg", chart.playlist.artwork)
        assertEquals("/top/category?showDetail=1", server.takeRequest().path)

        val rows = org.json.JSONArray().put(JSONObject().put("songid", 1))
        repeat(49) { rows.put(JSONObject().put("songid", it + 2).put("songmid", "mid$it")) }
        reply(JSONObject().put("result", 100).put("data", JSONObject().put("list", rows).put("total", 51)).toString())
        val page = customApi.chartSongs(chart.playlist.id, chart.period, 0, false)
        assertEquals(49, page.items.size)
        assertEquals(50, page.nextOffset)
        assertTrue(page.hasMore)
        assertEquals("/top?id=26&period=2026-12-07&pageNo=1&pageSize=50", server.takeRequest().path)

        reply("""{"result":100,"data":{"total":51,"list":[{"songid":51,"songmid":"last"}]}}""")
        val last = customApi.chartSongs(chart.playlist.id, chart.period, page.nextOffset, false)
        assertEquals(51L, last.items.single().id)
        assertFalse(last.hasMore)
        assertEquals("/top?id=26&period=2026-12-07&pageNo=2&pageSize=50", server.takeRequest().path)
    }

    @Test
    fun artistCreditsKeepTheirMidWhileReadingOlderSnapshots() {
        val previous = decodeSongArtists("""[{"id":4558,"name":"周杰伦","artwork":""}]""").single()
        assertEquals("", previous.remoteId)
        val artist = previous.copy(remoteId = "0025NhlN2yWrP4")
        assertEquals(artist, decodeSongArtists(encodeSongArtists(listOf(artist))).single())
    }

    @Test
    fun customResolveRejectsEmptyUrl() {
        reply("""{"result":100,"data":""}""")
        try {
            customApi.resolveBlocking("001Mid")
            fail("Expected UNAVAILABLE_SONG")
        } catch (expected: IOException) {
            assertEquals("UNAVAILABLE_SONG", expected.message)
        }
    }

    @Test
    fun officialLyricSearchFiltersTitleOnlyMatchesAndKeepsPaging() {
        reply("""{"code":0,"req_1":{"code":0,"data":{"meta":{"sum":30,"nextpage":2},"body":{"song":{"list":[
            {"id":88,"mid":"003Song","name":"Title only","lyric":""},
            {"id":89,"mid":"004Song","name":"Lyric match","lyric":"Waiting for the sunrise"}
        ]}}}}}""")
        val page = official.search("sunrise", 0, 30, customApi::parseSongs, lyrics = true)
        assertEquals(89L, page.items.single().id)
        assertEquals(1, page.nextOffset)
        assertTrue(page.hasMore)
        val request = server.takeRequest()
        val body = JSONObject(request.body.readUtf8())
        assertNull(request.getHeader("Cookie"))
        assertFalse(body.has("comm"))
        val params = body.getJSONObject("req_1").getJSONObject("param")
        assertEquals(7, params.getInt("search_type"))
    }

    @Test
    fun officialClientParsesAccountSearchAndVkey() {
        reply("""{"code":0,"data":{"creator":{"uin":10086,"nick":"AuraQQ","headpic":"http://q.qlogo.cn/avatar.jpg"}}}""")
        val account = official.account()
        assertEquals(10086L, account.userId)
        assertEquals("AuraQQ", account.nickname)
        assertEquals("https://q.qlogo.cn/avatar.jpg", account.avatar)
        val profileReq = server.takeRequest()
        assertTrue(profileReq.path!!.startsWith("/rsc/fcgi-bin/fcg_get_profile_homepage.fcg"))
        assertEquals("0", profileReq.requestUrl!!.queryParameter("userid"))
        assertEquals("10086", profileReq.requestUrl!!.queryParameter("uin"))
        assertEquals("10086", profileReq.requestUrl!!.queryParameter("loginUin"))
        assertEquals("1", profileReq.requestUrl!!.queryParameter("reqfrom"))
        assertEquals("0", profileReq.requestUrl!!.queryParameter("reqtype"))
        assertEquals("yqq.json", profileReq.requestUrl!!.queryParameter("platform"))
        assertEquals(QqSession("qqmusic_key=secret").gtk().toString(), profileReq.requestUrl!!.queryParameter("g_tk"))
        assertEquals(QqSession("qqmusic_key=secret").gtk(modern = true).toString(), profileReq.requestUrl!!.queryParameter("g_tk_new_20200303"))

        reply("""{"code":0,"req_1":{"code":0,"data":{"meta":{"sum":1},"body":{"song":{"list":[{"id":88,"mid":"003Song","name":"晴天","singer":[{"name":"周杰伦"}],"album":{"mid":"004Alb","name":"叶惠美"},"interval":269}]}}}}}""")
        val searchPage = official.search("晴天", 0, 30, customApi::parseSongs)
        assertEquals(1, searchPage.items.size)
        assertEquals("晴天", searchPage.items[0].title)
        assertEquals("cloud:qq:88", searchPage.items[0].key)
        val searchBody = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("10086", searchBody.getJSONObject("comm").getString("uin"))
        assertEquals("DoSearchForQQMusicDesktop", searchBody.getJSONObject("req_1").getString("method"))

        reply("""{"code":0,"req_0":{"data":{"sip":["http://isure.stream.qqmusic.qq.com/"],"midurlinfo":[{"purl":"C400003Song.m4a?vkey=xyz"}]}}}""")
        val url = official.resolveBlocking("003Song")
        assertEquals("https://isure.stream.qqmusic.qq.com/C400003Song.m4a?vkey=xyz", url)
        val vkeyBody = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("987654", vkeyBody.getJSONObject("req_0").getJSONObject("param").getString("guid"))
    }

    @Test
    fun officialPlaylistUsesReportedTotalAndAdvancesByRawRows() {
        val rows = JSONArray().put(JSONObject().put("id", 1))
        for (id in 2..100) rows.put(JSONObject().put("id", id).put("mid", "mid$id"))
        val data = JSONObject().put("total_song_num", 101).put("hasmore", 1).put("songlist", rows)
        reply(JSONObject().put("req_0", JSONObject().put("code", 0).put("data", data)).toString())

        val first = official.playlistSongs(42, 0, customApi::parseSongs)
        assertEquals((2L..100L).toList(), first.items.map { it.id })
        assertEquals(100, first.nextOffset)
        assertEquals(101, first.total)
        assertTrue(first.hasMore)
        val firstRequest = JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("req_0").getJSONObject("param")
        assertEquals(0, firstRequest.getInt("song_begin"))
        assertEquals(100, firstRequest.getInt("song_num"))

        reply("""{"req_0":{"code":0,"data":{"total_song_num":101,"hasmore":0,"songlist":[{"id":101,"mid":"mid101"}]}}}""")
        val last = official.playlistSongs(42, first.nextOffset, customApi::parseSongs)
        assertEquals(101L, last.items.single().id)
        assertEquals(101, last.nextOffset)
        assertEquals(101, last.total)
        assertFalse(last.hasMore)
        val lastRequest = JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("req_0").getJSONObject("param")
        assertEquals(100, lastRequest.getInt("song_begin"))
    }

    @Test
    fun officialPlaylistFallbackRequestsTheSameOffset() {
        reply("""{"req_0":{"code":1}}""")
        reply("""{"code":0,"cdlist":[{"total_song_num":101,"songlist":[{"id":101,"mid":"mid101"}]}]}""")

        val page = official.playlistSongs(42, 100, customApi::parseSongs)
        assertEquals(101L, page.items.single().id)
        assertEquals(101, page.total)
        assertFalse(page.hasMore)
        server.takeRequest()
        val fallback = server.takeRequest().requestUrl!!
        assertEquals("100", fallback.queryParameter("song_begin"))
        assertEquals("100", fallback.queryParameter("song_num"))
    }

    @Test
    fun officialWechatLoginUsesMusicIdentityAndBothCsrfTokens() {
        val cookie = "uin=o10086; wxuin=1152921504606846976; wxopenid=wechat; login_type=2; qqmusic_key=music; skey=legacy"
        val base = "http://127.0.0.1:${server.port}"
        val wechat = OfficialQqClient({ cookie }, { "10086" }, OkHttpClient(), base, base)
        reply("""{"code":0,"data":{"creator":{"uin":"1152921504606846976","nick":"WeChat"}}}""")
        assertEquals(1152921504606846976L, wechat.account().userId)
        val request = server.takeRequest()
        assertEquals(cookie, request.getHeader("Cookie"))
        assertEquals("1152921504606846976", request.requestUrl!!.queryParameter("uin"))
        assertEquals("1152921504606846976", request.requestUrl!!.queryParameter("loginUin"))
        val session = QqSession(cookie)
        assertEquals(session.gtk().toString(), request.requestUrl!!.queryParameter("g_tk"))
        assertEquals(session.gtk(modern = true).toString(), request.requestUrl!!.queryParameter("g_tk_new_20200303"))

        reply("""{"code":0,"req_1":{"data":{}}}""")
        wechat.search("test", 0, 30, customApi::parseSongs)
        val comm = JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("comm")
        assertEquals("1152921504606846976", comm.getString("uin"))
        assertEquals(session.gtk(), comm.getLong("g_tk"))
        assertEquals(session.gtk(modern = true), comm.getLong("g_tk_new_20200303"))
    }

    @Test
    fun officialLoginStillRejectsExpiredSessions() {
        for (code in listOf(1000, 200003)) {
            reply("""{"code":$code}""")
            try {
                official.account()
                fail("Expected expired session")
            } catch (expected: CloudApiException) {
                assertEquals(301, expected.status)
            }
        }
    }

    @Test
    fun officialLoginRejectsMissingProfileInsteadOfSavingAnAccount() {
        reply("""{"code":0}""")
        try {
            official.account()
            fail("Expected invalid profile")
        } catch (expected: IOException) {
            assertEquals("INVALID_RESPONSE", expected.message)
        }
    }

    @Test
    fun customAndOfficialArtistAlbumsAndTrackListsClassifyConsistently() = runBlocking {
        reply("""{"result":100,"data":{"total":2,"list":[{"albumID":201,"albumMID":"00Alb1","albumName":"单曲误标专辑","singerName":"歌手","albumtype":"专辑","song_count":2,"pubTime":"2026-05-01"},{"albumID":202,"albumMID":"00Alb2","albumName":"完整专辑","singerName":"歌手","albumtype":"","song_count":10,"pubTime":"2025-10-01"}]}}""")
        val customPage = customApi.artistAlbums("00Singer1")
        assertEquals(2, customPage.items.size)
        assertEquals(PROVIDER_QQ, customPage.items[0].provider)
        assertEquals("https://y.qq.com/music/photo_new/T002R500x500M00000Alb1.jpg", customPage.items[0].artwork)
        assertEquals("/singer/album?singermid=00Singer1&pageNo=1&pageSize=30", server.takeRequest().path)

        reply("""{"result":100,"data":{"list":[{"songid":1,"songmid":"00S1","songname":"主打歌","singer":[{"name":"歌手"}],"albummid":"00Alb1","albumname":"单曲误标专辑","interval":210},{"songid":2,"songmid":"00S2","songname":"主打歌 (伴奏)","singer":[{"name":"歌手"}],"albummid":"00Alb1","albumname":"单曲误标专辑","interval":210}]}}""")
        val customTracks = customApi.albumTracks("00Alb1")
        assertEquals(2, customTracks.size)
        assertEquals(ArtistReleaseCategory.SINGLE_OR_EP, classifyArtistRelease(customPage.items[0].copy(tracks = customTracks)).category)
        assertEquals(ArtistReleaseCategory.ALBUM, classifyArtistRelease(customPage.items[1]).category)
        assertEquals("/album/songs?albummid=00Alb1", server.takeRequest().path)

        reply("""{"code":0,"req_0":{"data":{"total":1,"albumList":[{"albumID":301,"albumMid":"00Alb3","albumName":"五首长曲专辑","singerName":"歌手","albumType":"EP","totalNum":5,"publishDate":"2024-01-01"}]}}}""")
        val officialAlbums = official.artistAlbums("00Singer1", 0, 30, customApi::parseAlbums)
        assertEquals(1, officialAlbums.items.size)
        val albumListBody = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("GetAlbumList", albumListBody.getJSONObject("req_0").getString("method"))

        reply("""{"code":0,"req_0":{"data":{"songList":[{"songInfo":{"id":11,"mid":"00M1","name":"Part 1","singer":[{"name":"歌手"}],"album":{"mid":"00Alb3","name":"五首长曲专辑"},"interval":420}},{"songInfo":{"id":12,"mid":"00M2","name":"Part 2","singer":[{"name":"歌手"}],"album":{"mid":"00Alb3","name":"五首长曲专辑"},"interval":420}},{"songInfo":{"id":13,"mid":"00M3","name":"Part 3","singer":[{"name":"歌手"}],"album":{"mid":"00Alb3","name":"五首长曲专辑"},"interval":420}},{"songInfo":{"id":14,"mid":"00M4","name":"Part 4","singer":[{"name":"歌手"}],"album":{"mid":"00Alb3","name":"五首长曲专辑"},"interval":420}},{"songInfo":{"id":15,"mid":"00M5","name":"Part 5","singer":[{"name":"歌手"}],"album":{"mid":"00Alb3","name":"五首长曲专辑"},"interval":420}}]}}}""")
        val officialTracks = official.albumTracks("00Alb3", customApi::parseSongs)
        assertEquals(5, officialTracks.size)
        assertEquals(ArtistReleaseCategory.ALBUM, classifyArtistRelease(officialAlbums.items[0].copy(tracks = officialTracks)).category)
        val songListBody = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("GetAlbumSongList", songListBody.getJSONObject("req_0").getString("method"))
    }

    @Test
    fun officialAndCustomFetchQualitiesAndResolveRequestedTier() = runBlocking {
        reply("""{"code":0,"songinfo":{"code":0,"data":{"track_info":{"mid":"003Song","interval":240,"file":{"media_mid":"003Media","size_128mp3":3840000,"size_192ogg":5760000,"size_320mp3":9600000,"size_flac":28800000,"size_hires":72000000,"size_new":[90000000,60000000,75000000]}}}}}""")
        val officialQualities = official.qualityDetails("003Song")
        assertEquals(
            listOf(
                btm.m.auraplayer.playback.StreamQuality.STANDARD,
                btm.m.auraplayer.playback.StreamQuality.HIGHER,
                btm.m.auraplayer.playback.StreamQuality.HIGH,
                btm.m.auraplayer.playback.StreamQuality.LOSSLESS,
                btm.m.auraplayer.playback.StreamQuality.HIRES,
                btm.m.auraplayer.playback.StreamQuality.SPATIAL,
                btm.m.auraplayer.playback.StreamQuality.VIVID,
                btm.m.auraplayer.playback.StreamQuality.MASTER,
            ),
            officialQualities.map { it.quality },
        )
        val detailBody = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("get_song_detail_yqq", detailBody.getJSONObject("songinfo").getString("method"))

        reply("""{"code":0,"req_0":{"data":{"sip":["http://isure.stream.qqmusic.qq.com/"],"midurlinfo":[{"purl":"F000003Media.flac?vkey=flac"}]}}}""")
        val flacUrl = official.resolveBlocking("003Song", "lossless")
        assertEquals("https://isure.stream.qqmusic.qq.com/F000003Media.flac?vkey=flac", flacUrl)
        val vkeyReq = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("F000003Media.flac", vkeyReq.getJSONObject("req_0").getJSONObject("param").getJSONArray("filename").getString(0))
        assertEquals("lossless", btm.m.auraplayer.playback.PlaybackStreams.qqRecords["003Song"]?.level)

        reply("""{"result":100,"data":{"track_info":{"mid":"004Custom","interval":200,"file":{"media_mid":"004Custom","size_128mp3":3200000,"size_320mp3":8000000,"size_flac":24000000}}}}""")
        val customQualities = customApi.qualityDetails("004Custom")
        assertEquals(listOf("standard", "exhigh", "lossless"), customQualities.map { it.quality.level })
        assertEquals("/song?songmid=004Custom", server.takeRequest().path)

        reply("""{"result":100,"data":"http://isure.stream.qqmusic.qq.com/M800004Custom.mp3?vkey=320"}""")
        val custom320 = customApi.resolveBlocking("004Custom", "exhigh")
        assertEquals("https://isure.stream.qqmusic.qq.com/M800004Custom.mp3?vkey=320", custom320)
        assertEquals("/song/url?id=004Custom&type=320", server.takeRequest().path)
        assertEquals("exhigh", btm.m.auraplayer.playback.PlaybackStreams.qqRecords["004Custom"]?.level)
    }

    @Test
    fun officialCommentWriteSendsAddReplyAndDelBlocks() {
        reply("""{"code":0,"req_0":{"code":0,"data":{"SubCode":0,"AddedCmId":"c_new","ParentCmId":"c_root","Floor":{"Num":1}}}}""")
        assertEquals("c_new", official.addComment(42L, "好听"))
        val addReq = server.takeRequest()
        assertEquals("/cgi-bin/musicu.fcg", addReq.path)
        assertTrue(addReq.getHeader("Cookie")!!.contains("qqmusic_key=secret"))
        val addBody = JSONObject(addReq.body.readUtf8()).getJSONObject("req_0")
        assertEquals("music.globalComment.CommentWriteServer", addBody.getString("module"))
        assertEquals("AddComment", addBody.getString("method"))
        val addParam = addBody.getJSONObject("param")
        assertEquals("好听", addParam.getString("Content"))
        assertEquals("42", addParam.getString("BizId"))
        assertEquals(1, addParam.getInt("BizType"))
        assertEquals(2, addParam.getInt("BizSubType"))
        assertFalse(addParam.has("RepliedCmId"))

        reply("""{"code":0,"req_0":{"code":0,"data":{"SubCode":0,"AddedCmId":"c_reply"}}}""")
        assertEquals("c_reply", official.addComment(42L, "回复", "c_root"))
        val replyParam = JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("req_0").getJSONObject("param")
        assertEquals("c_root", replyParam.getString("RepliedCmId"))
        assertEquals("回复", replyParam.getString("Content"))

        reply("""{"code":0,"req_0":{"code":0,"data":{"SubCode":0}}}""")
        assertTrue(official.deleteComment("c_new"))
        val delBody = JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("req_0")
        assertEquals("DelComment", delBody.getString("method"))
        assertEquals("c_new", delBody.getJSONObject("param").getString("CommentId"))
    }

    @Test
    fun officialCommentWriteSurfacesSubCodeAndVerification() {
        reply("""{"code":0,"req_0":{"code":0,"data":{"SubCode":1001,"Msg":"评论太频繁"}}}""")
        try {
            official.addComment(42L, "好听")
            fail("Expected SubCode failure")
        } catch (expected: CloudApiException) {
            assertEquals(1001, expected.status)
            assertEquals("评论太频繁", expected.message)
        }
        reply("""{"code":0,"req_0":{"code":0,"data":{"SubCode":0,"AddedCmId":"c1","VerifyUrl":"https://y.qq.com/verify"}}}""")
        try {
            official.addComment(42L, "好听")
            fail("Expected verification requirement")
        } catch (expected: CloudApiException) {
            assertEquals(402, expected.status)
            assertEquals("QQ_COMMENT_VERIFY", expected.message)
        }
        reply("""{"code":0,"req_0":{"code":0,"data":{"SubCode":0}}}""")
        val anon = OfficialQqClient({ "" }, { "" }, OkHttpClient(), "http://127.0.0.1:${server.port}", "http://127.0.0.1:${server.port}")
        try {
            anon.addComment(42L, "好听")
            fail("Expected login requirement")
        } catch (expected: CloudApiException) {
            assertEquals(301, expected.status)
        }
    }

    @Test
    fun officialOwnedPlaylistsReadsDirIdAndTid() {
        reply(
            """{"code":0,"req_0":{"code":0,"data":{"v_playlist":[
                {"dirId":201,"tid":9999,"dirName":"我喜欢","songNum":5,"dirShow":2,"picUrl":"http://y.gtimg.cn/liked.jpg"},
                {"dirId":3001,"tid":5001,"dirName":"我的歌单","songNum":3,"dirShow":1,"picUrl":""}
            ]}}}""",
        )
        val lists = official.ownedPlaylists()
        assertEquals(2, lists.size)
        val liked = lists[0]
        assertEquals(9999L, liked.id)
        assertEquals(201L, liked.dirId)
        assertEquals("我喜欢", liked.name)
        assertEquals(5, liked.count)
        assertEquals(5, liked.specialType)
        assertEquals(PROVIDER_QQ, liked.provider)
        assertEquals(10086L, liked.creatorId)
        assertEquals("https://y.gtimg.cn/liked.jpg", liked.artwork)
        val mine = lists[1]
        assertEquals(5001L, mine.id)
        assertEquals(3001L, mine.dirId)
        assertEquals("我的歌单", mine.name)
        assertEquals(0, mine.specialType)

        val request = server.takeRequest()
        assertEquals("/cgi-bin/musicu.fcg", request.path)
        val body = JSONObject(request.body.readUtf8())
        val comm = body.getJSONObject("comm")
        assertEquals("10086", comm.getString("uin"))
        assertEquals("yqq.json", comm.getString("platform"))
        assertEquals(4747474, comm.getInt("cv"))
        assertEquals(24, comm.getInt("ct"))
        assertEquals("json", comm.getString("format"))
        assertEquals("UTF-8", comm.getString("inCharset"))
        assertEquals("UTF-8", comm.getString("outCharset"))
        assertEquals(QqSession("uin=o10086; qqmusic_key=secret; pgv_pvid=987654").gtk(), comm.getLong("g_tk"))
        val block = body.getJSONObject("req_0")
        assertEquals("music.musicasset.PlaylistBaseRead", block.getString("module"))
        assertEquals("GetPlaylistByUin", block.getString("method"))
        val param = block.getJSONObject("param")
        assertEquals("10086", param.getString("uin"))
        assertEquals(false, param.getBoolean("bWithoutStatus"))
    }

    @Test
    fun officialPlaylistsPrefersOwnedDirIdsThenAppendsCollected() {
        reply(
            """{"code":0,"req_0":{"code":0,"data":{"v_playlist":[
                {"dirId":201,"tid":9999,"dirName":"我喜欢","songNum":5},
                {"dirId":3001,"tid":5001,"dirName":"我的歌单","songNum":3}
            ]}}}""",
        )
        reply("""{"code":0,"data":{"cdlist":[{"dissid":7001,"dissname":"收藏歌单","songnum":12,"logo":"http://y.gtimg.cn/col.jpg"}]}}""")
        val page = official.playlists()
        assertEquals(listOf(9999L, 5001L, 7001L), page.items.map { it.id })
        assertEquals(listOf(201L, 3001L, 0L), page.items.map { it.dirId })
        assertEquals(5, page.items[0].specialType)
        assertEquals(PROVIDER_QQ, page.items[2].provider)
        assertEquals("https://y.gtimg.cn/col.jpg", page.items[2].artwork)
        assertEquals(3, page.items.size)

        server.takeRequest()
        val collected = server.takeRequest().requestUrl!!
        assertTrue(collected.encodedPath.endsWith("/fav/fcgi-bin/fcg_get_profile_order_asset.fcg"))
        assertEquals("10086", collected.queryParameter("userid"))
        assertEquals("3", collected.queryParameter("reqtype"))
        assertEquals(QqSession("uin=o10086; qqmusic_key=secret").gtk().toString(), collected.queryParameter("g_tk"))
    }

    @Test
    fun officialPlaylistsFallsBackWhenMusicassetFails() {
        // Owned route rejected -> legacy profile/created routes must still supply playlists.
        reply("""{"code":0,"req_0":{"code":1,"message":"unknown module"}}""")
        reply("""{"code":0,"data":{"mymusic":[{"id":9999,"title":"我喜欢","num0":4,"picurl":"http://y.gtimg.cn/liked.jpg"}]}}""")
        reply("""{"code":0,"data":{"disslist":[{"tid":5001,"diss_name":"自建列表","song_cnt":2,"dirid":301}]}}""")
        reply("""{"code":0,"data":{"cdlist":[]}}""")
        val page = official.playlists()
        assertEquals(listOf(9999L, 5001L), page.items.map { it.id })
        assertEquals(201L, page.items[0].dirId)
        assertEquals(5, page.items[0].specialType)
        assertEquals(0, page.items[1].dirId)
        assertEquals(4, page.items[0].count)
        assertEquals(2, page.items[1].count)
        server.takeRequest()
        assertTrue(server.takeRequest().path!!.startsWith("/rsc/fcgi-bin/fcg_get_profile_homepage.fcg"))
        assertTrue(server.takeRequest().path!!.startsWith("/rsc/fcgi-bin/fcg_user_created_diss"))
        assertTrue(server.takeRequest().path!!.startsWith("/fav/fcgi-bin/fcg_get_profile_order_asset.fcg"))
    }

    @Test
    fun officialResolveTrackRefsUsesCgiGetTrackInfoAndChunksMids() {
        reply("""{"code":0,"req_0":{"code":0,"data":{"tracks":[{"id":123,"mid":"midA","type":0},{"id":456,"mid":"midB","type":1}]}}}""")
        val refs = official.resolveTrackRefs(listOf("midA", "midB", "midA", " "))
        assertEquals(2, refs.size)
        assertEquals(OfficialQqClient.QqTrackRef(123L, 0), refs["midA"])
        assertEquals(OfficialQqClient.QqTrackRef(456L, 1), refs["midB"])
        val request = server.takeRequest()
        assertEquals("/cgi-bin/musicu.fcg", request.path)
        val body = JSONObject(request.body.readUtf8()).getJSONObject("req_0")
        assertEquals("music.trackInfo.UniformRuleCtrl", body.getString("module"))
        assertEquals("CgiGetTrackInfo", body.getString("method"))
        val param = body.getJSONObject("param")
        assertEquals(listOf("midA", "midB"), param.getJSONArray("mids").let { a -> (0 until a.length()).map { a.getString(it) } })
        assertEquals(listOf(0, 0), param.getJSONArray("types").let { a -> (0 until a.length()).map { a.getInt(it) } })
        assertEquals(listOf(0, 0), param.getJSONArray("modify_stamp").let { a -> (0 until a.length()).map { a.getInt(it) } })
        assertEquals(0, param.getInt("ctx"))
        assertEquals(1, param.getInt("client"))

        val mids = (1..51).map { "m$it" }
        reply("""{"code":0,"req_0":{"code":0,"data":{"tracks":[]}}}""")
        reply("""{"code":0,"req_0":{"code":0,"data":{"tracks":[{"id":7,"mid":"m51","type":0}]}}}""")
        val chunked = official.resolveTrackRefs(mids)
        assertEquals(OfficialQqClient.QqTrackRef(7L, 0), chunked["m51"])
        val first = JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("req_0").getJSONObject("param")
        assertEquals(50, first.getJSONArray("mids").length())
        val second = JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("req_0").getJSONObject("param")
        assertEquals(listOf("m51"), second.getJSONArray("mids").let { a -> (0 until a.length()).map { a.getString(it) } })
    }

    @Test
    fun officialCreatePlaylistChecksSessionNameAndSafety() {
        val anon = OfficialQqClient({ "" }, { "" }, OkHttpClient(), "http://127.0.0.1:${server.port}", "http://127.0.0.1:${server.port}")
        try {
            anon.createPlaylist("名字")
            fail("Expected login requirement")
        } catch (expected: CloudApiException) {
            assertEquals(301, expected.status)
        }
        try {
            official.createPlaylist("   ")
            fail("Expected empty-name rejection")
        } catch (expected: CloudApiException) {
            assertEquals(400, expected.status)
            assertEquals("QQ_NAME_EMPTY", expected.message)
        }
        assertEquals(0, server.requestCount)

        reply("""{"code":0,"req_0":{"code":0,"data":{"result":{"bSafetyHitName":true,"dirId":0,"tid":0}}}}""")
        try {
            official.createPlaylist("违规名字")
            fail("Expected safety rejection")
        } catch (expected: CloudApiException) {
            assertEquals(403, expected.status)
            assertEquals("QQ_NAME_REJECTED", expected.message)
        }
        val block = JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("req_0")
        assertEquals("music.musicasset.PlaylistBaseWrite", block.getString("module"))
        assertEquals("AddPlaylist", block.getString("method"))
        assertEquals("违规名字", block.getJSONObject("param").getString("dirName"))

        reply("""{"code":0,"req_0":{"code":0,"data":{"result":{"bSafetyHitName":false,"dirId":3001,"tid":5001}}}}""")
        val created = official.createPlaylist("  新歌单  ")
        assertEquals(5001L, created.id)
        assertEquals(3001L, created.dirId)
        assertEquals("新歌单", created.name)
        assertEquals(0, created.count)
        assertEquals(PROVIDER_QQ, created.provider)
        assertEquals(10086L, created.creatorId)
        assertEquals("新歌单", JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("req_0").getJSONObject("param").getString("dirName"))
    }

    @Test
    fun officialAddSongsToPlaylistRejectsLikedChunksAndCountsExisted() {
        val ref = OfficialQqClient.QqTrackRef(1L, 0)
        for (dirId in listOf(0L, 201L, 206L)) {
            try {
                official.addSongsToPlaylist(dirId, listOf(ref))
                fail("Expected read-only rejection for dirId $dirId")
            } catch (expected: CloudApiException) {
                assertEquals(80105, expected.status)
                assertEquals("QQ_LIKED_READONLY", expected.message)
            }
        }
        try {
            official.removeSongsFromPlaylist(201L, listOf(ref))
            fail("Expected read-only rejection")
        } catch (expected: CloudApiException) {
            assertEquals(80105, expected.status)
        }
        assertEquals(0, server.requestCount)

        val refs = (1L..21L).map { OfficialQqClient.QqTrackRef(it, 0) }
        reply(
            """{"code":0,"req_0":{"code":0,"data":{"result":{"songlist":[
                {"songType":0,"songId":1,"existed":true},
                {"songType":0,"songId":2,"existed":false}
            ]}}}}""",
        )
        reply("""{"code":0,"req_0":{"code":0,"data":{"result":{"songlist":[]}}}}""")
        assertEquals(20, official.addSongsToPlaylist(3001L, refs + refs.first()))
        val first = JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("req_0")
        assertEquals("music.musicasset.PlaylistDetailWrite", first.getString("module"))
        assertEquals("AddSonglist", first.getString("method"))
        val firstParam = first.getJSONObject("param")
        assertEquals(3001L, firstParam.getLong("dirId"))
        val firstSongs = firstParam.getJSONArray("v_songInfo")
        assertEquals(20, firstSongs.length())
        assertEquals(0, firstSongs.getJSONObject(0).getInt("songType"))
        assertEquals(1L, firstSongs.getJSONObject(0).getLong("songId"))
        assertEquals(20L, firstSongs.getJSONObject(19).getLong("songId"))
        val secondParam = JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("req_0").getJSONObject("param")
        assertEquals(1, secondParam.getJSONArray("v_songInfo").length())
        assertEquals(21L, secondParam.getJSONArray("v_songInfo").getJSONObject(0).getLong("songId"))
    }

    @Test
    fun officialRemoveSongsFromPlaylistRequiresChangedDirId() {
        val refs = listOf(OfficialQqClient.QqTrackRef(11L, 0), OfficialQqClient.QqTrackRef(12L, 1))
        reply("""{"code":0,"req_0":{"code":0,"data":{"result":{"dirId":3001}}}}""")
        assertTrue(official.removeSongsFromPlaylist(3001L, refs))
        val block = JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("req_0")
        assertEquals("music.musicasset.PlaylistDetailWrite", block.getString("module"))
        assertEquals("DelSonglist", block.getString("method"))
        val param = block.getJSONObject("param")
        assertEquals(3001L, param.getLong("dirId"))
        assertEquals(1, param.getJSONArray("v_songInfo").getJSONObject(1).getInt("songType"))
        assertEquals(12L, param.getJSONArray("v_songInfo").getJSONObject(1).getLong("songId"))

        reply("""{"code":0,"req_0":{"code":0,"data":{"result":{"dirId":0}}}}""")
        assertFalse(official.removeSongsFromPlaylist(3001L, refs))
        assertEquals(3001L, JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("req_0").getJSONObject("param").getLong("dirId"))
    }

    @Test
    fun officialCatalogErrorsMapAuthRiskSignAndLikedRefused() {
        fun expect(status: Int, message: String? = null, block: () -> Unit = { official.ownedPlaylists() }) {
            try {
                block()
                fail("Expected CloudApiException $status")
            } catch (expected: CloudApiException) {
                assertEquals(status, expected.status)
                if (message != null) assertEquals(message, expected.message)
            }
        }
        for (code in listOf(1000, 104400, 104401)) {
            reply("""{"code":0,"req_0":{"code":$code}}""")
            expect(301, "SESSION_EXPIRED")
        }
        reply("""{"code":0,"req_0":{"code":2001,"message":"risk"}}""")
        expect(429, "QQ_RISK_CONTROL")
        reply("""{"code":0,"req_0":{"code":2000,"message":"sign"}}""")
        expect(2000, "QQ_SIGN_REQUIRED")
        reply("""{"code":0,"req_0":{"code":80105,"message":"refused"}}""")
        expect(80105, "QQ_LIKED_REFUSED")
        reply("""{"code":0,"req_0":{"code":0,"data":{"retCode":2001,"msg":"risk"}}}""")
        expect(429, "QQ_RISK_CONTROL")
        reply("""{"code":0,"req_0":{"code":0,"data":{"retCode":80105,"msg":"refused"}}}""")
        expect(80105, "QQ_LIKED_REFUSED")
        reply("""{"code":0,"req_0":{"code":42,"message":"未知错误"}}""")
        expect(42, "未知错误")
        reply("""{"code":1000}""")
        expect(301, "SESSION_EXPIRED")
    }

    @Test fun customOpaqueUrlUsesTheWinningRequestNotTheOriginalTier() {
        reply("""{"result":100,"data":""}""")
        reply("""{"result":100,"data":""}""")
        reply("""{"result":100,"data":"https://example.org/no-extension"}""")
        val first=customApi.resolveAudioBlocking("customOpaque","hires")
        assertEquals("standard",first.info.level)
        reply("""{"result":100,"data":"https://example.org/better.flac"}""")
        val second=customApi.resolveAudioBlocking("customOpaque","hires")
        assertEquals("lossless",second.info.level)
        assertEquals(4,server.requestCount)
    }
    @Test fun oldQqAddressFailureMustNotEvictItsReplacement() {
        reply("""{"result":100,"data":"https://example.org/one.mp3"}""")
        reply("""{"result":100,"data":"https://example.org/two.mp3"}""")
        val old = customApi.resolveAudioBlocking("oldQQ").url
        customApi.forgetAudioUrl("oldQQ","standard",old)
        val current = customApi.resolveAudioBlocking("oldQQ").url
        customApi.forgetAudioUrl("oldQQ","standard",old)
        reply("""{"result":100,"data":""}""")
        assertEquals(current,customApi.resolveAudioBlocking("oldQQ").url)
        assertEquals(2,server.requestCount)
    }

}
