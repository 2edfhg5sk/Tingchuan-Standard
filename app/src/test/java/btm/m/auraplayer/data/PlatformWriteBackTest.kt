package btm.m.auraplayer.data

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
import java.security.MessageDigest

/**
 * 各平台播放记录 / 红心回传（对齐 Sollin 插件协议）的可测性单测：
 * - QQ：zzcSign 向量、签名通道 musics.fcg + musicu.fcg 回退、登录态错误映射
 * - 波点：排序 JSON 与带 body 的签名向量
 * - 酷我：web 播放日志明文
 * - 汽水：PC 上报接口与 mcs applog 纯函数 / MockWebServer
 */
class PlatformWriteBackTest {
    private lateinit var server: MockWebServer
    private lateinit var official: OfficialQqClient
    private var originalSodaBase = SodaClient.apiBase
    private var originalMcUrl = SodaClient.mcsUrl

    private val cookie = "uin=o10086; qqmusic_key=secret; pgv_pvid=987654"

    @Before fun setUp() {
        server = MockWebServer().apply { start(InetAddress.getByName("127.0.0.1"), 0) }
        val base = "http://127.0.0.1:${server.port}"
        official = OfficialQqClient({ cookie }, { "" }, OkHttpClient(), base, base)
        SodaClient.apiBase = server.url("/").toString().trimEnd('/')
        SodaClient.mcsUrl = server.url("/v1/json").toString()
    }

    @After fun tearDown() {
        server.shutdown()
        SodaClient.apiBase = originalSodaBase
        SodaClient.mcsUrl = originalMcUrl
    }

    private fun reply(json: String, code: Int = 200) {
        server.enqueue(MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(json))
    }

    private fun md5Upper(text: String): String = MessageDigest.getInstance("MD5")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02X".format(it) }

    // ── QQ 音乐 ──

    @Test fun zzcSignMatchesPluginVectors() {
        assertEquals("zzcf0e03e5gx4qeiq5cfgdyqwu7sdqfsb5fro3aa45053", official.zzcSign(""))
        assertEquals("zzcfa14dde89n1iwax0l5rimr0qwjexceiov4daaee8d6", official.zzcSign("hello"))
        assertEquals(
            "zzcdff300d5klgzrrkna296zogbmjilkrxt7a0d20d865",
            official.zzcSign("""{"comm":{"ct":24,"cv":1800},"req_0":{"module":"music.musicasset.PlaylistDetailWrite","method":"AddSonglist","param":{"dirId":201}}}"""),
        )
        assertEquals("zzc3166290jd1nz3cioczdlt422xj6dtguw2d2b0cee", official.zzcSign("abc123_XYZ"))
    }

    @Test fun txAuthErrorCodeTableAndMessage() {
        for (code in listOf(1000, 2000, 100001, 100002, 20200, 104400, 104401)) {
            assertTrue("code=$code", official.isTxAuthErrorCode(code))
        }
        assertFalse(official.isTxAuthErrorCode(0))
        assertFalse(official.isTxAuthErrorCode(2001))
        assertTrue(official.isTxAuthErrorCode(42, "未登录"))
        assertTrue(official.isTxAuthErrorCode(42, "musickey expired"))
        assertTrue(official.isTxAuthErrorCode(42, "not login"))
        assertFalse(official.isTxAuthErrorCode(42, "busy"))
    }

    @Test fun numericSongIdUsesSignedChannelThenCaches() {
        reply("""{"detail":{"data":{"track_info":{"id":123456}}}}""")
        assertEquals(123456L, official.numericSongId("0039MnYb0qxYhV"))
        val req = server.takeRequest()
        assertEquals("/cgi-bin/musics.fcg", req.requestUrl!!.encodedPath)
        assertTrue(req.requestUrl!!.queryParameter("sign")!!.startsWith("zzc"))
        assertEquals("QQMusic 14090508(android 12)", req.getHeader("User-Agent"))
        assertEquals(cookie, req.getHeader("Cookie"))
        val body = JSONObject(req.body.readUtf8())
        assertEquals("music.pf_song_detail_svr", body.getJSONObject("detail").getString("module"))
        assertEquals("get_song_detail_yqq", body.getJSONObject("detail").getString("method"))
        assertEquals("0039MnYb0qxYhV", body.getJSONObject("detail").getJSONObject("param").getString("song_mid"))
        // 缓存命中：不再发请求
        assertEquals(123456L, official.numericSongId("0039MnYb0qxYhV"))
        assertEquals(1, server.requestCount)
        // 纯数字直接返回
        assertEquals(987654L, official.numericSongId("987654"))
        assertEquals(1, server.requestCount)
    }

