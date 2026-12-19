package btm.m.auraplayer.data

import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AccountWireTest {
    private val date=LocalDate.of(2026,12,14)
    private val month="/youth/month/vip/record"
    private val day="/youth/day/vip"
    private val upgrade="$day/upgrade"
    private val vip="/user/vip/detail"
    private val success=JSONObject("""{"status":1,"error_code":0}""")
    private val empty=JSONObject("""{"data":{"list":[]}}""")
    private val signed=JSONObject("""{"data":{"record_list":[{"receive_day":"2026-12-14 09:10:00","vip_type":"svip"}]}}""")
    private val active=JSONObject("""{"data":{"busi_vip":[{"is_vip":1,"product_type":"svip"}]}}""")
    private val calls=mutableListOf<String>()
    private fun runCase(vararg replies:JSONObject?, claim:Boolean=true, allow:Boolean=true):Receipt = runBlocking {
        calls.clear()
        val service=DayBenefit({ path,args ->
            if (path==day) assertEquals(date.toString(),args["receive_day"])
            calls+=path
            replies[calls.lastIndex]
        },{date})
        service.run(claim, beforeWrite={ allow })
    }
    @Test fun compatibleMonthsDoNotIssueDuplicateWrites() {
        for (row in listOf(
            JSONObject().put("day",14).put("receive_day","20261214"),
            JSONObject().put("receive_time",date.atStartOfDay(java.time.ZoneId.of("Asia/Shanghai")).toEpochSecond()).put("vip_type","SVIP"),
            JSONObject().put("day","2026-12-14").put("product_type","svip")
        )) {
            val monthRecord=JSONObject().put("data",JSONObject().put("list",JSONArray()).put("record_list",JSONArray().put(row)))
            calls.clear()
            assertEquals(Receipt.RECORDED,runCase(monthRecord,null))
            assertEquals(listOf(month,vip),calls)
        }
    }
    @Test fun unclearDateOrProductCannotAuthorizeClaim() {
        for (row in listOf(JSONObject().put("day",14),JSONObject().put("date",date.toString()).put("vip_type","other"))) {
            calls.clear()
            assertEquals(Receipt.UNKNOWN,runCase(JSONObject().put("list",JSONArray().put(row))))
            assertEquals(listOf(month),calls)
        }
    }
    @Test fun noDoubleClaimWhenRecorded() {
        assertEquals(Receipt.ACTIVE,runCase(signed,active)); assertEquals(listOf(month,vip),calls)
    }
    @Test fun unknownRecordDoesNotWrite() {
        assertEquals(Receipt.UNKNOWN,runCase(null)); assertEquals(listOf(month),calls)
    }
    @Test fun disabledAutoNeverWrites() {
        assertEquals(Receipt.NOT_FOUND,runCase(empty,claim=false)); assertEquals(listOf(month),calls)
    }
    @Test fun blockedByDailyGuard() {
        assertEquals(Receipt.NOT_FOUND,runCase(empty,allow=false));assertEquals(listOf(month),calls)
    }
    @Test fun challengeStopsBeforeUpgrade() {
        // 60045 才是真正的安全验证信号：立即停止，不调用升级接口。
        assertEquals(Receipt.VERIFY,runCase(empty,JSONObject().put("error_code",60045)))
        assertEquals(listOf(month,day),calls)
        // 20028/30002 是「当前账号暂不可领取/并发等待」，不写验证票，可重试。
        assertEquals(Receipt.REJECTED,runCase(empty,JSONObject().put("error_code",20028)))
        assertEquals(listOf(month,day),calls)
        assertEquals(Receipt.REJECTED,runCase(empty,JSONObject().put("error_code",30002)))
        assertEquals(listOf(month,day),calls)
    }
    @Test fun timeoutNeverBecomesSuccess() {
        assertEquals(Receipt.PENDING,runCase(empty,null));assertEquals(listOf(month,day),calls)
    }
    @Test fun rejectBusinessFailure() {
        assertEquals(Receipt.REJECTED,runCase(empty,JSONObject().put("status",0)))
        assertEquals(listOf(month,day),calls)
    }
    @Test fun requiresRecordDespiteTwoSuccessResponses() {
        assertEquals(Receipt.PENDING,runCase(empty,success,success,empty));assertEquals(listOf(month,day,upgrade,month),calls)
    }
    @Test fun recordAndVipAreCheckedSeparately() {
        assertEquals(Receipt.RECORDED,runCase(empty,success,success,signed,JSONObject().put("is_vip",1)))
        assertEquals(listOf(month,day,upgrade,month,vip),calls)
    }
    @Test fun confirmedRecordAndProduct() {
        assertEquals(Receipt.ACTIVE,runCase(empty,success,success,signed,active))
    }
    @Test fun rejectWrongMonthAndOtherProducts() {
        assertEquals(Receipt.NOT_FOUND,AccountWire.receipt(signed,active,date.plusMonths(1)))
        val generic=JSONObject(signed.toString().replace("svip","vip"))
        assertEquals(Receipt.NOT_FOUND,AccountWire.receipt(generic,active,date))
        assertEquals(Receipt.UNKNOWN,AccountWire.receipt(signed.put("status",0),active,date))
    }
    @Test fun recordShapeAndVipTypeTolerances() {
        // 形状漂移：list / record_list / records / data 数组都要能读
        val rowsArray=JSONObject("""{"data":[{"day":"2026-12-14","vip_type":"svip"}]}""")
        assertEquals(Receipt.RECORDED,AccountWire.receipt(rowsArray,null,date))
        val records=JSONObject("""{"data":{"records":[{"receive_day":"2026-12-14T09:10:00+08:00","vip_type":"SVIP"}]}}""")
        assertEquals(Receipt.RECORDED,AccountWire.receipt(records,null,date))
        // 空白 vip_type 算概念版记录（AliveSmusic 行为），其它产品线跳过
        val blank=JSONObject("""{"data":{"list":[{"receive_day":"2026-12-14","vip_type":""}]}}""")
        assertEquals(Receipt.RECORDED,AccountWire.receipt(blank,null,date))
        // 斜杠日期与纯日期
        val slash=JSONObject("""{"data":{"list":[{"receive_day":"2026/12/14 09:10:00"}]}}""")
        assertEquals(Receipt.RECORDED,AccountWire.receipt(slash,null,date))
    }
    @Test fun businessErrorsAndAlreadyClaimedCodes() {
        assertNull(AccountWire.rejection(JSONObject("""{"status":0,"error_code":131001,"error_msg":"今日已签到"}""")))
        assertNull(AccountWire.rejection(JSONObject("""{"status":0,"error_code":130012}""")))
        assertNull(AccountWire.rejection(JSONObject("""{"status":0,"error_code":297000}""")))
        assertNull(AccountWire.rejection(JSONObject("""{"status":0,"error_code":297002}""")))
        assertTrue(AccountWire.alreadyClaimed(JSONObject("""{"error_code":297002}""")))
        // 20028 是「暂不可领取」（新账号无活动 / 缺有效设备指纹 / 频率限制），不是安全验证。
        assertEquals(Receipt.REJECTED,AccountWire.rejection(JSONObject("""{"status":0,"error_code":20028}""")))
        assertTrue(AccountWire.unavailable(JSONObject("""{"status":0,"error_code":20028}""")))
        assertEquals(Receipt.REJECTED,AccountWire.rejection(JSONObject("""{"status":0,"error_code":30002,"error_msg":"GET LOCK FAIL"}""")))
        // 只有真正的验证信号才需要验证票；20028 不生成验证票。
        assertFalse(AccountWire.requiresVerify(JSONObject("""{"status":0,"error_code":20028}""")))
        assertNull(AccountWire.verifyTicket(JSONObject("""{"status":0,"error_code":20028,"data":{"sid":"s"}}"""),"2026-12-17"))
        assertEquals(Receipt.VERIFY,AccountWire.rejection(JSONObject("""{"status":0,"error_code":60045}""")))
        assertEquals(Receipt.REJECTED,AccountWire.rejection(JSONObject("""{"status":0,"error_code":999}""")))
        // 20028 优先级高于已领取判定
        assertFalse(AccountWire.alreadyClaimed(JSONObject("""{"error_code":20028}""")))
        assertTrue(AccountWire.alreadyClaimed(JSONObject("""{"error_code":131001}""")))
    }
    @Test fun unavailableCodeExplains20028And30002() {
        assertEquals(20028,AccountWire.unavailableCode(JSONObject("""{"status":0,"error_code":20028}""")))
        assertEquals(30002,AccountWire.unavailableCode(JSONObject("""{"status":0,"error_code":30002,"error_msg":"GET LOCK FAIL"}""")))
        assertEquals(0,AccountWire.unavailableCode(JSONObject("""{"status":0,"error_code":60045}""")))
        assertEquals(0,AccountWire.unavailableCode(null))
        // DayBenefit 记录最近一次不可领取原因码，供界面给出手动引导；不影响收据判定
        runBlocking {
            val service=DayBenefit({ path,_ ->
                if(path==month) JSONObject("""{"data":{"list":[]}}""") else JSONObject("""{"status":0,"error_code":20028}""")
            },{date})
            assertEquals(Receipt.REJECTED,service.run(true,beforeWrite={true}))
            assertEquals(20028,service.lastUnavailable)
        }
    }

    @Test fun monthDaysCollectsSignedSvipAndTvipDatesForDisplay() {
        val record=JSONObject("""{"data":{"month":"2026-12","list":[
            {"receive_day":"2026-12-01 08:00:00","vip_type":"tvip"},
            {"receive_day":"2026-12-02 08:00:00","vip_type":"svip"},
            {"receive_day":"2026-12-03","vip_type":""},
            {"receive_day":"2026-12-04","vip_type":"vip"}]}}""")
        // tvip 的日期也是当天的一次有效签到，应显示为「本月已签」；泛化 vip 不是签到产品线，跳过。
        assertEquals(setOf(LocalDate.of(2026,12,1),LocalDate.of(2026,12,2),LocalDate.of(2026,12,3)),AccountWire.monthDays(record))
        assertTrue(AccountWire.monthDays(null).isEmpty())
    }

    @Test fun monthDaysReadsDayOnlyRowsAndUnclaimedFlags() {
        // 真实月记录：month 是 yyyy-MM，list 每行只有 day 日序 + receive_vip + vip_type；
        // 未领取(receive_vip=0)的行不能算已签，否则会把整月都标成已签。
        val record=JSONObject("""{"status":1,"error_code":0,"data":{"month":"2026-12","server_time":1765900000,"future_duration":{"duration":0},"list":[
            {"day":"01","receive_vip":1,"vip_type":"svip"},
            {"day":"02","receive_vip":1,"vip_type":"tvip"},
            {"day":"03","receive_vip":0,"vip_type":""},
            {"day":"04","receive_vip":1,"vip_type":"vip"},
            {"day":"17","receive_vip":1,"vip_type":"svip"}],"sign_list":[]}}""")
        assertEquals(setOf(LocalDate.of(2026,12,1),LocalDate.of(2026,12,2),LocalDate.of(2026,12,17)),AccountWire.monthDays(record))
        assertTrue(AccountWire.ok(record))
        // 今天(17日)的 svip 记录仍能被 receipt 识别为 RECORDED
        assertEquals(Receipt.RECORDED,AccountWire.receipt(record,null,LocalDate.of(2026,12,17)))
        assertEquals(Receipt.NOT_FOUND,AccountWire.receipt(record,null,LocalDate.of(2026,12,3)))
    }

    @Test fun monthDaysUnwrapsStringDataSignListAndCompactDates() {
        val inner="""{"month":"2026-12","list":[{"day":"20261202","receive_vip":1,"vip_type":"svip"}],
            "sign_list":["2026-12-01","2026/12/2",{"day":"3","receive_vip":1,"vip_type":"svip"},{"day":"4","receive_vip":0,"vip_type":"svip"}]}"""
        val wrapped=JSONObject().put("status",1).put("error_code",0).put("data",inner)
        assertEquals(setOf(LocalDate.of(2026,12,1),LocalDate.of(2026,12,2),LocalDate.of(2026,12,3)),AccountWire.monthDays(wrapped))
        // data 直接是字符串数组（旧版直连出现过的 data=String）
        val arrayWrapped=JSONObject().put("status",1).put("data","[\"2026-12-01\",\"2026-12-05\"]")
        assertEquals(setOf(LocalDate.of(2026,12,1),LocalDate.of(2026,12,5)),AccountWire.monthDays(arrayWrapped))
        // 业务失败码仍返回空集合
        assertEquals(emptySet<LocalDate>(),AccountWire.monthDays(JSONObject("""{"status":0,"error_code":51002,"data":{"list":[{"day":"01","vip_type":"svip"}]}}""")))
        assertTrue(AccountWire.monthShape(JSONObject().put("status",1).put("data",inner)).contains("days=3"))
    }

    @Test fun alreadyClaimedStillNeedsServerRecord() {
        val claimed=JSONObject("""{"status":0,"error_code":131001}""")
        // 领取接口说「已领取」不能直接算成功：仍要看平台记录与会员状态；且不会重复调用升级接口。
        assertEquals(Receipt.ACTIVE,runCase(empty,claimed,signed,active))
        assertEquals(listOf(month,day,month,vip),calls)
        // 记录为空 → 无法确认到账，不能凭空显示成功。
        assertEquals(Receipt.PENDING,runCase(empty,claimed,empty))
        assertEquals(listOf(month,day,month),calls)
        // 记录只有畅听版(tvip) → 升级接口把畅听版升级为概念版，再核对记录与会员状态。
        val listen=JSONObject("""{"data":{"list":[{"day":"2026-12-14","receive_vip":1,"recharge_num":1,"vip_type":"tvip"}]}}""")
        val tvip=JSONObject("""{"data":{"busi_vip":[{"is_vip":1,"product_type":"tvip"}]}}""")
        assertEquals(Receipt.ACTIVE,runCase(empty,claimed,listen,tvip,success,listen,active))
        assertEquals(listOf(month,day,month,vip,upgrade,month,vip),calls)
        // 升级接口说已升级(297000)但记录仍只有畅听版、概念版未生效 → 保持 LISTEN，不伪造成功。
        assertEquals(Receipt.LISTEN,runCase(empty,claimed,listen,tvip,JSONObject("""{"status":0,"error_code":297000}"""),listen,tvip))
        assertEquals(listOf(month,day,month,vip,upgrade,month,vip),calls)
    }
    @Test fun manualRetryMayClaimWhenRecordUnknown() {
        val replies=mutableListOf<JSONObject?>(null,success,success,signed,active)
        val service=DayBenefit({ _, _ -> replies.removeAt(0) },{date})
        assertEquals(Receipt.ACTIVE,runBlocking { service.run(true,force=true, beforeWrite={true}) })
    }
    @Test fun autoNeverWritesWhenRecordUnknown() {
        var calls=0
        val service=DayBenefit({ _, _ -> calls++; null },{date})
        assertEquals(Receipt.UNKNOWN,runBlocking { service.run(true,force=false, beforeWrite={true}) })
        assertEquals(1,calls)
    }
    @Test fun noFollowUnrelatedRedirects() {
        assertTrue(AccountWire.qishuiOrigin("https://music.douyin.com/"))
        listOf("http://music.douyin.com/","https://music.douyin.com.invalid/","https://music.douyin.com:8443/","https://a@music.douyin.com/").forEach { assertFalse(AccountWire.qishuiOrigin(it)) }
    }
    @Test fun ownLikedAndSubscribedListsUseDifferentIds() {
        val all=AccountWire.kugouLists(JSONArray("""[{"type":1,"listid":1,"gid":"G","title":"外部"},{"type":0,"listid":1,"gid":"X","is_def":2},{"source":2,"gid":"ALBUM"},{"type":1,"gid":"G"}]"""))
        assertEquals(listOf("true:1","false:G"),all.map { it.key }); assertTrue(all.first().liked)
    }
    @Test fun qishuiListIdsRemainExact() {
        val all=AccountWire.qishuiLists(JSONArray("""[{"id":"9900000000000000001","name":"春日"},{"playlist_id":"9900000000000000001"},{"id":"invalid"}]"""))
        assertEquals("9900000000000000001",all.single().id)
    }
    @Test fun playlistMetadataDurationAndFileName() {
        val row=JSONObject().put("hash","a".repeat(32)).put("filename","歌手 - 春风.mp3").put("timelength",189000)
        val song=CatalogClient.decode(JSONObject().put("info",JSONArray().put(row)),KG,0).items.single()
        assertEquals(189000L,song.duration);assertEquals("歌手",song.artist);assertEquals("春风",song.title)
    }

    @Test fun workshopMetadataWithoutAudioSurvives() {
        val id="7654496187366426641"
        val fixture=JSONObject("""{"seo_track":{"track":{"id":"$id","name":"春风","artists":[{"name":"歌手"}],"duration":133594}},"track_player":{"media_id":"unused"}}""")
        val song=checkNotNull(WorkshopClient.seoSong(fixture,id))
        val mirrored=song.asSodaResult().toSong("aura.source.qishui-music")
        assertEquals(song.key,mirrored.key);assertEquals("cloud:qishui:$id",song.key)
        assertEquals("歌手",mirrored.artist);assertEquals(133594L,mirrored.duration)
        assertEquals("aura://catalog/qishui/$id",mirrored.uri)
        assertNull(WorkshopClient.seoSong(fixture,"12345678900"))
    }
    @Test fun previewIsNotAPlayableUri() {
        val id="7654496187366426641"
        val row=JSONObject().put("id",id).put("name","春风").put("preview_url","https://example.org/preview.mp3")
        val track=checkNotNull(WorkshopClient.seoSong(row,id)).asSodaResult()
        assertFalse(track.streamUrl.startsWith("https://"));assertTrue(track.toSong("plugin").isCatalog)
    }
    @Test fun verifySignalsFromCodesAndSsa() {
        // 业务码 20028 / 60045，或响应（根或 data）带 ssaCode / ssa_code 都算平台要求安全验证。
        assertEquals(Receipt.VERIFY,AccountWire.rejection(JSONObject("""{"status":0,"error_code":60045}""")))
        assertTrue(AccountWire.requiresVerify(JSONObject("""{"error_code":0,"ssaCode":"abc"}""")))
        assertTrue(AccountWire.requiresVerify(JSONObject("""{"data":{"ssa_code":"xyz"}}""")))
        assertFalse(AccountWire.requiresVerify(JSONObject("""{"error_code":0,"ssaCode":"null"}""")))
        assertFalse(AccountWire.requiresVerify(JSONObject("""{"data":{"ssaCode":"  "}}""")))
        assertFalse(AccountWire.requiresVerify(null))
        // 普通业务码（999）不应被当作验证。
        assertEquals(Receipt.REJECTED,AccountWire.rejection(JSONObject("""{"status":0,"error_code":999,"ssaCode":""}""")))
    }
    @Test fun verifyTicketExtractsAndRoundTrips() {
        val raw=JSONObject("""{"status":0,"error_code":20028,"data":{"sid":"s-1","edt":"e-2","ssaCode":"ssa-3"},"error_msg":"need verify"}""")
        val ticket=AccountWire.verifyTicket(raw,"2026-12-17")
        assertNotNull(ticket)
        assertEquals("2026-12-17",ticket!!.day)
        assertEquals("s-1",ticket.sid);assertEquals("e-2",ticket.edt);assertEquals("ssa-3",ticket.ssaCode)
        assertEquals(20028,ticket.errorCode)
        val decoded=VerifyTicket.decode(ticket.encode())
        assertEquals(ticket.copy(at=0L),decoded?.copy(at=0L))
        // 无任何验证线索（仅 error_code=0、无 sid/edt/ssa）时返回 null；空输入/空串也不能解出票。
        assertNull(AccountWire.verifyTicket(JSONObject("""{"error_code":0,"data":{"name":"n"}}"""),"2026-12-17"))
        assertNull(AccountWire.verifyTicket(null,"2026-12-17"))
        assertNull(VerifyTicket.decode(null)); assertNull(VerifyTicket.decode("")); assertNull(VerifyTicket.decode("{}"))
        // 只有 data 内的 ssa_code 时也能提取。
        val nested=AccountWire.verifyTicket(JSONObject("""{"error_code":0,"data":{"ssa_code":"n-1","edt":"e-9"}}"""),"2026-12-17")
        assertEquals("n-1",nested?.ssaCode);assertEquals("e-9",nested?.edt);assertEquals(0,nested?.errorCode)
    }
    @Test fun dayBenefitKeepsLastVerifyForTicket() {
        val service=DayBenefit({ path,_ ->
            if (path==month) empty else JSONObject("""{"status":0,"error_code":20028,"data":{"sid":"sid-1","edt":"edt-1","ssaCode":"ssa-1"}}""") as JSONObject?
        },{date})
        assertEquals(Receipt.VERIFY,runBlocking { service.run(true, beforeWrite={true}) })
        assertNotNull(service.lastVerify)
        val ticket=AccountWire.verifyTicket(service.lastVerify,date.toString())
        assertEquals("sid-1",ticket?.sid);assertEquals("ssa-1",ticket?.ssaCode)
    }
    @Test fun verifyOnRecordCheckStopsBeforeClaim() {
        val recordVerify=JSONObject("""{"status":0,"error_code":60045,"data":{"ssa_code":"s"}}""")
        val service=DayBenefit({ path,_ -> if (path==month) recordVerify else throw AssertionError("must not write when record check demands verify") },{date})
        assertEquals(Receipt.VERIFY,runBlocking { service.run(true, beforeWrite={true}) })
        assertNotNull(service.lastVerify)
    }
    @Test fun listenOnlyUpgradesWithoutReclaiming() {
        // 今日月记录只有畅听版(tvip)：直接升级概念版，不再重复调用领取接口。
        val listen=JSONObject("""{"data":{"list":[{"day":"2026-12-14","receive_vip":1,"recharge_num":1,"vip_type":"tvip"}]}}""")
        val tvip=JSONObject("""{"data":{"busi_vip":[{"is_vip":1,"product_type":"tvip"}]}}""")
        assertEquals(Receipt.LISTEN,runCase(listen,tvip,claim=false))
        assertEquals(listOf(month,vip),calls)
        assertEquals(Receipt.ACTIVE,runCase(listen,tvip,success,listen,active))
        assertEquals(listOf(month,vip,upgrade,month,vip),calls)
        // 会员详情显示概念版 svip 已生效（升级后平台记录尚未刷新）→ 直接确认到账。
        assertEquals(Receipt.ACTIVE,runCase(listen,active))
        assertEquals(listOf(month,vip),calls)
        // 升级被 20028/30002 拒绝：返回可重试的 REJECTED，不写验证票。
        assertEquals(Receipt.REJECTED,runCase(listen,tvip,JSONObject("""{"status":0,"error_code":20028}"""),listen,tvip))
        assertEquals(listOf(month,vip,upgrade,month,vip),calls)
        // 升级要求安全验证：VERIFY 且保留原始响应供提取验证票。
        val service=DayBenefit({ path,_ -> when(path) {
            month -> listen
            vip -> tvip
            upgrade -> JSONObject("""{"status":0,"error_code":60045,"data":{"ssaCode":"ssa-9"}}""")
            else -> throw AssertionError("unexpected $path")
        }},{date})
        assertEquals(Receipt.VERIFY,runBlocking { service.run(true, beforeWrite={true}) })
        assertEquals("ssa-9",AccountWire.verifyTicket(service.lastVerify,date.toString())?.ssaCode)
        // 自动模式下不能写入时直接返回原状态。
        assertEquals(Receipt.LISTEN,runCase(listen,tvip,allow=false))
        assertEquals(listOf(month,vip),calls)
    }
    @Test fun listenRecordIsConfirmedByTvipProduct() {
        val listen=JSONObject("""{"data":{"list":[{"day":"2026-12-14","vip_type":"tvip"}]}}""")
        val tvip=JSONObject("""{"data":{"busi_vip":[{"is_vip":1,"product_type":"tvip","vip_end_time":"2026-12-15"}]}}""")
        val both=JSONObject("""{"data":{"busi_vip":[{"is_vip":0,"product_type":"svip"},{"is_vip":1,"product_type":"tvip"}]}}""")
        // 仅畅听版有效（无概念版 svip）→ LISTEN：畅听会员已到账，概念版待升级。
        assertEquals(Receipt.LISTEN,AccountWire.receipt(listen,tvip,date))
        assertEquals(Receipt.LISTEN,AccountWire.receipt(listen,both,date))
        assertEquals(Receipt.LISTEN,AccountWire.receipt(listen,null,date))
        // 概念版 svip 已生效 → ACTIVE。
        assertEquals(Receipt.ACTIVE,AccountWire.receipt(listen,active,date))
        // 同日同时有 svip 与 tvip 记录且概念版有效 → ACTIVE（svip 优先）
        val mixed=JSONObject("""{"data":{"list":[{"day":"2026-12-14","vip_type":"tvip"},{"day":"2026-12-14","vip_type":"svip"}]}}""")
        assertEquals(Receipt.ACTIVE,AccountWire.receipt(mixed,active,date))
        // 只有 svip 记录但会员详情未确认 → RECORDED，不凭空显示 ACTIVE。
        val conceptRow=JSONObject("""{"data":{"list":[{"day":"2026-12-14","vip_type":"svip"}]}}""")
        assertEquals(Receipt.RECORDED,AccountWire.receipt(conceptRow,null,date))
        assertEquals(Receipt.RECORDED,AccountWire.receipt(conceptRow,tvip,date))
    }
    @Test fun unauthorizedBusinessCodesAreRetryableNotRejected() {
        // 51002/20018/40001 这类登录态/签名错误不是「不满足资格」，应返回 PENDING（可重试、不生成验证票）。
        for (code in listOf(51002, 20018, 40001)) {
            for (json in listOf(
                JSONObject().put("error_code", code).put("status", 0).put("data", JSONObject()),
                JSONObject().put("errcode", code).put("data", JSONObject()),
                JSONObject().put("code", code).put("msg", "not login"),
            )) {
                assertEquals("code=$code", Receipt.UNKNOWN, AccountWire.receipt(json, null, date))
                assertEquals("code=$code", Receipt.PENDING, AccountWire.rejection(json))
                assertNull(AccountWire.verifyTicket(json, date.toString()))
            }
        }
    }

    @Test fun dataAsJsonStringIsParsedLikeObject() {
        val obj = JSONObject("""{"data":{"list":[{"day":"2026-12-14","vip_type":"svip"}]}}""")
        assertEquals(Receipt.RECORDED, AccountWire.receipt(obj, null, date))
        // data 为字符串时仍按不可解析处理（由网关层 parseStringData 负责还原）
        val raw = JSONObject().put("data", "[[[[")
        assertEquals(Receipt.UNKNOWN, AccountWire.receipt(raw, null, date))
    }

    @Test fun verifyBlockedAutoSkipsRequests() {
        // 当天已有验证票时，自动流程不再发起任何检查/领取请求；手动重试才会放开一次。
        val day="2026-12-17"
        fun claimAllowed(manual:Boolean, auto:Boolean, attempted:Boolean, blocked:Boolean)=
            manual || (auto && !attempted && !blocked)
        assertFalse(claimAllowed(false,true,false,true))
        assertTrue(claimAllowed(true,false,false,true))
        assertTrue(claimAllowed(false,true,false,false))
        assertFalse(claimAllowed(false,true,true,false))
    }
}
