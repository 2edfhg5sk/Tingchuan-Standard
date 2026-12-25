// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import androidx.compose.runtime.*
import btm.m.auraplayer.AuraApplication
import kotlinx.coroutines.*
import org.json.JSONObject

internal fun catalogVault(app:AuraApplication,id:String) = SecureSession(app,"aura.catalog.$id","aura.catalog.$id")
/** Only metadata goes to Compose. Session material stays out of saved state and custom sources. */
internal class LoginCode(val image:String,val url:String,val poll:suspend ()->KugouLoginResult)

/** Only metadata goes to Compose. Session material stays out of saved state and custom sources. */
internal class CatalogAccount(private val app:AuraApplication, val id:String, private val scope:CoroutineScope) {
    private val vault=catalogVault(app,id)
    private val prefs=CatalogClient.prefs(app)
    private val enabled get() = !app.settings.value.cloudDisabled && (id!=KG_APP || app.workshop.state.value.kugouPluginEnabled && KG_APP in app.settings.value.activePlatforms)
    private var task:Job?=null
    private var lastSync=0L
    private var page=0
    private var checkedDay=""
    // Refreshing a profile or the VIP receipt is not a new login. Keep radio queues alive.
    var loginEpoch by mutableIntStateOf(0); private set
    private var dayKey = ""
    private var daySongs = emptyList<Song>()
    private fun cachedProfile(): MemberProfile? {
        if (!prefs.getBoolean("$id.saved", false)) return null
        val uid = prefs.getString("$id.uid", "").orEmpty().trim().takeIf { it.isNotBlank() && it != "null" } ?: return null
        val name = prefs.getString("$id.name", "").orEmpty().trim().takeIf { it.isNotBlank() && it != "null" } ?: "用户"
        val avatar = prefs.getString("$id.avatar", "").orEmpty()
        val member = prefs.getString("$id.member", "").orEmpty().let {
            when (it) { "true" -> true; "false" -> false; else -> null }
        }
        val expires = prefs.getString("$id.expires", "").orEmpty()
        return MemberProfile(uid, name, null, member = member, avatar = avatar, expires = expires)
    }
    private fun persistProfile(next: MemberProfile?) {
        val edit = prefs.edit()
        if (next == null) {
            edit.remove("$id.uid").remove("$id.name").remove("$id.avatar").remove("$id.member").remove("$id.expires").apply()
        } else {
            edit.putString("$id.uid", next.id).putString("$id.name", next.name).putString("$id.avatar", next.avatar)
                .putString("$id.member", next.member?.toString().orEmpty()).putString("$id.expires", next.expires).apply()
        }
    }
    var saved by mutableStateOf(prefs.getBoolean("$id.saved",false)); private set
    var profile by mutableStateOf(cachedProfile()); private set
    var busy by mutableStateOf(false); private set
    var message by mutableStateOf(""); private set
    var receipt by mutableStateOf(Receipt.UNKNOWN); private set
    var benefitOnly by mutableStateOf(false); private set
    var automatic by mutableStateOf(false); private set
    var revision by mutableIntStateOf(0); private set
    /** 当天平台安全验证票（按账号+自然日持久化），用于弹窗与阻断自动重试。 */
    var verify by mutableStateOf<VerifyTicket?>(null); private set
    /** 最近一次 20028/30002「账号当前无法领取」的业务码；用于提示可先在酷狗 App 完成一次签到后再试。 */
    var unavailableCode by mutableIntStateOf(0); private set
    /** 本月已领取概念版会员的日期集合（远端月记录 ∪ 本机已签日期），仅用于展示。 */
    var signedDays by mutableStateOf<Set<String>>(emptySet()); private set
    /** 每次手动点击领取时递增，用于重新尝试一次（即使当天已有验证票）。 */
    private var verifyRetryDay = ""
    var verifySession by mutableStateOf(0); private set
    private companion object { const val AUTO_MAX_ATTEMPTS = 3 }
    private fun key(uid:String)=CloudMetadataCache.digest("$id:$uid")
    /** 当天已发起的领取尝试次数。兼容旧版仅存日期的格式（视为 1 次）。 */
    private fun attemptCount(uid:String):Int {
        val day=AccountWire.today().toString()
        val raw=prefs.getString("attempt.${key(uid)}","").orEmpty()
        return when {
            raw==day -> 1
            raw.startsWith("$day|") -> (raw.substringAfter('|').toIntOrNull() ?: 1).coerceAtLeast(1)
            else -> 0
        }
    }
    private fun attempted(uid:String)=attemptCount(uid)>0
    private fun recordAttempt(uid:String,count:Int) {
        prefs.edit().putString("attempt.${key(uid)}","${AccountWire.today()}|$count").commit()
    }
    /** 今日已确认到账/已有有效记录：自动流程当天不再请求。 */
    private fun markDone(uid:String)=recordAttempt(uid, AUTO_MAX_ATTEMPTS)
    private fun savedVerify(uid:String):VerifyTicket? = VerifyTicket.decode(prefs.getString("verify.${key(uid)}",""))
        ?.takeIf { it.day == AccountWire.today().toString() }
    private fun storeVerify(uid:String, ticket:VerifyTicket?) {
        if (ticket==null) prefs.edit().remove("verify.${key(uid)}").apply()
        else prefs.edit().putString("verify.${key(uid)}",ticket.encode()).apply()
        verify = ticket
    }
    /** 当天验证仍有效时，自动流程（自动领取/恢复/开启自动）不再写入，避免反复触发风控。 */
    private fun verifyBlocked(uid:String):Boolean = savedVerify(uid)!=null && verifyRetryDay!=AccountWire.today().toString()
    /** 本机已签日期（逗号分隔 yyyy-MM-dd），只保留当月且已过去的日期，跨月自动丢弃。 */
    private fun localSignedDays(uid:String):Set<String> {
        val monthStart=AccountWire.today().withDayOfMonth(1)
        return prefs.getString("signed.${key(uid)}","").orEmpty().split(',').map { it.trim() }
            .filter { it.length==10 }
            .filter { runCatching { val d=java.time.LocalDate.parse(it); !d.isBefore(monthStart) && !d.isAfter(AccountWire.today()) }.getOrDefault(false) }
            .toSet()
    }
    private fun rememberSignedDay(uid:String,day:String) {
        if (day.isBlank()) return
        val kept=(localSignedDays(uid) + day).sorted().joinToString(",")
        prefs.edit().putString("signed.${key(uid)}",kept).apply()
    }
    /** 用户手动点击：在应用内立即再核对/领取一次（不需要打开酷狗客户端，也不绕过平台验证）。 */
    fun retryAfterVerify() {
        val uid = profile?.id ?: return
        if (id!=KG) return
        verifyRetryDay = AccountWire.today().toString()
        refresh(manualClaim = true)
    }
    val modeHistory = SodaModeHistory()
    // In-memory artwork only. Previewing a scene must not advance the playback cursor.
    val modeCovers = mutableStateMapOf<String, String>()
    private var coverDay = ""
    fun prepareModeCovers() {
        val today = AccountWire.today().toString()
        if (coverDay != today) {
            modeCovers.clear()
            coverDay = today
        }
    }
    fun rememberModeCover(mode: String, songs: List<Song>) {
        prepareModeCovers()
        val choices = songs.take(6).map { it.artwork }.filter { it.startsWith("https://") }
        val cover = choices.firstOrNull { it !in modeCovers.values } ?: choices.firstOrNull() ?: return
        if (modeCovers.size < 96 || mode in modeCovers) modeCovers[mode] = cover
    }
    var refreshSodaModes by mutableStateOf(id == QS && prefs.getBoolean("qs.mode.refresh", true))
        private set
    fun changeSodaRefresh(value: Boolean) {
        if (id != QS) return
        prefs.edit().putBoolean("qs.mode.refresh", value).apply()
        refreshSodaModes = value
    }

