// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

internal data class QishuiAccountInfo(
    val accountId: String,
    val nickname: String,
    val playlists: List<AccountList>? = null,
    val member:Boolean?=null, val avatar:String="", val expires:String="",
)

internal object WorkshopClient {
    private class HttpStatusException(val code: Int) : java.io.IOException("HTTP $code")
    private const val searchPageSize = 40
    private const val scopedHeaderMarker = "X-Aura-Workshop-Scoped-Header"
    internal val scopedAuth = Interceptor { chain ->
        val initial = chain.call().request()
        val request = chain.request()
        val credentialHeader = initial.header(scopedHeaderMarker)
        if (credentialHeader == null) {
            chain.proceed(request)
        } else {
            val builder = request.newBuilder().removeHeader(scopedHeaderMarker)
            if (!initial.url.hasSameOrigin(request.url)) builder.removeHeader(credentialHeader)
            chain.proceed(builder.build())
        }
    }
    private val http: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(CatalogueCalls)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(18, TimeUnit.SECONDS)
        .followRedirects(true)
        .addNetworkInterceptor(scopedAuth)
        .build()

    private fun HttpUrl.hasSameOrigin(other: HttpUrl): Boolean =
        scheme == other.scheme && host == other.host && port == other.port

    private fun sourceBaseUrl(source: WorkshopSourcePayload, creds: WorkshopSourceCredentials): String =
        creds.baseUrl.trim().ifBlank { source.defaultBaseUrl }.trimEnd('/')

    private fun sourceHeaders(
        source: WorkshopSourcePayload,
        creds: WorkshopSourceCredentials,
        target: HttpUrl,
        webDav: Boolean = false,
    ): Map<String, String> {
        val base = sourceBaseUrl(source, creds).toHttpUrlOrNull() ?: return emptyMap()
        if (!base.hasSameOrigin(target)) return emptyMap()
        val (header, value) = when {
            (webDav || source.authType == "BASIC") && (creds.username.isNotBlank() || creds.password.isNotBlank()) ->
                "Authorization" to ("Basic " + Base64.encodeToString(
                    "${creds.username}:${creds.password}".toByteArray(Charsets.UTF_8), Base64.NO_WRAP,
                ))
            creds.token.isNotBlank() && (webDav || source.authType == "BEARER") ->
                (if (webDav) "Authorization" else source.authHeaderName) to
                    ("Bearer " + creds.token.trim().removePrefix("Bearer ").trim())
            creds.token.isNotBlank() && source.authType == "HEADER" -> source.authHeaderName to creds.token.trim()
            else -> return emptyMap()
        }
        if (header.equals(scopedHeaderMarker, ignoreCase = true)) return emptyMap()
        return mapOf(header to value, scopedHeaderMarker to header)
    }

    suspend fun fetchRegistry(repo: WorkshopRepoSource): Pair<WorkshopCloudRepository, String> = withContext(Dispatchers.IO) {
        val candidates = listOf(repo.url, repo.fallbackUrl).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        var lastError: Throwable? = null
        for (url in candidates) {
            val attempt = runCatching {
                val body = httpGet(url)
                WorkshopCodec.parseRegistry(body) to url
            }
            if (attempt.isSuccess) return@withContext attempt.getOrThrow()
            lastError = attempt.exceptionOrNull()
        }
        throw lastError ?: IllegalStateException("Unable to fetch workshop registry")
    }

    suspend fun fetchPluginManifest(repo: WorkshopRepoSource, activeRegistryUrl: String, manifestPath: String): ByteArray =
        withContext(Dispatchers.IO) {
            fun download(url:String)=http.newCall(Request.Builder().url(url).build()).execute().use { response->
                check(response.isSuccessful){"HTTP "+response.code}
                WorkshopBundle.read(requireNotNull(response.body).byteStream())
            }
            if (manifestPath.startsWith("https://", ignoreCase = true) || manifestPath.startsWith("http://", ignoreCase = true)) {
                return@withContext download(manifestPath)
            }
            val baseUrls = listOf(activeRegistryUrl, repo.url, repo.fallbackUrl)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .map { resolveRelativeUrl(it, manifestPath) }
            var lastError: Throwable? = null
            for (url in baseUrls) {
                val attempt = runCatching { download(url) }
                if (attempt.isSuccess) return@withContext attempt.getOrThrow()
                lastError = attempt.exceptionOrNull()
            }
            throw lastError ?: IllegalStateException("Unable to download plugin manifest")
        }

    suspend fun fetchSourceHomeContent(
        source: WorkshopSourcePayload,
        creds: WorkshopSourceCredentials,
    ): WorkshopHomeContent = withContext(Dispatchers.IO) {
        val baseUrl = creds.baseUrl.trim().ifBlank { source.defaultBaseUrl }.trimEnd('/')
        when (source.protocol) {
            WorkshopSourceProtocol.KUGOU_BUILTIN -> error("请从听川酷狗曲库访问")
            WorkshopSourceProtocol.QISHUI_BUILTIN -> {
                if (baseUrl.isNotBlank()) {
                    return@withContext fetchBridgeHomeContent(source, baseUrl, creds)
                }
                val songs=CatalogClient.sodaDirectory("playlist:"+CatalogClient.FEATURED).map { it.asSodaResult() }
                WorkshopHomeContent(playlists=listOf(WorkshopPlaylistResult("public", "汽水精选歌单", "公开歌单",
                    songs.firstOrNull()?.artworkUrl.orEmpty(), songs)))
            }
            WorkshopSourceProtocol.HTTP_JSON -> fetchBridgeHomeContent(source, baseUrl, creds)
            else -> {
                val sections = fetchSourceHomeFeed(source, creds)
                val allTracks = sections.flatMap { it.tracks }
                WorkshopHomeContent(
                    dailyTracks = allTracks.take(12),
                    singleTracks = allTracks.take(12),
                    playlists = buildPlaylistsFromTracks(allTracks),
                    charts = sections,
                )
            }
        }
    }

    private fun fetchBridgeHomeContent(
        source: WorkshopSourcePayload,
        baseUrl: String,
        creds: WorkshopSourceCredentials,
    ): WorkshopHomeContent {
        require(baseUrl.toHttpUrlOrNull() != null) { "SOURCE_URL_REQUIRED" }
        fun optionalFeed(path: String): List<WorkshopTrackResult>? {
            if (path.isBlank()) return null
            return try {
                fetchHttpJsonPath(source, baseUrl, creds, path)
            } catch (err: HttpStatusException) {
                if (err.code != 404) throw err
                null
            }
        }
        val charts = optionalFeed(source.endpoints.chartsPath).orEmpty()
        val home = optionalFeed(source.endpoints.homePath) ?: if (charts.isEmpty()) {
            searchBridge(source, baseUrl, creds, "", 0).tracks
        } else emptyList()
        return WorkshopHomeContent(
            dailyTracks = home.take(12),
            singleTracks = home.take(12),
            playlists = buildPlaylistsFromTracks(home),
            charts = if (charts.isEmpty()) emptyList() else listOf(WorkshopFeedSection("charts", "", charts)),
        )
    }

