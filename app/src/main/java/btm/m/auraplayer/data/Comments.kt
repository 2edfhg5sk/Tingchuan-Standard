// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/** A single song comment normalised across the supported providers. */
data class Comment(
    val id: String,
    val userName: String,
    val avatar: String = "",
    val content: String = "",
    val likeCount: Long = 0L,
    val timeText: String = "",
    val timestamp: Long = 0L,
    val replyCount: Int = 0,
    val ipLocation: String = "",
    val repliedUserName: String = "",
    val repliedContent: String = "",
    val hot: Boolean = false,
    val imageUrl: String = "",
    val images: List<String> = emptyList(),
    val userId: String = "",
    val replies: List<Comment> = emptyList(),
    val liked: Boolean = false,
    /** 酷狗评论所属资源的 special_id（发送/回复/删除时必须回传），其余平台为空。 */
    val specialId: String = "",
    /** 酷狗评论所属的 mixsongid/album_audio_id，其余平台为空。 */
    val mixSongId: String = "",
    /** 平台明确标记为当前账号所发（如 QQ 的 IsSelf），用于没有 userId 可比对的平台。 */
    val own: Boolean = false,
)

enum class CommentSort(val label: String) { HOT("热门"), LATEST("最新") }

data class CommentPage(
    val items: List<Comment>,
    val total: Long = 0L,
    val hasMore: Boolean = false,
    val hotCount: Long = 0L,
    val nextOffset: Int = 0,
    val cursor: String = "",
    val notice: String = "",
    /** 酷狗评论池 id（响应顶层 childrenid），发送/删除/回复时回传。 */
    val childrenId: String = "",
)

/** Error raised when the provider cannot serve the request (unsupported, needs login, malformed). */
class CommentException(message: String) : IOException(message)

/**
 * Client for the song comment feeds, following the request scheme used by LX Music
 * (lyswhut/lx-music-desktop: src/renderer/utils/musicSdk/{wy,tx,kg,kw}/comment.js):
 *  - NetEase: hot via `/api/v1/resource/hotcomments/{rid}` (paged by offset), latest via
 *    `/api/v1/resource/comments/{rid}` (paged by offset).
 *  - QQ: hot via `u.y.qq.com` `music.globalComment.CommentRead.GetHotCommentList` (paged, real total,
 *    images + floor replies), latest via `fcg_global_comment_h5.fcg` cmd=8.
 *  - Kugou: `m.comment.service.kugou.com/r/v1/rank/{newest,topliked}` keyed by the file hash, signed
 *    with MD5(key + sorted_params + key).
 *  - Kuwo (also used for Bodian): `ncomment.kuwo.cn/com.s` `get_comment` / `get_rec_comment`.
 *  - Qishui: logged-in PC endpoint when a session exists, otherwise the public share page.
 * Never logs response bodies, request URLs or session material.
 */
internal object CommentsClient {
    private const val PAGE_SIZE = 20
    private const val UA_DESKTOP = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    private const val UA_ANDROID = "Dalvik/2.1.0 (Linux; U; Android 9;)"
    private const val KG_SIGN_KEY = btm.m.auraplayer.BuildConfig.KG_SIGN_KEY
    private const val KG_CODE = btm.m.auraplayer.BuildConfig.KG_CODE
    private const val KG_MID = btm.m.auraplayer.BuildConfig.KG_MID
    private val client: OkHttpClient by lazy { CloudHttpClient.api.newBuilder().callTimeout(12, TimeUnit.SECONDS).build() }

    /** Providers whose songs can show comments. */
    val supportedProviders: Set<String> = setOf("netease", PROVIDER_QQ, KG, KG_APP, KW, BD, QS)

    fun supports(song: Song): Boolean {
        if (!song.cloud) return false
        if (song.isQq) return true
        if (song.netease) return true
        return song.provider in supportedProviders
    }

    fun providerLabel(provider: String): String = when (provider) {
        "netease" -> "网易云"
        PROVIDER_QQ -> "QQ 音乐"
        KG -> "酷狗"
        KG_APP -> "酷狗音乐"
        KW -> "酷我"
        BD -> "波点"
        QS -> "汽水"
        else -> provider
    }

    private fun text(value: Any?): String = when (value) {
        null -> ""
        is String -> value.trim().takeUnless { it == "null" } ?: ""
        else -> value.toString().trim()
    }

    private fun JSONObject.str(vararg keys: String): String = keys.firstNotNullOfOrNull { key ->
        if (!has(key) || isNull(key)) null else text(opt(key)).takeIf { it.isNotEmpty() }
    }.orEmpty()

    private fun JSONObject.long(vararg keys: String): Long = keys.firstNotNullOfOrNull { key ->
        if (!has(key) || isNull(key)) null else when (val raw = opt(key)) {
            is Number -> raw.toLong()
            is String -> raw.trim().toLongOrNull() ?: raw.trim().toDoubleOrNull()?.toLong()
            else -> null
        }
    } ?: 0L

    private fun httpsUrl(raw: String): String {
        val value = raw.trim()
        if (value.isEmpty()) return ""
        return when {
            value.startsWith("//") -> "https:$value"
            value.startsWith("http://") -> "https://" + value.removePrefix("http://")
            else -> value
        }
    }