    fun stop() {
        modeHistory.clear()
        modeCovers.clear()
        loginEpoch++; dayKey = ""; daySongs = emptyList(); directory = null
        task?.cancel();task=null;busy=false;profile=cachedProfile();lastSync=0L;page=0
        receipt=Receipt.UNKNOWN;benefitOnly=false;automatic=false;message="";verify=null;verifyRetryDay="";unavailableCode=0;signedDays=emptySet();revision++
    }
    fun logout() {
        AppJournal.activity("ACCOUNT_LOGOUT", id)
        stop(); vault.clear();saved=false;profile=null;persistProfile(null)
        prefs.edit().remove("$id.saved").remove("$id.auto").apply()
    }
    fun resume() {
        if (!saved || !enabled || busy || id !in app.settings.value.activePlatforms) return
        val due=id==KG && checkedDay!=AccountWire.today().toString()
        if (profile==null || due || System.currentTimeMillis()-lastSync !in 0..900000) {
            loginTrace(id, "restore_start", "profile=${profile != null} due=$due")
            refresh()
        }
    }
    fun changeAutomatic(value:Boolean) {
        val uid=profile?.id ?: return
        if (id!=KG || busy || !enabled) return
        automatic=value
        prefs.edit().putString("$id.auto",if (value) key(uid) else "").apply()
        // 当天已领取/已有记录后再次开启自动：重置自动尝试计数，让首次核对立即执行（已有记录不会重复写入）。
        if (value && attemptCount(uid)>=AUTO_MAX_ATTEMPTS) prefs.edit().remove("attempt.${key(uid)}").apply()
        if (value) refresh()
    }
    internal fun restorableSoda():Boolean {
        if(id!=QS || !enabled || saved) return false
        val old=app.workshop.getSourceCredentials(SODA_PLUGIN_ID)
        return old.baseUrl.isBlank() && old.cookie.isNotBlank() && old.accountId.isNotBlank()
    }
    suspend fun restoreSoda() {
        check(restorableSoda() && !busy)
        val before=revision
        val original=app.workshop.getSourceCredentials(SODA_PLUGIN_ID)
        val verified=catalogIdentity(app,QS,original.cookie)
        currentCoroutineContext().ensureActive()
        check(canRestoreSoda(original,verified) && enabled && !busy && !saved && revision==before &&
            original==app.workshop.getSourceCredentials(SODA_PLUGIN_ID))
        acceptVerifiedLogin(original.cookie,verified)
    }
    suspend fun kugouCode():LoginCode {
        check((id==KG || id==KG_APP) && enabled && !busy)
        val api=app.concept
        val qr=api.qrCreate() ?: throw LoginIssue("未获取到二维码，请稍后重试或改用官网")
        return LoginCode(qr.imageBase64,qr.url) { api.qrCheck(qr.key) }
    }
    suspend fun verifyConcept(result:KugouLoginResult,expectedRevision:Int, regular:Boolean=false) {
        require(id==(if(regular) KG_APP else KG) && enabled && !busy && result.ok && result.userId>0L && revision==expectedRevision)
        val grant=musicWebSession(KG,result.cookie) ?: throw LoginIssue("授权信息不完整")
        check(grant.accountId==result.userId.toString())
        loginTrace(KG, "verify_start", "uid=${result.userId}")
        AppLogManager.traceMusicStage("verifying")
        val profile=try {
            retryLoginRead { catalogIdentity(app,KG,grant.value,grant.accountId) }
        } catch(e:CancellationException){ throw e }
        catch(e:ProfileFailure){
            AppLogManager.traceMusicStage(e.stage); loginTrace(KG,"verify_failed","stage=${e.stage}")
            if(e.stage=="verify_required") throw LoginIssue("酷狗要求安全验证，请到扫码的酷狗客户端完成验证后重试")
            throw e
        }
        catch(e:java.io.IOException){ AppLogManager.traceMusicStage("network_error"); loginTrace(KG,"verify_failed","network ${e.javaClass.simpleName}"); throw e }
        catch(e:org.json.JSONException){ AppLogManager.traceMusicStage("invalid_response"); loginTrace(KG,"verify_failed","invalid_response"); throw e }
        catch(e:Exception){ AppLogManager.traceMusicStage("verification_error"); loginTrace(KG,"verify_failed",e.javaClass.simpleName); throw e }
        currentCoroutineContext().ensureActive()
        if(profile.id!=grant.accountId) { AppLogManager.traceMusicStage("account_mismatch"); loginTrace(KG,"verify_failed","account_mismatch"); throw LoginIssue("账号不一致，原账号未更改") }
        check(!busy && revision==expectedRevision)
        acceptVerifiedLogin(grant.value,profile,autoReceive = !regular)
        AppLogManager.traceMusicStage("saved")
    }
    suspend fun bodianCode():LoginCode {
        check(id==BD && enabled && !busy)
        val qr=withContext(Dispatchers.IO) { BodianClient.qrCode(app) }
        return LoginCode("",BodianClient.qrContent(qr)) { withContext(Dispatchers.IO) { BodianClient.qrCheck(app,qr) } }
    }
    private suspend fun bodianProfile(session:String):MemberProfile {
        val uid=session.substringBefore(':')
        if (uid.isBlank()) throw ProfileFailure("invalid_profile")
        val lists=withContext(Dispatchers.IO) { BodianClient.accountPlaylists(app,session) }
        val me=withContext(Dispatchers.IO) { BodianClient.profile(app,session) }
        val liked=AccountList(BODIAN_LIKED_ID,"我的喜欢",true,null,liked=true)
        val name=me?.name?.takeIf { it.isNotBlank() } ?: prefs.getString("$id.name","")?.takeIf { it.isNotBlank() } ?: "波点用户"
        val avatar=me?.avatar?.takeIf { it.isNotBlank() } ?: prefs.getString("$id.avatar","").orEmpty()
        return MemberProfile(uid,name,listOf(liked)+lists,member=me?.member,avatar=avatar,expires=me?.expires.orEmpty())
    }
    suspend fun verifyBodian(result:KugouLoginResult,expectedRevision:Int) {
        require(id==BD && enabled && !busy && result.ok && result.userId>0L && revision==expectedRevision)
        loginTrace(BD, "verify_start", "uid=${result.userId}")
        val session=result.cookie
        val uid=session.substringBefore(':')
        if (session.isBlank() || uid!=result.userId.toString()) { loginTrace(BD,"verify_failed","incomplete"); throw LoginIssue("授权信息不完整") }
        AppLogManager.traceMusicDetail("verifying")
        val profile=withContext(Dispatchers.IO) { bodianProfile(session) }
        currentCoroutineContext().ensureActive()
        check(!busy && revision==expectedRevision)
        prefs.edit().putString("$id.name",result.nickname).putString("$id.avatar",result.avatar).apply()
        acceptVerifiedLogin(session,profile.copy(name=result.nickname,avatar=result.avatar))
    }
    suspend fun kuwoCode():LoginCode {
        check(id==KW && enabled && !busy)
        val token=withContext(Dispatchers.IO) { KuwoClient.qrToken(app) }
        val image=withContext(Dispatchers.IO) { KuwoClient.qrImage(token) }
        return LoginCode(image,"") { withContext(Dispatchers.IO) { KuwoClient.qrCheck(app,token) } }
    }
    private suspend fun kuwoProfile(session:String):MemberProfile {
        val uid=session.substringBefore(':')
        if (uid.isBlank()) throw ProfileFailure("invalid_profile")
        val lists=withContext(Dispatchers.IO) { KuwoClient.accountPlaylists(app,session) }
        val me=withContext(Dispatchers.IO) { KuwoClient.profile(app,session) }
        val name=me?.name?.takeIf { it.isNotBlank() } ?: prefs.getString("$id.name","")?.takeIf { it.isNotBlank() } ?: "酷我用户"
        val avatar=me?.avatar?.takeIf { it.isNotBlank() } ?: prefs.getString("$id.avatar","").orEmpty()
        return MemberProfile(uid,name,lists,member=me?.member,avatar=avatar,expires=me?.expires.orEmpty())
    }
    suspend fun verifyKuwo(result:KugouLoginResult,expectedRevision:Int) {
        require(id==KW && enabled && !busy && result.ok && result.userId>0L && revision==expectedRevision)
        loginTrace(KW, "verify_start", "uid=${result.userId}")
        val session=result.cookie
        if (session.isBlank() || session.substringBefore(':')!=result.userId.toString()) { loginTrace(KW,"verify_failed","incomplete"); throw LoginIssue("授权信息不完整") }
        AppLogManager.traceMusicDetail("verifying")
        val profile=kuwoProfile(session)
        currentCoroutineContext().ensureActive()
        check(!busy && revision==expectedRevision)
        prefs.edit().putString("$id.name",result.nickname).putString("$id.avatar",result.avatar).apply()
        acceptVerifiedLogin(session,profile.copy(name=result.nickname.ifBlank { profile.name }))
    }
    suspend fun sodaCode():LoginCode {
        check(id==QS && enabled && !busy)
        val qr=withContext(Dispatchers.IO) {
            // 与官方网页登录一致：设备身份只注册一次并长期复用，避免每次扫码都像一台新 PC 登录触发风控。
            val savedDev=prefs.getString("qs.passport.devid","").orEmpty()
            val savedIid=prefs.getString("qs.passport.iid","").orEmpty()
            val savedCookie=prefs.getString("qs.passport.cookie","").orEmpty()
            val device=if(savedDev.length in 10..24 && savedIid.length in 10..24) SodaDevice(savedDev,savedIid,savedCookie)
                else SodaClient.registerDevice().also {
                    prefs.edit().putString("qs.passport.devid",it.deviceId).putString("qs.passport.iid",it.installId)
                        .putString("qs.passport.cookie",it.cookie).apply()
                }
            SodaClient.qrCreate(device)
        }
        return LoginCode(qr.image,qr.url) { withContext(Dispatchers.IO) { SodaClient.qrCheck(qr) } }
    }
    suspend fun verifySoda(result:KugouLoginResult,expectedRevision:Int) {
        require(id==QS && enabled && !busy && result.ok && revision==expectedRevision)
        val cookie=result.cookie
        if (cookie.isBlank()) { loginTrace(QS,"verify_failed","incomplete"); throw LoginIssue("授权信息不完整") }
        AppLogManager.traceMusicDetail("verifying")
        loginTrace(QS, "verify_start")
        val identity=try { retryLoginRead { WorkshopClient.verifyQishuiCookie(cookie) } }
            catch(e:CancellationException){ throw e }
            catch(e:Exception){ loginTrace(QS,"verify_failed","${e.javaClass.simpleName}"); throw e }
        val me=MemberProfile(identity.accountId,identity.nickname,identity.playlists,member=identity.member,avatar=identity.avatar,expires=identity.expires)
        currentCoroutineContext().ensureActive()
        check(!busy && revision==expectedRevision)
        acceptVerifiedLogin(cookie,me)
    }
    /** 汽水账号的云端最近播放（需登录）；失败或未登录返回空列表，由页面退回本机记录。 */
    suspend fun sodaRecent(limit:Int = 40):List<Song> {
        if (id!=QS || !enabled || !saved) return emptyList()
        val session=runCatching { withContext(Dispatchers.IO) { vault.read() } }.getOrDefault("")
        if (session.isBlank()) return emptyList()
        val (dev,iid)=sodaDevice()
        return runCatching { withContext(Dispatchers.IO) { SodaClient.recentlyPlayed(session,limit,dev,iid) } }.getOrDefault(emptyList())
    }
    /** Keep all pages in the account that started the request, including fallback reads. */
    private suspend fun <T> sodaLibrary(read:(String,String,String,()->Unit)->List<T>):List<T> {
        val epoch=loginEpoch
        fun current()=id==QS && enabled && saved && epoch==loginEpoch
        if (!current()) return emptyList()
        return try {
            val rows=withContext(Dispatchers.IO) {
                val session=vault.read()
                if (session.isBlank() || !current()) return@withContext emptyList<T>()
                val (dev,iid)=sodaDevice()
                val job=currentCoroutineContext()
                read(session,dev,iid) {
                    job.ensureActive()
                    if (!current()) throw CancellationException("Account changed")
                }
            }
            rows.takeIf { current() }.orEmpty()
        } catch (e:CancellationException) {
            currentCoroutineContext().ensureActive()
            if (current()) throw e
            emptyList()
        } catch (_:Exception) { emptyList() }
    }
    suspend fun sodaCollections():List<SodaCollection> = sodaLibrary { session,dev,iid,check ->
        SodaClient.collections(session,dev,iid,check)
    }
    suspend fun sodaAlbumTracks(albumId:String):List<Song> = sodaLibrary { session,dev,iid,check ->
        check()
        SodaClient.albumTracks(session,albumId,dev,iid)
    }
    suspend fun sodaPlaylistSongs(playlistId:String):List<Song> = sodaLibrary { session,dev,iid,check ->
        try { SodaClient.playlistTracks(playlistId,session,dev,iid,check) }
        catch (e:CancellationException) { throw e }
        catch (_:Exception) {
            SodaLists.collect(Song::key) { cursor ->
                check()
                SodaClient.playlistDetail(session,playlistId,cursor,dev,iid)
            }
        }
    }
    /** 酷我账号最近播放（/api/music/recentlisten/list）；失败或未登录返回空列表，由页面退回本机记录。 */
    suspend fun kuwoRecent(limit:Int = 40):List<Song> {
        if (id!=KW || !enabled || !saved) return emptyList()
        val session=runCatching { withContext(Dispatchers.IO) { vault.read() } }.getOrDefault("")
        if (session.isBlank()) return emptyList()
        val rows=runCatching { withContext(Dispatchers.IO) { KuwoClient.recentListen(session,limit) } }.getOrDefault(emptyList())
        AppLogManager.traceMusicDetail("kuwo_recent count=${rows.size}")
        return rows
    }
    /** 汽水 Feed 队列的下一批：mode 为 ""/familiar/fresh/scene:<id>，playedIds 为已出现曲目 id，nextCount 为批次数。 */
    suspend fun sodaNextFeed(mode: String, playedIds: List<String>, nextCount: Int): SodaFeedPage {
        if (id != QS || !enabled) return SodaFeedPage(emptyList(), false, "", -1, "")
        val (dev, iid) = sodaDevice()
        val session = runCatching { withContext(Dispatchers.IO) { vault.read() } }.getOrDefault("")
        if (session.isBlank()) return SodaFeedPage(emptyList(), false, "", -1, "未登录")
        val defaultMode = mode.isEmpty()
        var firstUse = prefs.getLong("qs.feed.firstuse", 0L)
        val firstRequest = defaultMode && firstUse <= 0L
        if (defaultMode && firstUse <= 0L) {
            firstUse = System.currentTimeMillis() / 1000L
            prefs.edit().putLong("qs.feed.firstuse", firstUse).apply()
        }
        return withContext(Dispatchers.IO) { SodaClient.feedIds(session, mode, playedIds, nextCount, dev, iid, firstUse, firstRequest) }
    }
    /** 导入官方客户端的汽水 Cookie：只接受含会话字段的 Cookie 串，先向官方校验身份再保存，不走扫码轮询。 */
    suspend fun importSodaCookie(raw:String) {
        check(id==QS && enabled && !busy)
        val cookie=sodaCookieText(raw) ?: throw LoginIssue("Cookie 里没有有效的汽水会话（需包含 sessionid）")
        val before=revision
        AppLogManager.traceMusicDetail("verifying")
        loginTrace(QS, "verify_start", "import_cookie")
        val me=try { retryLoginRead { catalogIdentity(app,QS,cookie) } }
            catch(e:CancellationException){ throw e }
            catch(e:IllegalArgumentException){ loginTrace(QS,"verify_failed","invalid_cookie"); throw LoginIssue("Cookie 已失效或不是汽水登录态，请重新从官方客户端复制") }
            catch(e:Exception){ loginTrace(QS,"verify_failed","${e.javaClass.simpleName}"); throw e }
        currentCoroutineContext().ensureActive()
        check(!busy && revision==before)
        acceptVerifiedLogin(cookie,me)
    }
    private fun sodaDevice():Pair<String,String> {
        val p=CatalogClient.prefs(app)
        fun fresh():String {
            val r=java.util.Random()
            return (1+r.nextInt(9)).toString()+(1..15).joinToString("") { r.nextInt(10).toString() }
        }
        val oldDev=p.getString("qs.devid","").orEmpty()
        val oldIid=p.getString("qs.iid","").orEmpty()
        val dev=if(oldDev.length==16) oldDev else fresh()
        val iid=if(oldIid.length==16) oldIid else fresh()
        if(dev!=oldDev || iid!=oldIid) p.edit().putString("qs.devid",dev).putString("qs.iid",iid).apply()
        return dev to iid
    }
    suspend fun sodaScenes():List<SodaScene> {
        if (id!=QS || !enabled) return emptyList()
        val (dev,iid)=sodaDevice()
        val session=runCatching { withContext(Dispatchers.IO) { vault.read() } }.getOrDefault("")
        return runCatching { withContext(Dispatchers.IO) { SodaClient.feedModes(session,dev,iid) } }.getOrDefault(emptyList())
    }
    suspend fun sodaFeed(mode:String,played:List<Song>,count:Int):SodaFeedPage {
        check(id==QS && enabled)
        val (dev,iid)=sodaDevice()
        val session=runCatching { withContext(Dispatchers.IO) { vault.read() } }.getOrDefault("")
        val defaultMode=mode.isEmpty()
        var firstUse=prefs.getLong("qs.feed.firstuse",0L)
        val firstRequest=defaultMode && firstUse<=0L
        if(defaultMode && firstUse<=0L) {
            firstUse=System.currentTimeMillis()/1000L
            prefs.edit().putLong("qs.feed.firstuse",firstUse).apply()
        }
        return withContext(Dispatchers.IO) { SodaClient.feed(session,mode,played,count,dev,iid,firstUse,firstRequest) }
    }
    /** 汽水某模式的完整队列：服务端每批只回 6 首，循环续拉到 target 首（默认 30）或没有更多。 */
    suspend fun sodaQueue(mode:String, target:Int = 30):List<Song> {
        if (id!=QS || !enabled || target <= 0) return emptyList()
        val out=ArrayList<Song>()
        var count=0
        while (out.size < target && count < 12) {
            count++
            val page=runCatching { sodaFeed(mode,out.takeLast(30),count) }.getOrNull() ?: break
            if (page.status != 0) break
            val fresh=page.songs.filter { s -> out.none { it.key == s.key } }
            if (fresh.isEmpty()) break
            out.addAll(fresh)
            if (!page.hasMore) break
        }
        return out.distinctBy { it.key }
    }
    fun acceptVerifiedLogin(session:String, next:MemberProfile, autoReceive:Boolean=true) {
        require(enabled && session.isNotBlank() && next.id.isNotBlank())
        AppJournal.activity("ACCOUNT_LOGIN", id)
        loginTrace(id, "success", "uid=${next.id}")
        vault.save(session)
        stop(); saved=true; profile=next; checkedDay=""
        // 概念版登录后默认开启自动领取每日会员（仅对当前账号生效）；其它平台不写自动领取。
        prefs.edit().putBoolean("$id.saved",true).apply {
            if (id==KG && autoReceive) putString("$id.auto",key(next.id)).remove("attempt.${key(next.id)}") else remove("$id.auto")
        }.apply()
        persistProfile(next)
        refresh()
    }
    private suspend fun kugouPage(session:String,me:MemberProfile,number:Int):MemberProfile = withContext(Dispatchers.IO) {
        val j=checkNotNull(app.concept.read(session,"/user/playlist",mapOf("page" to "$number","pagesize" to "50")))
        val rows=AccountWire.rows(j,"info","list","lists")
        val all=(me.lists.orEmpty()+AccountWire.kugouLists(rows)).distinctBy { it.key }.sortedByDescending { it.liked }
        val more=rows.length()>=50 && all.size>me.lists.orEmpty().size
        me.copy(lists=all,more=more)
    }
    /** 云端歌单 CRUD 成功后同步本地账号歌单列表（不重新登录/不改登录态）。 */
    fun updateLists(lists: List<AccountList>, newMessage: String? = null) {
        val current = profile ?: return
        profile = current.copy(lists = lists)
        if (newMessage != null) message = newMessage
        revision++
    }

