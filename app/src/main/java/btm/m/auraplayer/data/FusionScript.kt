@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package btm.m.auraplayer.data

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.playback.PlaybackService
import btm.m.auraplayer.playback.QueueProbe
import btm.m.auraplayer.playback.StreamQuality
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Adapter layer between the existing Tingchuan playback/download/search pipeline and
 * the CyShineMusic-derived music-source engine (MusicSourceStore / MusicSourceRuntime /
 * MusicUrlResolver). The persistent source records, scripts, enabled order and quality
 * fallback semantics are now owned by the CyShine port; this object exposes the shape
 * expected by the app. Trusted ordinary sources use system DNS. TLS validation,
 * template credential binding and audio validation remain in effect.
 */
internal object FusionScript {
    const val CLEAR_HTTP_HEADER = "X-Aura-Allow-Clear"
    private const val WAN_TEMPLATE = "3035916d00df1a4c44e5cd19fb00ee7f7b3da0cca6847e2df55c152146c3b4a7"
    private const val WAN_TEMPLATE_CYSHINE = "f88dd5e9654d6b107aade612"
    private const val PLACEHOLDER = "CHORAVIA_WAN_LOCAL"
    private val blankWanKey = Regex("""(?m)^\s*const\s+API_KEY\s*=\s*(?:"\s*"|'\s*')\s*;?\s*(?://.*)?$""")

    private val locks = Array(32) { Mutex() }
    private val foreground = AtomicInteger()
    private val capabilities = ConcurrentHashMap<String, Map<String, Levels>>()
    private val mediaHeaders = PlaybackHeaderBindings()
    private val rateLimitedUntil = ConcurrentHashMap<String, Long>()
    private val names = linkedMapOf(
        "wy" to "网易云", "tx" to "QQ 音乐", "kg" to "酷狗", "qs" to "汽水",
        "bodian" to "波点", "kw" to "酷我", "mg" to "咪咕", "mf" to "MusicFree · 按曲匹配",
    )

    internal data class Source(
        val key: String,
        val name: String,
        val kind: String,
        val enabled: Boolean,
        val configured: Boolean = false,
        val httpConsent: Boolean = false,
        val headerConsent: Boolean = false,
    ) {
        val tag get() = "script:$key"
        val wanTemplate get() = key == WAN_TEMPLATE || key == WAN_TEMPLATE_CYSHINE
        val needsKey get() = if (wanTemplate) !configured else kind == "洛雪 · 待配置"
        val ready get() = enabled && !needsKey
        val adapterKind get() = if (kind == "洛雪候选" || (wanTemplate && configured)) "洛雪" else kind
    }

    internal data class Levels(val play: List<String>, val save: List<String>?)

    private fun controller(c: Context) = MusicSourceController.get(c).also { lastController = it }
    private fun store(c: Context) = controller(c).store

    private fun toSource(c: Context, record: MusicSourceRecord, state: MusicSourceState): Source {
        val display = ScriptKinds.get(c, record)
        val configured = configured(c, record)
        val kind = when {
            isWanTemplateId(record.id) -> if (configured) "洛雪" else "洛雪 · 待配置"
            display == null -> "识别中"
            display != ScriptKinds.Kind.LX -> "MusicFree"
            else -> "洛雪"
        }
        return Source(
            key = record.id, name = record.name, kind = kind,
            enabled = state.isEnabled(record.id), configured = configured,
            httpConsent = !isWanTemplateId(record.id),
            headerConsent = !isWanTemplateId(record.id),
        )
    }

    fun clearRoutes() {
        SourceHealth.live.clear()
        capabilities.clear()
        recentTiers.clear()
        // An already open MediaItem can issue another range request after any script update.
        // Its transport owns its immutable headers until the playback service is released.
    }
    internal fun releasePlaybackHeaders() = mediaHeaders.clear()
    private fun prefs(c: Context) = c.getSharedPreferences("fusion.script", 0)
    // Cache only a successful readiness check. Secrets are loaded separately by the runtime.
    private var verifiedConfig = false
    @Synchronized private fun configured(c: Context, record: MusicSourceRecord): Boolean {
        if (!isWanTemplateId(record.id)) return true
        if (!verifiedConfig) verifiedConfig = wanVault(c).read().isNotEmpty()
        return verifiedConfig
    }
    @Synchronized private fun clearConfig(c: Context) {
        verifiedConfig = false
        wanVault(c).clear()
    }
    private fun wanVault(c: Context) = SecureSession(c, "choravia.wan.v1", "choravia.wan.v1")
    internal fun isWanTemplateId(id: String) = id == WAN_TEMPLATE || id == WAN_TEMPLATE_CYSHINE
    internal fun validWanKey(value: String) = value.length in 1..256 && value.all { it.code in 33..126 }
    internal fun injectWanKey(code: String, key: String): String = blankWanKey.replaceFirst(code, "const API_KEY = '$key';")
    internal fun blankWanKeyPresent(code: String) = blankWanKey.containsMatchIn(code)

    fun sources(c: Context): List<Source> {
        val state = controller(c).state()
        return state.records.map { toSource(c, it, state) }
    }

    /** Preserve enabled priority order in UI listings (CyShine enabledIds is authoritative). */
    fun orderedSources(c: Context): List<Source> {
        val state = controller(c).state()
        val byId = state.records.associateBy { it.id }
        val enabled = state.enabledIds.mapNotNull { byId[it] }
        val disabled = state.records.filter { !state.isEnabled(it.id) }
        return (enabled + disabled).map { toSource(c, it, state) }
    }

    fun label(c: Context): String {
        val state = controller(c).state()
        return if (state.records.isEmpty()) "未导入" else "已启用 " +
            state.enabledRecords.count { configured(c, it) } + "/" + state.records.size
    }

    fun preferredKey(c: Context): String? = controller(c).state().primary?.id
    suspend fun clearPreferred(c: Context) {
        controller(c).demotePrimary()
        prefs(c).edit().remove("preferred.source").apply()
    }

    data class BatchChange(val changed: Int, val failures: List<String>)

    suspend fun setEnabled(c: Context, keys: Set<String>, enabled: Boolean): BatchChange {
        val control = controller(c)
        val targets = orderedSources(c).filter { it.key in keys && it.enabled != enabled }
        val failures = mutableListOf<String>()
        var changed = 0
        for (source in targets) {
            currentCoroutineContext().ensureActive()
            try {
                if (enabled && source.needsKey) throw MusicSourceRuntimeException("尚未配置")
                if (enabled) control.activate(source.key) else control.deactivate(source.key)
                changed++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MusicSourceLog.failure("batch enabled=$enabled id=" + source.key, e)
                failures += source.name + " · " + DiagnosticPrivacy.scrub(e.message ?: "操作失败").take(100)
            }
        }
        return BatchChange(changed, failures)
    }

    suspend fun edit(c: Context, source: Source, enable: Boolean? = null, first: Boolean = false, remove: Boolean = false) {
        val controller = controller(c)
        val state = controller.state()
        if (state.records.none { it.id == source.key } && !remove) throw MusicSourceRuntimeException("音源不存在")
        if (enable == true && source.needsKey) throw MusicSourceRuntimeException("请先配置音源")
        val wasPreferred = prefs(c).getString("preferred.source", null) == source.key
        when {
            remove -> {
                controller.remove(source.key)
                if (source.wanTemplate) clearConfig(c)
                val editor = prefs(c).edit()
                    .remove("httpConsent.${source.key}").remove("headersConsent.${source.key}")
                if (wasPreferred) editor.remove("preferred.source")
                editor.apply()
                capabilities.remove(source.key)
            }
            enable == false -> controller.deactivate(source.key)
            enable == true -> controller.activate(source.key)
        }
        if (first && !remove) {
            controller.promoteToPrimary(source.key)
            prefs(c).edit().putString("preferred.source", source.key).apply()
            MusicSourceLog.store("preferred id=${source.key} name=${source.name}")
        }
    }

    fun resetInMemory(c: Context) {
        controller(c).resetInMemory()
        capabilities.clear()
    }

    fun setHttpConsent(c: Context, source: Source, allow: Boolean): Boolean {
        val live = controller(c).state().records.firstOrNull { it.id == source.key } ?: return false
        if (allow && !SourceRepair.supportsHttp(source)) return false
        if (source.httpConsent == allow) return true
        val editor = prefs(c).edit()
        if (allow) editor.putBoolean("httpConsent.${source.key}", true) else editor.remove("httpConsent.${source.key}")
        for (prefix in listOf("probe", "report", "reportTime", "checked", "miss")) editor.remove("$prefix.${source.key}")
        editor.apply()
        capabilities.remove(source.key)
        MusicSourceLog.capability("http consent id=${live.id} name=${live.name} allow=$allow")
        return true
    }

    fun setHeaderConsent(c: Context, source: Source, allow: Boolean): Boolean {
        val live = controller(c).state().records.firstOrNull { it.id == source.key } ?: return false
        if (allow && !SourceRepair.supportsHeaders(source)) return false
        if (source.headerConsent == allow) return true
        val editor = prefs(c).edit()
        if (allow) editor.putBoolean("headersConsent.${source.key}", true) else editor.remove("headersConsent.${source.key}")
        for (prefix in listOf("probe", "report", "reportTime", "checked", "miss")) editor.remove("$prefix.${source.key}")
        editor.apply()
        capabilities.remove(source.key)
        MusicSourceLog.capability("header consent id=${live.id} name=${live.name} allow=$allow")
        return true
    }

    fun setHttpConsentBulk(c: Context, targets: Collection<Source>, allow: Boolean): Int = setConsentBulk(c, targets, allow, http = true)
    fun setHeaderConsentBulk(c: Context, targets: Collection<Source>, allow: Boolean): Int = setConsentBulk(c, targets, allow, http = false)

