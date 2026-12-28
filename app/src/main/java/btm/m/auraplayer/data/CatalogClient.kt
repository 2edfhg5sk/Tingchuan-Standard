package btm.m.auraplayer.data

import android.content.Context
import btm.m.auraplayer.playback.StreamQuality
import btm.m.auraplayer.playback.PlaybackPreferences
import android.net.Uri
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.AuraViewModel
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal const val KG_APP = "kugou_music"

// Resolve the same track without changing its library identity or sharing account data.
internal fun kugouAudioRoute(
    provider: String, conceptEnabled: Boolean,
    concept: () -> String?, regular: () -> String?
): String? {
    if (provider == KG) return concept()
    require(provider == KG_APP)
    if (conceptEnabled) {
        val url = try { concept() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (Thread.currentThread().isInterrupted || e is InterruptedException) throw e
            null
        }
        if (!url.isNullOrBlank()) return url
    }
    return regular()
}

internal fun Song.forKugou(id: String): Song =
    if (id == KG_APP && provider == KG) copy(provider = KG_APP, uri = uri.replaceFirst("aura://catalog/kugou/", "aura://catalog/$KG_APP/")) else this
internal const val KG = "kugou"
internal const val QS = "qishui"
internal val catalogSources = listOf(KG, QS, BD, KW, KG_APP)
internal val nativeSources = listOf("netease", PROVIDER_QQ) + catalogSources

internal fun accountSettingsProvider(target: String): String? =
    nativeSources.firstOrNull { target == "cloud_${it}_account" }

// Keep full remote identifiers: numeric IDs can collide across services.
internal fun catalogUriFromKey(key: String): String? {
    val provider = key.removePrefix("cloud:").substringBefore(':')
    if (provider !in catalogSources || !key.startsWith("cloud:$provider:")) return null
    val raw = key.substringAfter("cloud:$provider:")
    return when (provider) {
        KG, KG_APP -> "aura://catalog/$provider/0/$raw"
        QS -> "aura://catalog/qishui/$raw"
        BD -> "aura://catalog/bodian/$raw"
        else -> "aura://catalog/kuwo/$raw"
    }
}
// Some official responses still carry an HTTP CDN link. Never pass cleartext
// to the player. Upgrade only known platform domains, and retain all URL checks.
internal fun catalogMediaLink(raw: String): String? {
    val parsed = raw.toHttpUrlOrNull() ?: return null
    if (parsed.isHttps) return CatalogClient.safeHttps(raw)?.toString()
    if (parsed.port != 80 || !parsed.host.endsWith(".kuwo.cn")) return null
    return CatalogClient.safeHttps(parsed.newBuilder().scheme("https").port(443).build().toString())?.toString()
}

internal val Song.isCatalog get() = cloud && provider in catalogSources

internal object CatalogClient {
    fun quality(c:Context,id:String) = when (prefs(c).getString("$id.quality", "128")) {
        "320" -> StreamQuality.HIGH
        "flac" -> StreamQuality.LOSSLESS
        else -> StreamQuality.entries.firstOrNull { it.level == prefs(c).getString("$id.quality", null) } ?: StreamQuality.STANDARD
    }
    fun preferencesFor(c: Context, id: String): List<StreamQuality> =
        (qualities + declaredPreferences(c, id)).distinct().sorted()

    fun declaredPreferences(c: Context, id: String): List<StreamQuality> {
        return declaredPreferences(c, setOf(id), FusionScript.playbackPlugins(c))
    }
    fun declaredPreferences(c:Context, providers:Collection<String>, plugins:List<PlaybackInputs.Plugin>):List<StreamQuality> =
        declaredCodes(c,providers,plugins).map(PlaybackSelection::level).distinct().sorted()