    @Test fun numericSongIdFallsBackToMusicuWhenSignedFails() {
        reply("""{"detail":{"data":{}}}""")
        reply("""{"code":0,"req_0":{"code":0,"data":{"track_info":{"id":777}}}}""")
        assertEquals(777L, official.numericSongId("002Mid"))
        assertEquals("/cgi-bin/musics.fcg", server.takeRequest().requestUrl!!.encodedPath)
        assertEquals("/cgi-bin/musicu.fcg", server.takeRequest().requestUrl!!.encodedPath)
    }

    @Test fun reportPlayRecentlyPostsSignedModuleWithItemFields() {
        reply("""{"req_0":{"code":0,"data":{"ret":0}}}""")
        assertTrue(official.reportPlayRecently(123456L, "0039MnYb0qxYhV", 1797378570L))
        val req = server.takeRequest()
        assertEquals("/cgi-bin/musics.fcg", req.requestUrl!!.encodedPath)
        val raw = req.body.readUtf8()
        assertEquals(official.zzcSign(raw), req.requestUrl!!.queryParameter("sign"))
        val body = JSONObject(raw)
        assertEquals(24, body.getJSONObject("comm").getInt("ct"))
        assertEquals(1800, body.getJSONObject("comm").getInt("cv"))
        val req0 = body.getJSONObject("req_0")
        assertEquals("music.musicasset.PlayRecentlyWrite", req0.getString("module"))
        assertEquals("ReportPlayRecentlyInfo", req0.getString("method"))
        val item = req0.getJSONObject("param").getJSONArray("data").getJSONObject(0)
        assertEquals("123456", item.getString("id"))
        assertEquals(2, item.getInt("type"))
        assertEquals(1797378570L, item.getLong("lastTime"))
        assertEquals(1, item.getInt("listenCnt"))
        assertEquals("0039MnYb0qxYhV", item.getString("auxillaryID"))
    }

    @Test fun reportPlayRecentlyOmitsAuxIdForNumericMidAndRejectsUnauthed() {
        val anon = OfficialQqClient({ "" }, { "" }, OkHttpClient(), "http://127.0.0.1:${server.port}", "http://127.0.0.1:${server.port}")
        assertFalse(anon.reportPlayRecently(123L, "003Mid", 100L))
        assertEquals(0, server.requestCount)
        assertFalse(official.reportPlayRecently(0L, "003Mid", 100L))
        reply("""{"req_0":{"code":0,"data":{"ret":0}}}""")
        assertTrue(official.reportPlayRecently(456L, "456", 0L))
        val item = JSONObject(server.takeRequest().body.readUtf8())
            .getJSONObject("req_0").getJSONObject("param").getJSONArray("data").getJSONObject(0)
        assertFalse(item.has("auxillaryID"))
        assertTrue(item.getLong("lastTime") >= 1L)
    }

    @Test fun reportPlayRecentlyAuthErrorDoesNotFallBack() {
        reply("""{"req_0":{"code":1000,"message":"未登录"}}""")
        assertFalse(official.reportPlayRecently(123L, "003Mid", 100L))
        assertEquals(1, server.requestCount)
    }

    @Test fun reportPlayRecentlyFallsBackToUnsignedMusicuWhenSignRejected() {
        reply("""{"req_0":{"code":2000,"message":"sign"}}""")
        reply("""{"code":0,"req_0":{"code":0,"data":{"ret":0}}}""")
        assertTrue(official.reportPlayRecently(123L, "003Mid", 100L))
        assertEquals("/cgi-bin/musics.fcg", server.takeRequest().requestUrl!!.encodedPath)
        assertEquals("/cgi-bin/musicu.fcg", server.takeRequest().requestUrl!!.encodedPath)
    }