    private fun setConsentBulk(c: Context, targets: Collection<Source>, allow: Boolean, http: Boolean): Int {
        val live = sources(c).associateBy { it.key }
        var changed = 0
        for (src in targets) {
            val item = live[src.key] ?: continue
            if (allow && !(if (http) SourceRepair.supportsHttp(item) else SourceRepair.supportsHeaders(item))) continue
            if ((if (http) item.httpConsent else item.headerConsent) == allow) continue
            if (if (http) setHttpConsent(c, item, allow) else setHeaderConsent(c, item, allow)) changed++
        }
        return changed
    }

    fun configureWan(c: Context, source: Source, value: String) {
        require(source.wanTemplate)
        val vault = wanVault(c)
        if (value.isEmpty()) clearConfig(c) else {
            require(validWanKey(value))
            vault.save(value)
            check(vault.read() == value)
        }
        SourceHealth.live.forget(source.key)
        (c.applicationContext as? btm.m.auraplayer.AuraApplication)?.let { owner ->
            owner.mainExecutor.execute { owner.skipHistory.recent.clear() }
        }
        capabilities.remove(source.key)
        recentTiers.invalidate(source.key)
        controller(c).tester.disposeSafely()
        controller(c).runtime.disposeSafely()
        MusicSourceLog.capability("wan key ${if (value.isEmpty()) "cleared" else "saved"} len=${value.length}")
    }

    internal fun wanEndpointAllowed(host: String, scheme: String, port: Int, keys: List<String>) =
        host == "api.vsaa.cn" && scheme == "https" && port == 443 && keys == listOf(PLACEHOLDER)

    fun format(code: String): String = when {
        code.contains("@name 万象音乐源") && code.contains("api.vsaa.cn") &&
            code.contains("EVENT_NAMES") && code.contains("inited") && blankWanKey.containsMatchIn(code) -> "洛雪 · 待配置"
        (code.contains("EVENT_NAMES") || code.contains("lx.send") || code.contains("lx.on")) && code.contains("inited") -> "洛雪"
        (code.contains("module.exports") || code.contains("exports.")) && (code.contains("getMediaSource") || code.contains("getLyric")) -> "MusicFree"
        code.contains("@name") && code.contains("@version") && (code.contains("getMediaSource") || code.contains("getLyric")) && !code.contains("EVENT_NAMES") -> "MusicFree"
        (code.contains("getMediaSource") || code.contains("getLyric")) && !code.contains("EVENT_NAMES") -> "MusicFree"
        code.contains("@name") && code.contains("@version") && (
            (code.contains("EVENT_NAMES") && code.contains("request")) ||
                (code.contains("@author") && code.contains("@description") && code.contains("lx"))) -> "洛雪候选"
        else -> error("format")
    }

    internal data class ImportResult(val duplicate:Boolean=false, val enabled:Boolean=false, val reason:String?=null)
    private val installQueue = Mutex()
    suspend fun install(c: Context, uri: Uri): ImportResult = withContext(Dispatchers.IO) {
        require(uri.scheme == "content")
        val bytes = requireNotNull(c.contentResolver.openInputStream(uri)).use { it.readNBytes(kMaxMusicSourceScriptBytes + 1) }
        require(bytes.size in 20..kMaxMusicSourceScriptBytes)
        installCode(c, bytes.toString(Charsets.UTF_8), uri.lastPathSegment?.substringAfterLast('/'), origin = "")
    }

    suspend fun installCode(c: Context, rawCode: String, fallbackName: String? = null, origin: String = ""): ImportResult =
        withContext(Dispatchers.IO) {
            // Include duplicate detection in the same turn as persistence and activation.
            installQueue.withLock { installOnce(c, rawCode, fallbackName, origin) }
        }

    private suspend fun installOnce(c: Context, rawCode: String, fallbackName: String?, origin: String): ImportResult {
        val code = rawCode.removePrefix("\uFEFF")
        val size = code.toByteArray(Charsets.UTF_8).size
        require(size in 20..kMaxMusicSourceScriptBytes) { "音源脚本不能超过 16 MiB" }
        val kind = runCatching { format(code) }.getOrElse { if (MusicSourceMetadataParser.parse(code).name.isNotEmpty()) "洛雪" else throw it }
        val metadata = try {
            MusicSourceMetadataParser.parse(code)
        } catch (_: Exception) {
            val hint = fallbackName?.replace(Regex("[\r\n\t]"), " ")?.trim()?.take(48)?.takeIf { it.isNotBlank() }
            val base = hint ?: kind
            val version = Regex("@version[ \t]+([0-9][0-9.a-zA-Z_-]{0,23})").find(code.take(8192))?.groupValues?.getOrNull(1)
            MusicSourceMetadata(
                name = if (version != null && version !in base) "$base v$version" else base,
                version = version.orEmpty(),
            )
        }
        val state = controller(c).state()
        var importText = if (runCatching { MusicSourceMetadataParser.parse(code) }.isSuccess) code
            else "// @name " + metadata.name.replace("*/","") + "\n" + code
        var id = MusicSourceMetadataParser.id(metadata)
        if (state.records.any { it.id == id }) {
            if (store(c).readScript(id) == importText || isWanTemplateId(id)) return ImportResult(duplicate=true)
            val name = metadata.name.take(64) + " · " + digest(code).take(10)
            importText = "// @name " + name + "\n" + importText
            id = MusicSourceMetadataParser.id(MusicSourceMetadataParser.parse(importText))
            if (state.records.any { it.id == id }) return ImportResult(duplicate=true)
        }
        MusicSourceLog.metadata("install id=$id name=${metadata.name} author=${metadata.author} kind=$kind bytes=$size")
        val ctrl = controller(c)
        val saved = ctrl.importScript(importText, origin = origin)
        val ready = configured(c, saved)
        val enabled = ready && ctrl.state().isEnabled(saved.id)
        val reason = when {
            enabled -> null
            !ready -> "待填写密钥"
            else -> diagnosticDetail(saved.lastError).ifBlank { "启用失败" }.take(100)
        }
        MusicSourceLog.store("import end id=" + saved.id + " saved=true enabled=$enabled reason=" + reason.orEmpty())
        return ImportResult(enabled=enabled, reason=reason)
    }

    // ---------------------------------------------------------------------
    // Media URL / HTTP security helpers (kept from Tingchuan; used by playback,
    // downloads, source network installer and tests).
    // ---------------------------------------------------------------------
    // A transparent DNS proxy may map public names to the benchmark prefix.
    // Never accept literals or private/link-local addresses through this exception.
    internal fun publicAnswer(host:String, ip:java.net.InetAddress):Boolean {
        if (publicIp(ip)) return true
        fun synthetic(a:java.net.InetAddress):Boolean {
            val bytes=a.address
            return when(bytes.size) {
                4 -> (bytes[0].toInt() and 255)==198 && (bytes[1].toInt() and 255) in 18..19
                16 -> bytes[0].toInt()==0x20 && bytes[1].toInt()==1 && bytes[2].toInt()==0 &&
                    bytes[3].toInt()==2 && bytes[4].toInt()==0 && bytes[5].toInt()==0
                else -> false
            }
        }
        if (!synthetic(ip) || !publicHost(host) || host.none { it.isLetter() }) return false
        return runCatching { java.net.InetAddress.getAllByName("example.org").any { it.address.size==ip.address.size && synthetic(it) } }.getOrDefault(false)
    }

    internal fun publicIp(ip: java.net.InetAddress): Boolean {
        if (ip.isLoopbackAddress || ip.isSiteLocalAddress || ip.isLinkLocalAddress || ip.isAnyLocalAddress || ip.isMulticastAddress) return false
        val bytes = ip.address
        if (bytes.size == 16) {
            val prefix = ((bytes[0].toInt() and 255) shl 8) or (bytes[1].toInt() and 255)
            val subnet = ((bytes[2].toInt() and 255) shl 8) or (bytes[3].toInt() and 255)
            return prefix in 0x2000..0x3fff && prefix != 0x2002 && !(prefix == 0x2001 && (subnet < 0x200 || subnet == 0xdb8))
        }
        val a = bytes[0].toInt() and 255; val b = bytes[1].toInt() and 255
        val d = bytes[2].toInt() and 255
        return a in 1..223 && !(a == 192 && b == 0 && (d == 0 || d == 2)) && !(a == 198 && b == 51 && d == 100) && !(a == 203 && b == 0 && d == 113) && !(a == 100 && b in 64..127) && !(a == 198 && b in 18..19)
    }

    internal val client = okhttp3.OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
        .callTimeout(8, TimeUnit.SECONDS).dns(object : okhttp3.Dns {
            override fun lookup(hostname: String): List<java.net.InetAddress> = java.net.InetAddress.getAllByName(hostname).toList().also {
                if (it.isEmpty() || !it.all { address -> publicAnswer(hostname,address) }) throw java.net.UnknownHostException()
            }
        }).build()

    internal fun httpMediaAllowed(raw: String): Boolean {
        if (raw.isBlank() || raw.any { it < ' ' }) return false
        val u = raw.toHttpUrlOrNull() ?: return false
        return u.scheme == "http" && u.port in 1..65535 && u.username.isEmpty() && u.password.isEmpty() &&
            u.fragment == null && u.host.isNotBlank()
    }

    internal fun audioRequest(old: okhttp3.Request, location: String, allowCleartextInitial: Boolean = false): okhttp3.Request {
        val url = old.url.resolve(location) ?: throw java.io.IOException("INVALID_REDIRECT")
        val allowed = httpsAllowed(url.toString()) || (allowCleartextInitial && httpMediaAllowed(url.toString()))
        if (old.method != "GET" || !allowed) throw java.io.IOException("INVALID_REDIRECT")
        return okhttp3.Request.Builder().url(url).apply {
            // Preserve source-provided headers only inside the original origin.
            if (old.url.scheme == url.scheme && old.url.host == url.host && old.url.port == url.port) {
                for ((name, value) in old.headers) {
                    if (!SourceRepair.isTransportHeader(name) && !name.equals(CLEAR_HTTP_HEADER,true) &&
                        !name.equals("Proxy-Authorization",true)) addHeader(name,value)
                }
            } else {
                old.header("Range")?.let { header("Range", it) }
                old.header("If-Range")?.let { header("If-Range", it) }
            }
            header("Accept-Encoding", "identity")
        }.build()
    }