    fun refresh(manualClaim:Boolean=false, more:Boolean=false) {
        if (!saved || !enabled || busy || (more && profile?.more!=true)) return
        busy=true;message=""
        task=scope.launch(start=CoroutineStart.LAZY) {
            val owner=currentCoroutineContext().job
            var stage="账号未能验证，请检查网络或重新登录"
            try {
                val session=withContext(Dispatchers.IO) { vault.read() }.also { check(it.isNotBlank()) }
                if (more) {
                    stage="下一页读取失败，请重试"
                    profile=kugouPage(session,checkNotNull(profile),page+1);page++;persistProfile(profile);return@launch
                }
                val me=retryLoginRead {
                    when (id) {
                        BD -> bodianProfile(session)
                        KW -> kuwoProfile(session)
                        else -> catalogIdentity(app,id,session,sessionAccount(session))
                    }
                }
                ensureActive();check(enabled)
                val previous=profile
                check(previous==null || me.id==previous.id)
                if (id==BD || id==KW) {
                    profile=me;message="已同步 ${me.lists?.size ?: 0} 个歌单"
                } else if (id==KG_APP) {
                    val info = app.concept.read(session,"/user/vip/detail")
                    val vip = AccountWire.kugouMembership(info)
                    ensureActive()
                    val enriched = if (vip.first == null) me else me.copy(member=vip.first,expires=vip.second)
                    profile=enriched
                    stage="酷狗歌单读取失败，请重试"
                    profile=kugouPage(session,enriched,1)
                    page=1
                    message="已同步 ${profile?.lists?.size ?: 0} 个歌单"
                } else if (id==QS) {
                    profile=me;message=if (me.lists==null) "资料已更新，平台未返回账号歌单" else "已同步 ${me.lists.size} 个歌单"
                } else {
                    val details=app.concept.read(session,"/user/vip/detail")
                    val vip=AccountWire.kugouMembership(details)
                    ensureActive()
                    benefitOnly=AccountWire.benefitOnly(details)
                    ensureActive();check(enabled)
                    var enriched=if (vip.first == null) me else me.copy(member=vip.first,expires=vip.second)
                    profile=previous?.copy(name=enriched.name,avatar=enriched.avatar,member=enriched.member,expires=enriched.expires) ?: enriched
                    automatic=prefs.getString("$id.auto","")==key(me.id)
                    stage="会员状态未能核实，请刷新"
                    val day=AccountWire.today().toString()
                    val blocked=verifyBlocked(me.id)
                    verify=savedVerify(me.id)
                    var confirmed:org.json.JSONObject?=null
                    var monthRecord:org.json.JSONObject?=null
                    val benefit=DayBenefit({ path,args ->
                        ensureActive(); check(enabled)
                        app.concept.read(session,path,args).also {
                            if(path=="/user/vip/detail") confirmed=it
                            if(path=="/youth/month/vip/record") {
                                monthRecord=it
                                // 兼底：远端月记录读到就记下本机已签日期（AliveSmusic 风格），接口抖动时月历仍可靠。
                                AccountWire.monthDays(it).forEach { d -> if (d<=AccountWire.today()) rememberSignedDay(me.id,d.toString()) }
                            }
                        }
                    })
                    // 当天已被要求安全验证时：自动流程不再发起写入/检查请求，仅手动点击可在应用内再核对一次。
                    // 普通业务失败（如 20028/30002）不是验证：自动流程当天最多尝试 3 次（跨次启动生效）。
                    val autoLeft=automatic && !blocked && attemptCount(me.id)<AUTO_MAX_ATTEMPTS
                    val shouldClaim=manualClaim || autoLeft
                    var freshVerify=false
                    receipt=if (blocked && !manualClaim) {
                        Receipt.VERIFY
                    } else try { benefit.run(shouldClaim, force=manualClaim, beforeWrite={
                        ensureActive()
                        enabled && day==AccountWire.today().toString() && (manualClaim || (automatic && !blocked && attemptCount(me.id)<AUTO_MAX_ATTEMPTS)) && run {
                            recordAttempt(me.id, attemptCount(me.id)+1); true
                        }
                    }).also { freshVerify = it==Receipt.VERIFY } } catch(e:CancellationException){throw e} catch(_:Exception){Receipt.UNKNOWN}
                    unavailableCode=benefit.lastUnavailable
                    // 月记录接口抖动（UNKNOWN，例如返回不可解析的 data）时，若本机当天已有已签记录
                    // （此前成功读到过记录或已确认到账），保持「已签」而不显示待确认；会员状态仍以详情接口为准。
                    val vipActive=AccountWire.kugouMembership(confirmed).first==true
                    if (receipt==Receipt.UNKNOWN && day in localSignedDays(me.id)) {
                        receipt=if (vipActive) Receipt.ACTIVE else Receipt.RECORDED
                    }
                    if (receipt==Receipt.ACTIVE || receipt==Receipt.RECORDED) rememberSignedDay(me.id,day)
                    signedDays=(localSignedDays(me.id) + AccountWire.monthDays(monthRecord ?: benefit.lastRecord).map { it.toString() }).toSet()
                    val recordNow=monthRecord ?: benefit.lastRecord
                    if (recordNow!=null) AppLogManager.traceMusicDetail("kg_month "+AccountWire.monthShape(recordNow)+" signed="+signedDays.size)
                    if (receipt==Receipt.VERIFY && freshVerify) {
                        // 只有平台确实返回安全验证信号（60045/ssaCode）才记录验证票，阻止当天自动重试并供弹窗使用。
                        val ticket=AccountWire.verifyTicket(benefit.lastVerify,day) ?: savedVerify(me.id)
                        if (ticket!=null) {
                            storeVerify(me.id,ticket)
                            if (manualClaim) verifyRetryDay=""
                            verifySession++
                        }
                    } else if (receipt!=Receipt.VERIFY && receipt!=Receipt.UNKNOWN) {
                        // 本轮已通过平台检查/已领取，清除过期的验证阻断。
                        if (savedVerify(me.id)!=null) storeVerify(me.id,null)
                    }
                    AppLogManager.traceMusicDetail("kg_benefit receipt="+receipt.name.lowercase()+" manual="+manualClaim+" auto="+automatic+
                        " attempts="+attemptCount(me.id)+" verify_blocked="+blocked+" verify_ticket="+(if (verify!=null) "yes" else "no"))
                    if (receipt==Receipt.UNKNOWN || receipt==Receipt.REJECTED || receipt==Receipt.PENDING) {
                        // 只调结构（路径/形状/业务码），帮助定位上游返回格式，不记录任何凭据或内容。
                        val record=monthRecord ?: runCatching { app.concept.read(session,"/youth/month/vip/record") }.getOrNull()
                        val shape=AccountWire.shape(record)
                        AppLogManager.traceMusicDetail("kg_month_shape ok="+(record!=null && AccountWire.ok(record))+" "+shape)
                    }
                    ensureActive();check(enabled)
                    if(receipt==Receipt.ACTIVE) {
                        benefitOnly=AccountWire.benefitOnly(confirmed)
                        val current=AccountWire.kugouMembership(confirmed)
                        enriched=enriched.copy(member=true,expires=current.second)
                        profile=profile?.copy(member=true,expires=current.second)
                    } else if (receipt==Receipt.LISTEN) {
                        val detail=confirmed ?: app.concept.read(session,"/user/vip/detail")
                        benefitOnly=AccountWire.benefitOnly(detail)
                        val current=AccountWire.kugouMembership(detail)
                        enriched=enriched.copy(member=true,expires=current.second)
                        profile=profile?.copy(member=true,expires=current.second)
                    } else if (confirmed!=null && receipt!=Receipt.VERIFY) {
                        val current=AccountWire.kugouMembership(confirmed)
                        if(current.first!=null) {
                            benefitOnly=AccountWire.benefitOnly(confirmed)
                            val until=current.second.ifBlank { if(current.first==true) enriched.expires else "" }
                            enriched=enriched.copy(member=current.first,expires=until)
                            profile=profile?.copy(member=current.first,expires=until)
                        }
                    }
                    if (receipt==Receipt.NOT_FOUND && attempted(me.id)) receipt=Receipt.PENDING
                    checkedDay=day
                    if (receipt==Receipt.ACTIVE || receipt==Receipt.RECORDED) markDone(me.id)
                    stage="歌单读取失败，点按同步重试"
                    profile=kugouPage(session,enriched,1);page=1
                    message="已同步 ${profile?.lists?.size ?: 0} 个歌单" + when {
                        receipt==Receipt.UNKNOWN -> " · 签到记录待确认"
                        receipt==Receipt.REJECTED && !manualClaim && automatic && attemptCount(me.id)>=AUTO_MAX_ATTEMPTS -> " · 今日自动领取未成功，可手动重试"
                        else -> ""
                    }
                }
                persistProfile(profile)
                lastSync=System.currentTimeMillis();revision++
            } catch (e:CancellationException) { throw e }
            catch (_:LinkageError) { profile=cachedProfile();receipt=Receipt.UNKNOWN;message="无法加载酷狗组件，已停止同步" }
            catch (e:Exception) {
                if (e is ProfileFailure && e.stage=="verify_required")
                    stage="酷狗要求安全验证，请到扫码的酷狗客户端完成验证后重试"
                else if (e is ProfileFailure && e.stage=="provider_rejected")
                    stage="账号验证暂时未通过，请稍后重试或重新登录"
                loginTrace(id, "refresh_failed", "stage=$stage | ${e.javaClass.simpleName}")
                // Network/upstream failures must not look like a logout. Keep the encrypted
                // session and the cached profile so the next resume can retry transparently.
                if (profile == null) profile = cachedProfile()
                if (stage.contains("安全验证")) receipt = Receipt.VERIFY
                revision++
                message=stage
            } finally { if (task===owner) busy=false }
        }
        task?.start()
    }
    suspend fun workshopSearch(query:String,offset:Int):WorkshopSearchPage {
        check(enabled && id==QS)
        val page=withContext(Dispatchers.IO) { CatalogClient.query(app,QS,query.trim().take(512),offset) }
        return WorkshopSearchPage(page.items.map { it.asSodaResult() },page.nextOffset.takeIf { page.hasMore })
    }
    var linkRevision by mutableIntStateOf(0); private set

