package btm.m.auraplayer.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MvModelsTest {

    private fun song(provider: String, cloud: Boolean = true): Song = Song(
        id = 1L,
        title = "晴天",
        artist = "周杰伦",
        album = "叶惠美",
        uri = "https://example.invalid/song",
        cloud = cloud,
        provider = provider,
    )

    private val qqMvJson = JSONObject(
        """{"code":0,"req_0":{"code":0,"data":{"u00222le4ox":{"mp4":[
           {"url":[],"freeflow_url":[],"filetype":0,"fileSize":0,"code":2000},
           {"url":["http://mv6.music.tc.qq.com/","https://mv.music.tc.qq.com/"],
            "freeflow_url":["http://mv6.music.tc.qq.com/CD6/360/v_360.mp4?fname=v_360.mp4",
                            "https://mv.music.tc.qq.com/CD6/360/v_360.mp4?fname=v_360.mp4"],
            "filetype":10,"newFileType":9814,"fileSize":9945400,"code":0},
           {"url":["https://mv.music.tc.qq.com/CD6/480/v_480.mp4"],
            "freeflow_url":["https://mv.music.tc.qq.com/CD6/480/v_480.mp4?fname=v_480.mp4"],
            "filetype":20,"newFileType":9824,"fileSize":23003746,"code":0},
           {"url":[],"freeflow_url":["https://mv.music.tc.qq.com/CD6/720/v_720.mp4?fname=v_720.mp4"],
            "filetype":30,"newFileType":9834,"fileSize":39545558,"code":0},
           {"url":[],"freeflow_url":[],"filetype":40,"newFileType":40,"fileSize":0,"code":1000},
           {"url":[],"freeflow_url":[],"filetype":50,"newFileType":50,"fileSize":0,"code":1000}
        ]}}}}"""
    )

    private val neDetailJson = JSONObject(
        """{"code":200,"data":{"id":5436712,"name":"广岛之恋","artistName":"莫文蔚",
           "cover":"http://p1.music.126.net/ijUg7s_2S8GMbTNsYiepJA==/18676304511774727.jpg",
           "duration":378040,
           "brs":{"240":"http://vodkgeyttp8.vod.126.net/cloudmusic/a/240.mp4?wsSecret=x&wsTime=1",
                  "480":"http://vodkgeyttp8.vod.126.net/cloudmusic/b/480.mp4?wsSecret=y&wsTime=1"}}}"""
    )

    private val neUrlJson = JSONObject(
        """{"code":200,"data":{"id":5436712,"r":480,"size":31157772,
           "url":"http://vodkgeyttp8.vod.126.net/cloudmusic/b/480.mp4?wsSecret=y&wsTime=1"}}"""
    )

    private val bdMvJson = JSONObject(
        """{"code":200,"data":{"mv":{"mid":188215744,"name":"Dạ Vũ (夜舞)",
           "coverUrl":"https://img3.kuwo.cn/wmvpic/700/96/41/1518138733.jpg",
           "highUrl":"http://bd-bj.kuwo.cn/753cc890/nf/resource/m2/324959278.mp4?from=bodian",
           "lowUrl":"http://bd-bj.kuwo.cn/76b00616/nf/resource/m3/2522925000.mp4?from=bodian",
           "mvDuration":226,"highBitrate":2000,"lowBitrate":512}}}"""
    )

    private val kgMvJson = JSONObject(
        """{"mvdata":{
             "sq":{"hash":"c95d","downurl":"http:\/\/fsmvpc.kugou.com\/a\/sq.mp4",
                   "backupdownurl":["http:\/\/fsmvpc.tx.kugou.com\/b\/sq.mp4"],
                   "timelength":317400,"bitrate":2142405,"filesize":84999924},
             "le":{"hash":"9c2e","downurl":"http:\/\/fsmvpc.kugou.com\/a\/le.mp4",
                   "timelength":317400,"bitrate":537783,"filesize":21336568},
             "rq":{"hash":"44d0","downurl":"http:\/\/fsmvpc.kugou.com\/a\/rq.mp4",
                   "timelength":317400,"bitrate":4133418,"filesize":163993391}},
           "id":117613,"singer":"周杰伦","songname":"晴天","timelength":317400,
           "mvicon":"http://imge.kugou.com/mvhdpic/{size}/20200620/cover.jpg"}"""
    )

    // ---- QQ ----

    @Test
    fun qqQualitiesKeepValidMp4AndSortHighToLow() {
        val list = parseQqMvQualities(qqMvJson, "u00222le4ox")
        assertEquals(listOf("720P", "480P", "360P"), list.map { it.label })
        assertEquals(listOf(720, 480, 360), list.map { it.height })
        assertTrue(list.all { it.url.startsWith("https://") && it.url.contains(".music.tc.qq.com/") })
        assertTrue(list.all { it.url.contains(".mp4") })
        assertEquals("https://mv6.music.tc.qq.com/CD6/360/v_360.mp4?fname=v_360.mp4", list[2].url)
        // 第 1 条无 freeflow_url，只用 host-only 前缀 url[] 之外的完整链接也不存在 -> 不产出。
        // 第 4/5 条 fileSize<=0 或未知 filetype 被过滤。
        assertEquals(3, list.size)
        assertTrue(list.none { it.label == "1080P" })
    }

    @Test
    fun qqQualitiesIgnoreHostOnlyPrefixAndEmptyData() {
        val hostOnly = JSONObject(
            """{"req_0":{"data":{"vid1":{"mp4":[
               {"url":["http://mv6.music.tc.qq.com/"],"freeflow_url":[],"filetype":10,"fileSize":100}
            ]}}}}"""
        )
        assertTrue(parseQqMvQualities(hostOnly, "vid1").isEmpty())
        assertTrue(parseQqMvQualities(JSONObject("{}"), "vid1").isEmpty())
        assertTrue(parseQqMvQualities(JSONObject("""{"req_0":{"data":{"other":{}}}}"""), "vid1").isEmpty())
    }

    @Test
    fun qqQualitiesFromUrlArrayWhenNoFreeflow() {
        val json = JSONObject(
            """{"req_0":{"data":{"vid2":{"mp4":[
               {"url":["http://mv6.music.tc.qq.com/","https://mv.music.tc.qq.com/x/480.mp4"],
                "freeflow_url":[],"filetype":20,"fileSize":123}
            ]}}}}"""
        )
        val list = parseQqMvQualities(json, "vid2")
        assertEquals(1, list.size)
        assertEquals("480P", list[0].label)
        assertEquals("https://mv.music.tc.qq.com/x/480.mp4", list[0].url)
    }

    @Test
    fun qqVidParsedFromTrackInfoAndBlankRejected() {
        val json = JSONObject(
            """{"songinfo":{"data":{"track_info":{"mv":{"vid":"u00222le4ox"}}}}}"""
        )
        assertEquals("u00222le4ox", parseQqMvVid(json))
        assertNull(parseQqMvVid(JSONObject("""{"songinfo":{"data":{"track_info":{"mv":{"vid":""}}}}}}""")))
        assertNull(parseQqMvVid(JSONObject("""{"songinfo":{"data":{"track_info":{"mv":{"vid":"null"}}}}}}""")))
        assertNull(parseQqMvVid(JSONObject("""{"songinfo":{"data":{"track_info":{}}}}""")))
    }

    // ---- 网易云 ----

    @Test
    fun neteaseSongMvIdNumericAndMissing() {
        assertEquals("5436712", parseNeteaseSongMvId(JSONObject("""{"songs":[{"mv":5436712}]}""")))
        assertEquals("5436712", parseNeteaseSongMvId(JSONObject("""{"songs":[{"mv":"5436712"}]}""")))
        assertNull(parseNeteaseSongMvId(JSONObject("""{"songs":[{"mv":0}]}""")))
        assertNull(parseNeteaseSongMvId(JSONObject("""{"songs":[{"mv":null}]}""")))
        assertNull(parseNeteaseSongMvId(JSONObject("""{"songs":[{}]}""")))
        assertNull(parseNeteaseSongMvId(JSONObject("""{"songs":[]}""")))
    }

    @Test
    fun neteaseDetailParsesBrsAndUpgradesCover() {
        val video = parseNeteaseMvDetail(neDetailJson)
        assertNotNull(video)
        video!!
        assertEquals("netease", video.provider)
        assertEquals("5436712", video.id)
        assertEquals("广岛之恋", video.title)
        assertEquals("莫文蔚", video.artist)
        assertEquals("https://p1.music.126.net/ijUg7s_2S8GMbTNsYiepJA==/18676304511774727.jpg", video.cover)
        assertEquals(378040L, video.durationMs)
        assertEquals(listOf("480P", "240P"), video.qualities.map { it.label })
        assertEquals(listOf(480, 240), video.qualities.map { it.height })
        assertTrue(video.qualities.all { it.url.startsWith("https://vodkgeyttp8.vod.126.net/") })
    }

    @Test
    fun neteaseDetailRejectsMissingData() {
        assertNull(parseNeteaseMvDetail(JSONObject("""{"code":200}""")))
        assertNull(parseNeteaseMvDetail(JSONObject("""{"data":{"id":1}}""")))
        assertNull(parseNeteaseMvDetail(JSONObject("""{"data":{"name":"x"}}""")))
    }

    @Test
    fun neteaseUrlParsesHeightAndUpgradesScheme() {
        val q = parseNeteaseMvUrl(neUrlJson)
        assertNotNull(q)
        q!!
        assertEquals("480P", q.label)
        assertEquals(480, q.height)
        assertEquals(
            "https://vodkgeyttp8.vod.126.net/cloudmusic/b/480.mp4?wsSecret=y&wsTime=1",
            q.url
        )
        assertNull(parseNeteaseMvUrl(JSONObject("""{"data":{"url":""}}""")))
        assertNull(parseNeteaseMvUrl(JSONObject("""{"data":{"url":"http://evil.invalid/a.mp4"}}""")))
    }

    // ---- 酷我 ----

    @Test
    fun kuwoRejectsMp3AndNonMp4() {
        assertNull(
            parseKuwoMvUrl("""{"code": 200, "msg": "success", "url": "https://kw-bj.kuwo.cn/x/588957081.mp3"}""")
        )
        assertNull(parseKuwoMvUrl("https://kw-bj.kuwo.cn/x/a.mp3?format=mp4"))
        assertNull(parseKuwoMvUrl("<html>error</html>"))
        assertNull(parseKuwoMvUrl(""))
        assertNull(parseKuwoMvUrl("""{"code":500,"url":"https://kw-bj.kuwo.cn/x/a.mp4"}"""))
    }

    @Test
    fun kuwoAcceptsJsonAndPlainMp4() {
        assertEquals(
            "https://kw-bj.kuwo.cn/x/a.mp4",
            parseKuwoMvUrl("""{"code":200,"url":"https://kw-bj.kuwo.cn/x/a.mp4"}""")
        )
        // http 酷我链接升级为 https 后再判断扩展名
        assertEquals(
            "https://kw-bj.kuwo.cn/x/a.mp4?from=web",
            parseKuwoMvUrl("http://kw-bj.kuwo.cn/x/a.mp4?from=web")
        )
        // 保留 query 参数，仅按去掉 query 的路径判断扩展名
        assertEquals(
            "https://kw-bj.kuwo.cn/x/b.mp4?token=1",
            parseKuwoMvUrl("https://kw-bj.kuwo.cn/x/b.mp4?token=1")
        )
        // data 字段兜底
        assertEquals(
            "https://kw-bj.kuwo.cn/x/c.mp4",
            parseKuwoMvUrl("""{"code":200,"url":"","data":"https://kw-bj.kuwo.cn/x/c.mp4"}""")
        )
    }

    // ---- 波点 ----

    @Test
    fun bodianParsesHighLowAndSecondsDuration() {
        val video = parseBodianMvInfo(bdMvJson, "music-1")
        assertNotNull(video)
        video!!
        assertEquals(BD, video.provider)
        assertEquals("188215744", video.id)
        assertEquals("Dạ Vũ (夜舞)", video.title)
        assertEquals("https://img3.kuwo.cn/wmvpic/700/96/41/1518138733.jpg", video.cover)
        assertEquals(226000L, video.durationMs)
        assertEquals(listOf("高清", "流畅"), video.qualities.map { it.label })
        assertEquals(listOf(720, 480), video.qualities.map { it.height })
        assertEquals(listOf(2000, 512), video.qualities.map { it.bitrate })
        assertTrue(video.qualities.all { it.url.startsWith("https://bd-bj.kuwo.cn/") })
    }

    @Test
    fun bodianDedupesIdenticalUrlsAndRejectsEmpty() {
        val json = JSONObject(
            """{"data":{"mv":{"name":"同名","highUrl":"https://bd-bj.kuwo.cn/a.mp4",
               "lowUrl":"https://bd-bj.kuwo.cn/a.mp4","mvDuration":10}}}"""
        )
        val video = parseBodianMvInfo(json, "m2")
        assertNotNull(video)
        assertEquals(1, video!!.qualities.size)
        assertEquals("高清", video.qualities[0].label)
        assertNull(parseBodianMvInfo(JSONObject("""{"data":{}}"""), "m3"))
        assertNull(parseBodianMvInfo(JSONObject("""{"data":{"mv":{"name":"无链"}}}"""), "m3"))
        assertNull(parseBodianMvInfo(JSONObject("""{"data":{"mv":{"highUrl":"https://bd-bj.kuwo.cn/a.mp4"}}}"""), "m3"))
    }

    // ---- 酷狗 ----

    @Test
    fun kugouParsesSqRqLeOrderAndKeepsCleartextCdn() {
        val video = parseKugouMv(kgMvJson)
        assertNotNull(video)
        video!!
        assertEquals(KG, video.provider)
        assertEquals("117613", video.id)
        assertEquals("晴天", video.title)
        assertEquals("周杰伦", video.artist)
        assertEquals("https://imge.kugou.com/mvhdpic/480/20200620/cover.jpg", video.cover)
        assertEquals(317400L, video.durationMs)
        assertEquals(listOf("SQ", "HQ", "标准"), video.qualities.map { it.label })
        assertEquals(listOf(1080, 720, 480), video.qualities.map { it.height })
        // 酷狗 CDN 仅 http 可达，保留明文链接
        assertTrue(video.qualities.all { it.url.startsWith("http://fsmvpc.kugou.com/") })
    }

    @Test
    fun kugouFallsBackToBackupUrlAndRejectsZeroSize() {
        val json = JSONObject(
            """{"mvdata":{"sq":{"downurl":"","backupdownurl":["http:\/\/fsmvpc.tx.kugou.com\/b\/sq.mp4"],
                 "filesize":100,"bitrate":9},
               "rq":{"downurl":"http:\/\/fsmvpc.kugou.com\/a\/rq.mp4","filesize":0,"bitrate":1}},
               "songname":"x","singer":"y"}"""
        )
        val video = parseKugouMv(json)
        assertNotNull(video)
        assertEquals(1, video!!.qualities.size)
        assertEquals("SQ", video.qualities[0].label)
        assertEquals("http://fsmvpc.tx.kugou.com/b/sq.mp4", video.qualities[0].url)
        assertEquals("kugou", video.id)
        assertNull(parseKugouMv(JSONObject("""{}""")))
        assertNull(parseKugouMv(JSONObject("""{"mvdata":{}}""")))
    }

    @Test
    fun kugouHashRequiresSixteenCharsAndNonZero() {
        assertEquals("9C2EE96C98E7DA251AF731875D9E2CB4", parseKugouMvHash(JSONObject("""{"mvhash":"9C2EE96C98E7DA251AF731875D9E2CB4"}""")))
        assertNull(parseKugouMvHash(JSONObject("""{"mvhash":"00000000000000000000000000000000"}""")))
        assertNull(parseKugouMvHash(JSONObject("""{"mvhash":"abc"}""")))
        assertNull(parseKugouMvHash(JSONObject("""{"mvhash":"null"}""")))
        assertNull(parseKugouMvHash(JSONObject("""{}""")))
    }

    // ---- URL 规范化 ----

    @Test
    fun normalizeMvUrlSchemePortAndHostRules() {
        assertEquals(
            "https://mv.music.tc.qq.com/x/a.mp4?fname=a.mp4",
            normalizeMvUrl(" https://mv.music.tc.qq.com/x/a.mp4?fname=a.mp4 ")
        )
        // 仅酷狗保留明文 80
        assertEquals(
            "http://fsmvpc.kugou.com/a/b.mp4",
            normalizeMvUrl("http://fsmvpc.kugou.com/a/b.mp4")
        )
        // 已知平台 http 升级为 https:443
        assertEquals(
            "https://kw-bj.kuwo.cn/a/b.mp4?from=x",
            normalizeMvUrl("http://kw-bj.kuwo.cn/a/b.mp4?from=x")
        )
        assertEquals(
            "https://mv.music.tc.qq.com/a/b.mp4",
            normalizeMvUrl("http://mv.music.tc.qq.com/a/b.mp4")
        )
        assertEquals(
            "https://vodkgeyttp8.vod.126.net/a/b.mp4",
            normalizeMvUrl("http://vodkgeyttp8.vod.126.net/a/b.mp4")
        )
        // 非白名单 http 拒绝；非标准端口拒绝；带凭据拒绝
        assertNull(normalizeMvUrl("http://evil.invalid/a/b.mp4"))
        assertNull(normalizeMvUrl("https://mv.music.tc.qq.com:8443/a.mp4"))
        assertNull(normalizeMvUrl("http://mv.music.tc.qq.com:8080/a.mp4"))
        assertNull(normalizeMvUrl("https://user:pass@mv.music.tc.qq.com/a.mp4"))
        assertNull(normalizeMvUrl("not a url"))
        assertNull(normalizeMvUrl(""))
        assertNull(normalizeMvUrl("https://localhost/a.mp4"))
        // https 任意已知公网主机合法
        assertEquals("https://cdn.example.com/a.mp4", normalizeMvUrl("https://cdn.example.com/a.mp4"))
    }

    // ---- 清晰度排序与挑选 ----

    @Test
    fun sortDedupesByUrlAndOrdersByHeightThenBitrate() {
        val list = listOf(
            MvQuality("480P", "https://a/1.mp4", 480, 0),
            MvQuality("720P", "https://a/2.mp4", 720, 0),
            MvQuality("480P", "https://a/1.mp4", 480, 0),
            MvQuality("同高", "https://a/3.mp4", 720, 900),
            MvQuality("同高2", "https://a/4.mp4", 720, 1800),
        )
        val sorted = sortMvQualities(list)
        assertEquals(listOf("https://a/4.mp4", "https://a/3.mp4", "https://a/2.mp4", "https://a/1.mp4"), sorted.map { it.url })
    }

    @Test
    fun pickQualityHonoursTargetAndFallsBackDownward() {
        val q = listOf(
            MvQuality("1080P", "https://a/1080.mp4", 1080),
            MvQuality("720P", "https://a/720.mp4", 720),
            MvQuality("480P", "https://a/480.mp4", 480),
        )
        assertNull(pickMvQuality(emptyList(), "auto"))
        assertEquals("1080P", pickMvQuality(q, "auto")?.label)
        assertEquals("1080P", pickMvQuality(q, "")?.label)
        assertEquals("720P", pickMvQuality(q, "720")?.label)
        assertEquals("720P", pickMvQuality(q, "720p")?.label)
        assertEquals("720P", pickMvQuality(q, "720P")?.label)
        // 目标高度不存在时退到不高于目标的最高档
        assertEquals("720P", pickMvQuality(q, "900")?.label)
        assertEquals("1080P", pickMvQuality(q, "1440")?.label)
        // 低于最低档时退回首项（最高）
        assertEquals("1080P", pickMvQuality(q, "240")?.label)
        // 高度全为 0 时按第一项
        val unknown = listOf(MvQuality("A", "https://a/a.mp4"), MvQuality("B", "https://a/b.mp4"))
        assertEquals("A", pickMvQuality(unknown, "720")?.label)
    }

    // ---- 平台识别与请求头 ----

    @Test
    fun providerMappingMatchesFivePlatformsOnly() {
        assertEquals(PROVIDER_QQ, mvProviderOf(song(PROVIDER_QQ)))
        assertEquals("netease", mvProviderOf(song("")))
        assertEquals("netease", mvProviderOf(song("netease")))
        assertEquals(KG, mvProviderOf(song(KG)))
        assertEquals(KW, mvProviderOf(song(KW)))
        assertEquals(BD, mvProviderOf(song(BD)))
        assertEquals(QS, mvProviderOf(song(QS)))
        assertNull(mvProviderOf(song("local")))
        // 本地歌曲不支持
        assertNull(mvProviderOf(song(PROVIDER_QQ, cloud = false)))
        assertFalse(mvSupports(song(PROVIDER_QQ, cloud = false)))
        assertTrue(mvSupports(song(KW)))
        assertTrue(mvSupports(song("")))
        assertFalse(mvSupports(song("apple")))
    }

    @Test
    fun playbackHeadersCarryPlatformRefererAndUserAgent() {
        val qq = mvPlaybackHeaders(PROVIDER_QQ)
        assertEquals("https://y.qq.com/", qq["Referer"])
        assertTrue(qq["User-Agent"]!!.contains("Windows NT"))

        val ne = mvPlaybackHeaders("netease")
        assertEquals("https://music.163.com/", ne["Referer"])

        val kw = mvPlaybackHeaders(KW)
        assertEquals("https://www.kuwo.cn/", kw["Referer"])
        assertTrue(kw["User-Agent"]!!.contains("Windows NT"))

        val bd = mvPlaybackHeaders(BD)
        assertEquals("https://www.kuwo.cn/", bd["Referer"])
        assertEquals("Dart/3.3 (dart:io)", bd["User-Agent"])

        val kg = mvPlaybackHeaders(KG)
        assertEquals("https://www.kugou.com/", kg["Referer"])
        assertTrue(kg["User-Agent"]!!.contains("iPhone"))

        assertTrue(mvPlaybackHeaders("unknown").isEmpty())
        // 视频请求不带 Cookie 等账号凭据
        assertTrue((qq.keys + ne.keys + kw.keys + bd.keys + kg.keys).none { it.equals("Cookie", ignoreCase = true) })
    }

    // ---- 解析结果类型 ----

    @Test
    fun mvResultVariantsCarryExpectedPayload() {
        val ready: MvResult = MvResult.Ready(
            MusicVideo(provider = KW, id = "1", title = "t", qualities = listOf(MvQuality("480P", "https://kw-bj.kuwo.cn/a.mp4", 480)))
        )
        assertTrue(ready is MvResult.Ready)
        assertEquals(1, (ready as MvResult.Ready).video.qualities.size)
        val failed: MvResult = MvResult.Failed("network")
        assertEquals("network", (failed as MvResult.Failed).reason)
        assertTrue((MvResult.Unsupported as MvResult) is MvResult.Unsupported)
    }

    // ---- MV 搜索解析 ----

    @Test
    fun neteaseMvSearchParsesMvsAndCount() {
        val json = JSONObject(
            """{"result":{"mvCount":2,"mvs":[
               {"id":5436712,"name":"广岛之恋","artistName":"莫文蔚",
                "cover":"http://p1.music.126.net/a.jpg","duration":378040},
               {"id":99,"name":"<em>晴天</em>","artists":[{"name":"周杰伦"},{"name":"A"}],
                "cover":"https://p2.music.126.net/b.jpg","mvDuration":317000},
               {"id":0,"name":"bad"}
            ]}}"""
        )
        val (hits, total) = parseNeteaseMvSearch(json)
        assertEquals(2, total)
        assertEquals(2, hits.size)
        val first = hits[0]
        assertEquals(SearchCategory.MV, first.kind)
        assertEquals("5436712", first.mvId)
        assertEquals("netease", first.mvProvider)
        assertEquals("广岛之恋", first.title)
        assertEquals("莫文蔚", first.subtitle)
        assertEquals("https://p1.music.126.net/a.jpg", first.artwork)
        assertEquals(378040L, first.mvDurationMs)
        assertEquals("晴天", hits[1].title)
        assertEquals("周杰伦 / A", hits[1].subtitle)
        assertTrue(parseNeteaseMvSearch(JSONObject("{}")).first.isEmpty())
    }

    @Test
    fun qqMvSearchStripsMarkupReadsSingersAndSeconds() {
        val json = JSONObject(
            """{"code":0,"req":{"code":0,"data":{"meta":{"estimate_sum":12},"body":{"item_mv":[
               {"vid":"u00222le4ox","name":"<em>晴天</em>","singer":[{"name":"周杰伦"}],
                "pic":"http://y.gtimg.cn/a.jpg","duration":317},
               {"mv_id":"vid2","title":"X &amp; Y","singername":"<em>歌手</em>","cover_pic":"https://y.gtimg.cn/b.jpg","interval":200},
               {"vid":"","name":"drop"},{"vid":"0","name":"drop2"}
            ]}}}}"""
        )
        val (hits, total) = parseQqMvSearch(json)
        assertEquals(12, total)
        assertEquals(2, hits.size)
        assertEquals("u00222le4ox", hits[0].mvId)
        assertEquals(PROVIDER_QQ, hits[0].mvProvider)
        assertEquals("晴天", hits[0].title)
        assertEquals("周杰伦", hits[0].subtitle)
        assertEquals("https://y.gtimg.cn/a.jpg", hits[0].artwork)
        assertEquals(317000L, hits[0].mvDurationMs)
        assertEquals("X & Y", hits[1].title)
        assertEquals("歌手", hits[1].subtitle)
        assertTrue(parseQqMvSearch(JSONObject("""{"code":1}""")).first.isEmpty())
    }

    @Test
    fun kugouMvSearchPrefersHashAndFallsBackToNumericId() {
        val hash = "9C2EE96C98E7DA251AF731875D9E2CB4"
        val json = JSONObject(
            """{"status":1,"data":{"total":50,"lists":[
               {"MvHash":"$hash","MvID":117613,"MvName":"<em>晴天</em>","SingerName":"周杰伦",
                "Pic":"20200620/cover.jpg","Duration":317},
               {"MvHash":"","MvID":180808,"MvName":"另一首","Singers":[{"SingerName":"甲"},{"SingerName":"乙"}],
                "Pic":"https://imge.kugou.com/x.jpg","Duration":200},
               {"MvHash":"bad","MvID":0,"MvName":"drop"}
            ]}}"""
        )
        val (hits, total) = parseKugouMvSearch(json)
        assertEquals(50, total)
        assertEquals(2, hits.size)
        assertEquals(hash, hits[0].mvId)
        assertEquals(KG, hits[0].mvProvider)
        assertEquals("晴天", hits[0].title)
        assertEquals(317000L, hits[0].mvDurationMs)
        assertEquals("https://imge.kugou.com/mvhdpic/400/20200620/cover.jpg", hits[0].artwork)
        // 缺 hash 时退回数字 MvID，交给 gateway/v1/video 解析
        assertEquals("180808", hits[1].mvId)
        assertEquals("甲、乙", hits[1].subtitle)
        assertEquals("https://imge.kugou.com/x.jpg", hits[1].artwork)
        assertTrue(parseKugouMvSearch(JSONObject("""{"status":0}""")).first.isEmpty())
    }

    @Test
    fun kuwoMvSearchUsesVidNeverMusicRidAndParsesLooseJson() {
        val raw = """{'TOTAL':'2','BASEPICPATH':'http://pic.kuwo.cn/','abslist':[
            {'vid':'588957081','SONGNAME':'<em>晴天</em>','ARTIST':'周杰伦','vid_duration':'317',
             'hts_MVPIC':'http://img.kuwo.cn/a.jpg','MUSICRID':'MUSIC_123456'},
            {'vid':'0','SONGNAME':'drop'},
            {'vid':'123','SONGNAME':'无图','ARTIST':'某','DURATION':'200','MVPIC':'700/1.jpg','MUSICRID':'MUSIC_9'}
        ]}"""
        val json = parseLooseKuwoJson(raw)!!
        val (hits, total) = parseKuwoMvSearch(json)
        assertEquals(2, total)
        assertEquals(2, hits.size)
        assertEquals("588957081", hits[0].mvId)
        assertEquals(KW, hits[0].mvProvider)
        assertEquals("晴天", hits[0].title)
        assertEquals("https://img.kuwo.cn/a.jpg", hits[0].artwork)
        assertEquals(317000L, hits[0].mvDurationMs)
        assertEquals("123", hits[1].mvId)
        assertEquals("https://pic.kuwo.cn/700/1.jpg", hits[1].artwork)
        assertNull(parseLooseKuwoJson(""))
        assertTrue(parseLooseKuwoJson("<html>").let { it == null || parseKuwoMvSearch(it).first.isEmpty() })
        // 纯 JSON 也能解析
        assertEquals("2", parseLooseKuwoJson("""{"TOTAL":"2"}""")!!.optString("TOTAL"))
    }

    @Test
    fun mergedMvHitsDedupesLabelsAndRanksExactMatchesFirst() {
        val exact = MusicSearchHit(1, SearchCategory.MV, "晴天", "周杰伦", "https://a/1.jpg",
            mvId = "a", mvProvider = "qq", mvDurationMs = 1000L)
        val partial = MusicSearchHit(2, SearchCategory.MV, "晴天 现场版", "周杰伦", "",
            mvId = "b", mvProvider = "netease", mvDurationMs = 0L)
        val dup = MusicSearchHit(3, SearchCategory.MV, "晴天", "周杰伦", "https://a/3.jpg",
            mvId = "a", mvProvider = "qq", mvDurationMs = 2000L)
        val page = mergedMvHits(listOf("netease", PROVIDER_QQ), listOf(listOf(partial), listOf(exact, dup)), "晴天")
        assertEquals(2, page.items.size)
        val top = page.items.first()
        assertEquals("a", top.mvId)
        assertEquals(PROVIDER_QQ, top.origin)
        assertEquals(PROVIDER_QQ, top.mvProvider)
        assertTrue(top.subtitle.startsWith("QQ音乐"))
        assertNull(top.song)
        assertTrue(page.items[1].subtitle.startsWith("网易云"))
        assertEquals(2, page.total)
        assertFalse(page.hasMore)
        // 空查询/全空页面不崩溃
        assertTrue(mergedMvHits(emptyList(), emptyList(), "x").items.isEmpty())
    }

    @Test
    fun mvSearchScoreRewardsExactTitleAndPenalisesMismatch() {
        val exact = MusicSearchHit(1, SearchCategory.MV, "晴天", "周杰伦", "https://a/1.jpg", mvId = "a", mvDurationMs = 10L)
        val prefix = MusicSearchHit(2, SearchCategory.MV, "晴天 现场", "周杰伦", "", mvId = "b")
        val other = MusicSearchHit(3, SearchCategory.MV, "七里香", "周杰伦", "", mvId = "c")
        val needle = Recording.canonical("晴天")
        assertTrue(mvSearchScore(exact, needle) > mvSearchScore(prefix, needle))
        assertTrue(mvSearchScore(prefix, needle) > mvSearchScore(other, needle))
        assertEquals(0, mvSearchScore(other, ""))
    }

    @Test
    fun mvHitTokenRoundTripsUnicodeAndReservedChars() {
        val ref = MvHitRef("qq", "u00222le4ox", "晴天 | 现场 & \"Live\"", "周杰伦/莫文蔚", "https://a/b.jpg?x=1&y=2", 317000L)
        val token = mvHitToken(ref)
        // 字段值中的分隔符被百分号转义，只保留 5 个结构分隔符。
        assertEquals(5, token.count { it == '|' })
        assertFalse(token.contains("|现场"))
        assertEquals(ref, parseMvHitToken(token))
        // 简体/表情/换行等 UTF-8 多字节字段
        val unicode = MvHitRef("kugou", "588957081", "夜曲\n🎵", "歌手", "", 0L)
        assertEquals(unicode, parseMvHitToken(mvHitToken(unicode)))
        // 非法 token 返回 null
        assertNull(parseMvHitToken(""))
        assertNull(parseMvHitToken("a|b|c"))
        assertNull(parseMvHitToken("|id|t|a|c|1"))
        assertNull(parseMvHitToken("qq||t|a|c|1"))
        assertNull(parseMvHitToken("qq|id|%zz|a|c|1"))
        assertNull(parseMvHitToken("qq|id|%4|x|y|1"))
        // 旧式歌曲 key（非 token）不会被误判为命中路由
        assertNull(parseMvHitToken("cloud:qq:u00222le4ox"))
    }

    @Test
    fun mvBadgeProviderAllowsOnlyIdResolvablePlatforms() {
        assertEquals(PROVIDER_QQ, mvBadgeProvider(PROVIDER_QQ))
        assertEquals("netease", mvBadgeProvider("netease"))
        assertEquals(KG, mvBadgeProvider(KG))
        assertEquals(KW, mvBadgeProvider(KW))
        assertEquals(BD, mvBadgeProvider(BD))
        assertEquals(QS, mvBadgeProvider(QS))
        assertNull(mvBadgeProvider(""))
    }

}