    internal fun audioRedirect(old: okhttp3.Request, location: String, allowCleartext: Boolean = false): okhttp3.Request {
        fun reject(): Nothing = throw java.io.IOException("INVALID_REDIRECT")
        val oldAllowed = httpsAllowed(old.url.toString()) || (allowCleartext && httpMediaAllowed(old.url.toString()))
        if (!oldAllowed || old.method != "GET" || location.isBlank() || location.any { it < ' ' }) reject()
        val resolved = old.url.resolve(location) ?: reject()
        val legacy = resolved.scheme == "http" && resolved.port == 46000 && run {
            val parts = resolved.host.split('.')
            if (parts.size != 4 || parts.any { it.length !in 1..3 || it.any { c -> c !in '0'..'9' } || it.toInt() !in 0..255 }) false
            else {
                val address = java.net.InetAddress.getByAddress(parts.map { it.toInt().toByte() }.toByteArray())
                publicIp(address) && resolved.username.isEmpty() && resolved.password.isEmpty() && resolved.fragment == null
            }
        }
        if (legacy) return okhttp3.Request.Builder().url(resolved).apply {
            old.header("Range")?.takeIf { it.matches(Regex("bytes=[0-9]{1,18}-[0-9]{0,18}")) }?.let { header("Range", it) }
            header("Accept-Encoding", "identity")
        }.build()
        val target = when {
            resolved.scheme == "https" -> mediaLink(resolved.toString()) ?: reject()
            allowCleartext && httpMediaAllowed(resolved.toString()) -> resolved
            resolved.port == 80 -> mediaLink(resolved.toString()) ?: reject()
            else -> reject()
        }
        if (target == old.url) throw java.io.IOException("REDIRECT_LOOP")
        return audioRequest(old, target.toString(), allowCleartextInitial = target.scheme == "http")
    }

    internal fun validAudioPrefix(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val tag = String(bytes, 0, 4, Charsets.ISO_8859_1)
        return tag.startsWith("ID3") || tag in setOf("fLaC", "OggS", "FORM", "RIFF") ||
            String(bytes, 4, 4, Charsets.ISO_8859_1) == "ftyp" ||
            (bytes[0].toInt() == -1 && (bytes[1].toInt() and 0xe0) == 0xe0)
    }

    internal val audioClient by lazy {
        client.newBuilder().dns(okhttp3.Dns.SYSTEM).addInterceptor { chain ->
            val original = chain.request()
            val initialHttp = original.url.scheme == "http" && httpMediaAllowed(original.url.toString())
            val allowClear = original.header(CLEAR_HTTP_HEADER) == "1" || initialHttp
            val clean = original.newBuilder().removeHeader(CLEAR_HTTP_HEADER).build()
            var request = audioRequest(clean, original.url.toString(), allowClear)
            var response = chain.proceed(request)
            var hops = 0
            while (response.code in setOf(301, 302, 303, 307, 308)) {
                val location = response.header("Location")
                response.close()
                if (++hops > 8 || location.isNullOrBlank()) throw java.io.IOException("INVALID_REDIRECT")
                request = audioRedirect(request, location, allowClear)
                response = chain.proceed(request)
            }
            MediaOpenTrace.capture(original, response, hops)
            if (!request.url.isHttps) {
                try {
                    val mime = response.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
                    val first = response.code == 200 || (request.header("Range") ?: "bytes=0-").startsWith("bytes=0-")
                    if (response.code !in listOf(200, 206) || (response.body?.contentLength() ?: -1L) > 268435456L ||
                        (!first && (mime.startsWith("text/") || mime.contains("json"))) ||
                        (first && !validAudioPrefix(response.peekBody(16).bytes()))) throw java.io.IOException("INVALID_AUDIO")
                } catch (e: Exception) { response.close(); throw e }
            }
            response
        }.build()
    }

    internal fun publicHost(h: String): Boolean {
        val clean = h.trim('[', ']')
        if (clean.isEmpty() || clean.length > 253) return false
        val literal = clean.contains(':') || clean.matches(Regex("""\d{1,3}(?:\.\d{1,3}){3}"""))
        if (literal) return runCatching { java.net.InetAddress.getByName(clean) }.getOrNull()?.let(::publicIp) == true
        return validHost(clean)
    }

    internal fun permitted(raw: String): Boolean {
        val u = raw.toHttpUrlOrNull() ?: return false
        return u.isHttps && u.port == 443 && u.username.isEmpty() && u.password.isEmpty() && publicHost(u.host)
    }

    internal fun httpsAllowed(raw: String): Boolean {
        val u = raw.toHttpUrlOrNull() ?: return false
        return u.isHttps && u.port in 1..65535 && u.username.isEmpty() && u.password.isEmpty() && u.fragment == null && u.host.isNotBlank()
    }

