// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

internal data class AccountList(val id:String, val name:String, val own:Boolean, val count:Int?, val liked:Boolean=false, val cover:String="", val douyinFavorites:Boolean=false) {
    val key get() = "$own:$id"
}
internal data class MemberProfile(val id:String, val name:String, val lists:List<AccountList>?, val more:Boolean=false, val member:Boolean?=null, val avatar:String="", val expires:String="")
internal fun canRestoreSoda(old:WorkshopSourceCredentials,profile:MemberProfile):Boolean =
    old.baseUrl.isBlank() && old.cookie.isNotBlank() && old.accountId.isNotBlank() && old.accountId==profile.id
internal enum class Receipt(val text:String) {
    UNKNOWN("未读到有效签到记录，请刷新核实"), NOT_FOUND("今日暂无领取记录"), VERIFY("平台要求安全验证，已停止领取"),
    REJECTED("平台暂未接受本次领取，请稍后重试"), PENDING("尚未确认到账，请刷新核实"),
    RECORDED("平台已有今日记录，会员状态待核实"), LISTEN("今日畅听会员已到账，概念版会员待升级"), ACTIVE("今日已领取 · 概念版会员有效")
}
internal object AccountWire {
    fun today():LocalDate = LocalDate.now(ZoneId.of("Asia/Shanghai"))
    fun qishuiOrigin(raw:String) = raw.toHttpUrlOrNull()?.let {
        it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() &&
            it.host in setOf("music.douyin.com", "sso.douyin.com", "api.qishui.com")
    } == true
    fun ok(j:JSONObject):Boolean = listOf("error_code","errcode","err_code","errCode").all { !j.has(it) || j.optInt(it,-1)==0 } &&
        (!j.has("status") || j.optInt("status",-1)==1) && (!j.has("code") || j.optInt("code",-1) in setOf(0,200))
    private fun JSONObject.text(vararg names:String) = names.firstNotNullOfOrNull {
        optString(it).trim().takeIf { v -> v.isNotBlank() && v!="null" }
    }.orEmpty()
    fun rows(j:JSONObject,vararg names:String):JSONArray {
        require(ok(j))
        val data = j.optJSONObject("data") ?: j
        val nested = data.optJSONObject("data")
        return j.optJSONArray("data")
            ?: names.firstNotNullOfOrNull { data.optJSONArray(it) ?: j.optJSONArray(it) ?: nested?.optJSONArray(it) }
            ?: error("ACCOUNT_SCHEMA")
    }
    /** `receive_day` 可能是 `yyyy-MM-dd HH:mm:ss`、`yyyy-MM-dd`、带 T 的 ISO、斜杠日期或秒/毫秒时间戳。 */
    private fun dayOf(raw:String):LocalDate? {
        val v=raw.trim()
        if (v.isEmpty() || v=="null") return null
        val numeric=v.toLongOrNull()
        if (numeric!=null) {
            val ms=if (numeric>10_000_000_000L) numeric else numeric*1000L
            return runCatching { java.time.Instant.ofEpochMilli(ms).atZone(ZoneId.of("Asia/Shanghai")).toLocalDate() }.getOrNull()
        }
        val head=v.replace('T',' ').take(10).replace('/','-')
        return runCatching { LocalDate.parse(head) }.getOrNull()
    }
    fun membership(user:JSONObject?):Boolean? {
        val value=user?.optJSONObject("vip_info")?.opt("is_vip") ?: user?.opt("is_vip")
        return when (value?.toString()) { "true", "1" -> true; "false", "0" -> false; else -> null }
    }
    fun claimAllowed(manual:Boolean,auto:Boolean,attempted:Boolean,blocked:Boolean,checkOnly:Boolean=false) =
        !checkOnly && !blocked && (manual || (auto && !attempted))
    fun benefitOnly(detail:JSONObject?):Boolean {
        if (detail==null || !ok(detail) || requiresVerify(detail)) return false
        val data=detail.optJSONObject("data") ?: detail
        val products=data.optJSONArray("busi_vip") ?: return false
        val active=(0 until products.length()).mapNotNull { products.optJSONObject(it) }
            .filter { it.optString("is_vip") in setOf("1","true") }
        return active.isNotEmpty() && active.all { it.optString("is_paid_vip") in setOf("0","false") }
    }
    /** The provider's own membership answer: a total switch plus one entry per product line.
     *  Null means the answer could not be read, never "not a member". */
    fun kugouMembership(detail:JSONObject?):Pair<Boolean?,String> {
        if (detail==null || !ok(detail) || requiresVerify(detail)) return null to ""
        val data=detail.optJSONObject("data") ?: detail
        fun flag(item:JSONObject) = when (item.opt("is_vip")?.toString()?.lowercase()) {
            "1","true" -> true
            "0","false" -> false
            else -> null
        }
        val products=data.optJSONArray("busi_vip")
        val entries=buildList {
            add(data)
            if (products!=null) for (i in 0 until products.length()) products.optJSONObject(i)?.let { add(it) }
        }
        val active=entries.filter { flag(it)==true }
        if (active.isEmpty()) return (if(entries.any { flag(it)==false }) false else null) to ""
        val end=active.mapNotNull { entry ->
            listOf("vip_end_time","end_time","vip_end_time_str").firstNotNullOfOrNull { dayOf(entry.optString(it)) }
        }.maxOrNull()
        return true to end?.toString().orEmpty()
    }
    // An absent record is not proof that a required challenge has been completed.
    fun afterVerification(result:Receipt) = when(result) {
        Receipt.ACTIVE,Receipt.RECORDED -> result
        else -> Receipt.VERIFY
    }
    /** Structure only: which fields exist, never their values. */
    fun shape(json:JSONObject?):String {
        if (json==null) return "absent"
        fun keys(o:JSONObject)=o.keys().asSequence().take(120).sorted().joinToString(",")
        val data=json.opt("data")
        val kind=when (data) {
            is JSONObject -> "obj{"+keys(data)+"}"
            is JSONArray -> "arr["+data.length()+"]"
            null -> "absent"
            else -> data.javaClass.simpleName
        }
        return "root{"+keys(json)+"} data="+kind
    }
    fun qishuiLists(rows:JSONArray):List<AccountList> = (0 until rows.length()).mapNotNull { index ->
        val r = rows.optJSONObject(index) ?: return@mapNotNull null
        val id = r.text("playlist_id","playlistId","id").takeIf { it.matches(Regex("[0-9]{10,22}")) } ?: return@mapNotNull null
        val rawType = r.text("type")
        val liked = r.optBoolean("is_liked_playlist") || r.text("playlist_type","type")=="liked" || rawType=="1"
        // GetMyPlaylists: type=1 我喜欢 / type=2 自建 / type=4 抖音收藏的系统歌单（不可写入）；其余以 is_owner 为准。
        val own = when (rawType) {
            "1", "4" -> false
            "2" -> true
            else -> r.optBoolean("is_owner")
        }
        AccountList(id,r.text("name","title").ifBlank { "汽水歌单" },own,
            r.text("count","track_count","song_count","count_tracks").toIntOrNull()?.takeIf { it>=0 },
            liked && rawType!="4", with(CatalogClient){r.art()}, douyinFavorites=rawType=="4")
    }.distinctBy { it.key }
    fun kugouLists(rows:JSONArray):List<AccountList> = (0 until rows.length()).mapNotNull { index ->
        val r = rows.optJSONObject(index) ?: return@mapNotNull null
        if (r.optInt("source")==2) return@mapNotNull null // subscribed album, not a track list
        val local = r.text("listid","list_create_listid","specialid")
        val global = r.text("global_collection_id","gid","global_collection_id_str")
        val own = r.optInt("type")==0 && r.optInt("source")==0 && local.isNotBlank()
        val id = (if (own) local else global).takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val name = r.text("specialname","name","dissname","title").replace(Regex("<[^>]*>"),"").ifBlank { "歌单" }
        AccountList(id,name,own,r.text("songcount","song_count","count","total").toIntOrNull(),r.optInt("is_def")==2 || name=="我喜欢",with(CatalogClient){r.art()})
    }.distinctBy { it.key }.sortedByDescending { it.liked }
    // A month response may use China-local ISO dates, compact dates or Unix times.
    // A bare day of month cannot establish the month and must not authorize a write.
    private fun receiptDate(row:JSONObject):LocalDate? =
        listOf("receive_day","date","receive_time","day").firstNotNullOfOrNull { field ->
            val value=row.text(field)
            runCatching {
                when {
                    value.length==8 && value.all { it.isDigit() } ->
                        LocalDate.parse(value,java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
                    value.length in listOf(10,13) && value.all { it.isDigit() } ->
                        java.time.Instant.ofEpochMilli(value.toLong() * if(value.length==10) 1000L else 1L)
                            .atZone(ZoneId.of("Asia/Shanghai")).toLocalDate()
                    // 上游也可能直接给日序（1..31），需要结合同级的 month（yyyy-MM）或 today 才能还原。
                    value.length in 1..2 && value.all { it.isDigit() } -> null
                    else -> LocalDate.parse(value.take(10).replace('/','-').replace('.','-'))
                }
            }.getOrNull()
        }
    /** 解析 month 字段（yyyy-MM / yyyyMM / yyyy-MM-dd / 时间戳），用于还原只给「日序」的记录行。 */
    private fun monthOf(record:JSONObject, body:JSONObject):java.time.YearMonth? {
        val raw=listOf(body.text("month"),record.text("month")).firstOrNull { it.isNotBlank() } ?: return null
        val v=raw.trim()
        return runCatching {
            when {
                v.matches(Regex("\\d{4}-\\d{1,2}")) -> java.time.YearMonth.parse(v.split('-').let { "${it[0]}-${it[1].padStart(2,'0')}" })
                v.matches(Regex("\\d{4}\\d{2}")) -> java.time.YearMonth.of(v.take(4).toInt(), v.takeLast(2).toInt())
                v.length>=10 && v.take(4).all { it.isDigit() } -> java.time.YearMonth.from(LocalDate.parse(v.take(10).replace('/','-')))
                v.all { it.isDigit() } && v.length in listOf(10,13) ->
                    java.time.Instant.ofEpochMilli(v.toLong() * if(v.length==10) 1000L else 1L).atZone(ZoneId.of("Asia/Shanghai")).toLocalDate().let(java.time.YearMonth::from)
                else -> null
            }
        }.getOrNull()
    }
    /** 记录行的日期：优先完整日期字段，否则用「日序 + month / 当月」还原。 */
    private fun recordDay(row:JSONObject, month:java.time.YearMonth?, allowGuess:Boolean = true):LocalDate? {
        receiptDate(row)?.let { return it }
        val raw=listOf("receive_day","date","receive_time","day").firstNotNullOfOrNull { field ->
            row.text(field).takeIf { v -> v.length in 1..2 && v.all { it.isDigit() } }
        } ?: return null
        val day=raw.toIntOrNull()?.takeIf { it in 1..31 } ?: return null
        // 用于判定今日已签/授权写入时必须带上 month 或完整日期；展示统计时才允许按当月推算。
        if (month==null && !allowGuess) return null
        val target=month ?: java.time.YearMonth.from(today())
        val date=runCatching { target.atDay(day) }.getOrNull() ?: return null
        // 只给日序且没有 month 时，避免把「上月最后几天」误当成本月。
        return date.takeIf { month!=null || (allowGuess && !date.isAfter(today())) }
    }
    /** 上游 list/records 形状会漂移：list / record_list / lists / records / rows / sign_list 都出现过。 */
    private val rowKeys=arrayOf("list","record_list","lists","records","rows")
    /** 月记录里可能并存的「签到日期数组」键（list 只回最近/今日，历史日期落在 sign_list 的情况）。 */
    private val signKeys=arrayOf("sign_list","signList","signs","sign_days","signed_list","days")
    private fun dateAt(text:String, month:java.time.YearMonth?, allowGuess:Boolean = true):LocalDate? {
        val value=text.trim()
        if (value.isEmpty() || value=="null") return null
        if (value.length in 1..2 && value.all { it.isDigit() }) {
            val day=value.toIntOrNull()?.takeIf { it in 1..31 } ?: return null
            if (month==null && !allowGuess) return null
            val target=month ?: java.time.YearMonth.from(today())
            val date=runCatching { target.atDay(day) }.getOrNull() ?: return null
            return date.takeIf { month!=null || (allowGuess && !date.isAfter(today())) }
        }
        return runCatching {
            when {
                value.length==8 && value.all { it.isDigit() } ->
                    LocalDate.parse(value,java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
                value.length in listOf(10,13) && value.all { it.isDigit() } ->
                    java.time.Instant.ofEpochMilli(value.toLong() * if(value.length==10) 1000L else 1L)
                        .atZone(ZoneId.of("Asia/Shanghai")).toLocalDate()
                else -> LocalDate.parse(value.take(10).replace('/','-').replace('.','-'))
            }
        }.getOrNull()
    }

    /** 行是否标为「已领取」：部分版本会返回整月每一天并带 receive_vip=0/1，未领取的行不能计入。 */
    private fun claimedRow(row:JSONObject):Boolean {
        if (!row.has("receive_vip") && !row.has("receiveVip")) return true
        val v=row.opt("receive_vip") ?: row.opt("receiveVip")
        return v?.toString()?.lowercase() !in setOf("0","false","")
    }
    /** 月领取记录中已签到的日期集合（概念版 svip / 畅听版 tvip / 旧记录缺产品线）；只用于展示与本地已签日期取并集，不授权任何写入。 */
    fun monthDays(record:JSONObject?):Set<LocalDate> {
        // 本地桥可能把上游的 JSON 字符串原样包在 data 里；先展开再判定业务码。
        val root=record?.let(::unwrapStringData) ?: return emptySet()
        if (root.optBoolean("_wrapped") && !ok(root)) return emptySet()
        val unwrapped=root.optJSONObject("_inner")
        val json=unwrapped ?: root
        if (!ok(json)) return emptySet()
        val body=json.optJSONObject("data") ?: json
        val month=monthOf(json,body)
        val lists=(listOfNotNull(json.optJSONArray("data"),body.optJSONArray("list"),body.optJSONArray("record_list"),
            json.optJSONArray("list"),json.optJSONArray("record_list")) +
            rowKeys.mapNotNull { key -> body.optJSONArray(key) ?: json.optJSONArray(key) }).distinct()
        val out=LinkedHashSet<LocalDate>()
        for (list in lists) for (i in 0 until list.length()) {
            val item=list.opt(i)
            if (item is String) { dateAt(item,month)?.let { out.add(it) }; continue }
            val row=item as? JSONObject ?: continue
            val day=recordDay(row,month) ?: continue
            if (!claimedRow(row)) continue
            val product=row.text("vip_type","vipType","product_type","productType").lowercase()
            // 产品线口径：空/svip 是概念版；tvip 是畅听版（当天同样算已签）；泛化 vip 不是签到产品线，跳过。
            if (product.isEmpty() || product=="svip" || product=="tvip") out.add(day)
        }
        // 部分版本把历史已签日单独放在 sign_list（可能只含日期串或 {"day":...} 行）。
        for (key in signKeys) {
            val arr=body.optJSONArray(key) ?: json.optJSONArray(key) ?: continue
            for (i in 0 until arr.length()) {
                val item=arr.opt(i)
                when (item) {
                    is String -> dateAt(item,month)?.let { out.add(it) }
                    is Number -> dateAt(item.toString(),month)?.let { out.add(it) }
                    is JSONObject -> {
                        if (!claimedRow(item)) continue
                        val day=recordDay(item,month) ?: continue
                        val product=item.text("vip_type","vipType","product_type","productType").lowercase()
                        if (product.isEmpty() || product=="svip" || product=="tvip") out.add(day)
                    }
                    else -> Unit
                }
            }
        }
        return out
    }
    /** 诊断用：月记录里的行数与解析出的日期数（只输出计数，不输出任何内容/凭据）。 */
    fun monthShape(record:JSONObject?):String {
        val root=record?.let(::unwrapStringData) ?: return "absent"
        val json=root.optJSONObject("_inner") ?: root
        val body=json.optJSONObject("data") ?: json
        val counts=rowKeys.mapNotNull { key -> (body.optJSONArray(key) ?: json.optJSONArray(key))?.let { "$key=${it.length()}" } } +
            signKeys.mapNotNull { key -> (body.optJSONArray(key) ?: json.optJSONArray(key))?.let { "$key=${it.length()}" } }
        return "ok="+ok(json)+" month="+monthOf(json,body)+" rows["+counts.joinToString(",")+"] days="+monthDays(record).size
    }
    /** 本地桥/直连偶尔把 data 序列化成 JSON 字符串（`data":"{...}"` 或 `data":"[...]"`）。
     *  返回：外层若因展开而成为合法业务包则直接可用，否则把展开后的内层挂在 `_inner` 供 monthDays 兜底。 */
    private fun unwrapStringData(record:JSONObject):JSONObject {
        val raw=record.opt("data") as? String ?: return record
        val trimmed=raw.trim()
        if (trimmed.length<2 || trimmed.length>512*1024) return record
        val nested=runCatching {
            when (trimmed.first()) {
                '{' -> JSONObject(trimmed)
                '[' -> JSONObject().put("list",JSONArray(trimmed))
                else -> null
            }
        }.getOrNull() ?: return record
        val copy=JSONObject(record.toString()).put("data",nested)
        return if (ok(copy)) {
            // 业务码在外层（error_code/status 都在外层，ok(copy) 只检查外层，天然成立）
            copy
        } else {
            JSONObject().put("_wrapped",true).put("_inner",copy)
        }
    }

    fun receipt(record:JSONObject?, detail:JSONObject?, date:LocalDate):Receipt {
        if (record==null) return Receipt.UNKNOWN
        // data 为 JSON 字符串时先展开；无法展开的字符串数据仍按不可解析处理。
        val root=unwrapStringData(record)
        if (root.optBoolean("_wrapped") || !ok(root)) return Receipt.UNKNOWN
        val body=root.optJSONObject("data") ?: root
        val month=monthOf(root,body)
        val lists=(listOfNotNull(root.optJSONArray("data"),body.optJSONArray("list"),body.optJSONArray("record_list"),
            root.optJSONArray("list"),root.optJSONArray("record_list")) +
            rowKeys.mapNotNull { key -> body.optJSONArray(key) ?: root.optJSONArray(key) }).distinct()
        if (lists.isEmpty()) return Receipt.UNKNOWN

        var unclear=false
        var concept=false
        var listen=false
        var recorded=false
        for (list in lists) for (i in 0 until list.length()) {
            val item=list.opt(i)
            if (item is String) {
                // data 直接为日期字符串数组：只认明确日期的当天记录（缺少 month 的日序不能授权写入）。
                val day=dateAt(item,month,allowGuess=false)
                if (day==null) { unclear=true; continue }
                if (day==date) { concept=true; recorded=true }
                continue
            }
            val row=item as? JSONObject
            if (row==null) { unclear=true; continue }
            // 整月列表里未领取(receive_vip=0)的行不是今日有效记录，跳过且不视为无法判读。
            if (!claimedRow(row)) continue
            val day=recordDay(row,month,allowGuess=false)
            if (day==null) { unclear=true; continue }
            if (day!=date) continue
            val product=row.text("vip_type","vipType","product_type","productType").lowercase()
            // 平台同时有概念版(svip)与畅听版(tvip)两条产品线；无法识别的产品线不能算今日有效记录。
            when (product) {
                "svip","" -> { concept=true; recorded=true } // 旧记录缺产品字段时沿用「空 = 概念版」的兼容口径
                "tvip" -> { listen=true; recorded=true }
                "vip" -> Unit // 泛化「vip」不是概念版产品线，不算今日有效记录，也不是无法判读
                else -> unclear=true
            }
        }

        if (!recorded && !concept && !listen) return if (unclear) Receipt.UNKNOWN else Receipt.NOT_FOUND
        val products = detail?.takeIf(::ok)?.let { (it.optJSONObject("data") ?: it).optJSONArray("busi_vip") }
        var svipActive=false
        if (products!=null) for (i in 0 until products.length()) {
            val p=products.optJSONObject(i) ?: continue
            if (p.opt("is_vip")?.toString() !in setOf("1","true")) continue
            if (p.text("product_type","productType").equals("svip",true)) svipActive=true
        }
        // 只有畅听版(tvip)记录：概念版尚未生效，需要升级；svip 有效才算 ACTIVE。
        // 概念版(svip)记录但会员详情尚未确认：RECORDED，不能凭空显示成功。
        return when {
            (concept || listen) && svipActive -> Receipt.ACTIVE
            concept -> Receipt.RECORDED
            listen -> Receipt.LISTEN
            else -> Receipt.NOT_FOUND
        }
    }
    /** 领取/升级接口返回「今日已领取/已升级」类业务码：不算失败，交给后续记录核对确认。 */
    fun alreadyClaimed(j:JSONObject?):Boolean {
        if (j==null) return false
        val codes=listOf("error_code","errcode","err_code","errCode").filter { j.has(it) }.map { j.optInt(it,0) }
        return codes.any { it in setOf(131001,130012,297000,297002) } && codes.none { it in RISK }
    }
    /** 真正的风控/安全验证业务码。20028 不在其中：开源实现中它表示账号当前无法领取
     * （新账号没有活动 / 缺少有效设备指纹 dfid / 频率限制），不是「必须去酷狗 App 滑动验证」，
     * 把它当验证会错误地阻断一整天。 */
    private val RISK=setOf(60045)
    /** 登录态失效类业务码。 */
    fun unauthorized(j:JSONObject?):Boolean {
        if (j==null) return false
        val codes=listOf("error_code","errcode","err_code","errCode","status","code").filter { j.has(it) }.map { j.optInt(it,0) }
        return codes.any { it in setOf(51002,20018,40001) }
    }
    /** 风控/安全验证：业务码 60045，或响应携带 ssaCode（易盾验证会话标识）。 */
    fun requiresVerify(j:JSONObject?):Boolean {
        if (j==null) return false
        val codes=listOf("error_code","errcode","err_code","errCode").filter { j.has(it) }.map { j.optInt(it,0) }
        if (codes.any { it in RISK }) return true
        fun hasSsa(o:JSONObject?):Boolean {
            if (o==null) return false
            val v=o.optString("ssaCode").trim().ifBlank { o.optString("ssa_code").trim() }
            return v.isNotEmpty() && v!="null"
        }
        return hasSsa(j) || hasSsa(j.optJSONObject("data"))
    }
    /** 账号当前无法领取/需要设备指纹或并发等待：可稍后重试，不应持久化为「安全验证」阻断。 */
    fun unavailable(j:JSONObject?):Boolean = unavailableCode(j)!=0
    /** 20028 = 账号当前无法领取（新账号无活动 / 缺有效设备指纹 dfid / 频控），30002 = 并发抢占；其余返回 0。 */
    fun unavailableCode(j:JSONObject?):Int {
        if (j==null) return 0
        val codes=listOf("error_code","errcode","err_code","errCode").filter { j.has(it) }.map { j.optInt(it,0) }
        val hit=codes.firstOrNull { it in setOf(20028,30002) } ?: return 0
        return if (requiresVerify(j)) 0 else hit
    }
    fun rejection(j:JSONObject?):Receipt? = when {
        j==null -> Receipt.PENDING
        requiresVerify(j) -> Receipt.VERIFY
        alreadyClaimed(j) -> null
        // 登录态/签名类业务码（51002/20018/40001）不是「不满足领取资格」，而是本次请求未被平台接受：
        // 返回可重试的 PENDING，且不生成验证票、不记为 REJECTED 阻止后续自动核对。
        unauthorized(j) -> Receipt.PENDING
        !ok(j) -> Receipt.REJECTED
        j.optInt("status")==1 || j.optInt("error_code",-1)==0 || j.optInt("errcode",-1)==0 || j.optInt("err_code",-1)==0 -> null
        else -> Receipt.PENDING
    }
    /** 提取平台返回的验证票信息（sid/edt/ssaCode）用于本地持久化与提示，不写入日志。
     *  只有平台确实要求安全验证时才生成票；普通业务失败（如 20028）不能伪造验证票。 */
    fun verifyTicket(j:JSONObject?, day:String):VerifyTicket? {
        if (j==null || !requiresVerify(j)) return null
        val d=j.optJSONObject("data")
        fun text(vararg keys:String):String {
            for (scope in listOf(j,d)) {
                if (scope==null) continue
                for (k in keys) {
                    val v=scope.optString(k).trim()
                    if (v.isNotEmpty() && v!="null") return v
                }
            }
            return ""
        }
        val code=listOf("error_code","errcode","err_code","errCode").filter { j.has(it) }.map { j.optInt(it,0) }.firstOrNull { it!=0 } ?: 0
        return VerifyTicket(day=day, at=System.currentTimeMillis(), sid=text("sid"), edt=text("edt"),
            ssaCode=text("ssaCode","ssa_code"), errorCode=code)
    }
}

/** 酷狗安全验证的本地票状态：按账号+自然日持久化，当天阻断自动重试以避免反复触发风控。 */
internal data class VerifyTicket(val day:String, val at:Long, val sid:String="", val edt:String="", val ssaCode:String="", val errorCode:Int=0) {
    fun encode():String = JSONObject().put("day",day).put("at",at).apply {
        if (sid.isNotBlank()) put("sid",sid)
        if (edt.isNotBlank()) put("edt",edt)
        if (ssaCode.isNotBlank()) put("ssaCode",ssaCode)
        if (errorCode!=0) put("errorCode",errorCode)
    }.toString()
    companion object {
        fun decode(raw:String?):VerifyTicket? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val j=JSONObject(raw)
                val day=j.optString("day")
                if (day.isBlank()) return null
                VerifyTicket(day,j.optLong("at"),j.optString("sid"),j.optString("edt"),j.optString("ssaCode"),j.optInt("errorCode"))
            }.getOrNull()
        }
    }
}

