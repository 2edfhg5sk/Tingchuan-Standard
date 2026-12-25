// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import btm.m.auraplayer.AuraApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

/** Resolves short-lived MV renditions for cloud songs. CDN URLs are never persisted. */
internal object MvResolver {
    private val KUGOU_HASH = Regex("[a-fA-F0-9]{32}")
    private const val MV_UA_DESKTOP = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    private const val MV_UA_KUGOU = "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148"

    private val kgClient: OkHttpClient by lazy {
        CloudHttpClient.api.newBuilder().followRedirects(true).build()
    }

    fun supports(song: Song): Boolean = mvSupports(song)

    /**
     * Lightweight existence probe for list/player badges. Unlike [resolve], it does not fetch
     * video URLs/renditions, so badges can appear after one small metadata request instead of
     * several chained detail/URL requests. Transport failures stay UNKNOWN (retryable) and are
     * never cached as "no MV".
     */
    suspend fun probe(app: AuraApplication, song: Song): MvAvailability = withContext(Dispatchers.IO) {
        val provider = mvProviderOf(song) ?: return@withContext MvAvailability.UNAVAILABLE
        try {
            when (provider) {
                PROVIDER_QQ -> {
                    val mid = song.qqMid()
                    if (mid.isBlank()) MvAvailability.UNAVAILABLE
                    else if (app.qq.mvVid(mid) != null) MvAvailability.AVAILABLE else MvAvailability.UNAVAILABLE
                }
                "netease" -> {
                    if (song.id <= 0L) MvAvailability.UNAVAILABLE
                    else {
                        val detail = neteaseJson(
                            app, "song/detail", mapOf("ids" to song.id.toString()),
                            "/api/v3/song/detail", mapOf("c" to "[{\"id\":${song.id}}]"),
                        )
                        if (parseNeteaseSongMvId(detail) != null) MvAvailability.AVAILABLE else MvAvailability.UNAVAILABLE
                    }
                }
                KW -> {
                    val rid = catalogTail(song, KW)
                    if (!kuwoPattern.matches(rid) || rid.all { it == '0' }) MvAvailability.UNAVAILABLE
                    else if (KuwoClient.mvUrlStrict(rid) != null) MvAvailability.AVAILABLE else MvAvailability.UNAVAILABLE
                }
                BD -> {
                    val id = catalogTail(song, BD)
                    if (!bodianPattern.matches(id) || id.all { it == '0' }) MvAvailability.UNAVAILABLE
                    else {
                        val data = BodianClient.mvInfoStrict(app, id)
                        if (data != null && parseBodianMvInfo(data, id) != null) MvAvailability.AVAILABLE else MvAvailability.UNAVAILABLE
                    }
                }
                KG, KG_APP -> {
                    val hash = kugouAudioHash(song) ?: return@withContext MvAvailability.UNAVAILABLE
                    val info = kugouGetJson("https://m.kugou.com/app/i/getSongInfo.php?cmd=playInfo&hash=$hash")
                        ?: return@withContext MvAvailability.UNKNOWN
                    if (parseKugouMvHash(info) != null) MvAvailability.AVAILABLE else MvAvailability.UNAVAILABLE
                }
                QS -> {
                    val id = catalogTail(song, QS)
                    if (!Regex("[0-9]{10,22}").matches(id)) MvAvailability.UNAVAILABLE
                    else {
                        val page = CatalogClient.sodaTrackPage(id)
                        if (parseSodaMvInfo(page, id, song.title, song.artist, song.artwork, song.duration) != null)
                            MvAvailability.AVAILABLE else MvAvailability.UNAVAILABLE
                    }
                }
                else -> MvAvailability.UNAVAILABLE
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            MvAvailability.UNKNOWN
        }
    }

    /**
     * Resolves an MV directly from its platform MV id (as returned by MV search), without a backing
     * [Song]. QQ takes the vid, NetEase the numeric mv id, Kuwo the MV vid and Kugou either a 32-hex
     * MvHash or a numeric kmr video id. Qishui/Bodian have no MV search and stay unsupported.
     * Silent callers pass [record] = false.
     */
    suspend fun resolveById(
        app: AuraApplication,
        provider: String,
        mvId: String,
        title: String = "",
        artist: String = "",
        cover: String = "",
        durationMs: Long = 0L,
        preferred: String = "auto",
        record: Boolean = true,
    ): MvResult =
        withContext(Dispatchers.IO) {
            val id = mvId.trim()
            if (id.isBlank()) return@withContext MvResult.Unsupported
            val result = try {
                when (provider) {
                    PROVIDER_QQ -> resolveQqById(app, id, title, artist, cover, durationMs)
                    "netease" -> resolveNeteaseById(app, id, title, artist, cover, durationMs, preferred)
                    KW -> resolveKuwoById(id, title, artist, cover, durationMs)
                    KG, KG_APP -> resolveKugouById(app, id, title, artist, cover, durationMs, provider)
                    else -> MvResult.Unsupported
                }
            } catch (e: CloudApiException) {
                MvResult.Failed(e.message ?: "HTTP ${e.status}")
            } catch (e: IOException) {
                MvResult.Failed(e.message ?: "IO")
            } catch (e: Exception) {
                MvResult.Failed(e.javaClass.simpleName)
            }
            if (record && result is MvResult.Ready) AppJournal.record(AppEvent.PLAY_MV, provider)
            result
        }

    private suspend fun resolveQqById(
        app: AuraApplication, vid: String, title: String, artist: String, cover: String, durationMs: Long,
    ): MvResult {
        val qualities = app.qq.mvQualitiesByVid(vid)
        if (qualities.isEmpty()) return MvResult.Unsupported
        return MvResult.Ready(MusicVideo(
            provider = PROVIDER_QQ, id = vid, title = title, artist = artist, cover = cover,
            durationMs = durationMs, qualities = qualities,
        ))
    }

    private fun resolveNeteaseById(
        app: AuraApplication, mvId: String, title: String, artist: String, cover: String,
        durationMs: Long, preferred: String,
    ): MvResult {
        if (!mvId.all(Char::isDigit)) return MvResult.Unsupported
        val mvDetail = neteaseJson(
            app, "mv/detail", mapOf("id" to mvId),
            "/api/mv/detail", mapOf("id" to mvId),
        )
        val parsed = parseNeteaseMvDetail(mvDetail)
        val target = mvTargetHeight(preferred)
        val urlJson = runCatching {
            neteaseJson(
                app, "mv/url", mapOf("id" to mvId, "r" to target.toString()),
                "/api/song/enhance/play/mv/url", mapOf("id" to mvId, "r" to target.toString()),
            )
        }.getOrNull()
        val picked = urlJson?.let { parseNeteaseMvUrl(it) }
        if (parsed == null && picked == null) return MvResult.Unsupported
        val qualities = sortMvQualities(listOfNotNull(picked) + (parsed?.qualities ?: emptyList()))
        if (qualities.isEmpty()) return MvResult.Unsupported
        val base = parsed ?: MusicVideo("netease", mvId, title, artist, cover, durationMs)
        return MvResult.Ready(base.copy(
            title = base.title.ifBlank { title },
            artist = base.artist.ifBlank { artist },
            cover = base.cover.ifBlank { cover },
            durationMs = base.durationMs.takeIf { it > 0L } ?: durationMs,
            qualities = qualities,
        ))
    }

    private fun resolveKuwoById(
        vid: String, title: String, artist: String, cover: String, durationMs: Long,
    ): MvResult {
        val url = KuwoClient.mvUrl(vid) ?: return MvResult.Unsupported
        return MvResult.Ready(MusicVideo(
            provider = KW, id = vid, title = title, artist = artist, cover = cover,
            durationMs = durationMs, qualities = listOf(MvQuality("MV", url)),
        ))
    }

    // ---- 酷狗（MV 搜索直接给 MvHash 或数字 MvID）----

    private fun md5Hex(text: String): String =
        java.security.MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { String.format(java.util.Locale.US, "%02x", it) }

    /** Android 签名：MD5(SALT + 排序后的 k=v 直接拼接 + dataStr + SALT)。 */
    private fun kugouSignature(params: Map<String, String>, dataStr: String): String {
        val joined = params.keys.sorted().joinToString("") { "$it=${params[it]}" }
        return md5Hex(btm.m.auraplayer.BuildConfig.KG_SIGN_KEY + joined + dataStr + btm.m.auraplayer.BuildConfig.KG_SIGN_KEY)
    }

    /**
     * Numeric MvID -> video hash through gateway.kugou.com/v1/video (x-router kmr.service.kugou.com),
     * same request shape as Sollin's Kugou plugin. Picks the best available rendition hash.
     */
    private fun kugouVideoHashes(app: AuraApplication, mvId: String): List<Pair<String, Int>> {
        val clienttime = (System.currentTimeMillis() / 1000L).toString()
        val mid = "test_mid_123456"
        val dfid = "-"
        val uuid = md5Hex(dfid + mid)
        val key = md5Hex("1005" + btm.m.auraplayer.BuildConfig.KG_SIGN_KEY + "20489" + clienttime)
        val body = JSONObject().apply {
            put("appid", 1005); put("clientver", 20489); put("clienttime", clienttime)
            put("mid", mid); put("uuid", uuid); put("dfid", dfid); put("token", "")
            put("key", key); put("show_resolution", 1)
            put("data", org.json.JSONArray().put(JSONObject().put("video_id", mvId)))
        }
        val bodyStr = body.toString()
        val signature = kugouSignature(emptyMap(), bodyStr)
        val request = Request.Builder().url("https://gateway.kugou.com/v1/video?signature=$signature")
            .post(bodyStr.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("User-Agent", "Android15-1070-11083-46-0-DiscoveryDRADProtocol-wifi")
            .header("x-router", "kmr.service.kugou.com")
            .header("kg-rc", "1").header("kg-thash", "5d816a0").header("kg-rec", "1")
            .header("kg-rf", btm.m.auraplayer.BuildConfig.KG_RF)
            .header("dfid", dfid).header("mid", mid).header("clienttime", clienttime)
            .header("Cookie", "mid=$mid").build()
        val json = kgClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            runCatching { JSONObject(response.body?.string().orEmpty()) }.getOrNull()
        } ?: return emptyList()
        val detail = json.optJSONArray("data")?.optJSONObject(0) ?: return emptyList()
        val candidates = listOf(
            "fhd_hash" to 1080, "hd_hash" to 720, "qhd_hash" to 720, "sd_hash" to 480,
            "ld_hash" to 240, "hash" to 720,
        )
        return candidates.mapNotNull { (field, height) ->
            detail.optString(field).trim().takeIf { it.length >= 16 && it != "null" && it.any { c -> c != '0' } }
                ?.let { it to height }
        }.distinctBy { it.first }
    }

    private fun resolveKugouById(
        app: AuraApplication, mvId: String, title: String, artist: String, cover: String, durationMs: Long, provider: String = KG,
    ): MvResult {
        val hashes: List<Pair<String, Int>> = if (KUGOU_HASH.matches(mvId)) {
            listOf(mvId to 0)
        } else {
            if (!mvId.all(Char::isDigit)) return MvResult.Unsupported
            kugouVideoHashes(app, mvId)
        }
        if (hashes.isEmpty()) return MvResult.Unsupported
        var lastFailed = false
        for ((hash, _) in hashes) {
            val json = kugouGetJson("https://m.kugou.com/app/i/mv.php?cmd=100&hash=$hash&ismp3=1&ext=mp4")
            if (json == null) { lastFailed = true; continue }
            val video = parseKugouMv(json) ?: continue
            return MvResult.Ready(video.copy(
                provider = provider, id = mvId,
                title = video.title.ifBlank { title },
                artist = video.artist.ifBlank { artist },
                cover = video.cover.ifBlank { cover },
                durationMs = video.durationMs.takeIf { it > 0L } ?: durationMs,
            ))
        }
        return if (lastFailed) MvResult.Failed("kugou_mv") else MvResult.Unsupported
    }

    /**
     * Returns [MvResult.Unsupported] when the platform is not supported or the song has no MV,
     * [MvResult.Failed] on transport/service errors and [MvResult.Ready] with sorted qualities.
     * Silent availability probes pass [record] = false so they never count as an MV playback.
     */
    suspend fun resolve(
        app: AuraApplication,
        song: Song,
        preferred: String = "auto",
        record: Boolean = true,
    ): MvResult =
        withContext(Dispatchers.IO) {
            val provider = mvProviderOf(song) ?: return@withContext MvResult.Unsupported
            val result = try {
                when (provider) {
                    PROVIDER_QQ -> resolveQq(app, song)
                    "netease" -> resolveNetease(app, song, preferred)
                    KW -> resolveKuwo(song)
                    BD -> resolveBodian(app, song)
                    KG, KG_APP -> resolveKugou(song)
                    QS -> resolveQishui(app, song)
                    else -> MvResult.Unsupported
                }
            } catch (e: CloudApiException) {
                MvResult.Failed(e.message ?: "HTTP ${e.status}")
            } catch (e: IOException) {
                MvResult.Failed(e.message ?: "IO")
            } catch (e: Exception) {
                MvResult.Failed(e.javaClass.simpleName)
            }
            if (record && result is MvResult.Ready) AppJournal.record(AppEvent.PLAY_MV, provider)
            result
        }

    // ---- QQ ----

    private suspend fun resolveQq(app: AuraApplication, song: Song): MvResult {
        val mid = song.qqMid()
        if (mid.isBlank()) return MvResult.Unsupported
        val qualities = app.qq.mvQualities(mid)
        if (qualities.isEmpty()) return MvResult.Unsupported
        return MvResult.Ready(MusicVideo(
            provider = PROVIDER_QQ,
            id = mid,
            title = song.title,
            artist = song.artist,
            cover = song.artwork,
            durationMs = song.duration,
            qualities = qualities,
        ))
    }

    // ---- 网易云 ----

    private fun mvTargetHeight(preferred: String): Int =
        preferred.trim().removeSuffix("P").removeSuffix("p").toIntOrNull()?.takeIf { it > 0 } ?: 1080

    /** Prefers the official encrypted client route, falling back to the public plain API on failure. */
    private fun neteaseJson(
        app: AuraApplication,
        path: String,
        values: Map<String, String>,
        plainPath: String,
        plainQuery: Map<String, String>,
    ): JSONObject {
        val primary = runCatching { app.api.requestBlocking(path, values, authenticated = true) }
        primary.getOrNull()?.let { return it }
        return neteasePlainGet(plainPath, plainQuery)
    }

    private fun neteasePlainGet(path: String, query: Map<String, String>): JSONObject {
        val url = ("https://music.163.com" + path).toHttpUrl().newBuilder()
            .apply { query.forEach { addQueryParameter(it.key, it.value) } }.build()
        val request = Request.Builder().url(url).get()
            .header("Referer", "https://music.163.com/")
            .header("User-Agent", MV_UA_DESKTOP)
            .header("Accept", "application/json")
            .build()
        CloudHttpClient.api.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw CloudApiException(response.code, "HTTP ${response.code}")
            val json = runCatching { JSONObject(response.body?.string().orEmpty()) }
                .getOrElse { throw IOException("INVALID_RESPONSE") }
            val code = json.optInt("code", 200)
            if (code != 200) throw CloudApiException(code, json.optString("message", "API $code"))
            return json
        }
    }