    internal fun validHost(h: String) = h.length <= 253 && h.contains('.') && !h.endsWith(".local") && h.substringAfterLast('.').matches(Regex("[a-z][a-z0-9-]{1,62}")) &&
        h.split('.').all { it.matches(Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")) }

    fun mediaLink(raw: String, allowClearHttp: Boolean = false): okhttp3.HttpUrl? {
        if (raw.isBlank() || raw.any { it < ' ' }) return null
        val parsed = raw.toHttpUrlOrNull() ?: return null
        val link = when {
            parsed.isHttps -> parsed.takeIf { httpsAllowed(it.toString()) }
            parsed.scheme == "http" && allowClearHttp -> parsed.takeIf { httpMediaAllowed(it.toString()) }
            parsed.scheme == "http" && parsed.port == 80 -> parsed.newBuilder().scheme("https").port(443).build().takeIf { httpsAllowed(it.toString()) }
            else -> null
        }
        return link
    }

    fun digest(code: String) = java.security.MessageDigest.getInstance("SHA-256").digest(code.toByteArray()).joinToString("") { "%02x".format(it) }

    // A script may serve unrelated audio at one URL according to its request headers.
    // Scope the opaque comparison marker to this process. Never serialize the headers themselves.
    private val requestSalt by lazy { java.util.UUID.randomUUID().toString() }
    internal fun routeDigest(song: Song): String {
        val headers = song.audioRequest?.values.orEmpty()
        if (headers.isEmpty()) return digest(song.uri)
        return digest(buildString {
            append(requestSalt).append('\u0000').append(song.uri)
            for ((name, value) in headers.entries.sortedBy { it.key.lowercase() }) {
                append('\u0000').append(name.lowercase()).append('\u0000').append(value)
            }
        })
    }

    internal fun bindHeaders(route: String, song: Song) = mediaHeaders.bind(route, song.audioRequest)
    internal fun headersForRoute(route: String) = mediaHeaders.get(route)

    // ---------------------------------------------------------------------
    // Resolution pipeline adapted to CyShine engine.
    // ---------------------------------------------------------------------
    internal fun platform(song: Song) = when {
        song.isQq -> "tx"; song.netease -> "wy"; song.provider == KG || song.provider == KG_APP -> "kg"
        song.provider == KW -> "kw"; song.provider == BD -> "bodian"; song.provider == QS -> "qs"; else -> "local"
    }
    private fun platform(song: Song, source: Source) = if (source.kind == "MusicFree") "mf" else platform(song)
    private fun platformCode(id: String) = when (id) {
        "netease" -> "wy"; PROVIDER_QQ -> "tx"; KG, KG_APP -> "kg"; QS -> "qs"; KW -> "kw"; BD -> "bodian"; else -> ""
    }

    internal fun sourcePlatform(id: String): SourcePlatform? = SourcePlatform.tryFromCode(platformCode(id))

    private fun sourceQualityCode(q: String): MusicQuality = when (q.trim().lowercase()) {
        "standard", "128k" -> MusicQuality.K128
        "higher", "192k" -> MusicQuality.K192
        "exhigh", "320k" -> MusicQuality.K320
        "lossless" -> MusicQuality.FLAC
        "hires" -> MusicQuality.HIRES
        "super" -> MusicQuality.FLAC
        "high" -> MusicQuality.K320
        "low" -> MusicQuality.K128
        "jymaster" -> MusicQuality.MASTER
        "dolby" -> MusicQuality.ATMOS
        "sky" -> MusicQuality.ATMOS_PLUS
        else -> MusicQuality.tryFromCode(q)
    } ?: MusicQuality.K128

    private fun preference(c: Context, song: Song, pref: btm.m.auraplayer.playback.PlaybackPreferences) = when {
        RoutePolicy.fast(c, song) -> btm.m.auraplayer.playback.StreamQuality.STANDARD
        song.isCatalog -> CatalogClient.quality(c, song.provider)
        song.isQq -> pref.qqQuality
        else -> pref.neteaseQuality
    }

    private fun musicInput(c:Context, song:Song, quality:MusicQuality):JSONObject {
        val mediaMid = if (song.isQq) (c.applicationContext as? btm.m.auraplayer.AuraApplication)?.qq?.cachedMediaMid(song.qqMid()) else null
        return MusicSourceInput.build(song,quality,mediaMid.orEmpty())
    }

    internal fun automaticQuality(c: Context, origin: Song): SourceQuality.Automatic {
        val pref = btm.m.auraplayer.playback.PlaybackPreferences(c)
        val cap = if (NetworkTrafficPolicy.isMetered(c)) pref.cellularQuality else null
        return SourceQuality.Automatic(preference(c, origin, pref), cap)
    }

    private fun playTarget(c: Context, song: Song) = automaticQuality(c, song).target

    internal fun candidates(list: List<Source>, skip: Set<String>) = list.filter { it.ready && it.tag !in skip }

    internal fun lane(song: Song, purpose: String, quality: String? = null) =
        if (quality.isNullOrBlank()) purpose + ":" + song.key else purpose + ":" + quality + ":" + song.key

    fun began(lane: String, source: Source) { MusicSourceLog.resolve("attempt lane=$lane source=${source.name} id=${source.key}") }
    fun won(lane: String) { MusicSourceLog.resolve("attempt succeeded lane=$lane") }
    fun resetSchedule() { MusicSourceLog.resolve("schedule reset (CyShine enabled-order priority)") }

    /** Resolve one song with CyShine enabled-order priority and nearest quality fallback. */
    suspend fun resolve(
        c: Context, song: Song, skip: Set<String> = emptySet(), only: Source? = null,
        budgetMs: Long = if (only == null) 12500L else 12000L, origin: Song = song,
        excludeDigest: String? = null,
        alternateTier: Boolean = false,
        exactTier: Boolean = false,
        passTier: btm.m.auraplayer.playback.StreamQuality? = null,
        preload: Boolean = false,
        onUnavailable: (() -> Unit)? = null,
        onAttempt: (() -> Unit)? = null,
        onEmpty: (() -> Unit)? = null,
    ): Song? {
        foreground.incrementAndGet()
        try {
            val state = controller(c).state()
            val platform = SourcePlatform.tryFromCode(platform(song)) ?: return null
            val enabled = state.enabledFor(platform)
            if (enabled.isEmpty()) {
                MusicSourceLog.resolve("resolve no enabled source song=${song.title.take(60)} provider=${song.provider}")
                return null
            }
            // Validate only the selected route. Loading every enabled script delays the first note.
            val allSources = sources(c)
            val excludedIds = allSources.filter {
                !it.ready || (it.tag in skip && it.key != only?.key) || !SourceHealth.live.accepted(it.key,origin,song)
            }.mapTo(hashSetOf()) { it.key }
            if (enabled.none { it.id !in excludedIds }) return null
            if (only != null && only.key !in enabled.map { it.id }) {
                MusicSourceLog.resolve("resolve only source unavailable id=${only.key}")
                return null
            }
            val automatic = automaticQuality(c, origin)
            val goal = ListeningGoal.get(c)
            val target=passTier?.takeIf {
                goal==ListeningGoal.QUALITY && (it<=automatic.target ||
                    (it<=StreamQuality.HIRES && (automatic.cap==null || it<=automatic.cap)))
            } ?: automatic.target
            val requested = PlaybackSelection.sourceTier(target) ?: return null
            val startedAt = android.os.SystemClock.elapsedRealtime()
            val resolver = MusicUrlResolver(c)
            MusicSourceLog.resolve("resolve start song=${song.title.take(60)} provider=${song.provider} target=${target.level} requested=${requested.code} enabled=${enabled.joinToString(",") { it.name.take(20) + ":" + it.id.take(8) }} skip=${skip.size} budgetMs=$budgetMs")
            val selection = resolver.useFirstAvailable(
                musicInfo = musicInput(c,song,requested), platform = platform, recordingKey = song.key,
                quality = requested, budgetMs = budgetMs, onlySourceId = only?.key, alternateTier = alternateTier, exactTier = exactTier || ListeningGoal.get(c)==ListeningGoal.EXACT,
                excludedSourceIds = excludedIds, onAttempt = onAttempt, preload = preload,
                include24 = target == StreamQuality.LOSSLESS, shouldFallbackOnConsumerError = { true }
            ) { record, url ->
                val selected = selectStream(c,song,allSources,record,url)
                if (excludeDigest != null && routeDigest(selected.song) == excludeDigest)
                    error("音源返回了刚刚失败的地址")
                val strict = goal == ListeningGoal.EXACT
                // Ordinary first plays already pass through the player reader. Preflight high
                // tiers, strict requests and retries here. Replacements always use sample() below.
                val inspect = strict || excludeDigest != null || selected.rank >= StreamQuality.LOSSLESS.ordinal ||
                    target >= StreamQuality.LOSSLESS
                val app = c.applicationContext as? AuraApplication
                if (inspect && app != null && PlaybackService.activeInstance != null) {
                    val sample = sample(app, origin, selected, record.id, platform.code, url)
                    val minimum = DefaultUpgrade.goal(target)
                    if ((strict || (exactTier && minimum >= StreamQuality.LOSSLESS.ordinal)) &&
                        (sample.rank ?: -1) < minimum) error("样本音质不足，继续匹配")
                    selected.copy(measuredRank=sample.rank)
                } else if (strict) error("播放服务还未就绪，无法确认音质")
                else selected
            }
            val attempts = selection.attemptedSourceIds.distinct().map { "script:$it" }
            val result = MusicSourceFallbackResult(selection.source,selection.value.song.copy(sourceAttempts=attempts),selection.attemptedSourceIds)
            currentCoroutineContext().ensureActive()
            if (goal!=ListeningGoal.get(c) || automatic != automaticQuality(c, origin)) {
                MusicSourceLog.resolve("discard changed quality source=${result.source.id.take(12)} target=${target.level}")
                return null
            }
            val identity=if(goal==ListeningGoal.EXACT) "strict:"+automatic.key else automatic.key
            val cachedKey = TierWindow.Key(song.key, song.duration, result.source.id, identity)
            MusicSourceLog.resolve("warm stored source=${result.source.id.take(12)} track=${song.id} target=${target.level}")
            val ttl = selection.value.expiresAt.takeIf { it>0 }?.let { it-System.currentTimeMillis()-3000L } ?: 60000L
            recentTiers.remember(cachedKey, result.value, android.os.SystemClock.elapsedRealtime(),ttl)
            MusicSourceLog.resolve("resolve ok source=${result.source.name} id=${result.source.id} song=${song.title.take(60)} elapsedMs=${android.os.SystemClock.elapsedRealtime() - startedAt} attempts=${result.attemptedSourceIds.size}")
            return result.value
        } catch (e: CancellationException) {
            throw e
        } catch (e: MusicSourceFallbackException) {
            if (only != null && e.failures.any {
                    val reason=it.error.message.orEmpty()
                    SourceHealth.classify(reason)==SourceHealth.Problem.KEY || reason==SourceHealth.Problem.KEY.label
                }) onUnavailable?.invoke()
            if (only!=null && e.failures.isNotEmpty() && e.failures.all { explicitEmpty(it.error.message.orEmpty()) } && e.completed) onEmpty?.invoke()
            MusicSourceLog.fallback("resolve exhausted song=${song.title.take(60)} attempts=${e.failures.size} reason=${e.message}")
            return null
        } catch (e: Exception) {
            MusicSourceLog.resolve("resolve failed song=${song.title.take(60)} error=${e.message?.take(160)}")
            return null
        } finally {
            foreground.decrementAndGet()
        }
    }

    private fun qualityForTarget(c: Context, song: Song, target: btm.m.auraplayer.playback.StreamQuality): String = when (target) {
        btm.m.auraplayer.playback.StreamQuality.STANDARD -> "128k"
        btm.m.auraplayer.playback.StreamQuality.HIGHER -> "192k"
        btm.m.auraplayer.playback.StreamQuality.HIGH -> "320k"
        btm.m.auraplayer.playback.StreamQuality.LOSSLESS -> "flac"
        btm.m.auraplayer.playback.StreamQuality.HIRES -> "hires"
        btm.m.auraplayer.playback.StreamQuality.MASTER -> "master"
        btm.m.auraplayer.playback.StreamQuality.DOLBY -> "atmos"
        btm.m.auraplayer.playback.StreamQuality.SURROUND -> "atmos_plus"
        else -> "flac"
    }

    private suspend fun readScript(c: Context, record: MusicSourceRecord): String {
        val raw = store(c).readScript(record.id)
        if (isWanTemplateId(record.id)) {
            val key = wanVault(c).read()
            if (key.isNotEmpty()) return injectWanKey(raw, key)
        }
        return raw
    }

    // Existing playback hint caches are kept as lightweight timing helpers.
    private val recentTiers = TierWindow<Song>()
    private val hints = SampleHints()

    internal fun warmInput(c: Context, song: Song, origin: Song = song): Song? {
        val automatic = automaticQuality(c, origin)
        val cap = automatic.cap
        val level = if(ListeningGoal.get(c)==ListeningGoal.EXACT) "strict:"+automatic.key else automatic.key
        val now = android.os.SystemClock.elapsedRealtime()
        val platform = SourcePlatform.tryFromCode(platform(song)) ?: return null
        // A previous fallback must not bypass a newly enabled or reordered source.
        val source = controller(c).state().enabledFor(platform).firstOrNull { configured(c, it) } ?: return null
        if(!SourceHealth.live.accepted(source.id,origin,song))return null
        val key = TierWindow.Key(song.key, song.duration, source.id, level)
        val hit = recentTiers.hit(key, now) ?: if (RoutePolicy.fast(c, origin)) {
            recentTiers.anyAuto(song.key, song.duration, source.id, cap?.level ?: "follow", now)
        } else null
        if (hit != null) {
            val digest=routeDigest(hit)
            if (SourceHealth.live.hostBlocked(android.net.Uri.parse(hit.uri).host) || SourceHealth.live.invalid(digest))return null
            val delivered=SourceHealth.live.issuedRoute(source.id,digest) ?:return null
            if(SourceHealth.live.blocked(delivered)!=null)return null
            if(ListeningGoal.get(c)!=ListeningGoal.SPEED &&
                !PlaybackSelection.tierMatches(PlaybackSelection.sourceTier(automatic.target)?.code ?: return null,delivered.tier))return null
            MusicSourceLog.resolve("warm hit source=${source.id.take(12)} track=${song.id}")
            return hit
        }
        return null
    }

    // A queued fallback already completed its tier and source selection. Reuse only
    // that occurrence, while its actual signed response and configuration are current.
    internal fun stagedValid(c:Context, route:ReturnRoutes.Route, digest:String):Boolean {
        val id=route.tag.removePrefix("script:")
        val original=route.original
        val track=route.source
        if (!SourceHealth.live.accepted(id,original,track) || SourceHealth.live.invalid(digest)) return false
        val quality=automaticQuality(c,original)
        val key=if(ListeningGoal.get(c)==ListeningGoal.EXACT) "strict:"+quality.key else quality.key
        val response=recentTiers.hit(TierWindow.Key(track.key,track.duration,id,key),
            android.os.SystemClock.elapsedRealtime()) ?:return false
        return response.provider==route.tag && routeDigest(response)==digest &&
            !SourceHealth.live.hostBlocked(android.net.Uri.parse(response.uri).host)
    }

    // Range-prefix audio checks kept from Tingchuan.
    private val sampleClient by lazy { audioClient.newBuilder().callTimeout(3, TimeUnit.SECONDS).build() }

    internal suspend fun playable(
        c: Context?, result: Song, quality: String? = null, note: (String) -> Unit = {}, fallback: ((String) -> Unit)? = null,
        approximate: ((Int) -> Unit)? = null, measured: ((Int?) -> Unit)? = null, allowCleartext: Boolean = false,
    ): Boolean = withContext(Dispatchers.IO) {
        val request = okhttp3.Request.Builder().url(result.uri).header("Range", "bytes=0-4095").apply {
            if (allowCleartext) header(CLEAR_HTTP_HEADER, "1")
            result.audioRequest?.values.orEmpty().forEach { (name, value) -> if (!name.equals("Range",true)) header(name, value) }
        }.build()
        val call = sampleClient.newCall(request)
        val hook = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        var retryHook: kotlinx.coroutines.Job? = null
        try {
            val initial = call.execute()
            val reply = if (initial.code in setOf(400,405,416,501)) {
                initial.close()
                val retry = sampleClient.newCall(request.newBuilder().removeHeader("Range").build())
                val cancelRetry = launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { retry.cancel() }
                }
                retryHook = cancelRetry
                retry.execute()
            } else initial
            reply.use { response ->
                val total = if (response.code == 206) response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() else response.body?.contentLength()
                if (response.code !in listOf(200, 206)) { note("音频服务 HTTP " + response.code); return@withContext false }
                val prefix = response.peekBody(4096L).bytes()
                if (SourceRoute.shortSample(prefix, result.duration)) { note("音频时长明显偏短，疑似片段"); return@withContext false }
                if (SourceRoute.plausible(prefix, total ?: -1, result.duration, quality)) {
                    measured?.invoke(SourceRoute.approximateRank(prefix, total ?: -1, result.duration))
                    if ((approximate != null || fallback != null) && quality != null) {
                        val estimate = SourceRoute.approximateRank(prefix, total ?: -1, result.duration)
                        if (estimate != null && estimate != SourceQuality.codeRank(quality)) {
                            approximate?.invoke(estimate)
                            if (AudioQuality.flacInfo(prefix) != null) fallback?.invoke("请求 $quality，检测到 ${AudioQuality.flacInfo(prefix)?.first} 位 FLAC")
                            else if (total != null && total > 0 && result.duration > 0)
                                fallback?.invoke("估算约 " + (total.toDouble() * 8 / result.duration).toInt() + " kbps，与请求档位不同")
                        }
                    }
                    return@withContext true
                }
                val warning = SourceRoute.tierWarning(prefix, total ?: -1, result.duration, quality)
                if (warning != null && fallback != null) {
                    SourceRoute.approximateRank(prefix, total ?: -1, result.duration)?.let { approximate?.invoke(it) }
                    fallback(warning); true
                } else if (warning != null && approximate != null) {
                    val estimate = SourceRoute.approximateRank(prefix, total ?: -1, result.duration)
                    if (estimate == null) false else { approximate(estimate); true }
                } else { note(warning ?: "音频头无效或文件疑似不完整"); false }
            }
        } catch (_: java.net.UnknownHostException) { note(SourceRepair.DNS); false }
        catch (e: javax.net.ssl.SSLException) {
            SourceHealth.certificateHost(e,android.net.Uri.parse(result.uri).host)?.let(SourceHealth.live::rejectHost)
            note("音频 TLS 连接失败"); false
        }
        catch (_: java.io.InterruptedIOException) { note("音频连接超时"); false }
        catch (e: java.io.IOException) {
            val reason = e.message.orEmpty()
            note(when (reason) {
                "INVALID_REDIRECT" -> "音频重定向地址无效、协议不受支持或跳转次数过多"
                "REDIRECT_LOOP" -> "音频地址发生重定向循环"
                "INVALID_AUDIO" -> "音频内容校验失败或返回的不是有效音频"
                "INVALID_SOURCE" -> "音频来源地址不受支持"
                else -> if (reason.isNotBlank()) "音频连接失败：${reason.take(48)}" else "音频连接失败或重定向被拦截"
            }); false
        } finally { retryHook?.cancel(); hook.cancel() }
    }

    internal data class PlaybackMatch(val song: Song, val code: String, val rank: Int, val expiresAt: Long = 0L,
                                      val measuredRank: Int? = null, val bits:Int=0)
    private suspend fun selectStream(c: Context, song: Song, sources: List<Source>, record: MusicSourceRecord, url: ResolvedMusicUrl): PlaybackMatch {
        val source = sources.firstOrNull { it.key == record.id && it.ready } ?: error("音源已移除")
        var detail = ""
        val candidate = acceptUrl(c,song,source,record,url) { detail=it } ?: error(detail.ifBlank { "无效的音频地址" })
        // This is a request or a source declaration. Only a separate reader can supply measuredRank.
        val rank = SourceQuality.codeRank(url.quality.code) ?: cyShineQualityRank(url.quality)
        MusicSourceLog.resolve("route op=${url.operation} source=${record.id.take(12)} requested=${url.requested.code} reported=${url.reported?.code ?: "unknown"}")
        return PlaybackMatch(candidate,url.quality.code,rank,url.expiresAt)
    }

    private suspend fun sample(app: AuraApplication, original: Song, hit: PlaybackMatch, source: String,
                               platform: String, url: ResolvedMusicUrl): QueueProbe.Sample {
        val service = PlaybackService.activeInstance ?: error("播放服务未就绪")
        val check = InputTransport.nextId()
        val tag = "check-$check"
        val digest = routeDigest(hit.song)
        val route = SourceHealth.Route(source, platform, url.requested.code)
        val trace = "sample op=${url.operation} check=$check source=${source.take(12)} platform=$platform requested=${url.requested.code} reported=${url.reported?.code ?: "unknown"}"
        var reason = "no_readable_sample"
        val began=android.os.SystemClock.elapsedRealtime()
        val result = try {
            val uri = InputTransport.scriptUri(app,hit.song,tag)
            val item = androidx.media3.common.MediaItem.fromUri(uri)
            withTimeout(2750L) {
                QueueProbe.inspect(app,item,original,false,service::newSeparationSource,
                    onFault={ reason=it.name }, onInvalid={ reason=it })
            }
        } catch (e:TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            reason="sample_timeout"
            null
        } finally {
            mediaHeaders.bind(tag,null)
        }
        currentCoroutineContext().ensureActive()
        if (result == null) {
            if (reason == "invalid_prefix_or_duration") {
                SourceHealth.live.reject(digest,invalidSample=true)
                SourceHealth.live.fail(route,SourceHealth.Problem.INVALID)
            }
            MusicSourceLog.resolve("$trace rejected=$reason elapsedMs=${android.os.SystemClock.elapsedRealtime()-began}")
            error("音频样本未通过校验")
        }
        SourceHealth.live.readable(route)
        MusicSourceLog.resolve("$trace sampleRank=${result.rank ?: "unknown"} format=${SourceQuality.detail(result.details)} elapsedMs=${android.os.SystemClock.elapsedRealtime()-began}")
        return result
    }

    /** Resolve just one tier here. The caller owns cross-platform order and fallback passes. */
    suspend fun nearestPlayback(
        c: AuraApplication, song: Song, target: StreamQuality, only: String, passMs: Long,
        original: Song, excludeDigest: String?, require24Bit:Boolean, accept: (Int?,Int) -> Boolean,
    ): PlaybackMatch? {
        foreground.incrementAndGet()
        try {
            val platform = SourcePlatform.tryFromCode(platform(song)) ?: sourcePlatform(MixRank.source(song)) ?: return null
            val latest = controller(c).state()
            val enabled = latest.enabledFor(platform).filter { it.id == only }
            if (enabled.isEmpty()) return null
            val requested = if(require24Bit) MusicQuality.FLAC24BIT else PlaybackSelection.sourceTier(target) ?: return null
            val startedAt = android.os.SystemClock.elapsedRealtime()
            val allSources = sources(c)
            MusicSourceLog.resolve("nearestPlayback song=${song.title.take(60)} target=${target.level} requested=${requested.code} enabled=${enabled.joinToString(",") { it.name.take(20) }} passMs=$passMs")
            val result = MusicUrlResolver(c).useFirstAvailable(
                musicInfo = musicInput(c,song,requested), platform = platform, recordingKey = song.key,
                quality = requested, budgetMs = passMs, onlySourceId = only, exactTier=true,
                include24 = target == StreamQuality.LOSSLESS && !require24Bit, shouldFallbackOnConsumerError = { true }
            ) { record, url ->
                val match = selectStream(c,song,allSources,record,url)
                if (excludeDigest != null && routeDigest(match.song)==excludeDigest) error("音源重复返回了失效音频")
                val checked = sample(c, original, match, record.id, platform.code, url)
                val measured = checked.rank
                if (measured == null || !accept(measured,checked.details.bits)) {
                    MusicSourceLog.resolve("switch rejected platform=${platform.code} tier=${target.level} sampleRank=${measured ?: "unknown"} reason=tier")
                    error("音频样本未达到切换要求")
                }
                match.copy(rank=measured, measuredRank=measured, bits=checked.details.bits)
            }
            // A resolved URL is not proof of playback. observeAttempt records the real outcome.
            MusicSourceLog.resolve("nearestPlayback ok source=${result.source.name} id=${result.source.id} quality=${result.value.code} rank=${result.value.rank} attempts=${result.attemptedSourceIds.size} elapsedMs=${android.os.SystemClock.elapsedRealtime() - startedAt}")
            return result.value
        } catch (e: CancellationException) {
            throw e
        } catch (e: MusicSourceFallbackException) {
            MusicSourceLog.fallback("nearestPlayback exhausted attempts=${e.failures.size} reason=${e.message}")
            return null
        } catch (e: Exception) {
            MusicSourceLog.resolve("nearestPlayback failed error=${e.message?.take(160)}")
            return null
        } finally {
            foreground.decrementAndGet()
        }
    }

    private fun actualLegacyRank(code: String): Int = cyShineQualityRank(sourceQualityCode(code))

    private fun cyShineQualityRank(quality: MusicQuality): Int = when (quality) {
        MusicQuality.K128 -> 0
        MusicQuality.K192 -> 1
        MusicQuality.K320 -> 2
        MusicQuality.APE, MusicQuality.WAV, MusicQuality.FLAC -> 3
        MusicQuality.FLAC24BIT, MusicQuality.HIRES, MusicQuality.MASTER,
        MusicQuality.ATMOS, MusicQuality.ATMOS_PLUS -> 4
    }

    /** Non-invasive capability declaration check (metadata only; no audio request). */
    internal suspend fun probeCapabilities(c: Context, source: Source, onLoading: () -> Unit = {}): Map<String, Levels>? {
        val initial = controller(c).state().records.firstOrNull { it.id == source.key } ?: return null
        val record = controller(c).ensureValidated(initial, onLoading)
        if (record.capabilities.isNotEmpty() && record.lastError == null &&
            record.capabilitiesVersion == kMusicSourceCapabilitiesVersion) {
            val parsed = record.capabilities.entries.associate { (p, qs) ->
                p.code to Levels(qs.map { it.code }, controller(c).runtime.saveLevels(record, p.code))
            }
            capabilities[source.key] = parsed
            return parsed
        }
        // ensureValidated owns the single refresh attempt and records its reason.
        return null
    }

    private fun capabilityIssue(c: Context, source: Source): String =
        diagnosticDetail(controller(c).state().records.firstOrNull { it.id == source.key }?.lastError)
            .ifBlank { "未取得有效平台声明" }

    suspend fun test(c: Context, song: Song, source: Source): String = probe(c, song, source).message

    internal suspend fun checkTier(c: Context, song: Song, source: Source, route: SourceHealth.Route):String {
        var detail=""
        val stream=runOne(c,song,source,quality=route.tier) { detail=it }
        if(stream==null){
            val issue=SourceHealth.classify(detail)
            if(issue!=null)SourceHealth.live.fail(route,issue)
            return issue?.label ?: "取址失败"
        }
        var mismatch=false
        val ok=playable(c,stream,route.tier,note={detail=it},fallback={mismatch=true},
            allowCleartext=source.httpConsent && SourceRepair.supportsHttp(source))
        if(!ok)return "已取址，音频校验失败"
        SourceHealth.live.readable(route)
        return if(mismatch)"可读取，估算档位不符" else "音频头通过"
    }

    suspend fun probe(c: Context, song: Song, source: Source, requestedFor: Song = song): TrackProbe {
        fun skip(message: String) = TrackProbe(ProbeState.SKIPPED, message)
        fun fail(message: String) = TrackProbe(ProbeState.FAILED, message)
        if (!source.ready || sources(c).none { it.key == source.key }) return skip("音源未启用或未配置")
        if (platform(song) == "local" && source.kind == "MusicFree" && (song.title.isBlank() || song.artist.isBlank() || song.duration <= 0))
            return skip("本地歌曲缺少歌名、歌手或时长，无法确认同版录音")
        val id = platform(song)
        if (id == "local") return skip("本地文件没有此平台曲目编号")
        val prefix = names[id].orEmpty() + " · "
        var detail = "测试超时，请稍后重试"
        var alternative: TrackProbe? = null
        var started = false
        var phase = "等待初始化队列超时"
        foreground.incrementAndGet()
        try {
            return withTimeoutOrNull(24000L) {
                val info = probeCapabilities(c, source) { phase = "引擎初始化超时" }
                if (info == null) return@withTimeoutOrNull fail(prefix + capabilityIssue(c, source))
                phase = "等待取址队列超时"
                if (info.isEmpty()) return@withTimeoutOrNull fail(prefix + "未取得有效平台声明")
                if (id !in info) return@withTimeoutOrNull TrackProbe(ProbeState.UNSUPPORTED, prefix + "未声明此平台，未请求音频")
                val meta = info[id]
                val pref = btm.m.auraplayer.playback.PlaybackPreferences(c)
                val cap = if (NetworkTrafficPolicy.isMetered(c)) pref.cellularQuality else null
                val preferred = playTarget(c, requestedFor)
                val platform = SourcePlatform.tryFromCode(platform(song)) ?: return@withTimeoutOrNull skip(prefix + "无法识别平台")
                val requested = sourceQualityCode(qualityForTarget(c, song, preferred))
                val declared = meta?.play.orEmpty()
                val choices = if (declared.isEmpty()) listOf(requested)
                else musicSourceQualityFallbacks(requested, declared.mapNotNull { MusicQuality.tryFromCode(it) })
                    .filter { it.code in declared && (cap == null || (SourceQuality.codeRank(it.code) ?: 0) <= cap.ordinal) }
                val failures = linkedMapOf<String, MutableList<String>>()
                var closestGap = Int.MAX_VALUE
                if (choices.isEmpty()) return@withTimeoutOrNull skip(prefix + "当前流量设置下无可用档位")
                for (quality in choices) {
                    if (alternative != null && kotlin.math.abs((SourceQuality.codeRank(quality.code) ?: 0) - DefaultUpgrade.goal(preferred)) >= closestGap) break
                    ensureActive()
                    if (sources(c).none { it.key == source.key }) return@withTimeoutOrNull skip("音源已变更")
                    var reason: String? = null
                    var mismatch: String? = null
                    var rank: Int? = null
                    var verified: Song? = null
                    val label = quality.code
                    val ok = withTimeoutOrNull(if (choices.size > 1) (21000L / choices.size).coerceIn(5500L, 11000L) else 16000L) {
                        val result = runOne(c, song, source, quality = quality.code, onStart = { started = true }) { if (reason == null) reason = it }
                        if (result == null) false else playable(c, result, quality.code, note = { reason = it }, fallback = { mismatch = it }, approximate = { rank = it }, allowCleartext = source.httpConsent && SourceRepair.supportsHttp(source)).also { if (it) verified = result }
                    }
                    if (ok == true) {
                        if (sources(c).none { it.key == source.key }) return@withTimeoutOrNull skip("音源已变更")
                        val actual = rank ?: SourceQuality.codeRank(quality.code)
                        val upgradedFlac = requested == MusicQuality.FLAC && quality == requested && actual == 4
                        val exactRequest = quality == requested && (mismatch == null || upgradedFlac)
                        if (!exactRequest) {
                            val observedRank = actual ?: actualLegacyRank(quality.code)
                            val gap = kotlin.math.abs(observedRank - DefaultUpgrade.goal(preferred))
                            if (gap < closestGap) {
                                closestGap = gap
                                alternative = TrackProbe(ProbeState.ALTERNATIVE, prefix + "备选 $label · " + (mismatch ?: "与偏好档不同") + "，仅校验音频头")
                            }
                            if (gap == 0) break
                            continue
                        }
                        musicSourceOutcome(c, song, source, quality.code, true)
                        SourceHealth.live.readable(SourceHealth.Route(source.key,platform(song),quality.code))
                        MusicSourceLog.probe("PASSED song=${song.title.take(60)} source=${source.name} id=${source.key} quality=${quality.code} rank=$actual")
                        return@withTimeoutOrNull TrackProbe(ProbeState.PASSED, prefix + (if(upgradedFlac) "FLAC · 实测 24 位" else "请求 $label") + " · 音频头通过")
                    }
                    val why = reason ?: if (ok == null) "解析超时" else "无可用地址"
                    failures.getOrPut(why) { mutableListOf() }.add(label)
                    detail = failures.entries.joinToString("；") { (cause, levels) -> levels.joinToString("/") + "：" + cause }
                    if (SourceRepair.fixedFailure(source.key, why) || why.contains("拒绝访问") || why.contains("限流") || why.contains("不兼容") ||
                        why.contains("请求头") || why.contains("HTTPS") || why.contains("初始化") ||
                        why.contains("未匹配") || why.contains("模块") || why.contains("HTTP 429") ||
                        why.contains("源服务连接失败") || why.contains("HTTP 410") || why.contains("HTTP 403") || why.contains("HTTP 401")) break
                }
                MusicSourceLog.probe((if (alternative != null) "ALTERNATIVE " else "FAILED ") + "song=${song.title.take(60)} source=${source.name} id=${source.key} detail=${detail.take(160)}")
                alternative ?: fail(prefix + detail).copy(retryMatch = failures.isNotEmpty() &&
                    failures.keys.all { it == "此歌曲或音质没有可用地址" || it == "无可用地址" || it == "音频服务 HTTP 404" })
            } ?: alternative ?: fail(prefix + if (!started) phase else detail)
        } finally {
            foreground.decrementAndGet()
        }
    }

    internal fun parseLevels(json: JSONObject): Map<String, Levels> = names.keys.mapNotNull { id ->
        val entry = json.optJSONObject(id) ?: return@mapNotNull null
        fun levels(field: String): List<String>? {
            val array = entry.optJSONArray(field) ?: return null
            return (0 until minOf(array.length(), 12)).map { array.optString(it) }.distinct().filter { it in AudioQuality.labels }
        }
        val play = levels("play").orEmpty()
        id to Levels(play, levels("save")?.filter { it in play })
    }.toMap()

    internal fun deferredExecutionTime(passMs: Long, firstRound: Boolean, preferred: Boolean, known: Boolean, miss: Long, now: Long): Boolean =
        !known && !preferred && (firstRound || passMs < 3000L) && rank(miss, now) > 0

    internal fun deferColdProbe(passMs: Long, firstRound: Boolean, preferred: Boolean, known: Boolean, miss: Long, now: Long): Boolean =
        deferredExecutionTime(passMs, firstRound, preferred, known, miss, now)

    internal fun rank(result: Long, now: Long): Int = when {
        result > 0 && now - result in 0L..604800000L -> -1
        result < 0 && now + result in 0L..900000L -> 1
        else -> 0
    }

    private fun outcomeKey(song: Song, source: Source, quality: String?) = "outcome.${source.key}.${platform(song)}.${quality ?: "playStarted"}"

    fun rememberDelay(c: Context, song: Song, source: Source, quality: String?, started: Long) {
        if (sources(c).none { it.key == source.key }) return
        val store = prefs(c)
        val key = outcomeKey(song, source, quality) + ".delay"
        val elapsed = android.os.SystemClock.elapsedRealtime() - started
        store.edit().putLong(key, SourceRoute.smooth(store.getLong(key, 0L), elapsed)).apply()
    }

    fun outcome(c: Context, song: Song, source: Source, quality: String?, success: Boolean) {
        if (!success && quality == null) recentTiers.invalidateTrack(source.key, song.key)
        val p = prefs(c)
        if (!p.contains("name.${source.key}") && sources(c).none { it.key == source.key }) return
        p.edit().putLong(outcomeKey(song, source, quality), System.currentTimeMillis() * if (success) 1L else -1L).apply()
    }

    private fun musicSourceOutcome(c: Context, song: Song, source: Source, quality: String?, success: Boolean) {
        outcome(c, song, source, quality, success)
    }

    internal fun needsCheck(enabled: Boolean, reported: Boolean, checked: Long, miss: Long, now: Long): Boolean =
        enabled && (!reported || checked <= 0L || now - checked !in 0L..604800000L || miss != 0L)

    fun needsCheck(c: Context, source: Source, now: Long): Boolean {
        val store = prefs(c)
        val key = source.key
        return needsCheck(source.ready, store.getInt("formatSchema.$key", 0) == 268 && store.contains("report.$key"),
            store.getLong("reportTime.$key", 0L), store.getLong("miss.$key", 0L), now)
    }

    private const val setupHint = "万象密钥未填写 · 暂不参与播放或下载。"
    fun report(c: Context, s: Source): List<String>? = if (s.needsKey) listOf(setupHint)
    else if (prefs(c).getInt("formatSchema.${s.key}", 0) == 268) prefs(c).getString("report.${s.key}", null)?.lines() else null

    fun compatible(c: Context, song: Song, source: Source): Boolean {
        if (!source.ready) return false
        val id = platform(song)
        if (id == "local") return false
        val record = controller(c).state().records.firstOrNull { it.id == source.key } ?: return false
        if (record.capabilities.isEmpty()) return true
        val target = SourcePlatform.tryFromCode(platform(song)) ?: return true
        return record.supports(target)
    }

    internal fun initializationIssue(detail: String?): String = when {
        detail.isNullOrBlank() -> "初始化超时或脚本无响应"
        detail == "脚本未返回可播放地址" -> "初始化失败，未返回平台和音质声明"
        else -> detail
    }

    suspend fun health(c: Context, source: Source): List<String> {
        if (source.needsKey) return listOf(setupHint)
        if (!source.enabled) return listOf("已停用，跳过检查")
        val lines = listOfNotNull(SourceRepair.advisory(source.key, source.httpConsent)) + checkSource(c, source)
        if (sources(c).none { it.key == source.key }) return listOf("音源已变化，请重新检查")
        val time = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date())
        val report = lines + "声明检查 · $time · 非歌曲实测"
        if (sources(c).any { it.key == source.key }) {
            val store = prefs(c)
            val stamp = if (store.contains("miss.${source.key}") || capabilities.get(source.key).isNullOrEmpty()) 0L else System.currentTimeMillis()
            store.edit().putInt("formatSchema.${source.key}", 268).putLong("reportTime.${source.key}", stamp)
                .putString("report.${source.key}", report.joinToString("\n")).apply()
        }
        MusicSourceLog.capability("health id=${source.key} name=${source.name} lines=${report.size}")
        return report
    }

