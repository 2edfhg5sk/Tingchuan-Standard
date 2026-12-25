// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from AliveSmusic 2.4.3: preserve the APK's JNI names.
package btm.m.auraplayer.data

import android.content.Context
import com.md3music.premium.KugouApiService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.math.BigInteger
import java.net.Proxy
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal class KugouQrSession(val key: String, val url: String, val imageBase64: String = "")
internal class KugouLoginResult(
    val ok: Boolean,
    val message: String,
    val userId: Long = 0L,
    val nickname: String = "",
    val avatar: String = "",
    val cookie: String = "",
    val sodaStep: SodaStep? = null,
    val verifyUrl: String = "",
)


internal fun JSONObject.loginText(vararg fields: String): String = fields.firstNotNullOfOrNull {
    optString(it).trim().takeUnless { v -> v.isEmpty() || v == "null" }
}.orEmpty()
internal fun conceptChallenge(key: String, data: JSONObject): KugouQrSession {
    val image = data.loginText("base64", "qrcode_img", "image")
    val url = data.loginText("url", "qrcodeurl", "qrurl")
    if (key.isBlank() || (url.isBlank() && image.isBlank())) throw LoginIssue("酷狗未返回完整二维码，请改用官网")
    return KugouQrSession(key, url, image)
}

internal class ConceptBridge(private val context:Context) {
    private companion object { const val DFID_KEY = "kugouDfid" }
    private val service=KugouApiService()
    private var port=0
    @Volatile private var dfid=""
    private val http=CloudHttpClient.api.newBuilder().proxy(Proxy.NO_PROXY).followRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(18,TimeUnit.SECONDS).build()
    private val prefs by lazy { context.getSharedPreferences("aura.catalog", Context.MODE_PRIVATE) }
    private val direct by lazy { KugouGateway(prefs) }
    /** 签到相关路径：本地桥已注册 /youth/ 映射与 /youth/v1/ 上游路由（实测可选），
     *  因此优先走本地桥（与旧版可用路径一致）；只有在本地桥完全没有回答时才回退应用内直连网关。
     *  绝不把直连作为第一选择：独立签名/设备身份在部分账号会返回不可解析回答（data=String）。 */
    private fun youthPath(path:String):Boolean = path=="/youth/month/vip/record" || path=="/youth/day/vip" || path=="/youth/day/vip/upgrade"
    /** 本地桥的回答是否可用：非 JSON 文本 data（data=String）或未授权码视为「没有回答」，交给直连回退。 */
    private fun youthAnswered(json:JSONObject?):Boolean {
        if (json==null) return false
        if (AccountWire.unauthorized(json)) return false
        if (json.opt("data") is String) return false
        return true
    }
    /** Diagnostics for the youth/VIP/login routes: path, HTTP status and response shape only, never values. */
    private fun traced(path:String):Boolean = path.startsWith("/youth/") || path=="/user/vip/detail" || path=="/user/detail" || path=="/login/device"
    @Volatile private var lastDeviceAttempt = 0L
    private fun ensureDfid() {
        if (dfid.isNotBlank()) return
        val saved=runCatching { prefs.getString(DFID_KEY,"").orEmpty() }.getOrDefault("").trim()
        val direct=runCatching { prefs.getString("kugouDirectDfid","").orEmpty() }.getOrDefault("").trim()
        val chosen=saved.ifBlank { direct }
        if (chosen.isNotBlank() && chosen!="null") {
            dfid=chosen
            if (saved!=chosen) runCatching { prefs.edit().putString(DFID_KEY,chosen).apply() }
        }
    }
    private fun rememberDfid(value:String) {
        val clean=value.trim()
        if (clean.isEmpty() || clean=="null") return
        dfid=clean
        runCatching { prefs.edit().putString(DFID_KEY,clean).apply() }
    }

    /** 设备接口异常时避免每次轮询/请求都等待超时：30 秒内只尝试一次。
     *  优先使用本地桥的设备注册接口（新版 /register/dev，返回稳定 dfid）；失败再回退旧 /login/device。
     *  dfid 是签到写入被 20028 拒绝的最常见原因之一，必须持久化并带在会话 Cookie 中。 */
    private fun deviceDfidOnce() {
        ensureDfid()
        if (dfid.isNotBlank()) return
        val now=System.currentTimeMillis()
        if (now-lastDeviceAttempt in 0 until 30_000L) return
        lastDeviceAttempt=now
        for (path in listOf("/register/dev", "/login/device")) {
            val device=runCatching { fetch(path,emptyMap(),"",fresh=true,anyStatus=true) }.getOrNull() ?: continue
            val data=device.optJSONObject("data") ?: device
            if (data?.opt("error") != null) continue
            val value=data?.optString("dfid").orEmpty().ifBlank { data?.optString("deviceid").orEmpty() }
            if (value.isNotBlank()) { rememberDfid(value); return }
        }
    }

