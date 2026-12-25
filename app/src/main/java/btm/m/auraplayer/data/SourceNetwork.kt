package btm.m.auraplayer.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Network installer for LX / MusicFree scripts and subscriptions.
 *
 * Supports direct JS URLs, MusicFree-style subscription JSON (`plugins` arrays, nested
 * subscriptions, relative URLs), batch subscription links and plugin-list HTML pages.
 * Public and local network URLs are checked on every redirect; plain HTTP is
 * only allowed after the caller explicitly confirms it.
 */
internal object SourceNetwork {
    data class Entry(val name: String, val url: String, val code: String, val kind: String)
    data class Result(val entries: List<Entry>, val failures: List<String>)
    class Failure(message: String) : Exception(message)

    private const val MAX_SCRIPT_BYTES = kMaxMusicSourceScriptBytes
    private const val MAX_TOTAL_BYTES = 128L * 1024 * 1024
    private const val MAX_ENTRIES = Int.MAX_VALUE
    private const val MAX_DEPTH = 3

    private val client by lazy {
        FusionScript.client.newBuilder()
            .dns(okhttp3.Dns.SYSTEM)
            .callTimeout(20, TimeUnit.SECONDS)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    fun normalizeUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it < ' ' }) return null
        val withScheme = if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(trimmed)) trimmed else "https://$trimmed"
        val url = withScheme.toHttpUrlOrNull() ?: return null
        return if (allowedUrl(withScheme)) url.toString() else null
    }

    fun isHttp(raw: String): Boolean = raw.trim().startsWith("http://", ignoreCase = true)

    fun splitInput(raw: String): List<String> =
        raw.trim().split(Regex("""[\s　]+""")).map { it.trim() }.filter { it.isNotEmpty() }.take(MAX_ENTRIES)

    fun needsHttpConsent(raw: String): Boolean = splitInput(raw).any { normalizeUrl(it)?.let(::isHttp) == true }

    private fun allowedUrl(raw: String): Boolean {
        if (raw.isBlank() || raw.any { it < ' ' }) return false
        val url = raw.toHttpUrlOrNull() ?: return false
        if(url.username.isNotEmpty() || url.password.isNotEmpty())return false
        if(url.host.matches(Regex("[0-9.]+")) || ':' in url.host){
            val ip=runCatching { java.net.InetAddress.getByName(url.host) }.getOrNull()
            if(ip?.isSiteLocalAddress==true)return true
        }
        if(url.host.endsWith(".local"))return true
        return when (url.scheme) {
            "https" -> FusionScript.httpsAllowed(raw)
            "http" -> FusionScript.httpMediaAllowed(raw)
            else -> false
        }
    }

    private fun resolveUrl(raw: String, base: HttpUrl): String {
        val value = raw.trim().replace("&amp;", "&")
        if (value.isEmpty()) throw Failure("链接为空或过长")
        if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(value)) return value
        val resolved = if (value.startsWith("//")) {
            base.scheme + ":" + value
        } else base.resolve(value)?.toString() ?: throw Failure("无法解析相对地址")
        return resolved
    }

    private suspend fun fetchText(raw: String, allowHttp: Boolean, totalBytes: java.util.concurrent.atomic.AtomicLong): String =
        withContext(Dispatchers.IO) {
            var current = raw.toHttpUrlOrNull() ?: throw Failure("无效链接")
            var hops = 0
            while (true) {
                val textUrl = current.toString()
                if (!allowedUrl(textUrl)) throw Failure("不支持的音源地址")
                if (current.scheme == "http" && !allowHttp) throw Failure("HTTP 地址需要先确认明文风险")
                val request = Request.Builder().url(current)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
                    .header("Accept", "*/*")
                    .build()
                val t0 = android.os.SystemClock.elapsedRealtime()
                val linkId = FusionScript.digest(textUrl).take(12)
                MusicSourceLog.http("install begin route=$linkId host=${current.host} port=${current.port} hop=$hops")
                val call = client.newCall(request)
                val hook = CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { call.cancel() }
                }
                var redirect: String? = null
                try {
                    call.execute().use { response ->
                        MusicSourceLog.http("install response route=$linkId code=${response.code} type=${response.header("Content-Type")} elapsedMs=${android.os.SystemClock.elapsedRealtime()-t0}")
                        if (response.code in setOf(301, 302, 303, 307, 308)) {
                            val location = response.header("Location")
                            if (location.isNullOrBlank() || location.length > 4096 || location.any { it < ' ' } || ++hops > 4)
                                throw Failure("重定向次数过多或地址无效")
                            redirect = current.resolve(location)?.toString() ?: throw Failure("重定向地址无效")
                        } else {
                            if (response.code !in 200..299) throw Failure("HTTP ${response.code}")
                            val body = response.peekBody((MAX_SCRIPT_BYTES + 1).toLong()).bytes()
                            if (body.size > MAX_SCRIPT_BYTES) throw Failure("脚本内容超过 16 MiB 上限")
                            val total = totalBytes.addAndGet(body.size.toLong())
                            if (total > MAX_TOTAL_BYTES) throw Failure("本次下载总大小超过 128 MiB 上限")
                            return@withContext body.toString(Charsets.UTF_8).removePrefix("\uFEFF")
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Failure) {
                    throw e
                } catch (e: IOException) {
                    MusicSourceLog.failure("install route=$linkId",e)
                    throw Failure("网络请求失败：${e.message?.take(60) ?: e.javaClass.simpleName}")
                } finally {
                    hook.cancel()
                }
                current = (redirect ?: throw Failure("重定向地址为空")).toHttpUrlOrNull() ?: throw Failure("重定向地址无效")
            }
            @Suppress("UNREACHABLE_CODE") ""
        }

    private fun looksJson(text: String): Boolean {
        val t = text.trimStart()
        return t.startsWith("{") || t.startsWith("[")
    }

    private fun looksHtml(text: String): Boolean {
        val t = text.trimStart().take(2048).lowercase()
        return t.startsWith("<!doctype html") || t.startsWith("<html") || (t.contains("<html") && t.contains("</html"))
    }

    private suspend fun collectUrl(
        raw: String,
        base: HttpUrl?,
        nameHint: String?,
        depth: Int,
        allowHttp: Boolean,
        visited: MutableSet<String>,
        entries: MutableList<Entry>,
        failures: MutableList<String>,
        totalBytes: java.util.concurrent.atomic.AtomicLong,
    ) {
        if (entries.size >= MAX_ENTRIES) return
        val resolved = if (base != null) resolveUrl(raw, base) else normalizeUrl(raw) ?: throw Failure("链接格式或域名不受支持")
        val url = resolved.toHttpUrlOrNull()?.newBuilder()?.fragment(null)?.build()?.toString() ?: throw Failure("无效链接")
        if (!allowedUrl(url)) throw Failure("不支持的音源地址")
        if(normalizeUrl(url) == null) throw Failure("链接格式或域名不受支持")
        if (!visited.add(url)) return
        if (depth > MAX_DEPTH) throw Failure("订阅嵌套层级过深")
        if (url.toHttpUrlOrNull()?.scheme == "http" && !allowHttp) throw Failure("HTTP 地址需要先确认明文风险")
        val text = fetchText(url, allowHttp, totalBytes)
        collectText(text, url.toHttpUrlOrNull()!!, nameHint, depth, allowHttp, visited, entries, failures, totalBytes)
    }

    private suspend fun collectText(
        text: String,
        sourceUrl: HttpUrl,
        nameHint: String?,
        depth: Int,
        allowHttp: Boolean,
        visited: MutableSet<String>,
        entries: MutableList<Entry>,
        failures: MutableList<String>,
        totalBytes: java.util.concurrent.atomic.AtomicLong,
    ) {
        if (entries.size >= MAX_ENTRIES) return
        val trimmed = text.trimStart()
        when {
            looksJson(trimmed) -> {
                val parsed = try {
                    JSONTokener(trimmed).nextValue()
                } catch (_: Exception) {
                    throw Failure("订阅 JSON 格式错误")
                }
                collectJson(parsed, sourceUrl, nameHint, depth, allowHttp, visited, entries, failures, totalBytes)
            }
            looksHtml(trimmed) -> {
                val copied = Regex("""data-copy\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                    .findAll(trimmed).map { it.groupValues[1] }.take(MAX_ENTRIES).toList()
                val docs = copied.ifEmpty {
                    Regex("""href\s*=\s*["']([^"'#]+\.(?:js|json|php)(?:\?[^"']*)?)["']""", RegexOption.IGNORE_CASE)
                        .findAll(trimmed).map { it.groupValues[1] }.filter { it.isNotBlank() }.distinct().take(MAX_ENTRIES).toList()
                }
                if (docs.isEmpty()) throw Failure("网页中未找到可导入的脚本链接")
                for (raw in docs) {
                    try {
                        collectUrl(raw, sourceUrl, null, depth + 1, allowHttp, visited, entries, failures, totalBytes)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (failures.size < 20) failures.add("${raw.take(60)}：${e.message ?: e.javaClass.simpleName}")
                    }
                }
            }
            else -> {
                if (text.length !in 20..MAX_SCRIPT_BYTES) throw Failure("脚本内容过短或过长")
                val kind = runCatching { FusionScript.format(text) }.getOrElse {
                    if (runCatching { MusicSourceMetadataParser.parse(text) }.isSuccess) "洛雪候选"
                    else throw Failure("未找到脚本名称或引擎声明")
                }
                if (entries.any { it.code == text }) return
                val metaName = Regex("@name[ \\t]+([^\\r\\n*]{1,48})").find(text.take(8192))?.groupValues?.get(1)?.trim()
                val baseName = sourceUrl.pathSegments.lastOrNull { it.isNotBlank() }?.take(48)?.ifBlank { null }
                    ?: sourceUrl.toString().substringBefore('?').substringAfterLast('/').take(48).ifBlank { "网络脚本" }
                val name = metaName?.takeIf { it.isNotBlank() } ?: nameHint?.takeIf { it.isNotBlank() } ?: baseName
                entries.add(Entry(name, sourceUrl.toString(), text, kind))
            }
        }
    }

    private suspend fun collectJson(
        value: Any?,
        base: HttpUrl,
        nameHint: String?,
        depth: Int,
        allowHttp: Boolean,
        visited: MutableSet<String>,
        entries: MutableList<Entry>,
        failures: MutableList<String>,
        totalBytes: java.util.concurrent.atomic.AtomicLong,
    ) {
        if (value == null || entries.size >= MAX_ENTRIES) return
        when (value) {
            is JSONArray -> {
                for (i in 0 until value.length()) {
                    if (entries.size >= MAX_ENTRIES) break
                    val item = value.opt(i)
                    try {
                        when (item) {
                            is String -> collectUrl(item, base, nameHint, depth + 1, allowHttp, visited, entries, failures, totalBytes)
                            is JSONObject -> collectJsonObject(item, base, nameHint, depth, allowHttp, visited, entries, failures, totalBytes)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (failures.size < 20) failures.add(item.toString().take(60) + "：" + (e.message ?: e.javaClass.simpleName))
                    }
                }
            }
            is String -> collectUrlOrIgnore(value, base, nameHint, depth, allowHttp, visited, entries, failures, totalBytes)
            is JSONObject -> collectJsonObject(value, base, nameHint, depth, allowHttp, visited, entries, failures, totalBytes)
        }
    }

    private suspend fun collectUrlOrIgnore(
        raw: String, base: HttpUrl, nameHint: String?, depth: Int, allowHttp: Boolean,
        visited: MutableSet<String>, entries: MutableList<Entry>, failures: MutableList<String>,
        totalBytes: java.util.concurrent.atomic.AtomicLong,
    ) {
        try {
            collectUrl(raw, base, nameHint, depth + 1, allowHttp, visited, entries, failures, totalBytes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (failures.size < 20) failures.add(raw.take(60) + "：" + (e.message ?: e.javaClass.simpleName))
        }
    }

    private suspend fun collectJsonObject(
        obj: JSONObject,
        base: HttpUrl,
        nameHint: String?,
        depth: Int,
        allowHttp: Boolean,
        visited: MutableSet<String>,
        entries: MutableList<Entry>,
        failures: MutableList<String>,
        totalBytes: java.util.concurrent.atomic.AtomicLong,
    ) {
        val declaredBase = obj.optString("baseUrl").takeIf { it.isNotBlank() }
        val childBase = try {
            declaredBase?.let { resolveUrl(it, base).toHttpUrlOrNull() } ?: base
        } catch (_: Exception) { base }
        val hint = obj.optString("name").trim().takeIf { it.isNotBlank() } ?: nameHint
        var handled = false
        for (key in listOf("plugins", "sources", "scripts", "items", "list", "data")) {
            if (!obj.has(key)) continue
            val v = obj.opt(key) ?: continue
            if (v is JSONObject || v is JSONArray) {
                handled = true
                val descriptor = listOf("url", "src", "source", "link", "download", "file", "path").any { v is JSONObject && v.has(it) && v.optString(it).isNotBlank() }
                if (v is JSONObject && !descriptor) {
                    val ks = v.keys()
                    while (ks.hasNext() && entries.size < MAX_ENTRIES) {
                        val k = ks.next()
                        val child = v.opt(k)
                        try {
                            when (child) {
                                is String -> collectUrlOrIgnore(child, childBase, k, depth, allowHttp, visited, entries, failures, totalBytes)
                                is JSONObject -> collectJsonObject(child, childBase, child.optString("name").ifBlank { k }, depth, allowHttp, visited, entries, failures, totalBytes)
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (e: Throwable) { if (failures.size < 20) failures.add(k.take(40) + "：" + (e.message ?: e.javaClass.simpleName)) }
                    }
                } else {
                    collectJson(v, childBase, hint, depth, allowHttp, visited, entries, failures, totalBytes)
                }
            }
        }
        if (handled) return
        val url = listOf("url", "src", "source", "link", "download", "file", "path")
            .firstNotNullOfOrNull { key -> obj.optString(key).trim().takeIf { it.startsWith("http", true) || it.startsWith("/") || it.startsWith("./") || it.startsWith("../") || it.contains('.') } }
        if (url != null) {
            collectUrlOrIgnore(url, childBase, hint, depth, allowHttp, visited, entries, failures, totalBytes)
        }
    }

    suspend fun fetch(c: Context, raw: String, allowHttp: Boolean = false): Result = withContext(Dispatchers.IO) {
        val parts = splitInput(raw)
        if (parts.isEmpty()) throw Failure("请输入链接")
        if (parts.size > MAX_ENTRIES) throw Failure("批量链接数量超过 $MAX_ENTRIES 个上限")
        val visited = linkedSetOf<String>()
        val entries = mutableListOf<Entry>()
        val failures = mutableListOf<String>()
        val totalBytes = java.util.concurrent.atomic.AtomicLong(0)
        for (part in parts) {
            if (entries.size >= MAX_ENTRIES) break
            val normalized = normalizeUrl(part)
            if (normalized == null) {
                if (failures.size < 20) failures.add("${part.take(60)}：链接格式或域名不受支持")
                continue
            }
            if (isHttp(normalized) && !allowHttp) {
                if (failures.size < 20) failures.add("${part.take(60)}：HTTP 地址需要先确认明文风险")
                continue
            }
            try {
                collectUrl(normalized, null, null, 0, allowHttp, visited, entries, failures, totalBytes)
            } catch (e: CancellationException) { throw e }
            catch (e: Throwable) {
                if (failures.size < 20) failures.add("${part.take(60)}：${e.message ?: e.javaClass.simpleName}")
            }
        }
        if (entries.isEmpty()) {
            throw Failure(if (failures.isNotEmpty()) "未找到可用脚本：${failures.first()}" else "未在链接中找到脚本或插件")
        }
        Result(entries, failures)
    }
}