    private suspend fun checkSource(c: Context, source: Source): List<String> {
        val caps = probeCapabilities(c, source) ?: return listOf(capabilityIssue(c, source))
        if (caps.isEmpty()) return listOf("已初始化，未声明可识别的音乐平台")
        return caps.map { (id, quality) ->
            val saved = prefs(c).getStringSet("measured.${source.key}.$id", null).orEmpty()
            val play = quality.play.joinToString(" / ").ifEmpty { "音质未声明" }
            val download = quality.save?.joinToString(" / ")?.ifEmpty { "不支持" } ?: "未单独声明"
            if (id == "mf" && quality.play.isEmpty() && (quality.save == null || quality.save.isEmpty())) {
                val kind = controller(c).state().records.firstOrNull { it.id == source.key }?.let { ScriptKinds.get(c, it) }
                if (kind == ScriptKinds.Kind.MUSIC_FREE) "MusicFree · 按曲匹配 · 未声明音质（按脚本默认档尝试）"
                else "MusicFree · 按曲匹配 · 歌词插件（仅歌词，不支持播放或下载）"
            } else "${names[id]} · 声明播放 $play · 下载 $download" + if (saved.isEmpty()) "" else " · 已实测保存 ${saved.map { AudioQuality.description(it) ?: it }.sorted().joinToString()}"
        }
    }

