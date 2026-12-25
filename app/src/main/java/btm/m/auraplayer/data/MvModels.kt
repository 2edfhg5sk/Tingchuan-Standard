// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/** One playable resolution/rendition of an MV. URLs are short-lived and never persisted. */
internal data class MvQuality(
    val label: String,
    val url: String,
    val height: Int = 0,
    val bitrate: Int = 0,
)

internal data class MusicVideo(
    val provider: String,
    val id: String,
    val title: String,
    val artist: String = "",
    val cover: String = "",
    val durationMs: Long = 0L,
    val qualities: List<MvQuality> = emptyList(),
)

/** In-memory MV page state kept across activity recreation (rotation); never persisted. */
internal data class MvSessionSnapshot(
    val routeKey: String,
    val video: MusicVideo,
    val selectedQuality: String? = null,
    val positionMs: Long = 0L,
    val wasPlaying: Boolean = true,
)

internal sealed class MvResult {
    data class Ready(val video: MusicVideo) : MvResult()
    data class Failed(val reason: String) : MvResult()
    data object Unsupported : MvResult()
}

private const val MV_UA_DESKTOP = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
private const val MV_UA_KUGOU = "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148"
private const val MV_UA_DART = "Dart/3.3 (dart:io)"

/** Canonical provider id for MV lookup; blank legacy provider means NetEase. */
internal fun mvProviderOf(song: Song): String? {
    if (!song.cloud) return null
    val provider = song.provider
    return when {
        provider == PROVIDER_QQ -> PROVIDER_QQ
        provider.isEmpty() || provider == "netease" -> "netease"
        provider == KG || provider == KG_APP || provider == KW || provider == BD || provider == QS -> provider
        else -> null
    }
}

internal fun mvSupports(song: Song): Boolean = mvProviderOf(song) != null

/** Headers required by platform CDN anti-leech checks. Video streams never carry cookies. */
internal fun mvPlaybackHeaders(provider: String): Map<String, String> = when (provider) {
    PROVIDER_QQ -> mapOf("Referer" to "https://y.qq.com/", "User-Agent" to MV_UA_DESKTOP)
    "netease" -> mapOf("Referer" to "https://music.163.com/", "User-Agent" to MV_UA_DESKTOP)
    KW -> mapOf("Referer" to "https://www.kuwo.cn/", "User-Agent" to MV_UA_DESKTOP)
    BD -> mapOf("Referer" to "https://www.kuwo.cn/", "User-Agent" to MV_UA_DART)
    KG, KG_APP -> mapOf("Referer" to "https://www.kugou.com/", "User-Agent" to MV_UA_KUGOU)
    else -> emptyMap()
}

/**
 * Accepts only real media URLs from known platform hosts. Cleartext is kept solely for Kugou's MV CDN
 * (its TLS endpoint is unreachable); other known platform hosts are upgraded to HTTPS.
 */
internal fun normalizeMvUrl(raw: String): String? {
    val url = raw.trim().toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    val host = url.host.lowercase()
    if (!host.contains('.') || host.endsWith(".local") || host.none(Char::isLetter)) return null
    if (url.isHttps) return if (url.port == 443) url.toString() else null
    if (url.port != 80) return null
    return when {
        host.endsWith(".kugou.com") -> url.toString()
        host.endsWith(".kuwo.cn") || host.endsWith(".qq.com") || host.endsWith(".126.net") ||
            host.endsWith(".douyinvod.com") || host.endsWith(".bytecdn.cn") || host.endsWith(".douyin.com") ->
            url.newBuilder().scheme("https").port(443).build().toString()
        else -> null
    }
}

private fun coverHttps(raw: String): String {
    val text = raw.trim()
    if (text.isBlank() || text == "null") return ""
    return if (text.startsWith("http://")) "https://" + text.removePrefix("http://") else text
}

private fun JSONObject.longOf(vararg keys: String): Long = keys.firstNotNullOfOrNull { key ->
    when (val raw = opt(key)) {
        is Number -> raw.toLong()
        is String -> raw.trim().toLongOrNull() ?: raw.trim().toDoubleOrNull()?.toLong()
        else -> null
    }
}?.takeIf { it > 0L } ?: 0L

