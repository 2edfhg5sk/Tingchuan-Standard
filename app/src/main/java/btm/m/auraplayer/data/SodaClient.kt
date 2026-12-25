// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal data class SodaScene(val id: String, val title: String, val image: String)
internal data class SodaDevice(val deviceId: String, val installId: String, val cookie: String = "")
internal class SodaQrCode(val token: String, val image: String, val url: String, val cookie: String, val deviceId: String = "", val installId: String = "")
internal data class SodaFeedPage(val songs: List<Song>, val hasMore: Boolean, val sessionId: String, val status: Int, val message: String)
internal data class SodaCollection(val type: String, val id: String, val title: String, val cover: String, val count: Int? = null)

/**
 * 汽水音乐（ByteDance Luna）直连协议。
 * 登录：GET /passport/web/get_qrcode/ + POST /passport/web/check_qrconnect/（官方护照二维码流程）。
 * 个性化推荐：POST /luna/feed/mode 取场景；POST /luna/feed/song-tab 取推荐/熟悉/新鲜/场景歌曲队列。
 * 只使用 HTTPS 官方域名；会话 Cookie 仅随请求头发送，不落日志、不进 UI 状态。
 */
internal object SodaClient {
    private const val API = "https://api.qishui.com"
    @Volatile internal var apiBase: String = API
    private const val UA_APP = "Luna/19.1.0 Android"
    private const val UA_WEB = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    private const val AID = "386088"
    private const val IID = "27960026095955"
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val formMedia = "application/x-www-form-urlencoded".toMediaType()
    private val client: OkHttpClient by lazy { CloudHttpClient.api.newBuilder().callTimeout(15, TimeUnit.SECONDS).build() }

    private class Reply(val code: Int, val body: String, val cookies: List<String>, val location: String = "")