    internal fun filterSources(rows: List<Source>, query: String, status: Int, reports: Map<String, List<String>>, due: Set<String>): List<Source> {
        val words = query.lowercase().split(Regex("""[\s　]+""")).filter { it.isNotBlank() }
            .map {
                when (it) {
                    "lx", "落雪" -> "洛雪"
                    "mf" -> "musicfree"
                    "wanxiang" -> "万象"
                    else -> it
                }
            }
        return rows.filter { s ->
            val include = when (status) {
                1 -> s.ready
                2 -> !s.ready
                3 -> s.key in due
                4 -> s.kind.startsWith("洛雪")
                5 -> s.kind == "MusicFree"
                else -> true
            }
            include && words.all { word ->
                s.name.contains(word, true) || s.adapterKind.contains(word, true) ||
                    (s.wanTemplate && ("万象音乐源".contains(word) || s.needsKey && "待填写密钥".contains(word))) ||
                    reports[s.key]?.any { it.contains(word, true) } == true
            }
        }
    }

    fun ordered(c: Context, song: Song, quality: String? = null, save: Boolean = quality != null): List<Source> =
        orderedList(c, song, quality)

    private fun orderedList(c: Context, song: Song, quality: String?): List<Source> {
        val state = controller(c).state()
        val byId = state.records.associateBy { it.id }
        return state.enabledIds.mapNotNull { byId[it] }.map { toSource(c, it, state) }.filter { it.ready }
    }