    fun linkedPlaylist(slot: RecommendationSlot): AccountList? {
        val me = profile ?: return null
        if (!enabled || slot.provider != id || me.id.isBlank()) return null
        return slot.resolve(me, prefs.getString(slot.preference(me.id), null))
    }

    fun linkPlaylist(slot: RecommendationSlot, owner: String, row: AccountList?) {
        val me = profile ?: return
        if (!enabled || busy || me.id != owner || owner.isBlank() || slot.provider != id) return
        if (row != null && slot.resolve(me, row.key) != row) return
        prefs.edit().putString(slot.preference(owner), row?.key).apply()
        linkRevision++
    }

    private suspend fun <T> bodianRead(read: (String) -> T): T {
        val owner = checkNotNull(profile).id
        val version = loginEpoch
        check(id == BD && enabled && BD in app.settings.value.activePlatforms)
        val result = withContext(Dispatchers.IO) {
            val session = vault.read()
            check(owner.isNotBlank() && session.substringBefore(':') == owner)
            read(session)
        }
        check(enabled && BD in app.settings.value.activePlatforms && version == loginEpoch && profile?.id == owner)
        return result
    }

    // The directory is advisory on older servers. Cache only recognized module numbers,
    // never a previous user's cards. A directory error must not block a direct daily read.
    private var directory: Pair<Triple<String, Int, java.time.LocalDate>, List<Int>>? = null
    suspend fun bodianHome(): List<Int> {
        val key = Triple(checkNotNull(profile).id, loginEpoch, AccountWire.today())
        directory?.takeIf { it.first == key }?.let { return it.second }
        val result = try { bodianRead { BodianClient.homeIndex(app, it) } }
            catch (e: java.io.IOException) { emptyList() }
        if (result.isNotEmpty()) directory = key to result
        return result
    }
    suspend fun bodianModule(station: BodianStation = BodianStation.ENCOUNTER) = bodianRead { BodianClient.homeModule(app, it, station) }
    suspend fun bodianGroups(module: Int = 1) = bodianRead { BodianClient.groups(app, it, module) }
    suspend fun groupSongs(group: BodianGroup) = bodianRead { BodianClient.groupDetail(app, it, group) }

