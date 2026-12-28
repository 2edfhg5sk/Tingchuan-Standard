// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.content.Context
import btm.m.auraplayer.AuraApplication
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

internal const val BD = "bodian"
internal const val KW = "kuwo"
/** 波点「我的喜欢」不是账号歌单接口返回的条目，用固定标识占位。 */
internal const val BODIAN_LIKED_ID = "liked"
internal val bodianPattern = Regex("[0-9]{1,20}")
internal val kuwoPattern = Regex("[0-9]{1,20}")

/** 账号资料与会员状态。member 为 null 表示未能确认，不等于非会员。 */
internal data class CatalogProfile(val name: String, val avatar: String, val member: Boolean?, val expires: String)

private fun expireText(millis: Long): String = runCatching {
    java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
}.getOrDefault("")

/** One public collection (chart or playlist) offered by a catalog platform. */
// The legacy nested CDN host has a mismatching TLS certificate. Keep the same image path on the primary CDN.
internal fun catalogArt(raw:String):String {
    val url=CatalogClient.safeHttps(raw.trim().replaceFirst("http://","https://")) ?: return ""
    return if(url.host=="img1.kwcdn.kuwo.cn") url.newBuilder().host("img1.kuwo.cn").build().toString() else url.toString()
}

internal data class BodianGroup(
    val index: Int, val title: String, val recName: String, val cover: String,
    val module: Int = 1, val preview: List<Song> = emptyList(),
) {
    val daily get() = module == 1 && title == "潮趣日推"
    // Both shelves number their cards from zero. Keep the original index for the server.
    val slot get() = if (module == 1) index else index + 1000
    fun inlineDaily() = if (daily) dailySnapshot(preview) else emptyList()
}
internal enum class BodianStation(val module: Int) { ENCOUNTER(3), FAVORITE(10) }
internal data class BodianModule(val title:String, val songs:List<Song>)
internal data class CatalogShelf(val id: String, val title: String, val cover: String, val count: Int? = null, val editorial: Boolean = false)

/** 波点 GET 查询串编码：与 Python urllib.parse.urlencode 对齐（空格转 +，保留 A-Za-z0-9_.-~，其余 %XX 大写）。 */
internal fun bodianEncode(value: String): String {
    val hex = "0123456789ABCDEF"
    val out = StringBuilder()
    for (byte in value.toByteArray(Charsets.UTF_8)) {
        val code = byte.toInt() and 0xFF
        val ch = code.toChar()
        when {
            ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch in "_.-~" -> out.append(ch)
            code == 0x20 -> out.append('+')
            else -> out.append('%').append(hex[code shr 4]).append(hex[code and 15])
        }
    }
    return out.toString()
}

private fun md5Hex(text: String): String = java.security.MessageDigest.getInstance("MD5")
    .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

/**
 * 与 MIT 参考实现 PyBodian `_query_sign` 一致：
 * MD5("kuwotest" + URL 编码后整串的字母数字排序拼接 [+ MD5(body + "kuwotest")] + path)。
 * GET 无 body，只取第一段；排序对象是编码后整串中的字符，不是参数名。
 */
internal fun bodianSign(path: String, args: List<Pair<String, String>>, body: String = ""): String {
    val query = args.joinToString("&") { bodianEncode(it.first) + "=" + bodianEncode(it.second) }
    val digits = query.filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' }.toCharArray()
    digits.sort()
    var seed = "kuwotest" + digits.concatToString()
    if (body.isNotEmpty()) seed += md5Hex(body + "kuwotest")
    return md5Hex(seed + path)
}

/** 已登录请求追加 query 级 uid/token/timestamp(毫秒) 与 sign，官方客户端（Flutter 包内含 kuwotest 盐）按此校验。 */
internal fun bodianSigned(path: String, args: List<Pair<String, String>>, session: String, now: Long, body: String = ""): List<Pair<String, String>> {
    val base = args + listOf(
        "uid" to session.substringBefore(':'),
        "token" to session.substringAfter(':'),
        "timestamp" to now.toString(),
    )
    return base + ("sign" to bodianSign(path, base, body))
}

/** 与 JS `JSON.stringify` 语义对齐的递归排序序列化（键按字典序），用于波点写入 body 参与签名。 */
internal fun bodianSortedJson(value: Any?): String = when (value) {
    null, JSONObject.NULL -> "null"
    is JSONObject -> value.keys().asSequence().toList().sorted()
        .joinToString(",", "{", "}") { k -> JSONObject.quote(k) + ":" + bodianSortedJson(value.opt(k)) }
    is org.json.JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { bodianSortedJson(value.opt(it)) }
    is String -> JSONObject.quote(value)
    is Boolean -> value.toString()
    is Number -> {
        val d = value.toDouble()
        if (d.isFinite() && d == Math.rint(d) && kotlin.math.abs(d) < 9.007199254740992E15) d.toLong().toString() else value.toString()
    }
    else -> JSONObject.quote(value.toString())
}

/** 波点音乐公开接口（bd-api.kuwo.cn）。无签名，但要求一组设备头。 */
internal object BodianClient {
    private const val BASE = "https://bd-api.kuwo.cn/api/"
    private val client by lazy { CloudHttpClient.api.newBuilder().callTimeout(12, TimeUnit.SECONDS).build() }

    /** The provider keys the device by this value; keep one stable identity per installation. */
    private fun deviceId(c: Context): String {
        val prefs = CatalogClient.prefs(c)
        prefs.getString("bodian.devid", null)?.takeIf { it.length == 32 }?.let { return it }
        val id = UUID.randomUUID().toString().replace("-", "")
        prefs.edit().putString("bodian.devid", id).apply()
        return id
    }