    internal fun supportsActive(info: Map<String, Levels>?, active: Collection<String>): Boolean =
        active.any { id -> val code = platformCode(id); code.isNotEmpty() && (info == null || "mf" in info || code in info) }

    // Capability checks on the controller thread must not open and scan script files.
    internal fun playbackPlugins(c: Context): List<PlaybackInputs.Plugin> =
        controller(c).state().enabledRecords.distinctBy { it.id }.filter { configured(c, it) }.map {
            PlaybackInputs.Plugin(it.id, it.runtimeKey, it.capabilities.keys)
        }

    internal fun canWarm(c: Context) = foreground.get() == 0 && locks.none { it.isLocked } &&
        !NetworkTrafficPolicy.isMetered(c)

    internal fun directCount(c: Context, song: Song): Int {
        val platform = SourcePlatform.tryFromCode(platform(song)) ?: return 0
        return controller(c).state().enabledFor(platform).count { configured(c, it) }
    }

    internal fun hasDeclaredInput(c: Context, song: Song): Boolean {
        val state = controller(c).state()
        val platform = SourcePlatform.tryFromCode(platform(song)) ?: return false
        return state.enabledRecords.any { it.supports(platform) && configured(c,it) }
    }

    internal fun hasInput(c: Context, active: Collection<String>, includeGeneric: Boolean = true): Boolean {
        val state = controller(c).state()
        if (state.enabledRecords.isEmpty()) return false
        return active.any { id ->
            val platform = SourcePlatform.tryFromCode(platformCode(id)) ?: return@any false
            state.enabledRecords.any { (it.capabilities.isEmpty() || it.supports(platform)) && configured(c,it) }
        }
    }

    internal fun downloadLevels(levels: Levels?, confirmed: Boolean): List<String> =
        levels?.save ?: if (confirmed) levels?.play.orEmpty() else emptyList()

    internal fun downloadTargets(info: Map<String, Levels>?, origin: String, active: Collection<String>, quality: String?, confirmed: Boolean = false): Set<String> {
        if (info == null || origin !in active) return emptySet()
        return active.distinctBy(::platformCode).filterTo(mutableSetOf()) { id ->
            val levels = downloadLevels(info[platformCode(id)], confirmed)
            platformCode(id) != platformCode(origin) && id in nativeSources && levels.isNotEmpty() && (quality == null || AudioQuality.equivalent(quality, levels) != null)
        }
    }

    internal fun downloadCapabilities(c: Context, source: Source): Map<String, Levels>? {
        if (!source.ready) return null
        val service = controller(c)
        val record = service.state().enabledRecords.firstOrNull { it.id == source.key } ?: return null
        return record.capabilities.mapKeys { (platform, _) -> platform.code }.mapValues { (platform, list) ->
            Levels(list.map { it.code }, service.runtime.saveLevels(record, platform))
        }
    }

    internal fun downloadTargets(c: Context, origin: String, active: Collection<String>, quality: String?, grants: Set<String> = emptySet()): Set<String> =
        buildSet {
            for (source in orderedSources(c)) {
                addAll(downloadTargets(downloadCapabilities(c, source), origin, active, quality, true))
            }
        }

    fun cachedLevels(song: Song, source: Source, grants: Set<String> = emptySet()): List<String>? {
        if (!source.ready) return emptyList()
        val record = controllerCurrent(source.key) ?: return null
        if (record.capabilities.isEmpty()) return null
        val platform = SourcePlatform.tryFromCode(platform(song)) ?: return emptyList()
        val qualities = record.qualitiesFor(platform)
        lastController?.runtime?.saveLevels(record,platform.code)?.let { return it }
        if (qualities.isEmpty()) return emptyList()
        // CyShineMusic only exposes musicUrl and declares play qualities. When the
        // source is explicitly allowed (grants), treat its declared quality list as
        // available for downloads too; otherwise it remains play-only.
        return qualities.map { it.code }
    }