    // Only the official daily list is stable for a day. Keep an in-memory snapshot across
    // navigation between the single-platform home and the combined home, never across accounts.
    suspend fun dailyRecommendations(group: BodianGroup? = null): List<Song> {
        val owner = checkNotNull(profile).id
        check(enabled && id in app.settings.value.activePlatforms)
        val version = loginEpoch
        val day = AccountWire.today()
        val key = "$owner:$loginEpoch:$day"
        if (dayKey == key) return daySongs
        val rows = when (id) {
            KG, KG_APP -> conceptFeed("/everyday/recommend", RecommendationRequest.conceptDay)
            BD -> (group?.let { listOf(it) } ?: run {
                bodianHome()
                bodianGroups()
            }).firstOrNull { it.daily }
                ?.let { card -> card.inlineDaily().ifEmpty { groupSongs(card) } }.orEmpty()
            else -> emptyList()
        }
        check(profile?.id == owner && loginEpoch == version && enabled && day == AccountWire.today() &&
            id in app.settings.value.activePlatforms)
        // Never freeze a transient partial response for the rest of the day.
        val snapshot = dailySnapshot(rows)
        if (snapshot.isNotEmpty() && dayKey != key) {
            dayKey = key
            daySongs = snapshot
        }
        return if (dayKey == key) daySongs else emptyList()
    }