    private fun loginVerifyText(json:JSONObject?):Boolean {
        if(json==null)return false
        val data=json.optJSONObject("data")
        val text=listOf("message","msg","error","error_msg","reason").joinToString(" ") { key ->
            json.optString(key).ifBlank { data?.optString(key).orEmpty() }
        }
        return Regex("需要验证|安全验证|请先通过验证|完成验证|验证码|滑块|captcha|verify",RegexOption.IGNORE_CASE).containsMatchIn(text)
    }
    @Synchronized private fun origin():String {
        check(KugouApiService.ensureLoaded())
        if (port==0 || !service.nativeIsNodeRunning()) {
            val dir=context.noBackupFilesDir.resolve("kugou-server").apply { mkdirs() }
            port=service.nativeStartNode(0,dir.absolutePath)
        }
        check(port in 1..65535)
        return "http://127.0.0.1:$port"
    }
    /** [fresh] skips the server's 120s response cache, whose key ignores the session. [anyStatus] keeps a JSON
     *  body the server returned with a business error status. */
    private fun fetch(path:String, params:Map<String,String>, session:String, fresh:Boolean=false, anyStatus:Boolean=false):JSONObject? {
        val base=origin()
        val builder=(base+path).toHttpUrl().newBuilder()
        params.forEach { (key,value) -> if (value.isNotBlank()) builder.addQueryParameter(key,value) }
        if (session.isNotEmpty()) builder.addQueryParameter("cookie",session)
        if (fresh) builder.addQueryParameter("t",System.currentTimeMillis().toString())
        val request=Request.Builder().url(builder.build()).header("Accept","application/json").apply {
            if (fresh) { header("x-apicache-bypass","1"); header("Cache-Control","no-cache") }
        }.build()
        val trace=traced(path)
        return http.newCall(request).execute().use { response ->
            val code=response.code
            if (!anyStatus && !response.isSuccessful) {
                if (trace) AppLogManager.traceMusicDetail("kg_req $path http=$code dropped")
                return@use null
            }
            val source=response.body?.source() ?: run {
                if (trace) AppLogManager.traceMusicDetail("kg_req $path http=$code empty")
                null
            } ?: return@use null
            if (source.request(4L*1024*1024+1)) {
                if (trace) AppLogManager.traceMusicDetail("kg_req $path http=$code oversize")
                return@use null
            }
            val text=source.readUtf8()
            val json=try { JSONObject(text) } catch (e:org.json.JSONException) {
                if (trace) AppLogManager.traceMusicDetail("kg_req $path http=$code non_json len=${text.length}")
                throw e
            }
            // Upstream gateway occasionally wraps a transient error as HTTP 502 with a JSON body.
            // Let login/account reads retry these instead of treating them as a rejected session.
            if (!response.isSuccessful && path=="/user/detail" && !AccountWire.ok(json) &&
                !AccountWire.requiresVerify(json) && !loginVerifyText(json)) {
                if (trace) AppLogManager.traceMusicDetail("kg_req $path http=$code retryable")
                throw java.io.IOException("KUGOU_PROFILE_HTTP_$code")
            }
            // Preserve a wrapped challenge, but never act on an error page or ambiguous status.
            if (!response.isSuccessful && path=="/youth/month/vip/record" &&
                AccountWire.rejection(json)!=Receipt.VERIFY && AccountWire.receipt(json,null,AccountWire.today())!=Receipt.RECORDED) return@use null
            if (trace) AppLogManager.traceMusicDetail("kg_req $path http=$code "+AccountWire.shape(json))
            json

        }
    }
    // Login requests never use a previous account. Never log URLs, responses or session material.
    private suspend fun get(path:String,params:Map<String,String> = emptyMap()):JSONObject? = withContext(Dispatchers.IO) {
        deviceDfidOnce()
        fetch(path,params,if (dfid.isBlank()) "" else "dfid=$dfid",fresh=true)
    }
    suspend fun qrCreate(): KugouQrSession? {
        // 取码接口的瞬时 HTTP/网络失败抛 IOException，交给登录页 retryLoginRead 重试，
        // 不再伪装成“未获取到二维码”而跳过重试。
        val keyJson = get("/login/qr/key", mapOf("timestamp" to System.currentTimeMillis().toString()))
            ?: throw java.io.IOException("KUGOU_QR_UNAVAILABLE")
        val keyData = keyJson.optJSONObject("data") ?: keyJson
        val key = keyData.loginText("qrcode", "key", "qrkey")
        if (key.isBlank()) throw LoginIssue("酷狗未签发扫码标识，请改用官网")
        val createJson = get(
            "/login/qr/create",
            mapOf(
                "key" to key,
                "qrimg" to "true",
                "timestamp" to System.currentTimeMillis().toString(),
            ),
        ) ?: throw java.io.IOException("KUGOU_QR_UNAVAILABLE")
        val data = createJson.optJSONObject("data") ?: createJson
        return conceptChallenge(key, data)
    }

