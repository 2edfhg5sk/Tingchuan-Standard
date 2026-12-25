// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.content.SharedPreferences
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.net.Proxy
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 应用内直连酷狗网关（标准 Android 签名，appid=1005 / clientver=20489）。
 *
 * 概念版签到链路使用的新接口族 `/youth/v1/…` 不在嵌入式本地桥的路由表内，而且必须使用标准
 * Android 签名（lite 签名会被网关返回 51002）。这里在应用进程内完成签名、设备身份生成与
 * 设备注册（dfid），不依赖酷狗概念版 App，也不依赖本地桥是否支持该路由。
 *
 * 只处理签到/会员相关的只读与幂等写入，每天最多由上层发起一次领取；日志只记录路径、HTTP 状态
 * 与响应结构（字段名），绝不记录 token、userid、dfid 或响应内容。
 */
internal class KugouGateway(private val prefs: SharedPreferences) {
    private companion object {
        const val APPID = "1005"
        const val CLIENTVER = "20489"
        const val SALT = btm.m.auraplayer.BuildConfig.KG_SIGN_KEY
        const val UA = "Android15-1070-20489-46-0-ReportPlaySongToServerProtocol-wifi"
        const val GATEWAY = "https://gateway.kugou.com"
        const val REGISTER_URL = "https://userservice.kugou.com/risk/v3/r_register_dev"
        const val PUBLIC_KEY = "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDIAG7QOELSYoIJvTFJhMpe1s/gbjDJX51HBNnEl5HXqTW6lQ7LC8jr9fWZTwusknp+sVGzwd40MwP6U5yDE27M/X1+UR4tvOGOqp94TJtQ1EPnWGWXngpeIW5GxoQGao1rmYWAu6oi1z9XkChrsUdC6DJE5E221wf/4WLFxwAtRQIDAQAB"
        const val KEY_GUID = "kugouDirectGuid"
        const val KEY_MID = "kugouDirectMid"
        const val KEY_DEV = "kugouDirectDev"
        const val KEY_DFID = "kugouDirectDfid"
        // 概念版回传接口族（与签到 1005/20489 不同）：appid 3116、clientver 11440/11621、独立签名盐。
        const val CONCEPT_APPID = "3116"
        const val CONCEPT_CLIENTVER = "11440"
        const val CONCEPT_FM_CLIENTVER = "11621"
        const val CONCEPT_SIGN_KEY = btm.m.auraplayer.BuildConfig.KG_CONCEPT_KEY
        const val CONCEPT_PUBLIC_KEY = "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDECi0Np2UR87scwrvTr72L6oO01rBbbBPriSDFPxr3Z5syug0O24QyQO8bg27+0+4kBzTBTBOZ/WWU0WryL1JSXRTXLgFVxtzIY41Pe7lPOgsfTCn5kZcvKhYKJesKnnJDNr5/abvTGf+rHG3YRwsCHcQ08/q6ifSioBszvb3QiwIDAQAB"
        const val CONCEPT_ANDROID_UA = "Android15-1070-11440-46-0-DiscoveryDRADProtocol-wifi"
        const val CONCEPT_HISTORY_UA = "Android16-1070-11621-130-0-HistoryCloudUploadSongsProtocol"
        const val CONCEPT_BROWSER_UA = "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148"
        val random = SecureRandom()
    }

    private val http: OkHttpClient = CloudHttpClient.api.newBuilder().proxy(Proxy.NO_PROXY)
        .followRedirects(false).retryOnConnectionFailure(false).callTimeout(20, TimeUnit.SECONDS).build()
    @Volatile private var lastRegisterAttempt = 0L
    @Volatile private var lastConceptRegisterAttempt = 0L

    private data class Auth(val token: String, val userId: String)
    private data class Device(val guid: String, val mid: String, val dev: String)

    private fun md5(text: String): String = MessageDigest.getInstance("MD5")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { byte -> String.format(java.util.Locale.US, "%02x", byte) }

    private fun randomText(length: Int): String {
        val chars = ('a'..'z') + ('0'..'9')
        return buildString { repeat(length) { append(chars[random.nextInt(chars.size)]) } }
    }

    private fun device(): Device {
        var guid = prefs.getString(KEY_GUID, "").orEmpty()
        var mid = prefs.getString(KEY_MID, "").orEmpty()
        var dev = prefs.getString(KEY_DEV, "").orEmpty()
        if (guid.isBlank() || mid.isBlank()) {
            guid = md5(UUID.randomUUID().toString())
            mid = BigInteger(guid, 16).toString()
            prefs.edit().putString(KEY_GUID, guid).putString(KEY_MID, mid).apply()
        }
        if (dev.isBlank()) {
            dev = randomText(10).uppercase()
            prefs.edit().putString(KEY_DEV, dev).apply()
        }
        return Device(guid, mid, dev)
    }

    private fun auth(session: String): Auth? {
        val fields = session.split(';').map { it.trim() }.filter { '=' in it }
            .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
        val token = fields["token"].orEmpty()
        val userId = fields["userid"].orEmpty().also { if (it == "null") return null }
        if (token.isBlank() || token == "null" || (userId.toLongOrNull() ?: 0L) <= 0L) return null
        return Auth(token, userId)
    }

    private fun signature(params: Map<String, String>, data: String = "", salt: String = SALT): String {
        val text = buildString {
            append(salt)
            params.keys.sorted().forEach { append(it).append('=').append(params[it]) }
            append(data)
            append(salt)
        }
        return md5(text)
    }

    private fun headers(builder: Request.Builder, dfid: String, clienttime: String, mid: String) {
        builder.header("User-Agent", UA).header("dfid", dfid).header("clienttime", clienttime).header("mid", mid)
            .header("kg-rc", "1").header("kg-thash", "5d816a0").header("kg-rec", "1")
            .header("kg-rf", btm.m.auraplayer.BuildConfig.KG_RF)
    }

    private fun execute(builder: Request.Builder, tag: String): JSONObject? {
        return try {
            http.newCall(builder.build()).execute().use { response ->
                val code = response.code
                val source = response.body?.source()
                if (source == null) {
                    AppLogManager.traceMusicDetail("kg_direct $tag http=$code empty")
                    return@use null
                }
                if (source.request(2L * 1024 * 1024 + 1)) {
                    AppLogManager.traceMusicDetail("kg_direct $tag http=$code oversize")
                    return@use null
                }
                val text = source.readUtf8()
                val json = try { JSONObject(text) } catch (_: org.json.JSONException) { null }
                val parsed = json?.let { parseStringData(it) }
                AppLogManager.traceMusicDetail("kg_direct $tag http=$code " +
                    (if (parsed != null) AccountWire.shape(parsed) + safeCodes(parsed) else "non_json len=${text.length}"))
                parsed
            }
        } catch (e: java.io.IOException) {
            AppLogManager.traceMusicDetail("kg_direct $tag io=" + e.javaClass.simpleName)
            null
        }
    }

    /** 安全诊断：只记录数字业务码（error_code/status/code/errcode），绝不记录 token/内容。 */
    private fun safeCodes(json: JSONObject): String {
        val codes = listOf("error_code", "errcode", "err_code", "errCode", "status", "code")
            .filter { json.has(it) }.joinToString(",") { "$it=${json.optInt(it, 0)}" }
        return if (codes.isEmpty()) "" else " codes{$codes}"
    }

    /** 部分账号的网关会把 `data` 作为 JSON 字符串返回；解析成对象继续使用，解析失败保持原样（UNKNOWN）。 */
    private fun parseStringData(json: JSONObject): JSONObject {
        val raw = json.opt("data") as? String ?: return json
        val trimmed = raw.trim()
        if (trimmed.length < 2 || trimmed.length > 512 * 1024) return json
        val nested = try {
            when (trimmed.first()) {
                '{' -> JSONObject(trimmed)
                '[' -> JSONObject().put("list", org.json.JSONArray(trimmed))
                else -> null
            }
        } catch (_: org.json.JSONException) { null } ?: return json
        val copy = JSONObject(json.toString())
        copy.put("data", nested)
        return copy
    }

    private fun call(method: String, url: String, params: Map<String, String>, tag: String, dfid: String, mid: String, clienttime: String): JSONObject? {
        val builderUrl = url.toHttpUrl().newBuilder()
        params.forEach { (key, value) -> builderUrl.addQueryParameter(key, value) }
        val builder = Request.Builder().url(builderUrl.build())
        headers(builder, dfid, clienttime, mid)
        if (method == "POST") builder.post("".toRequestBody("application/x-www-form-urlencoded".toMediaType())) else builder.get()
        return execute(builder, tag)
    }

