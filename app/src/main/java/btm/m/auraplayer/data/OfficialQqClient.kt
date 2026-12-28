package btm.m.auraplayer.data

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Official QQ Music endpoints used when no self-hosted QQMusicApi service is configured. */
internal class OfficialQqClient(
    private val cookie: () -> String,
    private val uin: () -> String,
    private val client: OkHttpClient,
    private val uOrigin: String = "https://u.y.qq.com",
    private val cOrigin: String = "https://c.y.qq.com",
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    private val trackInfoCache = java.util.concurrent.ConcurrentHashMap<String, QqTrackFileInfo>()

    internal data class QqTrackFileInfo(
        val mediaMid: String,
        val intervalSec: Long,
        val fileJson: JSONObject,
        val qualities: List<btm.m.auraplayer.playback.CloudQuality>,
    )

    internal fun rememberTrackInfo(songmid: String, trackOrFile: JSONObject, intervalSec: Long = 0L) {
        if (songmid.isBlank()) return
        val file = trackOrFile.optJSONObject("file") ?: trackOrFile
        val durationSec = trackOrFile.optLong("interval", intervalSec).coerceAtLeast(0L)
        val mediaMid = file.optString("media_mid").ifBlank { songmid }
        val qualities = QqMusicApi.parseTrackQualities(trackOrFile, durationSec)
        if (qualities.isNotEmpty() || file.has("media_mid")) {
            trackInfoCache[songmid] = QqTrackFileInfo(mediaMid, durationSec, file, qualities)
        }
    }

    internal fun cachedMediaMid(songmid: String): String = trackInfoCache[songmid]?.mediaMid.orEmpty()

    internal fun cachedQualities(songmid: String): List<btm.m.auraplayer.playback.CloudQuality> =
        trackInfoCache[songmid]?.qualities.orEmpty()

    internal fun qualityDetails(songmid: String): List<btm.m.auraplayer.playback.CloudQuality> {
        val fetched = runCatching { fetchTrackInfo(songmid) }
        fetched.getOrNull()?.let { info ->
            if (info.qualities.isNotEmpty()) return info.qualities
        }
        val cached = trackInfoCache[songmid]?.qualities.orEmpty()
        if (cached.isNotEmpty()) return cached
        fetched.exceptionOrNull()?.let { throw it }
        return emptyList()
    }

    private fun fetchTrackInfo(songmid: String): QqTrackFileInfo? {
        val primary = runCatching {
            musicu(mapOf("songinfo" to JSONObject().apply {
                put("module", "music.pf_song_detail_svr")
                put("method", "get_song_detail_yqq")
                put("param", JSONObject().apply {
                    put("song_mid", songmid)
                    put("song_type", 0)
                })
            })).optJSONObject("songinfo")?.optJSONObject("data")?.optJSONObject("track_info")
        }
        val primaryTrack = primary.getOrNull()
        if (primaryTrack != null) {
            rememberTrackInfo(songmid, primaryTrack)
            trackInfoCache[songmid]?.takeIf { it.qualities.isNotEmpty() }?.let { return it }
        }
        val fallback = runCatching {
            val url = "$cOrigin/v8/fcg-bin/fcg_play_single_song.fcg?songmid=$songmid&tpl=yqq_song_detail&format=json"
            getJson(url).optJSONArray("data")?.optJSONObject(0)
        }
        val fallbackTrack = fallback.getOrNull()
        if (fallbackTrack != null) {
            rememberTrackInfo(songmid, fallbackTrack)
            trackInfoCache[songmid]?.let { return it }
        }
        if (primary.isFailure && fallback.isFailure) {
            throw (primary.exceptionOrNull() ?: fallback.exceptionOrNull()!!)
        }
        return trackInfoCache[songmid]
    }

    private fun cookies(): Map<String, String> = QqSession(cookie()).cookies

    private fun effectiveUin(session: QqSession = QqSession(cookie())): String {
        return session.uin()
            .ifEmpty { QqSession.normalizeUin(uin()) }.ifEmpty { "0" }
    }

    private fun gtk(): Long = QqSession(cookie()).gtk()

    private fun guid(map: Map<String, String> = cookies()): String =
        map["pgv_pvid"]?.takeIf { it.isNotBlank() } ?: "1234567890"

    private fun getJson(url: String): JSONObject {
        val session = QqSession(cookie())
        val authenticatedUrl = url.toHttpUrl().newBuilder()
            .setQueryParameter("uin", effectiveUin(session))
            .setQueryParameter("g_tk", session.gtk().toString())
            .setQueryParameter("g_tk_new_20200303", session.gtk(modern = true).toString())
            .build()
        val request = Request.Builder().url(authenticatedUrl).get()
            .header("Referer", "https://y.qq.com/")
            .header("User-Agent", ua)
            .header("Accept", "application/json")
            .apply { cookie().takeIf { it.isNotBlank() }?.let { header("Cookie", it) } }
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw CloudApiException(response.code, "HTTP ${response.code}")
            val body = response.body?.string().orEmpty().trim()
            val cleaned = if (body.startsWith("callback(") && body.endsWith(")")) body.substring(9, body.length - 1) else body
            return try { JSONObject(cleaned.ifEmpty { "{}" }) } catch (_: Exception) { throw IOException("INVALID_RESPONSE") }
        }
    }

    private fun musicu(blocks: Map<String, JSONObject>, authenticated: Boolean = true): JSONObject {
        val cookieHeader = if (authenticated) cookie() else ""
        val payload = JSONObject()
        if (authenticated) {
            val session = QqSession(cookieHeader)
            // Align with y.qq.com's web comm (captured from the unsigned musicu.fcg route) so writes
            // are accepted the same way the web client's are. uin/g_tk stay numeric for existing callers.
            payload.put("comm", JSONObject().apply {
                put("needNewCode", 1)
                put("notice", 0)
                put("platform", "yqq.json")
                put("cv", 4747474)
                put("ct", 24)
                put("format", "json")
                put("inCharset", "UTF-8")
                put("outCharset", "UTF-8")
                put("uin", effectiveUin(session))
                put("g_tk", session.gtk())
                put("g_tk_new_20200303", session.gtk(modern = true))
            })
        }
        blocks.forEach { (k, v) -> payload.put(k, v) }
        val request = Request.Builder().url("$uOrigin/cgi-bin/musicu.fcg").post(payload.toString().toRequestBody(jsonMedia))
            .header("Referer", "https://y.qq.com/")
            .header("Origin", "https://y.qq.com")
            .header("User-Agent", ua)
            .apply { if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader) }
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw CloudApiException(response.code, "HTTP ${response.code}")
            val json = try { JSONObject(response.body?.string().orEmpty()) } catch (_: Exception) { throw IOException("INVALID_RESPONSE") }
            val code = json.optInt("code", 0)
            if (code != 0) throw qqError(code, null)
            return json
        }
    }

    /** Translates QQ error codes the way the web client / qq-music-cli does. */
    private fun qqError(code: Int, serverMessage: String?): CloudApiException = when (code) {
        in AUTH_CODES -> CloudApiException(301, "SESSION_EXPIRED")
        in RISK_CODES -> CloudApiException(429, "QQ_RISK_CONTROL")
        SIGN_REQUIRED_CODE -> CloudApiException(2000, "QQ_SIGN_REQUIRED")
        LIKED_REFUSED_CODE -> CloudApiException(80105, "QQ_LIKED_REFUSED")
        else -> CloudApiException(code, serverMessage?.takeIf { it.isNotBlank() && it != "null" } ?: "QQ API $code")
    }

    /** Reads the MV id (track_info.mv.vid) of a song; null when the track has no MV. */
    internal fun mvVid(songmid: String): String? {
        if (songmid.isBlank()) return null
        val resp = musicu(mapOf("songinfo" to JSONObject().apply {
            put("module", "music.pf_song_detail_svr")
            put("method", "get_song_detail_yqq")
            put("param", JSONObject().apply {
                put("song_mid", songmid)
                put("song_type", 0)
            })
        }))
        return parseQqMvVid(resp)
    }

    /** Lists MV renditions (freeflow_url) for a vid obtained from [mvVid]. */
    internal fun mvQualities(vid: String): List<MvQuality> {
        if (vid.isBlank()) return emptyList()
        val block = JSONObject().apply {
            put("module", "gosrf.Stream.MvUrlProxy")
            put("method", "GetMvUrls")
            put("param", JSONObject().apply {
                put("vids", JSONArray().put(vid))
                put("request_type", 10001)
            })
        }
        val resp = musicu(mapOf("req_0" to block))
        return parseQqMvQualities(resp, vid)
    }

    private val txMobileUa = "QQMusic 14090508(android 12)"

    /** 插件 zzc 签名（SHA-1 大写 hex 的片段 + XOR 混淆 base64）。纯函数，便于单测。 */
    internal fun zzcSign(text: String): String {
        val hash = java.security.MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { String.format(java.util.Locale.US, "%02X", it) }
        val p1 = PART_1.joinToString("") { hash.getOrNull(it)?.toString().orEmpty() }
        val p2 = PART_2.joinToString("") { hash.getOrNull(it)?.toString().orEmpty() }
        val bytes = ByteArray(SCRAMBLE.size) { i ->
            (SCRAMBLE[i] xor hash.substring(i * 2, i * 2 + 2).toInt(16)).toByte()
        }
        val b64 = java.util.Base64.getEncoder().encodeToString(bytes).replace(Regex("[\\/+=]"), "")
        return ("zzc" + p1 + b64 + p2).lowercase()
    }

    /** 带 zzc 签名的 musics.fcg 请求（插件 signedRequest）：手机 UA + 登录 Cookie。 */
    private fun signedRequest(payload: JSONObject): JSONObject {
        val cookieHeader = cookie()
        val bodyStr = payload.toString()
        val request = Request.Builder().url("$uOrigin/cgi-bin/musics.fcg?sign=${zzcSign(bodyStr)}")
            .post(bodyStr.toRequestBody(jsonMedia))
            .header("User-Agent", txMobileUa)
            .header("Referer", "https://y.qq.com/")
            .apply { if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader) }
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw CloudApiException(response.code, "HTTP ${response.code}")
            return try { JSONObject(response.body?.string().orEmpty()) } catch (_: Exception) { throw IOException("INVALID_RESPONSE") }
        }
    }

    /** 移动端搜索公共 comm（对齐 Sollin QQ 插件 txMobileComm）；MV 搜索只走签名通道。 */
    private fun txMobileComm(): JSONObject = JSONObject().apply {
        put("ct", "11"); put("cv", "14090508"); put("v", "14090508"); put("tmeAppID", "qqmusic")
        put("phonetype", "EBG-AN10"); put("os_ver", "12")
        put("OpenUDID", "0"); put("QIMEI36", "0"); put("udid", "0"); put("chid", "0"); put("aid", "0")
        put("oaid", "0"); put("taid", "0"); put("tid", "0"); put("wid", "0"); put("uid", "0"); put("sid", "0")
        put("modeSwitch", "6"); put("teenMode", "0"); put("ui_mode", "2"); put("nettype", "1020"); put("v4ip", "")
    }

    /**
     * QQ 音乐 MV 搜索：DoSearchForQQMusicMobile search_type=4。走现有 zzc 签名通道，不要求登录
     * （无 Cookie 时也返回公开结果）；服务端业务码非 0 时抛出 CloudApiException。
     */
    internal fun mvSearch(query: String, page: Int, size: Int): CloudPage<MusicSearchHit> {
        if (query.isBlank()) return CloudPage(emptyList(), page, false, 0)
        val param = JSONObject().apply {
            put("search_type", 4)
            put("searchid", System.currentTimeMillis().toString() + (10000..99999).random())
            put("query", query)
            put("page_num", page + 1)
            put("num_per_page", size)
            put("highlight", 0); put("nqc_flag", 0); put("multi_zhida", 0)
            put("cat", 2); put("grp", 1); put("sin", 0); put("sem", 0)
        }
        val root = signedRequest(JSONObject().apply {
            put("comm", txMobileComm())
            put("req", JSONObject().apply {
                put("module", "music.search.SearchCgiService")
                put("method", "DoSearchForQQMusicMobile")
                put("param", param)
            })
        })
        val req = root.optJSONObject("req")
        val code = req?.optInt("code", 0) ?: -1
        if (root.optInt("code", 0) != 0 || req == null || code != 0) {
            val msg = req?.optString("message").orEmpty()
            throw CloudApiException(if (code == 0) -1 else code, msg.ifBlank { "QQ MV_SEARCH $code" })
        }
        val (hits, total) = parseQqMvSearch(root)
        val next = page + 1
        val body = req.optJSONObject("data")?.optJSONObject("body")
        val count = (body?.optJSONArray("item_mv") ?: body?.optJSONArray("mv"))?.length() ?: hits.size
        val hasMore = searchWindowHasMore(count, next * size, size, total)
        return CloudPage(hits.sortedByDescending { mvSearchScore(it, Recording.canonical(query)) }, next, hasMore, total.takeIf { it > 0 })
    }

    internal fun catalogRequest(module: String, method: String, params: Map<String, Any> = emptyMap()): JSONObject {
        val block = JSONObject().put("module", module).put("method", method).put("param", JSONObject(params))
        val result = musicu(mapOf("req_0" to block)).optJSONObject("req_0") ?: throw IOException("INVALID_RESPONSE")
        val code = result.optInt("code")
        if (code != 0) throw qqError(code, result.optString("message").ifBlank { result.optJSONObject("data")?.optString("msg") })
        val data = result.optJSONObject("data") ?: throw IOException("INVALID_RESPONSE")
        val ret = data.optInt("retCode", 0)
        if (ret != 0) throw qqError(ret, data.optString("msg"))
        return data
    }

    /** Mobile song lists use type 3, not the custom endpoint's type 2. */
    internal fun playlistSearch(query: String, page: Int, size: Int): CloudPage<MusicSearchHit> {
        val data = musicu(mapOf("req_0" to JSONObject().apply {
            put("module","music.search.SearchCgiService")
            put("method","DoSearchForQQMusicMobile")
            put("param",JSONObject().put("grp",1).put("num_per_page",size).put("page_num",page)
                .put("query",query).put("search_type",3))
        }),authenticated=false).optJSONObject("req_0")?.optJSONObject("data") ?: throw IOException("INVALID_RESPONSE")
        val body = data.optJSONObject("body")
        val rows = body?.optJSONArray("item_songlist") ?: body?.optJSONObject("songlist")?.optJSONArray("list")
            ?: throw IOException("INVALID_RESPONSE")
        val meta = data.optJSONObject("meta")
        val total = meta?.optInt("sum")?.takeIf { it > 0 }
        val next = meta?.optInt("nextpage", Int.MIN_VALUE)?.takeUnless { it == Int.MIN_VALUE }
        val hits = playlistHits(rows, PROVIDER_QQ)
        if (hits.isEmpty() && rows.length() > 0) throw IOException("INVALID_RESPONSE")
        val more = hits.isNotEmpty() && when {
            next != null -> next > page
            total != null -> page * size < total
            else -> rows.length() >= size
        }
        return CloudPage(hits, if (more && next != null) next - 1 else page, more, total)
    }

    internal fun catalogSearch(query: String, category: String, type: Int, page: Int, pageSize: Int): JSONObject {
        // Desktop and legacy search use different type numbers for albums and artists.
        val directoryType = when (category) { "singer" -> 1; "album" -> 2; else -> null }
        if (directoryType != null) {
            try {
                val data = catalogRequest("music.search.SearchCgiService", "DoSearchForQQMusicDesktop",
                    mapOf("grp" to 0, "num_per_page" to pageSize, "page_num" to page,
                        "query" to query, "search_type" to directoryType))
                val section = data.optJSONObject("body")?.optJSONObject(category)
                if (section != null && (section.optJSONArray("list")?.length() ?: 0) > 0) {
                    val count = data.optJSONObject("meta")?.optInt("sum") ?: 0
                    if (count > 0) section.put("total", count)
                    return section
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: IOException) { /* Older servers expose only the legacy directory. */ }
        }
        val url = "$cOrigin/soso/fcgi-bin/client_search_cp".toHttpUrl().newBuilder()
            .addQueryParameter("format", "json")
            .addQueryParameter("w", query)
            .addQueryParameter("p", page.toString())
            .addQueryParameter("n", pageSize.toString())
            .addQueryParameter("t", type.toString())
            .addQueryParameter("cr", "1")
            .build()
        val response = getJson(url.toString())
        val code = response.optInt("code")
        if (code != 0) throw CloudApiException(code, "QQ API $code")
        return response.optJSONObject("data")?.optJSONObject(category) ?: JSONObject()
    }

    /** 发送 QQ 音乐歌曲评论（replyCmId 非空时为楼中楼回复）。返回新评论 CmId。 */
    fun addComment(topId: Long, content: String, replyCmId: String? = null): String {
        val session = QqSession(cookie())
        if (!session.hasCredentials) throw CloudApiException(301, "LOGIN_REQUIRED")
        val param = JSONObject()
            .put("Content", content)
            .put("BizType", 1)
            .put("BizId", topId.toString())
            .put("BizSubType", 2)
        if (!replyCmId.isNullOrBlank()) param.put("RepliedCmId", replyCmId)
        val data = writeComment("AddComment", param)
        val verifyUrl = data.optString("VerifyUrl")
        if (verifyUrl.isNotBlank() && verifyUrl != "null") throw CloudApiException(402, "QQ_COMMENT_VERIFY")
        return data.optString("AddedCmId").ifBlank { data.optString("CmId") }
    }

    /** 删除本人发送的 QQ 音乐评论。 */
    fun deleteComment(cmId: String): Boolean {
        val session = QqSession(cookie())
        if (!session.hasCredentials) throw CloudApiException(301, "LOGIN_REQUIRED")
        writeComment("DelComment", JSONObject().put("CommentId", cmId))
        return true
    }

    private fun writeComment(method: String, param: JSONObject): JSONObject {
        val block = JSONObject().put("module", "music.globalComment.CommentWriteServer").put("method", method).put("param", param)
        val result = musicu(mapOf("req_0" to block)).optJSONObject("req_0") ?: throw IOException("INVALID_RESPONSE")
        val code = result.optInt("code")
        if (code != 0) throw CloudApiException(code, result.optString("message").ifBlank { "QQ API $code" })
        val data = result.optJSONObject("data") ?: throw IOException("INVALID_RESPONSE")
        val sub = data.optInt("SubCode", 0)
        if (sub != 0) throw CloudApiException(sub, data.optString("Msg").ifBlank { "QQ_COMMENT_$sub" })
        return data
    }

    private fun profileHomepage(self: Boolean = false): JSONObject {
        val effUin = effectiveUin()
        val userId = if (self) "0" else effUin
        val url = "$cOrigin/rsc/fcgi-bin/fcg_get_profile_homepage.fcg?cid=205360838&ct=24&cv=4747474&format=json&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq.json&needNewCode=0&userid=$userId&reqfrom=1&reqtype=0&hostUin=0&loginUin=$effUin"
        val json = getJson(url)
        val code = json.optInt("code", 0)
        if (code == 1000 || code == 200003) throw CloudApiException(301, "SESSION_EXPIRED")
        if (code != 0) throw CloudApiException(code, "QQ API $code")
        return json
    }

    fun account(): CloudAccount {
        val session = QqSession(cookie())
        val effUin = effectiveUin(session)
        if (!session.hasCredentials) throw CloudApiException(301, "LOGIN_REQUIRED")
        // userid=0 asks for the authenticated user rather than a possibly public profile.
        val creator = profileHomepage(self = true).optJSONObject("data")?.optJSONObject("creator")
            ?: throw IOException("INVALID_RESPONSE")
        val id = creator.optLong("uin", effUin.toLongOrNull() ?: 0L).takeIf { it > 0L } ?: (effUin.toLongOrNull() ?: 0L)
        val nick = creator.optString("nick").ifBlank { "QQ $effUin" }
        val avatar = creator.optString("headpic")
            .ifBlank { creator.optString("logo") }
            .ifBlank { if (id > 0L) "https://q.qlogo.cn/g?b=qq&nk=$id&s=640" else "" }
            .https()
        return CloudAccount(id, nick, avatar)
    }

    fun vipInfo(): CloudVipInfo {
        val session = QqSession(cookie())
        if (!session.hasCredentials) return CloudVipInfo()
        val data = runCatching { profileHomepage(self = true).optJSONObject("data") }.getOrNull()
        val creator = data?.optJSONObject("creator") ?: return CloudVipInfo()
        return AccountBadges.qq(creator)
    }

    fun subscribedAlbums(offset: Int = 0, limit: Int = 30, parseAlbums: (JSONArray) -> List<CatalogAlbum>): CloudPage<CatalogAlbum> {
        val effUin = effectiveUin()
        if (effUin == "0") return CloudPage(emptyList(), offset, false, 0)
        val url = "$cOrigin/fav/fcgi-bin/fcg_get_profile_order_asset.fcg?ct=24&cv=4747474&cid=205360956&userid=$effUin&reqtype=2&sin=$offset&ein=${offset + limit - 1}&format=json&g_tk=${gtk()}"
        val json = getJson(url)
        if (json.optInt("code", 0) != 0) return CloudPage(emptyList(), offset, false, 0)
        val data = json.optJSONObject("data") ?: JSONObject()
        val list = data.optJSONArray("albumlist") ?: JSONArray()
        val albums = parseAlbums(list).distinctBy { it.remoteId.ifBlank { it.id.toString() } }
        val total = data.optInt("totalalbumnum", 0)
        val next = offset + list.length()
        val hasMore = list.length() > 0 && if (total > 0) next < total else list.length() >= limit
        return CloudPage(albums, next, hasMore, total.takeIf { it > 0 })
    }

    fun purchasedAlbums(offset: Int = 0, limit: Int = 30): CloudPage<CloudPurchasedAlbum> {
        val effUin = effectiveUin()
        if (effUin == "0") return CloudPage(emptyList(), offset, false, 0)
        val resp = runCatching {
            musicu(mapOf("req_0" to JSONObject().apply {
                put("module", "digitalAlbum.DigitalAlbumConsumeSvr")
                put("method", "GetBuyAlbumList")
                put("param", JSONObject().apply {
                    put("uin", effUin)
                    put("start", offset)
                    put("num", limit)
                })
            }))
        }.getOrNull() ?: return CloudPage(emptyList(), offset, false, 0)
        val data = resp.optJSONObject("req_0")?.optJSONObject("data") ?: return CloudPage(emptyList(), offset, false, 0)
        val list = data.optJSONArray("album_list")
            ?: data.optJSONArray("albumList")
            ?: data.optJSONArray("list")
            ?: JSONArray()
        val items = (0 until list.length()).mapNotNull { i ->
            val o = list.optJSONObject(i) ?: return@mapNotNull null
            val mid = o.optString("album_mid", o.optString("albumMid", o.optString("mid")))
            val id = o.optLong("album_id", o.optLong("albumId", o.optLong("id", 0L)))
            val title = o.optString("album_name", o.optString("albumName", o.optString("name")))
            if ((id <= 0L && mid.isBlank()) || title.isBlank()) return@mapNotNull null
            val artwork = o.optString("pic_url", o.optString("cover"))
                .ifBlank { if (mid.isNotBlank()) "https://y.gtimg.cn/music/photo_new/T002R300x300M000$mid.jpg" else "" }
                .https()
            CloudPurchasedAlbum(
                id = if (id > 0L) id else mid.hashCode().toLong().and(0x7fffffffL),
                title = title,
                artist = o.optString("singer_name", o.optString("singerName")),
                artwork = artwork,
                boughtTime = o.optLong("buy_time", 0L) * 1000L,
                amount = o.optInt("buy_num", 1).coerceAtLeast(1),
                provider = PROVIDER_QQ,
                remoteId = mid,
            )
        }.distinctBy { it.remoteId.ifBlank { it.id.toString() } }
        val total = data.optInt("total", items.size)
        val next = offset + list.length()
        return CloudPage(items, next, list.length() > 0 && next < total, total.takeIf { it > 0 })
    }

    fun purchasedSongs(offset: Int = 0, limit: Int = 50, parseSongs: (JSONArray) -> List<Song>): CloudPage<Song> {
        val effUin = effectiveUin()
        if (effUin == "0") return CloudPage(emptyList(), offset, false, 0)
        val candidates = listOf(
            Triple("music.musicasset.BuySongReadServer", "GetBuySongList", JSONObject().apply {
                put("uin", effUin); put("start", offset); put("num", limit)
            }),
            Triple("digitalAlbum.DigitalAlbumConsumeSvr", "GetBuySingleList", JSONObject().apply {
                put("uin", effUin); put("start", offset); put("num", limit)
            }),
            Triple("music.pay.PaySongSvr", "GetBuySongList", JSONObject().apply {
                put("uin", effUin); put("start", offset); put("num", limit)
            }),
        )
        for ((module, method, param) in candidates) {
            val resp = runCatching {
                musicu(mapOf("req_0" to JSONObject().apply {
                    put("module", module)
                    put("method", method)
                    put("param", param)
                }))
            }.getOrNull() ?: continue
            val req = resp.optJSONObject("req_0") ?: continue
            if (req.optInt("code", -1) != 0) continue
            val data = req.optJSONObject("data") ?: continue
            val rawList = data.optJSONArray("song_list")
                ?: data.optJSONArray("songList")
                ?: data.optJSONArray("songlist")
                ?: data.optJSONArray("v_song")
                ?: data.optJSONArray("list")
                ?: continue
            val normalized = JSONArray()
            for (i in 0 until rawList.length()) {
                val entry = rawList.optJSONObject(i) ?: continue
                normalized.put(entry.optJSONObject("song_info") ?: entry.optJSONObject("songInfo") ?: entry)
            }
            val songs = parseSongs(normalized).distinctBy { it.key }
            val total = data.optInt("total", songs.size)
            val next = offset + rawList.length()
            return CloudPage(songs, next, rawList.length() > 0 && next < total, total.takeIf { it > 0 })
        }
        return CloudPage(emptyList(), offset, false, 0)
    }

    fun playlists(): CloudPage<CloudPlaylist> {
        val effUin = effectiveUin()
        if (effUin == "0") return CloudPage(emptyList(), 0, false, 0)
        val ownerId = effUin.toLongOrNull() ?: 0L
        val gTk = gtk()
        val result = mutableListOf<CloudPlaylist>()
        // 0. Own playlists (dirId + tid) via the web playlist manager API; dirId is required for writes.
        val owned = runCatching { ownedPlaylists() }.getOrNull()
        if (owned != null && owned.isNotEmpty()) {
            result += owned
        } else {
            // Fallback when the musicasset route is unavailable.
            // 1. "我喜欢" playlist from profile homepage (often has tid == 0 in created_diss).
            runCatching {
                val myMusic = profileHomepage().optJSONObject("data")?.optJSONArray("mymusic") ?: JSONArray()
                for (i in 0 until myMusic.length()) {
                    val item = myMusic.getJSONObject(i)
                    val id = item.optLong("id")
                    if (id > 0L) result += CloudPlaylist(
                        id = id,
                        name = item.optString("title").ifBlank { "我喜欢的音乐" },
                        count = item.optInt("num0"),
                        artwork = item.optString("picurl").https(),
                        specialType = 5,
                        creatorId = ownerId,
                        provider = PROVIDER_QQ,
                        dirId = 201L,
                    )
                }
            }
            // 2. Created playlists.
            runCatching {
                val url = "$cOrigin/rsc/fcgi-bin/fcg_user_created_diss?hostuin=$effUin&sin=0&size=200&r=${System.currentTimeMillis()}&g_tk=$gTk&format=json&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq.json&needNewCode=0"
                val json = getJson(url)
                if (json.optInt("code", 0) == 0) {
                    val list = json.optJSONObject("data")?.optJSONArray("disslist") ?: JSONArray()
                    for (i in 0 until list.length()) {
                        val o = list.getJSONObject(i)
                        val id = o.optLong("tid", o.optLong("dissid"))
                        if (id > 0L) result += CloudPlaylist(
                            id = id,
                            name = o.optString("diss_name", o.optString("dissname")),
                            count = o.optInt("song_cnt", o.optInt("songnum")),
                            artwork = o.optString("diss_cover", o.optString("imgurl")).https(),
                            specialType = if (o.optInt("dirid") == 201) 5 else 0,
                            creatorId = ownerId,
                            provider = PROVIDER_QQ,
                        )
                    }
                }
            }
        }
        // 3. Collected / subscribed playlists.
        runCatching {
            val url = "$cOrigin/fav/fcgi-bin/fcg_get_profile_order_asset.fcg?ct=24&cv=4747474&cid=205360956&userid=$effUin&reqtype=3&sin=0&ein=50&format=json&g_tk=$gTk"
            val json = getJson(url)
            if (json.optInt("code", 0) == 0) {
                val list = json.optJSONObject("data")?.optJSONArray("cdlist") ?: JSONArray()
                for (i in 0 until list.length()) {
                    val o = list.getJSONObject(i)
                    val id = o.optLong("dissid", o.optLong("tid"))
                    if (id > 0L) result += CloudPlaylist(
                        id = id,
                        name = o.optString("dissname", o.optString("diss_name")),
                        count = o.optInt("songnum", o.optInt("song_cnt")),
                        artwork = o.optString("logo", o.optString("diss_cover")).https(),
                        provider = PROVIDER_QQ,
                    )
                }
            }
        }
        val items = result.distinctBy { it.id }
        return CloudPage(items, items.size, false, items.size)
    }

    fun dailyPlaylistId(): Long? {
        val request = Request.Builder().url("$cOrigin/node/musicmac/v6/index.html")
            .header("Referer", "https://y.qq.com/")
            .header("User-Agent", ua)
            .apply { cookie().takeIf { it.isNotBlank() }?.let { header("Cookie", it) } }
            .build()
        val html = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw CloudApiException(response.code, "HTTP ${response.code}")
            response.body?.string().orEmpty()
        }
        val forYou = html.substringAfter("mod_for_u", "").substringBefore("</ul>")
        return Regex("""<li\b[^>]*>(.*?)</li>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(forYou).firstNotNullOfOrNull { item ->
                if (!Regex("""今日私享|每日推荐|每日30首|Daily\s*30""", RegexOption.IGNORE_CASE).containsMatchIn(item.value)) {
                    return@firstNotNullOfOrNull null
                }
                Regex("""data-rid\s*=\s*["'](\d+)["']""").find(item.value)?.groupValues?.get(1)?.toLongOrNull()
            }
    }

    fun recommendedPlaylists(): List<CloudPlaylist> {
        val url = "$cOrigin/splcloud/fcgi-bin/fcg_get_diss_by_tag.fcg?picmid=1&rnd=${System.currentTimeMillis()}&g_tk=5381&loginUin=0&hostUin=0&format=json&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq.json&needNewCode=0&categoryId=10000000&sortId=5&sin=0&ein=29"
        val json = getJson(url)
        if (json.optInt("code", 0) != 0) return emptyList()
        val list = json.optJSONObject("data")?.optJSONArray("list") ?: JSONArray()
        return List(list.length()) { i ->
            val o = list.getJSONObject(i)
            CloudPlaylist(
                id = o.optLong("dissid", o.optLong("tid")),
                name = o.optString("dissname", o.optString("diss_name")),
                count = o.optInt("songnum", o.optInt("song_cnt")),
                artwork = o.optString("imgurl", o.optString("diss_cover")).https(),
                provider = PROVIDER_QQ,
            )
        }.filter { it.id > 0 }
    }

    fun playlistSongs(id: Long, offset: Int, parseSongs: (JSONArray) -> List<Song>): CloudPage<Song> {
        val pageSize = 100
        val effUin = effectiveUin().toLongOrNull() ?: 0L
        val modern = runCatching {
            catalogRequest("music.srfDissInfo.aiDissInfo", "uniform_get_Dissinfo", mapOf(
                "disstid" to id,
                "login_uin" to effUin,
                "tag" to 1,
                "userinfo" to 1,
                "song_begin" to offset,
                "song_num" to pageSize,
            ))
        }.getOrNull()?.takeIf { data ->
            val rows = data.optJSONArray("songlist")
            data.optInt("code") == 0 && rows != null && (offset > 0 || rows.length() > 0)
        }
        val data = modern ?: run {
            val url = "$cOrigin/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg?type=1&json=1&utf8=1&onlysong=0&new_format=1&disstid=$id&song_begin=$offset&song_num=$pageSize&format=json&inCharset=utf8&outCharset=utf-8&platform=yqq.json&needNewCode=0"
            val json = getJson(url)
            val code = json.optInt("code")
            if (code != 0) throw CloudApiException(code, "QQ API $code")
            json.optJSONArray("cdlist")?.optJSONObject(0) ?: throw IOException("INVALID_RESPONSE")
        }
        val rows = data.optJSONArray("songlist") ?: throw IOException("INVALID_RESPONSE")
        val total = qqPlaylistTotal(data)
        // Offsets count remote rows, including tracks skipped by the parser.
        val nextOffset = offset + rows.length()
        val hasMore = qqNextPage(offset, rows.length(), pageSize, total, data.optInt("hasmore") == 1 || data.optBoolean("hasmore"))
        return CloudPage(parseSongs(rows).distinctBy { it.key }, nextOffset, hasMore, total)
    }

    fun search(
        query: String, offset: Int, pageSize: Int, parseSongs: (JSONArray) -> List<Song>, lyrics: Boolean = false,
    ): CloudPage<Song> {
        val page = offset + 1
        val resp = musicu(mapOf("req_1" to JSONObject().apply {
            put("module", "music.search.SearchCgiService")
            put("method", if (lyrics) "DoSearchForQQMusicMobile" else "DoSearchForQQMusicDesktop")
            put("param", JSONObject().apply {
                put("grp", if (lyrics) 1 else 0)
                put("num_per_page", pageSize)
                put("page_num", page)
                put("query", query)
                put("search_type", if (lyrics) 7 else 0)
            })
        }), authenticated = !lyrics)
        val result = resp.optJSONObject("req_1")
        val code = result?.optInt("code") ?: 0
        if (code != 0) throw CloudApiException(code, "QQ API $code")
        val data = result?.optJSONObject("data") ?: JSONObject()
        val body = data.optJSONObject("body")
        val rawSongs = body?.optJSONObject("song")?.optJSONArray("list")
        val rawLyrics = if (lyrics) body?.optJSONArray("item_song") ?: body?.optJSONObject("lyric")?.optJSONArray("list") else null
        val rows = rawLyrics?.takeIf { it.length() > 0 } ?: rawSongs ?: JSONArray()
        val matches = if (lyrics) JSONArray().apply {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val nested = row.optJSONObject("song") ?: row.optJSONObject("songInfo")
                // QQ's current mobile response stores the lyric excerpt in content.
                val excerpt = sequenceOf(row.opt("lyric"), row.opt("lyricText"), row.opt("content"),
                    row.opt("lyric_hilight"), nested?.opt("lyric"), nested?.opt("content"))
                    .filterIsInstance<String>().any { it.isNotBlank() && it != "null" }
                if (!excerpt) continue
                put(nested ?: row)
            }
        } else rows
        val meta = data.optJSONObject("meta")
        val total = meta?.optInt("sum") ?: data.optInt("totalnum", 0)
        val baseSongs=parseSongs(matches)
        // Resolve only exact, incomplete hits. Never substitute a cover version by title.
        val parsed=if(lyrics || offset!=0) baseSongs else {
            val key=Recording.canonical(query)
            val repairs=baseSongs.filter { (it.album.isBlank() || it.artwork.isBlank() || it.duration<=0) && searchScore(it,key)>=100 }.take(2)
            baseSongs.map { song ->
                if(song !in repairs) song else runCatching {
                    val mid=song.uri.substringAfterLast('/')
                    val detail=musicu(mapOf("songinfo" to JSONObject().apply {
                        put("module","music.pf_song_detail_svr");put("method","get_song_detail_yqq")
                        put("param",JSONObject().put("song_mid",mid).put("song_type",0))
                    })).optJSONObject("songinfo")?.optJSONObject("data")?.optJSONObject("track_info")
                    val full=detail?.let { parseSongs(JSONArray().put(it)).firstOrNull() }
                    if(full==null || full.uri!=song.uri || full.id!=song.id) song else song.copy(
                        album=song.album.ifBlank { full.album }, artwork=song.artwork.ifBlank { full.artwork },
                        artist=song.artist.ifBlank { full.artist }, duration=full.duration.takeIf { it>0 } ?: song.duration,
                        albumRemoteId=song.albumRemoteId.ifBlank { full.albumRemoteId },vip=song.vip || full.vip)
                }.getOrDefault(song)
            }
        }
        val needle=Recording.canonical(query)
        val songs = if(lyrics) parsed else parsed.sortedByDescending { searchScore(it,needle) }

        val hasMore = if (lyrics && meta?.has("nextpage") == true) {
            meta.optInt("nextpage") > page
        } else {
            searchWindowHasMore(rows.length(), page * pageSize, pageSize, total)
        }
        return CloudPage(songs, page, hasMore, total.takeIf { it > 0 })
    }

    fun resolveBlocking(songmid: String, level: String = "standard"): String =
        resolveAudioBlocking(songmid, level).also { btm.m.auraplayer.playback.PlaybackStreams.qqRecords[songmid] = it.info }.url

    internal fun resolveAudioBlocking(songmid: String, level: String): btm.m.auraplayer.playback.ResolvedAudio {
        val map = cookies()
        val effUin = effectiveUin()
        var info = trackInfoCache[songmid]
        if (info == null && level != "standard") {
            info = runCatching { fetchTrackInfo(songmid) }.getOrNull()
        }
        val mediaMid = info?.mediaMid?.takeIf { it.isNotBlank() } ?: songmid
        val file = info?.fileJson
        fun hasSize(vararg keys: String): Boolean {
            if (file == null) return true
            val present = keys.any { file.has(it) }
            return !present || keys.any { file.optLong(it, 0L) > 0L }
        }
        fun hasNewSize(index: Int): Boolean {
            if (file == null || !file.has("size_new")) return true
            val arr = file.optJSONArray("size_new") ?: return true
            return arr.optLong(index, 0L) > 0L
        }
        val candidates = buildList<String?> {
            when (level) {
                "jymaster" -> {
                    if (hasNewSize(0)) add("AI00$mediaMid.flac")
                    if (hasSize("size_hires")) add("RS01$mediaMid.flac")
                    if (hasSize("size_flac")) add("F000$mediaMid.flac")
                    if (hasSize("size_320mp3", "size_320")) add("M800$mediaMid.mp3")
                    if (hasSize("size_192ogg")) add("O600$mediaMid.ogg")
                    if (hasSize("size_128mp3", "size_128")) add("M500$mediaMid.mp3")
                    add(null)
                }
                "vivid" -> {
                    if (hasNewSize(2)) add("Q001$mediaMid.flac")
                    if (hasNewSize(1)) add("Q000$mediaMid.flac")
                    if (hasSize("size_hires")) add("RS01$mediaMid.flac")
                    if (hasSize("size_flac")) add("F000$mediaMid.flac")
                    if (hasSize("size_320mp3", "size_320")) add("M800$mediaMid.mp3")
                    if (hasSize("size_128mp3", "size_128")) add("M500$mediaMid.mp3")
                    add(null)
                }
                "jyeffect" -> {
                    if (hasNewSize(1)) add("Q000$mediaMid.flac")
                    if (hasSize("size_hires")) add("RS01$mediaMid.flac")
                    if (hasSize("size_flac")) add("F000$mediaMid.flac")
                    if (hasSize("size_320mp3", "size_320")) add("M800$mediaMid.mp3")
                    if (hasSize("size_128mp3", "size_128")) add("M500$mediaMid.mp3")
                    add(null)
                }
                "hires", "sky", "dolby" -> {
                    if (hasSize("size_hires")) add("RS01$mediaMid.flac")
                    if (hasSize("size_flac")) add("F000$mediaMid.flac")
                    if (hasSize("size_320mp3", "size_320")) add("M800$mediaMid.mp3")
                    if (hasSize("size_192ogg")) add("O600$mediaMid.ogg")
                    if (hasSize("size_128mp3", "size_128")) add("M500$mediaMid.mp3")
                    add(null)
                }
                "lossless" -> {
                    if (hasSize("size_flac")) add("F000$mediaMid.flac")
                    if (hasSize("size_320mp3", "size_320")) add("M800$mediaMid.mp3")
                    if (hasSize("size_192ogg")) add("O600$mediaMid.ogg")
                    if (hasSize("size_128mp3", "size_128")) add("M500$mediaMid.mp3")
                    add(null)
                }
                "exhigh" -> {
                    if (hasSize("size_320mp3", "size_320")) add("M800$mediaMid.mp3")
                    if (hasSize("size_192ogg")) add("O600$mediaMid.ogg")
                    if (hasSize("size_128mp3", "size_128")) add("M500$mediaMid.mp3")
                    add(null)
                }
                "higher" -> {
                    if (hasSize("size_192ogg")) add("O600$mediaMid.ogg")
                    if (hasSize("size_192aac")) add("C600$mediaMid.m4a")
                    if (hasSize("size_128mp3", "size_128")) add("M500$mediaMid.mp3")
                    add(null)
                }
                else -> {
                    if (info != null) {
                        if (hasSize("size_128mp3", "size_128")) add("M500$mediaMid.mp3")
                        if (hasSize("size_96aac", "size_48aac")) add("C400$mediaMid.m4a")
                    }
                    add(null)
                }
            }
        }.distinct()

        // Standard requests can be resolved immediately. Only fetch additional
        // metadata when the service provided no usable stream on that path.
        val attempts = sequence<String?> {
            yieldAll(candidates)
            if (info == null && level == "standard") {
                val details = runCatching { fetchTrackInfo(songmid) }.getOrNull()
                val mid = details?.mediaMid?.takeIf { it.isNotBlank() } ?: return@sequence
                yield("M500$mid.mp3")
                yield("C400$mid.m4a")
            }
        }
        for (filename in attempts.distinct()) {
            val resp = runCatching {
                musicu(mapOf("req_0" to JSONObject().apply {
                    put("module", "vkey.GetVkeyServer")
                    put("method", "CgiGetVkey")
                    put("param", JSONObject().apply {
                        put("guid", guid(map))
                        put("songmid", JSONArray().put(songmid))
                        put("songtype", JSONArray().put(0))
                        if (filename != null) put("filename", JSONArray().put(filename))
                        put("uin", effUin)
                        put("loginflag", if(effUin=="0") 0 else 1)
                        put("platform", "20")
                    })
                }))
            }.getOrNull() ?: continue
            val data = resp.optJSONObject("req_0")?.optJSONObject("data") ?: continue
            val resolved = OfficialStreams.qq(data,songmid) ?: run {
                val row=data.optJSONArray("midurlinfo")?.optJSONObject(0)
                val path=row?.optString("purl").orEmpty()
                val reason=when {
                    row==null -> "no_row"
                    path.isBlank() || path=="null" -> "empty_path"
                    path.substringBefore('?').substringAfterLast('/').startsWith("L400",true) || path.contains("preview",true) -> "preview"
                    else -> "unusable_path"
                }
                MusicSourceLog.resolve("official qq unavailable result="+row?.optInt("result",-1)+" reason="+reason+" rows="+data.optJSONArray("midurlinfo")?.length())
                null
            } ?: continue
            val attempted = filename?.let { QqMusicApi.streamInfoFromUrl(it, "standard").level } ?: "standard"
            return btm.m.auraplayer.playback.ResolvedAudio(resolved,
                QqMusicApi.streamInfoFromUrl(resolved, attempted, info?.qualities.orEmpty()))
        }
        throw IOException("UNAVAILABLE_SONG")
    }

    fun albumTracks(albumMidOrId: String, parseSongs: (JSONArray) -> List<Song>): List<Song> {
        val data = albumSongs(albumMidOrId, 0, 100)
        val rows = data.optJSONArray("songList") ?: data.optJSONArray("songlist") ?: data.optJSONArray("list")
        return parseSongs(rows ?: throw IOException("INVALID_RESPONSE"))
    }

    internal fun albumSongs(id: String, offset: Int, limit: Int): JSONObject =
        catalogRequest("music.musichallAlbum.AlbumSongList", "GetAlbumSongList", buildMap {
            id.toLongOrNull()?.let { put("albumId", it) } ?: put("albumMid", id)
            put("begin", offset)
            put("num", limit)
            put("order", 2)
        })

    fun artistAlbums(
        singerMidOrId: String,
        offset: Int,
        pageSize: Int,
        parseAlbums: (JSONArray) -> List<CatalogAlbum>,
    ): CloudPage<CatalogAlbum> {
        val resp = musicu(mapOf("req_0" to JSONObject().apply {
            put("module", "music.musichallAlbum.AlbumListServer")
            put("method", "GetAlbumList")
            put("param", JSONObject().apply {
                singerMidOrId.toLongOrNull()?.let { put("singerId", it) } ?: put("singerMid", singerMidOrId)
                put("begin", offset)
                put("num", pageSize)
                put("order", 0)
            })
        }))
        val data = resp.optJSONObject("req_0")?.optJSONObject("data") ?: JSONObject()
        val array = data.optJSONArray("albumList") ?: data.optJSONArray("list") ?: JSONArray()
        val total = data.optInt("total", 0)
        val next = offset + array.length()
        val hasMore = array.length() > 0 && if (total > 0) next < total else array.length() >= pageSize
        return CloudPage(parseAlbums(array), next, hasMore, total.takeIf { it > 0 })
    }
    fun subscribeAlbum(albumMidOrId: String, subscribe: Boolean) {
        val method = if (subscribe) "AddFavAlbum" else "DelFavAlbum"
        val param = JSONObject().apply {
            albumMidOrId.toLongOrNull()?.let { put("v_albumId", JSONArray().put(it)) }
                ?: put("v_albumMid", JSONArray().put(albumMidOrId))
        }
        val response = musicu(mapOf("fav" to JSONObject().apply {
            put("module", "music.musicasset.AlbumFavWriteServer")
            put("method", method)
            put("param", param)
        }))
        val result = response.optJSONObject("fav") ?: throw IOException("INVALID_RESPONSE")
        val code = result.optInt("code")
        if (code != 0) throw qqError(code, result.optString("message"))
    }

    // ── 歌单写入（自建歌单可行；「我喜欢」dirId 201 会被服务器以 80105 拒绝）──

    internal data class QqTrackRef(val id: Long, val type: Int)

    private fun writeRpc(module: String, method: String, param: JSONObject): JSONObject {
        val session = QqSession(cookie())
        if (!session.hasCredentials) throw CloudApiException(301, "LOGIN_REQUIRED")
        val block = JSONObject().put("module", module).put("method", method).put("param", param)
        val result = musicu(mapOf("req_0" to block)).optJSONObject("req_0") ?: throw IOException("INVALID_RESPONSE")
        val code = result.optInt("code")
        if (code != 0) throw qqError(code, result.optString("message").ifBlank { result.optJSONObject("data")?.optString("msg") })
        val data = result.optJSONObject("data") ?: JSONObject()
        val ret = data.optInt("retCode", 0)
        if (ret != 0) throw qqError(ret, data.optString("msg"))
        return data
    }

    /** Own playlists with both dirId (write key) and tid (read key). */
    fun ownedPlaylists(): List<CloudPlaylist> {
        val effUin = effectiveUin()
        if (effUin == "0") return emptyList()
        val ownerId = effUin.toLongOrNull() ?: 0L
        val data = catalogRequest(
            "music.musicasset.PlaylistBaseRead", "GetPlaylistByUin",
            mapOf("uin" to effUin, "bWithoutStatus" to false),
        )
        val list = data.optJSONArray("v_playlist") ?: return emptyList()
        val out = ArrayList<CloudPlaylist>(list.length())
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val dirId = o.optLong("dirId")
            // Some accounts omit tid for the built-in "我喜欢的音乐" dirId=201; keep it writable.
            val tid = o.optLong("tid").takeIf { it > 0L } ?: dirId.takeIf { it > 0L } ?: 0L
            if (tid <= 0L) continue
            out += CloudPlaylist(
                id = tid,
                name = o.optString("dirName").ifBlank { if (dirId == 201L) "我喜欢的音乐" else "未命名歌单" },
                count = o.optInt("songNum"),
                artwork = o.optString("picUrl").https(),
                specialType = if (dirId == LIKED_DIR_ID) 5 else 0,
                creatorId = ownerId,
                provider = PROVIDER_QQ,
                dirId = dirId,
            )
        }
        return out
    }

    /** Resolve mid → (numeric song id, type); QQ write calls need the numeric id. */
    fun resolveTrackRefs(mids: List<String>): Map<String, QqTrackRef> {
        val distinct = mids.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (distinct.isEmpty()) return emptyMap()
        val out = HashMap<String, QqTrackRef>()
        for (chunk in distinct.chunked(TRACK_BATCH)) {
            val param = JSONObject().apply {
                put("mids", JSONArray().apply { chunk.forEach { put(it) } })
                put("types", JSONArray().apply { chunk.forEach { put(0) } })
                put("modify_stamp", JSONArray().apply { chunk.forEach { put(0) } })
                put("ctx", 0)
                put("client", 1)
            }
            val resp = musicu(mapOf("req_0" to JSONObject().put("module", "music.trackInfo.UniformRuleCtrl")
                .put("method", "CgiGetTrackInfo").put("param", param)))
            val req = resp.optJSONObject("req_0") ?: continue
            val code = req.optInt("code")
            if (code != 0) throw qqError(code, req.optString("message"))
            val data = req.optJSONObject("data") ?: continue
            val ret = data.optInt("retCode", 0)
            if (ret != 0) throw qqError(ret, data.optString("msg"))
            val tracks = data.optJSONArray("tracks") ?: continue
            for (i in 0 until tracks.length()) {
                val t = tracks.optJSONObject(i) ?: continue
                val mid = t.optString("mid")
                val id = t.optLong("id")
                if (mid.isNotBlank() && id > 0L) out[mid] = QqTrackRef(id, t.optInt("type", 0))
            }
        }
        return out
    }

    /** Create an own playlist; returns it with dirId/tid. Rejects names flagged by content safety. */
    fun createPlaylist(name: String, desc: String = "", picUrl: String = "", tags: String = "", dirShow: Int = 1): CloudPlaylist {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) throw CloudApiException(400, "QQ_NAME_EMPTY")
        val payload = JSONObject().apply {
            put("dirName", trimmed)
            put("dirDesc", desc)
            put("dirPicUrl", picUrl)
            put("taglist", tags)
            put("dirShow", dirShow)
        }
        val data = writeRpc("music.musicasset.PlaylistBaseWrite", "AddPlaylist", payload)
        val result = data.optJSONObject("result") ?: JSONObject()
        if (result.optBoolean("bSafetyHitName", false)) throw CloudApiException(403, "QQ_NAME_REJECTED")
        val dirId = result.optLong("dirId")
        val tid = result.optLong("tid")
        if (dirId <= 0L || tid <= 0L) throw IOException("INVALID_RESPONSE")
        return CloudPlaylist(
            id = tid, name = trimmed, count = 0, artwork = "", specialType = 0,
            creatorId = effectiveUin().toLongOrNull() ?: 0L, provider = PROVIDER_QQ, dirId = dirId,
        )
    }

    /** Read back the full metadata of an own playlist (needed to keep fields while editing with mask 95). */
    private fun playlistInfo(dirId: Long): JSONObject {
        val data = catalogRequest(
            "music.srfDissInfo.DissInfo", "CgiGetDiss",
            mapOf("disstid" to 0, "dirid" to dirId, "tag" to true, "song_begin" to 0, "song_num" to 0,
                "userinfo" to false, "orderlist" to false),
        )
        return data.optJSONObject("dirinfo") ?: data.optJSONObject("data")?.optJSONObject("dirinfo")
            ?: throw IOException("INVALID_RESPONSE")
    }

    /**
     * Rename an own playlist: reads current metadata first, keeps desc/cover/tags/visibility, then
     * submits a full-field EditPlaylist (mask 95) and verifies the new name by reading it back.
     */
    fun editPlaylist(dirId: Long, name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) throw CloudApiException(400, "QQ_NAME_EMPTY")
        if (dirId <= 0L || dirId in LIKED_DIR_ID..206L) throw CloudApiException(LIKED_REFUSED_CODE, "QQ_LIKED_READONLY")
        val info = playlistInfo(dirId)
        val payload = JSONObject().apply {
            put("dirId", dirId)
            put("mask", 95)
            put("dirNewName", trimmed)
            put("dirNewDesc", info.optString("desc"))
            put("dirNewPicUrl", info.optString("picurl"))
            put("dirNewPicUrl2", info.optString("picurl2"))
            put("dirNewtaglist", info.optString("vec_tagid").ifBlank { info.optString("taglist") })
            put("dirShow", info.optInt("dir_show", 1))
        }
        writeRpc("music.musicasset.PlaylistBaseWrite", "EditPlaylist", payload)
        val after = runCatching { playlistInfo(dirId) }.getOrNull()
        val title = after?.optString("title").orEmpty().ifBlank { after?.optString("diss_name").orEmpty() }
        if (title.isNotBlank() && title != trimmed) throw IOException("QQ_PLAYLIST_UPDATE_FAILED")
        return true
    }

    /** Delete an own playlist. System playlists (dirId 201..206) are read-only. */
    fun deletePlaylist(dirId: Long): Boolean {
        if (dirId <= 0L || dirId in LIKED_DIR_ID..206L) throw CloudApiException(LIKED_REFUSED_CODE, "QQ_LIKED_READONLY")
        writeRpc("music.musicasset.PlaylistBaseWrite", "DelPlaylist", JSONObject().put("dirId", dirId))
        return true
    }

    /** Add songs to an own playlist (dirId != 201). Returns how many were newly added. */
    fun addSongsToPlaylist(dirId: Long, refs: List<QqTrackRef>): Int {
        if (dirId <= 0L || dirId in LIKED_DIR_ID..206L) throw CloudApiException(LIKED_REFUSED_CODE, "QQ_LIKED_READONLY")
        val distinct = refs.distinctBy { it.id to it.type }
        if (distinct.isEmpty()) return 0
        var added = 0
        for (chunk in distinct.chunked(WRITE_BATCH)) {
            val data = writeRpc("music.musicasset.PlaylistDetailWrite", "AddSonglist", JSONObject().apply {
                put("dirId", dirId)
                put("v_songInfo", JSONArray().apply {
                    chunk.forEach { put(JSONObject().put("songType", it.type).put("songId", it.id)) }
                })
            })
            val rows = data.optJSONObject("result")?.optJSONArray("songlist") ?: JSONArray()
            val existed = HashSet<QqTrackRef>()
            for (i in 0 until rows.length()) {
                val o = rows.optJSONObject(i) ?: continue
                if (o.optBoolean("existed", false)) existed += QqTrackRef(o.optLong("songId"), o.optInt("songType", 0))
            }
            added += chunk.count { it !in existed }
        }
        return added
    }

    /** Remove songs from an own playlist. Returns true when the server changed the playlist. */
    fun removeSongsFromPlaylist(dirId: Long, refs: List<QqTrackRef>): Boolean {
        if (dirId <= 0L || dirId in LIKED_DIR_ID..206L) throw CloudApiException(LIKED_REFUSED_CODE, "QQ_LIKED_READONLY")
        val distinct = refs.distinctBy { it.id to it.type }
        if (distinct.isEmpty()) return false
        var changed = false
        for (chunk in distinct.chunked(WRITE_BATCH)) {
            val data = writeRpc("music.musicasset.PlaylistDetailWrite", "DelSonglist", JSONObject().apply {
                put("dirId", dirId)
                put("v_songInfo", JSONArray().apply {
                    chunk.forEach { put(JSONObject().put("songType", it.type).put("songId", it.id)) }
                })
            })
            if (data.optJSONObject("result")?.optLong("dirId") ?: 0L != 0L) changed = true
        }
        return changed
    }

    private val txReportUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    private val numericIdCache = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** QQ 播放上报的登录态错误码（对齐插件 isTxAuthErrorCode）。 */
    internal fun isTxAuthErrorCode(code: Int, message: String = ""): Boolean {
        if (code in setOf(1000, 2000, 100001, 100002, 20200, 104400, 104401)) return true
        return Regex("未登录|登录.*失效|登录.*过期|authst|musickey|not\\s*login", RegexOption.IGNORE_CASE).containsMatchIn(message)
    }

    /** 插件 signedAuthedModule：签名通道执行单个模块，返回 req_0.data；code 非 0 抛 CloudApiException。 */
    private fun signedAuthedModule(module: String, method: String, param: JSONObject): JSONObject {
        val session = QqSession(cookie())
        if (!session.hasCredentials) throw CloudApiException(301, "LOGIN_REQUIRED")
        val root = signedRequest(JSONObject().apply {
            put("comm", JSONObject().put("ct", 24).put("cv", 1800))
            put("req_0", JSONObject().put("module", module).put("method", method).put("param", param))
        })
        val req = root.optJSONObject("req_0")
        val code = req?.optInt("code", 0) ?: -1
        if (req == null || code != 0) {
            val msg = req?.optString("message").orEmpty()
            throw qqError(if (code == 0) -1 else code, msg.ifBlank { "QQ $module.$method 失败（$code）" })
        }
        return req.optJSONObject("data") ?: JSONObject()
    }

    /** mid → 数字歌曲 ID（优先缓存；走 get_song_detail_yqq，签名通道失败时退回现有 musicu 通道）。 */
    internal fun numericSongId(mid: String): Long {
        val clean = mid.trim()
        if (clean.isEmpty()) return 0L
        clean.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        numericIdCache[clean]?.let { return it }
        val param = JSONObject().put("song_mid", clean).put("song_type", 0)
        val fromSigned = runCatching {
            val root = signedRequest(JSONObject().apply {
                put("comm", JSONObject().put("ct", 24).put("cv", 0))
                put("detail", JSONObject().put("module", "music.pf_song_detail_svr")
                    .put("method", "get_song_detail_yqq").put("param", param))
            })
            root.optJSONObject("detail")?.optJSONObject("data")?.optJSONObject("track_info")?.optLong("id", 0L) ?: 0L
        }.getOrDefault(0L)
        val id = fromSigned.takeIf { it > 0L } ?: runCatching {
            catalogRequest("music.pf_song_detail_svr", "get_song_detail_yqq",
                mapOf("song_mid" to clean, "song_type" to 0)).optJSONObject("track_info")?.optLong("id", 0L) ?: 0L
        }.getOrDefault(0L)
        if (id > 0L) numericIdCache[clean] = id
        return id
    }

    /**
     * 最近播放上报：music.musicasset.PlayRecentlyWrite / ReportPlayRecentlyInfo。
     * 先走插件同款签名通道，失败且非登录问题时退回现有未签名 musicu 通道。返回是否成功。
     */
    internal fun reportPlayRecently(songId: Long, songMid: String, reportSec: Long): Boolean {
        if (songId <= 0L) return false
        val session = QqSession(cookie())
        if (!session.hasCredentials) return false
        val item = JSONObject().apply {
            put("id", songId.toString()); put("type", 2)
            put("lastTime", Math.max(1L, if (reportSec > 0L) reportSec else System.currentTimeMillis() / 1000L))
            put("listenCnt", 1)
        }
        if (songMid.isNotBlank() && !Regex("\\d+").matches(songMid)) item.put("auxillaryID", songMid)
        val param = JSONObject().put("data", JSONArray().put(item))
        val primary = runCatching {
            val data = signedAuthedModule("music.musicasset.PlayRecentlyWrite", "ReportPlayRecentlyInfo", param)
            val ret = data.optLong("ret", 0L)
            ret == 0L
        }
        if (primary.getOrDefault(false)) return true
        val primaryError = primary.exceptionOrNull()
        if (primaryError is CloudApiException && primaryError.status == 301) return false
        return runCatching {
            val data = writeRpc("music.musicasset.PlayRecentlyWrite", "ReportPlayRecentlyInfo", param)
            data.optLong("ret", 0L) == 0L
        }.getOrDefault(false)
    }

    /** 「我喜欢」红心写入：绕过 201 只读拦截，走插件同款签名通道；失败且非登录问题时退回未签名通道。 */
    internal fun setLiked(songId: Long, liked: Boolean): Boolean {
        if (songId <= 0L) return false
        val session = QqSession(cookie())
        if (!session.hasCredentials) throw CloudApiException(301, "LOGIN_REQUIRED")
        val favorite = ownedPlaylists().firstOrNull { it.specialType == 5 || it.dirId == LIKED_DIR_ID }
        val dirId = favorite?.dirId?.takeIf { it > 0L } ?: LIKED_DIR_ID
        val tid = favorite?.id?.takeIf { it > 0L } ?: 0L
        val param = JSONObject().apply {
            put("dirId", dirId)
            if (tid > 0L) put("tid", tid)
            put("bFmtUtf8", true)
            put("v_songInfo", JSONArray().put(JSONObject().put("songId", songId).put("songType", 0)))
        }
        val method = if (liked) "AddSonglist" else "DelSonglist"
        val primary = runCatching {
            val data = signedAuthedModule("music.musicasset.PlaylistDetailWrite", method, param)
            val ret = data.optLong("ret", data.optLong("retCode", 0L))
            if (ret != 0L) {
                if (isTxAuthErrorCode(ret.toInt(), data.optString("msg"))) throw CloudApiException(301, "SESSION_EXPIRED")
                throw IOException("QQ_LIKE_RET_$ret")
            }
            true
        }
        if (primary.getOrDefault(false)) return true
        val error = primary.exceptionOrNull()
        if (error is CloudApiException && (error.status == 301 || error.status == 429 || error.status == 80105)) throw error
        return runCatching {
            writeRpc("music.musicasset.PlaylistDetailWrite", method, param)
            true
        }.getOrElse { throw (error ?: it) }
    }

    /** 官方统计打点（webreport GET）：非账号数据，仅作播放统计，不计入最近播放。 */
    internal fun reportPlayWeb(songId: Long, playSec: Long, startedAtSec: Long, uin: String, guid: String): Boolean {
        if (songId <= 0L) return false
        val url = "https://stat6.y.qq.com/pc/fcgi-bin/cgi_music_webreport.fcg?Count=1" +
            "&Fqq=${java.net.URLEncoder.encode(uin, "UTF-8")}" +
            "&Fguid=${java.net.URLEncoder.encode(guid, "UTF-8")}" +
            "&Ffromtag1=10050&Ffromtag2=$songId&Fsong_id=$songId" +
            "&Fplay_time=${playSec.coerceAtLeast(0L)}&Fstart_time=${startedAtSec.coerceAtLeast(0L)}" +
            "&Ftype=3&Fversion=1&Fid1=0"
        return runCatching {
            val request = Request.Builder().url(url).get().header("User-Agent", txReportUa).build()
            client.newCall(request).execute().use { it.code in 200..399 }
        }.getOrDefault(false)
    }

    /** 官方 SDK 打点（sdk.fcg，cmd=25 播放开始）。 */
    internal fun reportPlaySdk(songId: Long, uin: String, traceId: String): Boolean {
        if (songId <= 0L) return false
        val payload = JSONObject().apply {
            put("common", JSONObject().apply {
                put("_appid", "qqmusic"); put("_uid", uin); put("_platform", 11); put("_account_source", "0")
                put("_channelid", ""); put("_os", "pc"); put("_app", "pc")
                put("_opertime", System.currentTimeMillis() / 1000L); put("_network_type", "")
            })
            put("items", JSONArray().put(JSONObject().apply {
                put("cmd", "25"); put("int1", 3); put("str1", ""); put("int2", songId); put("str2", "PC")
                put("int3", 0); put("str3", "other"); put("int4", 0); put("str5", "")
                put("str6", traceId); put("str7", ""); put("str8", ""); put("str9", ""); put("str10", "")
            }))
        }
        return runCatching {
            val request = Request.Builder().url("https://stat6.y.qq.com/sdk/fcgi-bin/sdk.fcg")
                .post(payload.toString().toRequestBody(jsonMedia))
                .header("User-Agent", txReportUa).build()
            client.newCall(request).execute().use { it.code in 200..399 }
        }.getOrDefault(false)
    }

    private companion object {
        const val LIKED_DIR_ID = 201L
        const val TRACK_BATCH = 50
        const val WRITE_BATCH = 20
        val AUTH_CODES = setOf(1000, 104400, 104401)
        val RISK_CODES = setOf(2001)
        const val SIGN_REQUIRED_CODE = 2000
        const val LIKED_REFUSED_CODE = 80105
        val PART_1 = intArrayOf(23, 14, 6, 36, 16, 40, 7, 19)
        val PART_2 = intArrayOf(16, 1, 32, 12, 19, 27, 8, 5)
        val SCRAMBLE = intArrayOf(89, 39, 179, 150, 218, 82, 58, 252, 177, 52, 186, 123, 120, 64, 242, 133, 143, 161, 121, 179)
    }

    private fun String.https() = if (startsWith("http://")) "https://" + removePrefix("http://") else this
}