    private fun execute(request: Request): Reply {
        client.newCall(request).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (body.length > 4_194_304) throw java.io.IOException("SODA_RESPONSE_SIZE")
            return Reply(r.code, body, r.headers.values("Set-Cookie"), r.header("Location").orEmpty())
        }
    }

    private fun cookiePairs(setCookies: List<String>): List<Pair<String, String>> = setCookies.mapNotNull { raw ->
        val pair = raw.substringBefore(';').trim()
        val name = pair.substringBefore('=', "").trim()
        val value = pair.substringAfter('=', "").trim()
        if (name.isBlank() || value.isBlank() || value == "null" || name.startsWith("reg-store")) null else name to value
    }

    private fun mergeCookies(existing: String, additions: List<Pair<String, String>>): String {
        val map = LinkedHashMap<String, String>()
        existing.split(';').map { it.trim() }.filter { '=' in it }.forEach {
            map[it.substringBefore('=')] = it.substringAfter('=')
        }
        additions.forEach { map[it.first] = it.second }
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun encode(v: String) = URLEncoder.encode(v, "UTF-8")

    internal fun registerDevice(): SodaDevice {
        val common = listOf("aid" to AID, "channel" to "official", "os" to "Windows",
            "os_version" to "Windows 10: 10.0", "device_platform" to "PC", "app_version" to "3.7.0")
        val url = "$apiBase/service/2/desktop/device_register/?" + common.joinToString("&") { "${it.first}=${encode(it.second)}" }
        val header = JSONObject()
            .put("aid", 386088).put("channel", "official").put("os", "Windows").put("os_version", "Windows 10: 10.0")
            .put("device_platform", "PC").put("app_version", "3.7.0")
            .put("device_id", "").put("install_id", "").put("sdk_version", "1.0").put("sdk_version_code", 1)
            .put("mc", "00:00:00:00:00:00").put("package", "com.soda.music").put("language", "zh-CN")
            .put("device_model", "no detected").put("time_zone", "Asia/Shanghai").put("tz_name", "Asia/Shanghai")
            .put("tz_offset", 0).put("resolution", "no detected").put("app_region", "cn").put("app_language", "zh-CN")
            .put("display_name", "汽水音乐").put("pc_uuid", java.util.UUID.randomUUID().toString()).put("pc_serial", "")
        val body = JSONObject().put("header", header).put("gen_time", System.currentTimeMillis()).put("magic_tag", "ss_app_log")
        val reply = execute(Request.Builder().url(url)
            .header("User-Agent", "LunaPC/3.7.0(official)").header("Content-Type", "application/json")
            .post(body.toString().toRequestBody(jsonMedia)).build())
        if (reply.code !in 200..299) throw java.io.IOException("SODA_DEVICE_HTTP_${reply.code}")
        val data = JSONObject(reply.body)
        val id = data.optString("device_id_str").ifBlank { data.optString("device_id") }
        val install = data.optString("install_id_str").ifBlank { data.optString("install_id") }
        if (id.isBlank() || install.isBlank()) throw java.io.IOException("SODA_DEVICE_EMPTY")
        return SodaDevice(id, install, mergeCookies("", cookiePairs(reply.cookies)))
    }

    private fun passportQuery(device: SodaDevice): List<Pair<String, String>> = listOf(
        "aid" to AID, "passport_jssdk_version" to "2.4.13", "passport_jssdk_type" to "normal",
        "is_from_ttaccountsdk" to "1", "account_sdk_source" to "web", "language" to "zh",
        "device_platform" to "PC", "version_code" to "3.7.0", "is_new_login" to "1",
        "is_from_iesaccountsaas" to "1", "device_id" to device.deviceId, "did" to device.deviceId,
        "install_id" to device.installId, "iid" to device.installId,
    )

    private fun cookieValue(cookie: String, name: String): String =
        cookie.split(';').map { it.trim() }.firstOrNull { it.startsWith("$name=") }?.substringAfter('=').orEmpty()

    private fun cleanField(value: String): String = value.trim().takeUnless { it.isEmpty() || it == "null" }.orEmpty()

    private fun hasSession(cookie: String): Boolean = cookie.split(';').map { it.trim() }.any { pair ->
        val name = pair.substringBefore('=').trim().lowercase()
        val value = pair.substringAfter('=', "").trim()
        name in setOf("sessionid", "sessionid_ss", "sid_guard", "sid_tt") && value.isNotBlank() && value != "null"
    }

    /** 会话回跳只走汽水自有域名（qishui.com 及其子域）与抖音域；测试用 apiBase 同源地址。 */
    private fun qrRedirectAllowed(url: HttpUrl): Boolean {
        val base = apiBase.toHttpUrlOrNull()
        if (base != null && url.scheme == base.scheme && url.host == base.host && url.port == base.port) return true
        if (url.scheme != "https") return false
        val host = url.host.lowercase()
        return host == "qishui.com" || host.endsWith(".qishui.com") || host == "douyin.com" || host.endsWith(".douyin.com")
    }

    private fun resolveUrl(base: HttpUrl, target: String): HttpUrl? =
        target.toHttpUrlOrNull() ?: runCatching { base.resolve(target) }.getOrNull()

    /** 官方客户端传真实电脑名，仅作为手机端确认弹窗展示；缺失或异常时退回中性名称。 */
    internal fun computerName(): String {
        val model = android.os.Build.MODEL.orEmpty().trim()
        return model.takeIf { it.isNotEmpty() && it.length <= 32 } ?: "Windows"
    }

    /** 手机端确认弹窗展示的电脑名：去掉控制字符，避免把任意文本塞进二维码地址；中文机型名会按 UTF-8 编码。 */
    internal fun cleanComputerName(raw: String): String =
        raw.trim().filter { it.code >= 0x20 && it.code != 0x7f && it != '&' && it != '#' }
            .take(32).ifBlank { "Windows" }

    /** 二维码里携带的汽水扫码入口：bff-pc.qishui.com/light/invoke/scan_login（官方客户端同款参数）。 */
    internal fun scanUrl(token: String, computerName: String): String {
        val name = encode(cleanComputerName(computerName)).replace("+", "%20")
        return "https://bff-pc.qishui.com/light/invoke/scan_login?token=${encode(token).replace("+", "%20")}&os=Windows&computer_name=$name"
    }

    /** 申请扫码二维码：返回答疑用的汽水扫码专用入口 bff-pc.qishui.com/light/invoke/scan_login。 */
    internal fun qrCreate(device: SodaDevice = registerDevice(), computerName: String = computerName()): SodaQrCode {
        val fields = listOf("next" to "https://api.qishui.com", "need_logo" to "false", "need_short_url" to "false", "is_new_login" to "1")
        val query = (passportQuery(device) + fields).joinToString("&") { "${it.first}=${encode(it.second)}" }
        val builder = Request.Builder().url("$apiBase/passport/web/get_qrcode/?$query")
            .header("User-Agent", UA_WEB).header("Accept", "application/json, text/plain, */*").get()
        if (device.cookie.isNotBlank()) builder.header("Cookie", device.cookie)
        val reply = execute(builder.build())
        if (reply.code !in 200..299) throw LoginHttp(reply.code)
        val root = JSONObject(reply.body)
        val data = root.optJSONObject("data") ?: root
        sodaQrFailure(root, sodaQrError(root), "")?.let { throw LoginIssue(it) }
        val token = cleanField(data.optString("token")).ifBlank { cleanField(root.optString("token")) }
        val indexUrl = cleanField(data.optString("qrcode_index_url"))
        if (data.optInt("error_code", 0) != 0 || token.isBlank() || indexUrl.isBlank()) {
            throw LoginIssue("汽水未返回完整二维码，请稍后重试")
        }
        val scanToken = runCatching { indexUrl.toHttpUrl().queryParameter("token").orEmpty() }.getOrDefault("").ifBlank { token }
        // 与官方网页登录一致：设备注册与取码下发的 Cookie 同属一个会话罐，轮询与回跳都要带上。
        val cookie = mergeCookies(device.cookie, cookiePairs(reply.cookies))
        return SodaQrCode(token, "", scanUrl(scanToken, computerName), cookie, device.deviceId, device.installId)
    }

    /**
     * 轮询扫码状态；确认后跟随 redirect_url 收割会话 Cookie 并返回。
     * 与官方网页登录（scanQR/completeRedirect）同一口径：状态、redirect_url、会话 Cookie 任一命中即视为已确认；
     * 本客户端不自动跟随跳转，每跳单独读取 Set-Cookie，相对 Location 按当前跳地址解析。
     * 诊断只记结构（状态码、错误码、跳数与 Cookie 名），不记令牌与 Cookie 值。
     */
    internal fun qrCheck(qr: SodaQrCode): KugouLoginResult {
        val device = SodaDevice(qr.deviceId, qr.installId, qr.cookie)
        val query = passportQuery(device).joinToString("&") { "${it.first}=${encode(it.second)}" }
        val fields = listOf("next" to "https://api.qishui.com", "need_logo" to "false", "need_short_url" to "false",
            "is_new_login" to "1", "token" to qr.token, "is_frontier" to "true")
        val form = fields.joinToString("&") { "${it.first}=${encode(it.second)}" }
        val csrf = cookieValue(qr.cookie, "passport_csrf_token").ifBlank { cookieValue(qr.cookie, "passport_csrf_token_default") }
        val reply = execute(Request.Builder().url("$apiBase/passport/web/check_qrconnect/?$query")
            .header("User-Agent", UA_WEB).header("Accept", "application/json")
            .header("x-tt-passport-csrf-token", csrf)
            .header("Cookie", qr.cookie)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .post(form.toRequestBody(formMedia)).build())
        if (reply.code !in 200..299) {
            AppLogManager.traceMusicDetail("soda_qr http=${reply.code}")
            return KugouLoginResult(false, loginError("查询扫码状态", LoginHttp(reply.code)))
        }
        val root = runCatching { JSONObject(reply.body) }.getOrNull()
            ?: return KugouLoginResult(false, "扫码状态响应无效，稍后重试")
        val data = root.optJSONObject("data") ?: root
        val errorCode = sodaQrError(root)
        val status = cleanField(data.optString("status")).lowercase()
        val failure = sodaQrFailure(root, errorCode, status)
        if (failure != null) {
            AppLogManager.traceMusicDetail("soda_qr phase=stopped code=$errorCode")
            return KugouLoginResult(false, failure)
        }
        val redirect = cleanField(data.optString("redirect_url")).ifBlank { cleanField(data.optString("redirectUrl")) }
            .ifBlank { cleanField(root.optString("redirect_url")) }
        var session = mergeCookies(qr.cookie, cookiePairs(reply.cookies))
        val phase=when(status) {
            "confirmed","success","3","logged_in" -> "confirmed"
            "scanned","2" -> "scanned"
            "expired","expire","timeout" -> "expired"
            else -> "pending"
        }
        AppLogManager.traceMusicDetail("soda_qr phase=$phase code=$errorCode")
        val confirmed = status in setOf("confirmed", "success", "3", "logged_in") || redirect.isNotBlank() || hasSession(session)
        if (confirmed) {
            val origin = apiBase.toHttpUrlOrNull()?.let { if (it.encodedPath.endsWith("/")) it else it.newBuilder().addPathSegment("").build() }
            var next: HttpUrl? = if (redirect.isNotBlank() && origin != null) resolveUrl(origin, redirect) else null
            var hop = 0
            while (!hasSession(session) && next != null && hop < 5) {
                hop++
                val target = next
                if (!qrRedirectAllowed(target)) {
                    AppLogManager.traceMusicDetail("soda_qr hop=$hop blocked")
                    break
                }
                val hopUa = if (target.encodedPath.startsWith("/passport/")) UA_WEB else "LunaPC/3.0.0(290101097)"
                val builder = Request.Builder().url(target).header("User-Agent", hopUa).header("Accept", "application/json").get()
                // 官方网页登录只向 api.qishui.com 回传 Cookie；bff-pc 等入口不带旧 Cookie。
                if (target.host.equals("api.qishui.com", true)) builder.header("Cookie", session)
                val res = runCatching { execute(builder.build()) }.getOrNull()
                if (res == null) { AppLogManager.traceMusicDetail("soda_qr hop=$hop error"); break }
                session = mergeCookies(session, cookiePairs(res.cookies))
                AppLogManager.traceMusicDetail("soda_qr hop=$hop http=${res.code}")
                next = if (res.location.isBlank()) null else resolveUrl(target, res.location)
            }
            if (!hasSession(session)) return KugouLoginResult(false, "已确认但未取得会话", sodaStep = SodaStep.FINISHING)
            return KugouLoginResult(true, "已确认", cookie = session)
        }
        val step = when (status) {
            "scanned", "2" -> SodaStep.SCANNED
            "new", "1", "pending", "waiting", "0" -> SodaStep.WAITING
            else -> return KugouLoginResult(false, "汽水返回的扫码状态无效，请刷新二维码")
        }
        return KugouLoginResult(false, step.label, sodaStep = step)
    }

    private fun md5Hex(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02X".format(it) }

    private fun pcUrl(path: String, deviceId: String, installId: String): String {
        val query = listOf(
            "aid" to AID, "app_name" to "luna_pc", "region" to "cn", "geo_region" to "cn", "os_region" to "cn", "sim_region" to "",
            "device_id" to deviceId, "iid" to installId, "fp" to deviceId, "cdid" to "",
            "version_name" to "3.7.0", "version_code" to "30070000", "channel" to "official", "build_mode" to "master",
            "network_carrier" to "", "ac" to "wifi", "tz_name" to "Asia/Shanghai", "resolution" to "",
            "device_platform" to "windows", "device_type" to "Windows", "os_version" to "Windows 10",
        ).joinToString("&") { "${it.first}=${encode(it.second)}" }
        return "$apiBase$path?$query"
    }

    /** 汽水 PC 端推荐接口：POST JSON + PC 查询参数 + X-SS-STUB（body MD5 大写）。 */
    private fun postPc(path: String, body: JSONObject, cookie: String, deviceId: String, installId: String): Reply {
        val payload = body.toString()
        val builder = Request.Builder().url(pcUrl(path, deviceId, installId))
            .header("Content-Type", "application/json; charset=utf-8")
            .header("Accept", "application/json")
            .header("User-Agent", "LunaPC/3.7.0(452316191)")
            .header("X-SS-STUB", md5Hex(payload))
            .header("X-Luna-Background-Type", "foreground")
            .header("X-Luna-Is-Background-Req", "0")
            .header("X-Luna-Is-Local-User", "0")
            .post(payload.toRequestBody(jsonMedia))
        if (cookie.isNotBlank()) builder.header("Cookie", cookie.trim())
        val reply = execute(builder.build())
        if (reply.code !in 200..299) throw java.io.IOException("SODA_HTTP_${reply.code}")
        return reply
    }

    /** 账号收藏的专辑/歌单：GET /luna/pc/me/collection/mixed（空列表时服务端不返回 mixed_collections）。 */
    internal fun collections(cookie: String, deviceId: String = "7293846150283746", installId: String = "7293846150283747",
                             beforePage: () -> Unit = {}): List<SodaCollection> {
        return SodaLists.collect({ "${it.type}:${it.id}" }) { cursor ->
            beforePage()
            val response = readPc("/luna/pc/me/collection/mixed", cookie, deviceId, installId,
                "cursor" to cursor.toString(), "count" to "50", "item_types" to "album", "item_types" to "playlist")
            decodeCollectionPage(response, cursor)
        }
    }
    internal fun decodeCollectionPage(response: JSONObject, cursor: Int): CloudPage<SodaCollection> {
        val page = response.optJSONObject("data") ?: response
        val count = page.optJSONArray("mixed_collections")?.length() ?: 0
        val next = page.optInt("next_cursor", response.optInt("next_cursor", cursor + count))
        val total = page.optInt("total", response.optInt("total", -1)).takeIf { it >= 0 }
        val more = page.optBoolean("has_more", response.optBoolean("has_more", total != null && next < total))
        return CloudPage(decodeCollections(page), maxOf(next, cursor), more && next > cursor, total)
    }

    private fun readPc(path: String, cookie: String, deviceId: String, installId: String,
                       vararg args: Pair<String, String>): JSONObject {
        val url = pcUrl(path, deviceId, installId).toHttpUrl().newBuilder()
        args.forEach { (k, v) -> url.addQueryParameter(k, v) }
        val builder = Request.Builder().url(url.build()).header("Accept", "application/json")
            .header("User-Agent", "LunaPC/3.7.0(452316191)").get()
        if (cookie.isNotBlank()) builder.header("Cookie", cookie.trim())
        val reply = execute(builder.build())
        if (reply.code !in 200..299) throw java.io.IOException("SODA_HTTP_${reply.code}")
        return JSONObject(reply.body)
    }
    internal fun discover() = JSONObject(postPc("/luna/pc/discover", JSONObject(), "", "7293846150283746", "7293846150283747").body)
    internal fun chart(id: String): JSONObject {
        require(id.matches(Regex("[0-9]{10,22}")))
        return readPc("/luna/pc/charts/$id", "", "7293846150283746", "7293846150283747")
    }
    internal fun playlistTracks(id: String, session: String = "", dev: String = "7293846150283746",
                                 iid: String = "7293846150283747", beforePage: () -> Unit = {}): List<Song> {
        require(id.matches(Regex("[0-9]{10,22}")))
        return SodaLists.collect(Song::key) { cursor ->
            beforePage()
            val page = readPc("/luna/pc/playlist/detail", session, dev, iid,
                "playlist_id" to id, "cursor" to cursor.toString(), "count" to "200")
            val body = page.optJSONObject("data") ?: page
            if (!body.has("media_resources") && !body.has("playlist") && !body.has("next_cursor") && !page.has("next_cursor"))
                throw java.io.IOException("SODA_PLAYLIST_UNAVAILABLE")
            decodePlaylistDetail(page, cursor)
        }
    }

    /** 纯解析：mixed_collections[].{item_type, album|playlist}；缺 id 或标题的条目跳过。 */
    internal fun decodeCollections(root: JSONObject): List<SodaCollection> {
        val rows = root.optJSONArray("mixed_collections") ?: return emptyList()
        val out = ArrayList<SodaCollection>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val playlist = row.optJSONObject("playlist")
            val album = row.optJSONObject("album")
            val item = playlist ?: album ?: continue
            val type = if (playlist != null) "playlist" else "album"
            val id = cleanField(item.optString("id")).takeIf { Regex("[0-9]{10,22}").matches(it) } ?: continue
            val title = cleanField(item.optString("title")).ifBlank { cleanField(item.optString("name")) }.ifBlank { continue }
            val cover = CatalogClient.sodaCover(item.optJSONObject("url_cover")).orEmpty()
            val count = listOf("count_tracks", "count", "track_count").map { item.optInt(it, 0) }.firstOrNull { it > 0 }
            out.add(SodaCollection(type, id, title, cover, count))
        }
        return out.distinctBy { "${it.type}:${it.id}" }
    }

    /** 专辑曲目：GET /luna/pc/albums/{id}（tracks 为曲目对象数组）。 */
    internal fun albumTracks(cookie: String, albumId: String, deviceId: String = "7293846150283746", installId: String = "7293846150283747"): List<Song> {
        require(Regex("[0-9]{10,22}").matches(albumId))
        val builder = Request.Builder().url(pcUrl("/luna/pc/albums/$albumId", deviceId, installId))
            .header("Accept", "application/json").header("User-Agent", "LunaPC/3.7.0(452316191)").get()
        if (cookie.isNotBlank()) builder.header("Cookie", cookie.trim())
        val reply = execute(builder.build())
        if (reply.code !in 200..299) throw java.io.IOException("SODA_HTTP_${reply.code}")
        return decodeAlbumTracks(JSONObject(reply.body))
    }

    internal fun decodeAlbumTracks(root: JSONObject): List<Song> {
        val rows = (root.optJSONObject("data") ?: root).optJSONArray("tracks") ?: return emptyList()
        val out = ArrayList<Song>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val track = row.optJSONObject("track") ?: row
            CatalogClient.sodaSong(track)?.let { out.add(it) }
        }
        return out.distinctBy { it.key }
    }

    /** 账号最近播放：GET /luna/pc/me/recently-played-media（media[].entity.track）。 */
    internal fun recentlyPlayed(cookie: String, limit: Int = 30,
        deviceId: String = "7293846150283746", installId: String = "7293846150283747"): List<Song> {
        val builder = Request.Builder().url(pcUrl("/luna/pc/me/recently-played-media", deviceId, installId))
            .header("Accept", "application/json").header("User-Agent", "LunaPC/3.7.0(452316191)").get()
        if (cookie.isNotBlank()) builder.header("Cookie", cookie.trim())
        val reply = execute(builder.build())
        if (reply.code !in 200..299) throw java.io.IOException("SODA_HTTP_${reply.code}")
        return decodeRecentlyPlayed(JSONObject(reply.body)).take(limit)
    }

    /**
     * 歌曲评论：GET /luna/pc/comments?group_id=<track_id>&group_type=0&cursor=<cursor>&count=20&image_strategy=3&sort_type=hot|time。
     * 参数取自官方 PC 客户端 3.9.0 渲染层 `ListComments`（group_type 为数字枚举 Track=0，
     * image_strategy=3 表示多图，cursor 为字符串偏移，sort_type=hot|time；不传 sort_type 为推荐流）。
     * 登录态会返回 `user_digged` 等个性化字段；未登录也可读取公开评论（Cookie 为空时不带头）。
     * 服务端在参数不合法时返回 200 空 body 或 status_code!=0；这里统一返回 null，由调用方决定提示或兜底。
     */
    internal fun comments(cookie: String, trackId: String, cursor: String = "", count: Int = 20, sortType: String = "hot",
        deviceId: String = "7293846150283746", installId: String = "7293846150283747"): CommentPage? {
        val url = pcUrl("/luna/pc/comments", deviceId, installId).toHttpUrl().newBuilder()
            .addQueryParameter("group_id", trackId)
            .addQueryParameter("group_type", "0")
            .addQueryParameter("cursor", cursor)
            .addQueryParameter("count", count.toString())
            .addQueryParameter("image_strategy", "3")
            .addQueryParameter("sort_type", sortType)
            .build()
        val builder = Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "LunaPC/3.7.0(452316191)")
            .get()
        if (cookie.isNotBlank()) builder.header("Cookie", cookie.trim())
        val reply = execute(builder.build())
        if (reply.code !in 200..299) throw java.io.IOException("SODA_HTTP_${reply.code}")
        if (reply.body.isBlank()) return null
        val root = runCatching { JSONObject(reply.body) }.getOrNull() ?: return null
        if (root.has("status_code") && root.optInt("status_code", 0) != 0) return null
        return decodeComments(root)
    }

    /** 单条评论的回复列表（楼中楼翻页）：GET /luna/pc/comments/{comment_id}/replies。 */
    internal fun replies(cookie: String, trackId: String, commentId: String, cursor: String = "", count: Int = 20,
        deviceId: String = "7293846150283746", installId: String = "7293846150283747"): CommentPage? {
        if (commentId.isBlank()) return null
        val url = pcUrl("/luna/pc/comments/$commentId/replies", deviceId, installId).toHttpUrl().newBuilder()
            .addQueryParameter("cursor", cursor)
            .addQueryParameter("count", count.toString())
            .addQueryParameter("image_strategy", "3")
            .addQueryParameter("group_id", trackId)
            .addQueryParameter("group_type", "0")
            .build()
        val builder = Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "LunaPC/3.7.0(452316191)")
            .get()
        if (cookie.isNotBlank()) builder.header("Cookie", cookie.trim())
        val reply = execute(builder.build())
        if (reply.code !in 200..299) throw java.io.IOException("SODA_HTTP_${reply.code}")
        val root = runCatching { JSONObject(reply.body) }.getOrNull() ?: return null
        val status = root.optInt("status_code", root.optJSONObject("status_info")?.optInt("status_code", 0) ?: 0)
        if (status != 0) return null
        return decodeReplies(root)
    }

    /** 纯解析楼中楼响应（reply_infos / count / has_more / cursor）。 */
    internal fun decodeReplies(root: JSONObject): CommentPage {
        val data = root.optJSONObject("data")
        val rows = root.optArray("reply_infos") ?: root.optArray("replies")
            ?: data?.optArray("reply_infos") ?: data?.optArray("replies") ?: JSONArray()
        val items = ArrayList<Comment>()
        for (i in 0 until rows.length()) rows.optJSONObject(i)?.let { items.add(parseCommentRow(it)) }
        val total = root.optLong("total", 0L).takeIf { it > 0 }
            ?: root.optString("count").trim().toLongOrNull()?.takeIf { it > 0 }
            ?: items.size.toLong()
        val hasMore = root.optBoolean("has_more", root.optBoolean("hasMore", false))
        val cursor = cleanField(root.optString("cursor").ifBlank { root.optString("next_cursor") })
        return CommentPage(items, total, hasMore, cursor = cursor)
    }

    /** 发送评论 / 楼中楼回复：POST /luna/pc/comments/create。
     *  官方载荷：group_id, group_type=0, comment_type=0, hashtags=[], reply_id, reply_to_reply_id,
     *  reply_to_user_id, text, text_extra=[]；成功返回 created_comment（评论 id）。 */
    internal fun createComment(cookie: String, trackId: String, text: String, replyToCommentId: String = "",
        replyToReplyId: String = "", replyToUserId: String = "",
        deviceId: String = "7293846150283746", installId: String = "7293846150283747"): String {
        if (cookie.isBlank()) throw java.io.IOException("SODA_LOGIN_REQUIRED")
        val clean = text.trim()
        if (clean.isEmpty()) throw java.io.IOException("EMPTY_COMMENT")
        val body = JSONObject()
            .put("group_id", trackId)
            .put("group_type", 0)
            .put("comment_type", 0)
            .put("hashtags", JSONArray())
            .put("reply_id", replyToCommentId)
            .put("reply_to_reply_id", replyToReplyId)
            .put("reply_to_user_id", replyToUserId)
            .put("text", clean)
            .put("text_extra", JSONArray())
        val reply = postPc("/luna/pc/comments/create", body, cookie, deviceId, installId)
        val root = runCatching { JSONObject(reply.body) }.getOrNull() ?: throw java.io.IOException("SODA_COMMENT_FORMAT")
        val status = root.optInt("status_code", 0)
        if (status != 0) throw java.io.IOException("SODA_COMMENT_$status")
        val created = cleanField(root.optString("created_comment"))
        if (created.isBlank()) throw java.io.IOException("SODA_COMMENT_REJECTED")
        return created
    }

    /** 删除自己的评论：POST /luna/pc/comments/delete（{comment_id, reply_id}）。 */
    internal fun deleteComment(cookie: String, commentId: String, replyId: String = "",
        deviceId: String = "7293846150283746", installId: String = "7293846150283747"): Boolean {
        if (cookie.isBlank()) throw java.io.IOException("SODA_LOGIN_REQUIRED")
        val body = JSONObject().put("comment_id", commentId).put("reply_id", replyId)
        val reply = postPc("/luna/pc/comments/delete", body, cookie, deviceId, installId)
        val root = runCatching { JSONObject(reply.body) }.getOrNull() ?: throw java.io.IOException("SODA_COMMENT_FORMAT")
        val status = root.optInt("status_code", 0)
        if (status != 0) throw java.io.IOException("SODA_COMMENT_$status")
        return cleanField(root.optString("deleted_comment")).isNotBlank() || cleanField(root.optString("deleted_reply")).isNotBlank()
    }

    /** 点赞 / 取消点赞：POST /luna/pc/comments/action（type=1 点赞，type=3 取消）。 */
    internal fun commentAction(cookie: String, trackId: String, commentId: String, replyId: String, liked: Boolean,
        deviceId: String = "7293846150283746", installId: String = "7293846150283747"): Boolean {
        if (cookie.isBlank()) throw java.io.IOException("SODA_LOGIN_REQUIRED")
        val body = JSONObject()
            .put("comment_id", commentId)
            .put("reply_id", replyId)
            .put("group_id", trackId)
            .put("type", if (liked) 1 else 3)
            .put("scene_name", "comment_detail")
        val reply = postPc("/luna/pc/comments/action", body, cookie, deviceId, installId)
        val root = runCatching { JSONObject(reply.body) }.getOrNull() ?: throw java.io.IOException("SODA_COMMENT_FORMAT")
        val status = root.optInt("status_code", 0)
        if (status != 0) throw java.io.IOException("SODA_COMMENT_$status")
        return cleanField(root.optString("liked_comment")).isNotBlank()
    }

    private fun parseCommentRow(row: JSONObject): Comment {
        val user = row.optJSONObject("user") ?: row.optJSONObject("user_info") ?: row.optJSONObject("author") ?: JSONObject()
        val avatarObj = user.optJSONObject("medium_avatar_url")
        val avatar = CatalogClient.sodaCover(avatarObj) ?: CatalogClient.sodaCover(user.optJSONObject("thumb_avatar_url"))
            ?: cleanAvatar(user.optString("avatar_url").ifBlank { user.optString("avatar") })
        val rawTime = when {
            row.has("time_created") -> row.optLong("time_created", 0L)
            row.has("timestamp") -> row.optLong("timestamp", 0L)
            row.has("create_time") -> row.optLong("create_time", 0L)
            row.has("create_timestamp") -> row.optLong("create_timestamp", 0L)
            else -> row.optLong("createAt", 0L)
        }
        val timestamp = rawTime * (if (rawTime in 1..9_999_999_999L) 1000L else 1L)
        val text = cleanField(row.optString("content").ifBlank { row.optString("text") })
        val images = ArrayList<String>()
        val imageList = row.optArray("image_list")
        if (imageList != null) for (i in 0 until imageList.length()) {
            val item = imageList.optJSONObject(i) ?: continue
            val url = CatalogClient.sodaCover(item.optJSONObject("medium_url"))
                ?: CatalogClient.sodaCover(item.optJSONObject("origin_url"))
                ?: ""
            if (url.isNotBlank()) images.add(url)
        }
        val childRows = row.optArray("reply_comments") ?: row.optArray("replies")
        val children = ArrayList<Comment>()
        if (childRows != null) for (i in 0 until childRows.length()) {
            childRows.optJSONObject(i)?.let { children.add(parseCommentRow(it)) }
        }
        return Comment(
            id = cleanField(row.optString("id").ifBlank { row.optString("comment_id").ifBlank { row.optString("cid") } }),
            userName = cleanField(user.optString("nickname").ifBlank { user.optString("name") }),
            avatar = avatar,
            content = text,
            likeCount = row.optLong("count_digged", row.optLong("like_count", row.optLong("likeCount", row.optLong("digg_count", row.optLong("favorite_count", 0L))))),
            timeText = "",
            timestamp = timestamp,
            replyCount = row.optInt("count_reply", row.optInt("reply_count", row.optInt("comment_count", 0))),
            ipLocation = cleanField(row.optString("ip_label")),
            hot = row.optBoolean("featured", false),
            imageUrl = images.firstOrNull().orEmpty(),
            images = images,
            userId = cleanField(user.optString("id").ifBlank { user.optString("user_id") }),
            replies = children,
            liked = row.optBoolean("user_digged", row.optBoolean("digged", false)),
        )
    }

    /** 纯解析：兼容官方字段（count_digged/time_created/count_reply/ip_label/image_list/reply_comments）
     *  与旧版/备用字段（comment_id/text/digg_count/reply_count/timestamp/total_count/next_cursor）。 */
    internal fun decodeComments(root: JSONObject): CommentPage {
        val rows = root.optArray("comments") ?: root.optArray("data") ?: root.optArray("comment_list") ?: JSONArray()
        val items = ArrayList<Comment>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val comment = parseCommentRow(row)
            if (comment.content.isBlank() && comment.id.isBlank() && comment.images.isEmpty()) continue
            items.add(comment)
        }
        val total = root.optLong("total", 0L).takeIf { it > 0 }
            ?: root.optLong("total_count", 0L).takeIf { it > 0 }
            ?: root.optString("count").trim().toLongOrNull()?.takeIf { it > 0 }
            ?: root.optLong("count", 0L).takeIf { it > 0 }
            ?: items.size.toLong()
        val hasMore = root.optBoolean("has_more", root.optBoolean("hasMore", false))
        val next = cleanField(root.optString("cursor").ifBlank { root.optString("next_cursor") })
        return CommentPage(items, total, hasMore, nextOffset = 0, cursor = next)
    }

    private fun JSONObject.optArray(key: String): JSONArray? = if (opt(key) is JSONArray) optJSONArray(key) else null

    private fun cleanAvatar(raw: String): String {
        val v = raw.trim()
        return when {
            v.startsWith("//") -> "https:$v"
            v.startsWith("http://") -> "https://" + v.removePrefix("http://")
            v.startsWith("https://") -> v
            else -> ""
        }
    }

    internal fun decodeRecentlyPlayed(root: JSONObject): List<Song> {
        val rows = root.optJSONArray("media") ?: return emptyList()
        val out = ArrayList<Song>()
        for (i in 0 until rows.length()) {
            val entity = rows.optJSONObject(i)?.optJSONObject("entity") ?: continue
            val track = entity.optJSONObject("track") ?: entity.optJSONObject("track_wrapper")?.optJSONObject("track") ?: continue
            CatalogClient.sodaSong(track)?.let { out.add(it) }
        }
        return out.distinctBy { it.key }
    }

    /**
     * 账号/公开歌单曲目：POST /luna/playlist/detail（游标分页，cursor 为已取条数）。
     * 响应 media_resources[].entity.track_wrapper.track；has_more + next_cursor 决定续页。
     */
    internal fun playlistDetail(cookie: String, playlistId: String, offset: Int,
        deviceId: String = "7293846150283746", installId: String = "7293846150283747"): CloudPage<Song> {
        require(Regex("[0-9]{10,22}").matches(playlistId) && offset >= 0)
        val body = JSONObject().put("playlist_id", playlistId).put("playlist_type", 1).put("cursor", offset).put("count", 20)
        val reply = postPc("/luna/playlist/detail", body, cookie, deviceId, installId)
        return decodePlaylistDetail(JSONObject(reply.body), offset)
    }

    /** 以服务端游标为准。短页和整页不可见的曲目都可能有下一页。 */
    internal fun decodePlaylistDetail(root: JSONObject, offset: Int): CloudPage<Song> {
        val page = root.optJSONObject("data") ?: root
        val rows = page.optJSONArray("media_resources") ?: JSONArray()
        val distinct = (0 until rows.length()).mapNotNull { i ->
            rows.optJSONObject(i)?.let(::mediaTrack)
        }.distinctBy { it.key }
        val cursor = page.optInt("next_cursor", root.optInt("next_cursor", -1))
        val next = if (cursor >= 0) cursor else offset + rows.length()
        val total = page.optInt("total", root.optInt("total", -1)).takeIf { it >= 0 }
            ?: page.optJSONObject("playlist")?.optInt("count_tracks", -1)?.takeIf { it >= 0 }
        val more = page.optBoolean("has_more", root.optBoolean("has_more", total != null && next < total)) && next > offset
        return CloudPage(distinct, maxOf(offset, next), more, total)
    }

    internal fun mediaTrack(row: JSONObject): Song? {
        val entity = row.optJSONObject("entity")
        val track = entity?.optJSONObject("track_wrapper")?.optJSONObject("track")
            ?: entity?.optJSONObject("track")
            ?: row.optJSONObject("track_wrapper")?.optJSONObject("track")
            ?: row.optJSONObject("track")
            ?: return null
        return CatalogClient.sodaSong(track)
    }

    /** 听歌模式（场景）列表；匿名与登录态均可用。 */
    internal fun feedModes(cookie: String, deviceId: String = "7293846150283746", installId: String = "7293846150283747"): List<SodaScene> {
        val reply = postPc("/luna/pc/feed/mode", JSONObject(), cookie, deviceId, installId)
        val root = JSONObject(reply.body)
        val blocks = root.optJSONArray("feed_mode_block") ?: return emptyList()
        val out = LinkedHashMap<String, SodaScene>()
        for (b in 0 until blocks.length()) {
            val rows = blocks.optJSONObject(b)?.optJSONArray("feed_mode") ?: continue
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                if (row.optString("type") != "scene_mode") continue
                val scene = row.optJSONObject("entity")?.optJSONObject("feed_scene_mode") ?: continue
                val id = scene.optString("scene_mode_id").takeIf { it.isNotBlank() && it != "0" } ?: continue
                val title = row.optString("text").ifBlank { row.optString("title") }.ifBlank { row.optString("name") }
                if (title.isBlank()) continue
                fun coverOf(info: JSONObject?): String {
                    if (info == null) return ""
                    val urls = info.optJSONArray("urls") ?: info.optJSONArray("url_list")
                    val uri = info.optString("uri").ifBlank { info.optString("url") }
                    val prefix = if (urls != null && urls.length() > 0) CatalogClient.safeHttps(urls.optString(0))?.toString().orEmpty() else ""
                    if (prefix.isNotBlank() && uri.isNotBlank() && !uri.startsWith("http")) return prefix + uri
                    if (uri.startsWith("http")) return CatalogClient.safeHttps(uri)?.toString().orEmpty()
                    return listOf("url", "cover", "pic", "image", "icon").firstNotNullOfOrNull { k ->
                        row.optString(k).takeIf { it.isNotBlank() }?.let { CatalogClient.safeHttps(it)?.toString() }
                    }.orEmpty()
                }
                val img = listOfNotNull(
                    row.optJSONObject("url_info"), scene.optJSONObject("url_info"),
                    row.optJSONObject("urlInfo"), scene.optJSONObject("urlInfo"),
                ).firstNotNullOfOrNull { coverOf(it).takeIf(String::isNotBlank) }.orEmpty()
                out.putIfAbsent(id, SodaScene(id, title, img))
            }
        }
        return out.values.toList()
    }

    /**
     * 个性化推荐队列：POST /luna/pc/feed/song-tab。
     * mode："" 为默认「推荐」；"familiar"/"fresh" 为偏好模式；"scene:<id>" 为场景听歌模式。
     * played 是本次队列已播曲目（服务端据此去重与续推），count 为第几批（从 1 开始）。
     * firstUseTime / firstRequest 仅在默认推荐模式下发：设备首次使用时间（秒）与是否首次请求。
     */
    internal fun feed(
        cookie: String, mode: String, played: List<Song>, count: Int,
        deviceId: String = "7293846150283746", installId: String = "7293846150283747",
        firstUseTime: Long = System.currentTimeMillis() / 1000L, firstRequest: Boolean = false,
    ): SodaFeedPage = feedCore(cookie, mode,
        played.distinctBy { it.key }.mapNotNull { s -> s.uri.substringAfterLast('/').takeIf { it.isNotBlank() }?.let { it to (s.duration / 1000L).coerceAtLeast(0L) } },
        count, deviceId, installId, firstUseTime, firstRequest)

    /** 同 feed，但只带已出现曲目的 media_id（供 Feed 队列按 seen key 续拉）。 */
    internal fun feedIds(
        cookie: String, mode: String, playedIds: List<String>, count: Int,
        deviceId: String = "7293846150283746", installId: String = "7293846150283747",
        firstUseTime: Long = System.currentTimeMillis() / 1000L, firstRequest: Boolean = false,
    ): SodaFeedPage = feedCore(cookie, mode, playedIds.filter { it.isNotBlank() }.map { it to 0L },
        count, deviceId, installId, firstUseTime, firstRequest)

    private fun feedCore(
        cookie: String, mode: String, playedRows: List<Pair<String, Long>>, count: Int,
        deviceId: String, installId: String, firstUseTime: Long, firstRequest: Boolean,
    ): SodaFeedPage {
        val body = JSONObject()
        val preference = when {
            mode.startsWith("scene:") -> JSONObject().put("scene_mode_id", mode.removePrefix("scene:").toLongOrNull()
                ?: return SodaFeedPage(emptyList(), false, "", -1, "场景参数无效"))
            mode == "familiar" || mode == "fresh" -> JSONObject().put("preference_mode", mode)
            else -> null
        }
        if (preference != null) body.put("feed_preference", preference)
        val rows = JSONArray()
        playedRows.takeLast(30).forEach { (rawId, seconds) ->
            if (rawId.isNotBlank()) rows.put(JSONObject()
                .put("type", "track").put("media_id", rawId)
                .put("duration", seconds.coerceAtLeast(0L))
                .put("played_mills", -1))
        }
        body.put("played_media", rows)
        body.put("is_first_request", count <= 1)
        body.put("is_did_first_request", firstRequest)
        if (preference == null) body.put("did_first_use_time", firstUseTime.coerceAtLeast(1L))
        body.put("feed_counts", JSONObject().put("mix_session_count", count.coerceAtLeast(1)))
        val reply = postPc("/luna/pc/feed/song-tab", body, cookie, deviceId, installId)
        val root = JSONObject(reply.body)
        val status = root.optInt("status_code", 0)
        if (status != 0) {
            val msg = root.optJSONObject("status_info")?.optString("status_msg").orEmpty().ifBlank { "汽水未返回推荐歌曲" }
            return SodaFeedPage(emptyList(), false, "", status, msg)
        }
        val data = root.optJSONObject("data") ?: root
        val items = data.optJSONArray("items") ?: root.optJSONArray("items") ?: JSONArray()
        val songs = ArrayList<Song>()
        for (i in 0 until items.length()) {
            val row = items.optJSONObject(i) ?: continue
            mediaTrack(row)?.let { songs.add(it) }
        }
        return SodaFeedPage(
            songs = songs.distinctBy { it.key },
            hasMore = data.optBoolean("has_more", root.optBoolean("has_more", songs.isNotEmpty())),
            sessionId = data.optString("session_id").ifBlank { root.optString("session_id") },
            status = 0,
            message = "",
        )
    }
    // ── 播放记录 / 收藏回传（对齐 Sollin 汽水插件 1.4.13 的 PC 通道与 applog）──

    @Volatile internal var mcsUrl: String = "https://mcs.zijieapi.com/v1/json"
    private const val UA_PC_REPORT = "LunaPC/3.3.0(359450208)"
    private const val UA_WEB_REPORT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private const val SODA_APPLOG_APP_ID = "386088"
    private const val SODA_APPLOG_CALLER = "luna.desktop.client"
    private const val SODA_APPLOG_CHANNEL = "official"
    private const val SODA_APPLOG_VERSION = "3.8.0"
    private val SODA_AUTH_CODES = setOf(28001003, 28001007, 28001008, 10007, 401, 10010, 20001, 1000003)

    /** 汽水 PC 上报接口 query（插件口径：iid=deviceId，version_code=30030000）。 */
    private fun pcReportUrl(path: String, deviceId: String): String =
        "$apiBase$path?aid=$AID&iid=${encode(deviceId)}&version_code=30030000&device_platform=windows"

    /** 插件口径的 PC JSON 请求：只有带 Cookie 时才附加 X-SS-STUB（body MD5 大写）；返回解析后的 JSON，失败返回 null。 */
    private fun pcReportPost(path: String, body: JSONObject?, cookie: String, deviceId: String): JSONObject? {
        val payload = body?.toString()
        val builder = Request.Builder().url(pcReportUrl(path, deviceId))
            .header("Accept", "application/json")
            .header("User-Agent", UA_PC_REPORT)
        if (payload != null) {
            builder.header("Content-Type", "application/json")
            if (cookie.isNotBlank()) builder.header("X-SS-STUB", md5Hex(payload))
        }
        if (cookie.isNotBlank()) builder.header("Cookie", cookie.trim())
        builder.method(if (payload != null) "POST" else "GET", payload?.toRequestBody(jsonMedia))
        return runCatching { execute(builder.build()) }.getOrNull()?.let { reply ->
            if (reply.body.isBlank()) null else runCatching { JSONObject(reply.body) }.getOrNull()
        }
    }

    /** 汽水 PC 业务码是否表示登录态失效（对齐插件 isSodaPcAuthExpired）。 */
    internal fun isSodaPcAuthExpired(json: JSONObject?): Boolean {
        if (json == null) return false
        val info = json.optJSONObject("status_info")
        val sc = listOf("status_code", "code", "error_code").firstNotNullOfOrNull { key ->
            json.opt(key)?.let { raw -> (raw as? Number)?.toInt() ?: raw.toString().trim().toIntOrNull() }
        } ?: info?.optInt("status_code", 0) ?: 0
        if (sc in SODA_AUTH_CODES) return true
        val msg = listOf("message", "status_msg", "prompts").firstNotNullOfOrNull { json.optString(it).takeIf(String::isNotBlank) }
            ?: info?.optString("status_msg").orEmpty()
        return Regex("未登录|登录.*失效|登录.*过期|not\\s*login|session.*expired|auth.*expired", RegexOption.IGNORE_CASE).containsMatchIn(msg)
    }

    private fun sodaPcStatus(json: JSONObject?): Int {
        val info = json?.optJSONObject("status_info")
        for (key in listOf("status_code", "code")) {
            val raw = json?.opt(key) ?: continue
            (raw as? Number)?.toInt()?.let { return it }
            raw.toString().trim().toIntOrNull()?.let { return it }
        }
        return info?.optInt("status_code", 0) ?: 0
    }

    private fun sodaPcMessage(json: JSONObject?): String {
        val info = json?.optJSONObject("status_info")
        return listOf("message", "status_msg").firstNotNullOfOrNull { json?.optString(it)?.takeIf(String::isNotBlank) }
            ?: info?.optString("status_msg").orEmpty()
    }

    /**
     * 最近播放写入：优先 `POST /luna/me/recently-played {track_ids:[id]}`（AppendRecentPlayedTracks，
     * 公开实测可回读落地）；旧 `/luna/pc/me/recently-played-media` 保留为兼容回退。
     */
    internal fun reportRecentlyPlayed(cookie: String, deviceId: String, songId: String): Boolean {
        if (cookie.isBlank() || songId.isBlank()) return false
        val tracks = pcReportPost("/luna/me/recently-played",
            JSONObject().put("track_ids", JSONArray().put(songId)), cookie, deviceId)
        if (tracks != null) {
            if (isSodaPcAuthExpired(tracks)) return false
            if (sodaPcStatus(tracks) == 0) return true
        }
        val body = JSONObject().put("media", JSONArray().put(JSONObject().put("id", songId).put("type", "track")))
        val json = pcReportPost("/luna/pc/me/recently-played-media", body, cookie, deviceId) ?: return false
        return !isSodaPcAuthExpired(json) && sodaPcStatus(json) == 0
    }

    /** 播放行为打点：POST /luna/pc/action `{actions:[{action_type:"play", item_type:"track", item_id, ...}]}`。 */
    internal fun actionPlay(cookie: String, deviceId: String, songId: String): Boolean {
        if (cookie.isBlank() || songId.isBlank()) return false
        val action = JSONObject().apply {
            put("action_type", "play"); put("item_type", "track"); put("item_id", songId)
            put("scene_name", ""); put("queue_type", ""); put("sub_queue_type", "")
            put("is_collected", false); put("need_report_feed", false); put("feed_request_id", "")
            put("is_listen_video", false)
        }
        val json = pcReportPost("/luna/pc/action", JSONObject().put("actions", JSONArray().put(action)), cookie, deviceId) ?: return false
        return !isSodaPcAuthExpired(json) && sodaPcStatus(json) == 0
    }

    /** 红心回传：PC 收藏/取消收藏接口（不依赖 open SDK 的 ticket/guardKey）。失败抛 IOException，消息为平台文案。 */
    internal fun setFavorite(cookie: String, deviceId: String, songId: String, liked: Boolean) {
        if (cookie.isBlank() || songId.isBlank()) throw java.io.IOException("SODA_LOGIN_REQUIRED")
        val path = if (liked) "/luna/pc/me/collection/media" else "/luna/pc/me/collection/media/delete"
        val media = JSONArray().put(JSONObject().put("id", songId).put("type", "track"))
        val payload = if (liked) JSONObject().put("scene", "").put("media", media) else JSONObject().put("media", media)
        val json = pcReportPost(path, payload, cookie, deviceId) ?: throw java.io.IOException("SODA_NETWORK")
        if (isSodaPcAuthExpired(json)) throw java.io.IOException("SODA_AUTH_EXPIRED")
        val sc = sodaPcStatus(json)
        if (sc != 0) throw java.io.IOException(sodaPcMessage(json).ifBlank { "SODA_$sc" })
    }

    // ── 全量云端写：歌单 CRUD / 收藏 / 关注（PC 通道，参考 Yinxe/qishui-api 实测通过的接口）──

    private fun sodaWrite(cookie: String, deviceId: String, path: String, body: JSONObject, allowMissingStatus: Boolean = false): JSONObject {
        if (cookie.isBlank()) throw java.io.IOException("SODA_LOGIN_REQUIRED")
        val json = pcReportPost(path, body, cookie, deviceId) ?: throw java.io.IOException("SODA_NETWORK")
        if (isSodaPcAuthExpired(json)) throw java.io.IOException("SODA_AUTH_EXPIRED")
        if (!allowMissingStatus) {
            val sc = sodaPcStatus(json)
            if (sc != 0) throw java.io.IOException(sodaPcMessage(json).ifBlank { "SODA_$sc" })
        }
        return json
    }

    private fun sodaTrackMedia(ids: List<String>): JSONArray = JSONArray().apply {
        ids.map { it.trim() }.filter { it.isNotBlank() }.distinct().forEach { id ->
            put(JSONObject().put("id", id).put("type", "track"))
        }
    }

    /** 新建自建歌单：POST /luna/pc/me/playlist `{name, is_private}`，返回新歌单 id。 */
    internal fun createPlaylist(cookie: String, deviceId: String, name: String, isPrivate: Boolean = false): String {
        val title = name.trim()
        if (title.isEmpty()) throw java.io.IOException("SODA_EMPTY_NAME")
        val json = sodaWrite(cookie, deviceId, "/luna/pc/me/playlist", JSONObject().put("name", title).put("is_private", isPrivate))
        val pl = json.optJSONObject("playlist")
        val id = (pl?.optString("id").orEmpty().ifBlank { json.optString("playlist_id") }).trim()
        if (!Regex("[0-9]{10,22}").matches(id)) throw java.io.IOException("SODA_PLAYLIST_ID")
        return id
    }

    /** 修改自建歌单名称等：POST /luna/pc/me/playlist/update；紧跟建单改名可能返回 1000014，自动重试一次。 */
    internal fun updatePlaylist(
        cookie: String, deviceId: String, playlistId: String, name: String? = null,
        description: String? = null, isPrivate: Boolean? = null, coverUri: String? = null,
    ): Boolean {
        if (playlistId.isBlank()) return false
        val body = JSONObject().put("playlist_id", playlistId)
        if (name != null) body.put("name", name)
        if (description != null) body.put("description", description)
        if (isPrivate != null) body.put("is_private", isPrivate)
        if (coverUri != null) body.put("cover_uri", coverUri)
        var lastMessage = "SODA_UPDATE_FAILED"
        repeat(2) {
            val json = pcReportPost("/luna/pc/me/playlist/update", body, cookie, deviceId) ?: throw java.io.IOException("SODA_NETWORK")
            if (isSodaPcAuthExpired(json)) throw java.io.IOException("SODA_AUTH_EXPIRED")
            val sc = sodaPcStatus(json)
            if (sc == 0) return true
            lastMessage = sodaPcMessage(json).ifBlank { "SODA_$sc" }
            if (sc != 1000014) throw java.io.IOException(lastMessage)
        }
        throw java.io.IOException(lastMessage)
    }

    /** 删除自建歌单：POST /luna/pc/me/playlist/delete；响应可能没有 status_code，以 deleted_playlists 为准。 */
    internal fun deletePlaylist(cookie: String, deviceId: String, playlistIds: List<String>): Boolean {
        val ids = playlistIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return false
        val body = JSONObject().put("playlist_ids", JSONArray().apply { ids.forEach { put(it) } })
        val json = pcReportPost("/luna/pc/me/playlist/delete", body, cookie, deviceId) ?: return false
        if (isSodaPcAuthExpired(json)) throw java.io.IOException("SODA_AUTH_EXPIRED")
        val deleted = json.optJSONArray("deleted_playlists")
        if (deleted != null) {
            val got = (0 until deleted.length()).mapNotNull { deleted.optString(it).takeIf(String::isNotBlank) }.toSet()
            return ids.any { it in got } || (got.isEmpty() && sodaPcStatus(json) == 0)
        }
        return sodaPcStatus(json) == 0
    }

    internal fun deletePlaylist(cookie: String, deviceId: String, playlistId: String): Boolean =
        deletePlaylist(cookie, deviceId, listOf(playlistId))

    /** 自建歌单加歌：POST /luna/pc/me/playlist/media/append `{playlist_id, media:[{id,type:"track"}]}`。 */
    internal fun appendPlaylistMedia(cookie: String, deviceId: String, playlistId: String, songIds: List<String>): Boolean {
        val media = sodaTrackMedia(songIds)
        if (playlistId.isBlank() || media.length() == 0) return false
        val body = JSONObject().put("playlist_id", playlistId).put("media", media)
        sodaWrite(cookie, deviceId, "/luna/pc/me/playlist/media/append", body)
        return true
    }

    /** 自建歌单移除歌曲：POST /luna/pc/me/playlist/media/delete。 */
    internal fun removePlaylistMedia(cookie: String, deviceId: String, playlistId: String, songIds: List<String>): Boolean {
        val media = sodaTrackMedia(songIds)
        if (playlistId.isBlank() || media.length() == 0) return false
        val body = JSONObject().put("playlist_id", playlistId).put("media", media)
        sodaWrite(cookie, deviceId, "/luna/pc/me/playlist/media/delete", body)
        return true
    }

    /** 收藏/取消收藏歌单：PC `/luna/pc/me/collection/playlist(/delete)`。 */
    internal fun collectPlaylists(cookie: String, deviceId: String, playlistIds: List<String>, collect: Boolean): Boolean {
        val ids = playlistIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return false
        val path = if (collect) "/luna/pc/me/collection/playlist" else "/luna/pc/me/collection/playlist/delete"
        sodaWrite(cookie, deviceId, path, JSONObject().put("playlist_ids", JSONArray().apply { ids.forEach { put(it) } }))
        return true
    }

    /** 收藏/取消收藏曲目：`/luna/me/collection/track(/delete)` `{track_ids}`。 */
    internal fun collectTracks(cookie: String, deviceId: String, trackIds: List<String>, collect: Boolean): Boolean {
        val ids = trackIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return false
        val path = if (collect) "/luna/me/collection/track" else "/luna/me/collection/track/delete"
        sodaWrite(cookie, deviceId, path, JSONObject().put("track_ids", JSONArray().apply { ids.forEach { put(it) } }))
        return true
    }

    /** 收藏/取消收藏专辑：PC `/luna/pc/me/collection/album(/delete)` `{album_ids}`。 */
    internal fun collectAlbums(cookie: String, deviceId: String, albumIds: List<String>, collect: Boolean): Boolean {
        val ids = albumIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return false
        val path = if (collect) "/luna/pc/me/collection/album" else "/luna/pc/me/collection/album/delete"
        sodaWrite(cookie, deviceId, path, JSONObject().put("album_ids", JSONArray().apply { ids.forEach { put(it) } }))
        return true
    }

    /** 关注/收藏艺人：PC `/luna/pc/me/collection/artist(/delete)` `{artist_ids}`。 */
    internal fun collectArtists(cookie: String, deviceId: String, artistIds: List<String>, collect: Boolean): Boolean {
        val ids = artistIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return false
        val path = if (collect) "/luna/pc/me/collection/artist" else "/luna/pc/me/collection/artist/delete"
        sodaWrite(cookie, deviceId, path, JSONObject().put("artist_ids", JSONArray().apply { ids.forEach { put(it) } }))
        return true
    }

    /** 关注/取关用户：PC `/luna/pc/me/follow` / `/luna/pc/me/unfollow` `{user_id}`。 */
    internal fun followUser(cookie: String, deviceId: String, userId: String, follow: Boolean): Boolean {
        val id = userId.trim()
        if (id.isEmpty()) return false
        sodaWrite(cookie, deviceId, if (follow) "/luna/pc/me/follow" else "/luna/pc/me/unfollow", JSONObject().put("user_id", id))
        return true
    }

    /** 秒数格式化（对齐 formatSodaSeconds）：≤0 为 "0"；保留 3 位小数并去掉整数值的小数点。 */
    internal fun formatSodaSeconds(sec: Double): String {
        if (!sec.isFinite() || sec <= 0.0) return "0"
        val rounded = Math.round(sec * 1000.0) / 1000.0
        return if (rounded == Math.rint(rounded)) Math.round(rounded).toString() else rounded.toString()
    }

    internal fun mapSodaEndReason(reason: String): String = when (reason.lowercase()) {
        "finished" -> "finished"
        "pause" -> "pause"
        "previous" -> "previous"
        "change_queue" -> "change_queue"
        else -> "next"
    }

    internal fun sodaApplogEvent(name: String, params: JSONObject, timeSec: Long = System.currentTimeMillis() / 1000L): JSONObject =
        JSONObject().put("event", name).put("params", params.toString()).put("time", timeSec)

    internal fun sodaPlayEvent(songId: String): JSONObject = sodaApplogEvent("audio_play", JSONObject().apply {
        put("group_type", "track"); put("group_id", songId); put("media_type", "track")
    })

    internal fun sodaProgressEvent(songId: String, positionMs: Long, durationMs: Long): JSONObject = sodaApplogEvent("player_metrics", JSONObject().apply {
        put("group_type", "track"); put("group_id", songId); put("media_type", "track")
        put("type", "progressed"); put("extra_data", formatSodaSeconds(positionMs / 1000.0))
        put("duration", durationMs.coerceAtLeast(0L) / 1000.0)
    })

    /** 播完/切歌事件序列（对齐插件 end 分支）：audio_over，非 pause 再加 audio_finish 与 player_metrics。 */
    internal fun sodaEndEvents(songId: String, reason: String, playedMs: Long, durationMs: Long): JSONArray {
        val status = mapSodaEndReason(reason)
        val durSec = durationMs.coerceAtLeast(0L) / 1000.0
        val totalMs = Math.max(1.0, durSec * 1000.0)
        val pct = (playedMs / totalMs).coerceIn(0.0, 1.0)
        val events = JSONArray()
        events.put(sodaApplogEvent("audio_over", JSONObject().apply {
            put("group_type", "track"); put("group_id", songId); put("media_type", "track")
            put("duration", playedMs); put("duration_pct", pct); put("audio_over_status", status)
        }))
        if (status != "pause") {
            events.put(sodaApplogEvent("audio_finish", JSONObject().apply {
                put("group_type", "track"); put("group_id", songId); put("media_type", "track")
                put("duration", playedMs); put("duration_pct", pct); put("audio_finish_status", status)
                put("foreground_dur", playedMs); put("background_dur", 0)
                put("is_lyrics_move", 0); put("is_progress_bar_move", 0)
            }))
            events.put(sodaApplogEvent("player_metrics", JSONObject().apply {
                put("group_type", "track"); put("group_id", songId); put("media_type", "track")
                put("type", "finish"); put("engine_version", "v4"); put("cost", playedMs)
                put("duration", durSec); put("extra_data", "")
            }))
        }
        return events
    }

    /** 构造 mcs applog 请求体（纯函数，便于单测断言字段）。 */
    internal fun sodaApplogBody(deviceId: String, userId: String, isPlaying: Boolean, events: JSONArray): String {
        val id = userId.trim()
        val loggedIn = id.isNotEmpty()
        val custom = JSONObject().apply {
            put("pc_channel", SODA_APPLOG_CHANNEL); put("is_playing", if (isPlaying) 1 else 0)
            put("background_type", "foreground"); put("user_login_status", if (loggedIn) 1 else 0)
        }
        return JSONObject().apply {
            put("caller", SODA_APPLOG_CALLER)
            put("user", JSONObject().apply {
                put("user_unique_id", deviceId); put("user_type", 12); put("user_id", id)
                put("user_is_auth", loggedIn); put("user_is_login", loggedIn); put("device_id", deviceId)
            })
            put("header", JSONObject().apply {
                put("app_id", SODA_APPLOG_APP_ID); put("app_channel", SODA_APPLOG_CHANNEL)
                put("channel", SODA_APPLOG_CHANNEL); put("pc_channel", SODA_APPLOG_CHANNEL)
                put("app_version", SODA_APPLOG_VERSION); put("os_name", "android"); put("os_version", "13")
                put("ab_version", ""); put("resolution", ""); put("custom", custom.toString())
            })
            put("events", events)
        }.toString()
    }

    /** 发送 applog 到 mcs：HTTP 2xx~3xx 视为成功。 */
    internal fun sendSodaApplog(deviceId: String, userId: String, isPlaying: Boolean, events: JSONArray): Boolean {
        if (events.length() == 0) return false
        val bodyStr = sodaApplogBody(deviceId, userId, isPlaying, events)
        val request = Request.Builder().url(mcsUrl)
            .header("Content-Type", "application/json")
            .header("X-SS-STUB", md5Hex(bodyStr))
            .header("User-Agent", UA_WEB_REPORT)
            .post(bodyStr.toRequestBody(jsonMedia))
            .build()
        return runCatching { execute(request).code in 200..399 }.getOrDefault(false)
    }
}