/** Only a server-side record counts. Never replay a write after an ambiguous transport failure. */
internal class DayBenefit(private val request:suspend (String,Map<String,String>)->JSONObject?, private val today:()->LocalDate=AccountWire::today) {
    /** 最近一次触发安全验证的原始响应，仅用于提取验证票，不作为日志输出。 */
    var lastVerify:JSONObject?=null; private set
    /** 最近一次「账号当前无法领取」（20028/30002）的业务码，用于给出手动引导文案；0 表示没有。 */
    var lastUnavailable:Int=0; private set
    /** 最近一次读到的月领取记录，仅用于提取已签日期做本地持久化，不参与任何写入判断。 */
    var lastRecord:JSONObject?=null; private set
    private suspend fun check(day:LocalDate):Receipt {
        val record=request("/youth/month/vip/record", emptyMap()).also { lastRecord=it }
        if (AccountWire.requiresVerify(record)) { lastVerify=record; return Receipt.VERIFY }
        val first=AccountWire.receipt(record,null,day)
        // 平台记录只说明今天领取的产品线；会员实际是否生效（svip/tvip 双产品）仍需读取会员详情确认。
        if (first!=Receipt.RECORDED && first!=Receipt.LISTEN) return first
        return AccountWire.receipt(record,request("/user/vip/detail", emptyMap()),day)
    }
    /** [force] is an explicit manual tap: it may attempt the claim even when the monthly record could not
     *  be read (UNKNOWN), never when the platform asked for verification.
     *
     *  流程：先读月记录判断今天的产品线（svip 已是概念版 / tvip 仅有畅听版 / 无记录）；
     *  未领取时调用领取接口，然后升级；已只有畅听版时只尝试升级。所有写入前都先经过 [beforeWrite] 的当日防重与冷却检查。 */
    suspend fun run(claim:Boolean, force:Boolean=false, beforeWrite:()->Boolean):Receipt {
        val date=today()
        var prior=check(date)
        if (prior==Receipt.VERIFY) return prior
        val needClaim=prior==Receipt.NOT_FOUND || (force && prior==Receipt.UNKNOWN)
        val needUpgrade=prior==Receipt.LISTEN
        if (!claim || !(needClaim || needUpgrade) || date!=today() || !beforeWrite()) return prior
        var failure:Receipt?=null
        if (needClaim) {
            val result=request("/youth/day/vip",mapOf("receive_day" to date.toString()))
            if (AccountWire.requiresVerify(result)) { lastVerify=result; return Receipt.VERIFY }
            // 20028/30002 是「当前账号无法领取 / 并发等待」，不写验证票，返回可重试的 REJECTED。
            if (AccountWire.unavailable(result)) { lastUnavailable=AccountWire.unavailableCode(result); return Receipt.REJECTED }
            val claimed=AccountWire.alreadyClaimed(result)
            if (!claimed) AccountWire.rejection(result)?.let { return it }
            if (today()!=date) return Receipt.PENDING
            if (claimed) {
                // 平台说「今日已领取」：不再重复调用领取接口，必须先看平台记录；记录只有畅听版时再升级。
                val afterClaim=check(date)
                if (afterClaim!=Receipt.LISTEN) return when (afterClaim) {
                    Receipt.ACTIVE, Receipt.RECORDED, Receipt.VERIFY -> afterClaim
                    else -> afterClaim.takeIf { it==Receipt.UNKNOWN } ?: Receipt.PENDING
                }
            }
        }
        // 领取成功、领取接口声明已领取且记录仅有畅听版、或本来就只有畅听版时，都尝试升级概念版奖励。
        val upgraded=request("/youth/day/vip/upgrade",emptyMap())
        if (AccountWire.requiresVerify(upgraded)) { lastVerify=upgraded; return Receipt.VERIFY }
        if (AccountWire.unavailable(upgraded)) { lastUnavailable=AccountWire.unavailableCode(upgraded); failure=Receipt.REJECTED }
        else if (!AccountWire.alreadyClaimed(upgraded)) failure=AccountWire.rejection(upgraded)
        if (failure==Receipt.VERIFY) return failure
        // 即使领取接口说「今日已领取」，仍以平台记录与会员状态为准，不能凭空显示成功。
        val after=check(date)
        return when {
            after==Receipt.ACTIVE || after==Receipt.RECORDED -> after
            after==Receipt.LISTEN -> if (failure!=null) failure else after
            after==Receipt.VERIFY -> after
            else -> failure ?: after.takeIf { it==Receipt.UNKNOWN } ?: Receipt.PENDING
        }
    }
}