    private fun buildPlaylistsFromTracks(tracks: List<WorkshopTrackResult>): List<WorkshopPlaylistResult> {
        if (tracks.isEmpty()) return emptyList()
        return tracks.groupBy { it.album.ifBlank { "精选合集" } }
            .entries
            .take(6)
            .mapIndexed { idx, (album, list) ->
                WorkshopPlaylistResult(
                    id = "auto_pl_$idx",
                    title = album,
                    subtitle = "${list.size} 首",
                    artworkUrl = list.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl.orEmpty(),
                    tracks = list,
                )
            }
    }

    suspend fun fetchSourceHomeFeed(
        source: WorkshopSourcePayload,
        creds: WorkshopSourceCredentials,
    ): List<WorkshopFeedSection> = withContext(Dispatchers.IO) {
        val baseUrl = creds.baseUrl.trim().ifBlank { source.defaultBaseUrl }.trimEnd('/')
        when (source.protocol) {
            WorkshopSourceProtocol.KUGOU_BUILTIN -> error("请从听川酷狗曲库访问")
            WorkshopSourceProtocol.QISHUI_BUILTIN -> {
                if (baseUrl.startsWith("http://", ignoreCase = true) || baseUrl.startsWith("https://", ignoreCase = true)) {
                    val sections = ArrayList<WorkshopFeedSection>()
                    if (source.endpoints.homePath.isNotBlank()) {
                        runCatching {
                            fetchHttpJsonPath(source, baseUrl, creds, source.endpoints.homePath)
                        }.getOrNull()?.takeIf { it.isNotEmpty() }?.let {
                            sections.add(WorkshopFeedSection("recommended", "每日推荐", it))
                        }
                    }
                    if (source.endpoints.chartsPath.isNotBlank()) {
                        runCatching {
                            fetchHttpJsonPath(source, baseUrl, creds, source.endpoints.chartsPath)
                        }.getOrNull()?.takeIf { it.isNotEmpty() }?.let {
                            sections.add(WorkshopFeedSection("charts", "热门榜单", it))
                        }
                    }
                    if (sections.isNotEmpty()) return@withContext sections
                }
                val songs=CatalogClient.sodaDirectory("playlist:"+CatalogClient.FEATURED).map { it.asSodaResult() }
                listOf(WorkshopFeedSection("public","汽水精选歌单",songs))
            }
            WorkshopSourceProtocol.SUBSONIC -> {
                require(baseUrl.startsWith("http://", ignoreCase = true) || baseUrl.startsWith("https://", ignoreCase = true)) {
                    "SOURCE_URL_REQUIRED"
                }
                val tracks = fetchSubsonicRandomSongs(source, baseUrl, creds)
                if (tracks.isEmpty()) emptyList() else listOf(WorkshopFeedSection("random", "曲库随机发现", tracks))
            }
            WorkshopSourceProtocol.WEBDAV -> {
                require(baseUrl.startsWith("http://", ignoreCase = true) || baseUrl.startsWith("https://", ignoreCase = true)) {
                    "SOURCE_URL_REQUIRED"
                }
                val tracks = browseWebDav(source, baseUrl, creds, "")
                if (tracks.isEmpty()) emptyList() else listOf(WorkshopFeedSection("webdav", "云盘音频目录", tracks.take(30)))
            }
            WorkshopSourceProtocol.HTTP_JSON -> {
                require(baseUrl.startsWith("http://", ignoreCase = true) || baseUrl.startsWith("https://", ignoreCase = true)) {
                    "SOURCE_URL_REQUIRED"
                }
                val path = source.endpoints.homePath.ifBlank { source.endpoints.searchPath.replace("{query}", "") }
                val tracks = fetchHttpJsonPath(source, baseUrl, creds, path)
                if (tracks.isEmpty()) emptyList() else listOf(WorkshopFeedSection("home", "推荐曲目", tracks))
            }
            WorkshopSourceProtocol.ALIYUN_NAS -> {
                val songs = syncLocalLibrarySongs(source.providerId, source, creds, maxFiles = 40)
                val tracks = songs.map { s ->
                    WorkshopTrackResult(
                        id = s.uri,
                        title = s.title,
                        artist = s.artist,
                        album = s.album,
                        durationMs = s.duration,
                        streamUrl = s.uri,
                        artworkUrl = s.artwork,
                    )
                }
                if (tracks.isEmpty()) emptyList() else listOf(WorkshopFeedSection("aliyun_nas", source.displayName, tracks))
            }
        }
    }

    private fun fetchSubsonicRandomSongs(
        source: WorkshopSourcePayload,
        baseUrl: String,
        creds: WorkshopSourceCredentials,
    ): List<WorkshopTrackResult> {
        val authParams = subsonicAuthParams(creds)
        val streamPath = source.endpoints.streamPath.ifBlank { "/rest/stream.view" }
        val coverPath = source.endpoints.coverArtPath.ifBlank { "/rest/getCoverArt.view" }
        val body = httpGet("$baseUrl/rest/getRandomSongs.view?size=20&$authParams")
        val root = subsonicResponse(body)
        val songs = root.optJSONObject("randomSongs")?.optJSONArray("song") ?: return emptyList()
        return buildList(songs.length()) {
            for (i in 0 until songs.length()) {
                val s = songs.optJSONObject(i) ?: continue
                val id = s.optString("id").trim()
                if (id.isEmpty()) continue
                val coverId = s.optString("coverArt").trim()
                add(
                    WorkshopTrackResult(
                        id = id,
                        title = s.optString("title", id),
                        artist = s.optString("artist", ""),
                        album = s.optString("album", ""),
                        durationMs = s.optLong("duration", 0L) * 1000L,
                        streamUrl = "$baseUrl$streamPath?id=${URLEncoder.encode(id, "UTF-8")}&$authParams",
                        artworkUrl = if (coverId.isNotEmpty()) {
                            "$baseUrl$coverPath?id=${URLEncoder.encode(coverId, "UTF-8")}&$authParams"
                        } else "",
                    ),
                )
            }
        }
    }