    private fun call(c: Context, path: String, args: List<Pair<String, String>>, session: String = "", signed: Boolean = false): JSONObject {
        val devid = deviceId(c)
        // PyBodian / Sollin sign the full request path including the /api prefix and always send
        // uid/token in the query (even for unsigned reads such as service/playlist/fond).
        val query = when {
            signed && session.isNotBlank() -> bodianSigned("/api/$path", args, session, System.currentTimeMillis())
            session.isNotBlank() -> args + listOf(
                "uid" to session.substringBefore(':').trim(),
                "token" to session.substringAfter(':').trim(),
            )
            else -> args
        }
        val url = (BASE + path).toHttpUrl().newBuilder()
            .apply { query.forEach { addQueryParameter(it.first, it.second) } }.build()
        val request = Request.Builder().url(url)
            .header("User-Agent", "Dart/3.3 (dart:io)")
            .header("plat", "win").header("channel", "W1").header("ver", "1.1.7")
            .header("svrver", "13").header("api-ver", "application/json")
            .header("brand", "Windows").header("net", "wifi")
            .header("devid", devid).header("qimei36", devid)
            .apply {
                if (session.isNotBlank()) {
                    header("uid", session.substringBefore(':'))
                    header("token", session.substringAfter(':'))
                }
            }
            .build()
        return read(client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("BODIAN_HTTP_${response.code}")
            response.body?.string().orEmpty()
        })
    }

    private fun read(body: String): JSONObject {
        val json = runCatching { JSONObject(body) }.getOrElse { throw IOException("BODIAN_FORMAT") }
        val code = json.optInt("code", 200)
        if (code != 200) throw IOException("BODIAN_$code")
        return json.optJSONObject("data") ?: JSONObject().put("list",json.optJSONArray("data"))
    }

    /**
     * 已登录 POST（JSON body，body 先按 key 递归排序再参与签名，查询串按 bodianEncode 拼接）。
     * 业务码非 200（含 11012/-101 登录失效）抛 IOException("BODIAN_<code>")，HTTP 非 2xx 抛 "BODIAN_HTTP_<code>"。
     */
    private fun postSigned(c: Context, path: String, body: JSONObject, session: String): JSONObject {
        val devid = deviceId(c)
        val bodyStr = bodianSortedJson(body)
        val query = bodianSigned("/api/$path", emptyList(), session, System.currentTimeMillis(), bodyStr)
        val url = BASE + path + "?" + query.joinToString("&") { bodianEncode(it.first) + "=" + bodianEncode(it.second) }
        val request = Request.Builder().url(url)
            .header("User-Agent", "Dart/3.3 (dart:io)")
            .header("plat", "win").header("channel", "W1").header("ver", "1.1.7")
            .header("svrver", "13").header("api-ver", "application/json")
            .header("brand", "Windows").header("net", "wifi")
            .header("devid", devid).header("qimei36", devid)
            .header("Content-Type", "application/json")
            .header("uid", session.substringBefore(':'))
            .header("token", session.substringAfter(':'))
            .post(bodyStr.toRequestBody("application/json".toMediaType()))
            .build()
        return read(client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("BODIAN_HTTP_${response.code}")
            response.body?.string().orEmpty()
        })
    }

    /** Signed write with a plain-header/query fallback (MyGo protocol) for OEM/signature edge cases. */
    private fun postWrite(c: Context, path: String, body: JSONObject, session: String): JSONObject {
        return try {
            postSigned(c, path, body, session)
        } catch (e: IOException) {
            val message = e.message.orEmpty()
            if (message == "BODIAN_11012" || message == "BODIAN_-101" || message == "BODIAN_HTTP_401") throw e
            try {
                accountWrite(c, session, path, "POST", body)
            } catch (e2: IOException) {
                val message2 = e2.message.orEmpty()
                if (message2 == "BODIAN_11012" || message2 == "BODIAN_-101" || message2 == "BODIAN_HTTP_401") throw e2
                throw e
            }
        }
    }

    /** 播放记录回传：POST /api/playlist/history/add `{sourceType:1, items:[{sourceId}]}`（仅登录态）。 */
    internal fun reportHistory(c: Context, session: String, musicId: String) {
        val id = musicId.trim()
        if (!bodianPattern.matches(id) || id.all { it == '0' }) return
        val uid = session.substringBefore(':').trim()
        val token = session.substringAfter(':', "").trim()
        if (uid.isBlank() || token.isBlank()) return
        postWrite(c, "playlist/history/add", JSONObject().apply {
            put("sourceType", 1)
            put("items", org.json.JSONArray().put(JSONObject().put("sourceId", id.toLong())))
        }, session)
    }

    /** 红心回传：写入/移出波点「我的喜欢」（fond 歌单）。返回 false 表示本地判断无需/无法写入。 */
    internal fun setFavorite(c: Context, session: String, musicId: String, liked: Boolean): Boolean {
        val id = musicId.trim()
        if (!bodianPattern.matches(id) || id.all { it == '0' }) return false
        val uid = session.substringBefore(':').trim()
        val token = session.substringAfter(':', "").trim()
        if (uid.isBlank() || token.isBlank()) return false
        val listId = fondId(c, session)?.toLongOrNull()?.takeIf { it > 0L } ?: return false
        postWrite(c, if (liked) "service/playlist/music" else "service/playlist/music/delete", JSONObject().apply {
            put("playListId", listId)
            put("musicIdList", org.json.JSONArray().put(id.toLong()))
        }, session)
        return true
    }



    /** 账号写请求（对齐 MyGo 波点插件）：uid/token 同时放 query 与 Header，JSON body 不参与 query sign。 */
    private fun accountWrite(c: Context, session: String, path: String, method: String, body: JSONObject): JSONObject {
        val uid = session.substringBefore(':').trim()
        val token = session.substringAfter(':', "").trim()
        if (uid.isBlank() || token.isBlank()) throw IOException("LOGIN_REQUIRED")
        val devid = deviceId(c)
        val query = listOf("uid" to uid, "token" to token)
            .joinToString("&") { bodianEncode(it.first) + "=" + bodianEncode(it.second) }
        val url = BASE + path + "?" + query
        val payload = body.toString()
        val request = Request.Builder().url(url)
            .header("User-Agent", "Dart/3.3 (dart:io)")
            .header("plat", "win").header("channel", "W1").header("ver", "1.1.7")
            .header("svrver", "13").header("api-ver", "application/json")
            .header("brand", "Windows").header("net", "wifi")
            .header("devid", devid).header("qimei36", devid)
            .header("Content-Type", "application/json")
            .header("uid", uid).header("token", token)
            .method(method, payload.toRequestBody("application/json".toMediaType()))
            .build()
        return read(client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("BODIAN_HTTP_${response.code}")
            response.body?.string().orEmpty()
        })
    }

    /** 新建自建歌单：POST service/playlist `{name, private:false}`，返回新歌单 id。 */
    internal fun createPlaylist(c: Context, session: String, name: String): String {
        val title = name.trim()
        if (title.isEmpty()) throw IOException("BODIAN_EMPTY_NAME")
        val data = accountWrite(c, session, "service/playlist", "POST",
            JSONObject().put("name", title).put("private", false))
        val id = data.optString("id").trim().ifBlank { data.optString("playlistId").trim() }
        return id.toLongOrNull()?.takeIf { it > 0L }?.toString() ?: throw IOException("BODIAN_PLAYLIST_ID")
    }

    /** 修改自建歌单名称：PUT service/playlist，保留简介/封面字段。 */
    internal fun renamePlaylist(c: Context, session: String, playlistId: String, name: String): Boolean {
        val id = playlistId.trim().toLongOrNull()?.takeIf { it > 0L } ?: return false
        val title = name.trim()
        if (title.isEmpty()) return false
        val info = runCatching { call(c, "service/playlist/info/$id", listOf("source" to "5"), session) }.getOrNull()
        val description = info?.optString("description").orEmpty().let { if (it == "null") "" else it }
        val pic = info?.optString("pic").orEmpty().let { if (it == "null") "" else it }
        accountWrite(c, session, "service/playlist", "PUT", JSONObject().apply {
            put("id", id)
            put("name", title)
            put("description", description)
            put("pic", pic)
            put("categoryList", org.json.JSONArray())
        })
        return true
    }

    /** 删除自建歌单：DELETE service/playlist `{playlistIds:[id]}`。 */
    internal fun deletePlaylist(c: Context, session: String, playlistId: String): Boolean {
        val id = playlistId.trim().toLongOrNull()?.takeIf { it > 0L } ?: return false
        accountWrite(c, session, "service/playlist", "DELETE",
            JSONObject().put("playlistIds", org.json.JSONArray().put(id)))
        return true
    }

    /** 收藏/取消收藏：source=4 歌单, 6 专辑, 7 艺人；op=1 收藏, 2 取消。 */
    internal fun setCollect(c: Context, session: String, source: Int, sourceId: String, on: Boolean): Boolean {
        val raw = sourceId.trim().toLongOrNull()?.takeIf { it > 0L } ?: return false
        val uid = session.substringBefore(':').trim()
        val token = session.substringAfter(':', "").trim()
        if (uid.isBlank() || token.isBlank()) return false
        accountWrite(c, session, "service/collect", "POST", JSONObject().apply {
            put("source", source)
            put("sourceId", org.json.JSONArray().put(raw))
            put("op", if (on) 1 else 2)
            put("uid", uid.toLongOrNull() ?: 0L)
            put("token", token)
        })
        return true
    }

    /** 歌单加/删歌（账号自建歌单）：复用「我喜欢」已验证的 service/playlist/music(/delete) 写入协议。 */
    internal fun editPlaylistTracks(c: Context, session: String, listId: String, musicIds: List<String>, add: Boolean): Int {
        val id = listId.trim().toLongOrNull()?.takeIf { it > 0L } ?: return 0
        val ids = musicIds.map { it.trim() }.filter { bodianPattern.matches(it) && !it.all { ch -> ch == '0' } }
            .mapNotNull { it.toLongOrNull() }.distinct()
        if (ids.isEmpty()) return 0
        val uid = session.substringBefore(':').trim()
        val token = session.substringAfter(':', "").trim()
        if (uid.isBlank() || token.isBlank()) throw IOException("LOGIN_REQUIRED")
        postWrite(c, if (add) "service/playlist/music" else "service/playlist/music/delete", JSONObject().apply {
            put("playListId", id)
            put("musicIdList", org.json.JSONArray().apply { ids.forEach { put(it) } })
        }, session)
        return ids.size
    }

    /** Same request, but keeps the whole envelope so a caller can inspect a business error. */
    private fun callAny(c: Context, path: String, args: List<Pair<String, String>>, session: String = ""): JSONObject {
        val devid = deviceId(c)
        val url = (BASE + path).toHttpUrl().newBuilder()
            .apply { args.forEach { addQueryParameter(it.first, it.second) } }.build()
        val request = Request.Builder().url(url)
            .header("User-Agent", "Dart/3.3 (dart:io)")
            .header("plat", "win").header("channel", "W1").header("ver", "1.1.7")
            .header("svrver", "13").header("api-ver", "application/json")
            .header("brand", "Windows").header("net", "wifi")
            .header("devid", devid).header("qimei36", devid)
            .apply {
                if (session.isNotBlank()) {
                    header("uid", session.substringBefore(':'))
                    header("token", session.substringAfter(':'))
                }
            }
            .build()
        val body = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("BODIAN_HTTP_${response.code}")
            response.body?.string().orEmpty()
        }
        return runCatching { JSONObject(body) }.getOrElse { throw IOException("BODIAN_FORMAT") }
    }

    internal fun qrCode(c: Context): String {
        val data = call(c, "ucenter/login/qrCode", emptyList())
        val id = data.optString("qrCode")
        if (id.isBlank()) {
            AppLogManager.traceMusicDetail("bodian_qr_shape "+AccountWire.shape(data))
            throw LoginIssue("波点未签发扫码标识，请稍后重试")
        }
        return id
    }

    internal fun qrContent(qrCode: String) =
        "https://bodian-oia.kuwo.cn/bodian/download.html?pageName=login_pc&pt=3&id=$qrCode"

    /** 2 = expired, 3 = confirmed by the phone, 1 = waiting. 网络/HTTP/解析失败抛 IOException 交由登录页重试。 */
    internal fun qrCheck(c: Context, qrCode: String): KugouLoginResult {
        val json = call(c, "ucenter/login/qrCodeStatus", listOf("qrCode" to qrCode))
        return when (val status = json.optInt("status", -1)) {
            2 -> KugouLoginResult(false, "二维码已过期")
            3 -> login(c, qrCode)
            1 -> KugouLoginResult(false, "等待扫码")
            else -> KugouLoginResult(false, if (json.has("status")) "等待扫码" else "扫码状态响应无效，稍后重试")
        }
    }

    private fun login(c: Context, qrCode: String): KugouLoginResult {
        val devid = deviceId(c)
        val body = JSONObject().put("authType", 10).put("qrCode", qrCode).toString()
        val request = Request.Builder().url(BASE + "ucenter/users/login")
            .header("User-Agent", "Dart/3.3 (dart:io)")
            .header("plat", "win").header("channel", "W1").header("ver", "1.1.7")
            .header("svrver", "13").header("api-ver", "application/json")
            .header("brand", "Windows").header("net", "wifi")
            .header("devid", devid).header("qimei36", devid)
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val data = read(client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("BODIAN_HTTP_${response.code}")
            response.body?.string().orEmpty()
        })
        val token = data.optString("token")
        val uid = data.optString("id")
        if (token.isBlank() || uid.isBlank()) {
            loginTrace("bodian", "login_incomplete", "token=${token.isNotBlank()} uid=${uid.isNotBlank()}")
            throw IOException("BODIAN_LOGIN_INCOMPLETE")
        }
        val user = data.optJSONObject("userInfo") ?: JSONObject()
        AppLogManager.traceMusicDetail("bodian_login_shape "+AccountWire.shape(data)+" user{"+
            user.keys().asSequence().take(40).sorted().joinToString(",")+"}")
        val avatar = listOf("avatar", "avatarUrl", "headImg", "headimg", "pic", "image", "photo")
            .firstNotNullOfOrNull { user.optString(it).takeIf { v -> v.isNotBlank() && v != "null" } }.orEmpty()
        val nickname = listOf("nickname", "nickName", "name", "userName")
            .firstNotNullOfOrNull { user.optString(it).takeIf { v -> v.isNotBlank() && v != "null" } }.orEmpty()
        return KugouLoginResult(true, "登录成功", uid.toLongOrNull() ?: 0L,
            nickname.ifBlank { "波点用户" }, avatar, "$uid:$token")
    }

    /** Confirms the stored session and reads the account's own playlists. */
    internal fun accountPlaylists(c: Context, session: String): List<AccountList> {
        val uid = session.substringBefore(':')
        if (uid.isBlank()) return emptyList()
        val data = runCatching { call(c, "service/playlist/userCreate", listOf("userId" to uid), session) }.getOrNull()
            ?: return emptyList()
        val rows = data.optJSONArray("playLists") ?: data.optJSONArray("playlists")
            ?: data.optJSONArray("list") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val id = row.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            AccountList(id, row.optString("name").ifBlank { "波点歌单" }, true,
                row.optString("musicCount").toIntOrNull() ?: row.optInt("musicCount", -1).takeIf { it >= 0 },
                cover = catalogArt(row.optString("pic")))
        }.distinctBy { it.key }
    }

    internal fun song(row: JSONObject): Song? {
        // Recommendation rows can have a separate row ID. Keep the recording ID for
        // playback, artwork, lyric lookup and de-duplication, never the recommendation ID.
        val id = sequenceOf("musicId", "music_id", "rid", "id").map { row.optString(it).trim() }
            .firstOrNull { bodianPattern.matches(it) && (it.toLongOrNull() ?: 0L) > 0L } ?: return null
        val name = listOf("name", "songName", "title").firstNotNullOfOrNull { row.optString(it).takeIf { v -> v.isNotBlank() } } ?: return null
        val artist = row.optString("artist").ifBlank {
            val artists = row.optJSONArray("artists") ?: return@ifBlank ""
            (0 until artists.length()).mapNotNull { artists.optJSONObject(it)?.optString("name") }
                .filter { it.isNotBlank() }.joinToString(" / ")
        }
        val pay = row.optJSONObject("payInfo")
        val vip = (pay?.optInt("paytype", 0) ?: 0) > 0 || (pay?.optBoolean("cannotOnlinePlay")==true || pay?.optInt("cannotOnlinePlay")==1) ||
            (pay?.optInt("listen_fragment", 0) ?: 0) > 0
        val cover = listOf("albumPic", "albumPic120", "pic", "cover", "albumPic500").firstNotNullOfOrNull {
            catalogArt(row.optString(it)).takeIf(String::isNotBlank)
        }.orEmpty()
        return Song(
            id = id.toLongOrNull() ?: return null, title = name, artist = artist, album = listOf("album", "albumName").firstNotNullOfOrNull { row.optString(it).takeIf { v -> v.isNotBlank() } }.orEmpty(),
            duration = row.optLong("durationMs").takeIf { it > 0L } ?: row.optDouble("duration", 0.0).let {
                when {
                    !it.isFinite() || it <= 0.0 -> 0L
                    it < 10000.0 -> (it * 1000.0).toLong()
                    else -> it.toLong()
                }
            },
            uri = "aura://catalog/bodian/$id",
            albumRemoteId = row.optString("albumId").ifBlank { row.optString("albumid") },
            artwork = cover,
            cloud = true, provider = BD, vip = vip,
        )
    }

    internal fun search(c: Context, query: String, offset: Int): CloudPage<Song> {
        val page = offset / CatalogClient.SIZE
        val data = call(c, "search/music/list", listOf(
            "keyword" to query.ifBlank { "热门" }, "pn" to page.toString(),
            "rn" to CatalogClient.SIZE.toString(), "correct" to "1"))
        val rows = data.optJSONArray("resultList") ?: return CloudPage(emptyList(), offset, false)
        // Search returns the current window length as total, even on later pages.
        return trackPage(data,rows,offset,CatalogClient.SIZE).copy(
            hasMore=rows.length()>=CatalogClient.SIZE || data.optInt("total")>offset+CatalogClient.SIZE && rows.length()>0,
            total=data.optInt("total").takeIf { it>CatalogClient.SIZE })
    }

    internal fun searchLists(c:Context, query:String, page:Int):CloudPage<MusicSearchHit> {
        val data=call(c,"search/playlist/list",listOf("keyword" to query,"pn" to page.toString(),"rn" to "24"))
        val rows=data.optJSONArray("resultList") ?: throw IOException("BD_LIST_FORMAT")
        val hits=(0 until rows.length()).mapNotNull { i ->
            val row=rows.optJSONObject(i) ?: return@mapNotNull null
            val id=row.optLong("id").takeIf { it>0 } ?: return@mapNotNull null
            val name=row.optString("name").replace(Regex("<[^>]*>"),"").trim().ifEmpty { return@mapNotNull null }
            PlaylistSearchTarget(BD,id.toString(),name,catalogArt(row.optString("pic")),
                row.optString("musicnum").toIntOrNull(),kind="directory").hit()
        }.distinctBy { it.key }
        return CloudPage(hits,page+1,rows.length()>=24)
    }

    /** [own] playlists need source 5; other people's public playlists use 4. */
    internal fun playlistTracks(c: Context, session: String, id: String, offset: Int, own: Boolean = true): CloudPage<Song> {
        val data = call(c, "service/playlist/$id/musicList",
            listOf("pn" to (1+offset/CatalogClient.SIZE).toString(), "rn" to CatalogClient.SIZE.toString(),
                "source" to if (own) "5" else "4"), session)
        val rows = data.optJSONArray("musicList") ?: data.optJSONArray("songList") ?: data.optJSONArray("songs")
            ?: data.optJSONArray("list") ?: data.optJSONObject("musicList")?.optJSONArray("list")
            ?: throw IOException("BD_LIST_FORMAT")
        return trackPage(data,rows,offset,CatalogClient.SIZE)
    }

    internal fun trackPage(data:JSONObject, rows:org.json.JSONArray, offset:Int, size:Int):CloudPage<Song> {
        val songs = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let(::song) }.distinctBy { it.key }
        if (rows.length()>0 && songs.isEmpty()) throw IOException("BD_TRACK_FORMAT")
        val total = data.optInt("total", -1).takeIf { it>0 }
        val next = offset+size
        // Some playlist pages omit unavailable rows (e.g. 23 of 24). Advance by
        // the requested window, not the number of playable items returned.
        val more = when {
            songs.isEmpty() -> false
            // PageHelper reports hasNextPage=false even on page one when pages=0.
            total != null -> next < total
            data.optInt("pages") > 0 -> offset / size + 1 < data.optInt("pages")
            else -> rows.length() >= size
        }
        return CloudPage(songs,next,more,total)
    }

    internal fun groups(c: Context, session: String, module: Int = 1): List<BodianGroup> {
        require(module == 1 || module == 12)
        return decodeGroups(call(c, "service/home/module", listOf("moduleId" to module.toString()), session, signed = true), module)
    }

    internal fun decodeGroups(data: JSONObject, module: Int = 1): List<BodianGroup> {
        val rows = data.optJSONArray("songList") ?: return emptyList()
        return (0 until minOf(rows.length(), 100)).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val title = row.optString("title").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val recName = row.optString("passRecName").takeUnless { it == "null" }.orEmpty()
            if (title == "null" || module == 12 && (recName.isBlank() || title == "潮趣日推")) return@mapNotNull null
            val cards = row.optJSONArray("songs")
            val preview = if (cards == null) emptyList() else (0 until minOf(30, cards.length()))
                .mapNotNull { cards.optJSONObject(it)?.let(::song) }.distinctBy { it.key }
            val art = preview.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty()
            BodianGroup(index, title, recName, art, module, preview)
        }
    }

    internal fun groupDetail(c: Context, session: String, group: BodianGroup): List<Song> {
        val data = call(c, "service/home/aiPlaylistDetail", RecommendationRequest.groupDetail(group), session, signed = true)
        return decodeGroupDetail(group, data)
    }

    internal fun decodeGroupDetail(group: BodianGroup, data: JSONObject): List<Song> {
        // The index is positional. If the server changed the lineup, don't label a different list as daily.
        if (group.title != data.optString("title").trim()) return emptyList()
        val rows = data.optJSONArray("musicList") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let(::song) }.distinctBy { it.key }
    }

    private val coldStart = System.currentTimeMillis()
    internal fun homeIndex(c: Context, session: String) = RecommendationRequest.modules(
        call(c, "service/home/index", emptyList(), session, signed = true))

    /**
     * 波点「相似歌曲」：GET /rec/music/ip/relation?pn=&rn=&ipId=，只读、可续页。
     * 响应 data 为 {list:[歌曲对象], hasNextPage:布尔}，与歌单分页的 total 口径不同。
     */
    internal fun similar(c: Context, session: String, ipId: String, page: Int = 1): CloudPage<Song> {
        require(page >= 1 && bodianPattern.matches(ipId))
        val data = call(c, "rec/music/ip/relation",
            listOf("pn" to page.toString(), "rn" to CatalogClient.SIZE.toString(), "ipId" to ipId), session, signed = true)
        return decodeSimilar(data, page)
    }

    /** 纯解析：去重后按服务端顺序返回，hasNextPage 为真但本页无歌时不再续页。 */
    internal fun decodeSimilar(data: JSONObject, page: Int): CloudPage<Song> {
        val rows = data.optJSONArray("list") ?: return CloudPage(emptyList(), page, false)
        val songs = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let(::song) }.distinctBy { it.key }
        val more = data.optBoolean("hasNextPage", false) && songs.isNotEmpty()
        return CloudPage(songs, page, more)
    }

    internal fun suggestions(c: Context, session: String, page: Int): List<Song> {
        val data = call(c, "service/music/recommendList", RecommendationRequest.bodianScroll(page, coldStart), session, signed = true)
        val rows = data.optJSONArray("musicList") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let(::song) }.distinctBy { it.key }
    }

    internal fun homeModule(c: Context, session: String, station: BodianStation): BodianModule? =
        decodeModule(call(c, "service/home/module", listOf("moduleId" to station.module.toString()), session, signed = true))

    internal fun decodeModule(data: JSONObject): BodianModule? {
        val title = data.optString("moduleName").trim().takeIf { it.isNotBlank() && it != "null" } ?: return null
        val rows = data.optJSONArray("musicList") ?: return null
        val songs = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let(::song) }.distinctBy { it.key }
        return if (songs.isEmpty()) null else BodianModule(title, songs)
    }

    /** 账号资料与会员状态。接口拒绝或账号异常时返回 null，界面显示"暂未获取"。 */
    internal fun profile(c: Context, session: String): CatalogProfile? {
        val uid = session.substringBefore(':')
        if (uid.isBlank()) return null
        val data = runCatching { call(c, "ucenter/users/pub/$uid", listOf("fromUid" to uid), session) }.getOrNull()
            ?: return null
        val user = data.optJSONObject("userInfo") ?: JSONObject()
        val pay = data.optJSONObject("payInfo") ?: JSONObject()
        val member = if (pay.has("isVipBoolean")) pay.optBoolean("isVipBoolean") else null
        val expire = pay.optLong("payExpireDate", 0L).takeIf { it > 0L }?.let(::expireText).orEmpty()
        return CatalogProfile(user.optString("nickname"), user.optString("headImg"), member, expire)
    }

    /** 「我的喜欢」是独立的系统歌单：先向 fond 接口取歌单对象，再按它的 id 拉曲目。 */
    internal fun fondId(c: Context, session: String): String? {
        val uid = session.substringBefore(':')
        if (uid.isBlank()) return null
        val data = runCatching { call(c, "service/playlist/fond", listOf("userId" to uid, "fromUid" to uid), session) }
            .getOrNull() ?: return null
        fun idOf(obj: JSONObject?): String? {
            if (obj == null) return null
            for (key in listOf("id", "playListId", "playlistId", "listId")) {
                val raw = obj.optString(key).trim()
                if (bodianPattern.matches(raw) && raw.any { it != '0' }) return raw
            }
            for (key in listOf("playList", "playlist", "info", "list")) {
                idOf(obj.optJSONObject(key))?.let { return it }
            }
            return null
        }
        val id = idOf(data)
        if (id == null) AppLogManager.traceMusicDetail("bodian_fond_missing keys=" + data.keys().asSequence().joinToString(","))
        return id
    }

    internal fun likedTracks(c: Context, session: String, offset: Int): CloudPage<Song> {
        val id = fondId(c, session)
        if (id == null) {
            AppLogManager.traceMusicDetail("bodian_liked_missing fond")
            return CloudPage(emptyList(), offset, false)
        }
        return playlistTracks(c,session,id,offset,true)
    }

    internal fun charts(c: Context): List<CatalogShelf> {
        val data = runCatching { call(c, "service/home/bangNew", emptyList()) }.getOrNull() ?: return emptyList()
        val groups = data.optJSONArray("bangList") ?: data.optJSONArray("list") ?: data
        val rows = mutableListOf<JSONObject>()
        if (groups is org.json.JSONArray) {
            for (i in 0 until groups.length()) {
                val group = groups.optJSONObject(i) ?: continue
                val inner = group.optJSONArray("bangList")
                if (inner != null) for (j in 0 until inner.length()) inner.optJSONObject(j)?.let { rows += it }
                else rows += group
            }
        }
        return rows.mapNotNull { row ->
            val id = row.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            CatalogShelf(id, row.optString("name").ifBlank { "榜单" },
                catalogArt(row.optString("pic")))
        }.distinctBy { it.id }
    }

    internal fun chartTracks(c: Context, id: String, offset: Int, size:Int=CatalogClient.SIZE): CloudPage<Song> {
        require(size in 1..100 && offset>=0 && offset%size==0 && bodianPattern.matches(id))
        val data = call(c, "service/bang/$id/musics", listOf("pn" to (1+offset/size).toString(), "rn" to size.toString()))
        val rows = data.optJSONArray("musics") ?: data.optJSONArray("musicList") ?: throw IOException("BD_CHART_FORMAT")
        return trackPage(data,rows,offset,size)
    }

    internal fun plaza(c: Context, offset: Int): List<CatalogShelf> {
        val page = offset / CatalogClient.SIZE + 1
        val data = runCatching { call(c, "service/category/playlist", listOf("pn" to page.toString(), "rn" to CatalogClient.SIZE.toString())) }
            .getOrNull() ?: return emptyList()
        val rows = data.optJSONArray("playLists") ?: data.optJSONArray("playlists") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val id = row.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            CatalogShelf(id, row.optString("name").ifBlank { "歌单" },
                catalogArt(row.optString("pic")),
                row.optString("musicCount").toIntOrNull())
        }.distinctBy { it.id }
    }

    /** The provider answers with base64 LRC under data.content. */
    internal fun lyrics(c: Context, musicId: String): String? {
        if (!bodianPattern.matches(musicId)) return null
        val query = "type=lyric&req=2&lrcx=0&rid=$musicId&songname=&artist=&corp=kuwo&fromchannel=bodian"
        val url = "https://mlyric.kuwo.cn/mobi.s".toHttpUrl().newBuilder()
            .addQueryParameter("f", "bodian")
            .addQueryParameter("q", android.util.Base64.encodeToString(query.toByteArray(), android.util.Base64.NO_WRAP))
            .build().toString()
        val body = runCatching {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) return@use ""
                response.body?.string().orEmpty()
            }
        }.getOrNull().orEmpty()
        val content = runCatching { JSONObject(body).optJSONObject("data")?.optString("content") }.getOrNull().orEmpty()
        if (content.isBlank()) return null
        return runCatching {
            String(android.util.Base64.decode(content, android.util.Base64.DEFAULT), Charsets.UTF_8)
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    // LunaPlayer ab56528: the v2 endpoint expects the codec in both format and br.
    internal fun audioFormat(level: String): Pair<String, String> = when (level) {
        "flac" -> "flac" to "2000kflac"
        "320" -> "mp3" to "320kmp3"
        else -> "mp3" to "128kmp3"
    }

    private val bodianAddresses = listOf("audioHttpsUrl","audioUrl","audio_https_url","audio_url","backupAudioUrl")
    internal fun audioLink(data: JSONObject, musicId: String): String? {
        if (CatalogClient.blocked(data)) return null
        val returned = data.optString("musicId").ifBlank { data.optString("music_id") }
        if (returned.isNotBlank() && returned != musicId) return null
        val levels = listOf(data) + listOfNotNull(data.optJSONObject("audio"),data.optJSONObject("audioInfo"))
        for (item in levels) {
            if (CatalogClient.blocked(item) || listOf("musicId","music_id").any { k ->
                item.optString(k).let { it.isNotBlank() && it!=musicId }
            }) continue
            for (key in bodianAddresses) {
                val raw = item.optString(key).trim()
                catalogMediaLink(if (raw.startsWith("//")) "https:$raw" else raw)?.let { return it }
            }
        }
        return null
    }

    // Only an empty, otherwise successful response can mean a missing tier.
    // Never retry a denial, preview, different recording, unsafe URL or transport error.
    internal fun resolveTier(musicId: String, level: String, fetch: (String, String) -> JSONObject): String? {
        val levels = when (level) {
            "flac" -> listOf("flac", "320", "128")
            "320" -> listOf("320", "128")
            else -> listOf("128")
        }
        for (tier in levels) {
            val (format, br) = audioFormat(tier)
            val data = fetch(format, br)
            if (CatalogClient.blocked(data)) return null
            if (listOf("musicId", "music_id").any { data.optString(it).let { id -> id.isNotBlank() && id != musicId } }) return null
            if (bodianAddresses.any { data.optString(it).isNotBlank() } || data.has("audio") || data.has("audioInfo"))
                return audioLink(data, musicId)
        }
        return null
    }

    /** MV metadata (mv{mid,name,coverUrl,highUrl,lowUrl,...}) for a song; null when it has none. */
    internal fun mvInfo(c: Context, musicId: String): JSONObject? {
        if (!bodianPattern.matches(musicId)) return null
        return runCatching { call(c, "service/mv/info", listOf("musicId" to musicId)) }.getOrNull()
    }

    /** 严格探测版本：网络/HTTP 失败抛出，用于区分“确实无 MV”和“暂时无法探测”。 */
    internal fun mvInfoStrict(c: Context, musicId: String): JSONObject? {
        if (!bodianPattern.matches(musicId)) return null
        return call(c, "service/mv/info", listOf("musicId" to musicId))
    }

    /** Respect explicit denials. Do not retry account or network failures as lower qualities. */
    internal fun audio(c: Context, musicId: String, level: String, window: PublicStreamWindow? = null): String? {
        if (!bodianPattern.matches(musicId)) return null
        val session = if (c is AuraApplication && CatalogClient.prefs(c).getBoolean("$BD.saved", false))
            catalogVault(c, BD).read() else ""
        fun fetch(): String? = try {
            resolveTier(musicId, level) { format, br ->
                call(c, "play/music/v2/audioUrl", listOf(
                    "devId" to deviceId(c), "musicId" to musicId, "format" to format, "br" to br, "freeSign" to ""), session)
            }
        } catch (e: IOException) {
            // Business response, not an outage. Let the catalog handle missing playback rights.
            MusicSourceLog.resolve("official bodian failure="+e.message?.takeIf { it.startsWith("BODIAN_") }.orEmpty())
            if (e.message == "BODIAN_20018") throw CatalogNoStream(denied = true)
            throw e
        }
        return if (window != null && session.isEmpty()) window.resolve(BD, musicId, level, ::fetch) else fetch()
    }
}