internal fun sortMvQualities(qualities: List<MvQuality>): List<MvQuality> =
    qualities.distinctBy { it.url }
        .sortedWith(compareByDescending<MvQuality> { it.height }.thenByDescending { it.bitrate })

/** "auto" picks the best rendition; a numeric preference falls back to the closest lower height. */
internal fun pickMvQuality(qualities: List<MvQuality>, preferred: String): MvQuality? {
    if (qualities.isEmpty()) return null
    val target = preferred.trim().removeSuffix("P").removeSuffix("p").toIntOrNull()
    if (target == null || target <= 0) return qualities.first()
    return qualities.firstOrNull { it.height == target }
        ?: qualities.filter { it.height in 1..target }.maxByOrNull { it.height }
        ?: qualities.first()
}

/** Next lower rendition to retry after a playback error; null when the current one is already the lowest. */
internal fun nextLowerMvQuality(video: MusicVideo, activeUrl: String): MvQuality? {
    val index = video.qualities.indexOfFirst { it.url == activeUrl }
    if (index < 0) return null
    return video.qualities.getOrNull(index + 1)
}

// ---- QQ 音乐 ----

private fun qqMvLabel(filetype: Int): Pair<String, Int>? = when (filetype) {
    10 -> "360P" to 360
    20 -> "480P" to 480
    30 -> "720P" to 720
    40 -> "1080P" to 1080
    else -> null
}

/** Reads track_info.mv.vid from music.pf_song_detail_svr/get_song_detail_yqq. */
internal fun parseQqMvVid(json: JSONObject): String? {
    val mv = json.optJSONObject("songinfo")?.optJSONObject("data")
        ?.optJSONObject("track_info")?.optJSONObject("mv") ?: return null
    val vid = mv.optString("vid").trim()
    return vid.takeIf { it.isNotBlank() && it != "null" }
}

/** Reads req_0.data[vid].mp4[] from gosrf.Stream.MvUrlProxy/GetMvUrls. */
internal fun parseQqMvQualities(json: JSONObject, vid: String): List<MvQuality> {
    val data = json.optJSONObject("req_0")?.optJSONObject("data") ?: return emptyList()
    val entry = data.optJSONObject(vid) ?: data.optJSONObject("mvUrlData")?.optJSONObject(vid) ?: return emptyList()
    val mp4 = entry.optJSONArray("mp4") ?: return emptyList()
    val out = ArrayList<MvQuality>(mp4.length())
    for (i in 0 until mp4.length()) {
        val item = mp4.optJSONObject(i) ?: continue
        val label = qqMvLabel(item.longOf("filetype").toInt()) ?: continue
        if (item.longOf("fileSize", "filesize") <= 0L) continue
        val candidates = buildList {
            item.optJSONArray("freeflow_url")?.let { arr ->
                for (j in 0 until arr.length()) arr.optString(j).takeIf { it.isNotBlank() }?.let(::add)
            }
            // Some responses only carry full links in url[]; host-only prefixes are ignored.
            item.optJSONArray("url")?.let { arr ->
                for (j in 0 until arr.length()) arr.optString(j).takeIf { it.endsWith(".mp4", ignoreCase = true) }?.let(::add)
            }
        }
        val url = candidates.firstNotNullOfOrNull { normalizeMvUrl(it) } ?: continue
        out += MvQuality(label.first, url, label.second, 0)
    }
    return sortMvQualities(out)
}

// ---- 网易云 ----

/** Reads songs[0].mv (numeric MV id) from /api/v3/song/detail. */
internal fun parseNeteaseSongMvId(json: JSONObject): String? {
    val songs = json.optJSONArray("songs") ?: return null
    val first = songs.optJSONObject(0) ?: return null
    if (!first.has("mv") || first.isNull("mv")) return null
    val id = when (val raw = first.opt("mv")) {
        is Number -> raw.toLong()
        is String -> raw.trim().toLongOrNull()
        else -> null
    } ?: return null
    return id.takeIf { it > 0L }?.toString()
}