    @Test fun setLikedAddsAndRemovesViaSignedPlaylistChannel() {
        // ownedPlaylists() 返回空歌单 → 使用默认 dirId 201，不带 tid
        reply("""{"code":0,"req_0":{"code":0,"data":{"v_playlist":[]}}}""")
        reply("""{"req_0":{"code":0,"data":{}}}""")
        assertTrue(official.setLiked(123456L, true))
        val listReq = server.takeRequest()
        assertEquals("/cgi-bin/musicu.fcg", listReq.requestUrl!!.encodedPath)
        val signedReq = server.takeRequest()
        assertEquals("/cgi-bin/musics.fcg", signedReq.requestUrl!!.encodedPath)
        val body = JSONObject(signedReq.body.readUtf8())
        val req0 = body.getJSONObject("req_0")
        assertEquals("music.musicasset.PlaylistDetailWrite", req0.getString("module"))
        assertEquals("AddSonglist", req0.getString("method"))
        val param = req0.getJSONObject("param")
        assertEquals(201L, param.getLong("dirId"))
        assertFalse(param.has("tid"))
        assertTrue(param.getBoolean("bFmtUtf8"))
        assertEquals(123456L, param.getJSONArray("v_songInfo").getJSONObject(0).getLong("songId"))
        assertEquals(0, param.getJSONArray("v_songInfo").getJSONObject(0).getInt("songType"))

        reply("""{"code":0,"req_0":{"code":0,"data":{"v_playlist":[{"dirId":201,"tid":201,"dirName":"我喜欢","songNum":10}]}}}""")
        reply("""{"req_0":{"code":0,"data":{}}}""")
        assertTrue(official.setLiked(123456L, false))
        assertEquals("/cgi-bin/musicu.fcg", server.takeRequest().requestUrl!!.encodedPath)
        val delReq = server.takeRequest()
        assertEquals("/cgi-bin/musics.fcg", delReq.requestUrl!!.encodedPath)
        val delRoot = JSONObject(delReq.body.readUtf8()).getJSONObject("req_0")
        assertEquals("DelSonglist", delRoot.getString("method"))
        val delParam = delRoot.getJSONObject("param")
        assertEquals(201L, delParam.getLong("dirId"))
        assertEquals(201L, delParam.getLong("tid"))
        assertEquals(123456L, delParam.getJSONArray("v_songInfo").getJSONObject(0).getLong("songId"))
    }

    @Test fun setLikedSurfacesLikedRefusedAndAuthWithoutFallback() {
        reply("""{"code":0,"req_0":{"code":0,"data":{"v_playlist":[]}}}""")
        reply("""{"req_0":{"code":80105,"message":"refused"}}""")
        try {
            official.setLiked(123L, true)
            fail("expected CloudApiException 80105")
        } catch (e: CloudApiException) {
            assertEquals(80105, e.status)
        }
        assertEquals(2, server.requestCount)

        reply("""{"code":0,"req_0":{"code":0,"data":{"v_playlist":[]}}}""")
        reply("""{"req_0":{"code":1000}}""")
        try {
            official.setLiked(123L, false)
            fail("expected CloudApiException 301")
        } catch (e: CloudApiException) {
            assertEquals(301, e.status)
        }
    }