    private var lastController: MusicSourceController? = null

    private fun controllerCurrent(id: String): MusicSourceRecord? = lastController?.state()?.records?.firstOrNull { it.id == id }

    internal fun bindController(controller: MusicSourceController) {
        lastController = controller
    }

    suspend fun qualities(c: Context, song: Song, source: Source, longRetry: Boolean = false): List<String> {
        if (!longRetry) cachedLevels(song, source)?.let { return it }
        probeCapabilities(c, source)
        return cachedLevels(song, source).orEmpty()
    }

    suspend fun forDownload(
        c: Context, song: Song, source: Source, quality: String, grants: Set<String> = emptySet(),
        note: (String) -> Unit = {}, onStart: () -> Unit = {},
    ): Song? = runOne(c, song, source, quality = quality, download = true, onStart = onStart, note = note)


    suspend fun lyrics(c: Context, song: Song, preferred: String?, allowed: () -> Boolean): btm.m.auraplayer.lyrics.ResolvedLyrics? {
        // CyShineMusic sources only expose musicUrl; lyric lookup therefore keeps the
        // legacy script probe path only when the script advertises lyric support.
        val list = withContext(Dispatchers.IO) {
            val state = controller(c).state()
            val byId = state.records.associateBy { it.id }
            state.enabledIds.mapNotNull { byId[it] }.map { toSource(c, it, state) }.filter { it.ready }
        }
        for (src in list) {
            currentCoroutineContext().ensureActive()
            while (foreground.get() > 0 && allowed()) delay(100)
            if (!allowed()) return null
            var response: JSONObject? = null
            withTimeoutOrNull(1600L) { runOne(c, song, src, lyric = { response = it }) }
            val raw = response ?: continue
            if (sources(c).none { it.key == src.key } || !allowed()) continue
            val result = withContext(Dispatchers.Default) { btm.m.auraplayer.lyrics.scriptLyrics(raw, song.duration) }
            if (result != null && sources(c).any { it.key == src.key } && allowed()) return result
        }
        return null
    }

    private fun limit(src: Source) {
        rateLimitedUntil[src.key] = android.os.SystemClock.elapsedRealtime() + 60000L
    }

    /**
     * Resolve one source at a specific quality through the CyShine runtime.
     * [probe]/[lyric] are retained for the legacy call shape; CyShine only declares
     * musicUrl so capability probing goes through [probeCapabilities].
     */
    private suspend fun runOne(
        c: Context, song: Song, source: Source, quality: String? = null,
        download: Boolean = false, probe: ((JSONObject) -> Unit)? = null, onStart: () -> Unit = {}, lyric: ((JSONObject) -> Unit)? = null,
        note: (String) -> Unit = {},
    ): Song? {
        if (source.needsKey) { note(setupHint); return null }
        if (!source.enabled || sources(c).none { it.key == source.key }) return null
        val until = rateLimitedUntil[source.key]
        if (until != null) {
            if (android.os.SystemClock.elapsedRealtime() < until) { note("音源已限流，请稍后再试"); return null }
            rateLimitedUntil.remove(source.key, until)
        }
        if (probe != null) {
            val caps = probeCapabilities(c, source) ?: return null
            val out = JSONObject()
            val platforms = JSONObject()
            for ((key, levels) in caps) {
                platforms.put(key, JSONObject().put("play", JSONArray(levels.play)).put("save", levels.save?.let { JSONArray(it) }))
            }
            out.put("platforms", platforms)
            probe(out)
            return null
        }
        if (lyric != null) {
            note("当前音源仅声明 musicUrl，不支持歌词")
            return null
        }
        val record = controller(c).state().records.firstOrNull { it.id == source.key } ?: run {
            note("音源文件缺失或内容已改变，请重新导入"); return null
        }
        val platform = SourcePlatform.tryFromCode(platform(song)) ?: run {
            note("脚本未声明支持当前平台或音质"); return null
        }
        val requested = if (quality != null) sourceQualityCode(quality) else sourceQualityCode(qualityForTarget(c, song, playTarget(c, song)))
        val declared = record.qualitiesFor(platform)
        val downloads = controller(c).runtime.saveLevels(record,platform.code)
        if (download && downloads != null && requested.code !in downloads) {
            note("插件未提供此下载档位"); return null
        }
        if ((!download || downloads == null) && declared.isNotEmpty() && requested !in declared) {
            note("脚本未声明支持当前平台或音质"); return null
        }
        return try {
            withTimeout(17500L) {
                locks[(source.key.hashCode() and 15) + (if (download) 16 else 0)].withLock {
                    ensureActive()
                    if (sources(c).none { it.key == source.key && it.ready }) return@withLock null
                    onStart()
                    val script = withContext(Dispatchers.IO) { readScript(c, record) }
                    val url = (if(download) controller(c).downloader else controller(c).tester).resolveWithSource(
                        record = record, script = script,
                        musicInfo = musicInput(c,song,requested).put("isDownload",download),
                        sourceCode = platform.code, quality = requested,
                    )
                    acceptUrl(c, song, source, record, url, note)
                }
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            note("解析超时"); null
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive(); null
        } catch (_: java.net.UnknownHostException) {
            note(SourceRepair.DNS); null
        } catch (e: Exception) {
            note(e.message?.takeIf { it.isNotBlank() }?.take(80) ?: "脚本执行或返回格式异常"); null
        }
    }

    private suspend fun acceptUrl(
        c: Context, song: Song, source: Source, record: MusicSourceRecord,
        resolved: ResolvedMusicUrl, note: (String) -> Unit,
    ): Song? {
        val url = mediaLink(resolved.url, source.httpConsent && SourceRepair.supportsHttp(source)) ?: run {
            note("音频地址格式、域名或端口不受支持"); return null
        }
        // DNS is checked by audioClient on the real connection, including every redirect.
        if (sources(c).none { it.key == source.key && it.ready }) { note("音源已停用"); return null }
        SourceHealth.live.link(SourceHealth.Route(record.id,platform(song),resolved.requested.code),url.host)
        if (SourceHealth.live.hostBlocked(url.host)) {
            note("音频域名证书校验失败，已暂停使用此地址")
            return null
        }
        MusicSourceLog.resolve("accept id=${record.id} op=${resolved.operation} platform=${platform(song)} requested=${resolved.requested.code} reported=${resolved.reported?.code ?: "unknown"} host=${url.host}")
        val headers = resolved.headers.filter { (name, value) ->
            !name.equals("Range",true) && !name.equals("If-Range",true) &&
                !name.equals(CLEAR_HTTP_HEADER,true) && !name.equals("Proxy-Authorization",true) &&
                SourceRepair.validHeaderName(name) && SourceRepair.validHeaderValue(value) &&
                !SourceRepair.isTransportHeader(name) && (SourceRepair.publicHeader(name) || source.headerConsent)
        }
        val stream=song.copy(uri = url.toString(), cloud = false, provider = source.tag,
            audioRequest = if (headers.isEmpty()) null else AudioRequestHeaders(headers))
        val digest=routeDigest(stream)
        if(SourceHealth.live.invalid(digest)) { note("音源重复返回了失效音频");return null }
        SourceHealth.live.address(SourceHealth.Route(record.id,platform(song),resolved.requested.code),digest,resolved.operation,song.key)
        return stream
    }

    fun recorded(c: Context, song: Song, source: Source, level: String, actual: String?) {
        if (actual == null || AudioQuality.description(actual) == null || sources(c).none { it.key == source.key }) return
        if (AudioQuality.sameTier(actual, level)) {
            outcome(c, song, source, "download:" + level, true)
            SourceHealth.live.downloaded(SourceHealth.Route(source.key,platform(song),actual))
        }
        val key = "measured.${source.key}.${platform(song)}"
        val store = prefs(c)
        store.edit().putStringSet(key, store.getStringSet(key, null).orEmpty() + actual).apply()
    }

    internal fun sourceLevels(level: String, musicFree: Boolean): List<String> = when (level) {
        "standard" -> if (musicFree) listOf("standard") else listOf("128k")
        "higher", "exhigh" -> if (musicFree) listOf("high") else listOf("320k")
        "lossless" -> if (musicFree) listOf("super") else listOf("flac", "flac24bit")
        "hires" -> if (musicFree) emptyList() else listOf("flac24bit")
        else -> emptyList()
    }

    internal fun recentQuality(c: Context, song: Song, target: btm.m.auraplayer.playback.StreamQuality): Boolean {
        val now = System.currentTimeMillis()
        val store = prefs(c)
        return sources(c).any { source ->
            source.ready && SourceQuality.choices(target, source.kind == "MusicFree", emptyList(), null).any { code ->
                DefaultUpgrade.bestSource(SourceQuality.codeRank(code), target) &&
                    rank(store.getLong(outcomeKey(song, source, code), 0), now) < 0
            }
        }
    }

    internal fun latestUpdates(c: Context): List<MusicSourceUpdateNotice> = controller(c).updates.notices

    internal fun latestUpdateFor(c: Context, source: Source): MusicSourceUpdateNotice? {
        val record = controller(c).state().records.firstOrNull { it.id == source.key } ?: return null
        return controller(c).updates.latestFor(record)
    }

    suspend fun checkForUpdate(c: Context, source: Source, showAgain: Boolean = false): Boolean =
        controller(c).checkForUpdate(source.key, showAgain)

    suspend fun checkAllForUpdates(c: Context) = controller(c).checkAllForUpdates()

    internal fun dismissUpdate(c: Context, notice: MusicSourceUpdateNotice) = controller(c).updates.dismiss(notice)

    suspend fun applyUpdate(c: Context, notice: MusicSourceUpdateNotice): Boolean = controller(c).updateScript(notice)

    suspend fun exportSourceBackup(c: Context): JSONObject = controller(c).exportForBackup()

    suspend fun restoreSourceBackup(c: Context, value: JSONObject) = controller(c).applyFromBackup(value)
}