    private fun resolveNetease(app: AuraApplication, song: Song, preferred: String): MvResult {
        if (song.id <= 0L) return MvResult.Unsupported
        val detail = neteaseJson(
            app, "song/detail", mapOf("ids" to song.id.toString()),
            "/api/v3/song/detail", mapOf("c" to "[{\"id\":${song.id}}]"),
        )
        val mvId = parseNeteaseSongMvId(detail) ?: return MvResult.Unsupported
        val mvDetail = neteaseJson(
            app, "mv/detail", mapOf("id" to mvId),
            "/api/mv/detail", mapOf("id" to mvId),
        )
        val video = parseNeteaseMvDetail(mvDetail) ?: return MvResult.Unsupported
        val target = mvTargetHeight(preferred)
        val urlJson = runCatching {
            neteaseJson(
                app, "mv/url", mapOf("id" to mvId, "r" to target.toString()),
                "/api/song/enhance/play/mv/url", mapOf("id" to mvId, "r" to target.toString()),
            )
        }.getOrNull()
        val picked = urlJson?.let { parseNeteaseMvUrl(it) }
        val qualities = sortMvQualities(listOfNotNull(picked) + video.qualities)
        if (qualities.isEmpty()) return MvResult.Unsupported
        return MvResult.Ready(video.copy(
            title = video.title.ifBlank { song.title },
            artist = video.artist.ifBlank { song.artist },
            qualities = qualities,
        ))
    }

