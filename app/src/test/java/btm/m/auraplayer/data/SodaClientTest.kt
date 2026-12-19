package btm.m.auraplayer.data

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SodaClientTest {
    private lateinit var server: MockWebServer
    private var originalBase = SodaClient.apiBase

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        SodaClient.apiBase = server.url("/").toString().trimEnd('/')
    }

    @After fun tearDown() {
        SodaClient.apiBase = originalBase
        server.shutdown()
    }

    @Test fun registerDeviceReturnsIdsAndSignsAppLogBody() {
        server.enqueue(MockResponse().setBody("""{"device_id_str":"1234567890123456","install_id_str":"1234567890123457"}"""))
        val device = SodaClient.registerDevice()
        assertEquals("1234567890123456", device.deviceId)
        assertEquals("1234567890123457", device.installId)
        val req = server.takeRequest()
        assertEquals("/service/2/desktop/device_register/", req.requestUrl!!.encodedPath)
        assertTrue(req.requestUrl!!.queryParameter("aid") == "386088")
        assertTrue(req.requestUrl!!.queryParameter("device_platform") == "PC")
        assertEquals("LunaPC/3.7.0(official)", req.getHeader("User-Agent"))
        val body = JSONObject(req.body.readUtf8())
        assertEquals("ss_app_log", body.getString("magic_tag"))
        assertEquals(386088, body.getJSONObject("header").getInt("aid"))
        assertTrue(body.getJSONObject("header").getString("pc_uuid").isNotBlank())
    }

    @Test fun qrCreateUsesOfficialScanLoginUrl() {
        server.enqueue(MockResponse().addHeader("Set-Cookie", "passport_csrf_token=csrf1; Path=/; Domain=qishui.com")
            .addHeader("Set-Cookie", "reg-store-region=cn; Path=/").addHeader("Set-Cookie", "passport_csrf_token_default=csrf2; Path=/")
            .setBody(JSONObject()
                .put("data", JSONObject()
                    .put("token", "tok-1")
                    .put("qrcode", "data:image/png;base64,AAAA")
                    .put("qrcode_index_url", "https://bff-pc.qishui.com/ucenter_web/app/sdk-next?token=scan-tok&qr_source_aid=386088")
                    .put("expire_time", 1800000000L)
                    .put("error_code", 0))
                .toString()))
        val qr = SodaClient.qrCreate(SodaDevice("7293846150283746", "7293846150283747"), computerName = "Windows")
        assertEquals("tok-1", qr.token)
        assertEquals("", qr.image)
        assertEquals("https://bff-pc.qishui.com/light/invoke/scan_login?token=scan-tok&os=Windows&computer_name=Windows", qr.url)
        assertEquals("7293846150283746", qr.deviceId)
        assertEquals("7293846150283747", qr.installId)
        val req = server.takeRequest()
        assertEquals("/passport/web/get_qrcode/", req.requestUrl!!.encodedPath)
        assertEquals("2.4.13", req.requestUrl!!.queryParameter("passport_jssdk_version"))
        assertEquals("web", req.requestUrl!!.queryParameter("account_sdk_source"))
        assertEquals("7293846150283746", req.requestUrl!!.queryParameter("device_id"))
        assertEquals("7293846150283747", req.requestUrl!!.queryParameter("iid"))
        assertEquals("1", req.requestUrl!!.queryParameter("is_from_iesaccountsaas"))
    }

    @Test fun qrCheckConfirmsAndExtractsSessionCookie() {
        server.enqueue(MockResponse().addHeader("Set-Cookie", "sessionid=abc123; Path=/; Domain=qishui.com")
            .addHeader("Set-Cookie", "uid_tt=tt9; Path=/")
            .setBody("""{"data":{"status":"confirmed","error_code":0,"scan_app_id":1},"message":"success"}"""))
        val qr = SodaQrCode("tok-1", "", "url", "passport_csrf_token=csrf1", "dev-1", "ins-1")
        val result = SodaClient.qrCheck(qr)
        assertTrue(result.ok)
        assertTrue(result.cookie.contains("sessionid=abc123"))
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/passport/web/check_qrconnect/", req.requestUrl!!.encodedPath)
        assertEquals("dev-1", req.requestUrl!!.queryParameter("device_id"))
        assertEquals("ins-1", req.requestUrl!!.queryParameter("iid"))
        assertEquals("2.4.13", req.requestUrl!!.queryParameter("passport_jssdk_version"))
        assertEquals("csrf1", req.getHeader("x-tt-passport-csrf-token"))
        assertEquals("passport_csrf_token=csrf1", req.getHeader("Cookie"))
        val form = okhttp3.HttpUrl.Companion.run { ("https://x/?" + req.body.readUtf8()).toHttpUrl() }
        assertEquals("tok-1", form.queryParameter("token"))
        assertEquals("true", form.queryParameter("is_frontier"))
    }

    @Test fun qrCheckFollowsRedirectToCollectSession() {
        server.enqueue(MockResponse().setBody("""{"data":{"status":"confirmed","error_code":0,"redirect_url":"${server.url("/passport/redirect")}"}}"""))
        server.enqueue(MockResponse().addHeader("Set-Cookie", "sessionid=from-redirect; Path=/").setBody("ok"))
        val result = SodaClient.qrCheck(SodaQrCode("tok", "", "url", "c=1", "d", "i"))
        assertTrue(result.ok)
        assertTrue(result.cookie.contains("sessionid=from-redirect"))
        assertEquals(2, server.requestCount)
    }

    @Test fun qrCheckMapsScannedExpiredAndThrottle() {
        server.enqueue(MockResponse().setBody("""{"data":{"status":"scanned","error_code":0}}"""))
        server.enqueue(MockResponse().setBody("""{"data":{"status":"expired","error_code":2}}"""))
        server.enqueue(MockResponse().setBody("""{"data":{"status":"new","error_code":7}}"""))
        val qr = SodaQrCode("tok", "", "url", "c=1")
        assertTrue(SodaClient.qrCheck(qr).message.contains("已扫码"))
        assertTrue(SodaClient.qrCheck(qr).message.contains("过期"))
        assertTrue(SodaClient.qrCheck(qr).message.contains("频繁"))
    }

    @Test fun qrCheckFollowsMultiHopRedirectAndKeepsPerHopCookies() {
        val first = server.url("/passport/redirect").toString()
        server.enqueue(MockResponse().setBody("""{"data":{"status":"confirmed","error_code":0,"redirect_url":"$first"},"message":"success"}"""))
        server.enqueue(MockResponse().setResponseCode(302)
            .addHeader("Set-Cookie", "passport_assist=hop1; Path=/")
            .addHeader("Location", "/passport/finish"))
        server.enqueue(MockResponse().setResponseCode(200)
            .addHeader("Set-Cookie", "sessionid=hop2; Path=/; Domain=qishui.com")
            .addHeader("Set-Cookie", "sid_tt=tt; Path=/")
            .setBody("ok"))
        val result = SodaClient.qrCheck(SodaQrCode("tok", "", "url", "passport_csrf_token=csrf1", "d", "i"))
        assertTrue(result.ok)
        assertTrue(result.cookie.contains("sessionid=hop2"))
        assertTrue(result.cookie.contains("passport_csrf_token=csrf1"))
        assertEquals(3, server.requestCount)
        server.takeRequest()
        server.takeRequest()
        val last = server.takeRequest()
        assertEquals("/passport/finish", last.requestUrl!!.encodedPath)
    }

    @Test fun qrCheckConfirmedWithoutSessionReportsMissingSession() {
        server.enqueue(MockResponse().setBody("""{"data":{"status":"confirmed","error_code":0},"message":"success"}"""))
        val result = SodaClient.qrCheck(SodaQrCode("tok", "", "url", "passport_csrf_token=csrf1", "d", "i"))
        assertFalse(result.ok)
        assertTrue(result.message.contains("未取得会话"))
        assertEquals(1, server.requestCount)
    }

    @Test fun qrCheckTreatsNullRedirectAsWaitingAndSurfacesVerifyChallenge() {
        server.enqueue(MockResponse().setBody("""{"data":{"status":"new","error_code":0,"redirect_url":null},"message":"success"}"""))
        assertEquals("等待扫码", SodaClient.qrCheck(SodaQrCode("tok", "", "url", "c=1")).message)
        server.enqueue(MockResponse().setBody("""{"data":{"status":"confirmed","error_code":2046,"url":"https://lf-rc1.yhgfb-cn-static.com/x.js"},"message":"success"}"""))
        val verify = SodaClient.qrCheck(SodaQrCode("tok", "", "url", "c=1"))
        assertFalse(verify.ok)
        assertTrue(verify.message.contains("安全验证"))
    }

    @Test fun scanUrlCarriesComputerNameAndFallsBackSafely() {
        assertEquals(
            "https://bff-pc.qishui.com/light/invoke/scan_login?token=t%2B1&os=Windows&computer_name=Windows",
            SodaClient.scanUrl("t+1", "\n"),
        )
        assertEquals(
            "https://bff-pc.qishui.com/light/invoke/scan_login?token=t&os=Windows&computer_name=%E6%B0%B4%E6%9C%BA",
            SodaClient.scanUrl("t", " 水机 "),
        )
        assertEquals(
            "https://bff-pc.qishui.com/light/invoke/scan_login?token=t&os=Windows&computer_name=ABC",
            SodaClient.scanUrl("t", "A&B#C"),
        )
        assertEquals("Windows", SodaClient.cleanComputerName("  "))
        assertTrue(SodaClient.computerName().isNotBlank() && SodaClient.computerName().length <= 32)
    }

    @Test fun qrCreateCarriesDeviceCookiesIntoPollSession() {
        val device = SodaDevice("7293846150283746", "7293846150283747", "install_id=i1; ttreq=t1")
        server.enqueue(MockResponse().addHeader("Set-Cookie", "passport_csrf_token=csrf9; Path=/; Domain=qishui.com")
            .setBody("""{"data":{"token":"tok-9","qrcode_index_url":"https://bff-pc.qishui.com/ucenter_web/app/sdk-next?token=scan-9","error_code":0}}"""))
        val qr = SodaClient.qrCreate(device)
        assertTrue(qr.cookie.contains("install_id=i1"))
        assertTrue(qr.cookie.contains("passport_csrf_token=csrf9"))
        val req = server.takeRequest()
        assertEquals("install_id=i1; ttreq=t1", req.getHeader("Cookie"))
        server.enqueue(MockResponse().setBody("""{"data":{"status":"scanned","error_code":0}}"""))
        SodaClient.qrCheck(qr)
        val poll = server.takeRequest()
        assertTrue(poll.getHeader("Cookie")!!.contains("install_id=i1"))
        assertEquals("csrf9", poll.getHeader("x-tt-passport-csrf-token"))
    }

    @Test fun qrCheckRateLimitSurfacesServerDescription() {
        server.enqueue(MockResponse().setBody("""{"data":{"status":"","error_code":7,"description":"为保证账号安全，请使用手机验证码登录"},"message":"error"}"""))
        val result = SodaClient.qrCheck(SodaQrCode("tok", "", "url", "c=1"))
        assertFalse(result.ok)
        assertTrue(result.message.contains("为保证账号安全"))
    }

    @Test fun sodaAvatarReadsUrlObjectAndPlainString() {
        val obj = JSONObject().put("larger_avatar_url", JSONObject().put("uri", "aweme-avatar/x")
            .put("urls", org.json.JSONArray().put("https://p5-ex-gddgtc-sign.douyinpic.com/aweme/1080x1080/a.jpg")))
        assertEquals("https://p5-ex-gddgtc-sign.douyinpic.com/aweme/1080x1080/a.jpg", WorkshopClient.sodaAvatarUrl(obj))
        assertEquals("https://example.org/a.jpg", WorkshopClient.sodaAvatarUrl(JSONObject().put("avatar_url", "https://example.org/a.jpg")))
        assertEquals("", WorkshopClient.sodaAvatarUrl(JSONObject()))
        assertEquals("", WorkshopClient.sodaAvatarUrl(null))
    }

    @Test fun recentlyPlayedDecodesMediaTracks() {
        val root = JSONObject().put("media", org.json.JSONArray().put(JSONObject().put("type", "track")
            .put("entity", JSONObject().put("track", JSONObject().put("id", "7707598859087480851").put("name", "主角")
                .put("duration", 200000).put("artists", org.json.JSONArray().put(JSONObject().put("name", "某歌手")))))))
        val songs = SodaClient.decodeRecentlyPlayed(root)
        assertEquals(listOf("主角"), songs.map { it.title })
        assertTrue(SodaClient.decodeRecentlyPlayed(JSONObject()).isEmpty())
    }

    @Test fun collectionsDecodeAlbumsAndPlaylistsAndSkipInvalid() {
        val root = JSONObject().put("mixed_collections", org.json.JSONArray()
            .put(JSONObject().put("item_type", "playlist").put("playlist", JSONObject().put("id", "7522730336904626210")
                .put("title", "收藏歌单").put("count_tracks", 12)))
            .put(JSONObject().put("item_type", "album").put("album", JSONObject().put("id", "7117937660929017889")
                .put("name", "收藏专辑")))
            .put(JSONObject().put("item_type", "album").put("album", JSONObject().put("id", "bad").put("name", "无效"))))
        val rows = SodaClient.decodeCollections(root)
        assertEquals(listOf("playlist:7522730336904626210", "album:7117937660929017889"), rows.map { "${it.type}:${it.id}" })
        assertEquals("收藏歌单", rows[0].title); assertEquals(12, rows[0].count)
        assertEquals("收藏专辑", rows[1].title)
        assertTrue(SodaClient.decodeCollections(JSONObject()).isEmpty())
    }

    @Test fun albumTracksDecodeDirectTrackArray() {
        val root = JSONObject().put("tracks", org.json.JSONArray().put(JSONObject()
            .put("id", "7117929159632881672").put("name", "时间更改").put("duration", 181379)
            .put("artists", org.json.JSONArray().put(JSONObject().put("name", "庄东茹")))
            .put("album", JSONObject().put("name", "时间更改"))))
        val songs = SodaClient.decodeAlbumTracks(root)
        assertEquals(listOf("时间更改"), songs.map { it.title })
        assertTrue(SodaClient.decodeAlbumTracks(JSONObject()).isEmpty())
    }

    @Test fun playlistDetailDecodesTracksAndPagination() {
        fun item(id: String, name: String) = JSONObject().put("type", "track").put("entity", JSONObject()
            .put("track_wrapper", JSONObject().put("track", JSONObject().put("id", id).put("name", name)
                .put("duration", 181379).put("artists", org.json.JSONArray().put(JSONObject().put("name", "庄东茹")))
                .put("album", JSONObject().put("name", name)))))
        val root = JSONObject().put("has_more", true).put("next_cursor", 20)
            .put("media_resources", org.json.JSONArray()
                .put(item("7117929159632881672", "时间更改"))
                .put(JSONObject().put("type", "track").put("entity", JSONObject().put("track_wrapper", JSONObject().put("track", JSONObject().put("name", "缺 id"))))))
        val page = SodaClient.decodePlaylistDetail(root, 0)
        assertEquals(listOf("时间更改"), page.items.map { it.title })
        assertEquals(20, page.nextOffset)
        assertTrue(page.hasMore)
        val empty = SodaClient.decodePlaylistDetail(JSONObject(), 20)
        assertTrue(empty.items.isEmpty()); assertFalse(empty.hasMore); assertEquals(20, empty.nextOffset)
    }

    @Test fun feedModesParsesScenesAndIgnoresNonSceneRows() {
        val body = """{"status_code":0,"feed_mode_block":[{"title":"场景音乐","type":"scene_music","feed_mode":[{"type":"scene_mode","text":"通勤必听","entity":{"feed_scene_mode":{"scene_mode_id":1,"sub_queue_type":"scene_mode_commute"}},"url_info":{"urls":["https://p3-luna.douyinpic.com/img/"],"uri":"tos-cn/a.png"}},{"type":"preference_mode","text":"推荐"}]}]}"""
        server.enqueue(MockResponse().setBody(body))
        val scenes = SodaClient.feedModes("sessionid=x")
        assertEquals(1, scenes.size)
        assertEquals("1", scenes[0].id)
        assertEquals("通勤必听", scenes[0].title)
        assertEquals("https://p3-luna.douyinpic.com/img/tos-cn/a.png", scenes[0].image)
        val req = server.takeRequest()
        assertEquals("/luna/pc/feed/mode", req.requestUrl!!.encodedPath)
        assertTrue(req.path!!.contains("aid=386088"))
        assertTrue(req.path!!.contains("app_name=luna_pc"))
        assertTrue(req.path!!.contains("device_id=7293846150283746"))
        assertEquals("99914B932BD37A50B983C5E7C90AE93B", req.getHeader("X-SS-STUB"))
        assertTrue(req.getHeader("User-Agent")!!.startsWith("LunaPC/3.7.0"))
        assertEquals("sessionid=x", req.getHeader("Cookie"))
    }

    @Test fun feedSendsPlayedHistoryAndParsesTracks() {
        val resp = JSONObject().put("status_code", 0).put("has_more", true).put("items", org.json.JSONArray()
            .put(JSONObject().put("entity", JSONObject().put("track_wrapper", JSONObject().put("track", JSONObject()
                .put("id", "7079108541549643812").put("name", "晴天").put("duration", 269000)
                .put("artists", org.json.JSONArray().put(JSONObject().put("name", "周杰伦")))
                .put("album", JSONObject().put("name", "叶惠美").put("url_cover", JSONObject()
                    .put("urls", org.json.JSONArray().put("https://p3-luna.douyinpic.com/img/")).put("uri", "ies-music/cover_1")))))))
            .put(JSONObject().put("entity", JSONObject().put("track", JSONObject()
                .put("id", "7000000000000000001").put("name", "第二首").put("duration", 1000L)
                .put("artists", org.json.JSONArray().put(JSONObject().put("name", "歌手")))))))
            .toString()
        server.enqueue(MockResponse().setBody(resp))
        val played = listOf(Song(7079108541549643812L, "晴天", "周杰伦", "叶惠美", duration = 269000,
            uri = "aura://catalog/qishui/7079108541549643812", provider = QS))
        val page = SodaClient.feed("sessionid=s1", "scene:4", played, 2)
        assertEquals(2, page.songs.size)
        assertEquals("晴天", page.songs[0].title)
        assertEquals("周杰伦", page.songs[0].artist)
        assertEquals("第二首", page.songs[1].title)
        assertTrue(page.hasMore)
        val req = server.takeRequest()
        assertEquals("/luna/pc/feed/song-tab", req.requestUrl!!.encodedPath)
        assertTrue(req.path!!.contains("iid=7293846150283747"))
        val rawBody = req.body.readUtf8()
        assertEquals(java.security.MessageDigest.getInstance("MD5").digest(rawBody.toByteArray()).joinToString("") { "%02X".format(it) }, req.getHeader("X-SS-STUB"))
        val body = JSONObject(rawBody)
        assertEquals(4L, body.getJSONObject("feed_preference").getLong("scene_mode_id"))
        assertFalse(body.getBoolean("is_first_request"))
        assertEquals(2, body.getJSONObject("feed_counts").getInt("mix_session_count"))
        val media = body.getJSONArray("played_media").getJSONObject(0)
        assertEquals("7079108541549643812", media.getString("media_id"))
        assertEquals(269, media.getInt("duration"))
        assertEquals(-1, media.getInt("played_mills"))
    }

    @Test fun feedPreferenceAndErrorMapping() {
        server.enqueue(MockResponse().setBody("""{"status_code":1000006,"status_info":{"status_msg":"当前设备无法访问"}}"""))
        val page = SodaClient.feed("sessionid=s1", "familiar", emptyList(), 1)
        assertEquals(1000006, page.status)
        assertEquals("当前设备无法访问", page.message)
        assertTrue(page.songs.isEmpty())
        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("familiar", body.getJSONObject("feed_preference").getString("preference_mode"))
        assertTrue(body.getBoolean("is_first_request"))
    }

    @Test fun anonymousDefaultFeedSendsFirstUseFieldsWithoutCookie() {
        server.enqueue(MockResponse().setBody("""{"has_more":true,"items":[{"entity":{"track_wrapper":{"track":{"id":"7079108541549643812","name":"晴天","duration":269000,"artists":[{"name":"周杰伦"}]}}}}]}"""))
        val page = SodaClient.feed("", "", emptyList(), 1, "7293846150283746", "7293846150283747", 1700000000L, true)
        assertEquals(1, page.songs.size)
        assertEquals("晴天", page.songs[0].title)
        assertTrue(page.hasMore)
        val req = server.takeRequest()
        assertEquals(null, req.getHeader("Cookie"))
        val body = JSONObject(req.body.readUtf8())
        assertTrue(body.getBoolean("is_first_request"))
        assertTrue(body.getBoolean("is_did_first_request"))
        assertEquals(1700000000L, body.getLong("did_first_use_time"))
        assertFalse(body.has("feed_preference"))
    }

    @Test fun commentsUsesPcEndpointWithNumericGroupAndCursor() {
        server.enqueue(MockResponse().setBody(
            """{"status_info":{"status_code":0},"comments":[
                 {"id":"c1","content":"好听","count_digged":1260,"time_created":1746806549,"count_reply":176,
                  "featured":true,"ip_label":"贵州","user":{"id":"u1","nickname":"Lucky",
                  "medium_avatar_url":{"uri":"aweme-avatar/x","urls":["https://p11.douyinpic.com/aweme/720x720/aweme-avatar/a.jpeg"]}}}],
               "count":"4006","cursor":"20","has_more":true}"""
        ))
        val page = SodaClient.comments("sessionid=abc", "7707598859087480851", cursor = "", count = 20, sortType = "hot",
            deviceId = "7293846150283746", installId = "7293846150283747")!!
        assertEquals(4006L, page.total)
        assertEquals(1, page.items.size)
        assertEquals("c1", page.items[0].id)
        assertEquals(1260L, page.items[0].likeCount)
        assertEquals(176, page.items[0].replyCount)
        assertEquals("贵州", page.items[0].ipLocation)
        assertTrue(page.items[0].hot)
        assertEquals("20", page.cursor)
        assertTrue(page.hasMore)
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/luna/pc/comments", req.requestUrl!!.encodedPath)
        assertEquals("7707598859087480851", req.requestUrl!!.queryParameter("group_id"))
        assertEquals("0", req.requestUrl!!.queryParameter("group_type"))
        assertEquals("hot", req.requestUrl!!.queryParameter("sort_type"))
        assertEquals("3", req.requestUrl!!.queryParameter("image_strategy"))
        assertEquals("20", req.requestUrl!!.queryParameter("count"))
        assertEquals("", req.requestUrl!!.queryParameter("cursor"))
        assertEquals("sessionid=abc", req.getHeader("Cookie"))
        assertEquals("386088", req.requestUrl!!.queryParameter("aid"))
    }

    @Test fun commentsReturnsNullOnEmptyBodyAndSkipsCookieWhenAnonymous() {
        server.enqueue(MockResponse().setBody(""))
        assertEquals(null, SodaClient.comments("", "7707598859087480851"))
        val req = server.takeRequest()
        assertEquals(null, req.getHeader("Cookie"))

        server.enqueue(MockResponse().setBody("""{"status_code":1000016,"status_msg":"登录状态已失效"}"""))
        assertEquals(null, SodaClient.comments("sessionid=expired", "7707598859087480851"))
    }

    @Test fun repliesDecodesReplyInfosAndQueriesCursor() {
        server.enqueue(MockResponse().setBody(
            """{"status_info":{"status_code":0},"reply_infos":[
                 {"id":"r1","content":"后会有期","count_digged":19,"time_created":1795698363,"ip_label":"山东",
                  "user":{"id":"u2","nickname":"皓宇"}}],
               "count":176,"cursor":"20","has_more":true}"""
        ))
        val page = SodaClient.replies("sessionid=abc", "7707598859087480851", "c1", cursor = "0")!!
        assertEquals(176L, page.total)
        assertEquals("r1", page.items[0].id)
        assertEquals("后会有期", page.items[0].content)
        assertEquals(19L, page.items[0].likeCount)
        assertEquals("山东", page.items[0].ipLocation)
        assertEquals("20", page.cursor)
        assertTrue(page.hasMore)
        val req = server.takeRequest()
        assertEquals("/luna/pc/comments/c1/replies", req.requestUrl!!.encodedPath)
        assertEquals("0", req.requestUrl!!.queryParameter("cursor"))
        assertEquals("7707598859087480851", req.requestUrl!!.queryParameter("group_id"))
        assertEquals("0", req.requestUrl!!.queryParameter("group_type"))
    }

    @Test fun createCommentPostsOfficialPayloadAndReturnsCreatedId() {
        server.enqueue(MockResponse().setBody(
            """{"status_info":{"status_code":0},"created_comment":"7719732678836650793","view_detail":{"count":"1","is_show":true}}"""
        ))
        val id = SodaClient.createComment("sessionid=abc", "7707598859087480851", "  好听  ",
            replyToCommentId = "root1", replyToReplyId = "r1", replyToUserId = "u2")
        assertEquals("7719732678836650793", id)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/luna/pc/comments/create", req.requestUrl!!.encodedPath)
        assertEquals("sessionid=abc", req.getHeader("Cookie"))
        assertTrue(req.getHeader("X-SS-STUB")!!.matches(Regex("[0-9A-F]{32}")))
        assertEquals(java.security.MessageDigest.getInstance("MD5")
            .digest(req.body.clone().readByteArray()).joinToString("") { "%02X".format(it) }, req.getHeader("X-SS-STUB"))
        val body = JSONObject(req.body.readUtf8())
        assertEquals("7707598859087480851", body.getString("group_id"))
        assertEquals(0, body.getInt("group_type"))
        assertEquals(0, body.getInt("comment_type"))
        assertEquals("root1", body.getString("reply_id"))
        assertEquals("r1", body.getString("reply_to_reply_id"))
        assertEquals("u2", body.getString("reply_to_user_id"))
        assertEquals("好听", body.getString("text"))
        assertEquals(0, body.getJSONArray("hashtags").length())
        assertEquals(0, body.getJSONArray("text_extra").length())
    }

    @Test fun createCommentWithoutSessionFailsBeforeNetwork() {
        var threw = false
        try { SodaClient.createComment("", "7707598859087480851", "hi") }
        catch (e: java.io.IOException) { threw = e.message == "SODA_LOGIN_REQUIRED" }
        assertTrue(threw)
    }

    @Test fun createCommentSurfacesStatusAndRejected() {
        server.enqueue(MockResponse().setBody("""{"status_code":1000016,"status_msg":"登录状态已失效"}"""))
        var status: String? = null
        try { SodaClient.createComment("sessionid=abc", "7707598859087480851", "hi") }
        catch (e: java.io.IOException) { status = e.message }
        assertEquals("SODA_COMMENT_1000016", status)

        server.enqueue(MockResponse().setBody("""{"status_info":{"status_code":0},"view_detail":{"is_show":false}}"""))
        var rejected: String? = null
        try { SodaClient.createComment("sessionid=abc", "7707598859087480851", "hi") }
        catch (e: java.io.IOException) { rejected = e.message }
        assertEquals("SODA_COMMENT_REJECTED", rejected)
    }

    @Test fun deleteCommentSendsIdsAndReportsDeleted() {
        server.enqueue(MockResponse().setBody("""{"deleted_comment":"7719732678836650793","deleted_reply":""}"""))
        assertTrue(SodaClient.deleteComment("sessionid=abc", "7719732678836650793", ""))
        val req = server.takeRequest()
        assertEquals("/luna/pc/comments/delete", req.requestUrl!!.encodedPath)
        val body = JSONObject(req.body.readUtf8())
        assertEquals("7719732678836650793", body.getString("comment_id"))
        assertEquals("", body.getString("reply_id"))
    }

    @Test fun commentActionUsesLikeAndUndoTypes() {
        server.enqueue(MockResponse().setBody("""{"liked_comment":"c1"}"""))
        assertTrue(SodaClient.commentAction("sessionid=abc", "7707598859087480851", "c1", "", liked = true))
        server.enqueue(MockResponse().setBody("""{"liked_comment":"c1"}"""))
        assertTrue(SodaClient.commentAction("sessionid=abc", "7707598859087480851", "c1", "r1", liked = false))
        val like = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals(1, like.getInt("type"))
        assertEquals("c1", like.getString("comment_id"))
        assertEquals("", like.getString("reply_id"))
        assertEquals("7707598859087480851", like.getString("group_id"))
        assertEquals("comment_detail", like.getString("scene_name"))
        val undo = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals(3, undo.getInt("type"))
        assertEquals("r1", undo.getString("reply_id"))
    }

    @Test fun scannedThenCodeSevenStopsAndDoesNotEchoServerText() {
        val qr = SodaQrCode("mock", "", "", "")
        server.enqueue(MockResponse().setBody("""{"data":{"status":"scanned"}}"""))
        server.enqueue(MockResponse().setBody("""{"data":{"status":"new","error_code":7,"description":"private-test-string"}}"""))
        assertEquals(SodaStep.SCANNED, SodaClient.qrCheck(qr).sodaStep)
        val denied = SodaClient.qrCheck(qr)
        assertFalse(denied.ok)
        assertTrue(denied.sodaStep == null)
        assertTrue("7" in denied.message && "private-test-string" !in denied.message)
    }

    @Test fun outerFailureCannotBeMaskedByInnerSuccess() {
        for (error in listOf(7, 2046, 987)) {
            server.enqueue(MockResponse().setBody("""{"status_code":$error,"data":{"status":"confirmed","error_code":0}}"""))
            val result = SodaClient.qrCheck(SodaQrCode("mock", "", "", ""))
            assertFalse(result.ok)
            assertTrue(result.sodaStep == null && error.toString() in result.message)
        }
    }

    @Test fun refusedHttpOrInvalidStateNeverRemainWaiting() {
        for (http in listOf(429, 403, 401, 502)) {
            server.enqueue(MockResponse().setResponseCode(http))
            val denied = SodaClient.qrCheck(SodaQrCode("mock", "", "", ""))
            assertFalse(denied.ok)
            assertTrue(denied.sodaStep == null)
        }
        for (status in listOf("cancelled", "denied", "invalid", "expired", "")) {
            server.enqueue(MockResponse().setBody("""{"data":{"status":"$status"}}"""))
            val denied = SodaClient.qrCheck(SodaQrCode("mock", "", "", ""))
            assertFalse(denied.ok)
            assertTrue(denied.sodaStep == null)
        }
    }

    @Test fun qrProgressCannotRegressOrExtendConfirmation() {
        val state = SodaQrState(0L)
        state.advance(SodaStep.SCANNED, 1_000L)
        state.advance(SodaStep.WAITING, 2_000L)
        assertEquals(SodaStep.SCANNED, state.step)
        state.advance(SodaStep.FINISHING, 3_000L)
        state.advance(SodaStep.SCANNED, 4_000L)
        state.advance(SodaStep.FINISHING, 5_000L)
        assertEquals(SodaStep.FINISHING, state.step)
        assertEquals(15_000L, state.deadline)
        assertTrue("已确认" in state.timeoutMessage())
        val late = SodaQrState(0L)
        late.advance(SodaStep.FINISHING, 119_000L)
        assertEquals(120_000L, late.deadline)
    }

    @Test fun creationRejectsThrottleWithoutIoRetry() {
        server.enqueue(MockResponse().setResponseCode(429))
        val failure = runCatching { SodaClient.qrCreate(SodaDevice("d", "i", ""), "test") }.exceptionOrNull()
        assertTrue(failure is LoginHttp && failure.status == 429)
        assertEquals(1, server.requestCount)
    }
}