    private suspend fun conceptFeed(path: String, params: Map<String, String>): List<Song> = withContext(Dispatchers.IO) {
        val owner = checkNotNull(profile).id
        val version = loginEpoch
        check(enabled && (id == KG || id == KG_APP) && id in app.settings.value.activePlatforms)
        val session = vault.read()
        val response = checkNotNull(app.concept.read(session, path, params))
        check(enabled && profile?.id == owner && version == loginEpoch && id in app.settings.value.activePlatforms)
        conceptSongs(response, 0, daily=true).items.map { it.forKugou(id) }
    }

    /** The account feed is not a daily list. Never fill missing entries from charts. */
    suspend fun suggestions(page: Int = 1): List<Song> {
        if (id == KG || id == KG_APP) return conceptFeed("/personal/fm", RecommendationRequest.conceptRadio(page))
        return bodianRead { BodianClient.suggestions(app, it, page) }
    }
    /** 波点相似歌曲：以已展示曲目为种子调 /rec/music/ip/relation；offset 为已载入条数，页号从 1 起。 */
    suspend fun similarSongs(seedId: String, offset: Int): CloudPage<Song> {
        require(offset >= 0 && bodianPattern.matches(seedId))
        val size = CatalogClient.SIZE
        val page = offset / size + 1
        val startEpoch = loginEpoch
        val result = bodianRead { BodianClient.similar(app, it, seedId, page) }
        check(id == BD && startEpoch == loginEpoch && enabled && BD in app.settings.value.activePlatforms)
        return result.copy(nextOffset = offset + size)
    }