/** Reads /api/mv/detail: data{name, artistName, cover, duration, brs{240,480,720,1080}}. */
internal fun parseNeteaseMvDetail(json: JSONObject): MusicVideo? {
    val data = json.optJSONObject("data") ?: return null
    val id = data.optString("id").trim().takeIf { it.isNotBlank() && it != "null" } ?: return null
    val title = data.optString("name").trim().takeIf { it.isNotBlank() && it != "null" } ?: return null
    val brs = data.optJSONObject("brs")
    val qualities = if (brs == null) emptyList() else brs.keys().asSequence().mapNotNull { key ->
        val height = key.toIntOrNull() ?: return@mapNotNull null
        val url = normalizeMvUrl(brs.optString(key)) ?: return@mapNotNull null
        MvQuality("${height}P", url, height, 0)
    }.toList()
    val artist = data.optString("artistName").trim().let { if (it == "null") "" else it }
    return MusicVideo(
        provider = "netease",
        id = id,
        title = title,
        artist = artist,
        cover = coverHttps(data.optString("cover")),
        durationMs = data.optLong("duration", 0L).coerceAtLeast(0L),
        qualities = sortMvQualities(qualities),
    )
}

/** Reads /api/song/enhance/play/mv/url: data{url, r}. */
internal fun parseNeteaseMvUrl(json: JSONObject): MvQuality? {
    val data = json.optJSONObject("data") ?: return null
    val url = normalizeMvUrl(data.optString("url")) ?: return null
    val height = data.optInt("r", 0)
    return MvQuality(if (height > 0) "${height}P" else "MV", url, height, 0)
}

// ---- 酷我 ----

/**
 * Kuwo convert_url3?format=mp4 responds with {"code":200,"url":...} or a plain-text URL.
 * Tracks without an MV return an mp3 link, which is rejected here.
 */
internal fun parseKuwoMvUrl(body: String): String? {
    val text = body.trim()
    if (text.isEmpty() || text.startsWith("<")) return null
    val raw = if (text.startsWith("{")) {
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
        if (json.optInt("code", 200) != 200) return null
        json.optString("url").ifBlank { json.optString("data") }
    } else text
    val url = normalizeMvUrl(raw) ?: return null
    val path = url.substringBefore('?').substringBefore('#')
    return url.takeIf { path.endsWith(".mp4", ignoreCase = true) }
}

// ---- 波点 ----

/** Reads service/mv/info: {data:{mv:{name, coverUrl, highUrl, lowUrl, mvDuration, highBitrate, lowBitrate}}}. */
internal fun parseBodianMvInfo(json: JSONObject, musicId: String): MusicVideo? {
    val mv = json.optJSONObject("data")?.optJSONObject("mv") ?: json.optJSONObject("mv") ?: return null
    val title = mv.optString("name").trim().takeIf { it.isNotBlank() && it != "null" } ?: return null
    val high = normalizeMvUrl(mv.optString("highUrl"))
    val low = normalizeMvUrl(mv.optString("lowUrl"))
    val qualities = buildList {
        high?.let { add(MvQuality("高清", it, 720, mv.optInt("highBitrate", 0))) }
        low?.let { if (it != high) add(MvQuality("流畅", it, 480, mv.optInt("lowBitrate", 0))) }
    }
    if (qualities.isEmpty()) return null
    val id = mv.optString("mid").trim().takeIf { it.isNotBlank() && it != "null" } ?: musicId
    return MusicVideo(
        provider = BD,
        id = id,
        title = title,
        cover = coverHttps(mv.optString("coverUrl")),
        durationMs = mv.optLong("mvDuration", 0L).coerceAtLeast(0L) * 1000L,
        qualities = sortMvQualities(qualities),
    )
}

// ---- 汽水 ----