    @Test fun setLikedRequiresCredentialsAndPositiveId() {
        assertFalse(official.setLiked(0L, true))
        assertEquals(0, server.requestCount)
        val anon = OfficialQqClient({ "" }, { "" }, OkHttpClient(), "http://127.0.0.1:${server.port}", "http://127.0.0.1:${server.port}")
        try {
            anon.setLiked(123L, true)
            fail("expected CloudApiException 301")
        } catch (e: CloudApiException) {
            assertEquals(301, e.status)
            assertEquals("LOGIN_REQUIRED", e.message)
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun setLikedFallsBackToUnsignedWhenSignRejected() {
        reply("""{"code":0,"req_0":{"code":0,"data":{"v_playlist":[]}}}""")
        reply("""{"req_0":{"code":2000,"message":"sign"}}""")
        reply("""{"code":0,"req_0":{"code":0,"data":{"retCode":0}}}""")
        assertTrue(official.setLiked(123L, true))
        val paths = (1..3).map { server.takeRequest().requestUrl!!.encodedPath }
        assertEquals(listOf("/cgi-bin/musicu.fcg", "/cgi-bin/musics.fcg", "/cgi-bin/musicu.fcg"), paths)
    }

    // ── 波点音乐 ──

    @Test fun bodianSortedJsonSortsKeysRecursively() {
        val json = JSONObject().apply {
            put("sourceType", 1)
            put("items", JSONArray().put(JSONObject().apply {
                put("sourceId", 123456)
                put("extra", JSONObject().apply { put("b", 2); put("a", 1) })
            }))
            put("flag", true)
            put("empty", JSONObject.NULL)
            put("score", 12.5)
            put("whole", 12.0)
        }
        assertEquals(
            """{"empty":null,"flag":true,"items":[{"extra":{"a":1,"b":2},"sourceId":123456}],"score":12.5,"sourceType":1,"whole":12}""",
            bodianSortedJson(json),
        )
    }

    @Test fun bodianSignedWithBodyMatchesPluginVectors() {
        fun sign(path: String, body: JSONObject): String =
            bodianSortedJson(body).let { b -> bodianSign(path, listOf("uid" to "1001", "token" to "abc123", "timestamp" to "1797378570000"), b) }
        val historyBody = JSONObject().apply {
            put("sourceType", 1)
            put("items", JSONArray().put(JSONObject().put("sourceId", 123456)))
        }
        assertEquals("c3a5f4e0690df10100fa377b1b7e48f0", sign("/api/playlist/history/add", historyBody))
        val favBody = JSONObject().apply {
            put("playListId", 42)
            put("musicIdList", JSONArray().put(123456))
        }
        assertEquals("3bd89afabdf2604b10b15184cb7ed34b", sign("/api/service/playlist/music", favBody))
        assertEquals("519352ec85b03e785ea3a67ded0462e3", sign("/api/service/playlist/music/delete", favBody))
    }

    // ── 酷我音乐 ──

    @Test fun kuwoPlayLogTextFollowsWebFormat() {
        assertEquals(
            "2<SRC:web_2.0|ACT:PLAY_MUSIC|T:0|PROD:web|PLAT:WIN32|VER:2.0|FROM:www|UI:1001|U:sid1|IP:|DUR:200|PT:45|FMT:mp3|BR:|PSRC:web->歌曲播放->晴天(123456)|LSRC:|OSV:Windows|NE:2|PTYPE:1|RID:123456>",
            KuwoClient.playLogText("1001:sid1", "123456", 200, 45, "晴天"),
        )
        assertTrue(KuwoClient.playLogText("", "123456", -1, -9).contains("|UI:|U:|IP:|DUR:0|PT:0|"))
        assertTrue(KuwoClient.playLogText("1001:sid1", "123456", 200, 45).contains("|RID:123456>"))
    }

    // ── 汽水音乐 ──

    @Test fun sodaFormatSecondsMatchesPlugin() {
        assertEquals("0", SodaClient.formatSodaSeconds(0.0))
        assertEquals("0", SodaClient.formatSodaSeconds(-1.0))
        assertEquals("0", SodaClient.formatSodaSeconds(Double.NaN))
        assertEquals("12", SodaClient.formatSodaSeconds(12.0))
        assertEquals("12.346", SodaClient.formatSodaSeconds(12.3456))
        assertEquals("0.5", SodaClient.formatSodaSeconds(0.5))
    }

    @Test fun sodaEndReasonMapping() {
        assertEquals("finished", SodaClient.mapSodaEndReason("finished"))
        assertEquals("pause", SodaClient.mapSodaEndReason("pause"))
        assertEquals("previous", SodaClient.mapSodaEndReason("previous"))
        assertEquals("change_queue", SodaClient.mapSodaEndReason("change_queue"))
        assertEquals("next", SodaClient.mapSodaEndReason("next"))
        assertEquals("next", SodaClient.mapSodaEndReason("something"))
    }

    @Test fun sodaEndEventsShapeForPauseAndFinish() {
        val pause = SodaClient.sodaEndEvents("7707598859087480851", "pause", 12_000L, 180_000L)
        assertEquals(1, pause.length())
        val over = pause.getJSONObject(0)
        assertEquals("audio_over", over.getString("event"))
        val overParams = JSONObject(over.getString("params"))
        assertEquals("track", overParams.getString("group_type"))
        assertEquals("7707598859087480851", overParams.getString("group_id"))
        assertEquals(12_000L, overParams.getLong("duration"))
        assertEquals("pause", overParams.getString("audio_over_status"))
        assertEquals(12_000.0 / 180_000.0, overParams.getDouble("duration_pct"), 1e-9)

        val finished = SodaClient.sodaEndEvents("7707598859087480851", "finished", 180_000L, 180_000L)
        assertEquals(3, finished.length())
        assertEquals(listOf("audio_over", "audio_finish", "player_metrics"), (0 until 3).map { finished.getJSONObject(it).getString("event") })
        val finishParams = JSONObject(finished.getJSONObject(1).getString("params"))
        assertEquals("finished", finishParams.getString("audio_finish_status"))
        assertEquals(180_000L, finishParams.getLong("foreground_dur"))
        assertEquals(0, finishParams.getInt("background_dur"))
        assertEquals(0, finishParams.getInt("is_lyrics_move"))
        assertEquals(0, finishParams.getInt("is_progress_bar_move"))
        val metricParams = JSONObject(finished.getJSONObject(2).getString("params"))
        assertEquals("finish", metricParams.getString("type"))
        assertEquals("v4", metricParams.getString("engine_version"))
        assertEquals(180_000L, metricParams.getLong("cost"))
        assertEquals(180.0, metricParams.getDouble("duration"), 1e-9)
        assertEquals("", metricParams.getString("extra_data"))
    }

    @Test fun sodaApplogBodyCarriesUserHeaderAndCustomFlags() {
        val events = JSONArray().put(SodaClient.sodaPlayEvent("7707598859087480851"))
        val loggedIn = JSONObject(SodaClient.sodaApplogBody("dev-16", "user-1", true, events))
        assertEquals("luna.desktop.client", loggedIn.getString("caller"))
        val user = loggedIn.getJSONObject("user")
        assertEquals("dev-16", user.getString("user_unique_id"))
        assertEquals("dev-16", user.getString("device_id"))
        assertEquals(12, user.getInt("user_type"))
        assertEquals("user-1", user.getString("user_id"))
        assertTrue(user.getBoolean("user_is_auth"))
        assertTrue(user.getBoolean("user_is_login"))
        val header = loggedIn.getJSONObject("header")
        assertEquals("386088", header.getString("app_id"))
        assertEquals("official", header.getString("app_channel"))
        assertEquals("official", header.getString("pc_channel"))
        assertEquals("3.8.0", header.getString("app_version"))
        assertEquals("android", header.getString("os_name"))
        val custom = JSONObject(header.getString("custom"))
        assertEquals(1, custom.getInt("is_playing"))
        assertEquals(1, custom.getInt("user_login_status"))
        assertEquals("foreground", custom.getString("background_type"))
        assertEquals("official", custom.getString("pc_channel"))
        assertEquals("audio_play", loggedIn.getJSONArray("events").getJSONObject(0).getString("event"))
        val playParams = JSONObject(loggedIn.getJSONArray("events").getJSONObject(0).getString("params"))
        assertEquals("track", playParams.getString("media_type"))
        assertEquals("7707598859087480851", playParams.getString("group_id"))

        val guest = JSONObject(SodaClient.sodaApplogBody("dev-16", "", false, events))
        assertFalse(guest.getJSONObject("user").getBoolean("user_is_login"))
        assertFalse(guest.getJSONObject("user").getBoolean("user_is_auth"))
        assertEquals("", guest.getJSONObject("user").getString("user_id"))
        val guestCustom = JSONObject(guest.getJSONObject("header").getString("custom"))
        assertEquals(0, guestCustom.getInt("is_playing"))
        assertEquals(0, guestCustom.getInt("user_login_status"))
    }

    @Test fun sodaPcAuthExpiredDetection() {
        assertTrue(SodaClient.isSodaPcAuthExpired(JSONObject().put("status_code", 10007)))
        assertTrue(SodaClient.isSodaPcAuthExpired(JSONObject().put("code", 401)))
        assertTrue(SodaClient.isSodaPcAuthExpired(JSONObject().put("status_msg", "未登录")))
        assertTrue(SodaClient.isSodaPcAuthExpired(JSONObject().put("message", "session expired")))
        assertTrue(SodaClient.isSodaPcAuthExpired(JSONObject().put("message", "auth expired")))
        assertTrue(SodaClient.isSodaPcAuthExpired(JSONObject().put("status_info", JSONObject().put("status_code", 28001003))))
        assertFalse(SodaClient.isSodaPcAuthExpired(JSONObject().put("status_code", 0)))
        assertFalse(SodaClient.isSodaPcAuthExpired(null))
    }

    @Test fun sodaReportRecentlyPlayedPostsPcEndpointWithStubAndQuery() {
        reply("""{"status_code":0}""")
        assertTrue(SodaClient.reportRecentlyPlayed("sessionid=x", "7293846150283746", "7707598859087480851"))
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/luna/me/recently-played", req.requestUrl!!.encodedPath)
        assertEquals("386088", req.requestUrl!!.queryParameter("aid"))
        assertEquals("7293846150283746", req.requestUrl!!.queryParameter("iid"))
        assertEquals("30030000", req.requestUrl!!.queryParameter("version_code"))
        assertEquals("windows", req.requestUrl!!.queryParameter("device_platform"))
        assertEquals("LunaPC/3.3.0(359450208)", req.getHeader("User-Agent"))
        assertEquals("sessionid=x", req.getHeader("Cookie"))
        val raw = req.body.readUtf8()
        assertEquals(md5Upper(raw), req.getHeader("X-SS-STUB"))
        assertEquals("7707598859087480851", JSONObject(raw).getJSONArray("track_ids").getString(0))

        reply("""{"status_code":10007}""")
        assertFalse(SodaClient.reportRecentlyPlayed("sessionid=x", "7293846150283746", "7707598859087480851"))
        assertFalse(SodaClient.reportRecentlyPlayed("", "7293846150283746", "7707598859087480851"))
        assertEquals(2, server.requestCount)
    }

    @Test fun sodaReportRecentlyPlayedFallsBackToLegacyMediaEndpoint() {
        reply("""{"status_code":42}""")
        reply("""{"status_code":0}""")
        assertTrue(SodaClient.reportRecentlyPlayed("sessionid=x", "7293846150283746", "7707598859087480851"))
        val first = server.takeRequest()
        assertEquals("/luna/me/recently-played", first.requestUrl!!.encodedPath)
        val second = server.takeRequest()
        assertEquals("/luna/pc/me/recently-played-media", second.requestUrl!!.encodedPath)
        val raw = second.body.readUtf8()
        assertEquals(md5Upper(raw), second.getHeader("X-SS-STUB"))
        val media = JSONObject(raw).getJSONArray("media").getJSONObject(0)
        assertEquals("7707598859087480851", media.getString("id"))
        assertEquals("track", media.getString("type"))
    }

    @Test fun sodaPlaylistCrudUsesVerifiedPcEndpoints() {
        reply("""{"status_code":0,"playlist":{"id":"7707598859087480851"}}""")
        assertEquals("7707598859087480851", SodaClient.createPlaylist("sessionid=x", "7293846150283746", "听川测试"))
        val create = server.takeRequest()
        assertEquals("/luna/pc/me/playlist", create.requestUrl!!.encodedPath)
        val createBody = JSONObject(create.body.readUtf8())
        assertEquals("听川测试", createBody.getString("name"))
        assertFalse(createBody.getBoolean("is_private"))

        reply("""{"status_code":1000014,"status_msg":"busy"}""")
        reply("""{"status_code":0}""")
        assertTrue(SodaClient.updatePlaylist("sessionid=x", "7293846150283746", "7707598859087480851", name = "新名字"))
        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals("/luna/pc/me/playlist/update", first.requestUrl!!.encodedPath)
        assertEquals("/luna/pc/me/playlist/update", second.requestUrl!!.encodedPath)
        val updateBody = JSONObject(second.body.readUtf8())
        assertEquals("7707598859087480851", updateBody.getString("playlist_id"))
        assertEquals("新名字", updateBody.getString("name"))

        reply("""{"deleted_playlists":["7707598859087480851"]}""")
        assertTrue(SodaClient.deletePlaylist("sessionid=x", "7293846150283746", "7707598859087480851"))
        val delete = server.takeRequest()
        assertEquals("/luna/pc/me/playlist/delete", delete.requestUrl!!.encodedPath)
        assertEquals("7707598859087480851", JSONObject(delete.body.readUtf8()).getJSONArray("playlist_ids").getString(0))
        assertEquals(4, server.requestCount)
    }

    @Test fun sodaPlaylistMediaAndCollectionsUseVerifiedEndpoints() {
        reply("""{"status_code":0}""")
        assertTrue(SodaClient.appendPlaylistMedia("sessionid=x", "7293846150283746", "7707598859087480851", listOf("7707598859087480851")))
        val append = server.takeRequest()
        assertEquals("/luna/pc/me/playlist/media/append", append.requestUrl!!.encodedPath)
        val appendBody = JSONObject(append.body.readUtf8())
        assertEquals("7707598859087480851", appendBody.getString("playlist_id"))
        assertEquals("track", appendBody.getJSONArray("media").getJSONObject(0).getString("type"))

        reply("""{"status_code":0}""")
        assertTrue(SodaClient.removePlaylistMedia("sessionid=x", "7293846150283746", "7707598859087480851", listOf("7707598859087480851")))
        assertEquals("/luna/pc/me/playlist/media/delete", server.takeRequest().requestUrl!!.encodedPath)

        reply("""{"status_code":0}""")
        assertTrue(SodaClient.collectTracks("sessionid=x", "7293846150283746", listOf("7707598859087480851"), true))
        val track = server.takeRequest()
        assertEquals("/luna/me/collection/track", track.requestUrl!!.encodedPath)
        assertEquals("7707598859087480851", JSONObject(track.body.readUtf8()).getJSONArray("track_ids").getString(0))

        reply("""{"status_code":0}""")
        assertTrue(SodaClient.collectAlbums("sessionid=x", "7293846150283746", listOf("123"), false))
        val album = server.takeRequest()
        assertEquals("/luna/pc/me/collection/album/delete", album.requestUrl!!.encodedPath)
        assertEquals("123", JSONObject(album.body.readUtf8()).getJSONArray("album_ids").getString(0))

        reply("""{"status_code":0}""")
        assertTrue(SodaClient.collectPlaylists("sessionid=x", "7293846150283746", listOf("456"), true))
        val playlist = server.takeRequest()
        assertEquals("/luna/pc/me/collection/playlist", playlist.requestUrl!!.encodedPath)
        assertEquals("456", JSONObject(playlist.body.readUtf8()).getJSONArray("playlist_ids").getString(0))

        reply("""{"status_code":0}""")
        assertTrue(SodaClient.collectArtists("sessionid=x", "7293846150283746", listOf("789"), false))
        val artist = server.takeRequest()
        assertEquals("/luna/pc/me/collection/artist/delete", artist.requestUrl!!.encodedPath)
        assertEquals("789", JSONObject(artist.body.readUtf8()).getJSONArray("artist_ids").getString(0))

        reply("""{"status_code":0}""")
        assertTrue(SodaClient.followUser("sessionid=x", "7293846150283746", "42", true))
        val follow = server.takeRequest()
        assertEquals("/luna/pc/me/follow", follow.requestUrl!!.encodedPath)
        assertEquals("42", JSONObject(follow.body.readUtf8()).getString("user_id"))
    }

    @Test fun neteaseLikeUsesIosEapiAndFallsBackToLikedPlaylist() {
        val base = "http://127.0.0.1:${server.port}"
        val client = OfficialNeteaseClient(
            cookie = { "MUSIC_U=test-session; __csrf=csrf-token; deviceId=dev-1" },
            client = OkHttpClient(),
            webOrigin = base,
            streamOrigin = base,
            eapiOrigin = base,
        )
        reply("""{"code":200}""")
        client.setSongLike(7707598859087480851L, 12345L, true)
        val likeReq = server.takeRequest()
        assertEquals("POST", likeReq.method)
        assertEquals("/eapi/song/like", likeReq.requestUrl!!.encodedPath)
        assertTrue(likeReq.getHeader("User-Agent")!!.contains("iPhone"))
        assertTrue(likeReq.body.readUtf8().contains("params="))

        reply("""{"code":405,"message":"环境异常"}""")
        reply("""{"code":200}""")
        client.setSongLike(7707598859087480851L, 12345L, false, 999L)
        val fallbackLike = server.takeRequest()
        val fallbackManipulate = server.takeRequest()
        assertEquals("/eapi/song/like", fallbackLike.requestUrl!!.encodedPath)
        assertEquals("/eapi/playlist/manipulate/tracks", fallbackManipulate.requestUrl!!.encodedPath)
        assertTrue(fallbackManipulate.body.readUtf8().contains("params="))

        reply("""{"code":301}""")
        try {
            client.setSongLike(7707598859087480851L, 12345L, true, 999L)
            fail("Expired session must stay visible")
        } catch (e: CloudApiException) {
            assertEquals(301, e.status)
        }
    }

    @Test fun sodaActionPlayPostsActionFields() {
        reply("""{"status_code":0}""")
        assertTrue(SodaClient.actionPlay("sessionid=x", "7293846150283746", "7707598859087480851"))
        val req = server.takeRequest()
        assertEquals("/luna/pc/action", req.requestUrl!!.encodedPath)
        val action = JSONObject(req.body.readUtf8()).getJSONArray("actions").getJSONObject(0)
        assertEquals("play", action.getString("action_type"))
        assertEquals("track", action.getString("item_type"))
        assertEquals("7707598859087480851", action.getString("item_id"))
        assertEquals("", action.getString("scene_name"))
        assertEquals("", action.getString("queue_type"))
        assertEquals("", action.getString("sub_queue_type"))
        assertFalse(action.getBoolean("is_collected"))
        assertFalse(action.getBoolean("need_report_feed"))
        assertEquals("", action.getString("feed_request_id"))
        assertFalse(action.getBoolean("is_listen_video"))
    }

    @Test fun sodaSetFavoriteAddsDeletesAndMapsErrors() {
        reply("""{"status_code":0}""")
        SodaClient.setFavorite("sessionid=x", "7293846150283746", "7707598859087480851", true)
        val add = server.takeRequest()
        assertEquals("/luna/pc/me/collection/media", add.requestUrl!!.encodedPath)
        val addBody = JSONObject(add.body.readUtf8())
        assertEquals("", addBody.getString("scene"))
        assertEquals("7707598859087480851", addBody.getJSONArray("media").getJSONObject(0).getString("id"))
        assertEquals("track", addBody.getJSONArray("media").getJSONObject(0).getString("type"))

        reply("""{"status_code":0}""")
        SodaClient.setFavorite("sessionid=x", "7293846150283746", "7707598859087480851", false)
        val del = server.takeRequest()
        assertEquals("/luna/pc/me/collection/media/delete", del.requestUrl!!.encodedPath)
        val delBody = JSONObject(del.body.readUtf8())
        assertFalse(delBody.has("scene"))
        assertEquals("7707598859087480851", delBody.getJSONArray("media").getJSONObject(0).getString("id"))

        fun expect(message: String, block: () -> Unit) {
            try {
                block()
                fail("expected IOException($message)")
            } catch (e: IOException) {
                assertEquals(message, e.message)
            }
        }
        expect("SODA_LOGIN_REQUIRED") { SodaClient.setFavorite("", "7293846150283746", "7707598859087480851", true) }
        reply("""{"status_code":10007,"status_msg":"未登录"}""")
        expect("SODA_AUTH_EXPIRED") { SodaClient.setFavorite("sessionid=x", "7293846150283746", "7707598859087480851", true) }
        reply("""{"status_code":9,"message":"歌曲不存在"}""")
        expect("歌曲不存在") { SodaClient.setFavorite("sessionid=x", "7293846150283746", "7707598859087480851", true) }
        reply("""{"status_code":9}""")
        expect("SODA_9") { SodaClient.setFavorite("sessionid=x", "7293846150283746", "7707598859087480851", true) }
    }

    @Test fun sodaSendApplogSignsBodyAndAccepts2xxOnly() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        val events = JSONArray().put(SodaClient.sodaPlayEvent("7707598859087480851"))
        assertTrue(SodaClient.sendSodaApplog("dev-16", "user-1", true, events))
        val req = server.takeRequest()
        assertEquals("/v1/json", req.requestUrl!!.encodedPath)
        assertEquals("POST", req.method)
        val raw = req.body.readUtf8()
        assertEquals(md5Upper(raw), req.getHeader("X-SS-STUB"))
        assertTrue(req.getHeader("Content-Type")!!.startsWith("application/json"))
        assertTrue(req.getHeader("User-Agent")!!.contains("Chrome/126"))
        assertEquals("luna.desktop.client", JSONObject(raw).getString("caller"))

        server.enqueue(MockResponse().setResponseCode(500))
        assertFalse(SodaClient.sendSodaApplog("dev-16", "user-1", true, events))
        assertFalse(SodaClient.sendSodaApplog("dev-16", "user-1", true, JSONArray()))
    }
}
