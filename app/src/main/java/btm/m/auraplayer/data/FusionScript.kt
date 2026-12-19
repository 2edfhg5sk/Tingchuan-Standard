package btm.m.auraplayer.data

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.coroutines.resume

/** One ephemeral, network-isolated renderer per invocation. Only the bounded native request broker can reach the network. No Java bridge or filesystem. */
internal object FusionScript {
    private val lock = Mutex()
    private val turns = SourceTurns()
    // No media address or title is shared with a download. Only a short-lived ranking hint.
    private val hints = SampleHints()
    private const val SCHEMA = 268
    private val cachedAdapter = java.util.concurrent.atomic.AtomicReference<String?>()
    internal fun lane(song:Song,purpose:String) = purpose+":"+song.key
    internal fun schedule(c:Context, song:Song, lane:String, rows:List<Source>, save:Boolean=false,level:String?=null):List<Source> {
        val pin=preferredKey(c)
        val now=System.currentTimeMillis()
        val store=prefs(c)
        val purpose=if(save)level?.let{"download:"+it} else null
        val cooling=rows.filter {
            rank(store.getLong("miss."+it.key,0L),now)>0 ||
                ((!save || level!=null) && rank(store.getLong(outcomeKey(song,it,purpose),0L),now)>0)
        }.mapTo(hashSetOf()) { it.key }
        val ranked=ScheduleStore.ranked(c,song,save,rows,pin,cooling)
        return turns.order(lane,ranked,if(ScheduleStore.custom(c)?.covers(MixRank.source(song),save)==true)null else pin)
    }
    internal fun resetSchedule()=turns.reset()
    internal fun began(lane:String,source:Source) = turns.start(lane,source.key)
    internal fun won(lane:String) = turns.clear(lane)
    private val recentTiers = TierWindow<Song>()
    private val foreground = java.util.concurrent.atomic.AtomicInteger()
    internal fun publicIp(ip: java.net.InetAddress): Boolean {
        if (ip.isLoopbackAddress || ip.isSiteLocalAddress || ip.isLinkLocalAddress || ip.isAnyLocalAddress || ip.isMulticastAddress) return false
        val bytes = ip.address
        if (bytes.size == 16) {
            val prefix = ((bytes[0].toInt() and 255) shl 8) or (bytes[1].toInt() and 255)
            val subnet = ((bytes[2].toInt() and 255) shl 8) or (bytes[3].toInt() and 255)
            return prefix in 0x2000..0x3fff && prefix != 0x2002 && !(prefix==0x2001 && (subnet<0x200 || subnet==0xdb8))
        }
        val a = bytes[0].toInt() and 255; val b = bytes[1].toInt() and 255
        val d=bytes[2].toInt() and 255
        return a in 1..223 && !(a==192 && b==0 && (d==0 || d==2)) && !(a==198 && b==51 && d==100) && !(a==203 && b==0 && d==113) && !(a==100 && b in 64..127) && !(a==198 && b in 18..19)
    }
    internal val client = okhttp3.OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
        .callTimeout(8,java.util.concurrent.TimeUnit.SECONDS).dns(object: okhttp3.Dns {
            override fun lookup(hostname:String):List<java.net.InetAddress> = java.net.InetAddress.getAllByName(hostname).toList().also {
                if (it.isEmpty() || !it.all(::publicIp)) throw java.net.UnknownHostException()
            }
        }).build()
    internal fun audioRequest(old:okhttp3.Request,location:String):okhttp3.Request {
        val url=old.url.resolve(location) ?: throw java.io.IOException("INVALID_REDIRECT")
        if(old.method!="GET" || !permitted(url.toString())) throw java.io.IOException("INVALID_REDIRECT")
        return okhttp3.Request.Builder().url(url).apply {
            old.header("Range")?.let { header("Range",it) }
            header("Accept-Encoding","identity")
        }.build()
    }
    // Only an HTTPS resolver may delegate one final media GET to a public IPv4 CDN.
    // IP literals bypass OkHttp DNS, so check their bytes here too. Never carry ambient headers.
    internal fun audioRedirect(old:okhttp3.Request,location:String): okhttp3.Request {
        fun reject():Nothing = throw java.io.IOException("INVALID_REDIRECT")
        if(!old.url.isHttps || old.method!="GET" || location.length !in 1..4096 || location.any { it<' ' }) reject()
        val resolved = old.url.resolve(location) ?: reject()
        if(resolved.scheme=="http" && resolved.port==46000) {
            val parts=resolved.host.split('.')
            if(parts.size!=4 || parts.any { it.length !in 1..3 || it.any { c -> c !in '0'..'9' } || it.toInt() !in 0..255 }) reject()
            val address=java.net.InetAddress.getByAddress(parts.map { it.toInt().toByte() }.toByteArray())
            if(!publicIp(address) || resolved.username.isNotEmpty() || resolved.password.isNotEmpty() || resolved.fragment!=null) reject()
            return okhttp3.Request.Builder().url(resolved).apply {
                old.header("Range")?.takeIf { it.matches(Regex("bytes=[0-9]{1,18}-[0-9]{0,18}")) }?.let { header("Range",it) }
                header("Accept-Encoding","identity")
            }.build()
        }
        val secure = mediaLink(resolved.toString()) ?: reject()
        if (secure == old.url) throw java.io.IOException("REDIRECT_LOOP")
        return audioRequest(old,secure.toString())
    }
    internal fun validAudioPrefix(bytes:ByteArray):Boolean {
        if (bytes.size < 12) return false
        val tag=String(bytes,0,4,Charsets.ISO_8859_1)
        return tag.startsWith("ID3") || tag in setOf("fLaC","OggS","FORM","RIFF") ||
            String(bytes,4,4,Charsets.ISO_8859_1)=="ftyp" ||
            (bytes[0].toInt() == -1 && (bytes[1].toInt() and 0xe0) == 0xe0)
    }
    internal val audioClient by lazy {
        client.newBuilder().addInterceptor { chain ->
            var request=audioRequest(chain.request(),chain.request().url.toString())
            var response=chain.proceed(request)
            var hops=0
            while(response.code in setOf(301,302,303,307,308)) {
                val location=response.header("Location")
                response.close()
                if(++hops>3 || location.isNullOrBlank()) throw java.io.IOException("INVALID_REDIRECT")
                request=audioRedirect(request,location)
                response=chain.proceed(request)
            }
            if (!request.url.isHttps) {
                try {
                    val mime=response.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
                    val first=response.code==200 || (request.header("Range") ?: "bytes=0-").startsWith("bytes=0-")
                    if(response.code !in listOf(200,206) || (response.body?.contentLength() ?: -1L)>268435456L ||
                        !(mime.startsWith("audio/") || mime in listOf("application/octet-stream","video/mp4","application/ogg")) ||
                        (first && !validAudioPrefix(response.peekBody(16).bytes()))) throw java.io.IOException("INVALID_AUDIO")
                } catch(e:Exception) { response.close();throw e }
            }
            response
        }.build()
    }
    private fun prefs(c: Context) = c.getSharedPreferences("fusion.script",0)
    data class Source(val key:String, val name:String, val kind:String, val enabled:Boolean, val configured:Boolean = false, val httpConsent:Boolean = false) {
        val tag get() = "script:$key"
        // Migrate the exact unconfigured v1.5.0 template even when imported before this update.
        val wanTemplate get() = key == WAN_TEMPLATE
        val needsKey get() = if (wanTemplate) !configured else kind == "洛雪 · 待配置"
        val ready get() = enabled && !needsKey
        // kind is persisted at import and may still say "待配置" after vault setup.
        val adapterKind get() = if (kind == "洛雪候选" || (wanTemplate && configured)) "洛雪" else kind
    }
    internal fun permitted(raw:String):Boolean {
        val u=raw.toHttpUrlOrNull() ?: return false
        return u.isHttps && u.port==443 && u.username.isEmpty() && u.password.isEmpty() && validHost(u.host)
    }
    // Media entry URLs always use TLS. Only audioRedirect may allow a final HTTP hop.
    internal fun mediaLink(raw:String):okhttp3.HttpUrl? {
        if(raw.length !in 10..4096 || raw.any { it<' ' }) return null
        val parsed=raw.toHttpUrlOrNull() ?: return null
        val link=when {
            parsed.isHttps -> parsed
            parsed.scheme=="http" && parsed.port==80 -> parsed.newBuilder().scheme("https").port(443).build()
            else -> return null
        }
        return link.takeIf { permitted(it.toString()) }
    }
    private val keyPattern = Regex("[a-f0-9]{64}")
    private fun file(c:Context,k:String):java.io.File {
        require(k.matches(keyPattern))
        return java.io.File(java.io.File(c.noBackupFilesDir,"sources"),k)
    }
    fun validHost(h:String) = h.length<=253 && h.contains('.') && !h.endsWith(".local") && h.substringAfterLast('.').matches(Regex("[a-z]{2,24}")) &&
        h.split('.').all { it.matches(Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")) }
    fun digest(code:String) = java.security.MessageDigest.getInstance("SHA-256").digest(code.toByteArray()).joinToString("") { "%02x".format(it) }
    private const val WAN_TEMPLATE = "3035916d00df1a4c44e5cd19fb00ee7f7b3da0cca6847e2df55c152146c3b4a7"
    private const val PLACEHOLDER = "CHORAVIA_WAN_LOCAL"
    private fun wanVault(c: Context) = SecureSession(c,"choravia.wan.v1","choravia.wan.v1")
    internal fun validWanKey(value: String) = value.length in 1..256 && value.all { it.code in 33..126 }

    @Synchronized fun setHttpConsent(c:Context,source:Source,allow:Boolean):Boolean {
        if(source !in sources(c) || (allow && !SourceRepair.supportsHttp(source)))return false
        if(source.httpConsent==allow)return true
        val k=source.key
        val editor=prefs(c).edit()
        if(allow)editor.putBoolean("httpConsent.$k",true) else editor.remove("httpConsent.$k")
        for(prefix in listOf("probe","report","reportTime","checked","miss")) editor.remove("$prefix.$k")
        editor.apply()
        capabilities.remove(k)
        recentTiers.invalidate(k)
        hints.forget(k)
        registry=null
        return true
    }

    @Synchronized fun configureWan(c: Context, source: Source, value: String) {
        require(source.wanTemplate && source in sources(c))
        val vault = wanVault(c)
        if (value.isEmpty()) vault.clear() else {
            require(validWanKey(value))
            vault.save(value)
            check(vault.read() == value)
        }
        capabilities.remove(source.key)
        recentTiers.invalidate(source.key);hints.forget(source.key)
        val editor = prefs(c).edit()
        for (prefix in listOf("probe","report","reportTime","checked","miss")) editor.remove("$prefix.${source.key}")
        names.keys.forEach { editor.remove("measured.${source.key}.$it") }
        pKeys(c,source.key).forEach { editor.remove(it) }
        editor.apply()
        registry = null
    }
    internal fun wanEndpointAllowed(host: String, scheme: String, port: Int, keys: List<String>) =
        host == "api.vsaa.cn" && scheme == "https" && port == 443 && keys == listOf(PLACEHOLDER)

    private val blankWanKey = Regex("""(?m)^\s*const\s+API_KEY\s*=\s*(?:"\s*"|'\s*')\s*;?\s*(?://.*)?$""")
    fun format(code:String) = when {
        code.contains("@name 万象音乐源") && code.contains("api.vsaa.cn") &&
            code.contains("EVENT_NAMES") && code.contains("inited") && blankWanKey.containsMatchIn(code) -> "洛雪 · 待配置"
        code.contains("EVENT_NAMES") && code.contains("inited") -> "洛雪"
        (code.contains("module.exports") || code.contains("exports.")) && (code.contains("getMediaSource") || code.contains("getLyric")) -> "MusicFree"
        code.contains("@name") && code.contains("@version") && (
            (code.contains("EVENT_NAMES") && code.contains("request")) ||
            (code.contains("@author") && code.contains("@description") && code.contains("lx"))) -> "洛雪候选"
        else -> error("format")
    }
    // Keys are content digests. Source removal, key changes and disable already
    // invalidate their own entries. Reordering or importing must not flush other tracks.
    private var registry: List<Source>? = null
    @Synchronized fun setEnabled(c: Context, keys: Set<String>, enabled: Boolean): Int {
        val changed = sources(c).filter { it.key in keys && it.enabled != enabled && (!enabled || !it.needsKey) }
        if (changed.isNotEmpty()) {
            val editor = prefs(c).edit()
            changed.forEach {
                editor.putBoolean("on."+it.key,enabled)
                if(!enabled){recentTiers.invalidate(it.key);hints.forget(it.key)}
            }
            editor.apply()
            registry = null
        }
        return changed.size
    }
    @Synchronized fun sources(c:Context):List<Source> {
        registry?.let { return it }
        val p=prefs(c)
        // Keep previously saved switches, including an explicit opt-out.
        p.getString("code",null)?.let { old ->
            val k=digest(old)
            p.edit().putString("order",k).putString("code.$k",old).putString("name.$k","原有脚本")
                .putString("kind.$k",p.getString("kind",null))
                .putBoolean("on.$k",true).remove("code").remove("host").remove("kind").apply()
        }
        val rows = p.getString("order",null).orEmpty().split(',').filter { it.matches(keyPattern) && (p.contains("code.$it") || file(c,it).isFile) }.distinct().map { k ->
            Source(k,p.getString("name.$k",null).orEmpty(),p.getString("kind.$k",null).orEmpty(),p.getBoolean("on.$k",true), k == WAN_TEMPLATE && wanVault(c).read().isNotEmpty(), p.getBoolean("httpConsent.$k",false))
        }
        registry = rows
        return rows
    }
    fun label(c: Context) = sources(c).let { if (it.isEmpty()) "未导入" else "已启用 ${it.count { s -> s.ready }}/${it.size}" }
    fun preferredKey(c:Context) = prefs(c).getString("preferred.source",null)
    fun clearPreferred(c:Context) { prefs(c).edit().remove("preferred.source").apply() }

    @Synchronized fun edit(c:Context,source:Source,enable:Boolean?=null,first:Boolean=false,remove:Boolean=false):Boolean {
        val list=sources(c);if (source !in list) return false
        val k=source.key;val e=prefs(c).edit()
        if (enable == true && source.needsKey) return false
        if(remove || enable==false) {recentTiers.invalidate(k);hints.forget(k)}
        if(remove)rateLimitedUntil.remove(k)
        enable?.let { e.putBoolean("on.$k",it) }
        if (first && !remove && source.ready) e.putString("preferred.source",k)
        if (remove && preferredKey(c)==k) e.remove("preferred.source")
        if (first || remove) {
            val rest=list.map { it.key }-k
            e.putString("order",(if (remove) rest else listOf(k)+rest).joinToString(","))
            if(remove) {
                if (source.wanTemplate) wanVault(c).clear()
                capabilities.remove(k)
                e.remove("reportTime.$k").remove("probe.$k").remove("checked.$k").remove("report.$k").remove("miss.$k")
                pKeys(c,k).forEach { e.remove(it) }
                names.keys.forEach { e.remove("measured.$k.$it") }
            }
            if (remove) listOf("code","host","on","name","kind","httpConsent").forEach { e.remove("$it.$k") }
        }
        e.apply(); registry = null; if(remove) file(c,k).delete();return true
    }
    fun install(c:Context,uri:Uri):Boolean {
        require(uri.scheme=="content")
        val bytes=requireNotNull(c.contentResolver.openInputStream(uri)).use { it.readNBytes(4194305) }
        require(bytes.size in 20..4194304)
        val code=bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        val kind=format(code); val k=digest(code)
        val baseName=Regex("@name[ \t]+([^\r\n*]{1,48})").find(code)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.take(48) ?: kind
        val version=Regex("@version[ \t]+([0-9][0-9.a-zA-Z_-]{0,23})").find(code.take(8192))?.groupValues?.get(1)
        val name=if(version!=null && version !in baseName) "$baseName v$version" else baseName
        synchronized(this) {
            val list=sources(c); if(list.any { it.key == k }) return false
            val target=file(c,k)
            target.parentFile!!.mkdirs()
            target.writeText(code)
            check(prefs(c).edit().putString("order",(list.map { it.key }+k).joinToString(",")).putString("kind.$k",kind)
                .putString("name.$k",name).putBoolean("on.$k",true).remove("httpConsent.$k").commit())
            registry = list + Source(k, name, kind, true)
        }
        return true
    }
    private class BlockedHttp:Exception()
    private suspend fun request(c:Context, raw:String, source:Source, item:JSONObject): String = withContext(Dispatchers.IO) {
        val url = raw.takeIf { it.length <= 3072 }?.toHttpUrlOrNull() ?: error("URL")
        require(source.ready && source in sources(c))
        val headers = item.optJSONObject("headers")
        if(url.isHttps) require(permitted(raw)) else {
            val supplied=headers?.keys()?.asSequence()?.associateWith { headers.opt(it) as? String ?: throw BlockedHttp() }.orEmpty()
            if(!SourceRepair.httpAllowed(source,url,item.optString("method"),supplied,item.optString("body")))throw BlockedHttp()
        }
        // The WebView only handles a marker. Attach the user-provided key on
        // the native HTTPS request to the exact host of the pinned template.
        val target = if (source.wanTemplate) {
            require(source.ready && wanEndpointAllowed(url.host,url.scheme,url.port,url.queryParameterValues("key").filterNotNull()) &&
                url.queryParameterValues("key").size == 1)
            val value = wanVault(c).read()
            require(validWanKey(value))
            url.newBuilder().setQueryParameter("key",value).build()
        } else url
        val request=okhttp3.Request.Builder().url(target)
        if (item.optString("method")=="POST") {
            val body=item.getString("body").toByteArray()
            require(body.size<=65536)
            val type=if(item.optBoolean("form")) "application/x-www-form-urlencoded" else "application/json"
            request.post(body.toRequestBody(type.toMediaType()))
        }
        // Even for individually approved HTTP, never attach HTTPS-only client headers.
        val safeHeaders=listOf("user-agent","accept","accept-language")
        val allowedHeaders=if(url.isHttps) safeHeaders+listOf("x-client","x-token","x-license") else safeHeaders
        for (name in allowedHeaders) {
            val value=headers?.opt(name) as? String ?: continue
            if (value.length in 1..1024 && value.all { it.code in 32..126 }) request.header(name,value)
        }
        if(headers!=null && !source.wanTemplate){
            val fields=SourceRepair.fields.mapNotNull { k -> (headers.opt(k) as? String)?.let { k to it } }.toMap()
            SourceRepair.metadata(source.adapterKind,fields).forEach { (k,v) -> request.header(k,v) }
        }
        if(!url.isHttps && source !in sources(c))throw BlockedHttp()
        val call=client.newCall(request.build())
        val hook=CoroutineScope(currentCoroutineContext()).launch(start=CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
        try { call.execute().use { response ->
            val body = response.peekBody(524289).bytes(); require(body.size <= 524288)
            // Limit the script bridge to non-credential response metadata.
            val metadata = JSONObject()
            response.header("Content-Type")?.takeIf { value ->
                value.length in 1..256 && value.all { it.code in 32..126 }
            }?.let { metadata.put("content-type", it) }
            response.header("Content-Length")?.toLongOrNull()?.takeIf { it >= 0L }
                ?.let { metadata.put("content-length", it.toString()) }
            JSONObject().put("body",body.toString(Charsets.UTF_8)).put("status",response.code)
                .put("headers", metadata).toString()
        } } finally { hook.cancel() }
    }
    private suspend fun WebView.eval(js: String) = suspendCancellableCoroutine<String> { cont ->
        evaluateJavascript(js) { if (cont.isActive) cont.resume(it ?: "null") }
    }
    fun candidates(list:List<Source>,skip:Set<String>) = list.filter { it.ready && it.tag !in skip }
    // Background hints are best effort. Do not alter a source's failure score, or
    // hold the renderer when the current track needs it.
    private fun autoKey(c:Context,song:Song,source:Source):TierWindow.Key {
        val pref=btm.m.auraplayer.playback.PlaybackPreferences(c)
        val cap=if(NetworkTrafficPolicy.isMetered(c)) pref.cellularQuality else null
        val level=SourceQuality.autoKey(preference(c,song,pref),cap)
        return TierWindow.Key(song.key,song.duration,source.key,level)
    }
    // Same track, duration, network cap and tier. Never expose a playback URL to downloads.
    internal fun warmInput(c:Context,song:Song,origin:Song=song):Song? {
        val rule=ScheduleStore.ruleTrack(c,song,origin)
        val now=android.os.SystemClock.elapsedRealtime()
        val pref=btm.m.auraplayer.playback.PlaybackPreferences(c)
        val cap=if(NetworkTrafficPolicy.isMetered(c)) pref.cellularQuality else null
        val level=SourceQuality.autoKey(preference(c,song,pref),cap)
        val preferred=preferredKey(c)
        val list=ScheduleStore.ranked(c,rule,false,sources(c).filter { it.ready &&
            capabilities[it.key]?.containsKey(platform(song,it))!=false },preferred)
        val quick=RoutePolicy.fast(c,song)
        fun hit(source:Source):Song? {
            if(!source.ready || capabilities[source.key]?.containsKey(platform(song,source))==false)return null
            return recentTiers.hit(TierWindow.Key(song.key,song.duration,source.key,level),now)
                ?: if(quick) recentTiers.anyAuto(song.key,song.duration,source.key,cap?.level ?: "follow",now) else null
        }
        if(ScheduleStore.explicit(c,rule))return list.firstOrNull()?.let(::hit)
        list.firstOrNull{it.key==preferred && it.ready}?.let {
            val cached=hit(it)
            // An explicit preference is a priority, not an exclusive source.
            if(cached!=null)return cached
        }
        return list.firstNotNullOfOrNull(::hit)
    }
    suspend fun warmAvailable(c:Context,song:Song,lateSoda:Boolean=false):Boolean {
        if(song.vip || NetworkTrafficPolicy.isMetered(c))return false
        // A concurrent lyric / format probe should not cancel preloading for the whole song.
        // Leave the foreground renderer alone. The caller also bounds total warm-up time.
        val available = withTimeoutOrNull(900L) {
            while (foreground.get()>0 || lock.isLocked) delay(90)
            true
        } == true
        if (!available || NetworkTrafficPolicy.isMetered(c)) return false
        if(warmInput(c,song)!=null)return true
        val lane=lane(song,"play")
        val pool=withContext(Dispatchers.IO) { candidates(ordered(c,song),emptySet()) }
            .filter { capabilities[it.key]?.containsKey(platform(song,it))!=false }
        for(source in schedule(c,song,lane,pool).take(4)){
            if(foreground.get()>0 || lock.isLocked || source !in sources(c) || NetworkTrafficPolicy.isMetered(c))return false
            val key=autoKey(c,song,source)
            if(recentTiers.hit(key,android.os.SystemClock.elapsedRealtime())!=null)return true
            // Rotate only completed misses. A cancelled prefetch must not penalise
            // the next user-initiated play or mark a working provider unhealthy.
            var attempted=false
            val declared=capabilities[source.key]?.containsKey(platform(song,source))==true
            val window=when {
                lateSoda && song.provider==QS && RoutePolicy.get(c)==RoutePolicy.SMART &&
                    ScheduleStore.current(c).listed(QS,false,source.key) -> 5400L
                declared && song.isQq -> 3350L
                declared && song.provider==KG -> 2350L
                else -> 1650L
            }
            val hit=withTimeoutOrNull(window) {
                runOne(c,song,source,onStart={attempted=true})?.takeIf { playable(it) }
            }
            if(source !in sources(c) || key != autoKey(c,song,source))return false
            if (hit==null) {
                if (attempted && foreground.get()==0) began(lane,source)
                continue
            }
            recentTiers.remember(key,hit,android.os.SystemClock.elapsedRealtime())
            won(lane)
            return true
        }
        return false
    }
    suspend fun resolve(c:Context, song:Song, skip:Set<String> = emptySet(), only:Source?=null,
                        budgetMs:Long = if (only == null) 8000L else 12000L,origin:Song=song):Song? {
        val rule=ScheduleStore.ruleTrack(c,song,origin)
        foreground.incrementAndGet()
        try {
            val deadline = android.os.SystemClock.elapsedRealtime() + budgetMs
            return withTimeoutOrNull(budgetMs) outer@{
                val lane=lane(song,"play")
                val pool = candidates(withContext(Dispatchers.IO) { ordered(c,song) },skip).filter { source ->
                    if (only != null) source == only
                    else capabilities[source.key]?.let { platform(song,source) in it } ?: true
                }
                val scheduled=if(only!=null) pool else schedule(c,rule,lane,pool)
                // A verified, preheated candidate must not wait behind cold probes.
                // Keep explicit preference first; each hit is still range-checked below.
                val stamp=android.os.SystemClock.elapsedRealtime()
                val preferred=preferredKey(c)
                val list=if(scheduled.size<2 || ScheduleStore.explicit(c,rule))scheduled else {
                    val pref=btm.m.auraplayer.playback.PlaybackPreferences(c)
                    val cap=if(NetworkTrafficPolicy.isMetered(c))pref.cellularQuality else null
                    val level=SourceQuality.autoKey(preference(c,song,pref),cap)
                    val warm=scheduled.filter { recentTiers.hit(TierWindow.Key(song.key,song.duration,it.key,level),stamp)!=null }
                    if(warm.isEmpty())scheduled else scheduled.sortedBy { when {
                        it.key==preferred -> 0
                        it in warm -> 1
                        else -> 2
                    }}
                }
                // Do not spend the full rescue turn opening several unknown renderers
                // before matching a public recording. A later turn still rotates.
                // Eligibility is independent of the time left after the first turn.
                val quickRecovery=only==null && SourceRoute.allowRankedRecovery(
                    song.provider==QS, !song.vip, !ScheduleStore.explicit(c,rule),
                    c.getSharedPreferences("fusion.tools",0).getBoolean("match",true))
                val plan=ScheduleStore.current(c)
                val rankedRescue=quickRecovery && list.any { plan.listed(QS,false,it.key) }
                // Rotate among proven entries before unverified fallbacks.
                val attempts=if(!rankedRescue) list else list.sortedBy {
                    it.key!=preferred && !plan.listed(QS,false,it.key)
                }
                var coldAttempts=0
                var gaveRankedWindow=false
                for ((index,source) in attempts.withIndex()) {
                    ensureActive()
                    if(rankedRescue && source.key!=preferred && !plan.listed(QS,false,source.key) &&
                        coldAttempts++>=2)continue
                    val left = deadline - android.os.SystemClock.elapsedRealtime()
                    val declared=capabilities[source.key]?.containsKey(platform(song,source))==true
                    val slice=SourceRoute.rescueWindow(left,budgetMs,
                        SourceRoute.verifiedSlice(left,list.size-index,declared,index==0 && source.key==preferred),
                        !gaveRankedWindow && ((rankedRescue && plan.listed(QS,false,source.key)) ||
                            (song.isQq && !song.vip && only==null && plan.listed("qq",false,source.key))))
                    if (slice <= 0L) break
                    var started: Long? = null
                    val hit = try {
                        withTimeoutOrNull(slice) {
                            val key=autoKey(c,song,source)
                            val now=android.os.SystemClock.elapsedRealtime()
                            val cached=recentTiers.hit(key,now)
                            if(cached!=null && withTimeoutOrNull(550L){ playable(cached) }==true){
                                started=now
                                AppJournal.record(AppEvent.WARM_REUSED,MixRank.source(song))
                                cached
                            } else {
                                if(cached!=null) recentTiers.discard(key,cached)
                                runOne(c,song,source,onStart={ if(only==null) began(lane,source); started = android.os.SystemClock.elapsedRealtime() })
                                    ?.takeIf { playable(it) }
                                    ?.also { if(source in sources(c) && key == autoKey(c,song,source)) recentTiers.remember(key,it,android.os.SystemClock.elapsedRealtime()) }
                            }
                        }
                    } catch (e:CancellationException) { throw e } catch (_:Exception) { null }
                    ensureActive()
                    // Waiting for the shared renderer is not a failure of this source.
                    val start = started ?: continue
                    gaveRankedWindow=true
                    if (source !in sources(c)) continue
                    if (hit != null) {
                        won(lane)
                        rememberDelay(c,song,source,null,start)
                        return@outer hit
                    }
                    outcome(c,song,source,null,false)
                }
                null
            }
        } finally { foreground.decrementAndGet() }
    }
    // Check a short range before replacing a playing item. Keep the temporary redirect out of the queue.
    private val sampleClient by lazy { audioClient.newBuilder().callTimeout(3,java.util.concurrent.TimeUnit.SECONDS).build() }
    // Keep the resolved address in this call only. The player still opens the catalogue URI.
    internal suspend fun officialCatalogRank(app:btm.m.auraplayer.AuraApplication, song:Song,
        level:btm.m.auraplayer.playback.StreamQuality):Int? {
        if(!song.isCatalog || !ManualQuality.needsVerification(song.provider) || song.duration<=0 || level !in CatalogClient.qualities) return null
        val request=android.net.Uri.parse(song.uri).buildUpon().appendQueryParameter("quality",level.level).build()
        if(request.pathSegments.firstOrNull()!=song.provider) return null
        val address=runInterruptible(Dispatchers.IO) { CatalogClient.resolve(app,request) }
        if(!permitted(address))return null
        var measured:Int?=null
        val ok=playable(song.copy(uri=address),measured={ measured=it })
        return measured.takeIf { ok }
    }
    private suspend fun playable(result:Song,quality:String?=null,note:(String)->Unit={},fallback:((String)->Unit)?=null,approximate:((Int)->Unit)?=null,measured:((Int?)->Unit)?=null):Boolean = withContext(Dispatchers.IO) {
        val request=okhttp3.Request.Builder().url(result.uri).header("Range","bytes=0-4095").build()
        val call = sampleClient.newCall(request)
        val hook = launch(start=CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try { call.execute().use { response ->
            val total=if(response.code==206) response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() else response.body?.contentLength()
            if(response.code !in listOf(200,206)){note("音频服务 HTTP "+response.code);return@withContext false}
            val prefix=response.peekBody(if(fallback!=null || measured!=null)4096L else 64L).bytes()
            if(SourceRoute.shortSample(prefix,result.duration)){
                note("音频时长明显偏短，疑似片段");return@withContext false
            }
            if(SourceRoute.plausible(prefix,total ?: -1,result.duration,quality)){
                measured?.invoke(SourceRoute.approximateRank(prefix,total ?: -1,result.duration))
                // A valid reply need not match the requested encoding. Rank by the header
                // estimate when available; the decoder, not this estimate, owns the UI label.
                if ((approximate!=null || fallback!=null) && quality!=null) {
                    val estimate=SourceRoute.approximateRank(prefix,total ?: -1,result.duration)
                    if(estimate!=null && estimate!=SourceQuality.codeRank(quality)) {
                        approximate?.invoke(estimate)
                        if(AudioQuality.flacInfo(prefix)!=null) fallback?.invoke("实际为 FLAC，档位与请求不同")
                        else if(total!=null && total>0 && result.duration>0)
                            fallback?.invoke("估算约 "+(total.toDouble()*8/result.duration).toInt()+" kbps，与请求档位不同")
                    }
                }
                return@withContext true
            }
            val warning=SourceRoute.tierWarning(prefix,total ?: -1,result.duration,quality)
            if(warning!=null && fallback!=null){
                SourceRoute.approximateRank(prefix,total ?: -1,result.duration)?.let{approximate?.invoke(it)}
                fallback(warning);true
            }
            else if(warning!=null && approximate!=null){
                val estimate=SourceRoute.approximateRank(prefix,total ?: -1,result.duration)
                if(estimate==null)false else {approximate(estimate);true}
            }
            else {note(warning ?: "音频头无效或文件疑似不完整");false}
        } } catch (_:java.net.UnknownHostException){note("音频域名未解析或返回非公网地址");false}
          catch (_:javax.net.ssl.SSLException){note("音频 TLS 连接失败");false}
          catch (_:java.io.InterruptedIOException){note("音频连接超时");false}
          catch (_:java.io.IOException) { note("音频连接失败或重定向被拦截");false } finally { hook.cancel() }
    }
    internal data class PlaybackMatch(val song: Song, val code: String, val rank:Int)
    suspend fun nearestPlayback(c: Context, song: Song, target: btm.m.auraplayer.playback.StreamQuality,
                                active: String?, above: Int? = null, passMs:Long=4750L,origin:Song=song): PlaybackMatch? {
        val rule=ScheduleStore.ruleTrack(c,song,origin)
        foreground.incrementAndGet()
        try {
            val lane=lane(song,"quality:"+target.level)
            val pool = withContext(Dispatchers.IO) {
                val now=System.currentTimeMillis()
                val store=prefs(c)
                val cap=if(NetworkTrafficPolicy.isMetered(c)) btm.m.auraplayer.playback.PlaybackPreferences(c).cellularQuality else null
                val preferred = preferredKey(c)
                ordered(c, song).sortedBy { source ->
                    val info=capabilities[source.key]
                    val play=info?.get(platform(song,source))?.play.orEmpty()
                    val codes=SourceQuality.choices(target,source.kind=="MusicFree",play,cap)
                    val usable=codes.filter { above==null || DefaultUpgrade.closer(above,SourceQuality.codeRank(it),target,cap) }
                    // Do not prioritize a provider for 320k just because it recently
                    // served 128k. Rank against the closest permitted tier.
                    val prior=usable.firstOrNull()?.let { rank(store.getLong(outcomeKey(song,source,it),0),now) } ?: 0
                    val historyTier=usable.firstOrNull()
                    val exactProbe=historyTier!=null && hints.bonus(song.key,source.key,historyTier,android.os.SystemClock.elapsedRealtime())==9
                    val distance=usable.firstOrNull()?.let { DefaultUpgrade.distance(SourceQuality.codeRank(it)!!,target) } ?: 100
                    when {
                        !info.isNullOrEmpty() && platform(song,source) !in info -> 10000
                        source.key==preferred && usable.isNotEmpty() && (play.isEmpty() || DefaultUpgrade.bestSource(SourceQuality.codeRank(usable.first()),target)) -> -3000
                        info.isNullOrEmpty() && rank(store.getLong("miss."+source.key,0),now)>0 -> 8000
                        exactProbe -> distance - 2500
                        prior < 0 -> distance - 2000
                        prior > 0 -> 5000 + distance
                        else -> distance*10 + prior*5 + (if (source.tag==active) -2 else 0) + (if(play.isEmpty()) 1 else 0)
                    }
                }
            }
            val prefs = btm.m.auraplayer.playback.PlaybackPreferences(c)
            val orderedPool=schedule(c,rule,lane,pool.filter { source ->
                capabilities[source.key]?.containsKey(platform(song,source))!=false
            })
            // A preset learned at standard quality must not displace a closer declared
            // tier during a manual switch. Explicit lists remain in the user's order.
            val scheduled=if(ScheduleStore.explicit(c,rule)) orderedPool else {
                val cap=if(NetworkTrafficPolicy.isMetered(c)) prefs.cellularQuality else null
                orderedPool.sortedBy { source ->
                    val levels=capabilities[source.key]?.get(platform(song,source))?.play.orEmpty()
                    if(levels.isEmpty()) 5 else SourceQuality.priorityGap(target,source.kind=="MusicFree",levels,cap)
                }
            }
            // An exact hit from this song is stronger evidence than the last
            // successful lookup for another song on the same platform.
            val stamp=android.os.SystemClock.elapsedRealtime()
            val capNow=if(NetworkTrafficPolicy.isMetered(c)) prefs.cellularQuality else null
            val exact=scheduled.filter { source ->
                val levels=capabilities[source.key]?.get(platform(song,source))?.play.orEmpty()
                SourceQuality.choices(target,source.kind=="MusicFree",levels,capNow).any { code ->
                    DefaultUpgrade.bestSource(SourceQuality.codeRank(code),target) &&
                        recentTiers.hit(TierWindow.Key(song.key,song.duration,source.key,code),stamp)!=null
                }
            }
            val preferred=preferredKey(c)
            val sources=if(exact.isEmpty() || ScheduleStore.explicit(c,rule))scheduled else scheduled.sortedBy {
                when { it.key==preferred -> 0; it in exact -> 1; else -> 2 }
            }
            // The caller has a separate per-track deadline. Keep the best verified
            // candidate outside this timeout so a later slow resolver cannot erase it.
            fun keyFor(source:Source, code:String) = TierWindow.Key(song.key,song.duration,source.key,code)
            fun clock() = android.os.SystemClock.elapsedRealtime()
            var best: PlaybackMatch? = null
            var bestDistance = Int.MAX_VALUE
            withTimeoutOrNull(if (above == null) passMs.coerceIn(1000L,4750L) else 4050L) outer@{
                // Give several different sources a chance at the requested tier before
                // trying every alternative on a single source. Keep single-source behavior.
                val width = minOf(4, sources.size)
                val first = sources.take(width)
                val unavailable=mutableSetOf<String>()
                val tried = mutableSetOf<Pair<String,String>>()
                for ((slot,source) in (if(width > 1) first + sources else sources).withIndex()) {
                    if(source.key in unavailable)continue
                    val fastRound = width > 1 && slot < width
                    ensureActive()
                    // Resolve the capabilities once. A foreground probe must not wait for itself.
                    if (deferColdProbe(passMs,fastRound,source.key==preferred,
                        capabilities.containsKey(source.key), prefs(c).getLong("miss."+source.key,0),System.currentTimeMillis())) continue
                    val info = capabilities[source.key] ?: withTimeoutOrNull(if(fastRound) 950L else 2500L) {
                        inspect(c, source, interactive = true)
                    }
                    // A failed initialization is not a declaration of every quality.
                    // Retry a short first-pass timeout only in the longer round.
                    val meta = info?.get(platform(song, source)) ?: continue
                    val cap = if (NetworkTrafficPolicy.isMetered(c)) prefs.cellularQuality else null
                    val codes = SourceQuality.choices(target, source.kind == "MusicFree", meta?.play.orEmpty(), cap)
                    // Reserve time for other sources instead of letting one dead
                    // extension use all four quality attempts.
                    val until = clock() + SourceRoute.qualityWindow(passMs,fastRound && source.key != preferred,sources.size>1)
                    // Validate one known working fallback before spending the entire
                    // deadline on a slow lossless endpoint. Continue looking for
                    // a closer tier: the preflight is not a forced downgrade.
                    val usable = codes.filter { above == null || DefaultUpgrade.closer(above, SourceQuality.codeRank(it), target, cap) }
                    val now = System.currentTimeMillis()
                    val recent = usable.firstOrNull { recentTiers.hit(keyFor(source,it),clock()) != null }
                    val proven = recent ?: usable.firstOrNull { rank(prefs(c).getLong(outcomeKey(song,source,it),0), now) < 0 }
                    val attempts = if (proven == null || best != null) usable else
                        (usable.take(1) + proven + usable).distinct()
                    val orderedCodes = attempts.sortedBy { recentTiers.cooling(keyFor(source,it),clock()) }
                    for (code in SourceQuality.roundCodes(orderedCodes,fastRound,source.key,tried)) {
                        val key = keyFor(source,code)
                        // A failed probe is a scheduling hint, not a ban on the only viable route.
                        if (best != null && recentTiers.cooling(key,clock())) continue
                        val rank = SourceQuality.codeRank(code) ?: continue
                        if (above != null && !DefaultUpgrade.closer(above, rank, target, cap)) continue
                        // A source may return a better tier than declared. Probe within its existing time slice.
                        ensureActive()
                        if (source !in sources(c)) break
                        var reused = false
                        var launched=false
                        var approximate:Int?=null
                        val started = clock()
                        val result = try {
                            // Re-check the audio prefix even on a hit. Never extend the URL lifetime.
                            val cached = recentTiers.hit(key,started)
                            val valid = cached != null && until-started > 750L &&
                                withTimeoutOrNull(700L) { playable(cached,code,approximate={approximate=it}) } == true
                            if (valid) {
                                AppJournal.record(AppEvent.WARM_REUSED,MixRank.source(song))
                                reused = true
                                cached
                            } else {
                                if(cached!=null && until-started>750L)recentTiers.discard(key,cached)
                                approximate = null
                                val remaining = until - clock()
                                if (remaining <= 0L) break
                                withTimeoutOrNull(minOf(remaining,4500L)) { runOne(c, song, source, quality = code,onStart={launched=true;began(lane,source)},note={
                                    if(SourceRepair.fixedFailure(source.key,it)) unavailable.add(source.key)
                                })?.takeIf { playable(it,code,approximate={approximate=it}) } }
                            }
                        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                        ensureActive()
                        if (source !in sources(c)) break
                        if (launched || reused) tried.add(source.key to code)
                        if (approximate!=null) {
                            recentTiers.discard(key,result ?: continue)
                            outcome(c,song,source,code,false)
                        } else if (launched && !reused && (result != null || until-started >= 900L))
                            recentTiers.remember(key,result,clock())
                        if (result == null) {
                            if (launched && until - android.os.SystemClock.elapsedRealtime() > 0L)
                                outcome(c,song,source,code,false)
                            if(source.key in unavailable)break
                            continue
                        }
                        val observed=approximate ?: rank
                        if(cap!=null && observed>cap.ordinal)continue
                        if(above!=null && !DefaultUpgrade.closer(above,observed,target,cap))continue
                        val score=DefaultUpgrade.distance(observed,target)
                        if(score>=bestDistance)continue
                        // A working 128k fallback is not evidence this source delivers 320k.
                        outcome(c,song,source,code,approximate==null)
                        best = PlaybackMatch(result,code,observed)
                        bestDistance = score
                        if (DefaultUpgrade.bestSource(observed, target)) return@outer
                    }
                }
            }
            if(best?.let { DefaultUpgrade.bestSource(it.rank,target) } == true) won(lane)
            return best?.takeIf { candidate -> sources(c).any { it.ready && it.tag == candidate.song.provider } }
        } finally { foreground.decrementAndGet() }
    }
    internal fun sourceLevels(level:String, musicFree:Boolean):List<String> = when(level) {
        "standard" -> if(musicFree) listOf("standard") else listOf("128k")
        "higher", "exhigh" -> if(musicFree) listOf("high") else listOf("320k")
        "lossless" -> if(musicFree) listOf("super") else listOf("flac","flac24bit")
        "hires" -> if(musicFree) emptyList() else listOf("flac24bit")
        else -> emptyList()
    }
    // This checks a real audio prefix, not a MIME claim or the presence of an URL.
    // It never enqueues a song or labels the whole source dead after a one-song miss.
    suspend fun test(c:Context,song:Song,source:Source):String = probe(c,song,source).message

    suspend fun probe(c:Context,song:Song,source:Source,requestedFor:Song=song):TrackProbe {
        fun skip(message:String)=TrackProbe(ProbeState.SKIPPED,message)
        fun fail(message:String)=TrackProbe(ProbeState.FAILED,message)
        if(!source.ready || source !in sources(c))return skip("音源未启用或未配置")
        if(platform(song)=="local" && source.kind=="MusicFree" && (song.title.isBlank() || song.artist.isBlank() || song.duration<=0))
            return skip("本地歌曲缺少歌名、歌手或时长，无法确认同版录音")
        val id=platform(song,source)
        if(id=="local")return skip("本地文件没有此平台曲目编号")
        val prefix=names[id].orEmpty()+" · "
        var detail="测试超时，请稍后重试"
        var alternative:TrackProbe?=null
        var started=false
        foreground.incrementAndGet()
        try {
            return withTimeoutOrNull(14000L) {
                var diagnostic:String?=null
                val info=inspect(c,source,interactive=true){ if(diagnostic==null)diagnostic=it }
                if(info==null)return@withTimeoutOrNull fail(prefix+initializationIssue(diagnostic))
                hints.forget(song.key,source.key)
                recentTiers.invalidateTrack(source.key,song.key)
                if(info.isEmpty())return@withTimeoutOrNull fail(prefix+"未取得有效平台声明")
                if(id !in info)return@withTimeoutOrNull TrackProbe(ProbeState.UNSUPPORTED,prefix+"未声明此平台，未请求音频")
                val meta=info?.get(id)
                val cap=if(NetworkTrafficPolicy.isMetered(c)) btm.m.auraplayer.playback.PlaybackPreferences(c).cellularQuality else null
                val pref=btm.m.auraplayer.playback.PlaybackPreferences(c)
                // A cross-platform probe tests the original preference, not the other catalogue default.
                val preferred=preference(c,requestedFor,pref)
                val testKey=TierWindow.Key(song.key,song.duration,source.key,SourceQuality.autoKey(preferred,cap))
                val choices=if(meta?.play.isNullOrEmpty()) listOf<String?>(null)
                    else SourceQuality.choices(preferred,source.kind=="MusicFree",meta!!.play,cap)
                if(choices.isEmpty()) return@withTimeoutOrNull skip(prefix+"当前网络音质上限内没有可选档位")
                val failures=linkedMapOf<String,MutableList<String>>()
                var closest=Int.MAX_VALUE
                val firstChoice=choices.firstOrNull()
                for(code in choices){
                    ensureActive()
                    if(source !in sources(c))return@withTimeoutOrNull skip("音源已变更")
                    var reason:String?=null
                    var mismatch:String?=null
                    var rank:Int?=null
                    var verified:Song?=null
                    val label=code?:"默认"
                    val ok=withTimeoutOrNull(if(choices.size>1) (12000L/choices.size).coerceIn(3000L,5600L) else 10500L) {
                        val result=runOne(c,song,source,quality=code,onStart={started=true}) { if(reason==null)reason=it }
                        if(result==null) false else playable(result,code,note={reason=it},fallback={mismatch=it},approximate={rank=it}).also{ if(it)verified=result }
                    }
                    if(ok==true){
                        if(source !in sources(c))return@withTimeoutOrNull skip("音源已变更")
                        if(SourceQuality.probeAlternative(preferred,code,rank,mismatch!=null)){
                            val actual=rank ?: code?.let{ SourceQuality.codeRank(it) }
                            val gap=SourceQuality.probeGap(preferred,actual)
                            if(gap<closest){
                                closest=gap
                                val why=mismatch ?: if(code!=firstChoice) "首选档不可用" else "与偏好档不同"
                                alternative=TrackProbe(ProbeState.ALTERNATIVE,prefix+"备选 "+label+" · "+why+"，仅校验音频头")
                                // A playable alternative can help this track. Never pass an
                                // unverified tier to downloads or reuse it as the preferred file.
                                if(testKey==autoKey(c,song,source)){
                                    val now=android.os.SystemClock.elapsedRealtime()
                                    val exact=if(mismatch==null && rank==null) code else null
                                    hints.mark(song.key,source.key,exact.orEmpty(),now)
                                    if(exact!=null) verified?.let { sample ->
                                        recentTiers.remember(testKey.copy(level=exact),sample,now)
                                    }
                                }
                            }
                            if(gap==0 || (mismatch==null && rank==null))break
                            continue
                        }
                        if(testKey==autoKey(c,song,source)){
                            verified?.let { sample ->
                                val now=android.os.SystemClock.elapsedRealtime()
                                recentTiers.remember(testKey,sample,now)
                                if (code!=null) recentTiers.remember(testKey.copy(level=code),sample,now)
                            }
                        }
                        if(code!=null) outcome(c,song,source,code,true)
                        hints.mark(song.key,source.key,code.orEmpty(),android.os.SystemClock.elapsedRealtime())
                        return@withTimeoutOrNull TrackProbe(ProbeState.PASSED,prefix+"请求 "+label+" · 音频头通过，未验证整曲或下载")
                    }
                    val why=reason ?: if(ok==null)"解析超时" else "无可用地址"
                    failures.getOrPut(why){mutableListOf()}.add(label)
                    detail=failures.entries.joinToString("；"){ (cause,levels)->levels.joinToString("/")+"："+cause }
                    if(SourceRepair.fixedFailure(source.key,why) || why.contains("拒绝访问") || why.contains("限流") || why.contains("不兼容") ||
                        why.contains("请求头") || why.contains("HTTPS") || why.contains("初始化") ||
                        why.contains("未匹配") || why.contains("模块") || why.contains("HTTP 429") ||
                        why.contains("源服务连接失败") || why.contains("HTTP 410") || why.contains("HTTP 403") || why.contains("HTTP 401"))break
                }
                // Only a missing track can benefit from another recording. Do not retry
                // engine, network, rate limit, policy or credential errors on a second platform.
                alternative ?: fail(prefix+detail).copy(retryMatch=failures.isNotEmpty() &&
                    failures.keys.all { it=="此歌曲或音质没有可用地址" || it=="无可用地址" || it=="音频服务 HTTP 404" })
            } ?: alternative ?: fail(if(!started) "引擎忙，未开始解析" else prefix+detail)
        } finally { foreground.decrementAndGet() }
    }
    private val names=linkedMapOf("wy" to "网易云","tx" to "QQ 音乐","kg" to "酷狗","qs" to "汽水","bodian" to "波点","kw" to "酷我","mg" to "咪咕","mf" to "MusicFree · 按曲匹配")
    internal data class Levels(val play:List<String>,val save:List<String>?)
    internal fun parseLevels(json:JSONObject):Map<String,Levels> = names.keys.mapNotNull { id ->
        val entry=json.optJSONObject(id) ?: return@mapNotNull null
        fun levels(field:String):List<String>? {
            val array=entry.optJSONArray(field) ?: return null
            return (0 until minOf(array.length(),12)).map { array.optString(it) }.distinct().filter { it in AudioQuality.labels }
        }
        val play=levels("play").orEmpty()
        id to Levels(play,levels("save")?.filter { it in play })
    }.toMap()
    private val capabilities=java.util.concurrent.ConcurrentHashMap<String,Map<String,Levels>>()
    private fun pKeys(c:Context,key:String)=prefs(c).all.keys.filter { it.startsWith("outcome.$key.") }
    internal fun deferColdProbe(passMs:Long,firstRound:Boolean,preferred:Boolean,known:Boolean,
                                miss:Long,now:Long):Boolean =
        !known && !preferred && (firstRound || passMs < 3000L) && rank(miss,now)>0

    internal fun rank(result:Long,now:Long):Int = when {
        result>0 && now-result in 0L..604800000L -> -1
        result<0 && now+result in 0L..900000L -> 1
        else -> 0
    }
    private fun outcomeKey(song:Song,source:Source,quality:String?)="outcome.${source.key}.${platform(song)}.${quality ?: "playStarted"}"
    @Synchronized fun rememberDelay(c:Context,song:Song,source:Source,quality:String?,started:Long) {
        if(source !in sources(c)) return
        val store=prefs(c)
        val key=outcomeKey(song,source,quality)+".delay"
        val elapsed=android.os.SystemClock.elapsedRealtime()-started
        store.edit().putLong(key,SourceRoute.smooth(store.getLong(key,0L),elapsed)).apply()
    }
    @Synchronized fun outcome(c:Context,song:Song,source:Source,quality:String?,success:Boolean) {
        if (!success && quality == null) recentTiers.invalidateTrack(source.key,song.key)
        val p=prefs(c)
        if(!p.contains("name.${source.key}") || !p.getBoolean("on.${source.key}",true)) return
        p.edit().putLong(outcomeKey(song,source,quality),System.currentTimeMillis() * if(success) 1L else -1L).apply()
    }
    private fun restore(c:Context,s:Source) {
        val p=prefs(c)
        if(p.getInt("formatSchema."+s.key,0)!=SCHEMA){
            capabilities.remove(s.key)
            p.edit().remove("report."+s.key).remove("reportTime."+s.key).remove("probe."+s.key)
                .remove("checked."+s.key).remove("miss."+s.key).putInt("formatSchema."+s.key,SCHEMA).apply()
            return
        }
        if( System.currentTimeMillis()-p.getLong("checked.${s.key}",0) !in 0L..604800000L) {
            capabilities.remove(s.key); return
        }
        if(capabilities.get(s.key)==null) p.getString("probe.${s.key}",null)?.let { raw ->
            runCatching { capabilities.put(s.key,parseLevels(JSONObject(raw))) }
        }
    }
    internal fun needsCheck(enabled: Boolean, reported: Boolean, checked: Long, miss: Long, now: Long): Boolean =
        enabled && (!reported || checked <= 0L || now - checked !in 0L..604800000L || miss != 0L)

    fun needsCheck(c: Context, source: Source, now: Long): Boolean {
        val store = prefs(c)
        val key = source.key
        return needsCheck(source.ready, store.getInt("formatSchema.$key",0)==SCHEMA && store.contains("report.$key"), store.getLong("reportTime.$key", 0L),
            store.getLong("miss.$key", 0L), now)
    }
    private const val setupHint = "万象密钥未填写 · 暂不参与播放或下载。"
    fun report(c:Context,s:Source):List<String>? = if (s.needsKey) listOf(setupHint)
        else if(prefs(c).getInt("formatSchema."+s.key,0)==SCHEMA) prefs(c).getString("report."+s.key,null)?.lines() else null
    fun compatible(c:Context,song:Song,source:Source):Boolean {
        restore(c,source)
        return source.ready && platform(song,source)!="local" &&
            capabilities[source.key]?.containsKey(platform(song,source))!=false
    }
    private fun platform(song:Song) = when { song.isQq -> "tx"; song.netease -> "wy"; song.provider == KG -> "kg"; song.provider == KW -> "kw"; song.provider == BD -> "bodian"; song.provider == QS -> "qs"; else -> "local" }
    private fun platform(song:Song,source:Source)=if(source.kind=="MusicFree") "mf" else platform(song)
    private suspend fun inspect(c:Context, source:Source, refresh:Boolean=false, interactive:Boolean=false, note:(String)->Unit={}):Map<String,Levels>? {
        restore(c,source)
        if(!refresh) capabilities.get(source.key)?.let { return it }
        // A queued check must not spend its probe budget waiting behind interactive playback.
        while (!interactive && (foreground.get() > 0 || lock.isLocked)) delay(80)
        var result:Map<String,Levels>?=null
        withTimeoutOrNull(if(refresh) 5500L else 2600L) {
            runOne(c,Song(0L,"","","",uri=""),source,probe={ result=parseLevels(it) },note=note)
        }
        if(result!=null) {
            if (source !in sources(c)) return null
            val parsed=checkNotNull(result)
            if(parsed.isEmpty()){
                capabilities.remove(source.key)
                prefs(c).edit().remove("probe."+source.key).remove("checked."+source.key)
                    .putLong("miss."+source.key,-System.currentTimeMillis()).apply()
                return parsed
            }
            capabilities.put(source.key,parsed)
            val compact=JSONObject()
            for((id,q) in parsed) compact.put(id,JSONObject().put("play",org.json.JSONArray(q.play)).apply {
                q.save?.let { put("save",org.json.JSONArray(it)) }
            })
            prefs(c).edit().putInt("formatSchema."+source.key,SCHEMA).putString("probe.${source.key}",compact.toString()).putLong("checked.${source.key}",System.currentTimeMillis()).remove("miss.${source.key}").apply()
        } else if(refresh && source in sources(c)) {
            capabilities.remove(source.key)
            prefs(c).edit().remove("probe."+source.key).remove("checked."+source.key)
                .putLong("miss."+source.key,-System.currentTimeMillis()).apply()
        }
        return result
    }
    fun recorded(c:Context,song:Song,source:Source,level:String,actual:String?) {
        // A complete fallback is not a transport failure or proof of the requested quality.
        if(actual==null || AudioQuality.description(actual)==null || source !in sources(c))return
        if(AudioQuality.sameTier(actual,level)) outcome(c,song,source,"download:"+level,true)
        val key="measured.${source.key}.${platform(song,source)}"
        val store=prefs(c)
        store.edit().putStringSet(key,store.getStringSet(key,null).orEmpty()+actual).apply()
    }
    internal fun initializationIssue(detail:String?): String = when {
        detail.isNullOrBlank() -> "初始化超时或脚本无响应"
        detail=="脚本未返回可播放地址" -> "初始化失败，未返回平台和音质声明"
        else -> detail
    }
    suspend fun health(c:Context,source:Source):List<String> {
        if(source.needsKey) return listOf(setupHint)
        if(!source.enabled) return listOf("已停用，跳过检查")
        val lines=listOfNotNull(SourceRepair.advisory(source.key,source.httpConsent)) + checkSource(c,source)
        if (source !in sources(c))return listOf("音源已变化，请重新检查")
        val time=java.text.SimpleDateFormat("MM-dd HH:mm",java.util.Locale.CHINA).format(java.util.Date())
        val report=lines+"声明检查 · $time · 非歌曲实测"
        if (source in sources(c)) {
            val store = prefs(c)
            val stamp = if (store.contains("miss.${source.key}") || capabilities.get(source.key).isNullOrEmpty()) 0L else System.currentTimeMillis()
            store.edit().putInt("formatSchema."+source.key,SCHEMA).putLong("reportTime.${source.key}", stamp)
                .putString("report.${source.key}",report.joinToString("\n")).apply()
        }
        return report
    }
    private suspend fun checkSource(c:Context,source:Source):List<String> {
        var reason="初始化超时或脚本无响应"
        val result=inspect(c,source,true) { if(reason=="初始化超时或脚本无响应")reason=initializationIssue(it) } ?: return listOf(reason)
        if(result.isEmpty()) return listOf("已初始化，未声明可识别的音乐平台")
        return result.map { (id,quality) ->
            val saved=prefs(c).getStringSet("measured.${source.key}.$id",null).orEmpty()
            val play=quality.play.joinToString(" / ").ifEmpty { "音质未声明" }
            val download=quality.save?.joinToString(" / ")?.ifEmpty { "不支持" } ?: "未单独声明"
            "${names[id]} · 声明播放 $play · 下载 $download" + if(saved.isEmpty()) "" else " · 已实测保存 ${saved.map { AudioQuality.description(it) ?: it }.sorted().joinToString()}"
        }
    }
    internal fun filterSources(rows: List<Source>, query: String, status: Int,
                               reports: Map<String,List<String>>, due: Set<String>): List<Source> {
        val words = query.lowercase().split(Regex("""[\s　]+""")).filter { it.isNotBlank() }
            .map { when (it) {
                "lx", "落雪" -> "洛雪"
                "mf" -> "musicfree"
                "wanxiang" -> "万象"
                else -> it
            } }
        return rows.filter { s ->
            val include = when(status) {
                1 -> s.ready
                2 -> !s.ready
                3 -> s.key in due
                4 -> s.kind.startsWith("洛雪")
                5 -> s.kind == "MusicFree"
                else -> true
            }
            include && words.all { word -> s.name.contains(word,true) || s.adapterKind.contains(word,true) ||
                (s.wanTemplate && ("万象音乐源".contains(word) || s.needsKey && "待填写密钥".contains(word))) ||
                reports[s.key]?.any { it.contains(word,true) } == true }
        }
    }
    private fun preference(c:Context,song:Song,pref:btm.m.auraplayer.playback.PlaybackPreferences) = when {
        RoutePolicy.fast(c,song) -> btm.m.auraplayer.playback.StreamQuality.STANDARD
        song.isCatalog -> CatalogClient.quality(c,song.provider)
        song.isQq -> pref.qqQuality
        else -> pref.neteaseQuality
    }

    fun ordered(c:Context,song:Song,quality:String?=null,save:Boolean=quality!=null):List<Source> =
        ScheduleStore.ranked(c,song,save,baseOrder(c,song,quality),preferredKey(c))

    private fun baseOrder(c:Context,song:Song,quality:String?=null):List<Source> {
        val p=prefs(c); val now=System.currentTimeMillis()
        val list=sources(c).filter { it.ready }
        val pref=btm.m.auraplayer.playback.PlaybackPreferences(c)
        val cap=if (quality==null && NetworkTrafficPolicy.isMetered(c)) pref.cellularQuality else null
        val target=if(quality==null) preference(c,song,pref) else null
        val monotonic=android.os.SystemClock.elapsedRealtime()
        val weights=list.associateWith { source ->
            restore(c,source)
            val info=capabilities.get(source.key)
            val declared=when { info.isNullOrEmpty() -> 1; platform(song,source) in info -> 0; else -> 3 }
            val route=quality?.let { "download:"+it }
            val history=rank(p.getLong(outcomeKey(song,source,route),0),now)
            val failed=rank(p.getLong("miss.${source.key}",0),now)
            val meta=info?.get(platform(song,source))
            val levels=meta?.play.orEmpty()
            val fit=when {
                quality!=null -> AudioQuality.equivalent(quality,meta?.save ?: levels)!=null
                target!=null -> levels.isNotEmpty() && SourceQuality.choices(target,source.kind=="MusicFree",levels,cap).isNotEmpty()
                else -> true
            }
            val latency=p.getLong(outcomeKey(song,source,route)+".delay",0L)
            val sample=if(fit) hints.bonus(song.key,source.key,quality,monotonic) else 0
            val bonus=sample // A probe must not promote unrelated tracks.
            // An earlier failure (including a valid file of a different bitrate)
            // must not bury a fresh, same-track match behind dozens of unknown sources.
            val gap=if(target!=null && fit) SourceQuality.priorityGap(target,source.kind=="MusicFree",levels,cap) else 0
            SourceRoute.sampleCost(declared,fit,history,failed,latency,bonus) + gap
        }
        val preferred = preferredKey(c)
        return list.sortedBy { source ->
            if (source.key==preferred && supportsActive(capabilities[source.key],listOf(MixRank.source(song))))
                Int.MIN_VALUE else weights.getValue(source)
        }
    }
    private fun platformCode(id:String) = when(id) { "netease" -> "wy"; PROVIDER_QQ -> "tx"; KG -> "kg"; QS -> "qs"; KW -> "kw"; BD -> "bodian"; else -> "" }

    // An installed extension is not by itself a reason to contact unrelated services.
    // Unknown capabilities may still be probed, but a known empty or unrelated set cannot route.
    internal fun supportsActive(info:Map<String,Levels>?, active:Collection<String>):Boolean =
        active.any { id ->
            val code=platformCode(id)
            code.isNotEmpty() && (info==null || "mf" in info || code in info)
        }

    // A cold adapter is worth testing, but not a reason to block the other
    // catalogues for an entire quality round. Don't infer support from null.
    internal fun recentQuality(c:Context,song:Song,target:btm.m.auraplayer.playback.StreamQuality):Boolean {
        val now=System.currentTimeMillis()
        val store=prefs(c)
        return sources(c).any { source ->
            source.ready && SourceQuality.choices(target,source.kind=="MusicFree",emptyList(),null).any { code ->
                DefaultUpgrade.bestSource(SourceQuality.codeRank(code),target) &&
                    rank(store.getLong(outcomeKey(song,source,code),0),now)<0
            }
        }
    }

    internal fun hasDeclaredInput(c:Context,song:Song):Boolean =
        sources(c).any { source ->
            if(!source.ready) false else {
                restore(c,source)
                capabilities[source.key]?.containsKey(platform(song,source))==true
            }
        }

    internal fun hasInput(c:Context, active:Collection<String>, includeGeneric:Boolean=true):Boolean =
        sources(c).any { source ->
            if (!source.ready || (!includeGeneric && source.kind=="MusicFree")) false
            else {
                restore(c,source)
                supportsActive(capabilities[source.key],active)
            }
        }

    // Only the active foreground save takes a snapshot of legacy formats. An explicit denial wins.
    internal fun downloadLevels(levels: Levels?, confirmed: Boolean): List<String> =
        levels?.save ?: if (confirmed) levels?.play.orEmpty() else emptyList()

    internal fun downloadTargets(info:Map<String,Levels>?, origin:String, active:Collection<String>, quality:String?, confirmed:Boolean=false):Set<String> {
        if (info==null || origin !in active) return emptySet()
        return active.filterTo(mutableSetOf()) { id ->
            val levels=downloadLevels(info[platformCode(id)],confirmed)
            id!=origin && id in nativeSources && levels.isNotEmpty() && (quality==null || AudioQuality.equivalent(quality,levels)!=null)
        }
    }
    internal fun downloadTargets(c:Context, origin:String, active:Collection<String>, quality:String?, grants:Set<String> = emptySet()):Set<String> =
        buildSet {
            for (source in sources(c)) {
                if (!source.ready || source.kind=="MusicFree") continue
                restore(c,source)
                addAll(downloadTargets(capabilities[source.key],origin,active,quality,source.key in grants))
            }
        }
    fun cachedLevels(song:Song,source:Source,grants:Set<String> = emptySet()):List<String>? {
        if (!source.ready) return emptyList()
        val all=capabilities.get(source.key) ?: return null
        val item=all[platform(song,source)] ?: return emptyList()
        return downloadLevels(item,source.key in grants)
    }
    suspend fun qualities(c:Context,song:Song,source:Source,longRetry:Boolean=false):List<String> {
        if (!longRetry) cachedLevels(song,source)?.let { return it }
        inspect(c,source,refresh=longRetry)
        return cachedLevels(song,source).orEmpty()
    }
    suspend fun forDownload(c:Context,song:Song,source:Source,quality:String,grants:Set<String> = emptySet(),note:(String)->Unit={},onStart:()->Unit={}):Song? =
        if (quality in cachedLevels(song,source,grants).orEmpty()) runOne(c,song,source,quality=quality,onStart=onStart,note=note) else null

    private val lyricHints = java.util.concurrent.ConcurrentHashMap<String,Boolean>()
    suspend fun lyrics(c:Context,song:Song,preferred:String?,allowed:()->Boolean):btm.m.auraplayer.lyrics.ResolvedLyrics? {
        val list = withContext(Dispatchers.IO) {
            val pinned = preferredKey(c)
            baseOrder(c,song).sortedBy { source ->
                when {
                    source.key == pinned -> -1
                    source.tag == preferred -> 0
                    lyricHints.computeIfAbsent(source.key) { k ->
                        val text=prefs(c).getString("code.$k",null) ?: runCatching { file(c,k).readText() }.getOrNull()
                        text?.contains("lyric",ignoreCase=true) == true
                    } -> 1
                    else -> 2
                }
            }
        }
        for (src in list) {
            currentCoroutineContext().ensureActive()
            while (foreground.get()>0 && allowed()) delay(100)
            if (!allowed()) return null
            var response:JSONObject?=null
            withTimeoutOrNull(1600L) {
                runOne(c,song,src,lyric={response=it})
            }
            val raw=response ?: continue
            if (src !in sources(c) || !allowed()) continue
            val result=withContext(Dispatchers.Default) {
                btm.m.auraplayer.lyrics.scriptLyrics(raw,song.duration)
            }
            if (result!=null && src in sources(c) && allowed()) return result
        }
        return null
    }

    @SuppressLint("SetJavaScriptEnabled")
    private val rateLimitedUntil=java.util.concurrent.ConcurrentHashMap<String,Long>()
    private fun limit(src:Source) {
        rateLimitedUntil[src.key]=android.os.SystemClock.elapsedRealtime()+60000L
    }
    private suspend fun runOne(c:Context, song:Song, source:Source, quality:String?=null, probe:((JSONObject)->Unit)?=null, onStart:()->Unit={}, lyric:((JSONObject)->Unit)?=null, note:(String)->Unit = {}):Song? {
        if (source.needsKey) { note(setupHint); return null }
        if (!source.enabled || source !in sources(c)) return null
        val until=rateLimitedUntil[source.key]
        if(until!=null){
            if(android.os.SystemClock.elapsedRealtime()<until){note("音源已限流，请稍后再试");return null}
            rateLimitedUntil.remove(source.key,until)
        }
        val code=withContext(Dispatchers.IO) {
            val text=prefs(c).getString("code.${source.key}",null) ?: runCatching { file(c,source.key).readText() }.getOrNull()
            text?.takeIf { digest(it)==source.key }?.let {
                if (source.wanTemplate) blankWanKey.replaceFirst(it, "const API_KEY = '$PLACEHOLDER';") else it
            }
        } ?: run { note("音源文件缺失或内容已改变，请重新导入");return null }
        val provider = platform(song)
        val id = if (song.isQq || song.provider == QS) Uri.parse(song.uri).lastPathSegment else song.id.toString()
        val input = JSONObject().put("title",song.title).put("artist",song.artist).put("id",id).put("album",song.album)
            .put("duration",song.duration / 1000.0).put("source",provider).put("name",song.title).put("singer",song.artist)
            .put("songmid",id).put("meta",JSONObject().put("songId",id))
        input.put("albumName",song.album).put("albumId", song.albumRemoteId.ifBlank { song.albumId.toString() })
            .put("interval",java.lang.String.format(java.util.Locale.ROOT,"%02d:%02d",song.duration/60000,song.duration/1000%60))
        // Keep the QQ MID and numeric song id distinct. Avoid precision loss in JS.
        val numeric=if(song.isQq && song.id>0) song.id.toString() else id
        val meta=input.getJSONObject("meta")
        input.put("mid",id).put("songId",numeric).put("songid",numeric).put("musicId",id)
            .put("songName",song.title).put("author",song.artist)
        meta.put("songId",numeric).put("songmid",id).put("albumName",song.album)
            .put("albumId",input.optString("albumId")).put("interval",input.optString("interval"))
        if(song.provider==KW) input.put("rid",id).put("musicrid","MUSIC_"+id)
        if (quality == null && probe == null && lyric == null) {
            val prefs=btm.m.auraplayer.playback.PlaybackPreferences(c)
            val cap=if(NetworkTrafficPolicy.isMetered(c)) prefs.cellularQuality else null
            // The adapter filters this ordered list against the live declaration.
            // Missing cellular limits mean follow preference, not a hard ceiling.
            val order=SourceQuality.choices(preference(c,song,prefs),source.kind=="MusicFree",emptyList(),cap)
            input.put("playOrder",org.json.JSONArray(order))
        }
        if (song.provider == KG) {
            val hash=Uri.parse(song.uri).lastPathSegment.orEmpty()
            input.put("hash",hash).put("FileHash",hash).getJSONObject("meta").put("hash",hash)
        }
        val init = cachedAdapter.get() ?: withContext(Dispatchers.IO) { c.assets.open("fusion-adapter.js").bufferedReader().use { it.readText() }.also { cachedAdapter.set(it) } }
        val kind = source.adapterKind
        return try { withTimeout(11000L) { lock.withLock { withContext(Dispatchers.Main) {
            ensureActive()
            if (source !in sources(c)) return@withContext null
            onStart()
            val renderer = WebView(c)
            val ready=CompletableDeferred<Unit>()
            val task=currentCoroutineContext().job
            var lost=false
            try {
                renderer.settings.apply { javaScriptEnabled = true; allowFileAccess = false; allowContentAccess = false; blockNetworkLoads = true; domStorageEnabled = false; databaseEnabled = false; setGeolocationEnabled(false); javaScriptCanOpenWindowsAutomatically = false; cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE }
                renderer.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view:WebView,url:String) { ready.complete(Unit) }
                    override fun onRenderProcessGone(view:WebView,detail:android.webkit.RenderProcessGoneDetail):Boolean {
                        lost=true
                        note("脚本引擎异常退出，已关闭本次解析")
                        task.cancel()
                        return true
                    }
                    override fun shouldInterceptRequest(view:WebView,request:android.webkit.WebResourceRequest) = android.webkit.WebResourceResponse("text/plain","UTF-8",java.io.ByteArrayInputStream(byteArrayOf()))
                    override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest) = true
                }
                renderer.loadData("<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none';script-src 'unsafe-eval';base-uri 'none';form-action 'none'\">","text/html","UTF-8")
                ready.await()
                renderer.eval("$init\n;runSource(${JSONObject.quote(code)},$input,${JSONObject.quote(kind)},${JSONObject.quote(quality.orEmpty())},${if(lyric!=null) "'lyric'" else if(probe!=null) "'all'" else "false"},${source.httpConsent && SourceRepair.supportsHttp(source)});void 0")
                var calls = 0
                val running = mutableMapOf<Int,Job>()
                val cancelled=mutableSetOf<Int>()
                val result=coroutineScope {
                    try {
                        var result:JSONObject?=null
                        while (result==null) {
                            // Reduce idle time on immediate responses without polling a slow service aggressively.
                            delay(if (running.isEmpty()) 30L else 55L)
                            val state=JSONTokener(renderer.eval("window.pump ? window.pump() : null")).nextValue() as? JSONObject ?: continue
                            result=state.optJSONObject("out")
                            val cancel=state.optJSONArray("cancel")
                            require((cancel?.length() ?: 0)<=24)
                            for(i in 0 until (cancel?.length() ?: 0)) {
                                val id=cancel!!.getInt(i); cancelled+=id;running.remove(id)?.cancel()
                            }
                            require(cancelled.size<=24)
                            val batch=state.getJSONArray("batch")
                            for(i in 0 until batch.length()) {
                                if(++calls>24){note("单次解析请求数超过 24 次");error("limit")}
                                val item=batch.getJSONObject(i)
                                val id=item.getInt("id")
                                if(id in cancelled) continue
                                require(id !in running)
                                running[id]=launch(Dispatchers.Main) {
                                    val answer=try {
                                        val raw=item.getString("url")
                                        if(!permitted(raw) && raw.toHttpUrlOrNull()?.scheme!="http") { note("脚本请求地址不符合公网 HTTPS 要求"); "null" }
                                        else request(c,raw,source,item).also {
                                            val status=JSONObject(it).optInt("status")
                                            if(status==429)limit(source)
                                            if(status !in 200..299) note("音源服务 HTTP $status")
                                        }
                                    } catch(e:CancellationException){ throw e }
                                      catch(_:BlockedHttp){note("HTTP 请求已拦截，仅允许已确认的公网 80 端口 GET 接口，不支持授权头或敏感参数");"null"}
                                      catch(_:java.net.UnknownHostException){note("域名未解析或非公网地址");"null"}
                                      catch(_:javax.net.ssl.SSLException){note("音源服务 TLS 连接失败");"null"}
                                      catch(_:java.io.InterruptedIOException){note("音源服务响应超时");"null"}
                                      catch(_:java.net.ConnectException){note("音源服务连接失败：无法建立连接");"null"}
                                      catch(_:java.net.SocketException){note("音源服务连接失败：连接中断");"null"}
                                      catch(_:java.io.IOException){note("音源服务连接失败");"null"}
                                      catch(_:Exception){note("请求格式或响应大小超出限制");"null"}
                                    ensureActive()
                                    renderer.eval("window.finish($id,$answer);void 0")
                                    running.remove(id)
                                }
                            }
                        }
                        requireNotNull(result)
                    } finally { running.values.forEach { it.cancel() } }
                }
                if (result.optBoolean("error")) { note(when(result.optString("reason")) {
                    "unsupported_source" -> "脚本未声明支持当前平台或音质"
                    "init" -> "脚本初始化未完成"
                    "init_api" -> "初始化失败，脚本调用了不兼容的接口"
                    "denied" -> "音源拒绝访问，请核对授权状态"
                    "rate_limit" -> {limit(source);"音源已限流，请稍后再试"}
                    "syntax" -> "当前引擎不支持此脚本语法"
                    "missing_api" -> "脚本依赖未提供的运行环境"
                    "invalid_response" -> "服务响应格式与脚本不匹配"
                    "different recording" -> "未匹配相同录音"
                    "request_policy" -> "脚本要求不支持的方法或请求头"
                    "headers" -> "音频依赖额外请求头，当前不能安全转交"
                    "external module" -> "插件依赖未支持的模块"
                    "preview" -> "仅返回试听片段"
                    "timeout" -> "音源请求超时"
                    "empty" -> "此歌曲或音质没有可用地址"
                    else -> SourceRepair.message(result.optString("reason")) ?: if(source.wanTemplate) "万象未返回此曲目的可用音频" else "脚本未返回可播放地址"
                });return@withContext null }
                if (lyric != null) {
                    if (source in sources(c)) lyric(result)
                    return@withContext null
                }
                if (probe != null) {
                    result.optJSONObject("platforms")?.let(probe)
                    return@withContext null
                }
                val url = mediaLink(result.optString("url")) ?: run { note("音频地址格式、域名或端口不受支持");return@withContext null }
                val isPublic = withContext(Dispatchers.IO) { java.net.InetAddress.getAllByName(url.host).all { publicIp(it) } }
                if (!isPublic || source !in sources(c)) { note("地址非公网或音源已停用");return@withContext null }
                song.copy(uri = url.toString(), cloud = false, provider = source.tag)
            } finally { if(!lost)runCatching { renderer.stopLoading() };renderer.destroy() }
        } } } } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            note("解析超时"); null
        } catch (e: CancellationException) { currentCoroutineContext().ensureActive(); null }
          catch (_:java.net.UnknownHostException){note(SourceRepair.DNS);null}
          catch (_:Exception){note("脚本执行或返回格式异常");null}
    }
}