/** Reads a Qishui public track page for optional video_model data (when the platform exposes it). */
internal fun parseSodaMvInfo(
    page: JSONObject,
    musicId: String,
    title: String = "",
    artist: String = "",
    cover: String = "",
    durationMs: Long = 0L,
): MusicVideo? {
    fun pickUrl(obj: JSONObject?): String? {
        if (obj == null) return null
        for (key in listOf("main_url", "mainUrl", "url", "play_url", "playUrl", "video_url")) {
            val raw = obj.optString(key).trim()
            if (raw.isNotBlank() && raw != "null") normalizeMvUrl(raw)?.let { return it }
        }
        for (key in listOf("video_list", "videoList", "videos", "url_list", "urlList")) {
            val arr = obj.optJSONArray(key)
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val hit = arr.optJSONObject(i)?.let { pickUrl(it) } ?: arr.optString(i).let { normalizeMvUrl(it) }
                    if (hit != null) return hit
                }
            }
        }
        obj.optJSONObject("play_addr")?.let { play ->
            play.optJSONArray("url_list")?.let { arr ->
                for (i in 0 until arr.length()) normalizeMvUrl(arr.optString(i))?.let { return it }
            }
        }
        return null
    }
    fun findModels(obj: JSONObject?): List<JSONObject> {
        if (obj == null) return emptyList()
        val out = ArrayList<JSONObject>()
        for (key in listOf("video_model", "videoModel", "mv_info", "mvInfo", "mv")) {
            obj.optJSONObject(key)?.let { out.add(it) }
        }
        return out
    }
    val audio = page.optJSONObject("audioWithLyricsOption")
    val models = (findModels(page) + findModels(audio) + findModels(page.optJSONObject("trackInfo"))).distinct()
    for (model in models) {
        val url = pickUrl(model) ?: model.optJSONArray("video_list")?.let { arr ->
            (0 until arr.length()).firstNotNullOfOrNull { i -> pickUrl(arr.optJSONObject(i)) }
        } ?: continue
        val id = model.optString("vid").ifBlank { model.optString("video_id").ifBlank { model.optString("id").ifBlank { musicId } } }
        val duration = model.optLong("duration", 0L).takeIf { it > 0L } ?: durationMs
        return MusicVideo(
            provider = QS, id = id.ifBlank { musicId },
            title = model.optString("title").ifBlank { title },
            artist = model.optString("artist").ifBlank { artist },
            cover = model.optString("cover").ifBlank { cover }.let { coverHttps(it) },
            durationMs = duration,
            qualities = listOf(MvQuality("MV", url)),
        )
    }
    return null
}

// ---- 酷狗 ----

/** Reads mvhash from m.kugou.com/app/i/getSongInfo.php?cmd=playInfo. */
internal fun parseKugouMvHash(json: JSONObject): String? =
    json.optString("mvhash").trim().takeIf { it.length >= 16 && it != "null" && it.any { ch -> ch != '0' } }

/** Reads m.kugou.com/app/i/mv.php?cmd=100 response mvdata{sq, rq, le}. */
internal fun parseKugouMv(json: JSONObject): MusicVideo? {
    val mvdata = json.optJSONObject("mvdata") ?: return null
    val specs = listOf("sq" to ("SQ" to 1080), "rq" to ("HQ" to 720), "le" to ("标准" to 480))
    val qualities = specs.mapNotNull { (key, label) ->
        val entry = mvdata.optJSONObject(key) ?: return@mapNotNull null
        if (entry.longOf("filesize") <= 0L) return@mapNotNull null
        val candidates = buildList {
            entry.optString("downurl").takeIf { it.isNotBlank() }?.let(::add)
            entry.optJSONArray("backupdownurl")?.let { arr ->
                for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let(::add)
            }
        }
        val url = candidates.firstNotNullOfOrNull { normalizeMvUrl(it) } ?: return@mapNotNull null
        MvQuality(label.first, url, label.second, entry.optInt("bitrate", 0))
    }
    if (qualities.isEmpty()) return null
    val title = json.optString("songname").trim().let { if (it == "null") "" else it }
    val artist = json.optString("singer").trim().let { if (it == "null") "" else it }
    return MusicVideo(
        provider = KG,
        id = json.optString("id").trim().takeIf { it.isNotBlank() && it != "null" } ?: "kugou",
        title = title,
        artist = artist,
        cover = coverHttps(json.optString("mvicon").replace("{size}", "480")),
        durationMs = json.optLong("timelength", 0L).coerceAtLeast(0L),
        qualities = sortMvQualities(qualities),
    )
}

// ---- MV 搜索结果解析 ----

private fun mvText(raw: String): String = raw.trim().let { if (it == "null") "" else it }

/**
 * Loose JSON used by Kuwo's legacy search endpoints: single-quoted keys/strings with unquoted values.
 * The response is already a JS-like object; a straight quote swap is enough for the fields we read.
 */
internal fun parseLooseKuwoJson(body: String): JSONObject? {
    val text = body.trim()
    if (text.isEmpty()) return null
    runCatching { return JSONObject(text) }.getOrNull()?.let { return it }
    val swapped = text.replace('\'', '"')
    return runCatching { JSONObject(swapped) }.getOrNull()
}