    fun declaredCodes(c:Context,providers:Collection<String>,plugins:List<PlaybackInputs.Plugin>):List<MusicQuality> {
        if (plugins.isEmpty()) return emptyList()
        val ids=plugins.mapTo(hashSetOf()) { it.id }
        val platforms=providers.mapNotNullTo(hashSetOf(),FusionScript::sourcePlatform)
        return MusicSourceController.get(c).state().enabledRecords.asSequence().filter { it.id in ids }
            .flatMap { record -> platforms.flatMap(record::qualitiesFor) }
            .distinct().toList()
    }
    val qualities = listOf(StreamQuality.STANDARD, StreamQuality.HIGH, StreamQuality.LOSSLESS)
    fun setQuality(c:Context,id:String,value:StreamQuality) {
        val raw = when (value) { StreamQuality.HIGH -> "320"; StreamQuality.LOSSLESS -> "flac"; else -> value.level }
        prefs(c).edit().putString("$id.quality",raw).apply()
    }
    fun serviceLevels(target: StreamQuality) = when(target) {
        StreamQuality.STANDARD, StreamQuality.HIGHER -> listOf("128")
        StreamQuality.HIGH -> listOf("320", "128")
        else -> listOf("flac","320","128")
    }
    const val SIZE = 24
    const val FEATURED = "7200303561195061287"
    // The public song search answers with unofficial covers when called bare.
    // These are the fields kugou.com's own search page sends; with them the official
    // recordings (and their album ids) come back first.
    internal val kugouSearchParams = listOf(
        "platform" to "WebFilter", "userid" to "-1", "clientver" to "2000", "iscorrection" to "1",
        "privilege_filter" to "0", "filter" to "10", "area_code" to "1", "tag" to "em",
    )
    private val hashPattern = Regex("[a-fA-F0-9]{32}")
    private val sodaPattern = Regex("[0-9]{10,22}")
    private val kugouAlbumPattern = Regex("[0-9]{1,18}")
    private val client by lazy { CloudHttpClient.api.newBuilder().callTimeout(9, TimeUnit.SECONDS).build() }
    fun prefs(c: Context) = c.getSharedPreferences("aura.catalog", Context.MODE_PRIVATE)
    fun endpoint(c: Context, id: String) = prefs(c).getString("$id.base", "").orEmpty()
    fun safeHttps(raw: String) = raw.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.port == 443 && it.host.contains('.') && !it.host.endsWith(".local") && it.host.any(Char::isLetter)
    }
    fun validBase(raw: String) = raw.isBlank() || safeHttps(raw)?.let { it.query == null && it.fragment == null } == true
    private fun get(url: String, vararg args: Pair<String,String>): String {
        val target = url.toHttpUrl().newBuilder().apply { args.forEach { addQueryParameter(it.first,it.second) } }.build()
        return client.newCall(Request.Builder().url(target).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("CATALOG_HTTP_${response.code}")
            val bytes = response.peekBody(4194305L).bytes()
            if (bytes.size > 4194304) throw IOException("CATALOG_SIZE")
            bytes.toString(Charsets.UTF_8)
        }
    }
    private fun JSONObject.field(vararg keys:String) = keys.firstNotNullOfOrNull { k ->
        optString(k).takeUnless { it.isBlank() || it == "null" }?.replace(Regex("<[^>]*>"),"")?.trim()
    }.orEmpty()
    internal fun JSONObject.art(): String {
        val candidates = listOf("Image", "AlbumImage", "sizable_cover", "album_sizable_cover", "album_image", "albumImage",
            "album_img", "albumimg", "img", "pic", "coverURL", "cover", "artwork", "cover_url", "imgurl", "ImgUrl",
            "image", "img_9", "banner_9", "bannerurl", "icon")
        return (candidates.asSequence().map { field(it) } + sequenceOf(optJSONObject("trans_param")?.field("union_cover").orEmpty()))
            .filter { it.isNotBlank() }.map { it.replace("{size}", "400").replaceFirst("http://", "https://") }
            .firstOrNull { safeHttps(it)?.encodedPath?.let { path -> path != "/" && path != "/img/" } == true }.orEmpty()
    }

    // The public share response may split the CDN directory and the image key.
    // Only reconstruct the known cover format; never accept arbitrary hosts or paths.
    internal fun sodaCover(cover: JSONObject?): String? {
        val urls = cover?.optJSONArray("urls") ?: return null
        val uri = cover.optString("uri")
        val candidates = (0 until urls.length()).mapNotNull { safeHttps(urls.optString(it)) }
        candidates.firstOrNull { it.encodedPath !in setOf("/", "/img/") }?.let { return it.toString() }
        if (!uri.matches(Regex("tos-cn-v-[0-9a-zA-Z-]{1,32}/[a-zA-Z0-9_-]{6,120}"))) return null
        val cdn = candidates.firstOrNull { it.encodedPath == "/img/" && it.host in setOf("p3-luna.douyinpic.com", "p6-luna.douyinpic.com") }
            ?: return null
        return "https://${cdn.host}/img/$uri~c5_375x375.jpg"
    }

    private fun conceptRow(item: JSONObject): JSONObject {
        val nested = listOf("album_info", "albuminfo", "audio", "audio_info", "song_info", "base").mapNotNull { item.optJSONObject(it) }
        if (nested.isEmpty()) return item
        val out = JSONObject()
        nested.forEach { group -> group.keys().forEach { k -> if (!out.has(k)) out.put(k, group.opt(k)) } }
        item.keys().forEach { k -> out.put(k, item.opt(k)) }
        return out
    }

    internal fun conceptDuration(row: JSONObject): Long {
        val value = listOf("Duration", "duration", "time_length", "timelength", "HQDuration", "SuperDuration",
            "timelen", "timelength_128", "timelength_320", "timelength_flac", "duration_flac", "duration_320",
            "duration_128", "duration_high").firstNotNullOfOrNull { field ->
            row.optLong(field, 0L).takeIf { it > 0L }
        } ?: return 0L
        return if (value > 10_000) value else value * 1000
    }

    internal fun decode(response: JSONObject, provider: String, offset: Int, limit:Int=SIZE): CloudPage<Song> {
        val data = response.optJSONObject("data") ?: response
        val rows = data.optJSONArray("lists") ?: data.optJSONArray("songs") ?: data.optJSONArray("info")
            ?: data.optJSONArray("tracks") ?: response.optJSONArray("data") ?: throw IOException("CATALOG_FORMAT")
        val songs = (0 until minOf(rows.length(), limit)).mapNotNull { i ->
            val item = rows.optJSONObject(i) ?: return@mapNotNull null
            if (provider == QS) return@mapNotNull sodaSong(item)
            val row = conceptRow(item)
            val hash = row.field("FileHash", "hash", "Hash", "filehash","file_hash","Hash128","hash_128","SQFileHash","HQFileHash","hash_flac").lowercase().takeIf(hashPattern::matches) ?: return@mapNotNull null
            val id = row.field("MixSongID","mixsongid","album_audio_id","AlbumAudioID","add_mixsongid","ID","id").toLongOrNull() ?: 0L
            val file = row.field("filename","FileName","audio_name","audioName").replace(Regex("[.](mp3|flac|m4a|wav|ogg|ape|aac|opus)$", RegexOption.IGNORE_CASE),"")
            val title = row.field("SongName","songname","songName","name","title","song_name","ori_audio_name","song_title","songTitle","audio_title","title_name","oriSongName").ifBlank { file.substringAfter(" - ").ifBlank { return@mapNotNull null } }
            Song(id.takeIf { it > 0 } ?: hash.take(15).toLong(16),title,row.field("SingerName","singername","singerName","artist","singer_name","author_name","authorName","artist_name").ifBlank { file.substringBefore(" - ","") },
                row.field("AlbumName","album_name","albumname","albumName").ifBlank {
                    item.optJSONObject("album_info")?.field("name","album_name").orEmpty()
                }, albumRemoteId = row.field("AlbumID","AlbumId","album_id","albumid"), duration = conceptDuration(row),
                uri = "aura://catalog/kugou/$id/$hash", artwork = row.art(), cloud = true, provider = KG,
                vip = row.optInt("PayType") > 0 || row.optInt("Privilege") > 0 || row.optInt("pay_type") > 0 || row.optInt("privilege") > 0 ||
                    (row.optJSONObject("privilege")?.optInt("privilege") ?: 0) > 0 || (row.optJSONObject("privilege")?.optInt("pay_type") ?: 0) > 0)
        }.distinctBy { it.key }
        val total = data.optInt("total",-1).takeIf { it >= 0 }
        val next = offset + limit
        return CloudPage(songs, next, searchWindowHasMore(rows.length(), next, limit, total), total)
    }
    internal fun sodaSong(t: JSONObject): Song? {
        val id = sequenceOf("track_id", "trackId", "id").map { t.field(it) }
            .firstOrNull { sodaPattern.matches(it) && it.any { digit -> digit != '0' } } ?: return null
        val name = t.field("name","trackName","title").takeUnless { it.isBlank() || it == "-" } ?: return null
        val album = t.optJSONObject("album")
        val cover = sodaCover(album?.optJSONObject("url_cover")) ?: sodaCover(t.optJSONObject("url_cover"))
        val singers = t.optJSONArray("artists") ?: JSONArray()
        val artist = (0 until singers.length()).mapNotNull { singers.optJSONObject(it)?.field("name") }.joinToString(" / ")
        val raw = t.optDouble("duration",0.0)
        val ms = t.optLong("durationMs").takeIf { it > 0 }
            ?: t.optLong("duration_ms").takeIf { it > 0 }
            ?: if ((t.has("trackName") || t.has("track_id") && (raw % 1.0 != 0.0 || t.has("audioWithLyricsOption") || t.has("previewEnd"))) && raw in 0.0..7200.0)
                (raw * 1000).toLong() else raw.toLong()
        return Song(id.toLongOrNull() ?: id.takeLast(15).toLong(),name,artist.ifBlank { t.field("artistName","artist") },
            album?.field("name").orEmpty().ifBlank { t.field("albumName","album_name") },
            albumRemoteId = album?.field("id","album_id").orEmpty().ifBlank { t.field("album_id","albumId") },
            duration = ms.coerceAtLeast(0), uri = "aura://catalog/qishui/$id",
            artwork = cover ?: t.art(), cloud = true, provider = QS,
            vip = t.optBoolean("vip") || t.optJSONObject("label_info")?.optBoolean("only_vip_playable") == true,
            listeningTags = SodaModes.tags(t))
    }
    internal fun pageData(html:String, type:String): JSONObject {
        val text = html.substringAfter("_ROUTER_DATA = ", "").substringBefore("</script>")
        return JSONObject(text).getJSONObject("loaderData").getJSONObject("${type}_page")
    }
    /** Full public track page (used by the lightweight MV availability probe for Qishui). */
    internal fun sodaTrackPage(id: String): JSONObject {
        require(sodaPattern.matches(id))
        return pageData(get("https://music.douyin.com/qishui/share/track", "track_id" to id), "track")
    }
    // The player, lyrics and charts can request the same public track simultaneously.
    // Reuse only full, public tracks in a small, short-lived in-memory window.
    private val publicTracks = object : LinkedHashMap<String,Pair<Long,JSONObject>>(4,.75f,true) {
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,Pair<Long,JSONObject>>?) = size>3
    }
    // A new CDN ticket must not turn the same verified public file into a cache miss.
    // Reject unfamiliar URL formats; never reuse bytes across tracks or renditions.
    internal fun sodaFileKey(id:String, raw:String):String? {
        if (!sodaPattern.matches(id)) return null
        val url=safeHttps(raw)?.takeIf { it.host.endsWith(".douyinvod.com") } ?: return null
        val file=url.pathSegments.lastOrNull { it.isNotEmpty() } ?: return null
        if (!file.matches(Regex("[a-zA-Z0-9_-]{30,100}"))) return null
        val format=url.queryParameter("mime_type") ?: return null
        val bitrate=url.queryParameter("br")?.toIntOrNull()?.takeIf { it>0 } ?: return null
        val variant=listOf(id,file,format,bitrate,url.queryParameter("bt"),url.queryParameter("dy_q"))
        return "soda-public:"+CloudMetadataCache.digest(variant.joinToString("|"))
    }
    private val reading = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.FutureTask<JSONObject>>()
    private fun track(id: String): JSONObject {
        require(sodaPattern.matches(id))
        fun recent():JSONObject? = synchronized(publicTracks) {
            publicTracks[id]?.takeIf { android.os.SystemClock.elapsedRealtime()-it.first in 0..45000L }?.second
        }
        recent()?.let { return it }
        val task = java.util.concurrent.FutureTask { recent() ?: fetchTrack(id).also { info ->
            if (publicAudio(info)!=null) synchronized(publicTracks) {
                publicTracks[id] = android.os.SystemClock.elapsedRealtime() to info
            }
        } }
        val active = reading.putIfAbsent(id, task) ?: task
        try {
            if (active === task) task.run()
            return active.get(10,TimeUnit.SECONDS)
        } finally {
            if (active === task) reading.remove(id,task)
        }
    }
    internal fun forgetPublicTrack(id:String) {
        synchronized(publicTracks) { publicTracks.remove(id) }
    }
    private fun fetchTrack(id: String): JSONObject {
        require(sodaPattern.matches(id))
        return pageData(get("https://music.douyin.com/qishui/share/track", "track_id" to id), "track")
            .getJSONObject("audioWithLyricsOption").also { require(it.optString("track_id") == id) }
    }
    // Public, timed text only. Never reuse the audio URL or the account session for lyrics.
    internal fun publicSodaLines(song: Song): List<btm.m.auraplayer.lyrics.LyricLine> {
        if (!song.cloud || song.provider != QS || !song.uri.startsWith("aura://catalog/qishui/")) return emptyList()
        val id = song.uri.substringBefore('?').substringBefore('#').removePrefix("aura://catalog/qishui/")
        if (!sodaPattern.matches(id)) return emptyList()
        val info = track(id)
        if (info.optInt("status_code",-1) != 0 || !info.optBoolean("hasCopyright")) return emptyList()
        val duration = (info.optDouble("duration",0.0)*1000).toLong()
        if (duration !in 1L..86400000L || song.duration>0 && kotlin.math.abs(song.duration-duration)>2500) return emptyList()
        val rows=info.optJSONObject("lyrics")?.optJSONArray("sentences") ?: return emptyList()
        if (rows.length() !in 1..2000) return emptyList()
        return (0 until rows.length()).mapNotNull { i ->
            val row=rows.optJSONObject(i) ?: return@mapNotNull null
            val start=row.optLong("startMs",-1)
            val end=row.optLong("endMs",-1)
            val text=(row.opt("text") as? String)?.trim().orEmpty()
            if (start !in 0L..duration || end<=start || end>duration+2500L ||
                text.length !in 1..1024 || text.startsWith("http",true) || text.startsWith("<")) null
            else Triple(start.toInt(),end.toInt(),text)
        }.distinctBy { it.first to it.third }.sortedBy { it.first }.map {
            btm.m.auraplayer.lyrics.LyricLine(it.third,null,it.first,it.second,false,null,null,null)
        }
    }
    internal fun publicAudio(info:JSONObject): String? {
        val duration = info.optDouble("duration",0.0)
        if (blocked(info) || !duration.isFinite() || info.optInt("status_code",-1) != 0 || !info.optBoolean("hasCopyright") || info.optBoolean("encrypt",true) ||
            info.optString("group_playable_level") != "free" || duration <= 0 || info.optDouble("previewStart",-1.0) != 0.0 ||
            info.optDouble("previewEnd",0.0) < duration - 0.05) return null
        if (!info.optDouble("previewEnd",0.0).isFinite()) return null
        return safeHttps(info.optString("url"))?.toString()
    }
    private data class Snapshot(val id:String,val time:Long,val songs:List<Song>)
    @Volatile private var snapshot:Snapshot? = null
    // Keep only public recommendations here. Private playlists and history never enter this cache.
    @Volatile private var publicExtras: Snapshot? = null
    @Synchronized internal fun rememberSodaTracks(rows:List<Song>) {
        if (rows.isEmpty()) return
        val now = System.currentTimeMillis()
        val old = publicExtras?.takeIf { now-it.time in 0..900000 }?.songs.orEmpty()
        publicExtras = Snapshot(FEATURED,now,SodaModes.expand(old,rows).takeLast(1500))
    }
    internal fun refreshSodaDirectory() { snapshot=null }
    private fun playlist(id:String):List<Song> {
        require(sodaPattern.matches(id))
        val now = System.currentTimeMillis()
        snapshot?.takeIf { it.id == id && now-it.time in 0..900000 }?.let { return it.songs }
        val full = runCatching { SodaClient.playlistTracks(id) }.getOrNull()
        if (!full.isNullOrEmpty()) {
            snapshot = Snapshot(id, now, full)
            MusicSourceLog.resolve("soda playlist rows=${full.size} paged=true")
            return full
        }
        val p = pageData(get("https://music.douyin.com/qishui/share/playlist", "playlist_id" to id),"playlist")
        val rows = p.getJSONArray("medias")
        val result = (0 until rows.length()).mapNotNull { i ->
            rows.optJSONObject(i)?.optJSONObject("entity")?.optJSONObject("track")?.let(::sodaSong)
        }.distinctBy { it.key }
        val count = p.optJSONObject("playlistInfo")?.optInt("count_tracks") ?: 0
        if (result.isNotEmpty() && result.size >= count) snapshot = Snapshot(id,now,result)
        MusicSourceLog.resolve("soda playlist rows=${result.size} total=$count paged=false")
        return result
    }
    internal fun chartTracks(page: JSONObject): List<Song> {
        val rows = page.optJSONArray("chartTracks") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { index ->
            rows.optJSONObject(index)?.optJSONObject("track")?.let(::sodaSong)
        }.distinctBy { it.key }
    }
    internal fun relatedSodaTracks(page: JSONObject): List<Song> = buildList<Song> {
        for (field in listOf("relatedTracks", "artistTracks", "albumTracks", "chartTracks")) {
            val rows = page.optJSONArray(field) ?: continue
            for (i in 0 until minOf(rows.length(), 40)) {
                val row = rows.optJSONObject(i) ?: continue
                sodaSong(row.optJSONObject("track") ?: row)?.let { add(it) }
            }
        }
    }.distinctBy { it.key }
    internal fun sodaExpansion(id:String) = relatedSodaTracks(track(id))
    internal fun sodaById(id:String):Song? = runCatching { WorkshopClient.publicSoda(id) }.getOrNull() ?: sodaSong(track(id))
    private val expansionLock = Any()
    @Volatile private var lastExpansion = 0L
    private val publicSearchClient by lazy { client.newBuilder().callTimeout(1800,TimeUnit.MILLISECONDS).build() }

    // Bound cold misses. No query or private listening history leaves the device here.
    private fun expandPublicDirectory(seeds: List<Song>): List<Song> {
        if (seeds.isEmpty()) return emptyList()
        synchronized(expansionLock) {
            val now=System.currentTimeMillis()
            if (now-lastExpansion in 0..60000) return emptyList()
            lastExpansion=now
        }
        val offset=(System.currentTimeMillis()/60000L%seeds.size).toInt()
        val found=runBlocking(CatalogueCalls.inherit()) {
            List(minOf(3,seeds.size)) { index ->
                async(Dispatchers.IO) {
                    val seed=seeds[(index*37+offset)%seeds.size]
                    val id=seed.uri.substringBefore('?').substringAfterLast('/')
                    if (!sodaPattern.matches(id)) return@async emptyList<Song>()
                    runCatching {
                        val req=Request.Builder().url("https://music.douyin.com/qishui/share/track?track_id=$id").build()
                        publicSearchClient.newCall(req).execute().use { reply ->
                            if(!reply.isSuccessful) return@use emptyList<Song>()
                            val page=pageData(reply.peekBody(4194304L).string(),"track")
                            val info=page.getJSONObject("audioWithLyricsOption")
                            if (info.optString("track_id")!=id) emptyList() else relatedSodaTracks(info)
                        }
                    }.getOrDefault(emptyList())
                }
            }.awaitAll().flatten().distinctBy { it.key }
        }
        rememberSodaTracks(found)
        MusicSourceLog.resolve("qishui public expansion rows="+found.size)
        return found
    }

    internal fun sodaDirectory(q:String):List<Song> {
        val playlistId = Regex("(?:[?&]playlist_id=|^playlist:)([0-9]{10,22})(?:[&#\\s]|$)").find(q)?.groupValues?.get(1)
        if (playlistId!=null) return playlist(playlistId)
        val extras = publicExtras?.takeIf { System.currentTimeMillis()-it.time in 0..900000 }?.songs.orEmpty()
        val featured = try { playlist(FEATURED) } catch(e:Exception) { if (extras.isEmpty()) throw e else emptyList() }
        val directory = SodaModes.expand(featured,extras)
        val matches=filterSoda(directory,q)
        if (matches.size >= SIZE || q.isBlank() || q.contains("://")) return matches
        // For a sparse guest directory, expand from matching public tracks before filtering again.
        val extra = expandPublicDirectory(matches.ifEmpty { featured })
        return (matches + filterSoda(extra,q)).distinctBy { it.key }
    }
    internal fun filterSoda(directory:List<Song>, q:String):List<Song>{
        val words=Recording.caption(q).split(' ').map(Recording::canonical).filter(String::isNotBlank)
        if(words.isEmpty()) return if(q.isBlank()) directory else emptyList()
        return directory.filter { song ->
            val text=Recording.canonical(song.title+song.artist+song.album)
            words.all { it in text }
        }
    }
    private fun queryKugouDirectory(c:Context,q:String,offset:Int) = query(c,KG,q,offset,publicOnly=true)
    internal fun query(c:Context,id:String,q:String,offset:Int,publicOnly:Boolean=false):CloudPage<Song> {
        if (id == KG_APP) {
            val page = queryKugouDirectory(c,q,offset)
            return page.copy(items=page.items.map { it.forKugou(KG_APP) })
        }
        if (id == BD) return BodianClient.search(c, q, offset)
        if (id == KW) return KuwoClient.search(c, q, offset)
        val base = if(publicOnly) "" else endpoint(c,id)
        val trackId = Recording.sodaId(q) ?: q.takeIf(sodaPattern::matches)
        val playlistId = Regex("(?:[?&]playlist_id=|^playlist:)([0-9]{10,22})(?:[&#\\s]|$)").find(q)?.groupValues?.get(1)
        if (id == QS && trackId != null) {
            val result = sodaById(trackId)
            return CloudPage(listOfNotNull(result),1,false)
        }
        if (id==QS && q.isNotBlank() && !q.contains("://") && playlistId==null && c is AuraApplication && prefs(c).getBoolean("$id.saved",false)) {
            val session=catalogVault(c,id).read()
            if (session.isNotBlank()) {
                val songs=runCatching { WorkshopClient.accountSearch(q,session) }.getOrDefault(emptyList()).distinctBy { it.key }
                if (songs.isNotEmpty()) return CloudPage(songs.drop(offset).take(SIZE),offset+SIZE,songs.size>offset+SIZE,songs.size)
            }
        }
        if (id == QS && (base.isBlank() || playlistId != null || q.isBlank())) {
            val filtered = if (q.isNotBlank() && playlistId == null && !q.contains("://")) {
                val hits = runCatching { WorkshopClient.accountSearch(q,"") }.getOrDefault(emptyList())
                val library = if(c is AuraApplication) {
                    val keys = c.history.playlists().flatMap { it.songKeys } + c.history.favorites() + c.history.catalogHistory(QS)
                    keys.asSequence().filter { it.startsWith("cloud:$QS:") }.distinct()
                        .mapNotNull { c.history.savedWorkshopSong(it) }.filter { it.provider==QS }.toList()
                } else emptyList()
                val local = filterSoda(library,q)
                val directory = if (hits.isEmpty() && local.isEmpty()) runCatching { sodaDirectory(q) }.getOrDefault(emptyList()) else emptyList()
                val result = (hits + local + directory).distinctBy { it.key }
                MusicSourceLog.resolve("catalog search platform=$QS online=${hits.size} local=${local.size} public=${directory.size}")
                result
            } else sodaDirectory(q)
            return CloudPage(filtered.drop(offset).take(SIZE),offset+SIZE,filtered.size>offset+SIZE,filtered.size)
        }
        val public = base.isBlank()
        val target = if (public) "https://songsearch.kugou.com/song_search_v2" else "$base/search"
        val data = get(target,(if (public) "keyword" else "keywords") to q.ifBlank { "华语新歌" }, "page" to (1+offset/SIZE).toString(),
            "pagesize" to SIZE.toString(), *(if (public) kugouSearchParams.toTypedArray() else arrayOf("type" to "song")))
        return decode(JSONObject(data),id,offset)
    }

    internal data class KugouAlbumInfo(val name: String = "", val artist: String = "", val artwork: String = "")

    private fun JSONObject.plainText(vararg keys: String) = keys.firstNotNullOfOrNull { k ->
        optString(k).takeUnless { it.isBlank() || it == "null" }?.replace(Regex("<[^>]*>"), "")?.trim()
    }.orEmpty()

    private fun kugouCover(raw: String): String {
        val fixed = raw.replace("{size}", "400").replaceFirst("http://", "https://")
        return safeHttps(fixed)?.toString().orEmpty()
    }

    internal fun kugouAlbumInfo(response: JSONObject): KugouAlbumInfo? {
        val data = response.optJSONObject("data") ?: return null
        val id = data.optLong("albumid", 0L)
        val name = data.plainText("albumname", "album_name")
        if (id <= 0L && name.isBlank()) return null
        return KugouAlbumInfo(name, data.plainText("singername", "singer_name"), kugouCover(data.plainText("imgurl", "img_url")))
    }

    /** One album/song row from mobilecdn: "歌手 - 歌名" in filename, seconds in duration. */
    internal fun kugouAlbumSong(row: JSONObject, album: KugouAlbumInfo, albumId: String): Song? {
        val hash = row.field("hash", "FileHash", "Hash", "320hash", "sqhash").lowercase()
            .takeIf(hashPattern::matches) ?: return null
        val file = row.field("filename", "FileName").replace(Regex("[.](mp3|flac|m4a|wav|ogg|ape|aac|opus)$", RegexOption.IGNORE_CASE), "")
        val dashed = file.contains(" - ")
        val title = (if (dashed) file.substringAfter(" - ") else file.ifBlank { row.field("songname", "SongName", "song_name", "title") })
            .trim().ifBlank { return null }
        val artist = row.field("singername", "SingerName", "singers").ifBlank {
            if (dashed) file.substringBefore(" - ").trim() else ""
        }.ifBlank { album.artist }
        val mix = row.field("album_audio_id", "MixSongID", "mixsongid", "audio_id").toLongOrNull() ?: 0L
        val id = mix.takeIf { it > 0L } ?: hash.take(15).toLong(16)
        val name = album.name.ifBlank { row.field("album_name", "AlbumName") }
        return Song(id, title, artist, name, albumRemoteId = row.field("album_id", "AlbumID").ifBlank { albumId },
            duration = conceptDuration(row), uri = "aura://catalog/kugou/$id/$hash",
            artwork = row.art().ifBlank { album.artwork }, cloud = true, provider = KG,
            vip = row.optInt("privilege") > 0 || row.optInt("pay_type") > 0 || row.optInt("feetype") > 0 ||
                row.optInt("Privilege") > 0 || row.optInt("PayType") > 0)
    }

    /** Full album track list straight from the album id, instead of guessing with a text search. */
    internal fun kugouAlbumTracks(albumId: String): List<Song> {
        if (!kugouAlbumPattern.matches(albumId)) return emptyList()
        val info = try {
            kugouAlbumInfo(JSONObject(get("https://mobileservice.kugou.com/api/v3/album/info", "albumid" to albumId)))
        } catch (_: Exception) { null } ?: return emptyList()
        val songs = mutableListOf<Song>()
        var read = 0
        var total = -1
        for (page in 1..10) {
            val data = try {
                JSONObject(get("https://mobileservice.kugou.com/api/v3/album/song",
                    "albumid" to albumId, "page" to page.toString(), "pagesize" to "100")).optJSONObject("data")
            } catch (_: Exception) { null } ?: break
            val rows = data.optJSONArray("info") ?: break
            if (total < 0) total = data.optInt("total", rows.length())
            read += rows.length()
            for (i in 0 until rows.length()) rows.optJSONObject(i)?.let { kugouAlbumSong(it, info, albumId) }?.let(songs::add)
            if (rows.length() < 100 || read >= total) break
        }
        return songs.distinctBy { it.key }
    }
    suspend fun search(m:AuraViewModel,id:String,input:String,offset:Int): CloudPage<MusicSearchHit> {
        require(id in catalogSources && offset >= 0)
        if (!m.cloudEnabled) return CloudPage(emptyList(),0,false)
        val q = input.trim().take(512)
        var unavailable = false
        val page = try { CatalogueCalls.query { query(m.app,id,q,offset) } }
            catch (e:CancellationException) { throw e }
            catch (e:Exception) { unavailable = true; if (id == QS && q.isNotBlank() && offset == 0) CloudPage<Song>(emptyList(),0,false) else throw e }
        val cross = m.app.getSharedPreferences("fusion.tools",0).getBoolean("match",true)
        val caption = Recording.caption(q)
        if (id == QS && cross && offset == 0 && page.items.isEmpty() && caption.isNotBlank() && Recording.sodaId(q) != q && !sodaPattern.matches(q) && !q.startsWith("qs:") && !q.startsWith("playlist:")) {
            val alternatives = FusionSearch.find(m, caption).map { (label,s) -> hit(s,"其他来源 · $label") }
            if (alternatives.isNotEmpty()) return CloudPage(alternatives,alternatives.size,false)
        }
        if (unavailable) throw IOException("CATALOG_UNAVAILABLE")
        val label = when (id) { KG -> "酷狗概念版"; KG_APP -> "酷狗音乐"; QS -> "汽水音乐"; BD -> "波点音乐"; else -> "酷我音乐" }
        val needle=Recording.canonical(q)
        return CloudPage(page.items.sortedByDescending { searchScore(it,needle) }.map { hit(it, label) },page.nextOffset,page.hasMore,page.total)
    }
    private fun hit(s:Song, label:String) = MusicSearchHit(s.id,SearchCategory.SONG,s.title,
        listOf(label,s.artist,s.album).filter(String::isNotBlank).joinToString(" · "),s.artwork,s)

    /** MV 搜索：酷狗走 complexsearch 签名接口，酷我走 r.s?ft=video；汽水与波点暂无公开 MV 搜索，返回空页。 */
    suspend fun searchMv(m:AuraViewModel,id:String,input:String,offset:Int): CloudPage<MusicSearchHit> {
        require(id in catalogSources && offset >= 0)
        if (!m.cloudEnabled) return CloudPage(emptyList(),0,false)
        if (id == QS || id == BD) return CloudPage(emptyList(),offset,false)
        val q = input.trim().take(512)
        if (q.isBlank()) return CloudPage(emptyList(),offset,false)
        val page = try { withContext(Dispatchers.IO) { if (id == KG || id == KG_APP) kugouMvPage(m.app, q, offset) else KuwoClient.searchMv(q, offset) } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { throw IOException("CATALOG_UNAVAILABLE", e) }
        val needle = Recording.canonical(q)
        val mapped = if (id == KG_APP) page.items.map { it.copy(mvProvider = KG_APP) } else page.items
        return CloudPage(mapped.sortedByDescending { mvSearchScore(it, needle) }, page.nextOffset, page.hasMore, page.total)
    }

    private fun kugouMvSignature(params: Map<String, String>): String {
        val text = buildString {
            append(btm.m.auraplayer.BuildConfig.KG_SIGN_KEY)
            params.keys.sorted().forEach { append(it).append('=').append(params[it]) }
            append(btm.m.auraplayer.BuildConfig.KG_SIGN_KEY)
        }
        return java.security.MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { String.format(java.util.Locale.US, "%02x", it) }
    }

    private fun kugouMvGet(url: String, headers: Map<String, String>): String {
        val target = url.toHttpUrl()
        val request = Request.Builder().url(target).apply {
            headers.forEach { (k, v) -> header(k, v) }
        }.build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("CATALOG_HTTP_${response.code}")
            val body = response.body?.string().orEmpty()
            if (body.length > 4 * 1024 * 1024) throw IOException("CATALOG_SIZE")
            body
        }
    }

    private fun kugouMvPage(app: AuraApplication, q: String, offset: Int): CloudPage<MusicSearchHit> {
        val size = 20
        val page = offset / size + 1
        val clienttime = (System.currentTimeMillis() / 1000L).toString()
        val params = mapOf(
            "dfid" to "-", "mid" to "test_mid_123456", "uuid" to "-", "appid" to "1005", "clientver" to "20489",
            "clienttime" to clienttime, "keyword" to q, "page" to page.toString(), "pagesize" to size.toString(),
            "platform" to "AndroidFilter",
        )
        val url = "https://complexsearch.kugou.com/v1/search/mv".toHttpUrl().newBuilder()
            .apply { params.toSortedMap().forEach { (k, v) -> addQueryParameter(k, v) } }
            .addQueryParameter("signature", kugouMvSignature(params)).build()
        val body = kugouMvGet(url.toString(), mapOf(
            "User-Agent" to "Android15-1070-11083-46-0-DiscoveryDRADProtocol-wifi",
            "kg-rc" to "1", "kg-thash" to "5d816a0", "kg-rec" to "1",
            "kg-rf" to btm.m.auraplayer.BuildConfig.KG_RF,
            "x-router" to "complexsearch.kugou.com",
            "dfid" to "-", "mid" to "test_mid_123456", "clienttime" to clienttime,
            "Cookie" to "mid=test_mid_123456"))
        val json = runCatching { JSONObject(body) }.getOrElse { throw IOException("CATALOG_INVALID") }
        val (hits, total) = parseKugouMvSearch(json)
        val next = offset + size
        val hasMore = hits.isNotEmpty() && (if (total > 0) next < total else hits.size >= size)
        return CloudPage(hits, next, hasMore, total.takeIf { it > 0 })
    }

    internal fun serviceAudio(json: JSONObject): String? {
        val d = json.optJSONObject("data") ?: json
        if (d !== json && blocked(json)) return null
        if (blocked(d)) return null
        return safeHttps(d.optJSONArray("url")?.optString(0) ?: d.optString("url"))?.toString()
    }
    internal fun blocked(d: JSONObject): Boolean {
        val flags = d.optJSONArray("fail_process")
        return d.optInt("error_code") != 0 || d.optInt("preview") != 0 || d.optInt("isTrial") != 0 || d.optInt("is_trial") != 0 || d.optBoolean("isTrial") || d.optBoolean("preview") || d.optBoolean("is_trial") ||
            (flags != null && (0 until flags.length()).any { flags.optString(it) in listOf("buy", "trial", "preview") })
    }
    // A configured resolver is not an official account route. Only call it from
    // an eligible fallback, with track identifiers, never the platform session.
    internal fun configuredAudio(app: AuraApplication, song: Song): Song? {
        val id = song.provider
        if (id !in listOf(KG, KG_APP, QS) || id !in app.settings.value.activePlatforms ||
            app.settings.value.cloudDisabled) return null
        val base = endpoint(app, id).takeIf { it.isNotBlank() } ?: return null
        val parts = Uri.parse(song.uri).pathSegments
        if (parts.firstOrNull() != id) return null
        val key = parts.last()
        val params = when {
            (id == KG || id == KG_APP) && parts.size == 3 && hashPattern.matches(key) ->
                arrayOf("hash" to key, "album_audio_id" to parts[1])
            id == QS && parts.size == 2 && sodaPattern.matches(key) -> arrayOf("id" to key)
            else -> return null
        }
        val target = PlaybackPreferences(app).effectiveQuality(quality(app,id), NetworkTrafficPolicy.isMetered(app))
        val url = serviceAudio(JSONObject(get("$base/song/url", *params, "quality" to serviceLevels(target).first()))) ?: return null
        return song.copy(uri = url, cloud = false, provider = "")
    }

    /** Called from Media3's loader, never the main thread. No cookies or URLs stored in the library. */
    fun resolve(app:AuraApplication, uri:Uri, window:PublicStreamWindow?=null): String {
        if (app.settings.value.cloudDisabled) throw IOException("CLOUD_OFF")
        try {
            val parts = uri.pathSegments
            val id = parts.first(); val key = parts.last()
            require(((id==KG || id==KG_APP) && parts.size==3 && hashPattern.matches(key)) || (id==QS && parts.size==2 && sodaPattern.matches(key)) ||
                (id==BD && parts.size==2 && bodianPattern.matches(key)) || (id==KW && parts.size==2 && kuwoPattern.matches(key)))
            if (id !in app.settings.value.activePlatforms) throw IOException("CATALOG_DISABLED")
            val requested = StreamQuality.entries.firstOrNull { it.level == uri.getQueryParameter("quality") } ?: quality(app, id)
            val target = PlaybackPreferences(app).effectiveQuality(requested, NetworkTrafficPolicy.isMetered(app))
            if (id==BD || id==KW) {
                val level = when (target) {
                    StreamQuality.STANDARD, StreamQuality.HIGHER -> "128"; StreamQuality.HIGH -> "320"; else -> "flac" }
                val guest = window?.takeUnless { prefs(app).getBoolean("$id.saved", false) }
                val resolved = when {
                    id == BD -> BodianClient.audio(app,key,level,guest)
                    guest != null -> guest.resolve(KW,key,level) { KuwoClient.audio(app,key,level) }
                    else -> KuwoClient.audio(app,key,level)
                }
                if (resolved != null) return resolved
                throw CatalogNoStream()
            }
            if (id == QS) {
                // A public full track is preferable to a configured third-party resolver.
                publicAudio(track(key))?.let { return it }
            } else if (id == KG || id == KG_APP) {
                val levels = serviceLevels(target)
                fun session(provider: String) = if (prefs(app).getBoolean("$provider.saved", false))
                    catalogVault(app, provider).read() else ""
                kugouAudioRoute(id, KG in app.settings.value.activePlatforms, concept = {
                    val account = session(KG)
                    when {
                        account.isNotBlank() -> app.concept.audio(account, key, parts[1], levels.first())
                        id == KG -> app.concept.publicTrackAudio(key)
                        else -> null // Both editions share guest audio. Try it only once below.
                    }
                }, regular = {
                    val account = session(KG_APP)
                    if (account.isBlank()) app.concept.publicTrackAudio(key)
                    else app.concept.regularAudio(account, key, parts[1], levels)
                })?.let { return it }
            }
        } catch (e: CatalogNoStream) { throw e }
        catch(e:Exception) { throw IOException("CATALOG_UNAVAILABLE",e) }
        throw CatalogNoStream()
    }
}