    /** 酷我账号每日推荐（固定 30 首）；与波点同口径按账号+登录周期+自然日冻结当日快照，失败不缓存。 */
    suspend fun kuwoDaily(): List<Song> {
        val owner = checkNotNull(profile).id
        val version = loginEpoch
        val day = AccountWire.today()
        val key = "$owner:$loginEpoch:$day"
        if (dayKey == key) return daySongs
        check(id == KW && enabled && KW in app.settings.value.activePlatforms)
        val session = withContext(Dispatchers.IO) { vault.read() }
        val rows = withContext(Dispatchers.IO) { KuwoClient.daily(app, session) }
        check(enabled && profile?.id == owner && version == loginEpoch && id == KW && day == AccountWire.today())
        val snapshot = dailySnapshot(rows)
        if (snapshot.isNotEmpty() && dayKey != key) { dayKey = key; daySongs = snapshot }
        return if (dayKey == key) daySongs else emptyList()
    }

    /** 酷我「猜你喜欢」推荐流：openapi recommend/tab/top，每批 30 首，服务端每次返回新一批。 */
    suspend fun kuwoGuessLike(offset: Int = 0, size: Int = 30): CloudPage<Song> {
        require(offset >= 0 && size in 1..50)
        val owner = checkNotNull(profile).id
        val version = loginEpoch
        check(id == KW && enabled && KW in app.settings.value.activePlatforms)
        val session = withContext(Dispatchers.IO) { vault.read() }
        val page = withContext(Dispatchers.IO) { KuwoClient.tabTop(session, offset, size) }
        check(enabled && profile?.id == owner && version == loginEpoch && id == KW && KW in app.settings.value.activePlatforms)
        return page
    }

    suspend fun nextFeed(feed: PlatformPage.Feed, cursor: Int, seen: Set<String>): CloudPage<Song> {
        require(feed.provider == id && cursor >= 0 && feed.accepts(profile))
        val startEpoch = loginEpoch
        if (feed.provider == KW) {
            return nextKuwoGuess(cursor, seen) { offset ->
                check(feed.accepts(profile) && startEpoch == loginEpoch)
                kuwoGuessLike(offset, 30)
            }

        }
        if (feed.provider == QS) {
            // 汽水：每批 6 首，cursor 为已拉批次数；played_media 用已出现曲目 id。
            val ids = seen.map { it.substringAfterLast(':') }.filter { Regex("[0-9]{10,22}").matches(it) }
            val nextCount = cursor + 1
            val page = sodaNextFeed(feed.mode, ids, nextCount)
            check(feed.accepts(profile) && startEpoch == loginEpoch)
            if (page.status != 0) return CloudPage(emptyList(), nextCount, false)
            val fresh = page.songs.filterNot { it.key in seen }
            return CloudPage(fresh, nextCount, fresh.isNotEmpty() && page.hasMore)
        }
        var page = cursor
        // A radio can repeat an entire batch. Allow one more read, never poll without progress.
        repeat(2) {
            val rows = when {
                feed.group != null -> groupSongs(feed.group)
                feed.station != null -> bodianModule(feed.station)?.songs.orEmpty()
                else -> suggestions(page + 1)
            }
            check(feed.accepts(profile) && startEpoch == loginEpoch)
            page++
            val additions = rows.distinctBy { it.key }.filterNot { it.key in seen }
            if (additions.isNotEmpty()) return CloudPage(additions, page, true)
            if (rows.isEmpty() || feed.group != null || feed.station != null) return CloudPage(emptyList(), page, false)
        }
        return CloudPage(emptyList(), page, false)
    }