    /**
     * 映射本地签到逻辑使用的路径到酷狗新接口族：
     * - `/youth/month/vip/record` → `GET /youth/v1/activity/get_month_vip_record?latest_limit=100`
     * - `/youth/day/vip` → `POST /youth/v1/recharge/receive_vip_listen_song?source_id=90139&receive_day=...`
     * - `/youth/day/vip/upgrade` → `POST /youth/v1/listen_song/upgrade_vip_reward?kugouid=...&ad_type=1`
     * 返回 null 表示认证信息不完整或网络/解析失败；调用方按“没有拿到平台回答”处理。
     */
    fun youth(session: String, path: String, args: Map<String, String> = emptyMap()): JSONObject? {
        val auth = auth(session) ?: return null
        val device = device()
        val dfid = prefs.getString(KEY_DFID, "").orEmpty().ifBlank { "-" }
        val t = (System.currentTimeMillis() / 1000).toString()
        val params = linkedMapOf(
            "dfid" to dfid, "mid" to device.mid, "uuid" to "-",
            "appid" to APPID, "clientver" to CLIENTVER, "clienttime" to t,
            "token" to auth.token, "userid" to auth.userId,
        )
        return when (path) {
            "/youth/month/vip/record" -> {
                params["latest_limit"] = "100"
                params["signature"] = signature(params)
                call("GET", "$GATEWAY/youth/v1/activity/get_month_vip_record", params, "month_record", dfid, device.mid, t)
            }
            "/youth/day/vip" -> {
                params["source_id"] = "90139"
                args["receive_day"]?.trim()?.takeIf { it.isNotEmpty() }?.let { params["receive_day"] = it }
                params["signature"] = signature(params)
                call("POST", "$GATEWAY/youth/v1/recharge/receive_vip_listen_song", params, "day_vip", dfid, device.mid, t)
            }
            "/youth/day/vip/upgrade" -> {
                params["kugouid"] = auth.userId
                params["ad_type"] = "1"
                params["signature"] = signature(params)
                call("POST", "$GATEWAY/youth/v1/listen_song/upgrade_vip_reward", params, "upgrade_vip", dfid, device.mid, t)
            }
            else -> null
        }
    }

    // ── 播放记录 / 收藏回传（对齐 Sollin 酷狗插件 1.11.1 的概念版接口族）──

    internal data class WriteResult(val ok: Boolean, val expired: Boolean = false, val message: String = "", val code: Int = 0)

    /** auth(session) 已校验 token/userid；供上层判断是否有可用登录态。 */
    fun hasAuth(session: String): Boolean = auth(session) != null

    private fun responseJson(response: okhttp3.Response, tag: String): JSONObject? {
        val code = response.code
        val source = response.body?.source() ?: run {
            AppLogManager.traceMusicDetail("kg_write $tag http=$code empty")
            return null
        }
        if (source.request(2L * 1024 * 1024 + 1)) {
            AppLogManager.traceMusicDetail("kg_write $tag http=$code oversize")
            return null
        }
        val text = source.readUtf8()
        val json = try { JSONObject(text) } catch (_: org.json.JSONException) { null }
        val parsed = json?.let { parseStringData(it) }
        AppLogManager.traceMusicDetail("kg_write $tag http=$code " +
            (if (parsed != null) safeCodes(parsed) else "non_json len=${text.length}"))
        return parsed
    }

    /** 发送请求并返回（HTTP 状态码, 解析后的 JSON）。 */
    private fun send(builder: Request.Builder, tag: String): Pair<Int, JSONObject?> = try {
        http.newCall(builder.build()).execute().use { response ->
            response.code to responseJson(response, tag)
        }
    } catch (e: java.io.IOException) {
        AppLogManager.traceMusicDetail("kg_write $tag io=" + e.javaClass.simpleName)
        0 to null
    }

    /** 对齐插件 checkKgWriteResponse：HTTP 2xx（或未记录）、status==1（若存在）、error_code/errcode 为 0 才算成功。 */
    private fun writeVerdict(httpCode: Int, json: JSONObject?, fallback: String): WriteResult {
        if (json == null) {
            val okHttp = httpCode in 200..299
            return WriteResult(false, httpCode == 401,
                if (okHttp) "$fallback（返回为空）" else "$fallback（HTTP $httpCode）", httpCode)
        }
        val hasStatus = json.has("status") && !json.isNull("status")
        val status = if (hasStatus) json.optInt("status", -1) else -1
        val errorCode = json.optInt("error_code", 0)
        val errcode = json.optInt("errcode", 0)
        val code = if (errorCode != 0) errorCode else errcode
        val ok = (httpCode == 0 || httpCode in 200..299) && (!hasStatus || status == 1) && errorCode == 0 && errcode == 0
        val msg = listOf("error", "errmsg", "msg").firstNotNullOfOrNull { json.optString(it).takeIf { v -> v.isNotBlank() && v != "null" } }.orEmpty()
        val expired = !ok && (code in setOf(20010, 20018, 20019, 20020) ||
            Regex("token|登录.*失效|登录.*过期|未登录", RegexOption.IGNORE_CASE).containsMatchIn(msg))
        val message = msg.ifBlank {
            if (code != 0) "$fallback（错误码 $code）" else "$fallback（status=$status）"
        }
        return WriteResult(ok, expired, message, code)
    }

    private fun buildKgCookie(auth: Auth, device: Device, dfid: String): String = buildString {
        append("KugooID=").append(auth.userId).append("; userid=").append(auth.userId)
        append("; t=").append(auth.token).append("; token=").append(auth.token)
        if (dfid.isNotBlank() && dfid != "-") append("; dfid=").append(dfid)
        if (device.mid.isNotBlank()) append("; mid=").append(device.mid)
    }

    private fun currentDfid(): String = prefs.getString(KEY_DFID, "").orEmpty().ifBlank { "-" }