    // ---- 酷我 ----

    private fun resolveKuwo(song: Song): MvResult {
        val rid = catalogTail(song, KW)
        if (!kuwoPattern.matches(rid) || rid.all { it == '0' }) return MvResult.Unsupported
        val url = KuwoClient.mvUrl(rid) ?: return MvResult.Unsupported
        return MvResult.Ready(MusicVideo(
            provider = KW,
            id = rid,
            title = song.title,
            artist = song.artist,
            cover = song.artwork,
            durationMs = song.duration,
            qualities = listOf(MvQuality("MV", url)),
        ))
    }

    // ---- 汽水 ----

    private fun resolveQishui(app: AuraApplication, song: Song): MvResult {
        val id = catalogTail(song, QS)
        if (!Regex("[0-9]{10,22}").matches(id)) return MvResult.Unsupported
        val page = CatalogClient.sodaTrackPage(id)
        val video = parseSodaMvInfo(page, id, song.title, song.artist, song.artwork, song.duration)
            ?: return MvResult.Unsupported
        return MvResult.Ready(video)
    }

    // ---- 波点 ----

    private fun resolveBodian(app: AuraApplication, song: Song): MvResult {
        val id = catalogTail(song, BD)
        if (!bodianPattern.matches(id) || id.all { it == '0' }) return MvResult.Unsupported
        val data = BodianClient.mvInfo(app, id) ?: return MvResult.Unsupported
        val video = parseBodianMvInfo(data, id) ?: return MvResult.Unsupported
        return MvResult.Ready(video.copy(title = video.title.ifBlank { song.title }))
    }