/** Reads result.mvs[] / mvCount from NetEase /api/cloudsearch/pc?type=1004. */
internal fun parseNeteaseMvSearch(json: JSONObject): Pair<List<MusicSearchHit>, Int> {
    val result = json.optJSONObject("result") ?: json.optJSONObject("data") ?: return emptyList<MusicSearchHit>() to 0
    val rows = result.optJSONArray("mvs") ?: return emptyList<MusicSearchHit>() to 0
    val hits = ArrayList<MusicSearchHit>(rows.length())
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        val id = row.longOf("id", "mvId")
        if (id <= 0L) continue
        val title = mvHtmlText(row.optString("name")).ifBlank { mvHtmlText(row.optString("title")) }.ifBlank { continue }
        var artist = mvHtmlText(row.optString("artistName"))
        if (artist.isBlank()) {
            val artists = row.optJSONArray("artists")
            if (artists != null) {
                artist = (0 until artists.length()).mapNotNull { j ->
                    artists.optJSONObject(j)?.let { mvHtmlText(it.optString("name")) }?.takeIf { it.isNotBlank() }
                }.joinToString(" / ")
            }
        }
        hits += MusicSearchHit(
            id = id, kind = SearchCategory.MV, title = title, subtitle = artist,
            artwork = coverHttps(row.optString("cover")), cloud = true,
            mvId = id.toString(), mvProvider = "netease",
            mvDurationMs = row.longOf("duration", "mvDuration"),
        )
    }
    val total = result.optInt("mvCount", result.optInt("mv_count", hits.size)).takeIf { it >= 0 } ?: hits.size
    return hits to total
}

/** Strips <em> highlights QQ search wraps around matched words. */
private fun stripEm(raw: String): String = raw.replace(Regex("</?em>", RegexOption.IGNORE_CASE), "").trim()

/** Decodes the small HTML entity set and markup wrapped around search result text. */
private fun mvHtmlText(raw: String): String = raw
    .replace(Regex("</?[a-zA-Z][^>]*>"), "")
    .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
    .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
    .trim()

/** Reads req.data.body.item_mv[] (or mv[]) / meta.estimate_sum from QQ music.search.searchCgiService/DoSearchForQQMusicMobile search_type=4. */
internal fun parseQqMvSearch(root: JSONObject): Pair<List<MusicSearchHit>, Int> {
    val req = root.optJSONObject("req")
    if (root.optInt("code", 0) != 0 || req == null || req.optInt("code", 0) != 0) return emptyList<MusicSearchHit>() to 0
    val data = req.optJSONObject("data") ?: return emptyList<MusicSearchHit>() to 0
    val body = data.optJSONObject("body") ?: JSONObject()
    val meta = data.optJSONObject("meta") ?: JSONObject()
    val rows = body.optJSONArray("item_mv") ?: body.optJSONArray("mv") ?: return emptyList<MusicSearchHit>() to 0
    val hits = ArrayList<MusicSearchHit>(rows.length())
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        val vid = mvText(row.optString("vid")).ifBlank { mvText(row.optString("mv_id")).ifBlank { mvText(row.optString("id")) } }
        if (vid.isBlank() || vid == "0") continue
        val title = mvHtmlText(row.optString("name")).ifBlank { mvHtmlText(row.optString("title")).ifBlank { mvHtmlText(row.optString("mv_name")).ifBlank { mvHtmlText(row.optString("mvname")) } } }.ifBlank { continue }
        var artist = ""
        val singers = row.optJSONArray("singer") ?: row.optJSONArray("singers") ?: row.optJSONArray("singer_list")
        if (singers != null) {
            artist = (0 until singers.length()).mapNotNull { j ->
                val s = singers.optJSONObject(j) ?: return@mapNotNull null
                stripEm(s.optString("name")).ifBlank { stripEm(s.optString("singerName")) }.takeIf { it.isNotBlank() }
            }.joinToString("、")
        }
        if (artist.isBlank()) artist = stripEm(row.optString("singername")).ifBlank { stripEm(row.optString("singer_name")) }
        val cover = mvText(row.optString("pic")).ifBlank { mvText(row.optString("picurl")).ifBlank { mvText(row.optString("cover_pic")).ifBlank { mvText(row.optString("cover")) } } }
        hits += MusicSearchHit(
            id = vid.toLongOrNull() ?: 0L, kind = SearchCategory.MV, title = title, subtitle = artist,
            artwork = coverHttps(cover), cloud = true,
            mvId = vid, mvProvider = PROVIDER_QQ,
            mvDurationMs = row.longOf("duration", "interval") * 1000L,
        )
    }
    val total = meta.longOf("estimate_sum", "sum").toInt().takeIf { it > 0 }
        ?: body.optInt("mv_num", 0).takeIf { it > 0 } ?: hits.size
    return hits to total
}