/** 酷我音乐 legacy 公开接口。不使用需要硬编码 Cookie 的 Secret 路线。 */
internal object KuwoClient {
    private val client by lazy { CloudHttpClient.api.newBuilder().callTimeout(12, TimeUnit.SECONDS).build() }

    private fun text(url: String): String {
        val request = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
            .build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("KUWO_HTTP_${response.code}")
            response.body?.string().orEmpty()
        }
    }


    // ── 全量云端写：自建歌单 CRUD / 加删歌 / 红心（PC 客户端 pl3 协议，逆向 12.2.8 APK 核实）──

    /**
     * 发送 pl.svc 写请求：query 带 op/recommend/loginUid/loginSid 等登录参数，body 为原始 JSON。
     * 12.2.8 客户端 `Lcn/kuwo/mod/list/musiclist/a` 与 `r2.qa`/`r2.n2` 的真实格式。
     */
    private fun writeOp(c: Context, session: String, op: String, body: JSONObject): JSONObject {
        val uid = session.substringBefore(':').trim()
        val sid = session.substringAfter(':', "").trim()
        if (uid.isBlank() || sid.isBlank()) throw CloudApiException(301, "LOGIN_REQUIRED")
        val url = "https://nplserver.kuwo.cn/pl.svc".toHttpUrl().newBuilder()
            .addQueryParameter("op", op).addQueryParameter("recommend", "1")
            .addQueryParameter("uid", uid).addQueryParameter("sid", sid)
            .addQueryParameter("loginUid", uid).addQueryParameter("loginSid", sid)
            .addQueryParameter("encode", "utf-8").addQueryParameter("plat", "ar")
            .addQueryParameter("devid", "0").addQueryParameter("user", "0")
            .addQueryParameter("prod", "MUSIC_9.6.0.0_UG1").addQueryParameter("source", " ")
            .addQueryParameter("corp", "kuwo").addQueryParameter("approval", "false")
            .addQueryParameter("ttime", System.currentTimeMillis().toString())
            .build()
        val payload = body.toString()
        val request = Request.Builder().url(url)
            .header("User-Agent", "kwmusic/9.6.0.0").header("Content-Type", "application/json")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()
        val text = client.newBuilder().followSslRedirects(false).build().newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("KUWO_HTTP_${response.code}")
            response.body?.string().orEmpty()
        }
        val json = runCatching { JSONObject(text) }.getOrElse { throw IOException("KUWO_FORMAT") }
        val code = json.optInt("errcode", 0)
        val result = json.optString("result")
        if (code != 0 || result == "fail") {
            if (code == 602 || code == 1000 || code == 401) throw CloudApiException(301, "KUWO_AUTH")
            throw IOException("KUWO_${code}_${json.optString("reason")}")
        }
        return json
    }

    /** 取「我喜欢」云端歌单 id（pl3_getuserlists 中 type=MYFAVORITE）。 */
    internal fun likedListId(c: Context, session: String): String? =
        accountPlaylists(c, session).firstOrNull { it.liked }?.id

    /** 新建自建歌单：POST pl3_addlist，body 对齐 12.2.8 z5/d.a；返回服务端 pid。 */
    internal fun createPlaylist(c: Context, session: String, name: String, trackIds: List<String> = emptyList()): String {
        val title = name.trim()
        if (title.isEmpty()) throw IOException("KUWO_EMPTY_NAME")
        val ids = JSONArray().apply {
            trackIds.mapNotNull { it.trim().toLongOrNull() }.filter { it > 0L }.distinct().forEach { put(it) }
        }
        val body = JSONObject().apply {
            put("title", title); put("tag", ""); put("pic", ""); put("intro", "")
            put("data", ids); put("ispub", true); put("turn", 0)
        }
        val json = writeOp(c, session, "pl3_addlist", body)
        val pid = json.optLong("pid", 0L).takeIf { it > 0L }
            ?: json.optJSONObject("data")?.optLong("pid", 0L)?.takeIf { it > 0L }
            ?: json.optLong("listid", 0L).takeIf { it > 0L }
            ?: throw IOException("KUWO_PLAYLIST_ID")
        return pid.toString()
    }

    /** 改名/修改歌单信息：pl3_editlist，body 对齐 12.2.8 z5/d.e。 */
    internal fun renamePlaylist(c: Context, session: String, listId: String, name: String): Boolean {
        val id = listId.trim().toLongOrNull()?.takeIf { it > 0L } ?: return false
        val title = name.trim()
        if (title.isEmpty()) return false
        val body = JSONObject().apply {
            put("pid", id); put("title", title); put("tag", ""); put("pic", ""); put("intro", "")
            put("ispub", true); put("turn", 0)
        }
        writeOp(c, session, "pl3_editlist", body)
        return true
    }

    /** 删除自建歌单：pl3_deletelist `{plist:[id]}`。 */
    internal fun deletePlaylist(c: Context, session: String, listId: String): Boolean {
        val id = listId.trim().toLongOrNull()?.takeIf { it > 0L } ?: return false
        writeOp(c, session, "pl3_deletelist", JSONObject().put("plist", JSONArray().put(id)))
        return true
    }

    /** 歌单加/删歌：pl3_add / pl3_delete `{pid, data:[rid]}`；「我喜欢」也走同一接口。 */
    internal fun editPlaylistTracks(c: Context, session: String, listId: String, musicIds: List<String>, add: Boolean): Int {
        val pid = listId.trim().toLongOrNull()?.takeIf { it > 0L } ?: return 0
        val ids = musicIds.mapNotNull { it.trim().toLongOrNull() }.filter { it > 0L }.distinct()
        if (ids.isEmpty()) return 0
        val body = JSONObject().apply {
            put("pid", pid); put("data", JSONArray().apply { ids.forEach { put(it) } })
        }
        writeOp(c, session, if (add) "pl3_add" else "pl3_delete", body)
        return ids.size
    }

    /** 红心回传（写入/移出「我喜欢」）：复用 pl3_add / pl3_delete。 */
    internal fun setFavorite(c: Context, session: String, rid: String, liked: Boolean): Boolean {
        val id = rid.trim().removePrefix("kw:").removePrefix("MUSIC_").trim()
        if (!kuwoPattern.matches(id) || id.all { it == '0' }) return false
        val favId = likedListId(c, session) ?: throw IOException("KUWO_LIKED_LIST_MISSING")
        return editPlaylistTracks(c, session, favId, listOf(id), liked) > 0
    }

    /** 酷我 web 播放日志明文：与 www.kuwo.cn 播放器 savePlayLog 的字段顺序/取值完全一致。 */
    internal fun playLogText(session: String, id: String, durSec: Int, playedSec: Int, title: String = ""): String {
        val uid = session.substringBefore(':').trim()
        val sid = session.substringAfter(':', "").trim()
        val cleanTitle = title.trim().replace("|", " ").replace("<", " ").replace(">", " ")
        val source = "web->歌曲播放->$cleanTitle($id)"
        val fields = listOf(
            "SRC" to "web_2.0", "ACT" to "PLAY_MUSIC", "T" to "0", "PROD" to "web", "PLAT" to "WIN32",
            "VER" to "2.0", "FROM" to "www", "UI" to uid, "U" to sid, "IP" to "",
            "DUR" to durSec.coerceAtLeast(0).toString(), "PT" to playedSec.coerceAtLeast(0).toString(),
            "FMT" to "mp3", "BR" to "", "PSRC" to source, "LSRC" to "", "OSV" to "Windows",
            "NE" to "2", "PTYPE" to "1", "RID" to id,
        )
        return "2<" + fields.joinToString("|") { it.first + ":" + it.second } + ">"
    }

    /**
     * 播放记录回传：base64 文本 POST https://log.kuwo.cn/music.yl
     * （酷我 web 播放日志；登录态写入 UI=uid、U=sid，未登录为空串）。仅 HTTP 2xx/3xx 视为成功。
     */
    internal fun reportPlay(session: String, rid: String, durSec: Int, playedSec: Int, title: String = ""): Boolean {
        val id = rid.trim().removePrefix("kw:").trim()
        if (!kuwoPattern.matches(id) || id.all { it == '0' }) return false
        val text = playLogText(session, id, durSec, playedSec, title)
        val encoded = java.util.Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
        val request = Request.Builder().url("https://log.kuwo.cn/music.yl")
            .header("Content-Type", "text/plain;charset=UTF-8")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
            .post(encoded.toRequestBody("text/plain;charset=UTF-8".toMediaType()))
            .build()
        return client.newCall(request).execute().use { response -> response.code in 200..399 }
    }

    /** 酷我的图片字段有时是完整地址，有时只是图床路径。 */
    val charts=listOf("16" to "酷我热歌榜","17" to "酷我新歌榜","93" to "酷我飙升榜","158" to "短视频热歌榜").map { (id,title) ->
        CatalogShelf(id,title,"kuwo-chart://$id")
    }
    /** Public Kuwo web recommendations are playlists, never a user's daily 30. */
    internal fun editorialLists(): List<CatalogShelf> {
        val json = JSONObject(text("https://wapi.kuwo.cn/api/www/rcm/index/playlist?id=rec&pn=1&rn=20&httpsStatus=1"))
        check(json.optInt("code") == 200)
        return decodeShelves(json.getJSONObject("data").getJSONArray("list"))
    }

    // Public, zero-based PC hot collections. The nested data.data array is not data.list.
    /**
     * 账号「每日推荐」固定 30 首：官方 openapi recommend/daily/main。
     * 参数按官方 12.2.8 客户端 r2.B5()/w2() 顺序：type=rcm_discover&tab=1&apiv=4 + 登录态 uid/sid + 应用标识。
     */
    internal fun daily(c: Context, session: String): List<Song> {
        val uid = session.substringBefore(':')
        val sid = session.substringAfter(':')
        if (uid.isBlank() || sid.isBlank()) return emptyList()
        val url = "https://wapi.kuwo.cn/openapi/v1/recommend/daily/main".toHttpUrl().newBuilder()
            .addQueryParameter("type", "rcm_discover").addQueryParameter("tab", "1").addQueryParameter("apiv", "4")
            .addQueryParameter("source", "kwmusic").addQueryParameter("loginUid", uid).addQueryParameter("loginSid", sid)
            .addQueryParameter("sid", sid).addQueryParameter("prod", "kwplayer_ar_12.2.8.0")
            .addQueryParameter("platform", "ar").addQueryParameter("uid", uid).addQueryParameter("corp", "kuwo")
            .addQueryParameter("approval", "false").addQueryParameter("q36", btm.m.auraplayer.BuildConfig.KW_Q36)
            .addQueryParameter("vipver", "0").addQueryParameter("newver", "3")
            .build().toString()
        return decodeDaily(JSONObject(text(url)))
    }

    /** 解析 child[0].child[]：每项 {img, data:{rid,name,artist,album,duration,...}}；只保留字段齐全的曲目。 */
    internal fun decodeDaily(json: JSONObject): List<Song> {
        val top = json.optJSONArray("child") ?: return emptyList()
        val out = ArrayList<Song>()
        for (i in 0 until top.length()) {
            val rows = top.optJSONObject(i)?.optJSONArray("child") ?: continue
            for (k in 0 until rows.length()) {
                val row = rows.optJSONObject(k) ?: continue
                val d = row.optJSONObject("data") ?: row
                val rid = d.optString("rid").ifBlank { d.optString("musicrid") }
                    .takeIf { it.isNotBlank() && kuwoPattern.matches(it) } ?: continue
                val name = titleOf(d, "name", "songName").ifBlank { row.optString("title") }
                    .takeUnless { it.isBlank() } ?: continue
                val cover = catalogArt(d.optString("img").ifBlank { row.optString("img") }).ifBlank { "kuwo-cover://$rid" }
                out.add(Song(
                    id = rid.toLongOrNull() ?: continue, title = name,
                    artist = d.optString("artist").ifBlank { row.optString("subtitle") },
                    album = d.optString("album").ifBlank { row.optString("album") },
                    albumRemoteId = d.optString("albumid").ifBlank { d.optString("albumId") },
                    duration = (d.optString("duration").toLongOrNull() ?: 0L) * 1000L,
                    uri = "aura://catalog/kuwo/$rid", artwork = cover, cloud = true, provider = KW,
                    vip = d.optString("tpay") == "1" || d.optString("fpay") == "1",
                ))
            }
        }
        return out.distinctBy { it.key }
    }

    /**
     * 酷我「猜你喜欢」推荐流：官方 openapi recommend/tab/top。
     * 参数按 DiscoverPlayContainerViewModel.n()：offset/num + B5 应用参数；服务端每次返回新一批（约 30 首）。
     */
    internal fun tabTop(session: String, offset: Int = 0, size: Int = 30): CloudPage<Song> {
        val uid = session.substringBefore(':')
        val sid = session.substringAfter(':')
        if (uid.isBlank() || sid.isBlank() || offset < 0 || size !in 1..50) return CloudPage(emptyList(), offset, false)
        val url = "https://wapi.kuwo.cn/openapi/v1/recommend/tab/top".toHttpUrl().newBuilder()
            .addQueryParameter("offset", offset.toString()).addQueryParameter("num", size.toString())
            .addQueryParameter("type", "rcm_discover").addQueryParameter("tab", "1").addQueryParameter("apiv", "4")
            .addQueryParameter("source", "kwmusic").addQueryParameter("loginUid", uid).addQueryParameter("loginSid", sid)
            .addQueryParameter("sid", sid).addQueryParameter("prod", "kwplayer_ar_12.2.8.0")
            .addQueryParameter("platform", "ar").addQueryParameter("uid", uid).addQueryParameter("corp", "kuwo")
            .addQueryParameter("approval", "false").addQueryParameter("q36", btm.m.auraplayer.BuildConfig.KW_Q36)
            .addQueryParameter("vipver", "0").addQueryParameter("newver", "3")
            .build().toString()
        return runCatching { decodeTabTop(JSONObject(text(url)), offset, size) }.getOrDefault(CloudPage(emptyList(), offset, false))
    }

    internal fun decodeTabTop(json: JSONObject, offset: Int, size: Int): CloudPage<Song> {
        val rows = json.optJSONObject("data")?.optJSONArray("list") ?: return CloudPage(emptyList(), offset, false)
        val songs = (0 until rows.length()).mapNotNull { i -> rows.optJSONObject(i)?.let(::rowSong) }.distinctBy { it.key }
        val next = offset + size
        return CloudPage(songs, next, songs.isNotEmpty() && rows.length() >= size)
    }

    /** 推荐流 / 最近播放共用的曲目行解析：rid 兼容 rid/musicrid/MUSICRID，缺关键字段返回 null。 */
    private fun rowSong(row: JSONObject): Song? {
        val src = row.optJSONObject("music") ?: row
        val rid = src.optString("rid").ifBlank { src.optString("musicrid").ifBlank { src.optString("MUSICRID") }.removePrefix("MUSIC_") }
            .takeIf { kuwoPattern.matches(it) } ?: return null
        val name = titleOf(src, "name", "FSONGNAME", "songName", "title").trim().takeIf { it.isNotBlank() } ?: return null
        val rawDuration = src.optString("duration").toLongOrNull() ?: 0L
        val duration = when {
            rawDuration in 1..86400 -> rawDuration * 1000L
            rawDuration > 86400 -> rawDuration
            else -> 0L
        }
        val cover = imageOf(src, "img", "album_pic", "pic").ifBlank { "kuwo-cover://$rid" }
        val pay = src.optJSONObject("payInfo")
        return Song(
            id = rid.toLongOrNull() ?: return null, title = name,
            artist = src.optString("artist").ifBlank { src.optString("AARTIST") },
            album = src.optString("album").ifBlank { src.optString("ALBUM") },
            albumRemoteId = src.optString("albumid").ifBlank { src.optString("ALBUMID") },
            duration = duration, uri = "aura://catalog/kuwo/$rid", artwork = cover, cloud = true, provider = KW,
            vip = src.optInt("tpay") == 1 || src.optInt("fpay") == 1 || src.optInt("pay") > 0 ||
                (pay?.optInt("paytype") ?: 0) > 0 || (pay?.optInt("listen_fragment") ?: 0) > 0,
        )
    }

    /**
     * 账号最近播放：GET /api/music/recentlisten/list（pn/rn 分页，newver=3）。
     * 官方 12.2.8 客户端 r2.M6()：loginUid + B5 应用参数；未登录或空列表返回空。
     */
    internal fun recentListen(session: String, limit: Int = 40): List<Song> {
        val uid = session.substringBefore(':')
        val sid = session.substringAfter(':')
        if (uid.isBlank() || sid.isBlank() || limit <= 0) return emptyList()
        val out = LinkedHashMap<String, Song>()
        var page = 1
        while (out.size < limit && page <= 4) {
            val url = "https://wapi.kuwo.cn/api/music/recentlisten/list".toHttpUrl().newBuilder()
                .addQueryParameter("uid", uid).addQueryParameter("loginUid", uid)
                .addQueryParameter("sid", sid).addQueryParameter("loginSid", sid)
                .addQueryParameter("pn", page.toString()).addQueryParameter("rn", "30")
                .addQueryParameter("newver", "3").addQueryParameter("prod", "kwplayer_ar_12.2.8.0")
                .addQueryParameter("platform", "ar").addQueryParameter("corp", "kuwo")
                .addQueryParameter("source", "kwmusic").addQueryParameter("vipver", "0")
                .addQueryParameter("approval", "false")
                .addQueryParameter("q36", btm.m.auraplayer.BuildConfig.KW_Q36)
                .build().toString()
            val json = runCatching { JSONObject(text(url)) }.getOrNull() ?: break
            val data = json.optJSONObject("data") ?: break
            val rows = data.optJSONArray("list") ?: break
            if (rows.length() == 0) break
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                rowSong(row)?.let { out.putIfAbsent(it.key, it) }
            }
            val total = data.optInt("total", 0)
            if (rows.length() < 30 || (total > 0 && page * 30 >= total)) break
            page++
        }
        return out.values.take(limit)
    }

    private const val HOT_SIZE = 30
    internal fun hotShelves(page: Int): CloudPage<CatalogShelf> {
        require(page >= 0)
        val json = JSONObject(text("https://wapi.kuwo.cn/api/pc/classify/playlist/getRcmPlayList?pn=$page&rn=$HOT_SIZE&order=hot"))
        check(json.optInt("code") == 200)
        return decodeHotShelves(json.getJSONObject("data"), page)
    }

    internal fun decodeHotShelves(data: JSONObject, page: Int): CloudPage<CatalogShelf> {
        require(page >= 0)
        val rows = data.getJSONArray("data")
        val items = decodeShelves(rows)
        val total = data.optInt("total", -1).takeIf { it > 0 }
        val more = items.isNotEmpty() && (total?.let { (page + 1L) * HOT_SIZE < it } ?: (rows.length() >= HOT_SIZE))
        return CloudPage(items, page + 1, more, total)
    }

    private fun decodeShelves(rows: org.json.JSONArray): List<CatalogShelf> {
        return (0 until rows.length()).mapNotNull { i ->
            val row = rows.optJSONObject(i) ?: return@mapNotNull null
            val pid = row.optString("id").takeIf { kuwoPattern.matches(it) && it.any { digit -> digit != '0' } } ?: return@mapNotNull null
            val title = titleOf(row, "name").ifBlank { return@mapNotNull null }
            CatalogShelf(pid, title, imageOf(row, "img500", "img", "img300"),
                sequenceOf("total", "songnum", "musicnum", "count").map { row.optInt(it) }.firstOrNull { it > 0 }, editorial = true)
        }.distinctBy { it.id }
    }

    internal fun editorialPage(id: String, offset: Int): CloudPage<Song> {
        val size = CatalogClient.SIZE
        require(kuwoPattern.matches(id) && offset >= 0 && offset % size == 0)
        val json = JSONObject(text("https://wapi.kuwo.cn/api/www/playlist/playListInfo?pid=$id&pn=${offset/size+1}&rn=$size"))
        check(json.optInt("code") == 200)
        val data = json.getJSONObject("data")
        check(data.optString("id") == id)
        return chartPage(data, offset, size)
    }

    internal fun chartTracks(id:String,offset:Int,size:Int=CatalogClient.SIZE):CloudPage<Song> {
        require(charts.any { it.id==id } && offset>=0 && size in 1..100 && offset%size==0)
        val data=JSONObject(text("https://kbangserver.kuwo.cn/ksong.s?from=pc&fmt=json&pn=${offset/size}&rn=$size&type=bang&data=content&id=$id"))
        return chartPage(data,offset,size)
    }
    internal fun chartPage(data:JSONObject,offset:Int,size:Int=CatalogClient.SIZE):CloudPage<Song> {
        val rows=data.optJSONArray("musiclist") ?: data.getJSONArray("musicList")
        val songs=(0 until rows.length()).mapNotNull { i ->
            val row=rows.optJSONObject(i) ?: return@mapNotNull null
            val rid=row.optLong("rid",row.optLong("id")).takeIf { it>0 } ?: return@mapNotNull null
            val name=titleOf(row,"name","songname").ifBlank { return@mapNotNull null }
            val seconds=row.optLong("song_duration").takeIf { it>0 } ?: row.optLong("duration")
            Song(rid,name,row.optString("artist"),row.optString("album"),albumId=row.optLong("albumid"),
                duration=seconds.coerceIn(0,86400)*1000L,uri="aura://catalog/kuwo/$rid",provider=KW,cloud=true,
                artwork=imageOf(row,"albumpic","pic").ifBlank {
                    if(i==0 && offset==0) imageOf(data,"v9_pic2") else ""
                }.ifBlank { "kuwo-cover://$rid" },vip=row.optJSONObject("payInfo")?.optInt("listen_fragment")==1 || row.optInt("pay")>0 || row.optBoolean("isListenFee"))
        }.distinctBy { it.key }
        val total=data.optInt("num",data.optInt("total",-1)).takeIf { it>0 }
        val next=offset+size
        return CloudPage(songs,next,songs.isNotEmpty() && (total?.let { next < it } ?: (rows.length() >= size)),total)
    }

    internal fun resolveImage(key:String):String? {
        val raw=if(key.startsWith("kuwo-chart://")) {
            val id=key.removePrefix("kuwo-chart://")
            if(charts.none { it.id==id }) return null
            chartTracks(id,0,1).items.firstOrNull()?.artwork ?: return null
        } else key
        val link=if(raw.startsWith("kuwo-cover://")) {
            val rid=raw.removePrefix("kuwo-cover://")
            if(!kuwoPattern.matches(rid)) return null
            text("https://artistpicserver.kuwo.cn/pic.web?corp=kuwo&type=rid_pic&pictype=500&size=500&rid=$rid").trim()
        } else raw
        return image(link).toHttpUrlOrNull()?.takeIf { it.isHttps && it.port==443 && it.host.endsWith(".kuwo.cn") }?.toString()
    }

    private fun image(raw: String): String {
        // 酷我图床给的是明文 http 地址；同一主机提供 https，升级后再做校验。
        val value = raw.trim().let { if(it.startsWith("//")) "https:$it" else it.replaceFirst("http://", "https://") }
        if (value.isBlank()) return ""
        // 与波点一致：接口给出的 http(s) 地址直接采用，只做基本结构检查。
        // 之前用严格的 https/端口校验，会把酷我图床实际可用的地址挡掉。
        val url = value.toHttpUrlOrNull()
        if (url != null) {
            if (url.host.contains('.') && url.username.isEmpty() && url.password.isEmpty()) return catalogArt(value)
            return ""
        }
        val path = value.removePrefix("/").removePrefix("star/albumcover/").replaceFirst(Regex("^(?:120|150|240|300|500|700)/"), "")
        if (!path.matches(Regex("[A-Za-z0-9_./-]{4,200}"))) return ""
        return "https://img1.kuwo.cn/star/albumcover/500/$path"
    }

    /** 只记录协议与主机，用来判断图片字段是完整地址还是图床路径。 */
    private fun imageForm(raw: String): String {
        val value = raw.trim()
        if (value.isBlank()) return "blank"
        val scheme = value.substringBefore("://", "")
        if (scheme.isEmpty()) return "path:" + value.take(12)
        val host = value.substringAfter("://").substringBefore('/')
        return scheme + "://" + host
    }

    private fun imageOf(row: JSONObject, vararg keys: String): String {
        return keys.firstNotNullOfOrNull { key ->
            row.optString(key).takeUnless { it.isBlank() || it=="null" }?.let(::image)?.takeIf { it.isNotBlank() }
        }.orEmpty()
    }

    private fun titleOf(row: JSONObject, vararg keys: String): String =
        keys.firstNotNullOfOrNull { row.optString(it).takeIf { v -> v.isNotBlank() && v != "null" } }.orEmpty()

    internal fun song(row: JSONObject): Song? {
        val rid = row.optString("MUSICRID").ifBlank { row.optString("rid") }.removePrefix("MUSIC_")
            .takeIf { it.isNotBlank() && kuwoPattern.matches(it) } ?: return null
        val name = titleOf(row, "SONGNAME", "NAME", "name", "title").takeUnless { it.isBlank() } ?: return null
        val pay=row.optJSONObject("payInfo")
        val cover = imageOf(row, "web_albumpic_short", "album_pic", "albumpic", "pic").ifBlank { "kuwo-cover://$rid" }
        return Song(
            id = rid.toLongOrNull() ?: return null, title = name, artist = titleOf(row,"ARTIST","artist"), album = titleOf(row,"ALBUM","album"),
            albumRemoteId = titleOf(row,"ALBUMID","albumid","albumId"),
            duration = (row.optString("DURATION").toLongOrNull() ?: 0L) * 1000L,
            uri = "aura://catalog/kuwo/$rid", artwork = cover,
            cloud = true, provider = KW, vip = if(pay==null) row.optInt("bitSwitch",1)==0 else
                pay.optInt("paytype")>0 || pay.optInt("listen_fragment")>0 || pay.optInt("cannotOnlinePlay")>0,
        )
    }

    internal fun search(c: Context, query: String, offset: Int): CloudPage<Song> = searchPage(query,offset,false)

    internal fun freePlaybackMatch(original:Song):Song? {
        val rows=searchPage("${original.title} ${original.artist}",0,true).items
        return SourceRoute.freePlaybackRecording(original,rows)
    }

    internal fun matchingFreeSong(original:Song):Song? {
        val candidates=searchPage("${original.title} ${original.artist}",0,true).items
        return SourceRoute.uniqueRecording(original,candidates)
    }

    private fun searchPage(query:String,offset:Int,freeOnly:Boolean):CloudPage<Song> {
        val page = offset / CatalogClient.SIZE
        val url = "https://www.kuwo.cn/search/searchMusicBykeyWord".toHttpUrl().newBuilder()
            .addQueryParameter("vipver", "1").addQueryParameter("client", "kt").addQueryParameter("ft", "music")
            .addQueryParameter("cluster", "0").addQueryParameter("strategy", "2012")
            .addQueryParameter("encoding", "utf8").addQueryParameter("rformat", "json")
            .addQueryParameter("mobi", "1").addQueryParameter("issubtitle", "1")
            .addQueryParameter("show_copyright_off", "1")
            .addQueryParameter("pn", page.toString()).addQueryParameter("rn", CatalogClient.SIZE.toString())
            .addQueryParameter("all", query.ifBlank { "热门" })
            .build().toString()
        val json = parseLooseKuwoJson(text(url)) ?: throw IOException("KUWO_FORMAT")
        val rows = json.optJSONArray("abslist") ?: return CloudPage(emptyList(), offset, false)
        val songs = (0 until rows.length()).mapNotNull {
            val row=rows.optJSONObject(it) ?: return@mapNotNull null
            if(freeOnly && !SourceRoute.publicTrack(row.optJSONObject("payInfo"))) return@mapNotNull null
            song(row)
        }.distinctBy { it.key }
        val total = json.optString("TOTAL").toIntOrNull()?.takeIf { it >= 0 }
        val next = offset + CatalogClient.SIZE
        return CloudPage(songs, next, searchWindowHasMore(rows.length(), next, CatalogClient.SIZE, total), total)
    }

    /**
     * 酷我 MV 搜索：legacy r.s 接口，ft=video，pn 从 0 起；响应是单引号 JSON（见 parseLooseKuwoJson）。
     * 只有顶层 vid 可播放；MUSICRID 是音频 rid，不能当作 MV id。
     */
    internal fun searchMv(query: String, offset: Int): CloudPage<MusicSearchHit> {
        val q = query.trim()
        if (q.isBlank() || offset < 0) return CloudPage(emptyList(), offset, false)
        val size = 20
        val page = offset / size
        val url = "https://search.kuwo.cn/r.s".toHttpUrl().newBuilder()
            .addQueryParameter("all", q)
            .addQueryParameter("ft", "video")
            .addQueryParameter("pn", page.toString())
            .addQueryParameter("rn", size.toString())
            .addQueryParameter("rformat", "json")
            .addQueryParameter("encoding", "utf8")
            .build().toString()
        val json = parseLooseKuwoJson(text(url)) ?: throw IOException("KUWO_FORMAT")
        val (items, total) = parseKuwoMvSearch(json)
        val next = offset + size
        val hasMore = items.isNotEmpty() && (if (total > 0) next < total else items.size >= size)
        return CloudPage(items, next, hasMore, total.takeIf { it > 0 })
    }

    /** Kuwo MV: convert_url3?format=mp4. Only an .mp4 result is accepted; tracks without an MV return mp3 and are skipped. */
    internal fun mvUrlStrict(rid: String): String? {
        if (!kuwoPattern.matches(rid)) return null
        val url = "https://antiserver.kuwo.cn/anti.s?type=convert_url3&rid=MUSIC_$rid&format=mp4"
        return parseKuwoMvUrl(text(url))
    }

    internal fun mvUrl(rid: String): String? = runCatching { mvUrlStrict(rid) }.getOrNull()

    /** Plain-text URL, not JSON. Higher bitrates use the signed web endpoint and fall back to 128k mp3. */
    internal fun audio(c: Context, rid: String, level: String): String? {
        if (!kuwoPattern.matches(rid)) return null
        val br = when (level) { "flac" -> "flac"; "320" -> "320kmp3"; else -> "128kmp3" }
        val signed = run {
            val url = "https://mobi.kuwo.cn/mobi.s".toHttpUrl().newBuilder()
                .addQueryParameter("f", "web")
                .addQueryParameter("source", "kwplayercar_ar_6.0.0.9_B_jiakong_vh.apk")
                .addQueryParameter("from", "PC").addQueryParameter("type", "convert_url_with_sign")
                .addQueryParameter("br", br).addQueryParameter("rid", rid)
                .addQueryParameter("user", UUID.randomUUID().toString())
                .build().toString()
            val response = JSONObject(text(url))
            val audio = response.optJSONObject("data")
            if (CatalogClient.blocked(response) || (audio != null && CatalogClient.blocked(audio))) return null
            audio?.optString("url").orEmpty()
        }
        val candidate = signed.ifBlank {
            if (level != "128") return null
            text("https://antiserver.kuwo.cn/anti.s?type=convert_url&rid=MUSIC_$rid&format=mp3&response=url")
        }
        return catalogMediaLink(candidate.trim())
    }

    // ---- 账号登录与账号歌单（PC 客户端内部协议） ----

    private fun devId(c: Context): String {
        val prefs = CatalogClient.prefs(c)
        prefs.getString("kuwo.devid", null)?.takeIf { it.length == 16 }?.let { return it }
        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        prefs.edit().putString("kuwo.devid", id).apply()
        return id
    }

    private fun client(ua: String) = CloudHttpClient.api.newBuilder().callTimeout(12, TimeUnit.SECONDS).build()

    internal fun qrToken(c: Context): String {
        val url = "https://i.kuwo.cn/qrlogin/token".toHttpUrl().newBuilder()
            .addQueryParameter("devId", devId(c)).addQueryParameter("devName", "PC")
            .addQueryParameter("src", "mbox").addQueryParameter("from", "pc")
            .addQueryParameter("devType", "pc").addQueryParameter("version", "1.0.0")
            .build().toString()
        val json = runCatching { JSONObject(text(url)) }.getOrElse { throw IOException("KUWO_FORMAT") }
        if (json.optInt("ret", -1) != 0) throw LoginIssue("酷我未签发扫码标识，请稍后重试")
        return json.optString("token").takeIf { it.isNotBlank() } ?: throw LoginIssue("酷我未签发扫码标识，请稍后重试")
    }

    internal fun qrImage(token: String): String {
        val request = Request.Builder().url("https://i.kuwo.cn/qrlogin/qrcode/unionPC/$token").build()
        val bytes = CloudHttpClient.api.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("KUWO_QR_${response.code}")
            response.body?.bytes() ?: ByteArray(0)
        }
        if (bytes.isEmpty() || bytes.size > 2_000_000) throw IOException("KUWO_QR_SIZE")
        return android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    }

    /** 1001 waiting, 1002 scanned, 1003/1004 expired. Success carries uid and sid. 网络/解析异常抛出供重试。 */
    internal fun qrCheck(c: Context, token: String): KugouLoginResult {
        val raw = text("https://i.kuwo.cn/qrlogin/check/$token")
        val json = try { JSONObject(raw) } catch(e: org.json.JSONException) { throw IOException("KUWO_QR_RESPONSE") }
        val uid = json.optString("uid")
        val sid = json.optString("sid")
        if (uid.isNotBlank() && sid.isNotBlank()) {
            AppLogManager.traceMusicDetail("kuwo_login_shape "+AccountWire.shape(json))
            val nickname = listOf("nickname", "nickName", "name", "userName")
                .firstNotNullOfOrNull { json.optString(it).takeIf { v -> v.isNotBlank() && v != "null" } }.orEmpty()
            val avatar = listOf("avatar", "avatarUrl", "headimg", "headImg", "pic", "logo")
                .firstNotNullOfOrNull { json.optString(it).takeIf { v -> v.isNotBlank() && v != "null" } }.orEmpty()
            return KugouLoginResult(true, "登录成功", uid.toLongOrNull() ?: 0L, nickname, avatar, "$uid:$sid")
        }
        return when (json.optInt("ret", -1)) {
            1002 -> KugouLoginResult(false, "已扫码，请在手机上确认")
            1003, 1004 -> KugouLoginResult(false, "二维码已过期")
            1000, 1001 -> KugouLoginResult(false, "等待扫码")
            else -> KugouLoginResult(false, "等待扫码")
        }
    }

    private fun sessionQuery(c: Context, session: String, extra: List<Pair<String, String>>): String {
        val url = "https://nplserver.kuwo.cn/pl.svc".toHttpUrl().newBuilder()
            .addQueryParameter("encode", "utf-8").addQueryParameter("plat", "pc")
            .addQueryParameter("corp", "kuwo").addQueryParameter("uid", session.substringBefore(':'))
            .addQueryParameter("sid", session.substringAfter(':')).addQueryParameter("devid", "0")
            .addQueryParameter("prod", "MUSIC_9.6.0.0_UG1")
            .addQueryParameter("ttime", System.currentTimeMillis().toString())
            .addQueryParameter("source", " ")
            .apply { extra.forEach { addQueryParameter(it.first, it.second) } }
            .build().toString()
        val request = Request.Builder().url(url).header("User-Agent", "kwmusic/9.6.0.0").build()
        return client("kwmusic/9.6.0.0").newBuilder().followSslRedirects(false).build().newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("KUWO_HTTP_${response.code}")
            response.body?.string().orEmpty()
        }
    }

    private fun form(url: String, body: String): String {
        val request = Request.Builder().url(url).header("User-Agent", "kwmusic/9.6.0.0")
            .post(body.toRequestBody("application/x-www-form-urlencoded".toMediaType())).build()
        return client("kwmusic/9.6.0.0").newBuilder().followSslRedirects(false).build().newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("KUWO_HTTP_${response.code}")
            response.body?.string().orEmpty()
        }
    }

    /** 账号资料与会员状态。data 为空表示未知；到期时间早于服务器时间表示非会员。 */
    internal fun profile(c: Context, session: String): CatalogProfile? {
        val uid = session.substringBefore(':')
        val sid = session.substringAfter(':')
        if (uid.isBlank() || sid.isBlank()) return null
        val info = runCatching { JSONObject(form("https://vip1.kuwo.cn/vip/v2/sysinfo", "op=gui&uid=$uid&sid=$sid")) }.getOrNull()
        val user = info?.optJSONObject("data")
        val vip = runCatching { JSONObject(form("https://vip1.kuwo.cn/vip/v2/user/vip", "op=ui&uid=$uid&sid=$sid")) }.getOrNull()
        val vipData = vip?.optJSONObject("data")
        val ctime = vip?.optLong("ctime", 0L) ?: 0L
        val expire = vipData?.optString("vipExpire")?.toLongOrNull() ?: 0L
        val member = when {
            vipData == null || vipData.length() == 0 -> null
            expire > 0L && ctime > 0L -> expire > ctime
            else -> false
        }
        if (user == null && member == null) return null
        return CatalogProfile(
            user?.optString("NICKNAME")?.ifBlank { user.optString("NAME") }.orEmpty(),
            user?.optString("PIC").orEmpty(), member,
            if (member == true) expireText(expire) else "")
    }

    /** 歌单行本身可能不带封面，这时用第一首歌的封面。 */
    private fun firstTrackCover(c: Context, session: String, pid: String): String {
        val body = runCatching {
            sessionQuery(c, session, listOf("op" to "pl3_getlist", "pid" to pid, "sig" to "0", "pn" to "0"))
        }.getOrNull()
        if (body == null) {
            AppLogManager.traceMusicDetail("kuwo_fallback request_failed")
            return ""
        }
        val rows = runCatching { JSONObject(body).optJSONObject("info")?.optJSONArray("musiclist") }.getOrNull()
        if (rows == null) {
            AppLogManager.traceMusicDetail("kuwo_fallback no_rows "+AccountWire.shape(JSONObject(body)))
            return ""
        }
        val first = rows.optJSONObject(0)
        if (first == null) {
            AppLogManager.traceMusicDetail("kuwo_fallback empty_list")
            return ""
        }
        val cover = imageOf(first, "albumpic", "pic", "album_pic", "web_albumpic_short", "hts_MVPIC")
        AppLogManager.traceMusicDetail("kuwo_fallback resolved="+(cover.isNotBlank()))
        return cover
    }

    /** Confirms the stored session and reads the account's playlists. type=MYFAVORITE is 「我喜欢」. */
    internal fun accountPlaylists(c: Context, session: String): List<AccountList> {
        val body = runCatching { sessionQuery(c, session, listOf("op" to "pl3_getuserlists")) }
            .onFailure { AppLogManager.traceMusicDetail("kuwo_pl_failed "+it.javaClass.simpleName) }
            .getOrNull() ?: return emptyList()
        val json = runCatching { JSONObject(body) }.getOrNull()
        if (json == null) {
            AppLogManager.traceMusicDetail("kuwo_pl_format length="+body.length)
            return emptyList()
        }
        val rows = json.optJSONObject("data")?.optJSONArray("plist") ?: json.optJSONArray("plist")
        if (rows == null) {
            AppLogManager.traceMusicDetail("kuwo_pl_shape "+AccountWire.shape(json))
            return emptyList()
        }
        if (rows.length() > 0) {
            val keys = rows.optJSONObject(0)?.keys()?.asSequence()?.take(40)?.sorted()?.joinToString(",").orEmpty()
            val types = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.optString("type") }
                .filter { it.isNotBlank() }.distinct().sorted().joinToString("|")
            AppLogManager.traceMusicDetail("kuwo_pl_rows count="+rows.length()+" keys{"+keys+"} types{"+types+"}")
        }

        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val type = row.optString("type")
            val liked = type.equals("MYFAVORITE", true)
            // Every row carries a different type, so the type alone cannot tell a real playlist from a
            // system collection. System collections come back without a title; 「我喜欢」 always stays.
            val name = titleOf(row, "title", "name", "dissname", "specialname")
            if (name.isBlank() && !liked) return@mapNotNull null
            val id = row.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            AccountList(id, name.ifBlank { "我喜欢" },
                !liked, row.optString("musicnum").toIntOrNull(), liked = liked,
                cover = imageOf(row, "pic", "img", "cover", "web_albumpic_short")
                    .ifBlank { row.optJSONObject("info")?.let { imageOf(it, "pic", "img", "cover", "albumpic", "web_albumpic_short") } }
                    .orEmpty()
                    .ifBlank {
                        // 每次同步最多补 8 个，避免账号页因为封面变慢。
                        ""
                    })
        }.distinctBy { it.key }
    }

    internal fun playlistTracks(c: Context, session: String, id: String, offset: Int): CloudPage<Song> {
        val body = runCatching {
            sessionQuery(c, session, listOf("op" to "pl3_getlist", "pid" to id, "sig" to "0", "pn" to "0"))
        }.getOrNull()
        if (body == null) {
            AppLogManager.traceMusicDetail("kuwo_tracks_failed id="+id.length)
            return CloudPage(emptyList(), offset, false)
        }
        val json = runCatching { JSONObject(body) }.getOrNull()
        val rows = json?.optJSONObject("info")?.optJSONArray("musiclist")
            ?: json?.optJSONObject("data")?.optJSONObject("info")?.optJSONArray("musiclist")
            ?: json?.optJSONObject("data")?.optJSONArray("musiclist")
            ?: json?.optJSONArray("musiclist")
        if (rows == null) {
            AppLogManager.traceMusicDetail("kuwo_tracks_shape "+AccountWire.shape(json))
            return CloudPage(emptyList(), offset, false)
        }
        if (rows.length() > 0) {
            val keys = rows.optJSONObject(0)?.keys()?.asSequence()?.take(40)?.sorted()?.joinToString(",").orEmpty()
            AppLogManager.traceMusicDetail("kuwo_track_row keys{"+keys+"}")
        }
        val songs = (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val rid = row.optString("id").removePrefix("MUSIC_").takeIf { it.isNotBlank() && kuwoPattern.matches(it) }
                ?: return@mapNotNull null
            val name = row.optString("name").takeUnless { it.isBlank() } ?: return@mapNotNull null
            Song(rid.toLongOrNull() ?: return@mapNotNull null, name, row.optString("artist"), row.optString("album"),
                duration = (row.optLong("song_duration").takeIf { it>0 } ?: row.optLong("duration")).coerceIn(0,86400)*1000L,
                uri = "aura://catalog/kuwo/$rid",
                artwork = imageOf(row, "albumpic", "pic", "album_pic", "web_albumpic_short").ifBlank { "kuwo-cover://$rid" },
                cloud = true, provider = KW, vip = row.optInt("pay", 0) > 0)
        }.distinctBy { it.key }
        return CloudPage(songs.drop(offset).take(CatalogClient.SIZE), offset + CatalogClient.SIZE,
            songs.size > offset + CatalogClient.SIZE, rows.length())
    }
}