    private fun fetchHttpJsonPath(
        source: WorkshopSourcePayload,
        baseUrl: String,
        creds: WorkshopSourceCredentials,
        path: String,
        offset: Int = 0,
    ): List<WorkshopTrackResult> {
        val targetUrl = if (path.startsWith("http://", ignoreCase = true) || path.startsWith("https://", ignoreCase = true)) {
            path
        } else {
            "$baseUrl${if (path.startsWith("/")) path else "/$path"}"
        }
        val target = targetUrl.toHttpUrlOrNull() ?: throw IllegalArgumentException("SOURCE_URL_REQUIRED")
        val mediaBase = baseUrl.trimEnd('/').plus("/").toHttpUrlOrNull() ?: target
        val body = httpGet(target.toString(), sourceHeaders(source, creds, target))
        val array = extractJsonArray(body, source.endpoints.resultPath)
        val fm = source.endpoints.fieldMap
        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val id = item.optString(fm["id"] ?: "id").trim().ifBlank { "item_${offset + i}" }
                val title = item.optString(fm["title"] ?: "title", id).trim()
                val artist = item.optString(fm["artist"] ?: "artist", "").trim()
                val album = item.optString(fm["album"] ?: "album", "").trim()
                val durationMs = item.optLong(fm["durationMs"] ?: "durationMs", 0L)
                val artworkUrl = item.optString(fm["artworkUrl"] ?: "artwork", "").trim()
                val directStream = item.optString(fm["streamUrl"] ?: "streamUrl", "").trim()
                val streamUrl = directStream.ifBlank {
                    source.endpoints.streamUrlTemplate
                        .replace("{baseUrl}", baseUrl)
                        .replace("{id}", URLEncoder.encode(id, "UTF-8"))
                }
                val stream = streamUrl.takeIf(String::isNotBlank)?.let(mediaBase::resolve) ?: continue
                val artwork = artworkUrl.takeIf(String::isNotBlank)?.let(mediaBase::resolve)
                add(WorkshopTrackResult(id, title, artist, album, durationMs, stream.toString(), artwork?.toString().orEmpty()))
            }
        }
    }

    suspend fun searchSourceTracks(
        source: WorkshopSourcePayload,
        creds: WorkshopSourceCredentials,
        query: String,
    ): List<WorkshopTrackResult> = searchSourcePage(source, creds, query).tracks

    suspend fun searchSourcePage(
        source: WorkshopSourcePayload,
        creds: WorkshopSourceCredentials,
        query: String,
        offset: Int = 0,
    ): WorkshopSearchPage = withContext(Dispatchers.IO) {
        val baseUrl = creds.baseUrl.trim().ifBlank { source.defaultBaseUrl }.trimEnd('/')
        val hasServer = baseUrl.toHttpUrlOrNull() != null
        if (source.protocol != WorkshopSourceProtocol.ALIYUN_NAS &&
            (source.protocol != WorkshopSourceProtocol.QISHUI_BUILTIN || baseUrl.isNotBlank())
        ) {
            require(hasServer) { "SOURCE_URL_REQUIRED" }
        }
        when (source.protocol) {
            WorkshopSourceProtocol.SUBSONIC -> {
                val page = searchSubsonic(source, baseUrl, creds, query, offset)
                WorkshopSearchPage(page, (offset + searchPageSize).takeIf { page.size >= searchPageSize })
            }
            WorkshopSourceProtocol.WEBDAV -> WorkshopSearchPage(browseWebDav(source, baseUrl, creds, query))
            WorkshopSourceProtocol.KUGOU_BUILTIN -> error("请从听川酷狗曲库搜索")
            WorkshopSourceProtocol.HTTP_JSON -> searchBridge(source, baseUrl, creds, query, offset)
            WorkshopSourceProtocol.QISHUI_BUILTIN -> if (hasServer) searchBridge(source, baseUrl, creds, query, offset)
                else WorkshopSearchPage(searchQishuiBuiltin(query))
            WorkshopSourceProtocol.ALIYUN_NAS -> WorkshopSearchPage(searchAliyunAndNas(source.providerId, source, creds, query))
        }
    }

    suspend fun verifyQishuiCookie(cookie: String): QishuiAccountInfo = withContext(Dispatchers.IO) {
        verifyQishuiCookieInternal(cookie)
    }

    // Complete the authenticated identity check before fetching optional playlists or VIP.
    // Those are refreshed independently by CatalogAccount after successful sign-in.
    suspend fun verifySodaIdentity(cookie:String):QishuiAccountInfo = withContext(Dispatchers.IO) {
        verifyQishuiCookieInternal(cookie, identityOnly=true)
    }

    private fun verifyQishuiCookieInternal(cookie: String, identityOnly:Boolean=false): QishuiAccountInfo {
        val cleanCookie = cookie.trim()
        require(cleanCookie.isNotEmpty()) { "EMPTY_COOKIE" }
        val body = httpGet(
            "https://api.qishui.com/luna/pc/me?aid=386088&app_name=luna_pc&device_platform=web",
            mapOf(
                "Cookie" to cleanCookie,
                "Referer" to "https://music.douyin.com/",
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36",
            ),
        )
        val root = JSONObject(body)
        val user = root.optJSONObject("user_info")
            ?: root.optJSONObject("data")?.optJSONObject("user_info")
            ?: root.optJSONObject("my_info")
            ?: root.optJSONObject("data")?.optJSONObject("my_info")
            ?: root.optJSONObject("data")
        val nickname = user?.optString("nickname").orEmpty().trim()
            .ifBlank { user?.optString("name").orEmpty().trim() }
            .ifBlank { "汽水音乐用户" }
        val uid = user?.optString("id").orEmpty().trim()
            .ifBlank { user?.optLong("uid", 0L)?.takeIf { it > 0L }?.toString().orEmpty() }
        require(uid.isNotBlank() && uid !in setOf("0", "null") && root.optInt("status_code", 0) == 0)
        if (identityOnly) return QishuiAccountInfo(accountId=uid,nickname=nickname,playlists=null,
            member=AccountWire.membership(user),avatar=sodaAvatarUrl(user),expires="")
        val lists = user?.optJSONArray("playlists") ?: root.optJSONObject("data")?.optJSONArray("playlists")
            ?: root.optJSONArray("playlists") ?: qishuiPlaylists(cleanCookie)
        val (vip, vipExpires) = qishuiMembership(cleanCookie)
        val avatar = sodaAvatarUrl(user)
        val member = vip ?: AccountWire.membership(user)
        AppLogManager.traceMusicDetail("qs_profile lists=${lists?.length() ?: -1} avatar=${if (avatar.isNotBlank()) 1 else 0} vip=$member exp=${if (vipExpires.isNotBlank()) 1 else 0}")
        return QishuiAccountInfo(accountId = uid, nickname = nickname, playlists = lists?.let(AccountWire::qishuiLists),
            member=member,avatar=avatar,expires=vipExpires)
    }

    /** 会员状态以 commerce/me/subscription 的 subs_info 为准（/me 里的 is_vip 只是兜底）。 */
    private fun qishuiMembership(cookie: String): Pair<Boolean?, String> = runCatching {
        val body = httpGet(
            "https://api.qishui.com/luna/pc/commerce/me/subscription?aid=386088&app_name=luna_pc&device_platform=windows&version_name=3.7.0&version_code=30070000",
            mapOf("Cookie" to cookie, "Referer" to "https://music.douyin.com/", "User-Agent" to "LunaPC/3.7.0(452316191)"),
        )
        val subs = JSONObject(body).optJSONObject("subs_info") ?: return@runCatching (null to "")
        val vip = when (subs.opt("is_vip")?.toString()) { "true", "1" -> true; "false", "0" -> false; else -> null }
        val stage = subs.optString("vip_stage")
        val member = vip ?: if (stage.isBlank()) null else stage != "free"
        var exp = subs.optJSONObject("play_entitlements")?.optLong("expire_at") ?: 0L
        if (exp > 1_000_000_000_000L) exp /= 1000L
        val expires = if (exp > 0) java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(exp * 1000L)) else ""
        member to expires
    }.getOrDefault(null to "")

    /** /luna/pc/me 的头像字段是 {uri, urls:[...]} 对象（旧版是字符串）；按尺寸从大到小取第一个可用 HTTPS 地址。 */
    internal fun sodaAvatarUrl(user: JSONObject?): String {
        if (user == null) return ""
        for (key in listOf("larger_avatar_url", "medium_avatar_url", "thumb_avatar_url", "avatar_url", "avatar_thumb", "avatar_larger", "avatar")) {
            val raw = when (val value = user.opt(key)) {
                is JSONObject -> {
                    val urls = value.optJSONArray("urls") ?: value.optJSONArray("url_list")
                    (if (urls != null && urls.length() > 0) urls.optString(0) else "").ifBlank { value.optString("uri") }
                }
                is String -> value
                else -> ""
            }
            val safe = CatalogClient.safeHttps(raw)?.toString().orEmpty()
            if (safe.isNotBlank()) return safe
        }
        return ""
    }

    /** 账号歌单单独走 /luna/pc/me/playlist（/luna/pc/me 不返回歌单）；失败不影响登录。 */
    private fun qishuiPlaylists(cookie: String): org.json.JSONArray? = runCatching {
        val body = httpGet(
            "https://api.qishui.com/luna/pc/me/playlist?aid=386088&app_name=luna_pc&device_platform=web",
            mapOf("Cookie" to cookie, "Referer" to "https://music.douyin.com/",
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"),
        )
        JSONObject(body).optJSONArray("playlists")
    }.getOrNull()

    private fun searchQishuiBuiltin(rawQuery:String):List<WorkshopTrackResult> {
        val q=rawQuery.trim().take(512)
        val songId=Recording.sodaId(q) ?: q.takeIf { it.matches(Regex("[0-9]{10,22}")) }
        if (songId!=null) return listOfNotNull(CatalogClient.sodaById(songId)?.asSodaResult())
        val online = runCatching { accountSearch(q,"") }.getOrDefault(emptyList())
        return online.ifEmpty { CatalogClient.sodaDirectory(q) }.take(30).map { it.asSodaResult() }
    }

    internal fun accountSearch(query: String, cookie: String): List<Song> = qishuiEntities(query, cookie).mapNotNull(CatalogClient::sodaSong)

    private fun qishuiEntities(query: String, cookie: String): List<JSONObject> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://api.qishui.com/luna/pc/search/track?aid=386088&app_name=luna_pc&device_platform=web&q=$encoded&cursor=0&search_id=${UUID.randomUUID()}"
        val body = httpGet(
            url,
            mapOf(
                "Referer" to "https://music.douyin.com/",
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36",
            ) + if(cookie.isBlank()) emptyMap() else mapOf("Cookie" to cookie.trim()),
        )
        if (body.isBlank()) {
            MusicSourceLog.resolve("qishui search emptyBody guest="+cookie.isBlank())
            return emptyList()
        }
        return searchTracks(JSONObject(body))
    }

    internal fun searchTracks(root:JSONObject):List<JSONObject> {
        if(root.optInt("status_code",0)!=0)return emptyList()
        val result = mutableListOf<JSONObject>()
        fun visit(value:Any?,depth:Int) {
            if (depth>10 || result.size>=200) return
            when(value) {
                is JSONArray -> for(i in 0 until minOf(value.length(),200)) visit(value.opt(i),depth+1)
                is JSONObject -> {
                    val nested=listOf("entity","track","trackInfo","track_info","result_groups","resultGroups","data","tracks","items","list","results","track_list")
                        .mapNotNull { key -> value.opt(key)?.takeIf { it is JSONObject || it is JSONArray } }
                    if (nested.isNotEmpty()) nested.forEach { visit(it,depth+1) }
                    else if (value.has("track_id") || value.has("trackId") || value.has("artists") || value.has("duration")) result.add(value)
                }
            }
        }
        visit(root,0)
        return result
    }

    // The workshop v1 adapter discarded valid tracks when seo_track lacked an audio URL.
    // Keep metadata and defer entitlement & stream checks to the same resolver as the native catalog.
    internal fun seoSong(root:JSONObject,id:String):Song? {
        val seo=root.optJSONObject("seo_track") ?: root
        val row=seo.optJSONObject("track") ?: seo
        if (row.optString("id")!=id) return null
        return CatalogClient.sodaSong(row)
    }
    internal fun publicSoda(id:String):Song? {
        require(id.matches(Regex("[0-9]{10,22}")))
        val url="https://beta-luna.douyin.com/luna/h5/seo_track?track_id=$id&device_platform=web"
        return seoSong(JSONObject(httpGet(url,mapOf("Referer" to "https://music.douyin.com/"))),id)
    }

    private fun searchSubsonic(
        source: WorkshopSourcePayload,
        baseUrl: String,
        creds: WorkshopSourceCredentials,
        query: String,
        offset: Int = 0,
    ): List<WorkshopTrackResult> {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val authParams = subsonicAuthParams(creds)
        val searchPath = source.endpoints.searchPath.ifBlank { "/rest/search3.view" }
        val streamPath = source.endpoints.streamPath.ifBlank { "/rest/stream.view" }
        val coverPath = source.endpoints.coverArtPath.ifBlank { "/rest/getCoverArt.view" }
        val url = "$baseUrl$searchPath?query=$q&songCount=$searchPageSize&songOffset=$offset&albumCount=0&artistCount=0&$authParams"
        val body = httpGet(url)
        val root = subsonicResponse(body)
        val songs = root.optJSONObject("searchResult3")?.optJSONArray("song") ?: JSONArray()
        return buildList(songs.length()) {
            for (i in 0 until songs.length()) {
                val s = songs.optJSONObject(i) ?: continue
                val id = s.optString("id").trim()
                if (id.isEmpty()) continue
                val coverId = s.optString("coverArt").trim()
                add(
                    WorkshopTrackResult(
                        id = id,
                        title = s.optString("title", id),
                        artist = s.optString("artist", ""),
                        album = s.optString("album", ""),
                        durationMs = s.optLong("duration", 0L) * 1000L,
                        streamUrl = "$baseUrl$streamPath?id=${URLEncoder.encode(id, "UTF-8")}&$authParams",
                        artworkUrl = if (coverId.isNotEmpty()) {
                            "$baseUrl$coverPath?id=${URLEncoder.encode(coverId, "UTF-8")}&$authParams"
                        } else "",
                    ),
                )
            }
        }
    }

    private fun subsonicAuthParams(creds: WorkshopSourceCredentials): String {
        val user = URLEncoder.encode(creds.username.trim(), "UTF-8")
        val pass = URLEncoder.encode(creds.password, "UTF-8")
        return "u=$user&p=$pass&v=1.16.1&c=AuraPlayer&f=json"
    }

    private fun subsonicResponse(body: String): JSONObject {
        val response = JSONObject(body).optJSONObject("subsonic-response")
            ?: throw java.io.IOException("INVALID_SUBSONIC_RESPONSE")
        if (response.optString("status") != "ok") throw java.io.IOException("SUBSONIC_API_ERROR")
        return response
    }

    fun sourceLyricsBlocking(source: WorkshopSourcePayload, creds: WorkshopSourceCredentials, song: Song): String? {
        val base = sourceBaseUrl(source, creds).toHttpUrlOrNull() ?: return null
        return when (source.protocol) {
            WorkshopSourceProtocol.SUBSONIC -> {
                val artist = URLEncoder.encode(song.artist, "UTF-8")
                val title = URLEncoder.encode(song.title, "UTF-8")
                val url = "${base.toString().trimEnd('/')}/rest/getLyrics.view?artist=$artist&title=$title&${subsonicAuthParams(creds)}"
                subsonicResponse(httpGet(url)).optJSONObject("lyrics")?.optString("value")
            }
            WorkshopSourceProtocol.WEBDAV, WorkshopSourceProtocol.ALIYUN_NAS -> {
                val audioUri = Uri.parse(song.uri)
                val url = if (audioUri.scheme == "aura") audioUri.getQueryParameter("url") else song.uri
                val audio = url?.toHttpUrlOrNull()?.takeIf { base.hasSameOrigin(it) } ?: return null
                val name = audio.pathSegments.last()
                if ('.' !in name) return null
                val lrc = audio.newBuilder().setPathSegment(audio.pathSegments.lastIndex, name.substringBeforeLast('.') + ".lrc")
                    .query(null).fragment(null).build()
                val request = Request.Builder().url(lrc)
                sourceHeaders(source, creds, lrc, webDav = true).forEach { (key, value) -> request.header(key, value) }
                http.newCall(request.build()).execute().use { response ->
                    response.body?.byteStream()?.takeIf { response.isSuccessful }?.let { stream ->
                        val bytes = stream.readNBytes(WORKSHOP_MAX_MANIFEST_BYTES + 1)
                        bytes.takeIf { it.size <= WORKSHOP_MAX_MANIFEST_BYTES }?.toString(Charsets.UTF_8)
                    }
                }
            }
            else -> null
        }?.takeIf(String::isNotBlank)
    }

    private fun browseWebDav(
        source: WorkshopSourcePayload,
        baseUrl: String,
        creds: WorkshopSourceCredentials,
        query: String,
    ): List<WorkshopTrackResult> {
        val propfindBody = """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:displayname/><d:getcontentlength/></d:prop></d:propfind>"""
            .toRequestBody("application/xml; charset=utf-8".toMediaType())
        val reqBuilder = Request.Builder()
            .url(baseUrl)
            .method("PROPFIND", propfindBody)
            .header("Depth", "1")
            .header("User-Agent", "AuraPlayer-Workshop/1.0")
        val target = baseUrl.toHttpUrlOrNull() ?: throw IllegalArgumentException("SOURCE_URL_REQUIRED")
        sourceHeaders(source, creds, target, webDav = true).forEach { (name, value) -> reqBuilder.header(name, value) }
        val xml = http.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 207) throw IllegalStateException("HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        val hrefRegex = Regex("<(?:[a-zA-Z0-9_-]+:)?href[^>]*>([^<]+)</(?:[a-zA-Z0-9_-]+:)?href>", RegexOption.IGNORE_CASE)
        val allowedExts = source.endpoints.supportedExtensions.toSet()
        val filter = query.trim().lowercase()
        val origin = extractOrigin(baseUrl)
        val seen = HashSet<String>()
        return buildList {
            for (match in hrefRegex.findAll(xml)) {
                val rawHref = match.groupValues[1].trim()
                if (rawHref.isEmpty() || rawHref.endsWith("/")) continue
                val fullUrl = when {
                    rawHref.startsWith("http://", ignoreCase = true) || rawHref.startsWith("https://", ignoreCase = true) -> rawHref
                    rawHref.startsWith("/") -> "$origin$rawHref"
                    else -> "$baseUrl/$rawHref"
                }
                val decodedName = runCatching {
                    URLDecoder.decode(fullUrl.substringAfterLast('/'), "UTF-8")
                }.getOrDefault(fullUrl.substringAfterLast('/'))
                val ext = decodedName.substringAfterLast('.', "").lowercase()
                if (ext !in allowedExts) continue
                if (filter.isNotEmpty() && !decodedName.lowercase().contains(filter)) continue
                if (!seen.add(fullUrl)) continue
                val title = decodedName.substringBeforeLast('.')
                add(
                    WorkshopTrackResult(
                        id = fullUrl,
                        title = title,
                        artist = source.displayName,
                        album = "WebDAV",
                        durationMs = 0L,
                        streamUrl = fullUrl,
                    ),
                )
            }
        }
    }

    private fun searchBridge(
        source: WorkshopSourcePayload,
        baseUrl: String,
        creds: WorkshopSourceCredentials,
        query: String,
        offset: Int,
    ): WorkshopSearchPage {
        val searchPath = source.endpoints.searchPath.ifBlank { "/api/search?q={query}" }
        val encodedQuery = URLEncoder.encode(query.trim(), "UTF-8")
        fun fetch(path: String): List<WorkshopTrackResult> = fetchHttpJsonPath(
            source, baseUrl, creds,
            path.replace("{query}", encodedQuery).replace("{offset}", offset.toString())
                .replace("{limit}", searchPageSize.toString()),
            offset,
        )
        val pagedPath = source.endpoints.pagedSearchPath
        val requestPath = pagedPath.ifBlank { searchPath }
        val tracks = try {
            fetch(requestPath)
        } catch (err: HttpStatusException) {
            if (pagedPath.isBlank() || offset != 0 || err.code !in setOf(400, 404, 422)) throw err
            return WorkshopSearchPage(fetch(searchPath))
        }
        return WorkshopSearchPage(
            tracks, (offset + searchPageSize).takeIf { "{offset}" in requestPath && tracks.size >= searchPageSize },
        )
    }

    private fun extractJsonArray(raw: String, dotPath: String): JSONArray {
        val trimmed = raw.trim()
        if (trimmed.startsWith("[")) return JSONArray(trimmed)
        var current: Any? = JSONObject(trimmed)
        if (dotPath.isBlank()) {
            val obj = current as JSONObject
            return obj.optJSONArray("items")
                ?: obj.optJSONArray("data")
                ?: obj.optJSONArray("songs")
                ?: obj.optJSONArray("results")
                ?: JSONArray()
        }
        for (segment in dotPath.split('.').filter { it.isNotBlank() }) {
            current = (current as? JSONObject)?.opt(segment)
        }
        return current as? JSONArray ?: JSONArray()
    }

    private fun resolveRelativeUrl(registryUrl: String, manifestPath: String): String {
        val cleanPath = manifestPath.trimStart('/')
        val base = registryUrl.substringBeforeLast('/')
        return "$base/$cleanPath"
    }

    private fun extractOrigin(url: String): String {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return url
        val pathStart = url.indexOf('/', schemeEnd + 3)
        return if (pathStart < 0) url else url.substring(0, pathStart)
    }

    private fun httpGet(url: String, extraHeaders: Map<String, String> = emptyMap()): String {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json, text/plain, */*")
            .header("User-Agent", "AuraPlayer-Workshop/1.0")
        for ((k, v) in extraHeaders) builder.header(k, v)
        if (extraHeaders.containsKey("Cookie")) builder.header(scopedHeaderMarker, "Cookie")
        return http.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw HttpStatusException(resp.code)
            resp.body?.string().orEmpty()
        }
    }

    private fun httpPostJson(url: String, body: JSONObject, extraHeaders: Map<String, String> = emptyMap()): String {
        val reqBody = body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val builder = Request.Builder()
            .url(url)
            .post(reqBody)
            .header("Accept", "application/json")
            .header("User-Agent", "AuraPlayer-Workshop/1.0")
        for ((k, v) in extraHeaders) builder.header(k, v)
        return http.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
    }

    // --- Aliyun Drive OpenAPI & NAS WebDAV Local Library Mounting ---

    private const val ALIYUN_OPENAPI_BASE = "https://openapi.alipan.com"

    private fun aliyunBearerHeaders(token: String): Map<String, String> = mapOf(
        "Authorization" to "Bearer ${token.trim().removePrefix("Bearer ").trim()}",
    )

    private fun fetchAliyunDriveId(token: String): String {
        val raw = httpPostJson("$ALIYUN_OPENAPI_BASE/adrive/v1.0/user/getDriveInfo", JSONObject(), aliyunBearerHeaders(token))
        val j = JSONObject(raw)
        return j.optString("resource_drive_id").trim()
            .ifBlank { j.optString("default_drive_id").trim() }
            .ifBlank { j.optString("backup_drive_id").trim() }
            .ifBlank { throw IllegalStateException("ALIYUN_DRIVE_ID_MISSING") }
    }

    fun mediaUri(pluginId: String, uri: String): String =
        if (uri.toHttpUrlOrNull() != null) buildWorkshopStreamUri(pluginId, "http", mapOf("url" to uri)) else uri

    fun resolveWorkshopStreamBlocking(
        pluginId: String,
        uri: Uri,
        source: WorkshopSourcePayload?,
        creds: WorkshopSourceCredentials,
    ): Pair<String, Map<String, String>> {
        val mode = uri.getQueryParameter("mode").orEmpty()
        return when (mode) {
            "aliyun" -> {
                val driveId = uri.getQueryParameter("driveId").orEmpty()
                val fileId = uri.getQueryParameter("fileId").orEmpty()
                require(driveId.isNotBlank() && fileId.isNotBlank() && creds.token.isNotBlank()) { "ALIYUN_AUTH_REQUIRED" }
                val raw = httpPostJson(
                    "$ALIYUN_OPENAPI_BASE/adrive/v1.0/openFile/getDownloadUrl",
                    JSONObject()
                        .put("drive_id", driveId)
                        .put("file_id", fileId)
                        .put("expire_sec", 14400),
                    aliyunBearerHeaders(creds.token),
                )
                val url = JSONObject(raw).optString("url").trim()
                require(url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
                    "ALIYUN_STREAM_URL_MISSING"
                }
                url to mapOf("Referer" to "https://www.alipan.com/")
            }
            "http", "webdav" -> {
                val target = uri.getQueryParameter("url")?.toHttpUrlOrNull()
                    ?: throw java.io.IOException("INVALID_WORKSHOP_STREAM")
                val headers = source?.let {
                    sourceHeaders(
                        it, creds, target,
                        webDav = mode == "webdav" || it.protocol == WorkshopSourceProtocol.WEBDAV,
                    )
                }.orEmpty()
                target.toString() to headers
            }
            else -> throw IllegalStateException("UNSUPPORTED_WORKSHOP_STREAM_MODE:$mode:$pluginId")
        }
    }

    suspend fun syncLocalLibrarySongs(
        pluginId: String,
        source: WorkshopSourcePayload,
        creds: WorkshopSourceCredentials,
        maxFiles: Int = 500,
    ): List<Song> = withContext(Dispatchers.IO) {
        val baseUrl = creds.baseUrl.trim().ifBlank { source.defaultBaseUrl }.trimEnd('/')
        val hasHttpUrl = baseUrl.startsWith("http://", ignoreCase = true) || baseUrl.startsWith("https://", ignoreCase = true)
        when (source.protocol) {
            WorkshopSourceProtocol.ALIYUN_NAS -> {
                val hasAliyunToken = creds.token.isNotBlank()
                val hasNasUrl = hasHttpUrl && !baseUrl.contains("openapi.alipan.com", ignoreCase = true)
                require(hasAliyunToken || hasNasUrl) { "SOURCE_CONFIG_REQUIRED" }
                val collected = ArrayList<Song>()
                var lastErr: Throwable? = null
                if (hasAliyunToken) {
                    runCatching {
                        scanAliyunDriveSongs(pluginId, source, creds, maxFiles = maxFiles)
                    }.onSuccess { collected.addAll(it) }.onFailure { lastErr = it }
                }
                if (hasNasUrl) {
                    runCatching {
                        scanWebDavSongs(pluginId, source, baseUrl, creds, maxFiles = maxFiles)
                    }.onSuccess { collected.addAll(it) }.onFailure { lastErr = it }
                }
                if (collected.isEmpty() && lastErr != null) throw lastErr!!
                collected.distinctBy { it.uri }
            }
            WorkshopSourceProtocol.WEBDAV -> {
                require(hasHttpUrl) { "SOURCE_URL_REQUIRED" }
                scanWebDavSongs(pluginId, source, baseUrl, creds, maxFiles = maxFiles)
            }
            WorkshopSourceProtocol.SUBSONIC -> {
                require(hasHttpUrl) { "SOURCE_URL_REQUIRED" }
                val tracks = searchSubsonic(source, baseUrl, creds, "")
                tracks.mapIndexed { idx, t ->
                    val folder = "${source.displayName}/${t.album.ifBlank { "曲库" }}/"
                    Song(
                        id = stableWorkshopSongId(pluginId, t.id.ifBlank { "$idx" }),
                        title = t.title,
                        artist = t.artist.ifBlank { source.displayName },
                        album = t.album.ifBlank { source.displayName },
                        duration = t.durationMs,
                        uri = t.streamUrl,
                        artwork = t.artworkUrl,
                        relativePath = LibraryFilter.normalize(folder),
                        cloud = false,
                        volume = "workshop:$pluginId",
                        provider = "workshop:$pluginId",
                        fileName = t.title,
                    )
                }
            }
            else -> emptyList()
        }
    }

    private fun searchAliyunAndNas(
        pluginId: String,
        source: WorkshopSourcePayload,
        creds: WorkshopSourceCredentials,
        query: String,
    ): List<WorkshopTrackResult> {
        val results = ArrayList<WorkshopTrackResult>()
        val baseUrl = creds.baseUrl.trim().ifBlank { source.defaultBaseUrl }.trimEnd('/')
        val hasNasUrl = (baseUrl.startsWith("http://", ignoreCase = true) || baseUrl.startsWith("https://", ignoreCase = true)) &&
            !baseUrl.contains("openapi.alipan.com", ignoreCase = true)
        val hasAliyunToken = creds.token.isNotBlank()
        require(hasAliyunToken || hasNasUrl) { "SOURCE_CONFIG_REQUIRED" }
        val allowedExts = source.endpoints.supportedExtensions.toSet()

        if (hasAliyunToken) {
            runCatching {
                val driveId = fetchAliyunDriveId(creds.token)
                val q = query.trim().replace("\"", "\\\"")
                val searchQuery = if (q.isNotEmpty()) {
                    "category = \"audio\" and name match \"$q\""
                } else {
                    "category = \"audio\""
                }
                val raw = httpPostJson(
                    "$ALIYUN_OPENAPI_BASE/adrive/v1.0/openFile/search",
                    JSONObject()
                        .put("drive_id", driveId)
                        .put("query", searchQuery)
                        .put("limit", 40),
                    aliyunBearerHeaders(creds.token),
                )
                val items = JSONObject(raw).optJSONArray("items") ?: JSONArray()
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    if (item.optString("type") != "file") continue
                    val fileId = item.optString("file_id").trim()
                    val name = item.optString("name").trim()
                    if (fileId.isEmpty() || name.isEmpty()) continue
                    val ext = name.substringAfterLast('.', "").lowercase()
                    if (ext !in allowedExts && item.optString("category") != "audio") continue
                    val (artist, title) = parseAudioFileName(name, "阿里云盘")
                    val streamUri = buildWorkshopStreamUri(pluginId, "aliyun", mapOf("driveId" to driveId, "fileId" to fileId))
                    results.add(
                        WorkshopTrackResult(
                            id = fileId,
                            title = title,
                            artist = artist,
                            album = "阿里云盘",
                            durationMs = 0L,
                            streamUrl = streamUri,
                        ),
                    )
                }
            }
        }
        if (hasNasUrl) {
            runCatching {
                val songs = scanWebDavSongs(pluginId, source, baseUrl, creds, maxFiles = 120, maxDepth = 3)
                val filter = query.trim().lowercase()
                songs.filter { s ->
                    filter.isEmpty() ||
                        s.title.lowercase().contains(filter) ||
                        s.artist.lowercase().contains(filter) ||
                        s.album.lowercase().contains(filter) ||
                        s.fileName.lowercase().contains(filter)
                }.take(40).forEach { s ->
                    results.add(
                        WorkshopTrackResult(
                            id = s.uri,
                            title = s.title,
                            artist = s.artist,
                            album = s.album,
                            durationMs = s.duration,
                            streamUrl = s.uri,
                            artworkUrl = s.artwork,
                        ),
                    )
                }
            }
        }
        return results.distinctBy { it.streamUrl }
    }

    private fun scanAliyunDriveSongs(
        pluginId: String,
        source: WorkshopSourcePayload,
        creds: WorkshopSourceCredentials,
        maxFiles: Int = 500,
        maxDepth: Int = 4,
    ): List<Song> {
        val driveId = fetchAliyunDriveId(creds.token)
        val headers = aliyunBearerHeaders(creds.token)
        val allowedExts = source.endpoints.supportedExtensions.toSet()
        val startFolderId = creds.rootPath.trim().ifBlank { "root" }
        val queue = ArrayDeque<Triple<String, String, Int>>()
        queue.add(Triple(startFolderId, "阿里云盘/", 0))
        val songs = ArrayList<Song>()
        val seenIds = HashSet<String>()

        while (queue.isNotEmpty() && songs.size < maxFiles) {
            val (folderId, relPath, depth) = queue.removeFirst()
            var marker = ""
            var page = 0
            do {
                val req = JSONObject()
                    .put("drive_id", driveId)
                    .put("parent_file_id", folderId)
                    .put("limit", 100)
                if (marker.isNotEmpty()) req.put("marker", marker)
                val raw = httpPostJson("$ALIYUN_OPENAPI_BASE/adrive/v1.0/openFile/list", req, headers)
                val root = JSONObject(raw)
                val items = root.optJSONArray("items") ?: JSONArray()
                for (i in 0 until items.length()) {
                    if (songs.size >= maxFiles) break
                    val item = items.optJSONObject(i) ?: continue
                    val type = item.optString("type")
                    val fileId = item.optString("file_id").trim()
                    val name = item.optString("name").trim()
                    if (fileId.isEmpty() || name.isEmpty()) continue
                    if (type == "folder") {
                        if (depth < maxDepth) {
                            queue.add(Triple(fileId, "$relPath$name/", depth + 1))
                        }
                    } else if (type == "file") {
                        val ext = name.substringAfterLast('.', "").lowercase()
                        if (ext !in allowedExts && item.optString("category") != "audio") continue
                        if (!seenIds.add(fileId)) continue
                        val folderName = relPath.trimEnd('/').substringAfterLast('/', "阿里云盘")
                        val (artist, title) = parseAudioFileName(name, folderName)
                        val streamUri = buildWorkshopStreamUri(pluginId, "aliyun", mapOf("driveId" to driveId, "fileId" to fileId))
                        songs.add(
                            Song(
                                id = stableWorkshopSongId(pluginId, fileId),
                                title = title,
                                artist = artist,
                                album = folderName.ifBlank { "阿里云盘" },
                                duration = 0L,
                                uri = streamUri,
                                relativePath = LibraryFilter.normalize(relPath),
                                added = System.currentTimeMillis() / 1000L,
                                cloud = false,
                                volume = "workshop:$pluginId",
                                provider = "workshop:$pluginId",
                                fileName = name,
                            ),
                        )
                    }
                }
                marker = root.optString("next_marker").trim()
                page++
            } while (marker.isNotEmpty() && page < 10 && songs.size < maxFiles)
        }
        return songs
    }

    private fun scanWebDavSongs(
        pluginId: String,
        source: WorkshopSourcePayload,
        baseUrl: String,
        creds: WorkshopSourceCredentials,
        maxFiles: Int = 500,
        maxDepth: Int = 4,
    ): List<Song> {
        val allowedExts = source.endpoints.supportedExtensions.toSet()
        val origin = extractOrigin(baseUrl)
        val nasRootPath = creds.nasRootPath ?: creds.rootPath
        val rootStartUrl = if (nasRootPath.isNotBlank() && !nasRootPath.equals("root", ignoreCase = true)) {
            val cleanSub = nasRootPath.trim().trimStart('/')
            "${baseUrl.trimEnd('/')}/$cleanSub"
        } else {
            baseUrl
        }
        val rootLabel = source.displayName.ifBlank { "NAS" }
        val queue = ArrayDeque<Triple<String, String, Int>>()
        val visitedDirs = HashSet<String>()
        val normalizedStart = rootStartUrl.trimEnd('/') + "/"
        visitedDirs.add(normalizedStart)
        queue.add(Triple(normalizedStart, "$rootLabel/", 0))

        val songs = ArrayList<Song>()
        val seenFiles = HashSet<String>()
        val responseRegex = Regex("<(?:[a-zA-Z0-9_-]+:)?response[^>]*>([\\s\\S]*?)</(?:[a-zA-Z0-9_-]+:)?response>", RegexOption.IGNORE_CASE)
        val hrefRegex = Regex("<(?:[a-zA-Z0-9_-]+:)?href[^>]*>([^<]+)</(?:[a-zA-Z0-9_-]+:)?href>", RegexOption.IGNORE_CASE)
        val collectionRegex = Regex("<(?:[a-zA-Z0-9_-]+:)?collection\\s*/?>", RegexOption.IGNORE_CASE)

        while (queue.isNotEmpty() && songs.size < maxFiles) {
            val (dirUrl, relPath, depth) = queue.removeFirst()
            val propfindBody = """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:displayname/><d:getcontentlength/></d:prop></d:propfind>"""
                .toRequestBody("application/xml; charset=utf-8".toMediaType())
            val reqBuilder = Request.Builder()
                .url(dirUrl)
                .method("PROPFIND", propfindBody)
                .header("Depth", "1")
                .header("User-Agent", "AuraPlayer-Workshop/1.0")
            val target = dirUrl.toHttpUrlOrNull() ?: continue
            sourceHeaders(source, creds, target, webDav = true).forEach { (name, value) -> reqBuilder.header(name, value) }
            val xml = runCatching {
                http.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful && resp.code != 207) throw IllegalStateException("HTTP ${resp.code}")
                    resp.body?.string().orEmpty()
                }
            }.getOrElse { err ->
                if (depth == 0) throw err else continue
            }

            val currentDirTrimmed = dirUrl.trimEnd('/')
            for (respMatch in responseRegex.findAll(xml)) {
                if (songs.size >= maxFiles) break
                val block = respMatch.groupValues[1]
                val rawHref = hrefRegex.find(block)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                if (rawHref.isEmpty()) continue
                val fullUrl = when {
                    rawHref.startsWith("http://", ignoreCase = true) || rawHref.startsWith("https://", ignoreCase = true) -> rawHref
                    rawHref.startsWith("/") -> "$origin$rawHref"
                    else -> "$currentDirTrimmed/$rawHref"
                }
                val fullTrimmed = fullUrl.trimEnd('/')
                if (fullTrimmed.equals(currentDirTrimmed, ignoreCase = true)) continue
                val isDir = rawHref.endsWith("/") || collectionRegex.containsMatchIn(block)
                val segment = fullTrimmed.substringAfterLast('/')
                val decodedName = runCatching { URLDecoder.decode(segment, "UTF-8") }.getOrDefault(segment)
                if (isDir) {
                    val nextDir = "$fullTrimmed/"
                    if (depth < maxDepth && visitedDirs.add(nextDir)) {
                        queue.add(Triple(nextDir, "$relPath$decodedName/", depth + 1))
                    }
                    continue
                }
                val ext = decodedName.substringAfterLast('.', "").lowercase()
                if (ext !in allowedExts) continue
                if (!seenFiles.add(fullUrl)) continue
                val folderName = relPath.trimEnd('/').substringAfterLast('/', rootLabel)
                val (artist, title) = parseAudioFileName(decodedName, folderName)
                val streamUri = buildWorkshopStreamUri(pluginId, "webdav", mapOf("url" to fullUrl))
                songs.add(
                    Song(
                        id = stableWorkshopSongId(pluginId, fullUrl),
                        title = title,
                        artist = artist,
                        album = folderName.ifBlank { rootLabel },
                        duration = 0L,
                        uri = streamUri,
                        relativePath = LibraryFilter.normalize(relPath),
                        added = System.currentTimeMillis() / 1000L,
                        cloud = false,
                        volume = "workshop:$pluginId",
                        provider = "workshop:$pluginId",
                        fileName = decodedName,
                    ),
                )
            }
        }
        return songs
    }

    private fun parseAudioFileName(fileName: String, fallbackArtist: String): Pair<String, String> {
        val base = fileName.substringBeforeLast('.').trim()
        val sep = when {
            " - " in base -> " - "
            " – " in base -> " – "
            else -> null
        }
        if (sep != null) {
            val left = base.substringBefore(sep).trim()
            val right = base.substringAfter(sep).trim()
            if (left.isNotEmpty() && right.isNotEmpty()) return left to right
        }
        return fallbackArtist.ifBlank { "未知艺术家" } to base.ifBlank { fileName }
    }

    private fun buildWorkshopStreamUri(pluginId: String, mode: String, params: Map<String, String>): String {
        val query = buildString {
            append("mode=").append(URLEncoder.encode(mode, "UTF-8"))
            params.forEach { (key, value) ->
                append('&').append(URLEncoder.encode(key, "UTF-8")).append('=').append(URLEncoder.encode(value, "UTF-8"))
            }
        }
        return "aura://workshop/$pluginId?$query"
    }

    private fun stableWorkshopSongId(pluginId: String, uniqueKey: String): Long {
        var h = 1125899906842597L
        val combined = "$pluginId::$uniqueKey"
        for (ch in combined) h = 31L * h + ch.code.toLong()
        return (h and 0x3FFFFFFFFFFFFFFFL) or 0x2000000000000000L
    }
}