    suspend fun qrCheck(key: String): KugouLoginResult {
        val json = get("/login/qr/check", mapOf("key" to key))
            ?: throw java.io.IOException("KUGOU_QR_NETWORK")
        return parseLoginJson(json)
    }

    private fun parseLoginJson(json: JSONObject): KugouLoginResult {
        val data = json.optJSONObject("data") ?: json
        val rawToken = data.loginText("token", "token_str").ifBlank { json.loginText("token", "token_str") }
        val token = rawToken.takeUnless { it.isBlank() || it == "null" }.orEmpty()
        val userId = data.loginText("userid", "user_id", "uid").ifBlank { json.loginText("userid", "user_id", "uid") }
        val code = listOf("error_code", "errcode", "err_code", "errCode").firstNotNullOfOrNull { key ->
            when {
                json.has(key) -> json.optInt(key, 0)
                data.has(key) -> data.optInt(key, 0)
                else -> null
            }
        } ?: 0
        val message = listOf("message", "msg", "error", "error_msg", "reason").firstNotNullOfOrNull { key ->
            json.loginText(key).ifBlank { data.loginText(key) }.takeIf { it.isNotBlank() }
        }.orEmpty()
        val verify = AccountWire.requiresVerify(json) || AccountWire.requiresVerify(data) || code == 20028 ||
            message.contains("验证") || message.contains("风控") || message.contains("频繁") ||
            message.contains("captcha", true) || message.contains("verify", true)
        val qrStatus = when {
            data !== json && data.has("status") -> data.optInt("status", -1)
            json.has("status") -> json.optInt("status", -1)
            else -> -1
        }
        val verifyUrl = listOf(data, json).firstNotNullOfOrNull { scope ->
            listOf("verify_url", "verifyUrl", "verify_h5", "captcha_url").firstNotNullOfOrNull { key ->
                scope.loginText(key).takeIf { it.startsWith("https://") && catalogLink(it, true, true) }
            }
        }.orEmpty()
        if (token.isNotBlank() && userId.toLongOrNull().let { it != null && it > 0L } && code == 0 && !verify) {
            data.optString("dfid").takeIf { it.isNotBlank() }?.let { rememberDfid(it) }
            val cookieText = buildString {
                append("token=").append(token)
                append("; userid=").append(userId)
                dfid.takeIf { it.isNotBlank() }?.let { append("; dfid=").append(it) }
            }
            return KugouLoginResult(
                ok = true,
                message = "登录成功",
                userId = userId.toLongOrNull() ?: 0L,
                nickname = data.optString("nickname").ifBlank { "酷狗用户" },
                avatar = data.optString("avatar"),
                cookie = cookieText,
            )
        }
        val reason = when {
            verify || code == 20028 -> "酷狗要求安全验证，请到扫码的酷狗客户端完成验证后重试"
            code in setOf(20018, 51002, 40001) -> "登录已失效，请刷新二维码"
            qrStatus == 0 || qrStatus == 3 || qrStatus == 5 -> "二维码已过期"
            qrStatus == 2 -> "已扫码，请在手机上确认"
            qrStatus == 4 -> "登录信息不完整，请刷新二维码"
            qrStatus == 1 -> "等待扫码"
            message.contains("过期") -> "二维码已过期"
            message.contains("拒绝") -> "已取消授权"
            message.isNotBlank() -> message.take(120)
            else -> "等待扫码"
        }
        return KugouLoginResult(false, reason, verifyUrl = verifyUrl)
    }

