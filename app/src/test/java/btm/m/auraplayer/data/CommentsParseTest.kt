package btm.m.auraplayer.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentsParseTest {

    @Test
    fun neteaseHotParsesCommentsAndTotal() {
        val hot = JSONObject(
            """{"code":200,"total":25428,"hasMore":true,
               "hotComments":[
                 {"commentId":4956438,"content":"高一听的[爱心]","likedCount":823327,"time":1413530574252,
                  "timeStr":"2014-10-17","user":{"userId":123,"nickname":"阿明","avatarUrl":"http://p1.music.126.net/a.jpg"}},
                 {"commentId":5453734,"content":"听一辈子","likedCount":400144,"time":1415030000000,
                  "user":{"userId":456,"nickname":"小红","avatarUrl":"http://p2.music.126.net/b.jpg"},
                  "beReplied":[{"user":{"nickname":"楼主"},"content":"原评论"}]}
               ]}"""
        )
        val page = CommentsClient.parseNetease(hot, CommentSort.HOT, 0, 20)
        assertEquals(25428L, page.total)
        assertEquals(2, page.items.size)
        assertTrue(page.hasMore)
        val first = page.items[0]
        assertEquals("4956438", first.id)
        assertEquals("阿明", first.userName)
        assertEquals("https://p1.music.126.net/a.jpg", first.avatar)
        assertEquals(823327L, first.likeCount)
        assertEquals("2014-10-17", first.timeText)
        assertEquals("高一听的❤️", first.content)
        assertTrue(first.hot)
        val second = page.items[1]
        assertEquals("楼主", second.repliedUserName)
        assertEquals("原评论", second.repliedContent)
        assertEquals(400144L, second.likeCount)
    }

    @Test
    fun neteaseLatestPagesByOffset() {
        val root = JSONObject(
            """{"code":200,"total":500,"more":true,"comments":[
                 {"commentId":1,"content":"a","likedCount":1,"time":1618057027143,"user":{"nickname":"u"},"ipLocation":{"location":"上海"}}]}"""
        )
        val page = CommentsClient.parseNetease(root, CommentSort.LATEST, 1, 20)
        assertEquals("上海", page.items[0].ipLocation)
        assertTrue(page.hasMore)
        // nextOffset 是下一页页码（loadNetease 用 page*limit 计算 offset），不是已读条数。
        assertEquals(2, page.nextOffset)
    }

    @Test
    fun neteaseHotKeepsHotCountSeparateFromOverallTotal() {
        val hot = JSONObject(
            """{"code":200,"total":21,"hasMore":false,"hotComments":[
                 {"commentId":1,"content":"a","likedCount":1,"time":1618057027143,"user":{"nickname":"u"}}]}"""
        )
        val page = CommentsClient.parseNetease(hot, CommentSort.HOT, 0, 20, overallTotal = 1969786L)
        assertEquals(1969786L, page.total)
        assertEquals(21L, page.hotCount)
        // 读不到最新接口总数时退回热评条数，不显示 0
        val fallback = CommentsClient.parseNetease(hot, CommentSort.HOT, 0, 20)
        assertEquals(21L, fallback.total)
        assertEquals(21L, fallback.hotCount)
        // 热评下一页按页码推进（loadNetease 以 page*limit 作 offset）
        assertEquals(1, CommentsClient.parseNetease(hot, CommentSort.HOT, 0, 20).nextOffset)
    }

    @Test
    fun qqHotListParsesFloorCommentsImagesAndPaging() {
        val root = JSONObject(
            """{"code":0,"req":{"code":0,"data":{"CommentList":{"Total":3964,"HasMore":true,
               "Comments":[
                 {"CmId":"1!abc","SeqNo":"112","Nick":"十九","Content":"等到专辑的那天","PraiseNum":22802,
                  "PubTime":1657067930,"EncryptUin":"enc1","Avatar":"https://pic6.y.qq.com/a","ReplyCnt":165,
                  "Location":"广东","Pic":"https://music-file.y.qq.com/p.jpg",
                  "SubComments":[{"CmId":"2!sub","Nick":"张昕荃","Content":"昨天有点忙","PraiseNum":1546,
                                  "PubTime":1657067990,"EncryptUin":"enc2","Avatar":""}]}
               ]}}}}"""
        )
        val page = CommentsClient.parseQqHot(root, 0)
        assertEquals(3964L, page.total)
        assertTrue(page.hasMore)
        // 热评接口的 Total 是热评条数；整体评论数由最新接口给出时 hotCount 仍为热评数
        val withOverall = CommentsClient.parseQqHot(root, 0, overallTotal = 230665L)
        assertEquals(230665L, withOverall.total)
        assertEquals(3964L, withOverall.hotCount)
        assertEquals(1, page.nextOffset)
        val row = page.items[0]
        assertEquals("1!abc", row.id)
        assertEquals("等到专辑的那天", row.content)
        assertEquals("十九", row.userName)
        assertEquals(22802L, row.likeCount)
        assertEquals(1657067930_000L, row.timestamp)
        assertEquals("广东", row.ipLocation)
        assertEquals("https://music-file.y.qq.com/p.jpg", row.imageUrl)
        assertTrue(row.hot)
        assertEquals(165, row.replyCount)
        assertEquals(1, row.replies.size)
        assertEquals("张昕荃", row.replies[0].userName)
        assertEquals("昨天有点忙", row.replies[0].content)
        assertEquals(1546L, row.replies[0].likeCount)
    }

    @Test
    fun qqLatestParsesBodyAndPaging() {
        val root = JSONObject(
            """{"code":0,"comment":{"commenttotal":45,"commentlist":[
               {"commentid":"1!x","rootcommentid":"1!x","rootcommentcontent":"虽然叫晴天 [em]e400846[/em]",
                "rootcommentnick":"@Cheer","praisenum":268998,"time":1475808377,"is_hot":1,
                "avatarurl":"https://wx.qlogo.cn/a.jpg","replynum":2,
                "middlecommentcontent":[{"subcommentid":"1!sub","replynick":"@Young","subcommentcontent":"许你一个大大的晴天","praisenum":3}]}
            ]}}"""
        )
        val page = CommentsClient.parseQqLatest(root, 0)
        assertEquals(45L, page.total)
        assertTrue(page.hasMore)
        assertFalse(CommentsClient.parseQqLatest(root, 2).hasMore)
        val row = page.items[0]
        assertEquals("1!x", row.id)
        assertEquals("虽然叫晴天 😘", row.content)
        assertEquals("Cheer", row.userName)
        assertEquals("https://wx.qlogo.cn/a.jpg", row.avatar)
        assertEquals(268998L, row.likeCount)
        assertEquals(1475808377_000L, row.timestamp)
        assertTrue(row.hot)
        assertEquals(1, row.replies.size)
        assertEquals("Young", row.replies[0].userName)
    }

    @Test
    fun kuwoLatestAndHotUseNcommentLayout() {
        val latest = JSONObject(
            """{"code":"200","comments_counts":9320,"hot_comments_counts":1128,"total":9320,"totalPage":466,
               "comments":[{"id":"1007313158","msg":"我的青春没有后悔","u_name":"秀儿","u_pic":"http://img1.kuwo.cn/a.jpg",
                            "like_num":"0","time":"1797339244","u_id":"1","child_comment_count":1,
                            "child_comments":[{"id":"9","msg":"唉…","u_name":"甲","u_pic":"","like_num":"0","time":"1796741429","u_id":"2"}]}]}"""
        )
        val latestPage = CommentsClient.parseKuwo(latest, CommentSort.LATEST, 0, 20)
        assertEquals(9320L, latestPage.total)
        assertEquals(1128L, latestPage.hotCount)
        assertTrue(latestPage.hasMore)
        val row = latestPage.items[0]
        assertEquals("我的青春没有后悔", row.content)
        assertEquals(1, row.replies.size)
        assertEquals("唉…", row.replies[0].content)
        assertTrue(row.timestamp == 1797339244000L)
        assertFalse(CommentsClient.parseKuwo(latest, CommentSort.LATEST, 465, 20).hasMore)

        val hot = JSONObject(
            """{"code":"200","comments_counts":9320,"hot_comments_counts":1128,"total":1128,"totalPage":57,
               "hot_comments":[{"id":"212405904","msg":"好听的歌","u_name":"就是要懂啊","u_pic":"http://q.qlogo.cn/a.jpg",
                                "like_num":"5291","time":"1501415134","u_id":"3","mpic":"https://img.kuwo.cn/p.jpg"}]}"""
        )
        val hotPage = CommentsClient.parseKuwo(hot, CommentSort.HOT, 0, 20)
        assertEquals(9320L, hotPage.total)
        assertEquals(1128L, hotPage.hotCount)
        assertTrue(hotPage.hasMore)
        assertEquals(5291L, hotPage.items[0].likeCount)
        assertEquals("https://img.kuwo.cn/p.jpg", hotPage.items[0].imageUrl)
    }

    @Test
    fun kugouSignatureWithFixtureValues() {
        val params = CommentsClient.kugouParams("b3a52a7a958bf0aed0ebfba2e9a818b7", 0, 1700000000000L, "fixture-code", "fixture-mid")
        assertEquals("a76763542c61b012a7ec30e4d20363c2", CommentsClient.kugouSignature(params, "fixture-key"))
        assertTrue(params.contains("&p=1&"))
        assertTrue(params.contains("&clientver=11409&"))
    }

    @Test
    fun kugouSignatureMatchesReferenceVector() {
        org.junit.Assume.assumeTrue("Requires the original local client settings",
            btm.m.auraplayer.BuildConfig.KG_SIGN_KEY.isNotEmpty() &&
            btm.m.auraplayer.BuildConfig.KG_CODE.isNotEmpty() &&
            btm.m.auraplayer.BuildConfig.KG_MID.isNotEmpty())
        val params = CommentsClient.kugouParams("b3a52a7a958bf0aed0ebfba2e9a818b7", 0, 1700000000000L)
        assertEquals("5a669cdf6082211d236a7bd0486a56fc", CommentsClient.kugouSignature(params))
        assertTrue(params.contains("&p=1&"))
        assertTrue(params.contains("&clientver=11409&"))
    }

    @Test
    fun kugouRankNewestParsesFieldsRepliesAndImages() {
        val root = JSONObject(
            """{"status":1,"err_code":0,"childrenid":"20505418","count":714133,"combine_count":0,"current_page":1,
               "list":[{"id":1666797300,"content":"美好的晴天 [at=123]朋友[/at]","addtime":"2024-07-15 12:32:23","reply_num":873,
                        "user_id":1148157958,"user_name":"Snowy","user_pic":"http://imge.kugou.com/a.jpg",
                        "puser":"楼主","pcontent":"原评论",
                        "like":{"count":26398,"likenum":26398},
                        "atlist":[{"id":123,"name":"小明"}],
                        "images":[{"url":"https://cmtimgbssdl.cloud.kugou.com/x.jpg"}],
                        "extdata":"{\"city\":\"合肥市\"}",
                        "replys":[{"id":519944657,"content":"Jay最催泪","addtime":"2020-06-05 21:00:41","user_name":"Jay",
                                   "user_pic":"http://imge.kugou.com/b.jpg","user_id":111,"like":{"likenum":17977}}]}]}"""
        )
        val page = CommentsClient.parseKugou(root, CommentSort.LATEST, 0)
        assertEquals(714133L, page.total)
        assertTrue(page.hasMore)
        assertFalse(page.items.isEmpty())
        val row = page.items[0]
        assertEquals("1666797300", row.id)
        assertEquals("美好的晴天 @小明 朋友", row.content)
        assertEquals("Snowy", row.userName)
        assertEquals("https://imge.kugou.com/a.jpg", row.avatar)
        assertEquals(26398L, row.likeCount)
        assertEquals("合肥市", row.ipLocation)
        assertEquals("合肥市", row.ipLocation)
        assertEquals(873, row.replyCount)
        assertEquals("https://cmtimgbssdl.cloud.kugou.com/x.jpg", row.imageUrl)
        assertEquals("楼主", row.repliedUserName)
        assertEquals("原评论", row.repliedContent)
        assertEquals(1, row.replies.size)
        assertEquals("Jay", row.replies[0].userName)
        assertEquals(17977L, row.replies[0].likeCount)
    }

    @Test
    fun kugouRankToplikedAcceptsEmptyListStringAndErrors() {
        val empty = JSONObject("""{"list":"","count":0,"childrenid":"32100650","err_code":0}""")
        val page = CommentsClient.parseKugou(empty, CommentSort.HOT, 0)
        assertTrue(page.items.isEmpty())
        assertEquals(0L, page.total)
        assertFalse(page.hasMore)

        val root = JSONObject(
            """{"err_code":0,"childrenid":"20505418","count":3,"combine_count":0,
               "list":[{"id":315129160,"content":"虽然叫晴天","addtime":"2018-06-09 08:18:42","reply_num":2198,
                        "user_name":"斯蒂芬梅西","user_pic":"http://imge.kugou.com/b.jpg",
                        "like":{"count":122533,"likenum":122533},"extdata":"{\"city\":\"宣城市\"}"}]}"""
        )
        val top = CommentsClient.parseKugou(root, CommentSort.HOT, 0)
        assertEquals(122533L, top.items[0].likeCount)
        assertEquals("宣城市", top.items[0].ipLocation)
        assertTrue(top.items[0].hot)
        assertEquals(3L, top.hotCount)
        assertFalse(top.hasMore)

        var threw = false
        try {
            CommentsClient.parseKugou(JSONObject("""{"err_code":60100,"count":0,"list":""}"""), CommentSort.LATEST, 0)
        } catch (_: CommentException) { threw = true }
        assertTrue(threw)
    }

    @Test
    fun qishuiShareStructParsesAndSorts() {
        val struct = JSONObject(
            """{"count":67719,"comments":[
               {"id":"7502476976479126331","content":"灯火阑珊","count_digged":10748,"time_created":1746806549,
                "count_reply":492,"featured":true,"ip_label":"江西",
                "user":{"id":"3085654053622032","nickname":"StitchVoss",
                        "medium_avatar_url":{"uri":"tos-cn-avt-0015_x","urls":["https://p3.douyinpic.com/aweme/720x720/aweme-avatar/a.jpeg"]}}},
               {"id":"7502476976479126332","content":"新评论","count_digged":3,"time_created":1750000000,
                "count_reply":0,"featured":false,"ip_label":"广东",
                "user":{"id":"9","nickname":"后来者"}}]}"""
        )
        val hot = CommentsClient.parseQishuiStruct(struct, CommentSort.HOT)
        assertEquals(67719L, hot.total)
        assertEquals("7502476976479126331", hot.items[0].id)
        assertEquals(10748L, hot.items[0].likeCount)
        assertEquals("江西", hot.items[0].ipLocation)
        assertTrue(hot.items[0].avatar.startsWith("https://p3.douyinpic.com/"))
        assertEquals("share_preview", hot.notice)
        val latest = CommentsClient.parseQishuiStruct(struct, CommentSort.LATEST)
        assertEquals("7502476976479126332", latest.items[0].id)
    }

    @Test
    fun sodaPcCommentsDecodeAlternateFieldsAndCursor() {
        val root = JSONObject(
            """{"comments":[
                 {"comment_id":"c1","text":"好听","digg_count":12,"reply_count":3,"timestamp":1746806549,
                  "user":{"user_id":"u1","nickname":"甲","avatar_url":"http://p3.douyinpic.com/a.jpg"}}],
               "total_count":20,"has_more":true,"cursor":"next-1"}"""
        )
        val page = SodaClient.decodeComments(root)
        assertEquals(20L, page.total)
        assertTrue(page.hasMore)
        assertEquals("next-1", page.cursor)
        assertEquals("c1", page.items[0].id)
        assertEquals("好听", page.items[0].content)
        assertEquals(12L, page.items[0].likeCount)
        assertEquals(3, page.items[0].replyCount)
        assertEquals(1746806549000L, page.items[0].timestamp)
        assertEquals("https://p3.douyinpic.com/a.jpg", page.items[0].avatar)
    }

    @Test
    fun sodaPcOfficialFieldsDecodeImagesRepliesAndCountString() {
        val root = JSONObject(
            """{"status_info":{"status_code":0},"count":"4006","cursor":"20","has_more":true,
               "comments":[
                 {"id":"7711362947678929727","content":"双帝之战","count_digged":511,"time_created":1795547724,
                  "count_reply":63,"featured":true,"ip_label":"山东","user":{"id":"110189494395","nickname":"园长",
                    "medium_avatar_url":{"uri":"aweme-avatar/x","urls":["https://p11.douyinpic.com/aweme/720x720/aweme-avatar/a.jpeg"]}},
                  "image_list":[{"origin_url":{"uri":"tos-cn-i-x","urls":["https://p5-sign.douyinpic.com/tos-cn-i-x/a~tplv-7.image?x=1"]},
                                 "medium_url":{"uri":"tos-cn-i-x","urls":["https://p5-sign.douyinpic.com/tos-cn-i-x/a~tplv-7.image?x=1"]}}],
                  "reply_comments":[
                    {"id":"7711818714861519674","content":"后会有期","count_digged":111,"time_created":1795547724,
                     "ip_label":"山东","user":{"id":"1225317507670091","nickname":"皓宇"}}]}]}"""
        )
        val page = SodaClient.decodeComments(root)
        assertEquals(4006L, page.total)
        assertTrue(page.hasMore)
        assertEquals("20", page.cursor)
        val comment = page.items[0]
        assertEquals("7711362947678929727", comment.id)
        assertEquals("园长", comment.userName)
        assertEquals("110189494395", comment.userId)
        assertEquals(511L, comment.likeCount)
        assertEquals(63, comment.replyCount)
        assertEquals("山东", comment.ipLocation)
        assertTrue(comment.hot)
        assertEquals(1795547724000L, comment.timestamp)
        assertTrue(comment.avatar.startsWith("https://p11.douyinpic.com/"))
        assertEquals(1, comment.images.size)
        assertTrue(comment.images[0].startsWith("https://p5-sign.douyinpic.com/"))
        assertEquals(1, comment.replies.size)
        assertEquals("7711818714861519674", comment.replies[0].id)
        assertEquals("后会有期", comment.replies[0].content)
        assertEquals(111L, comment.replies[0].likeCount)
        assertEquals("1225317507670091", comment.replies[0].userId)
        assertFalse(comment.liked)
    }

    @Test
    fun sodaPcLikedFlagReadsUserDigged() {
        val page = SodaClient.decodeComments(JSONObject(
            """{"count":"1","comments":[{"id":"c1","content":"a","user_digged":true,"user":{"id":"u1","nickname":"甲"}}]}"""
        ))
        assertTrue(page.items[0].liked)
    }

    @Test
    fun sodaRepliesDecodeOfficialReplyInfos() {
        val page = SodaClient.decodeReplies(JSONObject(
            """{"reply_infos":[{"id":"r1","content":"后会有期","count_digged":19,"time_created":1795698363,
                 "ip_label":"山东","user":{"id":"u2","nickname":"皓宇"}}],"count":"176","cursor":"20","has_more":true}"""
        ))
        assertEquals(176L, page.total)
        assertEquals("r1", page.items[0].id)
        assertEquals("皓宇", page.items[0].userName)
        assertEquals(19L, page.items[0].likeCount)
        assertEquals("山东", page.items[0].ipLocation)
        assertEquals("20", page.cursor)
        assertTrue(page.hasMore)
    }

    @Test
    fun canPostAllowsProvidersWithWriteProtocols() {
        val qs = Song(id = 7707598859087480851, title = "t", artist = "a", album = "", uri = "aura://catalog/qishui/7707598859087480851", cloud = true, provider = QS)
        assertTrue(CommentsClient.canPost(qs))
        assertEquals(280, CommentsClient.maxCommentLength(qs))
        assertTrue(CommentsClient.canLike(qs))
        assertFalse(CommentsClient.canPost(qs.copy(provider = KW, uri = "aura://catalog/kuwo/1")))
        assertFalse(CommentsClient.canPost(qs.copy(provider = BD, uri = "aura://catalog/bodian/1")))
        assertFalse(CommentsClient.canPost(qs.copy(cloud = false, uri = "file:///a.mp3")))
        val netease = Song(id = 1, title = "t", artist = "a", album = "", uri = "aura://netease/1", cloud = true)
        assertTrue(CommentsClient.canPost(netease))
        assertTrue(CommentsClient.canLike(netease))
        assertEquals(140, CommentsClient.maxCommentLength(netease))
        val qq = Song(id = 2, title = "t", artist = "a", album = "", uri = "aura://qqmusic/abc", cloud = true, provider = PROVIDER_QQ)
        assertTrue(CommentsClient.canPost(qq))
        assertFalse(CommentsClient.canLike(qq))
        val kugou = qs.copy(provider = KG, uri = "aura://catalog/kugou/1/" + "a".repeat(32))
        assertTrue(CommentsClient.canPost(kugou))
        assertFalse(CommentsClient.canLike(kugou))
    }

    @Test
    fun kugouCommentWriteResultClassifiesSuccessAndRiskControl() {
        assertTrue(CommentsClient.kugouCommentOk(JSONObject("""{"status":1,"error_code":0}""")))
        assertTrue(CommentsClient.kugouCommentOk(JSONObject("""{"status":1}""")))
        assertFalse(CommentsClient.kugouCommentOk(null))
        assertFalse(CommentsClient.kugouCommentOk(JSONObject("""{"status":0,"error_code":20028}""")))
        assertEquals("KUGOU_VERIFY", CommentsClient.kugouCommentError(JSONObject("""{"status":0,"error_code":20028,"msg":"需要验证"}""")))
        assertEquals("KUGOU_VERIFY", CommentsClient.kugouCommentError(JSONObject("""{"status":0,"error_code":60045,"ssaCode":"x"}""")))
        assertEquals("评论太频繁", CommentsClient.kugouCommentError(JSONObject("""{"status":0,"error_code":12345,"msg":"评论太频繁"}""")))
        assertEquals("KUGOU_999", CommentsClient.kugouCommentError(JSONObject("""{"status":0,"error_code":999}""")))
        assertEquals("KUGOU_FAILED", CommentsClient.kugouCommentError(null))
        assertEquals("好听", CommentsClient.kugouQuoteText("好听//@张三:原评论"))
        assertEquals("好听", CommentsClient.kugouQuoteText("  好听  "))
    }

    @Test
    fun qqAndKugouRowsCarryLikedAndOwnFlags() {
        val hot = JSONObject("""{"req":{"code":0,"data":{"CommentList":{"Total":1,"HasMore":false,"Comments":[
            {"CmId":"c1","Nick":"我","Content":"hi","PraiseNum":3,"IsPraised":1,"IsSelf":1,
             "SubComments":[{"CmId":"r1","Nick":"他","Content":"yo","IsPraised":0,"IsSelf":0}]}]}}}}""")
        val page = CommentsClient.parseQqHot(hot, 0)
        assertTrue(page.items[0].liked)
        assertTrue(page.items[0].own)
        assertFalse(page.items[0].replies[0].liked)
        assertFalse(page.items[0].replies[0].own)

        val latest = JSONObject(
            """{"code":0,"comment":{"commenttotal":1,"commentlist":[
               {"commentid":"c2","rootcommentid":"c2","rootcommentnick":"@他","rootcommentcontent":"hey",
                "praisenum":2,"ispraised":1,"isself":1,"time":1700000000,
                "middlecommentcontent":[{"subcommentid":"s2","replynick":"@她","subcommentcontent":"yo","ispraised":1}]}
            ]}}"""
        )
        val latestPage = CommentsClient.parseQqLatest(latest, 0)
        assertTrue(latestPage.items[0].liked)
        assertTrue(latestPage.items[0].own)
        assertTrue(latestPage.items[0].replies[0].liked)
    }

    @Test
    fun kugouPageExposesChildrenAndSpecialIds() {
        val root = JSONObject("""{"childrenid":"20505418","count":1,"list":[{"id":"9001","user_id":"u1","user_name":"A","content":"好听","special_child_id":"20505418","special_id":"2364","album_audio_id":"777","like":{"likenum":5,"haslike":true}}]}""")
        val page = CommentsClient.parseKugou(root, CommentSort.HOT, 0)
        assertEquals("20505418", page.childrenId)
        val row = page.items.single()
        assertEquals("20505418", row.specialId)
        assertEquals("777", row.mixSongId)
        assertTrue(row.liked)
        assertEquals("9001", row.id)
    }

    @Test
    fun qqAuthCarriesUinAndTokensOnlyWhenLoggedIn() {
        val empty = CommentsClient.QqAuth.from("")
        assertEquals("0", empty.uin)
        assertFalse(empty.loggedIn)
        // 缺少 music key 的 Cookie 不算登录态
        assertEquals("0", CommentsClient.QqAuth.from("uin=o12345; skey=@abc").uin)
        val cookie = "uin=o123456; qqmusic_key=Q_H_L_abc; skey=@xyz; qm_keyst=Q_H_L_abc"
        val auth = CommentsClient.QqAuth.from(cookie)
        assertTrue(auth.loggedIn)
        assertEquals("123456", auth.uin)
        assertTrue(auth.gtk > 0L)
        assertTrue(auth.gtkModern > 0L)
        assertEquals(cookie, auth.cookie)
    }

    @Test
    fun qqRowsMarkOwnByUinWhenSelfFlagAbsent() {
        val hot = JSONObject("""{"req":{"code":0,"data":{"CommentList":{"Total":1,"HasMore":false,"Comments":[
            {"CmId":"c1","Nick":"我","Content":"hi","PraiseNum":0,"Uin":123456,
             "SubComments":[{"CmId":"r1","Nick":"我","Content":"yo","Uin":"o123456"}]}]}}}}""")
        val page = CommentsClient.parseQqHot(hot, 0, "123456")
        assertTrue(page.items[0].own)
        assertTrue(page.items[0].replies[0].own)
        val other = CommentsClient.parseQqHot(hot, 0, "999")
        assertFalse(other.items[0].own)

        val latest = JSONObject(
            """{"code":0,"comment":{"commenttotal":1,"commentlist":[
               {"commentid":"c2","rootcommentid":"c2","rootcommentnick":"@他","rootcommentcontent":"hey",
                "praisenum":0,"time":1700000000,"rootcommentuin":123456,
                "middlecommentcontent":[{"subcommentid":"s2","replynick":"@她","subcommentcontent":"yo","replyuin":"123456"}]}
            ]}}"""
        )
        val page2 = CommentsClient.parseQqLatest(latest, 0, "123456")
        assertTrue(page2.items[0].own)
        assertTrue(page2.items[0].replies[0].own)
    }

    @Test
    fun kugouRowsMarkOwnByUserId() {
        val root = JSONObject("""{"childrenid":"20505418","count":1,"list":[
            {"id":"9001","user_id":"123456","user_name":"我","content":"好听",
             "replys":[{"id":"9002","user_id":"123456","user_name":"我","content":"回复"}]}]}""")
        val mine = CommentsClient.parseKugou(root, CommentSort.LATEST, 0, "123456")
        assertTrue(mine.items.single().own)
        assertTrue(mine.items.single().replies.single().own)
        val anonymous = CommentsClient.parseKugou(root, CommentSort.LATEST, 0, "")
        assertFalse(anonymous.items.single().own)
        val stranger = CommentsClient.parseKugou(root, CommentSort.LATEST, 0, "777")
        assertFalse(stranger.items.single().own)
    }

    @Test
    fun neteaseRowReadsMineFlagAndUserId() {
        val root = JSONObject(
            """{"code":200,"total":1,"comments":[
                 {"commentId":9,"content":"刚发的","time":1700000000000,"is_mine":1,"user":{"userId":42,"nickname":"我"}}]}"""
        )
        val row = CommentsClient.parseNetease(root, CommentSort.LATEST, 0, 20).items.single()
        assertEquals("42", row.userId)
        assertTrue(row.own)
    }

    @Test
    fun draftCommentMergesWithServerRowAndKeepsOwn() {
        val server = listOf(
            Comment(id = "s1", userName = "别人", content = "好听", userId = "9"),
            Comment(id = "s2", userName = "我", content = "我发的", userId = "42"),
        )
        val byId = Comment(id = CommentsClient.CommentDrafts.id("s2"), userName = "我", content = "我发的", userId = "42", own = true)
        val (mergedId, leftId) = CommentsClient.CommentDrafts.merge(server, listOf(byId))
        assertTrue(leftId.isEmpty())
        assertEquals(listOf("s1", "s2"), mergedId.map { it.id })
        assertTrue(mergedId[1].own)

        // 上游没给 created id：按「同用户 + 同内容」合并
        val byContent = Comment(id = CommentsClient.CommentDrafts.id(""), userName = "我", content = "我发的", userId = "42", own = true)
        val (mergedC, leftC) = CommentsClient.CommentDrafts.merge(server, listOf(byContent))
        assertTrue(leftC.isEmpty())
        assertTrue(mergedC.any { it.id == "s2" && it.own })

        // 服务端还没返回：草稿保留在顶部
        val (mergedP, leftP) = CommentsClient.CommentDrafts.merge(server, listOf(
            Comment(id = CommentsClient.CommentDrafts.id("s3"), userName = "我", content = "延迟", userId = "42", own = true)
        ))
        assertEquals(1, leftP.size)
        assertEquals(3, mergedP.size)
        assertTrue(CommentsClient.CommentDrafts.isDraft(mergedP.first()))
        // 占位 id 不能用于删除请求
        assertEquals("", CommentsClient.CommentDrafts.strip(CommentsClient.CommentDrafts.id("")))
        assertEquals("s3", CommentsClient.CommentDrafts.strip(CommentsClient.CommentDrafts.id("s3")))
    }

    @Test
    fun draftStorePersistsRecordsRepliesAndDeletedIds() {
        val store = CommentsClient.CommentDraftStore
        val now = 1_800_000_000_000L
        var state = store.putRecord(CommentsClient.CommentDraftStore.State(), Comment(
            id = CommentsClient.CommentDrafts.id("c1"), userName = "我", content = "置顶评论",
            timeText = "刚刚", timestamp = now, userId = "42", own = true,
        ), now)
        state = store.putReply(state, "c1", Comment(
            id = CommentsClient.CommentDrafts.id("r1"), userName = "我", content = "我的回复",
            timeText = "刚刚", timestamp = now, userId = "42", own = true,
        ))
        val decoded = store.decode(store.encode(state), now + 1000L)
        assertEquals(1, decoded.records.size)
        assertEquals("置顶评论", decoded.records.single().content)
        assertTrue(CommentsClient.CommentDrafts.isDraft(decoded.records.single()))
        assertEquals(1, decoded.replies["c1"]?.size)
        assertEquals("我的回复", decoded.replies["c1"]?.single()?.content)

        // 删除后记录移除，并把平台 id 记入已删除集合，屏蔽延迟返回的旧行
        val afterDelete = store.markDeleted(store.remove(state, CommentsClient.CommentDrafts.id("c1"), ""), listOf("c1"), now)
        val decodedAfter = store.decode(store.encode(afterDelete), now + 1000L)
        assertTrue(decodedAfter.records.isEmpty())
        assertTrue("c1" in decodedAfter.deleted)

        // 超过 7 天的记录不再恢复
        val expired = CommentsClient.CommentDraftStore.State(records = listOf(Comment(id = CommentsClient.CommentDrafts.id("old"), userName = "我", content = "旧", timestamp = now - 8L * 24 * 3600 * 1000)))
        assertTrue(store.decode(store.encode(expired), now).records.isEmpty())
    }

    @Test
    fun draftReplyRemovesOnlyTargetReply() {
        val store = CommentsClient.CommentDraftStore
        val now = 1_800_000_000_000L
        var state = CommentsClient.CommentDraftStore.State()
        state = store.putReply(state, "root1", Comment(id = CommentsClient.CommentDrafts.id("r1"), userName = "我", content = "a", timestamp = now, own = true))
        state = store.putReply(state, "root1", Comment(id = CommentsClient.CommentDrafts.id("r2"), userName = "我", content = "b", timestamp = now, own = true))
        val left = store.remove(state, "root1", CommentsClient.CommentDrafts.id("r2"))
        assertEquals(listOf("r1"), left.replies["root1"]?.map { CommentsClient.CommentDrafts.strip(it.id) })
        // 按真实 id 删除同样能匹配草稿（平台删除回包后清理）
        val left2 = store.remove(state, "root1", "r1")
        assertEquals(listOf("r2"), left2.replies["root1"]?.map { CommentsClient.CommentDrafts.strip(it.id) })
    }

    @Test
    fun draftRepliesMergeAndKeepOrder() {
        val server = listOf(Comment(id = "r1", userName = "他", content = "原回复", userId = "8"))
        val mine = Comment(id = CommentsClient.CommentDrafts.id("r2"), userName = "我", content = "我的回复", userId = "42", own = true)
        val (rows, left) = CommentsClient.CommentDrafts.mergeReplies(
            server + Comment(id = "r2", userName = "我", content = "我的回复", userId = "42"),
            listOf(mine),
        )
        assertTrue(left.isEmpty())
        assertEquals(listOf("r1", "r2"), rows.map { it.id })
        assertTrue(rows[1].own)
    }

    @Test
    fun neteaseFloorRepliesParseWithTimeCursor() {
        val root = JSONObject(
            """{"code":200,"data":{"total":45,"hasMore":true,"time":"1413530599000",
               "comments":[
                 {"commentId":11,"content":"回复一","likedCount":3,"time":1413530574000,
                  "user":{"userId":7,"nickname":"甲","avatarUrl":"http://p1.music.126.net/a.jpg"}},
                 {"commentId":12,"content":"回复二","likedCount":0,"time":1413530599000,
                  "user":{"userId":8,"nickname":"乙"}}]}}"""
        )
        val page = CommentsClient.parseNeteaseFloor(root)
        assertEquals(2, page.items.size)
        assertEquals(45L, page.total)
        assertTrue(page.hasMore)
        assertEquals("11", page.items[0].id)
        assertEquals("甲", page.items[0].userName)
        assertEquals("回复二", page.items[1].content)
        assertEquals("1413530599000", page.cursor)
        // hasMore 缺省 / 空列表时不继续翻页
        val empty = JSONObject("""{"code":200,"data":{"comments":[]}}""")
        assertFalse(CommentsClient.parseNeteaseFloor(empty).hasMore)
        // 非 200 视为平台错误
        try {
            CommentsClient.parseNeteaseFloor(JSONObject("""{"code":-460,"message":"cheating"}"""))
            throw AssertionError("expected CommentException")
        } catch (e: CommentException) {
            assertEquals("NETEASE_-460", e.message)
        }
    }

    @Test
    fun kugouFloorRepliesParseListAndPaging() {
        val root = JSONObject(
            """{"status":1,"error_code":0,"comments_num":25,"replys":[
                 {"id":"c1","user_name":"甲","user_pic":"http://a/b.jpg","content":"楼中楼一",
                  "addtime":"2026-12-17 10:00:00","like":{"likenum":2},"comment_id":"c1","special_child_id":"sp-1"},
                 {"cid":"c2","user_name":"乙","content":"楼中楼二","addtime":"2026-12-17 10:01:00",
                  "reply_num":0}]}"""
        )
        val first = CommentsClient.parseKugouFloor(root, page = 0, specialId = "sp-1")
        assertEquals(2, first.items.size)
        assertEquals(25L, first.total)
        // 桥 /comment/floor 是热门回复预览，未返回 hasmore 时不能按总数臆断还有下一页
        assertFalse(first.hasMore)
        assertEquals("c1", first.items[0].id)
        assertEquals("甲", first.items[0].userName)
        assertEquals("c2", first.items[1].id)
        assertEquals("sp-1", first.items[0].specialId)
        assertEquals("sp-1", first.childrenId)
        // 明确 hasmore=true 时仍尊重上游翻页标志
        val more = JSONObject(root.toString()).put("hasmore", true)
        assertTrue(CommentsClient.parseKugouFloor(more, page = 0, specialId = "sp-1").hasMore)
        // replys 形状同样可解析；显式 hasmore=false 尊重上游
        val replys = JSONObject("""{"status":1,"error_code":0,"hasmore":false,"replys":[{"id":"r1","content":"x"}]}""")
        val page = CommentsClient.parseKugouFloor(replys)
        assertEquals(1, page.items.size)
        assertFalse(page.hasMore)
        // 无回复错误码 60102 视为空页而非异常
        val none = CommentsClient.parseKugouFloor(JSONObject("""{"err_code":60102,"status":1,"replys":[]}"""))
        assertTrue(none.items.isEmpty())
        assertFalse(none.hasMore)
    }

    @Test
    fun neteaseModernCommentsParseReplyCountAndShowFloor() {
        val data = JSONObject(
            """{"totalCount":500,"cursor":"1582241447990","comments":[
                 {"commentId":5283361886,"content":"晴天","likedCount":11939,"time":1618057027143,
                  "replyCount":0,"user":{"userId":1,"nickname":"甲"},
                  "showFloorComment":{"replyCount":0,"comments":null,"showReplyCount":false}},
                 {"commentId":5257496022,"content":"晴天吗","likedCount":43789,"time":1615032299746,
                  "replyCount":2,"user":{"userId":2,"nickname":"乙"},
                  "showFloorComment":{"replyCount":2,"showReplyCount":true,"comments":[
                    {"commentId":9001,"content":"回复一","time":1615032399000,"user":{"userId":3,"nickname":"丙"}},
                    {"commentId":9002,"content":"回复二","time":1615032499000,"user":{"userId":4,"nickname":"丁"}}
                  ]}}]}"""
        )
        val page = CommentsClient.parseNeteaseModern(data, page = 0, limit = 20)
        assertEquals(500L, page.total)
        assertEquals(2, page.items.size)
        assertTrue(page.hasMore)
        assertEquals("1582241447990", page.cursor)
        assertEquals(2, page.items[1].replyCount)
        assertEquals(2, page.items[1].replies.size)
        assertEquals("回复二", page.items[1].replies[1].content)
        // 最后一页不再有更多
        assertFalse(CommentsClient.parseNeteaseModern(data, page = 24, limit = 20).hasMore)
    }

    @Test
    fun neteaseFloorReadsTotalCountAndRootHasMore() {
        val root = JSONObject(
            """{"code":200,"data":{"totalCount":14,"hasMore":true,"time":"1560355051380",
               "comments":[{"commentId":11,"content":"回复一","likedCount":3,"time":1413530574000,
                  "user":{"userId":7,"nickname":"甲"}}]}}"""
        )
        val page = CommentsClient.parseNeteaseFloor(root)
        assertEquals(14L, page.total)
        assertTrue(page.hasMore)
        assertEquals("1560355051380", page.cursor)
        // 首页之后 totalCount 为 0 时保持已有总数由页面层合并，不覆盖为 0
        val later = CommentsClient.parseNeteaseFloor(JSONObject("""{"code":200,"data":{"totalCount":0,"hasMore":true,"comments":[{"commentId":12,"content":"x"}]}}"""))
        assertTrue(later.hasMore)
    }

    @Test
    fun replyPagingNeedsLoginOnlyForQishui() {
        val base = Song(id = 1, title = "t", artist = "a", album = "", uri = "aura://netease/1", cloud = true)
        assertFalse(CommentsClient.replyPagingNeedsLogin(base))
        assertTrue(CommentsClient.replyPagingNeedsLogin(base.copy(provider = QS, uri = "aura://catalog/qishui/7000000000000000001")))
        assertFalse(CommentsClient.replyPagingNeedsLogin(base.copy(provider = KG, uri = "aura://catalog/kugou/1/" + "a".repeat(32))))
    }

    @Test
    fun replyPagingSupportedOnlyForNeteaseKugouQishui() {
        val base = Song(id = 1, title = "t", artist = "a", album = "", uri = "aura://netease/1", cloud = true)
        assertTrue(CommentsClient.supportsReplyPaging(base))
        assertFalse(CommentsClient.supportsReplyPaging(base.copy(provider = "qq", uri = "aura://qqmusic/abc")))
        assertTrue(CommentsClient.supportsReplyPaging(base.copy(provider = KG, uri = "aura://catalog/kugou/1/" + "a".repeat(32))))
        assertTrue(CommentsClient.supportsReplyPaging(base.copy(provider = QS, uri = "aura://catalog/qishui/7000000000000000001")))
        assertFalse(CommentsClient.supportsReplyPaging(base.copy(provider = KW, uri = "aura://catalog/kuwo/1")))
        assertFalse(CommentsClient.supportsReplyPaging(base.copy(provider = BD, uri = "aura://catalog/bodian/1")))
    }

    @Test
    fun supportsOnlyCloudProvidersWithComments() {
        val base = Song(id = 1, title = "t", artist = "a", album = "", uri = "aura://netease/1", cloud = true)
        assertTrue(CommentsClient.supports(base))
        assertTrue(CommentsClient.supports(base.copy(provider = "qq", uri = "aura://qqmusic/abc")))
        assertTrue(CommentsClient.supports(base.copy(provider = KG, uri = "aura://catalog/kugou/1/" + "a".repeat(32))))
        assertTrue(CommentsClient.supports(base.copy(provider = KW, uri = "aura://catalog/kuwo/1")))
        assertTrue(CommentsClient.supports(base.copy(provider = BD, uri = "aura://catalog/bodian/1")))
        assertTrue(CommentsClient.supports(base.copy(provider = QS, uri = "aura://catalog/qishui/7000000000000000001")))
        assertFalse(CommentsClient.supports(base.copy(cloud = false, provider = "", uri = "file:///a.mp3")))
    }

    @Test
    fun songKeyDistinguishesCatalogProviders() {
        val kuwo = Song(id = 3198640, title = "t", artist = "a", album = "", uri = "aura://catalog/kuwo/3198640", cloud = true, provider = KW)
        val bodian = kuwo.copy(provider = BD, uri = "aura://catalog/bodian/3198640")
        assertEquals("cloud:kuwo:3198640", kuwo.key)
        assertEquals("cloud:bodian:3198640", bodian.key)
    }
}