    // ---- 酷狗 ----

    private fun kugouAudioHash(song: Song): String? {
        val prefix = if (song.provider == KG_APP) "aura://catalog/kugou_music/" else "aura://catalog/kugou/"
        val keyPrefix = if (song.provider == KG_APP) "cloud:kugou_music:" else "cloud:kugou:"
        val rest = song.uri.removePrefix(prefix).substringBefore('?')
        val parts = rest.split('/')
        parts.getOrNull(1)?.trim()?.takeIf { KUGOU_HASH.matches(it) }?.let { return it }
        song.key.removePrefix(keyPrefix).trim().takeIf { KUGOU_HASH.matches(it) }?.let { return it }
        return null
    }

    private fun kugouGetJson(url: String): JSONObject? {
        val request = Request.Builder().url(url).get()
            .header("User-Agent", MV_UA_KUGOU)
            .header("Accept", "application/json")
            .build()
        kgClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            return runCatching { JSONObject(response.body?.string().orEmpty()) }.getOrNull()
        }
    }

    private fun resolveKugou(song: Song): MvResult {
        val hash = kugouAudioHash(song) ?: return MvResult.Unsupported
        val info = kugouGetJson("https://m.kugou.com/app/i/getSongInfo.php?cmd=playInfo&hash=$hash")
            ?: return MvResult.Failed("kugou_info")
        val mvHash = parseKugouMvHash(info) ?: return MvResult.Unsupported
        val mvJson = kugouGetJson("https://m.kugou.com/app/i/mv.php?cmd=100&hash=$mvHash&ismp3=1&ext=mp4")
            ?: return MvResult.Failed("kugou_mv")
        val video = parseKugouMv(mvJson) ?: return MvResult.Unsupported
        return MvResult.Ready(video.copy(
            provider = if (song.provider == KG_APP) KG_APP else KG,
            title = video.title.ifBlank { song.title },
            artist = video.artist.ifBlank { song.artist },
        ))
    }

    private fun catalogTail(song: Song, provider: String): String =
        song.uri.removePrefix("aura://catalog/$provider/").trim('/')
            .substringBefore('?').substringBefore('/').trim()
}