    /** Provider writes must bypass the local cache and surface the provider's own answer. */
    suspend fun write(session:String, path:String, params:Map<String,String> = emptyMap()):JSONObject? = withContext(Dispatchers.IO) {
        require(session.isNotBlank())
        val bridge = try { fetch(path,params,device(session),fresh=true,anyStatus=true) }
        catch (e:java.io.IOException) { if (traced(path)) AppLogManager.traceMusicDetail("kg_req $path io="+e.javaClass.simpleName); null }
        catch (_:org.json.JSONException) { null }
        settle(path,bridge,session,params)
    }
    /** 仅当本地桥没有给出有效回答（null、data=String 或登录失效码）且是签到路径时，回退到应用内直连网关。 */
    private fun settle(path:String, bridge:JSONObject?, session:String, params:Map<String,String>):JSONObject? {
        if (youthPath(path) && !youthAnswered(bridge)) {
            AppLogManager.traceMusicDetail("kg_direct_fallback $path")
            direct.ensureDfid(session)
            val fallback = direct.youth(session,path,params)
            if (youthAnswered(fallback)) return fallback
            return bridge ?: fallback
        }
        return bridge
    }
    // ── 播放记录 / 红心回传（概念版接口族，与应用内签到路径完全独立；失败静默返回结果）──

    internal fun hasSession(session: String): Boolean = direct.hasAuth(session)

    suspend fun resolveMixMeta(hash: String, albumId: Long = 0L): Pair<Long, Long> = withContext(Dispatchers.IO) {
        direct.resolveMixMeta(hash, albumId)
    }

    suspend fun reportPlay(session: String, mixSongId: Long, otSec: Long, regular: Boolean = false): KugouGateway.WriteResult =
        withContext(Dispatchers.IO) { direct.reportPlay(session, mixSongId, otSec, regular) }

    suspend fun setFavorite(session: String, liked: Boolean, hash: String, mixSongId: Long, albumId: Long,
        title: String, artist: String, durationMs: Long, regular: Boolean = false): KugouGateway.WriteResult =
        withContext(Dispatchers.IO) { direct.setFavorite(session, liked, hash, mixSongId, albumId, title, artist, durationMs, regular) }

    suspend fun editPlaylist(session: String, listId: Long, add: Boolean, hash: String, mixSongId: Long, albumId: Long,
        title: String, artist: String, durationMs: Long, regular: Boolean = false): KugouGateway.WriteResult =
        withContext(Dispatchers.IO) { direct.editPlaylist(session, listId, add, hash, mixSongId, albumId, title, artist, durationMs, regular) }

    suspend fun createPlaylist(session: String, name: String, isPrivate: Boolean = false, regular: Boolean = false): Pair<KugouGateway.WriteResult, String?> =
        withContext(Dispatchers.IO) { direct.createPlaylist(session, name, isPrivate, regular) }

    suspend fun renamePlaylist(session: String, listId: Long, name: String, tags: String = "", intro: String = "", pic: String = "", regular: Boolean = false): KugouGateway.WriteResult =
        withContext(Dispatchers.IO) { direct.renamePlaylist(session, listId, name, tags, intro, pic, regular) }

    suspend fun deletePlaylist(session: String, listId: Long, collected: Boolean = false, regular: Boolean = false): KugouGateway.WriteResult =
        withContext(Dispatchers.IO) { direct.deletePlaylist(session, listId, collected, regular) }

    suspend fun followArtist(session: String, singerId: Long, follow: Boolean, regular: Boolean = false): KugouGateway.WriteResult =
        withContext(Dispatchers.IO) { direct.followArtist(session, singerId, follow, regular) }