    suspend fun tracks(list:AccountList,offset:Int):CloudPage<Song> {
        check(enabled && profile?.lists?.contains(list)==true)
        if (id==QS) return withContext(Dispatchers.IO) {
            // 登录态优先用 /luna/playlist/detail 读账号歌单；未登录或接口失败再退回公开目录。
            val session=runCatching { vault.read() }.getOrDefault("")
            if (session.isNotBlank() && Regex("[0-9]{10,22}").matches(list.id)) {
                val (dev,iid)=sodaDevice()
                try {
                    var page=SodaClient.playlistDetail(session,list.id,offset,dev,iid)
                    var empty=0
                    while(page.items.isEmpty() && page.hasMore && empty++<4) {
                        page=SodaClient.playlistDetail(session,list.id,page.nextOffset,dev,iid)
                    }
                    page
                } catch (e:java.io.IOException) {
                    if (offset!=0) throw e
                    val tracks=CatalogClient.sodaDirectory("playlist:${list.id}")
                    CloudPage(tracks,tracks.size,false,tracks.size)
                }
            } else CatalogClient.query(app,QS,"playlist:${list.id}",offset)
        }
        val session=withContext(Dispatchers.IO) { vault.read() }
        if (id==BD) return withContext(Dispatchers.IO) {
            if (list.id==BODIAN_LIKED_ID) BodianClient.likedTracks(app,session,offset)
            else BodianClient.playlistTracks(app,session,list.id,offset,list.own)
        }
        if (id==KW) return withContext(Dispatchers.IO) { KuwoClient.playlistTracks(app,session,list.id,offset) }
        val path=if (list.own) "/playlist/track/all/new" else "/playlist/track/all"
        val args=mapOf((if (list.own) "listid" else "global_collection_id") to list.id,
            "page" to (1+offset/CatalogClient.SIZE).toString(),"pagesize" to CatalogClient.SIZE.toString())
        return withContext(Dispatchers.IO) {
            val j=checkNotNull(app.concept.read(session,path,args))
            val rows=AccountWire.rows(j,"info","songs","list","tracks","songlist","song_list")
            val raw=CatalogClient.decode(JSONObject().put("lists",rows),KG,offset)
            val page=raw.copy(items=raw.items.map { it.forKugou(id) })
            check(rows.length()==0 || page.items.isNotEmpty())
            val data = j.optJSONObject("data") ?: j
            val total = listOf(data.optInt("total"), data.optInt("total_count"), data.optInt("song_count"), j.optInt("total"))
                .firstOrNull { it > 0 }
            if (total == null) page else page.copy(total = total, hasMore = rows.length() > 0 && page.nextOffset < total)
        }
    }
}

internal suspend fun catalogIdentity(app:AuraApplication, id:String, session:String, expected:String?=null):MemberProfile {
        if (id==QS) {
            val me=WorkshopClient.verifyQishuiCookie(session)
            return MemberProfile(me.accountId,me.nickname,me.playlists,member=me.member,avatar=me.avatar,expires=me.expires)
        }
        return conceptIdentity(app.concept.identity(session),expected)
}
internal class ProfileFailure(val stage:String):Exception()

private val ID_FIELDS=listOf("userid","userId","user_id","uid","id")
private val NAME_FIELDS=listOf("nickname","nick_name","username","name")
private val NESTED_FIELDS=listOf("info","user","user_info","my_info")

/** Where the provider may carry the profile. Never reads beyond one wrapper level. */
private fun identityScopes(json:org.json.JSONObject):List<org.json.JSONObject> = buildList {
    val data=json.opt("data")
    val primary=when (data) {
        is org.json.JSONObject -> data
        is org.json.JSONArray -> data.optJSONObject(0)
        else -> null
    }
    if (primary!=null) {
        add(primary)
        NESTED_FIELDS.forEach { key -> primary.optJSONObject(key)?.let(::add) }
    }
    add(json)
}

/** Structure only: which fields exist, never their values. */
private fun identityShape(json:org.json.JSONObject):String = AccountWire.shape(json)

/** [expected] is the account this session was issued for. The profile endpoint may omit the account id
 *  entirely, so a valid session is proven by the provider accepting the token, not by a second id. */
internal fun conceptIdentity(json:org.json.JSONObject, expected:String?=null):MemberProfile {
    if(!AccountWire.ok(json)) {
        AppLogManager.traceMusicDetail((if(AccountWire.requiresVerify(json)) "profile_verify_required " else "profile_rejected ")+identityShape(json))
        throw ProfileFailure(if(AccountWire.requiresVerify(json)) "verify_required" else "provider_rejected")
    }
    val scopes=identityScopes(json)
    val ids=scopes.flatMap { scope ->
        ID_FIELDS.mapNotNull { scope.optString(it).trim().toLongOrNull()?.takeIf { v -> v>0 } }
    }.distinct()
    val data=json.opt("data")
    val hasProfile=when (data) {
        is org.json.JSONObject -> data.length()>0
        is org.json.JSONArray -> data.length()>0
        else -> false
    }
    val uid=when {
        expected==null -> ids.singleOrNull()?.toString()
        ids.isEmpty() -> expected.takeIf { hasProfile }
        else -> expected.takeIf { candidate -> ids.any { it.toString()==candidate } }
    } ?: run {
        AppLogManager.traceMusicDetail("profile_unresolved ids="+ids.size+" expected="+(expected!=null)+" "+identityShape(json))
        throw ProfileFailure(if (expected!=null && ids.isNotEmpty()) "account_mismatch" else "invalid_profile")
    }
    val name=scopes.firstNotNullOfOrNull { scope ->
        NAME_FIELDS.firstNotNullOfOrNull { field -> scope.optString(field).trim().takeIf { v -> v.isNotBlank() && v!="null" } }
    } ?: "酷狗用户"
    val avatar=scopes.firstNotNullOfOrNull { scope -> with(CatalogClient) { scope.art() }.takeIf { it.isNotBlank() } }.orEmpty()
    return MemberProfile(uid,name,null,avatar=avatar)
}
internal fun sessionAccount(session:String):String? = session.split(';').map { it.trim() }
    .firstOrNull { it.startsWith("userid=") }?.substringAfter("userid=")?.trim()?.takeIf { it.isNotBlank() }