    /**
     * 概念版签名请求（插件 conceptRequest）：query 带 appid=3116/clientver/signature，
     * 签名 = md5(盐 + 按键排序的 k=v 串接 + body + 盐)。
     */
    private fun conceptRequest(method: String, url: String, auth: Auth, device: Device, dfid: String,
        extraParams: Map<String, String>, bodyStr: String, extraHeaders: Map<String, String>, tag: String,
        clientver: String = CONCEPT_CLIENTVER): Pair<Int, JSONObject?> {
        val t = (System.currentTimeMillis() / 1000).toString()
        val params = linkedMapOf(
            "appid" to CONCEPT_APPID, "clientver" to clientver, "uuid" to "-", "clienttime" to t,
            "mid" to device.mid, "dfid" to dfid, "userid" to auth.userId, "token" to auth.token,
        )
        params.putAll(extraParams)
        params["signature"] = signature(params, bodyStr, CONCEPT_SIGN_KEY)
        val builderUrl = url.toHttpUrl().newBuilder()
        params.forEach { (k, v) -> builderUrl.addQueryParameter(k, v) }
        val builder = Request.Builder().url(builderUrl.build())
            .header("User-Agent", CONCEPT_ANDROID_UA)
            .header("mid", device.mid).header("dfid", dfid)
            .header("Cookie", "userid=${auth.userId}; token=${auth.token}; KUGOU_API_MID=${device.mid}; dfid=$dfid")
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }
        if (bodyStr.isNotEmpty()) {
            if (!extraHeaders.containsKey("Content-Type")) builder.header("Content-Type", "application/json")
            builder.post(bodyStr.toRequestBody("application/json".toMediaType()))
        } else if (method == "POST") {
            builder.post("".toRequestBody("application/json".toMediaType()))
        } else {
            builder.get()
        }
        return send(builder, tag)
    }

    /** 标准 Android 签名 POST（插件 kgSignedPost：appid 1005 / clientver 20489 / SALT）。 */
    private fun kgSignedPost(baseUrl: String, device: Device, dfid: String, auth: Auth, bodyStr: String,
        extraParams: Map<String, String>, extraHeaders: Map<String, String>, tag: String): Pair<Int, JSONObject?> {
        val t = (System.currentTimeMillis() / 1000).toString()
        val params = linkedMapOf(
            "dfid" to dfid, "mid" to device.mid, "uuid" to "-",
            "appid" to APPID, "clientver" to CLIENTVER, "clienttime" to t,
        )
        params.putAll(extraParams)
        params["signature"] = signature(params, bodyStr)
        val builderUrl = baseUrl.toHttpUrl().newBuilder()
        params.forEach { (k, v) -> builderUrl.addQueryParameter(k, v) }
        val builder = Request.Builder().url(builderUrl.build())
            .header("User-Agent", UA).header("dfid", dfid).header("mid", device.mid)
            .header("clienttime", t).header("kg-rc", "1").header("kg-thash", "5d816a0")
            .header("kg-rec", "1").header("kg-rf", btm.m.auraplayer.BuildConfig.KG_RF)
            .header("Cookie", "mid=${device.mid}")
            .header("Content-Type", "application/json")
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }
        builder.post(bodyStr.toRequestBody("application/json".toMediaType()))
        return send(builder, tag)
    }

    /** 解析酷狗曲目元数据：hash → (mixSongId, albumId)，带内存缓存；用于冷启动恢复或缺少 MixSongID 时补齐。 */
    private val mixMetaCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Long>>()

    fun resolveMixMeta(hash: String, albumId: Long = 0L): Pair<Long, Long> {
        val clean = hash.trim().uppercase()
        if (!Regex("[0-9A-F]{32}").matches(clean)) return 0L to albumId
        mixMetaCache[clean]?.let { cached -> if (cached.first > 0L) return cached.first to (if (albumId > 0L) albumId else cached.second) }
        var mix = 0L
        var album = albumId
        try {
            val body = JSONObject().apply {
                put("area_code", "1"); put("show_privilege", 1); put("show_album_info", "1"); put("is_publish", "")
                put("appid", 1005); put("clientver", 11451); put("mid", "1"); put("dfid", "-")
                put("clienttime", System.currentTimeMillis()); put("key", SALT)
                put("fields", "album_info,author_name,audio_info,ori_audio_name,base,songname")
                put("data", JSONArray().put(JSONObject().put("hash", clean)))
            }
            val builder = Request.Builder().url("$GATEWAY/v2/album_audio/audio")
                .header("Content-Type", "application/json")
                .header("KG-THash", "13a3164").header("KG-RC", "1").header("KG-Fake", "0").header("KG-RF", "00869891")
                .header("User-Agent", "Android712-AndroidPhone-11451-376-0-FeeCacheUpdate-wifi")
                .header("x-router", "kmr.service.kugou.com")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
            val (_, json) = send(builder, "mix_meta")
            val rows = json?.optJSONArray("data")
            val first = when (val row0 = rows?.opt(0)) {
                is JSONArray -> row0.optJSONObject(0)
                is JSONObject -> row0
                else -> null
            }
            if (first != null) {
                val ai = first.optJSONObject("audio_info")
                val base = first.optJSONObject("base")
                val al = first.optJSONObject("album_info")
                mix = listOf(
                    base?.optLong("album_audio_id", 0L) ?: 0L,
                    first.optLong("album_audio_id", 0L),
                    ai?.optLong("audio_group_id", 0L) ?: 0L,
                    ai?.optLong("audio_id", 0L) ?: 0L,
                ).firstOrNull { it > 0L } ?: 0L
                if (album <= 0L) album = listOf(al?.optLong("album_id", 0L) ?: 0L, base?.optLong("album_id", 0L) ?: 0L)
                    .firstOrNull { it > 0L } ?: 0L
            }
        } catch (e: Exception) {
            AppLogManager.traceMusicDetail("kg_write mix_meta fail=" + e.javaClass.simpleName)
        }
        if (mix <= 0L) {
            runCatching {
                val builder = Request.Builder()
                    .url("https://m.kugou.com/app/i/getSongInfo.php?cmd=playInfo&hash=$clean")
                    .header("User-Agent", CONCEPT_BROWSER_UA).get()
                val (_, json) = send(builder, "song_info")
                if (json != null) {
                    mix = listOf(json.optLong("album_audio_id", 0L), json.optLong("mixsongid", 0L), json.optLong("audio_id", 0L))
                        .firstOrNull { it > 0L } ?: 0L
                    if (album <= 0L) album = listOf(json.optLong("albumid", 0L), json.optLong("album_id", 0L))
                        .firstOrNull { it > 0L } ?: 0L
                }
            }
        }
        if (mix > 0L || album > 0L) mixMetaCache[clean] = mix to album
        return mix to album
    }

    /**
     * 概念版设备注册（/risk/v2/r_register_dev，concept appid/clientver）：获取真实 dfid。
     * 播放历史上报与收藏都需要真实 dfid；占位 "-" 可能导致云端接受收藏但拒绝历史上报。
     */
    private fun ensureConceptDfid(session: String): String {
        prefs.getString(KEY_DFID, "").orEmpty().trim().takeIf { it.isNotBlank() }?.let { return it }
        // Share a device id already issued for this install (e.g. from the Concept login
        // bridge) before attempting another registration, so reads and cloud writes keep
        // using one stable device identity.
        prefs.getString("kugouDfid", "").orEmpty().trim().takeIf { it.isNotBlank() && it != "null" }?.let {
            prefs.edit().putString(KEY_DFID, it).apply()
            return it
        }
        val auth = auth(session) ?: return "-"
        val now = System.currentTimeMillis()
        if (now - lastConceptRegisterAttempt in 0 until 30_000L) return "-"
        lastConceptRegisterAttempt = now
        return try {
            val device = device()
            val password = randomAlphaNum(6).lowercase()
            val guid = randomAlphaNum(32).lowercase()
            val devInfo = JSONObject().apply {
                put("availableRamSize", 4983533568L); put("availableRomSize", 48114719L); put("availableSDSize", 48114717L)
                put("basebandVer", ""); put("batteryLevel", 100); put("batteryStatus", 3)
                put("brand", "Redmi"); put("buildSerial", "unknown"); put("device", "marble")
                put("imei", guid); put("imsi", ""); put("manufacturer", "Xiaomi"); put("uuid", guid)
                put("accelerometer", false); put("gyroscope", false)
            }
            val digest = md5(password)
            val aesKey = digest.substring(0, 16)
            val aesIv = digest.substring(16, 32)
            val bodyB64 = Base64.getEncoder().encodeToString(
                aesCbcEncrypt(devInfo.toString().toByteArray(Charsets.UTF_8), aesKey, aesIv)
            )
            val portrait = JSONObject().apply {
                put("aes", password); put("uid", auth.userId.toLongOrNull() ?: 0L); put("token", auth.token)
            }.toString()
            val p = rsaPkcs1Hex(portrait, CONCEPT_PUBLIC_KEY)
            val t = (System.currentTimeMillis() / 1000).toString()
            val params = linkedMapOf(
                "appid" to CONCEPT_APPID, "clientver" to CONCEPT_CLIENTVER, "uuid" to "-",
                "clienttime" to t, "mid" to device.mid, "dfid" to "-",
                "userid" to auth.userId, "token" to auth.token,
                "part" to "1", "platid" to "1", "p" to p,
            )
            params["signature"] = signature(params, bodyB64, CONCEPT_SIGN_KEY)
            val url = "https://userservice.kugou.com/risk/v2/r_register_dev".toHttpUrl().newBuilder().apply {
                params.forEach { (k, v) -> addQueryParameter(k, v) }
            }.build()
            val request = Request.Builder().url(url)
                .header("User-Agent", CONCEPT_ANDROID_UA)
                .header("mid", device.mid).header("dfid", "-")
                .header("Cookie", buildKgCookie(auth, device, "-"))
                .header("x-router", "userservice.kugou.com")
                .header("Content-Type", "application/json")
                .post(bodyB64.toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(request).execute().use { response ->
                val raw = response.body?.bytes() ?: return@use "-"
                var json = runCatching { JSONObject(String(raw, Charsets.UTF_8)) }.getOrNull()
                if (json == null) {
                    val dec = aesCbcDecrypt(raw, aesKey, aesIv)?.toString(Charsets.UTF_8)
                    if (dec != null) json = runCatching { JSONObject(dec) }.getOrNull()
                }
                if (json == null) {
                    val b64 = runCatching { Base64.getDecoder().decode(String(raw, Charsets.UTF_8).trim()) }.getOrNull()
                    if (b64 != null) {
                        val dec = aesCbcDecrypt(b64, aesKey, aesIv)?.toString(Charsets.UTF_8)
                        if (dec != null) json = runCatching { JSONObject(dec) }.getOrNull()
                    }
                }
                val dfid = json?.optJSONObject("data")?.optString("dfid").orEmpty().trim()
                AppLogManager.traceMusicDetail("kg_register_v2 http=${response.code} ok=${dfid.isNotBlank()}")
                if (dfid.isNotBlank()) {
                    prefs.edit().putString(KEY_DFID, dfid).apply()
                    dfid
                } else "-"
            }
        } catch (e: Exception) {
            AppLogManager.traceMusicDetail("kg_register_v2 fail=" + e.javaClass.simpleName)
            "-"
        }
    }

    /**
     * 听歌历史回传：主 /playhistory/youth/v1/upload_songs（概念版协议），备 /playhistory/v1/upload_songs（appid=1005）。
     * 不抛出异常；失败返回 WriteResult。限频由调用方负责（与签到完全独立）。
     */
    fun reportPlay(session: String, mixSongId: Long, otSec: Long, regular: Boolean = false): WriteResult {
        val auth = auth(session) ?: return WriteResult(false, true, "LOGIN_REQUIRED")
        if (mixSongId <= 0L) return WriteResult(false, false, "MISSING_MIXSONGID")
        val device = device()
        val dfid = if (regular) ensureStandardDfid(session) else ensureConceptDfid(session)
        val nowSec = if (otSec > 0L) otSec else System.currentTimeMillis() / 1000L
        fun youthRequest(): WriteResult {
            val youthBody = JSONObject().apply {
                put("songs", JSONArray().put(JSONObject().apply {
                    put("mxid", mixSongId); put("ot", nowSec); put("pc", 1); put("op", 1)
                }))
                put("userid", auth.userId.toLongOrNull() ?: 0L)
                put("token", auth.token)
                put("type", 1)
            }.toString()
            val t = (System.currentTimeMillis() / 1000).toString()
            val youthQuery = linkedMapOf(
                "dfid" to dfid, "appid" to CONCEPT_APPID, "mid" to device.mid,
                "clientver" to CONCEPT_FM_CLIENTVER, "clienttime" to t, "uuid" to "-",
            )
            youthQuery["signature"] = signature(youthQuery, youthBody, CONCEPT_SIGN_KEY)
            val builderUrl = "$GATEWAY/playhistory/youth/v1/upload_songs".toHttpUrl().newBuilder()
            youthQuery.forEach { (k, v) -> builderUrl.addQueryParameter(k, v) }
            val (code, json) = send(Request.Builder().url(builderUrl.build())
                .header("User-Agent", CONCEPT_HISTORY_UA)
                .header("Content-Type", "application/json; charset=utf-8")
                .header("mid", device.mid).header("dfid", dfid)
                .header("Cookie", buildKgCookie(auth, device, dfid))
                .post(youthBody.toRequestBody("application/json".toMediaType())), "history_youth")
            return writeVerdict(code, json, "酷狗听歌历史回传失败")
        }
        fun standard(): WriteResult {
            val body = JSONObject().apply {
                put("songs", JSONArray().put(JSONObject().apply {
                    put("mxid", mixSongId); put("op", 1); put("ot", nowSec); put("pc", 1)
                }))
                put("token", auth.token)
                put("userid", auth.userId.toLongOrNull() ?: 0L)
            }.toString()
            val (fbCode, fbJson) = kgSignedPost(
                "$GATEWAY/playhistory/v1/upload_songs", device, dfid, auth, body,
                mapOf("plat" to "3", "userid" to auth.userId, "token" to auth.token),
                mapOf("Cookie" to buildKgCookie(auth, device, dfid)), "history_std",
            )
            return writeVerdict(fbCode, fbJson, "酷狗听歌历史回传失败")
        }
        val primary = youthRequest()
        if (primary.ok || primary.expired) return primary
        val fb = standard()
        return if (fb.ok || fb.expired) fb else primary
    }

    /**
     * 读取账号歌单列表。概念版 token 走标准 appid=1005 的 v7/get_all_list 会被拒绝
     * （error_code=20017），因此先用概念版签名（与 add_song/create 同一会话），失败再回退标准签名。
     */
    private fun playlistListJson(auth: Auth, device: Device, dfid: String, tag: String, regular: Boolean = false): JSONObject? {
        val body = JSONObject().apply {
            put("userid", auth.userId); put("token", auth.token); put("total_ver", 979)
            put("type", 2); put("page", 1); put("pagesize", 100)
        }.toString()
        val ts = (System.currentTimeMillis() / 1000).toString()
        val xrouter = mapOf("x-router" to "cloudlist.service.kugou.com")
        fun standard(): JSONObject? {
            val (fc, fj) = kgSignedPost("$GATEWAY/v7/get_all_list", device, dfid, auth, body,
                mapOf("plat" to "1", "userid" to auth.userId, "token" to auth.token),
                xrouter + mapOf("Cookie" to buildKgCookie(auth, device, dfid)), tag + "_std")
            return if (writeVerdict(fc, fj, "").ok) fj else null
        }
        fun concept(): JSONObject? {
            val (cc, cj) = conceptRequest("POST", "$GATEWAY/v7/get_all_list", auth, device, dfid,
                mapOf("last_time" to ts, "last_area" to "gztx", "userid" to auth.userId, "token" to auth.token),
                body, xrouter, tag + "_c")
            return if (writeVerdict(cc, cj, "").ok) cj else cj
        }
        val a = concept(); if (a != null) return a
        return standard()
    }

    private fun playlistInfo(json: JSONObject?): JSONArray? {
        val data = json?.optJSONObject("data") ?: return null
        return data.optJSONArray("info") ?: data.optJSONArray("list") ?: data.optJSONArray("lists")
    }

    /** 解析账号「我喜欢」歌单的 listid（is_def=2，缺省 2）与列表版本。 */
    private fun favoriteList(auth: Auth, device: Device, dfid: String, regular: Boolean = false): Pair<Long, Long> {
        val json = playlistListJson(auth, device, dfid, "fav_list", regular)
        val info = playlistInfo(json) ?: return 2L to 0L
        var favId = 2L
        var favVer = 0L
        for (i in 0 until info.length()) {
            val item = info.optJSONObject(i) ?: continue
            val listId = item.optLong("listid", 0L)
            if (listId <= 0L) continue
            if (item.optInt("is_def", 0) == 2) {
                favId = listId
                favVer = item.optLong("list_ver", 0L)
                break
            }
        }
        return favId to favVer
    }

    private fun privatePlaylistTracks(auth: Auth, device: Device, dfid: String, listId: Long, page: Int, regular: Boolean = false): Pair<JSONArray, Long> {
        val body = JSONObject().apply {
            put("listid", listId.toString()); put("page", page); put("pagesize", 200)
            put("area_code", 1); put("show_relate_goods", 0); put("allplatform", 1); put("show_cover", 1); put("type", 0)
            put("userid", auth.userId.toLongOrNull() ?: 0L); put("token", auth.token)
        }.toString()
        fun concept(): JSONObject? {
            val (_, json) = conceptRequest("POST", "$GATEWAY/v4/get_list_all_file", auth, device, dfid,
                mapOf("listid" to listId.toString(), "page" to page.toString(), "pagesize" to "200"), body,
                mapOf("x-router" to "cloudlist.service.kugou.com"), "fav_tracks")
            return json
        }
        fun standard(): JSONObject? {
            val (_, json) = kgSignedPost("$GATEWAY/v4/get_list_all_file_v3", device, dfid, auth, body,
                mapOf("listid" to listId.toString(), "page" to page.toString(), "pagesize" to "200",
                    "userid" to auth.userId, "token" to auth.token),
                mapOf("x-router" to "cloudlist.service.kugou.com", "Cookie" to buildKgCookie(auth, device, dfid)), "fav_tracks_std")
            return json
        }
        val json = concept() ?: standard()
        val data = json?.optJSONObject("data") ?: return JSONArray() to 0L
        val rows = data.optJSONArray("songs") ?: data.optJSONArray("info") ?: JSONArray()
        return rows to data.optLong("list_ver", 0L)
    }

    /**
     * 红心回传：加 → cloudlist.service/v6/add_song；删 → 先取「我喜欢」曲目匹配 hash/mixsongid 得到 fileid，再 v4/delete_songs。
     * 主概念版签名，失败且非登录失效时用标准 Android 签名重试。
     */
    fun setFavorite(session: String, liked: Boolean, hash: String, mixSongId: Long, albumId: Long,
        title: String, artist: String, durationMs: Long, regular: Boolean = false): WriteResult {
        val auth = auth(session) ?: return WriteResult(false, true, "LOGIN_REQUIRED")
        val device = device()
        val dfid = if (regular) ensureStandardDfid(session) else ensureConceptDfid(session)
        val cleanHash = hash.trim().uppercase()
        val (favId, favVer) = favoriteList(auth, device, dfid, regular)
        val ts = (System.currentTimeMillis() / 1000).toString()
        fun addStandard(): WriteResult {
            val body = JSONObject().apply {
                put("userid", auth.userId.toLongOrNull() ?: 0L); put("token", auth.token)
                put("listid", favId); put("list_ver", 0); put("type", 0); put("slow_upload", 1); put("scene", "false;null")
                put("data", JSONArray().put(JSONObject().apply {
                    put("number", 1); put("name", (if (artist.isNotBlank()) "$artist - " else "") + title)
                    put("hash", cleanHash); put("size", 0); put("sort", 0); put("timelen", durationMs.coerceAtLeast(0L))
                    put("bitrate", 0); put("album_id", albumId); put("mixsongid", mixSongId)
                }))
            }.toString()
            val (fc, fj) = kgSignedPost("$GATEWAY/cloudlist.service/v6/add_song", device, dfid, auth, body,
                mapOf("last_time" to ts, "last_area" to "gztx", "userid" to auth.userId, "token" to auth.token),
                mapOf("Cookie" to buildKgCookie(auth, device, dfid)), "fav_add_std")
            return writeVerdict(fc, fj, "酷狗收藏歌曲失败")
        }
        fun addConcept(): WriteResult {
            val body = JSONObject().apply {
                put("userid", auth.userId.toLongOrNull() ?: 0L); put("token", auth.token)
                put("listid", favId); put("list_ver", 0); put("type", 0); put("slow_upload", 1); put("scene", "false;null")
                put("data", JSONArray().put(JSONObject().apply {
                    put("number", 1); put("name", (if (artist.isNotBlank()) "$artist - " else "") + title)
                    put("hash", cleanHash); put("size", 0); put("sort", 0); put("timelen", durationMs.coerceAtLeast(0L))
                    put("bitrate", 0); put("album_id", albumId); put("mixsongid", mixSongId)
                }))
            }.toString()
            val (pc, pj) = conceptRequest("POST", "$GATEWAY/cloudlist.service/v6/add_song", auth, device, dfid,
                mapOf("last_time" to ts, "last_area" to "gztx"), body, emptyMap(), "fav_add")
            return writeVerdict(pc, pj, "酷狗收藏歌曲失败")
        }
        if (liked) {
            val c = addConcept(); if (c.ok || c.expired) return c
            val a = addStandard(); return if (a.ok || a.expired) a else c
        }
        val (rows, listVer) = privatePlaylistTracks(auth, device, dfid, favId, 1, regular)
        val fileIds = ArrayList<Long>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val rowHash = row.optString("hash").uppercase()
            val rowMix = row.optLong("mixsongid", row.optLong("album_audio_id", 0L))
            val hit = (cleanHash.isNotEmpty() && rowHash == cleanHash) || (mixSongId > 0L && rowMix == mixSongId)
            if (hit) row.optLong("fileid", 0L).takeIf { it > 0L }?.let { fileIds.add(it) }
        }
        if (fileIds.isEmpty()) return WriteResult(true)
        val body = JSONObject().apply {
            put("listid", favId); put("userid", auth.userId.toLongOrNull() ?: 0L); put("token", auth.token)
            put("type", 0); put("list_ver", if (listVer > 0L) listVer else favVer)
            put("data", JSONArray().apply { fileIds.forEach { put(JSONObject().put("fileid", it)) } })
        }.toString()
        fun delStandard(): WriteResult {
            val (fc, fj) = kgSignedPost("$GATEWAY/v4/delete_songs", device, dfid, auth, body,
                mapOf("userid" to auth.userId, "token" to auth.token),
                mapOf("x-router" to "cloudlist.service.kugou.com", "Cookie" to buildKgCookie(auth, device, dfid)), "fav_del_std")
            return writeVerdict(fc, fj, "酷狗取消收藏失败")
        }
        fun delConcept(): WriteResult {
            val (pc, pj) = conceptRequest("POST", "$GATEWAY/v4/delete_songs", auth, device, dfid, emptyMap(), body,
                mapOf("x-router" to "cloudlist.service.kugou.com"), "fav_del")
            return writeVerdict(pc, pj, "酷狗取消收藏失败")
        }
        val c = delConcept(); if (c.ok || c.expired) return c
        val a = delStandard(); return if (a.ok || a.expired) a else c
    }

    /** 读取账号自建歌单的当前 list_ver（v7/get_all_list 返回的 info 列表）。 */
    private fun playlistVersion(auth: Auth, device: Device, dfid: String, listId: Long, regular: Boolean = false): Long? {
        val json = playlistListJson(auth, device, dfid, "pl_ver", regular)
        val info = playlistInfo(json) ?: return null
        for (i in 0 until info.length()) {
            val item = info.optJSONObject(i) ?: continue
            if (item.optLong("listid", 0L) == listId) return item.optLong("list_ver", 0L)
        }
        return null
    }

    /**
     * 歌单加/删歌（自建歌单）：复用红心回传已验证的 gateway 协议，只是把 listid 换成目标歌单。
     * 加歌 → cloudlist.service/v6/add_song；删歌 → 翻页按 hash/mixsongid 查 fileid 后 v4/delete_songs。
     */
    fun editPlaylist(session: String, listId: Long, add: Boolean, hash: String, mixSongId: Long, albumId: Long,
        title: String, artist: String, durationMs: Long, regular: Boolean = false): WriteResult {
        if (listId <= 0L) return WriteResult(false, false, "PLAYLIST_ID_REQUIRED")
        val auth = auth(session) ?: return WriteResult(false, true, "LOGIN_REQUIRED")
        val device = device()
        val dfid = if (regular) ensureStandardDfid(session) else ensureConceptDfid(session)
        val cleanHash = hash.trim().uppercase()
        val listVer = playlistVersion(auth, device, dfid, listId, regular) ?: 0L
        val ts = (System.currentTimeMillis() / 1000).toString()
        if (add) {
            val body = JSONObject().apply {
                put("userid", auth.userId.toLongOrNull() ?: 0L); put("token", auth.token)
                put("listid", listId); put("list_ver", listVer); put("type", 0); put("slow_upload", 1); put("scene", "false;null")
                put("data", JSONArray().put(JSONObject().apply {
                    put("number", 1); put("name", (if (artist.isNotBlank()) "$artist - " else "") + title)
                    put("hash", cleanHash); put("size", 0); put("sort", 0); put("timelen", durationMs.coerceAtLeast(0L))
                    put("bitrate", 0); put("album_id", albumId); put("mixsongid", mixSongId)
                }))
            }.toString()
            fun addStandard(): WriteResult {
                val (fc, fj) = kgSignedPost("$GATEWAY/cloudlist.service/v6/add_song", device, dfid, auth, body,
                    mapOf("last_time" to ts, "last_area" to "gztx", "userid" to auth.userId, "token" to auth.token),
                    mapOf("Cookie" to buildKgCookie(auth, device, dfid)), "pl_add_std")
                return writeVerdict(fc, fj, "酷狗歌单添加歌曲失败")
            }
            fun addConcept(): WriteResult {
                val (pc, pj) = conceptRequest("POST", "$GATEWAY/cloudlist.service/v6/add_song", auth, device, dfid,
                    mapOf("last_time" to ts, "last_area" to "gztx"), body, emptyMap(), "pl_add")
                return writeVerdict(pc, pj, "酷狗歌单添加歌曲失败")
            }
            val c = addConcept(); if (c.ok || c.expired) return c
            val a = addStandard(); return if (a.ok || a.expired) a else c
        }
        val fileIds = ArrayList<Long>()
        var ver = listVer
        for (page in 1..10) {
            val (rows, pageVer) = privatePlaylistTracks(auth, device, dfid, listId, page, regular)
            if (pageVer > 0L) ver = pageVer
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val rowHash = row.optString("hash").uppercase()
                val rowMix = row.optLong("mixsongid", row.optLong("album_audio_id", 0L))
                val hit = (cleanHash.isNotEmpty() && rowHash == cleanHash) || (mixSongId > 0L && rowMix == mixSongId)
                if (hit) row.optLong("fileid", 0L).takeIf { it > 0L }?.let { fileIds.add(it) }
            }
            if (rows.length() < 200 || fileIds.isNotEmpty()) break
        }
        if (fileIds.isEmpty()) return WriteResult(true)
        val body = JSONObject().apply {
            put("listid", listId); put("userid", auth.userId.toLongOrNull() ?: 0L); put("token", auth.token)
            put("type", 0); put("list_ver", ver)
            put("data", JSONArray().apply { fileIds.forEach { put(JSONObject().put("fileid", it)) } })
        }.toString()
        fun delStandard(): WriteResult {
            val (fc, fj) = kgSignedPost("$GATEWAY/v4/delete_songs", device, dfid, auth, body,
                mapOf("userid" to auth.userId, "token" to auth.token),
                mapOf("x-router" to "cloudlist.service.kugou.com", "Cookie" to buildKgCookie(auth, device, dfid)), "pl_del_std")
            return writeVerdict(fc, fj, "酷狗歌单移除歌曲失败")
        }
        fun delConcept(): WriteResult {
            val (pc, pj) = conceptRequest("POST", "$GATEWAY/v4/delete_songs", auth, device, dfid, emptyMap(), body,
                mapOf("x-router" to "cloudlist.service.kugou.com"), "pl_del")
            return writeVerdict(pc, pj, "酷狗歌单移除歌曲失败")
        }
        val c = delConcept(); if (c.ok || c.expired) return c
        val a = delStandard(); return if (a.ok || a.expired) a else c
    }

    // ── 云歌单加密协议（playlist_update / playlist_del / createCloudRequest 对齐 KuGouMusicApi）──

    private fun randomAlphaNum(len: Int): String {
        val chars = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        return buildString { repeat(len) { append(chars[random.nextInt(chars.length)]) } }
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    private fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { String.format(java.util.Locale.US, "%02x", it) }

    private fun aesCbcEncrypt(plain: ByteArray, key: String, iv: String): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES"), IvParameterSpec(iv.toByteArray(Charsets.UTF_8)))
        return cipher.doFinal(plain)
    }

    private fun aesCbcDecrypt(encrypted: ByteArray, key: String, iv: String): ByteArray? = runCatching {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES"), IvParameterSpec(iv.toByteArray(Charsets.UTF_8)))
        cipher.doFinal(encrypted)
    }.getOrNull()

    private fun rsaPkcs1Hex(plain: String, publicKeyBase64: String): String {
        val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyBase64)))
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, publicKey)
        return bytesToHex(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }

    /** 读取自建歌单是否存在及 (list_ver, total_ver)。 */
    private fun playlistMeta(auth: Auth, device: Device, dfid: String, listId: Long, regular: Boolean = false): Triple<Boolean, Long, Long> {
        val json = playlistListJson(auth, device, dfid, "pl_meta", regular)
        val data = json?.optJSONObject("data") ?: return Triple(false, 0L, 0L)
        val info = playlistInfo(json) ?: return Triple(false, 0L, data.optLong("total_ver", 0L))
        for (i in 0 until info.length()) {
            val item = info.optJSONObject(i) ?: continue
            if (item.optLong("listid", 0L) == listId) {
                return Triple(true, item.optLong("list_ver", 0L), data.optLong("total_ver", item.optLong("list_ver", 0L)))
            }
        }
        return Triple(false, 0L, data.optLong("total_ver", 0L))
    }

    private fun decryptCloudResponse(raw: ByteArray, aesKey: String, aesIv: String): JSONObject? {
        fun parseText(text: String?): JSONObject? =
            text?.trim()?.takeIf { it.startsWith("{") }?.let { runCatching { JSONObject(it) }.getOrNull() }
        runCatching { aesCbcDecrypt(raw, aesKey, aesIv)?.toString(Charsets.UTF_8) }.getOrNull()?.let { parseText(it) }?.let { return it }
        val rawText = runCatching { String(raw, Charsets.UTF_8) }.getOrDefault("").trim()
        parseText(rawText)?.let { return it }
        if (rawText.length % 2 == 0 && rawText.matches(Regex("[0-9a-fA-F]+"))) {
            runCatching { aesCbcDecrypt(hexToBytes(rawText), aesKey, aesIv)?.toString(Charsets.UTF_8) }
                .getOrNull()?.let { parseText(it) }?.let { return it }
        }
        runCatching { Base64.getDecoder().decode(rawText) }.getOrNull()?.let { bytes ->
            runCatching { aesCbcDecrypt(bytes, aesKey, aesIv)?.toString(Charsets.UTF_8) }
                .getOrNull()?.let { parseText(it) }?.let { return it }
        }
        return null
    }

    /** 云歌单加密请求（concept lite 身份）：AES-CBC 加密 body，RSA 加密 {aes,uid,token} 放入 p。 */
    private fun cloudRequest(
        path: String, data: JSONObject, auth: Auth, device: Device, dfid: String, tag: String,
        extraParams: Map<String, String> = emptyMap(), bodyMode: String = "hex",
    ): JSONObject? {
        val sessionKey = randomAlphaNum(6).lowercase()
        val h = md5(sessionKey)
        val aesKey = h.substring(0, 16)
        val aesIv = h.substring(16, 32)
        val clienttime = (System.currentTimeMillis() / 1000L).toString()
        val signKey = md5("${CONCEPT_APPID}${CONCEPT_SIGN_KEY}${CONCEPT_CLIENTVER}$clienttime").lowercase()
        val portrait = JSONObject().apply {
            put("aes", sessionKey); put("uid", auth.userId); put("token", auth.token)
        }.toString()
        val p = rsaPkcs1Hex(portrait, CONCEPT_PUBLIC_KEY).uppercase()
        val bodyBytes = aesCbcEncrypt(data.toString().toByteArray(Charsets.UTF_8), aesKey, aesIv)
        val params = linkedMapOf(
            "appid" to CONCEPT_APPID, "clientver" to CONCEPT_CLIENTVER, "mid" to device.mid,
            "clienttime" to clienttime, "key" to signKey, "dfid" to dfid, "p" to p,
        )
        params.putAll(extraParams)
        val url = "$GATEWAY$path".toHttpUrl().newBuilder().apply {
            params.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        val requestBody = when (bodyMode) {
            "raw" -> bodyBytes.toRequestBody("application/json;charset=utf-8".toMediaType())
            "base64" -> Base64.getEncoder().encodeToString(bodyBytes)
                .toRequestBody("application/json;charset=utf-8".toMediaType())
            else -> bytesToHex(bodyBytes).toRequestBody("application/json;charset=utf-8".toMediaType())
        }
        val request = Request.Builder().url(url)
            .header("Content-Type", "application/json;charset=utf-8")
            .header("x-router", "cloudlist.service.kugou.com")
            .header("dfid", dfid).header("clienttime", clienttime).header("mid", device.mid)
            .header("kg-rc", "1").header("kg-thash", "5d816a0").header("kg-rec", "1")
            .header("kg-rf", btm.m.auraplayer.BuildConfig.KG_RF)
            .post(requestBody)
            .build()
        return try {
            http.newCall(request).execute().use { response ->
                val raw = response.body?.bytes() ?: return@use null
                if (raw.isEmpty() || raw.size > 2 * 1024 * 1024) return@use null
                val json = decryptCloudResponse(raw, aesKey, aesIv)
                AppLogManager.traceMusicDetail("kg_cloud $tag http=${response.code} ok=${json != null} mode=$bodyMode${json?.let{safeCodes(it)} ?: ""}")
                json
            }
        } catch (e: java.io.IOException) {
            AppLogManager.traceMusicDetail("kg_cloud $tag io=" + e.javaClass.simpleName)
            null
        }
    }


    /** v2/delete_list：酷狗客户端使用 Android 签名 + Base64 AES 请求体（区别于 modify_list 的云协议）。 */
    private fun deleteListRequest(
        data: JSONObject, auth: Auth, device: Device, dfid: String, tag: String,
    ): JSONObject? {
        val sessionKey = randomAlphaNum(6).lowercase()
        val h = md5(sessionKey)
        val aesKey = h.substring(0, 16)
        val aesIv = h.substring(16, 32)
        val clienttime = (System.currentTimeMillis() / 1000L).toString()
        val key = md5("${CONCEPT_APPID}${CONCEPT_SIGN_KEY}${CONCEPT_CLIENTVER}$clienttime").lowercase()
        val bodyText = Base64.getEncoder().encodeToString(
            aesCbcEncrypt(data.toString().toByteArray(Charsets.UTF_8), aesKey, aesIv)
        )
        val portrait = JSONObject().apply {
            put("aes", sessionKey); put("uid", auth.userId); put("token", auth.token)
        }.toString()
        val p = rsaPkcs1Hex(portrait, CONCEPT_PUBLIC_KEY).uppercase()
        val params = linkedMapOf(
            "dfid" to dfid, "mid" to device.mid, "uuid" to "-",
            "appid" to CONCEPT_APPID, "clientver" to CONCEPT_CLIENTVER, "clienttime" to clienttime,
            "token" to auth.token, "userid" to auth.userId,
            "key" to key, "last_area" to "gztx", "last_time" to clienttime, "p" to p,
        )
        params["signature"] = signature(params, bodyText, CONCEPT_SIGN_KEY)
        val url = ("$GATEWAY/v2/delete_list").toHttpUrl().newBuilder().apply {
            params.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        val request = Request.Builder().url(url)
            .header("User-Agent", CONCEPT_ANDROID_UA)
            .header("Content-Type", "application/json;charset=utf-8")
            .header("x-router", "cloudlist.service.kugou.com")
            .header("dfid", dfid).header("clienttime", clienttime).header("mid", device.mid)
            .header("kg-rc", "1").header("kg-thash", "5d816a0").header("kg-rec", "1")
            .header("kg-rf", btm.m.auraplayer.BuildConfig.KG_RF)
            .header("Cookie", buildKgCookie(auth, device, dfid))
            .post(bodyText.toRequestBody("application/json;charset=utf-8".toMediaType()))
            .build()
        return try {
            http.newCall(request).execute().use { response ->
                val raw = response.body?.bytes() ?: return@use null
                if (raw.isEmpty() || raw.size > 2 * 1024 * 1024) return@use null
                val json = decryptCloudResponse(raw, aesKey, aesIv)
                AppLogManager.traceMusicDetail("kg_cloud $tag http=${response.code} ok=${json != null} mode=signed_b64${json?.let{safeCodes(it)} ?: ""}")
                json
            }
        } catch (e: java.io.IOException) {
            AppLogManager.traceMusicDetail("kg_cloud $tag io=" + e.javaClass.simpleName)
            null
        }
    }

    /** 新建自建歌单（v5/add_list）；返回 WriteResult 与新歌单 listid。 */
    fun createPlaylist(session: String, name: String, isPrivate: Boolean = false, regular: Boolean = false): Pair<WriteResult, String?> {
        val title = name.trim()
        if (title.isEmpty()) return WriteResult(false, false, "EMPTY_NAME") to null
        val auth = auth(session) ?: return WriteResult(false, true, "LOGIN_REQUIRED") to null
        val device = device()
        val dfid = if (regular) ensureStandardDfid(session) else ensureConceptDfid(session)
        val ts = (System.currentTimeMillis() / 1000L).toString()
        val body = JSONObject().apply {
            put("userid", auth.userId); put("token", auth.token); put("total_ver", 0)
            put("name", title); put("type", 0); put("source", 1)
            put("is_pri", if (isPrivate) 1 else 0)
            put("list_create_userid", auth.userId)
            put("list_create_listid", 0); put("list_create_gid", ""); put("from_shupinmv", 0)
        }.toString()
        val extra = mapOf("last_time" to ts, "last_area" to "gztx", "userid" to auth.userId, "token" to auth.token)
        fun standard(): Pair<WriteResult, JSONObject?> {
            val (fc, fj) = kgSignedPost("$GATEWAY/cloudlist.service/v5/add_list", device, dfid, auth, body, extra,
                mapOf("Cookie" to buildKgCookie(auth, device, dfid)), "pl_create_std")
            return writeVerdict(fc, fj, "酷狗新建歌单失败") to fj
        }
        fun concept(): Pair<WriteResult, JSONObject?> {
            val (pc, pj) = conceptRequest("POST", "$GATEWAY/cloudlist.service/v5/add_list", auth, device, dfid,
                extra, body, emptyMap(), "pl_create")
            return writeVerdict(pc, pj, "酷狗新建歌单失败") to pj
        }
        val first = concept()
        var verdict = first.first
        var json: JSONObject? = first.second
        if (!verdict.ok && !verdict.expired) {
            val second = standard()
            if (second.first.ok || second.first.expired) { verdict = second.first; json = second.second }
        }
        if (!verdict.ok) return verdict to null
        val data = json?.optJSONObject("data") ?: json
        val id = listOfNotNull(
            data?.opt("listid"), data?.opt("list_id"), data?.opt("specialid"),
            data?.optJSONObject("info")?.opt("listid"), json?.opt("listid"),
        ).mapNotNull { it.toString().toLongOrNull() }.firstOrNull { it > 0L }
        return verdict to id?.toString()
    }

    /** 修改自建歌单信息（名称/简介/标签/封面）：cloudlist /v1/modify_list。 */
    fun renamePlaylist(session: String, listId: Long, name: String, tags: String = "", intro: String = "", pic: String = "", regular: Boolean = false): WriteResult {
        if (listId <= 0L) return WriteResult(false, false, "PLAYLIST_ID_REQUIRED")
        val title = name.trim()
        if (title.isEmpty()) return WriteResult(false, false, "EMPTY_NAME")
        val auth = auth(session) ?: return WriteResult(false, true, "LOGIN_REQUIRED")
        val device = device()
        val dfid = if (regular) ensureStandardDfid(session) else ensureConceptDfid(session)
        val meta = playlistMeta(auth, device, dfid, listId, regular)
        if (!meta.first) AppLogManager.traceMusicDetail("kg_rename_meta_missing list=$listId")
        val data = JSONObject().apply {
            put("total_ver", meta.third); put("listid", listId); put("type", 0); put("sort", 0)
            put("tags", tags); put("intro", intro); put("name", title)
            if (pic.isNotBlank()) put("pic", pic)
        }
        fun standard(): WriteResult {
            val ts = (System.currentTimeMillis() / 1000L).toString()
            val (code, json) = kgSignedPost("$GATEWAY/v1/modify_list", device, dfid, auth, data.toString(),
                mapOf("last_time" to ts, "last_area" to "gztx", "userid" to auth.userId, "token" to auth.token),
                mapOf("x-router" to "cloudlist.service.kugou.com", "Cookie" to buildKgCookie(auth, device, dfid)), "pl_rename_std")
            return writeVerdict(code, json, "酷狗修改歌单失败")
        }
        var verdict = WriteResult(false, false, "酷狗修改歌单失败")
        for (mode in listOf("hex", "raw", "base64")) {
            val json = cloudRequest("/v1/modify_list", data, auth, device, dfid, "pl_rename", emptyMap(), mode)
            verdict = writeVerdict(0, json, "酷狗修改歌单失败")
            if (verdict.ok || verdict.expired) return verdict
        }
        val std = standard()
        if (std.ok || std.expired) return std
        return verdict
    }

    /** 删除自建歌单 / 取消收藏歌单（v2/delete_list 加密协议）。 */
    fun deletePlaylist(session: String, listId: Long, collected: Boolean = false, regular: Boolean = false): WriteResult {
        if (listId <= 0L) return WriteResult(false, false, "PLAYLIST_ID_REQUIRED")
        val auth = auth(session) ?: return WriteResult(false, true, "LOGIN_REQUIRED")
        val device = device()
        val dfid = if (regular) ensureStandardDfid(session) else ensureConceptDfid(session)
        val meta = playlistMeta(auth, device, dfid, listId, regular)
        AppLogManager.traceMusicDetail("kg_cloud pl_del_meta list=$listId found=${meta.first} ver=${meta.third} total=${meta.second}")
        val totalVer = if (meta.first) meta.third else 0L
        val types = if (collected) listOf(1) else listOf(1, 0)
        val versions = listOf(0L, totalVer).distinct()
        var last = WriteResult(false, false, "DELETE_FAILED")
        for (type in types) {
            for (ver in versions) {
                val data = JSONObject().apply {
                    put("listid", listId); put("total_ver", ver); put("type", type)
                }
                val json = deleteListRequest(data, auth, device, dfid, "pl_del")
                val verdict = writeVerdict(0, json, "酷狗删除歌单失败")
                if (verdict.ok || verdict.expired) return verdict
                last = verdict
            }
        }
        for (type in types) {
            val data = JSONObject().apply {
                put("listid", listId); put("total_ver", 0L); put("type", type)
            }
            val ts = (System.currentTimeMillis() / 1000L).toString()
            val (code, json) = conceptRequest("POST", "$GATEWAY/v2/delete_list", auth, device, dfid,
                mapOf("last_area" to "gztx", "last_time" to ts, "userid" to auth.userId, "token" to auth.token),
                data.toString(), mapOf("x-router" to "cloudlist.service.kugou.com"), "pl_del_plain")
            val verdict = writeVerdict(code, json, "酷狗删除歌单失败")
            if (verdict.ok || verdict.expired) return verdict
            last = verdict
        }
        return last
    }

    /**
     * 普通酷狗音乐账号取源：标准 Android appid=1005 的 /v5/url（GET，无需额外一阶签名，
     * 但需要 key=MD5(hash+标准盐+appid+mid+userid) 与通用 signature）。按请求音质依次回退，
     * 仅返回 HTTPS 公网 CDN 地址，不记录 URL/令牌。
     */
    fun resolveStandardAudio(session: String, hash: String, albumAudioId: String, qualities: List<String>): String? {
        if (btm.m.auraplayer.BuildConfig.KG_AUDIO_KEY.isBlank() || SALT.isBlank()) return null
        val auth = auth(session) ?: return null
        val cleanHash = hash.trim().lowercase()
        if (!Regex("[0-9a-f]{32}").matches(cleanHash)) return null
        val mid = device().mid
        val dfid = ensureStandardDfid(session)
        val album = albumAudioId.trim().toLongOrNull() ?: 0L
        for (quality in qualities) {
            if (quality !in setOf("128", "320", "flac")) continue
            val t = (System.currentTimeMillis() / 1000L).toString()
            val params = linkedMapOf(
                "dfid" to dfid, "mid" to mid, "uuid" to "-", "appid" to APPID,
                "clientver" to "11430", "clienttime" to t, "token" to auth.token, "userid" to auth.userId,
                "album_id" to "0", "area_code" to "1", "module" to "", "hash" to cleanHash,
                "ssa_flag" to "is_fromtrack", "version" to "11430", "page_id" to "151369488",
                "quality" to quality, "album_audio_id" to album.toString(), "behavior" to "play",
                "pid" to "2", "cmd" to "26", "pidversion" to "3001", "IsFreePart" to "0",
                "ppage_id" to "463467626,350369493,788954147", "cdnBackup" to "1",
            )
            params["key"] = md5(cleanHash + btm.m.auraplayer.BuildConfig.KG_AUDIO_KEY + APPID + mid + auth.userId)
            params["signature"] = signature(params)
            val url = "https://gateway.kugou.com/v5/url".toHttpUrl().newBuilder().apply {
                params.forEach { (k, v) -> addQueryParameter(k, v) }
            }.build()
            val request = Request.Builder().url(url)
                .header("User-Agent", "Android15-1070-11083-46-0-DiscoveryDRADProtocol-wifi")
                .header("dfid", dfid).header("clienttime", t).header("mid", mid)
                .header("kg-rc", "1").header("kg-thash", "5d816a0").header("kg-rec", "1")
                .header("kg-rf", btm.m.auraplayer.BuildConfig.KG_RF)
                .header("x-router", "trackercdn.kugou.com")
                .header("Cookie", buildKgCookie(auth, device(), dfid))
                .get().build()
            val json = try {
                http.newCall(request).execute().use { response ->
                    val code = response.code
                    val bytes = response.body?.bytes() ?: return@use null
                    val parsed = if (bytes.size in 1..2 * 1024 * 1024) runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull() else null
                    AppLogManager.traceMusicDetail("kg_url_std q=$quality http=$code " +
                        (parsed?.let { safeCodes(it) } ?: "non_json"))
                    parsed
                }
            } catch (e: java.io.IOException) {
                AppLogManager.traceMusicDetail("kg_url_std q=$quality io=" + e.javaClass.simpleName)
                null
            }
            val resolved = json?.let { OfficialStreams.kugou(it,cleanHash) }
            if (!resolved.isNullOrBlank()) return resolved
        }
        return publicTrackAudio(cleanHash)
    }

    fun publicTrackAudio(cleanHash:String):String? {
        if(!Regex("[0-9a-fA-F]{32}").matches(cleanHash)) return null
        // Public 128k fallback for free tracks when account-level URL resolution is
        // rejected (for example a transient device-verification challenge).
        val publicUrl = "https://m.kugou.com/app/i/getSongInfo.php".toHttpUrl().newBuilder()
            .addQueryParameter("cmd", "playInfo").addQueryParameter("hash", cleanHash).build()
        val publicJson = try {
            http.newCall(Request.Builder().url(publicUrl).header("User-Agent", CONCEPT_BROWSER_UA).get().build())
                .execute().use { response ->
                    val bytes = response.body?.bytes() ?: return@use null
                    if (bytes.size in 1..2 * 1024 * 1024) runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull() else null
                }
        } catch (e: java.io.IOException) {
            AppLogManager.traceMusicDetail("kg_url_public io=" + e.javaClass.simpleName)
            null
        }
        val body = publicJson ?: return null
        val result = OfficialStreams.kugou(body,cleanHash)
        if(result==null) MusicSourceLog.resolve("official kg guest missing status="+body.optInt("status",-1)+" err="+body.optInt("error_code",-1)+" fields="+body.keys().asSequence().take(32).joinToString(","))
        return result
    }

    /** 关注/取消关注歌手（followservice/v3/follow_singer|unfollow_singer，AES+RSA 加密参数）。 */
    fun followArtist(session: String, singerId: Long, follow: Boolean, regular: Boolean = false): WriteResult {
        if (singerId <= 0L) return WriteResult(false, false, "SINGER_ID_REQUIRED")
        val auth = auth(session) ?: return WriteResult(false, true, "LOGIN_REQUIRED")
        val device = device()
        val dfid = if (regular) ensureStandardDfid(session) else currentDfid()
        val clienttime = (System.currentTimeMillis() / 1000L).toString()
        val tempKey = randomAlphaNum(16).lowercase()
        val aesKey = md5(tempKey).take(32)
        val iv = aesKey.takeLast(16)
        val encrypted = bytesToHex(aesCbcEncrypt(
            JSONObject().apply { put("singerid", singerId); put("token", auth.token) }.toString().toByteArray(Charsets.UTF_8),
            aesKey, iv,
        ))
        val p = rsaPkcs1Hex(
            JSONObject().apply { put("clienttime", clienttime); put("key", tempKey) }.toString(),
            CONCEPT_PUBLIC_KEY,
        )
        val body = JSONObject().apply {
            put("plat", 0); put("userid", auth.userId.toLongOrNull() ?: 0L); put("singerid", singerId)
            put("source", 7); put("p", p); put("params", encrypted)
        }.toString()
        val path = if (follow) "/followservice/v3/follow_singer" else "/followservice/v3/unfollow_singer"
        val (pc, pj) = conceptRequest("POST", "$GATEWAY$path", auth, device, dfid,
            mapOf("clienttime" to clienttime), body, emptyMap(), "artist_follow")
        return writeVerdict(pc, pj, if (follow) "酷狗关注歌手失败" else "酷狗取消关注歌手失败")
    }

    private fun aesEncryptBase64(plain: String, key: String, iv: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES"), IvParameterSpec(iv.toByteArray(Charsets.UTF_8)))
        return Base64.getEncoder().encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }

    private fun aesDecryptBase64(encoded: String, key: String, iv: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES"), IvParameterSpec(iv.toByteArray(Charsets.UTF_8)))
        return String(cipher.doFinal(Base64.getDecoder().decode(encoded)), Charsets.UTF_8)
    }

    private fun rsaHex(plain: String): String {
        val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(PUBLIC_KEY)))
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, publicKey)
        return cipher.doFinal(plain.toByteArray(Charsets.UTF_8)).joinToString("") { byte -> String.format(java.util.Locale.US, "%02x", byte) }
    }

    /**
     * 通过酷狗官方设备注册接口获取本机 dfid 并持久化，供签到接口携带。失败不阻断签到：
     * 缺少 dfid 时仍使用占位值 `-`，由上层把平台返回的业务码原样呈现。
     */
    private fun ensureStandardDfid(session:String):String {
        prefs.getString(KEY_DFID,"").orEmpty().trim().takeIf { it.isNotBlank() && it != "-" && it != "null" }?.let { return it }
        runCatching { ensureDfid(session) }
        return prefs.getString(KEY_DFID,"").orEmpty().trim().ifBlank { "-" }
    }

    fun ensureDfid(session: String) {
        if (prefs.getString(KEY_DFID, "").orEmpty().trim().let { it.isNotBlank() && it != "-" }) return
        val now = System.currentTimeMillis()
        if (now - lastRegisterAttempt in 0 until 30_000L) return
        lastRegisterAttempt = now
        try {
            val auth = auth(session)
            val device = device()
            val key = randomText(6)
            val aesKey = md5(key).substring(0, 16)
            val iv = md5(key).substring(16, 32)
            val fingerprint = JSONObject().apply {
                put("availableRamSize", 4983533568L); put("availableRomSize", 48114719L); put("availableSDSize", 48114717L)
                put("basebandVer", ""); put("batteryLevel", 100); put("batteryStatus", 3)
                put("brand", "Redmi"); put("buildSerial", "unknown"); put("device", "marble")
                put("imei", device.guid); put("imsi", ""); put("manufacturer", "Xiaomi"); put("uuid", device.guid)
                put("accelerometer", false); put("accelerometerValue", ""); put("gravity", false); put("gravityValue", "")
                put("gyroscope", false); put("gyroscopeValue", ""); put("light", false); put("lightValue", "")
                put("magnetic", false); put("magneticValue", ""); put("orientation", false); put("orientationValue", "")
                put("pressure", false); put("pressureValue", ""); put("step_counter", false); put("step_counterValue", "")
                put("temperature", false); put("temperatureValue", "")
            }.toString()
            val data = aesEncryptBase64(fingerprint, aesKey, iv)
            val uid = auth?.userId?.toLongOrNull() ?: 0L
            val token = auth?.token.orEmpty()
            val p = rsaHex("{\"aes\":\"$key\",\"uid\":$uid,\"token\":\"$token\"}")
            val t = (System.currentTimeMillis() / 1000).toString()
            val params = linkedMapOf(
                "dfid" to "-", "mid" to device.mid, "uuid" to "-",
                "appid" to APPID, "clientver" to CLIENTVER, "clienttime" to t,
                "part" to "1", "platid" to "1", "p" to p,
            )
            params["signature"] = signature(params, data)
            val url = REGISTER_URL.toHttpUrl().newBuilder()
            params.forEach { (k, v) -> url.addQueryParameter(k, v) }
            val builder = Request.Builder().url(url.build())
            headers(builder, "-", t, device.mid)
            builder.header("Content-Type", "application/json").post(data.toRequestBody("application/json".toMediaType()))
            http.newCall(builder.build()).execute().use { response ->
                val bytes = response.body?.bytes() ?: return
                var json: JSONObject? = null
                runCatching {
                    val plain = aesDecryptBase64(Base64.getEncoder().encodeToString(bytes), aesKey, iv)
                    json = JSONObject(plain)
                }.onFailure {
                    runCatching { json = JSONObject(String(bytes, Charsets.UTF_8)) }
                }
                val value = json?.optJSONObject("data")?.optString("dfid").orEmpty().trim()
                val ok = json != null && json?.optInt("status", 0) == 1 && value.isNotBlank() && value.length in 8..64
                AppLogManager.traceMusicDetail("kg_register http=${response.code} ok=$ok dfid=${value.isNotBlank()}")
                if (ok) prefs.edit().putString(KEY_DFID, value).putString("kugouDfid", value).apply()
            }
        } catch (e: Exception) {
            AppLogManager.traceMusicDetail("kg_register fail=" + e.javaClass.simpleName)
        }
    }
}