    // Anonymous browsing does not register a device or attach account data.
    internal suspend fun discovery(section: ConceptShelf, offset: Int = 0, remoteId: String = ""): JSONObject? = withContext(Dispatchers.IO) {
        fetch(section.path, section.params(offset, remoteId), "")
    }
    /** Anonymous public read (comments and similar feeds). The server keeps a 120s response cache, so [fresh]
     *  bypasses it and callers always see the current page. Never attaches a session. */
    suspend fun publicRead(path:String, params:Map<String,String> = emptyMap()):JSONObject? = withContext(Dispatchers.IO) {
        try { fetch(path,params,"",fresh=true) } catch (_:java.io.IOException) { null } catch (_:org.json.JSONException) { null }
    }
    // A profile read must preserve I/O errors for retryLoginRead. Never log the request URL.
    suspend fun identity(session:String):JSONObject = withContext(Dispatchers.IO) {
        require(session.isNotBlank())
        // The server sometimes wraps an upstream business answer as HTTP 502 while still returning the profile.
        val json=fetch("/user/detail",emptyMap(),device(session),fresh=true,anyStatus=true) ?: throw ProfileFailure("bridge_response")
        if (!AccountWire.ok(json)) {
            AppLogManager.traceMusicDetail("identity_rejected "+AccountWire.shape(json))
            if (AccountWire.requiresVerify(json) || loginVerifyText(json)) throw ProfileFailure("verify_required")
        }
        json
    }
    suspend fun read(session:String, path:String, params:Map<String,String> = emptyMap()):JSONObject? = withContext(Dispatchers.IO) {
        require(session.isNotBlank())
        // The upstream youth endpoints wrap business answers in HTTP 502/500 while still returning JSON;
        // keep that body so the caller can distinguish "already claimed" from a transport failure.
        val bridge = try {
            fetch(path,params,device(session),fresh=true,anyStatus=path.startsWith("/youth/") || path=="/user/vip/detail")
        }
        catch (e:java.io.IOException) { if (traced(path)) AppLogManager.traceMusicDetail("kg_req $path io="+e.javaClass.simpleName); null }
        catch (e:org.json.JSONException) { null }
        val result = settle(path,bridge,session,params)
        if (path=="/youth/month/vip/record") AppLogManager.traceMusicDetail("month_record result="+AccountWire.receipt(result,null,AccountWire.today()).name)
        result
    }
    // Account reads keep the device identity the provider already knows for this installation.
    private fun device(session:String):String {
        if (!session.contains("dfid=")) deviceDfidOnce() else ensureDfid()
        val current=dfid.trim()
        return if (current.isEmpty() || session.contains("dfid=")) session else "$session; dfid=$current"
    }
    /** The provider may answer with a plain URL, a list, a wrapped object, or only a backup entry. */
    private fun audioUrl(json:JSONObject):String? {
        val d=json.optJSONObject("data") ?: json
        fun text(value:Any?):String? = when (value) {
            is String -> value
            is org.json.JSONArray -> (0 until value.length()).firstNotNullOfOrNull { text(value.opt(it)) }
            is JSONObject -> text(value.opt("url") ?: value.opt("play_url"))
            else -> null
        }
        val candidates=listOf(d.opt("url"),d.opt("play_url"),d.opt("backupUrl"),json.opt("url"))
        return candidates.firstNotNullOfOrNull { raw -> text(raw)?.trim()?.takeIf { it.isNotBlank() }?.let(::mediaUrl) }
    }
    /** Structural check only. Some provider CDN hosts answer over plain HTTP and their certificate does not
     *  cover the host name, so the scheme the provider chose is kept as it is. */
    private fun mediaUrl(raw:String):String? {
        val url=raw.toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.port !in setOf(80,443)) return null
        val host=url.host.lowercase()
        if (!host.contains('.') || host.endsWith(".local") || !host.any(Char::isLetter)) return null
        return url.toString()
    }
    private fun urlKind(json:JSONObject):String {
        val raw=json.opt("url")
        return when (raw) {
            null -> "missing"
            is String -> "string"
            is org.json.JSONArray -> "array["+raw.length()+"]"
            is JSONObject -> "object"
            else -> raw.javaClass.simpleName
        }
    }
    fun publicTrackAudio(hash:String) = direct.publicTrackAudio(hash)

    fun regularAudio(session:String,hash:String,album:String,qualities:List<String>):String? =
        direct.resolveStandardAudio(session,hash,album,qualities)

    fun audio(session:String,hash:String,album:String,quality:String):String? {
        val j=fetch("/song/url",mapOf("hash" to hash,"album_audio_id" to album,"quality" to quality),device(session),fresh=true)
        if (j==null) {
            AppLogManager.traceMusicDetail("audio_no_response")
            throw java.io.IOException("CONCEPT_UNAVAILABLE")
        }
        val d=j.optJSONObject("data") ?: j
        if (!AccountWire.ok(j) || CatalogClient.blocked(j) || CatalogClient.blocked(d) || d.optLong("fileSize",d.optLong("file_size")) in 1 until 200*1024L) {
            val fail=j.optJSONArray("fail_process")?.let { a -> (0 until minOf(a.length(),6)).joinToString(",") { a.optString(it) } }.orEmpty()
            AppLogManager.traceMusicDetail("audio_rejected status=${j.optInt("status",-1)} code=${j.optString("error_code","")} " +
                "priv=${j.optString("priv_status","")} fail=[$fail] error=${j.optString("error","").take(32)} "+AccountWire.shape(j))
            return null
        }
        val resolved=CatalogClient.serviceAudio(j) ?: audioUrl(j)
        if (resolved==null) {
            AppLogManager.traceMusicDetail("audio_unresolved url="+urlKind(j)+" "+AccountWire.shape(j))
            return null
        }
        if (!resolved.startsWith("https://")) {
            AppLogManager.traceMusicDetail("audio_cleartext host="+resolved.toHttpUrlOrNull()?.host.orEmpty())
        }
        return resolved
    }
}