    private fun formatDate(millis: Long, pattern: String = "yyyy-MM-dd"): String {
        if (millis <= 0L) return ""
        val fmt = SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getDefault() }
        return fmt.format(java.util.Date(millis))
    }

    /** Parses "yyyy-MM-dd HH:mm:ss" (or "yyyy-MM-dd") at local time. */
    private fun parseDate(raw: String): Long {
        val value = raw.trim()
        if (value.isEmpty()) return 0L
        val pattern = if (value.length <= 10) "yyyy-MM-dd" else "yyyy-MM-dd HH:mm:ss"
        return runCatching {
            SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getDefault() }.parse(value)?.time ?: 0L
        }.getOrDefault(0L)
    }

    /** Accepts unix seconds (Kuwo) or "yyyy-MM-dd HH:mm:ss" (Kugou) and returns epoch millis. */
    private fun parseTimestampRaw(raw: String): Long {
        val value = raw.trim()
        if (value.isEmpty()) return 0L
        val numeric = value.toLongOrNull()
        if (numeric != null) return if (numeric > 10_000_000_000L) numeric else numeric * 1000L
        return parseDate(value)
    }

    private fun decodeEntities(raw: String): String {
        if (raw.indexOf('&') < 0) return raw
        return raw
            .replace("&apos;", "'")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
    }

    private fun md5Hex(raw: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun httpGet(url: String, referer: String = "", accept: String = "application/json",
                        userAgent: String = UA_DESKTOP, cookie: String = ""): String {
        val builder = Request.Builder().url(url).header("User-Agent", userAgent).header("Accept", accept)
        if (referer.isNotBlank()) builder.header("Referer", referer)
        if (cookie.isNotBlank()) builder.header("Cookie", cookie.trim())
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) throw CommentException("HTTP_${response.code}")
            val body = response.body?.string().orEmpty()
            if (body.length > 4 * 1024 * 1024) throw CommentException("SIZE")
            return body
        }
    }

    private fun httpPostJson(url: String, json: String, referer: String, userAgent: String = UA_DESKTOP,
                             cookie: String = "", origin: String = ""): String {
        val builder = Request.Builder().url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .post(json.toRequestBody("application/json".toMediaType()))
        if (referer.isNotBlank()) builder.header("Referer", referer)
        if (origin.isNotBlank()) builder.header("Origin", origin)
        if (cookie.isNotBlank()) builder.header("Cookie", cookie.trim())
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) throw CommentException("HTTP_${response.code}")
            val body = response.body?.string().orEmpty()
            if (body.length > 4 * 1024 * 1024) throw CommentException("SIZE")
            return body
        }
    }

    private fun httpPostForm(url: String, form: Map<String, String>, referer: String = "https://music.163.com/",
                             userAgent: String = UA_DESKTOP, cookie: String = ""): String {
        val builder = Request.Builder().url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "application/json")
            .post(FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build())
        if (referer.isNotBlank()) builder.header("Referer", referer)
        if (cookie.isNotBlank()) builder.header("Cookie", cookie.trim())
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) throw CommentException("HTTP_${response.code}")
            val body = response.body?.string().orEmpty()
            if (body.length > 4 * 1024 * 1024) throw CommentException("SIZE")
            return body
        }
    }

    /** QQ 音乐读取评论时附带的登录态（musicu 的 comm 块 + Cookie 头）。未登录时 uin 为 0、无 Cookie。 */
    internal data class QqAuth(val uin: String = "0", val gtk: Long = 0L, val gtkModern: Long = 0L, val cookie: String = "") {
        val loggedIn: Boolean get() = cookie.isNotBlank() && uin != "0"
        companion object {
            fun from(cookie: String): QqAuth {
                if (cookie.isBlank()) return QqAuth()
                val session = QqSession(cookie)
                if (!session.hasCredentials) return QqAuth()
                val uin = session.uin().ifBlank { "0" }
                if (uin == "0") return QqAuth()
                return QqAuth(uin, session.gtk(), session.gtk(modern = true), cookie.trim())
            }
        }
    }

    /**
     * Loads one page of comments. [page] starts at 0.
     * @param qishuiSession optional Qishui PC cookie; blank falls back to the public share page.
     * @param neteaseCookie optional NetEase web session; when present the feed is personalised
     *        (liked flag and the caller's own comments), so freshly sent comments can be recognised.
     * @param qqCookie optional QQ Music web session; enables IsSelf / IsPraised on the returned rows.
     */
    suspend fun load(
        song: Song,
        sort: CommentSort,
        page: Int,
        cursor: String = "",
        qishuiSession: String = "",
        concept: ConceptBridge? = null,
        qishuiDevice: Pair<String, String> = "" to "",
        neteaseCookie: String = "",
        qqCookie: String = "",
        kugouUserId: String = "",
    ): CommentPage {
        if (!supports(song)) throw CommentException("UNSUPPORTED")
        return when {
            song.isQq -> loadQq(song, sort, page, QqAuth.from(qqCookie))
            song.netease -> loadNetease(song, sort, page, neteaseCookie)
            song.provider == KW || song.provider == BD -> loadKuwo(song, sort, page)
            song.provider == QS -> loadQishui(song, sort, page, cursor, qishuiSession, qishuiDevice)
            song.provider == KG || song.provider == KG_APP -> loadKugou(song, sort, page, kugouUserId)
            else -> throw CommentException("UNSUPPORTED")
        }
    }

    /** 平台是否具备按需分页加载楼中楼回复的接口；不支持时页面只展开已内联的回复。 */
    fun supportsReplyPaging(song: Song): Boolean = when {
        song.netease -> true
        song.provider == KG || song.provider == KG_APP -> true
        song.provider == QS -> true
        else -> false
    }

    /** 汽水楼中楼接口需要登录会话；网易云、酷狗可匿名读取。 */
    fun replyPagingNeedsLogin(song: Song): Boolean = song.provider == QS

    /**
     * 加载某条评论的楼中楼回复（默认收起，展开/翻页时按需调用）。
     *  - 网易云：`/api/resource/comment/floor/get`（weapi，`parentCommentId` + `threadId` + 时间游标 `time`）；
     *  - 酷狗：本地桥 `/comment/floor`（`special_id` + `mixsongid` + `tid`）；
     *  - 汽水：`/luna/pc/comments/{id}/replies`（cursor 分页，复用 SodaClient 解析）；
     *  - QQ、酷我/波点：无稳定的子评论分页接口，返回空页（页面只展开内联回复，不报错）。
     */
    suspend fun loadReplies(
        song: Song,
        rootId: String,
        rootSpecialId: String = "",
        cursor: String = "",
        page: Int = 0,
        qishuiSession: String = "",
        concept: ConceptBridge? = null,
        conceptSession: String = "",
        qishuiDevice: Pair<String, String> = "" to "",
        neteaseCookie: String = "",
        myUserId: String = "",
    ): CommentPage {
        if (!supports(song) || rootId.isBlank()) return CommentPage(emptyList(), 0L, false)
        return when {
            song.netease -> withContext(Dispatchers.IO) { loadNeteaseFloor(song, rootId, cursor, neteaseCookie) }
            song.provider == KG || song.provider == KG_APP -> loadKugouFloorReplies(song, rootId, rootSpecialId, page, concept, conceptSession, myUserId)
            song.provider == QS -> withContext(Dispatchers.IO) {
                loadQishuiReplies(song, rootId, cursor, qishuiSession, qishuiDevice)
            }
            else -> CommentPage(emptyList(), 0L, false)
        }
    }

    // ---------------------------------------------------------------- NetEase

    private val neteaseEmojis: List<Pair<String, String>> = listOf(
        "大笑" to "😃", "可爱" to "😊", "憨笑" to "☺️", "色" to "😍", "亲亲" to "😙", "惊恐" to "😱",
        "流泪" to "😭", "亲" to "😚", "呆" to "😳", "哀伤" to "😔", "呲牙" to "😁", "吐舌" to "😝",
        "撇嘴" to "😒", "怒" to "😡", "奸笑" to "😏", "汗" to "😓", "痛苦" to "😖", "惶恐" to "😰",
        "生病" to "😨", "口罩" to "😷", "大哭" to "😂", "晕" to "😵", "发怒" to "👿", "开心" to "😄",
        "鬼脸" to "😜", "皱眉" to "😞", "流感" to "😢", "爱心" to "❤️", "心碎" to "💔", "钟情" to "💘",
        "星星" to "⭐️", "生气" to "💢", "便便" to "💩", "强" to "👍", "弱" to "👎", "拜" to "🙏",
        "牵手" to "👫", "跳舞" to "👯‍♀️", "禁止" to "🙅‍♀️", "这边" to "💁‍♀️", "爱意" to "💏",
        "示爱" to "👩‍❤️‍👨", "嘴唇" to "👄", "狗" to "🐶", "猫" to "🐱", "猪" to "🐷", "兔子" to "🐰",
        "小鸡" to "🐤", "公鸡" to "🐔", "幽灵" to "👻", "圣诞" to "🎅", "外星" to "👽", "钻石" to "💎",
        "礼物" to "🎁", "男孩" to "👦", "女孩" to "👧", "蛋糕" to "🎂", "18" to "🔞", "圈" to "⭕", "叉" to "❌",
    )

    private fun applyNeteaseEmoji(raw: String): String {
        if (raw.indexOf('[') < 0) return raw
        var out = raw
        for ((code, emoji) in neteaseEmojis) out = out.replace("[$code]", emoji)
        return out
    }

    /** 现代评论接口（weapi）的游标与热评回复数补齐缓存（仅内存，不落日志）。 */
    private val neteaseLatestCursors = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val neteaseHotReplyCounts = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Map<String, Int>>>()

    private fun loadNetease(song: Song, sort: CommentSort, page: Int, cookie: String = ""): CommentPage {
        val limit = PAGE_SIZE
        val rid = "R_SO_4_${song.id}"
        if (sort == CommentSort.LATEST) {
            // 旧公开接口已不再返回 replyCount（楼中楼展开入口消失）；最新评论走现代 weapi 接口。
            val modern = runCatching { loadNeteaseModern(rid, page, limit, cookie) }.getOrNull()
            if (modern != null) return modern
        }
        val offset = page * limit
        val url = if (sort == CommentSort.HOT) {
            "https://music.163.com/api/v1/resource/hotcomments/$rid?limit=$limit&offset=$offset"
        } else {
            "https://music.163.com/api/v1/resource/comments/$rid?limit=$limit&offset=$offset"
        }
        val root = JSONObject(httpGet(url, referer = "https://music.163.com/", cookie = cookie))
        // 热评接口的 total 只是热评总数（如 2.5 万），歌曲总评论数要读最新评论接口的 total；
        // limit=0 只返回统计数据、不返回评论行，开销很小。
        val overall = if (sort == CommentSort.HOT) neteaseOverallTotal(rid, cookie) else 0L
        val parsed = parseNetease(root, sort, page, limit, overall)
        if (sort != CommentSort.HOT || parsed.items.isEmpty()) return parsed
        // 旧热评接口不返回 replyCount；用现代接口首页的 hotComments 补齐前 15 条热评的回复数。
        val counts = runCatching { neteaseHotCounts(rid, cookie) }.getOrDefault(emptyMap())
        if (counts.isEmpty()) return parsed
        return parsed.copy(items = parsed.items.map { row ->
            val count = counts[row.id] ?: 0
            if (count > row.replyCount) row.copy(replyCount = count) else row
        })
    }

    /** 现代评论接口 /weapi/comment/resource/comments/get：返回 replyCount 与 showFloorComment。 */
    private fun loadNeteaseModern(rid: String, page: Int, limit: Int, cookie: String): CommentPage {
        val key = "$rid:${cookie.hashCode()}"
        val cursor = if (page <= 0) System.currentTimeMillis().toString()
        else neteaseLatestCursors[key] ?: System.currentTimeMillis().toString()
        val payload = JSONObject()
            .put("cursor", cursor)
            .put("offset", 0)
            .put("orderType", 1)
            .put("pageNo", page + 1)
            .put("pageSize", limit)
            .put("rid", rid)
            .put("threadId", rid)
        val body = httpPostForm("https://music.163.com/weapi/comment/resource/comments/get",
            NeteaseCrypto.weapi(payload.toString()), referer = "https://music.163.com/", cookie = cookie)
        val root = JSONObject(body)
        val code = root.optInt("code", 200)
        if (code != 200) throw CommentException("NETEASE_$code")
        val data = root.optJSONObject("data") ?: throw CommentException("NETEASE_FORMAT")
        val result = parseNeteaseModern(data, page, limit)
        val next = data.str("cursor")
        if (next.isNotBlank()) {
            neteaseLatestCursors[key] = next
            if (neteaseLatestCursors.size > 32) neteaseLatestCursors.keys.firstOrNull()?.let(neteaseLatestCursors::remove)
        }
        return result
    }

    internal fun parseNeteaseModern(data: JSONObject, page: Int, limit: Int = PAGE_SIZE): CommentPage {
        val rows = data.optJSONArray("comments") ?: JSONArray()
        val items = ArrayList<Comment>(rows.length())
        for (i in 0 until rows.length()) rows.optJSONObject(i)?.let { items.add(parseNeteaseRow(it, hot = false)) }
        val total = data.long("totalCount", "total", "count").takeIf { it > 0 } ?: items.size.toLong()
        val hasMore = items.isNotEmpty() && (page + 1).toLong() * limit < total
        return CommentPage(
            items = items,
            total = total,
            hasMore = hasMore,
            nextOffset = page + 1,
            cursor = data.str("cursor", "nextCursor"),
        )
    }

    /** 现代接口 hotComments 带 replyCount，用于补齐旧热评接口缺失的回复数；短时缓存。 */
    private fun neteaseHotCounts(rid: String, cookie: String): Map<String, Int> {
        val key = "$rid:${cookie.hashCode()}"
        val now = System.currentTimeMillis()
        neteaseHotReplyCounts[key]?.let { (at, map) -> if (now - at < 5 * 60_000L) return map }
        val payload = JSONObject()
            .put("cursor", now.toString())
            .put("offset", 0)
            .put("orderType", 1)
            .put("pageNo", 1)
            .put("pageSize", PAGE_SIZE)
            .put("rid", rid)
            .put("threadId", rid)
        val body = httpPostForm("https://music.163.com/weapi/comment/resource/comments/get",
            NeteaseCrypto.weapi(payload.toString()), referer = "https://music.163.com/", cookie = cookie)
        val data = JSONObject(body).optJSONObject("data") ?: return emptyMap()
        val rows = data.optJSONArray("hotComments") ?: JSONArray()
        val map = LinkedHashMap<String, Int>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val id = row.str("commentId")
            if (id.isBlank()) continue
            val count = row.optInt("replyCount", 0)
                .coerceAtLeast(row.optJSONObject("showFloorComment")?.optInt("replyCount", 0) ?: 0)
            if (count > 0) map[id] = count
        }
        if (map.isNotEmpty()) {
            neteaseHotReplyCounts[key] = now to map
            if (neteaseHotReplyCounts.size > 16) neteaseHotReplyCounts.keys.firstOrNull()?.let(neteaseHotReplyCounts::remove)
        }
        return map
    }

    /** 网易云最新评论接口的 total 才是整首歌的评论总数；热评接口只有 hasMore 与热评条数。 */
    private fun neteaseOverallTotal(rid: String, cookie: String = ""): Long = runCatching {
        val url = "https://music.163.com/api/v1/resource/comments/$rid?limit=0&offset=0"
        JSONObject(httpGet(url, referer = "https://music.163.com/", cookie = cookie)).optLong("total", 0L)
    }.getOrDefault(0L)

    internal fun parseNetease(root: JSONObject, sort: CommentSort, page: Int, limit: Int = PAGE_SIZE, overallTotal: Long = 0L): CommentPage {
        val total = root.optLong("total", 0L)
        val hotRows = root.optJSONArray("hotComments")
        val rows = root.optJSONArray("comments")
        val items = ArrayList<Comment>()
        val source = when (sort) {
            CommentSort.HOT -> hotRows ?: JSONArray()
            CommentSort.LATEST -> rows ?: JSONArray()
        }
        for (i in 0 until source.length()) {
            val row = source.optJSONObject(i) ?: continue
            items.add(parseNeteaseRow(row, sort == CommentSort.HOT))
        }
        val hasMore = if (sort == CommentSort.HOT) {
            root.optBoolean("hasMore", false) && items.isNotEmpty()
        } else {
            root.optBoolean("more", false)
        }
        // 热评接口的 total 是热评条数：hotCount 记热评数，整体 total 用最新接口的总数（读不到时退回热评数）。
        val hotTotal = if (sort == CommentSort.HOT) total else 0L
        val overall = if (sort == CommentSort.HOT) overallTotal.takeIf { it > 0L } ?: total else total
        return CommentPage(
            items = items,
            total = overall,
            hasMore = hasMore,
            hotCount = hotTotal,
            nextOffset = page + 1,
        )
    }

    /** 网易云楼中楼：POST https://music.163.com/weapi/resource/comment/floor/get（weapi 加密）。 */
    private fun loadNeteaseFloor(song: Song, rootId: String, cursor: String, cookie: String): CommentPage {
        val rid = "R_SO_4_${song.id}"
        val payload = JSONObject()
            .put("parentCommentId", rootId)
            .put("threadId", rid)
            .put("time", cursor.ifBlank { "-1" })
            .put("limit", PAGE_SIZE)
            .put("csrf_token", "")
        val form = NeteaseCrypto.weapi(payload.toString())
        val body = httpPostForm("https://music.163.com/weapi/resource/comment/floor/get", form,
            referer = "https://music.163.com/", cookie = cookie)
        return parseNeteaseFloor(JSONObject(body))
    }

    internal fun parseNeteaseFloor(root: JSONObject): CommentPage {
        val code = root.optInt("code", 200)
        if (code != 200) throw CommentException("NETEASE_$code")
        val data = root.optJSONObject("data") ?: root
        val rows = data.optJSONArray("comments") ?: root.optJSONArray("comments") ?: JSONArray()
        val items = ArrayList<Comment>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            items.add(parseNeteaseRow(row, hot = false))
        }
        // 楼中楼接口实际字段是 totalCount（只有首页带总数，后续页为 0）。
        val total = data.long("totalCount", "total", "count").takeIf { it > 0 } ?: items.size.toLong()
        val hasMore = when {
            data.has("hasMore") -> data.optBoolean("hasMore", false)
            data.has("more") -> data.optBoolean("more", false)
            root.has("hasMore") -> root.optBoolean("hasMore", false)
            root.has("more") -> root.optBoolean("more", false)
            else -> false
        } && items.isNotEmpty()
        val lastTime = rows.optJSONObject(rows.length() - 1)?.let { it.long("time").takeIf { t -> t > 0L }?.toString() }.orEmpty()
        val next = data.str("time").ifBlank { lastTime }
        return CommentPage(items = items, total = total, hasMore = hasMore, cursor = next)
    }

    private fun parseNeteaseRow(row: JSONObject, hot: Boolean, inline: Boolean = true): Comment {
        val user = row.optJSONObject("user")
        val replied = row.optJSONArray("beReplied")?.optJSONObject(0)
        val ip = row.optJSONObject("ipLocation")?.optString("location").orEmpty()
        val timestamp = row.long("time")
        val timeText = row.str("timeStr").ifBlank { formatDate(timestamp, "yyyy-MM-dd HH:mm") }
        val floor = row.optJSONObject("showFloorComment")
        val inlineReplies = if (!inline || floor == null) emptyList() else {
            val arr = floor.optJSONArray("comments") ?: floor.optJSONArray("floorComments")
            if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { index ->
                arr.optJSONObject(index)?.let { parseNeteaseRow(it, hot = false, inline = false) }
            }
        }
        return Comment(
            id = row.str("commentId"),
            userName = user?.str("nickname").orEmpty(),
            avatar = httpsUrl(user?.str("avatarUrl").orEmpty()),
            content = applyNeteaseEmoji(row.str("content")),
            likeCount = row.long("likedCount"),
            timeText = timeText,
            timestamp = timestamp,
            replyCount = maxOf(
                row.optInt("replyCount", 0),
                floor?.optInt("replyCount", 0) ?: 0,
                inlineReplies.size,
            ),
            ipLocation = ip,
            repliedUserName = replied?.optJSONObject("user")?.str("nickname").orEmpty(),
            repliedContent = replied?.str("content").orEmpty(),
            hot = hot || row.optBoolean("hot", false),
            userId = text(user?.opt("userId")),
            replies = inlineReplies,
            liked = row.optBoolean("liked", false) || row.optBoolean("userLiked", false),
            own = row.optInt("is_mine", 0) == 1 || row.optInt("isMine", 0) == 1,
        )
    }

    // ---------------------------------------------------------------- QQ Music

    private val qqEmojis: Map<String, String> = mapOf(
        "e400846" to "😘", "e400874" to "😴", "e400825" to "😃", "e400847" to "😙", "e400835" to "😍",
        "e400873" to "😳", "e400836" to "😎", "e400867" to "😭", "e400832" to "😊", "e400837" to "😏",
        "e400875" to "😫", "e400831" to "😉", "e400855" to "😡", "e400823" to "😄", "e400862" to "😨",
        "e400844" to "😖", "e400841" to "😓", "e400830" to "😈", "e400828" to "😆", "e400833" to "😋",
        "e400822" to "😀", "e400843" to "😕", "e400829" to "😇", "e400824" to "😂", "e400834" to "😌",
        "e400877" to "😷", "e400132" to "🍉", "e400181" to "🍺", "e401067" to "☕️", "e400186" to "🥧",
        "e400343" to "🐷", "e400116" to "🌹", "e400126" to "🍃", "e400613" to "💋", "e401236" to "❤️",
        "e400622" to "💔", "e400637" to "💣", "e400643" to "💩", "e400773" to "🔪", "e400102" to "🌛",
        "e401328" to "🌞", "e400420" to "👏", "e400914" to "🙌", "e400408" to "👍", "e400414" to "👎",
        "e401121" to "✋", "e400396" to "👋", "e400384" to "👉", "e401115" to "✊", "e400402" to "👌",
        "e400905" to "🙈", "e400906" to "🙉", "e400907" to "🙊", "e400562" to "👻", "e400932" to "🙏",
        "e400644" to "💪", "e400611" to "💉", "e400185" to "🎁", "e400655" to "💰", "e400325" to "🐥",
        "e400612" to "💊", "e400198" to "🎉", "e401685" to "⚡️", "e400631" to "💝", "e400768" to "🔥",
        "e400432" to "👑",
    )

    private val qqEmojiPattern = Regex("\\[em\\](e\\d+)\\[/em\\]")

    private fun applyQqEmoji(raw: String): String {
        if (raw.indexOf("[em]") < 0) return raw
        return qqEmojiPattern.replace(raw) { match -> qqEmojis[match.groupValues[1]] ?: "" }
    }

    private fun loadQq(song: Song, sort: CommentSort, page: Int, auth: QqAuth = QqAuth()): CommentPage {
        val topId = resolveQqSongId(song)
        return if (sort == CommentSort.HOT) loadQqHotByTopId(topId, page, auth) else loadQqLatestByTopId(topId, page, auth)
    }

    internal fun resolveQqSongId(song: Song): Long {
        // QQ song ids are catalog hashes, never the numeric songid the comment API expects.
        val mid = song.qqMid()
        if (mid.isNotBlank()) {
            runCatching {
                val payload = JSONObject()
                    .put("comm", JSONObject().put("ct", "19").put("cv", "1859").put("uin", "0"))
                    .put("req", JSONObject()
                        .put("module", "music.pf_song_detail_svr")
                        .put("method", "get_song_detail_yqq")
                        .put("param", JSONObject().put("song_type", 0).put("song_mid", mid)))
                val root = JSONObject(httpPostJson("https://u.y.qq.com/cgi-bin/musicu.fcg", payload.toString(), referer = "https://y.qq.com/"))
                val id = root.optJSONObject("req")?.optJSONObject("data")?.optJSONObject("track_info")?.optLong("id", 0L) ?: 0L
                if (id > 0L) return id
            }
            runCatching {
                val url = "https://c.y.qq.com/v8/fcg-bin/fcg_play_single_song.fcg?songmid=$mid&tpl=yqq_song_detail&format=json"
                val body = httpGet(url, referer = "https://y.qq.com/")
                JSONObject(body).optJSONArray("data")?.optJSONObject(0)?.long("id")?.takeIf { it > 0L }?.let { return it }
            }
        }
        throw CommentException("QQ_SONG_ID")
    }

    internal fun loadQqHotByTopId(topId: Long, page: Int, auth: QqAuth = QqAuth()): CommentPage {
        val comm = JSONObject()
            .put("cv", 4747474).put("ct", 24).put("format", "json")
            .put("inCharset", "utf-8").put("outCharset", "utf-8").put("notice", 0)
            .put("platform", "yqq.json").put("needNewCode", 1)
            .put("uin", if (auth.loggedIn) auth.uin.toLongOrNull() ?: 0L else 0)
        if (auth.loggedIn) comm.put("g_tk", auth.gtk).put("g_tk_new_20200303", auth.gtkModern)
        val payload = JSONObject()
            .put("comm", comm)
            .put("req", JSONObject()
                .put("module", "music.globalComment.CommentRead")
                .put("method", "GetHotCommentList")
                .put("param", JSONObject()
                    .put("BizType", 1).put("BizId", topId.toString())
                    .put("LastCommentSeqNo", "").put("PageSize", PAGE_SIZE)
                    .put("PageNum", page).put("HotType", 1)
                    .put("WithAirborne", 0).put("PicEnable", 1)))
        val body = httpPostJson("https://u.y.qq.com/cgi-bin/musicu.fcg", payload.toString(),
            referer = "https://y.qq.com/", cookie = auth.cookie, origin = "https://y.qq.com")
        // GetHotCommentList 的 Total 只是热评条数；整首歌的评论总数要读最新评论接口的 commenttotal
        //（pagesize=1 只取第一条，开销很小）。读不到时退回热评条数。
        val overall = qqOverallTotal(topId, auth)
        return parseQqHot(JSONObject(body), page, auth.uin, overall)
    }

    /** QQ 最新评论接口的 commenttotal 是全部评论数；用 pagesize=1 轻量读取。 */
    private fun qqOverallTotal(topId: Long, auth: QqAuth = QqAuth()): Long = runCatching {
        val base = "https://c.y.qq.com/base/fcgi-bin/fcg_global_comment_h5.fcg?format=json&biztype=1&topid=$topId&cmd=8&pagenum=0&pagesize=1"
        val url = if (auth.loggedIn) "$base&uin=${auth.uin}&g_tk=${auth.gtk}&g_tk_new_20200303=${auth.gtkModern}" else base
        JSONObject(httpGet(url, referer = "https://y.qq.com/", cookie = auth.cookie))
            .optJSONObject("comment")?.optLong("commenttotal", 0L) ?: 0L
    }.getOrDefault(0L)

    internal fun parseQqHot(root: JSONObject, page: Int, myUin: String = "", overallTotal: Long = 0L): CommentPage {
        val req = root.optJSONObject("req")
        if (root.optInt("code", 0) != 0 || (req != null && req.optInt("code", 0) != 0)) {
            throw CommentException("QQ_HOT_FORMAT")
        }
        val list = req?.optJSONObject("data")?.optJSONObject("CommentList") ?: throw CommentException("QQ_HOT_FORMAT")
        val hotTotal = list.optLong("Total", 0L)
        val rows = list.optJSONArray("Comments") ?: JSONArray()
        val items = ArrayList<Comment>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            items.add(parseQqHotRow(row, myUin))
        }
        val moreFlag = list.optBoolean("HasMore", true)
        val hasMore = items.isNotEmpty() && moreFlag && (page + 1) * PAGE_SIZE < hotTotal
        val total = overallTotal.takeIf { it > 0L } ?: hotTotal
        return CommentPage(items, total, hasMore, hotTotal, nextOffset = page + 1)
    }

    /** QQ 的 uin 有时带 o 前缀或前导零；比较前统一成纯数字。 */
    private fun qqUinMatches(raw: String, myUin: String): Boolean =
        myUin.isNotBlank() && QqSession.normalizeUin(raw) == myUin

    private fun parseQqHotRow(row: JSONObject, myUin: String = ""): Comment {
        val timestamp = row.long("PubTime") * 1000L
        val replies = row.optJSONArray("SubComments")?.let { subs ->
            (0 until subs.length()).mapNotNull { index ->
                subs.optJSONObject(index)?.let { sub ->
                    val subTime = sub.long("PubTime").let { if (it > 0L) it * 1000L else timestamp }
                    Comment(
                        id = sub.str("CmId", "SeqNo"),
                        userName = sub.str("Nick", "EncryptUin"),
                        avatar = httpsUrl(sub.str("Avatar")),
                        content = applyQqEmoji(sub.str("Content")),
                        likeCount = sub.long("PraiseNum"),
                        timeText = formatDate(subTime, "yyyy-MM-dd HH:mm"),
                        timestamp = subTime,
                        userId = sub.str("EncryptUin"),
                        liked = sub.optInt("IsPraised", 0) == 1,
                        own = sub.optInt("IsSelf", 0) == 1 ||
                            qqUinMatches(sub.str("Uin", "UserUin", "uin"), myUin),
                    )
                }
            }
        }.orEmpty()
        val pic = httpsUrl(row.str("Pic"))
        return Comment(
            id = row.str("CmId", "SeqNo"),
            userName = row.str("Nick"),
            avatar = httpsUrl(row.str("Avatar")),
            content = applyQqEmoji(row.str("Content")),
            likeCount = row.long("PraiseNum"),
            timeText = formatDate(timestamp, "yyyy-MM-dd HH:mm"),
            timestamp = timestamp,
            replyCount = row.optInt("ReplyCnt", replies.size),
            ipLocation = row.str("Location"),
            hot = true,
            imageUrl = pic,
            images = if (pic.isBlank()) emptyList() else listOf(pic),
            userId = row.str("EncryptUin"),
            replies = replies,
            liked = row.optInt("IsPraised", 0) == 1,
            own = row.optInt("IsSelf", 0) == 1 ||
                qqUinMatches(row.str("Uin", "UserUin", "uin"), myUin),
        )
    }

    internal fun loadQqLatestByTopId(topId: Long, page: Int, auth: QqAuth = QqAuth()): CommentPage {
        val base = "https://c.y.qq.com/base/fcgi-bin/fcg_global_comment_h5.fcg?format=json&biztype=1&topid=$topId&cmd=8&pagenum=$page&pagesize=$PAGE_SIZE"
        val url = if (auth.loggedIn) "$base&uin=${auth.uin}&g_tk=${auth.gtk}&g_tk_new_20200303=${auth.gtkModern}" else base
        val root = JSONObject(httpGet(url, referer = "https://y.qq.com/", cookie = auth.cookie))
        return parseQqLatest(root, page, auth.uin)
    }

    internal fun parseQqLatest(root: JSONObject, page: Int, myUin: String = ""): CommentPage {
        val comment = root.optJSONObject("comment") ?: return CommentPage(emptyList(), 0L, false)
        val total = comment.optLong("commenttotal", 0L)
        val rows = comment.optJSONArray("commentlist") ?: JSONArray()
        val items = ArrayList<Comment>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            items.add(parseQqLatestRow(row, myUin))
        }
        val hasMore = items.isNotEmpty() && (page + 1) * PAGE_SIZE < total
        return CommentPage(
            items = items,
            total = total,
            hasMore = hasMore,
            hotCount = 0L,
            nextOffset = page + 1,
        )
    }

    private fun parseQqLatestRow(row: JSONObject, myUin: String = ""): Comment {
        val content = applyQqEmoji(row.str("rootcommentcontent", "content")).replace("\\n", "\n")
        val nick = row.str("rootcommentnick", "nick").removePrefix("@")
        val timestamp = row.long("time") * 1000L
        val replies = row.optJSONArray("middlecommentcontent")?.let { subs ->
            (0 until subs.length()).mapNotNull { index ->
                subs.optJSONObject(index)?.let { sub ->
                    val time = sub.long("subtime", "time").let { if (it > 0L) it * 1000L else timestamp }
                    Comment(
                        id = sub.str("subcommentid"),
                        userName = sub.str("replynick", "nick").removePrefix("@"),
                        content = applyQqEmoji(sub.str("subcommentcontent", "content")).replace("\\n", "\n"),
                        likeCount = sub.long("praisenum"),
                        timeText = formatDate(time, "yyyy-MM-dd HH:mm"),
                        timestamp = time,
                        userId = sub.str("encrypt_replyuin", "replyuin"),
                        liked = sub.optInt("ispraised", 0) == 1,
                        own = sub.optInt("isself", 0) == 1 || sub.optInt("is_self", 0) == 1 ||
                            qqUinMatches(sub.str("replyuin", "uin"), myUin),
                    )
                }
            }
        }.orEmpty()
        return Comment(
            id = row.str("commentid", "rootcommentid"),
            userName = nick,
            avatar = httpsUrl(row.str("avatarurl")),
            content = content,
            likeCount = row.long("praisenum"),
            timeText = formatDate(timestamp, "yyyy-MM-dd HH:mm"),
            timestamp = timestamp,
            replyCount = row.optInt("replynum", replies.size),
            hot = row.optInt("is_hot", 0) == 1,
            userId = row.str("encrypt_rootcommentuin", "encrypt_uin", "uin"),
            replies = replies,
            liked = row.optInt("ispraised", 0) == 1,
            own = row.optInt("isself", 0) == 1 || row.optInt("is_self", 0) == 1 ||
                qqUinMatches(row.str("rootcommentuin", "uin"), myUin),
        )
    }

    /** 汽水楼中楼：`GET /luna/pc/comments/{id}/replies`（cursor 分页），复用 SodaClient 解析。 */
    private fun loadQishuiReplies(song: Song, rootId: String, cursor: String, session: String,
                                  device: Pair<String, String>): CommentPage {
        val page = runCatching {
            SodaClient.replies(session, song.id.toString(), rootId, cursor, PAGE_SIZE, device.first, device.second)
        }.getOrNull()
        if (page != null) return page
        if (session.isNotBlank()) throw CommentException("QISHUI_FAILED")
        return CommentPage(emptyList(), 0L, false)
    }

    // ---------------------------------------------------------------- Kuwo / Bodian

    private fun loadKuwo(song: Song, sort: CommentSort, page: Int): CommentPage {
        val rid = song.id
        if (rid <= 0L) throw CommentException("KUWO_ID")
        val type = if (sort == CommentSort.HOT) "get_rec_comment" else "get_comment"
        val start = page * PAGE_SIZE
        val url = "https://ncomment.kuwo.cn/com.s?f=web&type=$type&aapiver=1&prod=kwplayer_ar_10.5.2.0&digest=15&sid=$rid&start=$start&msgflag=1&count=$PAGE_SIZE&newver=3&uid=0"
        val body = httpGet(url, referer = "https://www.kuwo.cn/", userAgent = UA_ANDROID)
        return parseKuwo(JSONObject(body), sort, page)
    }

    internal fun parseKuwo(root: JSONObject, sort: CommentSort, page: Int, rows: Int = PAGE_SIZE): CommentPage {
        val code = root.optString("code")
        if (code.isNotEmpty() && code != "200") throw CommentException("KUWO_FORMAT")
        if (code.isEmpty() && root.optString("result") != "ok") throw CommentException("KUWO_FORMAT")
        val list = when (sort) {
            CommentSort.HOT -> root.optJSONArray("hot_comments") ?: root.optJSONArray("comments") ?: root.optJSONArray("rows")
            CommentSort.LATEST -> root.optJSONArray("comments") ?: root.optJSONArray("rows")
        } ?: JSONArray()
        val items = ArrayList<Comment>()
        for (i in 0 until list.length()) {
            val row = list.optJSONObject(i) ?: continue
            items.add(parseKuwoRow(row))
        }
        val overall = root.long("comments_counts", "t_total", "total").takeIf { it > 0 } ?: root.long("total")
        val hotTotal = root.long("hot_comments_counts")
        val listTotal = when (sort) {
            CommentSort.HOT -> hotTotal.takeIf { it > 0 } ?: overall
            CommentSort.LATEST -> overall
        }
        val totalPages = root.optInt("totalPage", 0)
        val hasMore = if (totalPages > 0) {
            items.isNotEmpty() && (page + 1) < totalPages
        } else {
            items.isNotEmpty() && (page + 1) * rows < listTotal
        }
        return CommentPage(
            items = items,
            total = overall,
            hasMore = hasMore,
            hotCount = hotTotal,
            nextOffset = page + 1,
        )
    }

    private fun parseKuwoRow(row: JSONObject): Comment {
        val rawTime = row.str("time")
        val timestamp = parseTimestampRaw(rawTime)
        val children = row.optJSONArray("child_comments")?.let { arr ->
            (0 until arr.length()).mapNotNull { index ->
                arr.optJSONObject(index)?.let { child ->
                    val childTime = parseTimestampRaw(child.str("time"))
                    val pic = child.str("mpic")
                    Comment(
                        id = child.str("id"),
                        userName = child.str("u_name"),
                        avatar = httpsUrl(child.str("u_pic")),
                        content = decodeEntities(child.str("msg")),
                        likeCount = child.long("like_num"),
                        timeText = formatDate(childTime, "yyyy-MM-dd HH:mm"),
                        timestamp = childTime,
                        imageUrl = if (pic.isNotBlank()) httpsUrl(java.net.URLDecoder.decode(pic, "UTF-8")) else "",
                        userId = child.str("u_id"),
                    )
                }
            }
        }.orEmpty()
        val pic = row.str("mpic")
        val mainImage = if (pic.isNotBlank()) httpsUrl(runCatching { java.net.URLDecoder.decode(pic, "UTF-8") }.getOrDefault(pic)) else ""
        return Comment(
            id = row.str("id"),
            userName = row.str("u_name"),
            avatar = httpsUrl(row.str("u_pic")),
            content = decodeEntities(row.str("msg")),
            likeCount = row.long("like_num"),
            timeText = formatDate(timestamp, "yyyy-MM-dd HH:mm").ifBlank { rawTime },
            timestamp = timestamp,
            replyCount = row.optInt("child_comment_count", row.optInt("reply_num", children.size)),
            ipLocation = row.str("location"),
            imageUrl = mainImage,
            images = if (mainImage.isBlank()) emptyList() else listOf(mainImage),
            userId = row.str("u_id"),
            replies = children,
        )
    }

    // ---------------------------------------------------------------- Qishui

    private suspend fun loadQishui(song: Song, sort: CommentSort, page: Int, cursor: String, session: String, device: Pair<String, String>): CommentPage {
        val trackId = song.id.toString()
        val fetched = runCatching {
            SodaClient.comments(session, trackId, cursor, PAGE_SIZE, if (sort == CommentSort.HOT) "hot" else "time", device.first, device.second)
        }
        fetched.getOrNull()?.let { return it }
        // 登录态下接口失败不再静默降级成分享页的 5 条，交给页面显示失败与重试；未登录时才回退公开分享页。
        if (session.isNotBlank()) throw CommentException("QISHUI_FAILED")
        if (page > 0) return CommentPage(emptyList(), 0L, false)
        return loadQishuiShare(song, sort)
    }

    /** 支持在应用内发送评论的平台：汽水、网易云、QQ 音乐、酷狗（需要各自的登录会话）。酷我、波点暂只读。 */
    fun writeProvider(song: Song): String? {
        if (!song.cloud) return null
        return when {
            song.provider == QS -> QS
            song.netease -> "netease"
            song.isQq -> PROVIDER_QQ
            song.provider == KG || song.provider == KG_APP -> song.provider
            else -> null
        }
    }

    fun canPost(song: Song): Boolean = writeProvider(song) != null

    /** 是否支持评论点赞 / 取消赞：汽水与网易云有写接口；QQ、酷狗暂只显示点赞数。 */
    fun canLike(song: Song): Boolean {
        val provider = writeProvider(song) ?: return false
        return provider == QS || provider == "netease"
    }

    /** 各平台单条评论字数上限。 */
    fun maxCommentLength(song: Song): Int = when (writeProvider(song)) {
        "netease" -> 140
        PROVIDER_QQ -> 300
        QS -> 280
        else -> 300
    }

    /** 酷狗评论响应：`status == 1` 且 `error_code` 为 0 或缺省视为成功。 */
    internal fun kugouCommentOk(json: JSONObject?): Boolean {
        if (json == null) return false
        if (json.optInt("status", -1) != 1) return false
        return json.optInt("error_code", json.optInt("errcode", 0)) == 0
    }

    /** 酷狗评论失败时的可读错误码：风控错误统一映射为 KUGOU_VERIFY，其余返回 msg 或 KUGOU_<code>。 */
    internal fun kugouCommentError(json: JSONObject?): String {
        if (json == null) return "KUGOU_FAILED"
        val err = json.optInt("error_code", json.optInt("errcode", 0))
        if (err == 20028 || err == 60045 || json.optString("ssaCode").isNotBlank()) return "KUGOU_VERIFY"
        val msg = json.str("msg", "error_msg", "message")
        if (err != 0) return msg.ifBlank { "KUGOU_$err" }
        return msg.ifBlank { "KUGOU_FAILED" }
    }

    internal suspend fun sendQishuiComment(song: Song, text: String, session: String, device: Pair<String, String>,
        replyToCommentId: String = "", replyToReplyId: String = "", replyToUserId: String = ""): String {
        val clean = text.trim()
        if (clean.isEmpty()) throw CommentException("EMPTY_COMMENT")
        if (!canPost(song)) throw CommentException("UNSUPPORTED")
        if (session.isBlank()) throw CommentException("QISHUI_LOGIN_REQUIRED")
        return SodaClient.createComment(session, song.id.toString(), clean, replyToCommentId, replyToReplyId, replyToUserId, device.first, device.second)
    }

    internal suspend fun actQishuiComment(song: Song, commentId: String, replyId: String, liked: Boolean,
        session: String, device: Pair<String, String>): Boolean {
        if (!canPost(song)) throw CommentException("UNSUPPORTED")
        if (session.isBlank()) throw CommentException("QISHUI_LOGIN_REQUIRED")
        return SodaClient.commentAction(session, song.id.toString(), commentId, replyId, liked, device.first, device.second)
    }

    internal suspend fun deleteQishuiComment(song: Song, commentId: String, replyId: String,
        session: String, device: Pair<String, String>): Boolean {
        if (!canPost(song)) throw CommentException("UNSUPPORTED")
        if (session.isBlank()) throw CommentException("QISHUI_LOGIN_REQUIRED")
        return SodaClient.deleteComment(session, commentId, replyId, device.first, device.second)
    }

    internal suspend fun loadQishuiShare(song: Song, sort: CommentSort): CommentPage {
        val html = httpGet("https://music.douyin.com/qishui/share/track?track_id=${song.id}", accept = "text/html")
        val page = runCatching { CatalogClient.pageData(html, "track") }.getOrNull() ?: throw CommentException("QISHUI_FORMAT")
        val info = page.optJSONObject("audioWithLyricsOption") ?: throw CommentException("QISHUI_FORMAT")
        val struct = info.optJSONObject("commentsStruct") ?: return CommentPage(emptyList(), 0L, false, notice = "unlogged")
        return parseQishuiStruct(struct, sort)
    }

    internal fun parseQishuiStruct(struct: JSONObject, sort: CommentSort): CommentPage {
        val rows = struct.optJSONArray("comments") ?: JSONArray()
        val all = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let(::parseQishuiShareRow) }
        val items = when (sort) {
            CommentSort.HOT -> all.sortedByDescending { it.likeCount }
            CommentSort.LATEST -> all.sortedByDescending { it.timestamp }
        }
        val total = struct.long("count").takeIf { it > 0 } ?: all.size.toLong()
        return CommentPage(items, total, hasMore = false, hotCount = total, notice = "share_preview")
    }

    private fun parseQishuiShareRow(row: JSONObject): Comment {
        val user = row.optJSONObject("user")
        val avatar = CatalogClient.sodaCover(user?.optJSONObject("medium_avatar_url"))
            ?: CatalogClient.sodaCover(user?.optJSONObject("thumb_avatar_url"))
            ?: httpsUrl(user?.str("avatar_url", "avatar").orEmpty())
        val timestamp = row.long("time_created") * 1000L
        return Comment(
            id = row.str("id", "comment_id", "cid"),
            userName = user?.str("nickname", "name").orEmpty(),
            avatar = avatar,
            content = row.str("content", "text"),
            likeCount = row.long("count_digged", "digg_count", "like_count"),
            timeText = formatDate(timestamp, "yyyy-MM-dd HH:mm"),
            timestamp = timestamp,
            replyCount = row.optInt("count_reply", 0),
            ipLocation = row.str("ip_label"),
            hot = row.optBoolean("featured", false),
            userId = text(user?.opt("id")),
        )
    }

    // ---------------------------------------------------------------- Kugou (LX signature scheme)

    internal fun kugouSignature(params: String, key: String = KG_SIGN_KEY): String {
        // LX hashes key + sorted "k=v" pairs concatenated without any separator + key.
        val sorted = params.split('&').sorted().joinToString("")
        return md5Hex(key + sorted + key)
    }

    internal fun kugouParams(hash: String, page: Int, timestamp: Long, code: String = KG_CODE, mid: String = KG_MID): String =
        "dfid=0&mid=$mid&clienttime=$timestamp&uuid=0&extdata=$hash&appid=1005&code=$code&schash=$hash&clientver=11409&p=${page + 1}&clienttoken=&pagesize=$PAGE_SIZE&ver=10&kugouid=0"

    private fun kugouHash(song: Song): String {
        val segment = song.uri.substringBefore('?').substringAfterLast('/')
        return segment.lowercase().takeIf { it.length == 32 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } }
            ?: throw CommentException("KUGOU_HASH")
    }

    private fun loadKugou(song: Song, sort: CommentSort, page: Int, myUserId: String = ""): CommentPage {
        val hash = kugouHash(song)
        val params = kugouParams(hash, page, System.currentTimeMillis())
        val kind = if (sort == CommentSort.HOT) "topliked" else "newest"
        val url = "http://m.comment.service.kugou.com/r/v1/rank/$kind?$params&signature=${kugouSignature(params)}"
        val body = httpGet(url)
        return parseKugou(JSONObject(body), sort, page, myUserId)
    }

    internal fun parseKugou(root: JSONObject, sort: CommentSort, page: Int, myUserId: String = ""): CommentPage {
        val err = root.optInt("err_code", 0)
        if (err != 0) throw CommentException("KUGOU_$err")
        val list = root.optJSONArray("list") ?: JSONArray()
        val items = ArrayList<Comment>()
        val childrenId = root.str("childrenid")
        for (i in 0 until list.length()) {
            val row = list.optJSONObject(i) ?: continue
            items.add(parseKugouRow(row, sort == CommentSort.HOT, childrenId, myUserId))
        }
        val total = root.long("count").takeIf { it > 0 } ?: root.long("combine_count")
        val hasMore = items.isNotEmpty() && (page + 1) * PAGE_SIZE < total
        return CommentPage(items, total, hasMore, if (sort == CommentSort.HOT) total else 0L, nextOffset = page + 1, childrenId = childrenId)
    }

    private fun replaceKugouAt(raw: String, atList: JSONArray?): String {
        if (atList == null || raw.indexOf("[at=") < 0) return raw
        var out = raw
        for (i in 0 until atList.length()) {
            val obj = atList.optJSONObject(i) ?: continue
            val id = obj.optString("id")
            val name = obj.optString("name")
            if (id.isNotEmpty()) out = out.replace("[at=$id]", "@$name ")
        }
        return out.replace("[/at]", "")
    }

    private fun kugouImages(row: JSONObject): List<String> {
        val raw = row.opt("images")
        val out = ArrayList<String>()
        when (raw) {
            is JSONArray -> for (i in 0 until raw.length()) {
                when (val entry = raw.opt(i)) {
                    is JSONObject -> entry.str("url").takeIf { it.isNotBlank() }?.let { out.add(httpsUrl(it)) }
                    is String -> if (entry.isNotBlank()) out.add(httpsUrl(entry))
                }
            }
            is JSONObject -> raw.str("url").takeIf { it.isNotBlank() }?.let { out.add(httpsUrl(it)) }
            is String -> if (raw.isNotBlank() && raw != "[]") out.add(httpsUrl(raw))
        }
        return out
    }

    private fun kugouOwn(row: JSONObject, myUserId: String): Boolean =
        myUserId.isNotBlank() && row.str("user_id", "userid").trim() == myUserId.trim()

    private fun parseKugouRow(row: JSONObject, hot: Boolean = false, pageChildrenId: String = "", myUserId: String = ""): Comment {
        val rawTime = row.str("addtime")
        val timestamp = parseDate(rawTime)
        val like = row.optJSONObject("like")
        val likeCount = like?.long("likenum", "count") ?: row.long("likenum")
        val content = decodeEntities(replaceKugouAt(row.str("content"), row.optJSONArray("atlist")))
        val city = runCatching { JSONObject(row.str("extdata")).str("city") }.getOrDefault("")
        val images = kugouImages(row)
        val specialId = row.str("special_child_id").ifBlank { pageChildrenId }
        val mixSongId = row.str("mixsongid", "album_audio_id")
        val replys = row.optJSONArray("replys")?.let { arr ->
            (0 until minOf(arr.length(), 5)).mapNotNull { index ->
                arr.optJSONObject(index)?.let { reply ->
                    val replyTime = parseDate(reply.str("addtime"))
                    val replyImages = kugouImages(reply)
                    Comment(
                        id = reply.id(),
                        userName = reply.str("user_name"),
                        avatar = httpsUrl(reply.str("user_pic")),
                        content = decodeEntities(replaceKugouAt(reply.str("content"), reply.optJSONArray("atlist"))),
                        likeCount = reply.optJSONObject("like")?.long("likenum", "count") ?: reply.long("likenum"),
                        timeText = reply.str("addtime"),
                        timestamp = replyTime,
                        imageUrl = replyImages.firstOrNull().orEmpty(),
                        images = replyImages,
                        userId = reply.str("user_id"),
                        specialId = specialId,
                        mixSongId = mixSongId,
                        own = kugouOwn(reply, myUserId),
                    )
                }
            }
        }.orEmpty()
        return Comment(
            id = row.id(),
            userName = row.str("user_name"),
            avatar = httpsUrl(row.str("user_pic")),
            content = content,
            likeCount = likeCount,
            timeText = rawTime,
            timestamp = timestamp,
            replyCount = row.optInt("reply_num", row.optInt("comments_num", replys.size)),
            ipLocation = row.str("location").ifBlank { city },
            repliedUserName = row.str("puser"),
            repliedContent = row.str("pcontent"),
            hot = hot || row.optInt("is_hot", 0) == 1,
            imageUrl = images.firstOrNull().orEmpty(),
            images = images,
            userId = row.str("user_id"),
            replies = replys,
            liked = like?.optBoolean("haslike", false) == true,
            specialId = specialId,
            mixSongId = mixSongId,
            own = kugouOwn(row, myUserId),
        )
    }

    /** 酷狗楼中楼：本地桥 `/comment/floor`（special_id + mixsongid + tid）。 */
    private suspend fun loadKugouFloorReplies(
        song: Song,
        rootId: String,
        rootSpecialId: String,
        page: Int,
        concept: ConceptBridge?,
        session: String,
        myUserId: String,
    ): CommentPage {
        if (concept == null) throw CommentException("KUGOU_FLOOR")
        val params = linkedMapOf(
            "special_id" to rootSpecialId.ifBlank { song.id.toString() },
            "mixsongid" to song.id.toString(),
            "tid" to rootId,
            "page" to (page + 1).toString(),
            "pagesize" to PAGE_SIZE.toString(),
        )
        // 楼中楼预览接口允许匿名访问（同主评论列表），不应因未登录概念版而直接报错；
        // 登录会话请求失败时也回退匿名接口，避免会话风控导致整块回复不可展开。
        val json = withContext(Dispatchers.IO) {
            val authed = if (session.isNotBlank()) {
                runCatching { concept.read(session, "/comment/floor", params) }.getOrNull()
            } else null
            authed ?: concept.publicRead("/comment/floor", params)
        } ?: throw CommentException("KUGOU_FAILED")
        return parseKugouFloor(json, page, rootSpecialId, myUserId)
    }

    internal fun parseKugouFloor(root: JSONObject, page: Int = 0, specialId: String = "", myUserId: String = ""): CommentPage {
        val err = root.optInt("err_code", root.optInt("error_code", 0))
        if (err != 0 && err != 60102) throw CommentException("KUGOU_$err")
        val data = root.optJSONObject("data")
        val rows = root.optJSONArray("list") ?: root.optJSONArray("replys") ?: root.optJSONArray("comments")
            ?: data?.optJSONArray("list") ?: data?.optJSONArray("replys") ?: JSONArray()
        val items = ArrayList<Comment>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            items.add(parseKugouRow(row, hot = false, pageChildrenId = specialId, myUserId = myUserId))
        }
        val total = (root.long("comments_num", "count", "total").takeIf { it > 0 }
            ?: data?.long("comments_num", "count", "total")?.takeIf { it > 0 }
            ?: root.long("reply_num").takeIf { it > 0 })
            ?: items.size.toLong()
        // 桥 /comment/floor 返回热门回复预览（相同 page 重复返回同一批），没有明确 hasmore 时不再翻页，
        // 避免“查看更多回复”反复请求同一页却没有任何新内容。
        val hasMore = when {
            root.has("hasmore") -> root.optBoolean("hasmore", false)
            root.has("has_more") -> root.optBoolean("has_more", false)
            data?.has("hasmore") == true -> data.optBoolean("hasmore", false)
            data?.has("has_more") == true -> data.optBoolean("has_more", false)
            else -> false
        } && items.isNotEmpty()
        return CommentPage(items = items, total = total, hasMore = hasMore, nextOffset = page + 1, childrenId = specialId)
    }

    /** 酷狗评论 id 在部分接口是数字、在部分接口是字符串。 */
    private fun JSONObject.id(): String = str("id", "comment_id", "cid")

    /** 去掉酷狗回复内容里已有的 //@ 引用后缀，供楼中楼回复的 reply_content 使用。 */
    internal fun kugouQuoteText(raw: String): String = raw.substringBefore("//@").trim()

    // ---------------------------------------------------------------- optimistic merge

    /**
     * 刚发布成功、服务端列表还没返回（或上游延迟）的评论先作为草稿显示在顶部。
     * 匹配到服务端行后以服务端行为准，并把该行标记为 own，保证删除按钮与「我的评论」判断一致。
     */
    internal object CommentDrafts {
        const val PREFIX = "pending:"
        private const val LOCAL = "#"
        /** [created] 为平台返回的新评论 id；为空时生成仅本地唯一的占位 id（以 # 标记，不可用于删除请求）。 */
        fun id(created: String): String {
            val real = created.trim()
            return PREFIX + if (real.isNotBlank()) real else LOCAL + java.util.UUID.randomUUID()
        }
        fun isDraft(comment: Comment): Boolean = isDraftId(comment.id)
        fun isDraftId(id: String): Boolean = id.startsWith(PREFIX)
        /** 草稿 id 对应的平台评论 id；占位草稿没有真实 id，返回空串。 */
        fun strip(id: String): String {
            if (!isDraftId(id)) return id
            val raw = id.removePrefix(PREFIX)
            return if (raw.startsWith(LOCAL)) "" else raw
        }
        fun matches(draft: Comment, row: Comment): Boolean {
            val created = strip(draft.id)
            if (created.isNotBlank() && row.id == created) return true
            return draft.userId.isNotBlank() && row.userId == draft.userId && row.content.trim() == draft.content.trim()
        }
        /** 返回（合并后的列表：未落库草稿在前 + 服务端行，仍未落库的草稿）。 */
        fun merge(server: List<Comment>, pending: List<Comment>): Pair<List<Comment>, List<Comment>> {
            if (pending.isEmpty()) return server to emptyList()
            val kept = pending.filterNot { draft -> server.any { matches(draft, it) } }
            val rows = server.map { row ->
                val matched = pending.firstOrNull { matches(it, row) } ?: return@map row
                row.copy(own = true, userId = row.userId.ifBlank { matched.userId })
            }
            return (kept + rows) to kept
        }
        /** 楼中楼同理：服务端已出现的回复以服务端行（标记 own）替换草稿，未出现的草稿附在末尾。 */
        fun mergeReplies(server: List<Comment>, pending: List<Comment>): Pair<List<Comment>, List<Comment>> {
            if (pending.isEmpty()) return server to emptyList()
            val kept = pending.filterNot { draft -> server.any { matches(draft, it) } }
            val rows = server.map { row ->
                if (pending.any { matches(it, row) }) row.copy(own = true) else row
            }
            return (rows + kept) to kept
        }
    }

    /**
     * 本机草稿/本人评论记录（按歌曲持久化）。刚发布成功、上游列表尚未返回的评论先作为草稿置顶；
     * 即使服务端列表暂时没返回，退出重进评论区也能看到自己发过的评论。记录保留 7 天，
     * 删除成功后从记录移除并把平台 id 记入 [State.deleted] 以屏蔽延迟返回的旧行。
     */
    internal object CommentDraftStore {
        private const val RECORD_TTL_MS = 7L * 24 * 3600 * 1000
        private const val MAX_RECORDS = 60

        data class State(
            val records: List<Comment> = emptyList(),
            val replies: Map<String, List<Comment>> = emptyMap(),
            val deleted: Map<String, Long> = emptyMap(),
        )

        private fun JSONObject.strOr(vararg keys: String): String =
            keys.firstNotNullOfOrNull { k -> if (has(k) && !isNull(k)) optString(k).takeIf { it.isNotBlank() } else null }.orEmpty()

        private fun commentOf(o: JSONObject): Comment = Comment(
            id = o.optString("id"),
            userName = o.optString("userName"),
            avatar = o.optString("avatar"),
            content = o.optString("content"),
            timeText = o.optString("timeText"),
            timestamp = o.optLong("timestamp", 0L),
            userId = o.optString("userId"),
            own = o.optBoolean("own", false),
            specialId = o.optString("specialId"),
            mixSongId = o.optString("mixSongId"),
            replies = o.optJSONArray("replies")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::commentOf) }
            }.orEmpty(),
        )

        private fun jsonOf(c: Comment): JSONObject = JSONObject().apply {
            put("id", c.id)
            put("userName", c.userName)
            put("avatar", c.avatar)
            put("content", c.content)
            put("timeText", c.timeText)
            put("timestamp", c.timestamp)
            put("userId", c.userId)
            put("own", c.own)
            if (c.specialId.isNotBlank()) put("specialId", c.specialId)
            if (c.mixSongId.isNotBlank()) put("mixSongId", c.mixSongId)
            if (c.replies.isNotEmpty()) put("replies", JSONArray().apply { c.replies.forEach { put(jsonOf(it)) } })
        }

        fun decode(raw: String?, now: Long): State {
            if (raw.isNullOrBlank()) return State()
            return runCatching {
                val root = JSONObject(raw)
                val cutoff = now - RECORD_TTL_MS
                val records = root.optJSONArray("records")?.let { arr ->
                    (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::commentOf) }
                        .filter { it.id.isNotBlank() && (it.timestamp <= 0L || it.timestamp >= cutoff) }
                }.orEmpty().takeLast(MAX_RECORDS)
                val replies = LinkedHashMap<String, List<Comment>>()
                root.optJSONObject("replies")?.let { map ->
                    map.keys().forEach { key ->
                        val arr = map.optJSONArray(key) ?: return@forEach
                        val list = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::commentOf) }
                            .filter { it.id.isNotBlank() && (it.timestamp <= 0L || it.timestamp >= cutoff) }
                        if (list.isNotEmpty()) replies[key] = list
                    }
                }
                val deleted = LinkedHashMap<String, Long>()
                root.optJSONObject("deleted")?.let { map ->
                    map.keys().forEach { id ->
                        val at = map.optLong(id, 0L)
                        if (at >= cutoff) deleted[id] = at
                    }
                }
                State(records, replies, deleted)
            }.getOrDefault(State())
        }

        fun encode(state: State): String = JSONObject().apply {
            put("records", JSONArray().apply { state.records.takeLast(MAX_RECORDS).forEach { put(jsonOf(it)) } })
            put("replies", JSONObject().apply {
                state.replies.forEach { (key, list) ->
                    if (list.isNotEmpty()) put(key, JSONArray().apply { list.forEach { put(jsonOf(it)) } })
                }
            })
            put("deleted", JSONObject().apply { state.deleted.forEach { (id, at) -> put(id, at) } })
        }.toString()

        /** 在记录中替换同 id 或追加（保留顺序，超出上限丢弃最旧）。 */
        fun putRecord(state: State, comment: Comment, now: Long): State {
            val records = state.records.filterNot { it.id == comment.id } + comment
            return state.copy(records = records.takeLast(MAX_RECORDS), deleted = state.deleted - comment.id - CommentDrafts.strip(comment.id))
        }

        fun putReply(state: State, rootKey: String, comment: Comment): State {
            val replies = LinkedHashMap(state.replies)
            replies[rootKey] = (replies[rootKey].orEmpty().filterNot { it.id == comment.id } + comment).takeLast(MAX_RECORDS)
            return state.copy(replies = replies)
        }

        /** 从记录与回复中移除与 [rootId]/[replyId] 匹配的草稿（同时按去前缀后的平台 id 匹配）。 */
        fun remove(state: State, rootId: String, replyId: String): State {
            val realRoot = CommentDrafts.strip(rootId)
            val realReply = CommentDrafts.strip(replyId)
            fun same(id: String, target: String, real: String) =
                id == target || (real.isNotBlank() && CommentDrafts.strip(id) == real)
            if (replyId.isBlank()) {
                return state.copy(records = state.records.filterNot { same(it.id, rootId, realRoot) })
            }
            val replies = LinkedHashMap<String, List<Comment>>()
            state.replies.forEach { (key, list) ->
                val left = if (same(key, rootId, realRoot)) list.filterNot { same(it.id, replyId, realReply) } else list
                if (left.isNotEmpty()) replies[key] = left
            }
            return state.copy(replies = replies)
        }

        /** 把平台 id 记入已删除集合，过滤上游延迟返回的旧行。 */
        fun markDeleted(state: State, ids: List<String>, now: Long): State {
            val deleted = LinkedHashMap(state.deleted)
            ids.filter { it.isNotBlank() }.forEach { deleted[it] = now }
            return state.copy(deleted = deleted)
        }
    }

    // ---------------------------------------------------------------- helpers for tests

    internal fun debugPageSize(): Int = PAGE_SIZE
}