/** Builds the absolute cover URL Kugou's MV search returns as either a path fragment or a full URL. */
private fun kugouMvCover(raw: String): String {
    val text = mvText(raw)
    if (text.isBlank()) return ""
    if (text.startsWith("http://") || text.startsWith("https://")) return coverHttps(text.replace("{size}", "400"))
    return "https://imge.kugou.com/mvhdpic/400/" + text.trimStart('/')
}

/**
 * Reads data.lists[] / data.total from complexsearch.kugou.com/v1/search/mv.
 * Prefers MvHash (32 hex, directly playable through m.kugou.com/app/i/mv.php) as the MV id;
 * falls back to MvID for rows whose hash is missing.
 */
internal fun parseKugouMvSearch(json: JSONObject): Pair<List<MusicSearchHit>, Int> {
    if (json.optInt("status", 1) != 1) return emptyList<MusicSearchHit>() to 0
    val data = json.optJSONObject("data") ?: return emptyList<MusicSearchHit>() to 0
    val rows = data.optJSONArray("lists") ?: return emptyList<MusicSearchHit>() to 0
    val hits = ArrayList<MusicSearchHit>(rows.length())
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        val hash = mvText(row.optString("MvHash")).takeIf { Regex("[a-fA-F0-9]{32}").matches(it) }
        val mvId = hash ?: mvText(row.optString("MvID")).ifBlank { mvText(row.optString("videoid")).ifBlank { mvText(row.optString("video_id")).ifBlank { mvText(row.optString("id")) } } }
        if (mvId.isBlank() || mvId == "0") continue
        val title = mvHtmlText(row.optString("MvName")).ifBlank { mvHtmlText(row.optString("mv_name")).ifBlank { mvHtmlText(row.optString("mvname")).ifBlank { mvHtmlText(row.optString("name")).ifBlank { mvHtmlText(row.optString("FileName")) } } } }.ifBlank { continue }
        var artist = mvHtmlText(row.optString("SingerName")).ifBlank { mvHtmlText(row.optString("singername")).ifBlank { mvHtmlText(row.optString("singer_name")).ifBlank { mvHtmlText(row.optString("singer")) } } }
        if (artist.isBlank()) {
            val singers = row.optJSONArray("Singers")
            if (singers != null) artist = (0 until singers.length()).mapNotNull { j ->
                val s = singers.optJSONObject(j) ?: return@mapNotNull null
                mvText(s.optString("SingerName")).ifBlank { mvText(s.optString("singer_name")).ifBlank { mvText(s.optString("name")) } }.takeIf { it.isNotBlank() }
            }.joinToString("、")
        }
        val cover = kugouMvCover(row.optString("Pic").ifBlank { row.optString("pic") }.ifBlank { row.optString("imgurl") }.ifBlank { row.optString("picurl") }.ifBlank { row.optString("cover") })
        hits += MusicSearchHit(
            id = mvText(row.optString("MvID")).toLongOrNull() ?: 0L, kind = SearchCategory.MV, title = title, subtitle = artist,
            artwork = cover, cloud = true, mvId = mvId, mvProvider = KG,
            mvDurationMs = row.longOf("Duration", "duration") * 1000L,
        )
    }
    val total = data.longOf("total", "mv_total").toInt().takeIf { it > 0 } ?: hits.size
    return hits to total
}

/**
 * Reads search.kuwo.cn/r.s?ft=video (single-quoted JSON). Only rows with a real MV vid are kept;
 * MUSICRID is the audio rid and must never be used for MV playback.
 */
internal fun parseKuwoMvSearch(json: JSONObject, basePicPath: String = ""): Pair<List<MusicSearchHit>, Int> {
    val rows = json.optJSONArray("abslist") ?: return emptyList<MusicSearchHit>() to 0
    val basePic = mvText(json.optString("BASEPICPATH")).ifBlank { basePicPath }
    val hits = ArrayList<MusicSearchHit>(rows.length())
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        val vid = mvText(row.optString("vid")).ifBlank { row.optString("videoId") }.ifBlank {
            row.optJSONObject("mvpayinfo")?.optString("vid").orEmpty()
        }
        if (!kuwoPattern.matches(vid) || vid.all { it == '0' }) continue
        val title = mvHtmlText(row.optString("SONGNAME")).ifBlank { mvHtmlText(row.optString("NAME")) }.ifBlank { continue }
        val artist = mvHtmlText(row.optString("ARTIST")).ifBlank { mvHtmlText(row.optString("ARTISTNAME")) }
        var cover = mvText(row.optString("hts_MVPIC"))
        if (cover.isBlank()) {
            val pic = mvText(row.optString("MVPIC"))
            if (pic.isNotBlank()) cover = if (pic.startsWith("http://") || pic.startsWith("https://")) pic
                else basePic.trimEnd('/') + "/" + pic.trimStart('/')
        }
        val durationSec = row.longOf("vid_duration", "DURATION")
        hits += MusicSearchHit(
            id = vid.toLongOrNull() ?: 0L, kind = SearchCategory.MV, title = title, subtitle = artist,
            artwork = coverHttps(cover), cloud = true, mvId = vid, mvProvider = KW,
            mvDurationMs = durationSec * 1000L,
        )
    }
    val total = json.optString("TOTAL").toLongOrNull()?.toInt()?.takeIf { it >= 0 }
        ?: json.optString("HIT").toLongOrNull()?.toInt()?.takeIf { it >= 0 } ?: hits.size
    return hits to total
}

// ---- MV 命中路由 token（纯 Kotlin，跨进程/配置变更可还原，不依赖 android.net.Uri）----

/** Everything needed to play an MV search hit directly by platform id. */
internal data class MvHitRef(
    val provider: String,
    val mvId: String,
    val title: String = "",
    val artist: String = "",
    val cover: String = "",
    val durationMs: Long = 0L,
)

private fun mvPctEncode(raw: String): String {
    val out = StringBuilder(raw.length * 3)
    for (byte in raw.toByteArray(Charsets.UTF_8)) {
        val c = byte.toInt() and 0xFF
        val keep = c in 0x30..0x39 || c in 0x41..0x5A || c in 0x61..0x7A || c == '-'.code || c == '_'.code || c == '.'.code
        if (keep) out.append(c.toChar())
        else {
            out.append('%')
            out.append("0123456789ABCDEF"[c shr 4])
            out.append("0123456789ABCDEF"[c and 15])
        }
    }
    return out.toString()
}

private fun mvPctDecode(text: String): String? {
    val out = java.io.ByteArrayOutputStream(text.length)
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c == '%') {
            if (i + 2 >= text.length) return null
            val hi = Character.digit(text[i + 1], 16)
            val lo = Character.digit(text[i + 2], 16)
            if (hi < 0 || lo < 0) return null
            out.write((hi shl 4) or lo)
            i += 3
        } else {
            val cp = text.codePointAt(i)
            val bytes = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8)
            out.write(bytes, 0, bytes.size)
            i += Character.charCount(cp)
        }
    }
    return String(out.toByteArray(), Charsets.UTF_8)
}

/** Encodes an MV hit as `provider|mvId|title|artist|cover|duration`, each field percent-encoded. */
internal fun mvHitToken(ref: MvHitRef): String = listOf(
    ref.provider, ref.mvId, ref.title, ref.artist, ref.cover, ref.durationMs.toString(),
).joinToString("|") { mvPctEncode(it) }

/** Decodes a token produced by [mvHitToken]; returns null on malformed input or a missing id. */
internal fun parseMvHitToken(token: String): MvHitRef? {
    val parts = token.split('|')
    if (parts.size != 6) return null
    val fields = parts.map { mvPctDecode(it) ?: return null }
    val provider = fields[0].trim()
    val mvId = fields[1].trim()
    if (provider.isBlank() || mvId.isBlank()) return null
    return MvHitRef(
        provider = provider,
        mvId = mvId,
        title = fields[2],
        artist = fields[3],
        cover = fields[4],
        durationMs = fields[5].toLongOrNull() ?: 0L,
    )
}
