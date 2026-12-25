// Ported from CyShineMusic lib/core/music_sources/quickjs_music_source_worker.dart,
// quickjs_music_source_runtime.dart and music_source_runtime.dart.
package btm.m.auraplayer.data

import android.content.Context
import android.util.Base64
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import kotlinx.coroutines.CoroutineStart
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Process-wide immutable application assets only. Never evaluate a user script here. */
internal object MusicSourceBootstrap {
    @Volatile private var builtIn: String? = null
    private val started = java.util.concurrent.atomic.AtomicBoolean(false)

    fun preload(context: Context): String = builtIn ?: synchronized(this) {
        builtIn ?: context.assets.open("music_source_preload.js").bufferedReader(Charsets.UTF_8)
            .use { it.readText() }.also { builtIn = it }
    }

    suspend fun prepare(context: Context) {
        if (builtIn != null || !started.compareAndSet(false, true)) return
        val begin = android.os.SystemClock.elapsedRealtime()
        try {
            val sources = MusicSourceController.get(context).state().enabledRecords
            if (sources.none { it.capabilities.isNotEmpty() && it.lastError == null }) return
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (builtIn != null) return
            preload(context)
            // Load the native library without keeping a VM, registering bridges or touching playback slots.
            QuickJs.create(Dispatchers.IO).close()
            MusicSourceLog.lifecycle("bootstrap ready ms=" + (android.os.SystemClock.elapsedRealtime() - begin))
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            MusicSourceLog.lifecycle("bootstrap skipped " + e.javaClass.simpleName)
        } catch (e: LinkageError) {
            MusicSourceLog.lifecycle("bootstrap unavailable " + e.javaClass.simpleName)
        } finally {
            started.set(false)
        }
    }
}

/** Single QuickJS engine ported from CyShineMusic QuickJsMusicSourceWorker. */
internal class QuickJsMusicSourceEngine(private val context: Context) {
    @Volatile private var declared = false
    @Volatile private var evaluated = false
    @Volatile private var engineId = ""
    private var created = 0L
    private val timerCount = AtomicInteger()
    private val requestCount = AtomicInteger()
    private fun trace() = "engine=$engineId src=" + currentMeta.optString("id").take(12) +
        " ms=" + (android.os.SystemClock.elapsedRealtime()-created) + " timers=" + timers.size + "/" + timerCount.get() +
        " http=" + httpJobs.size + "/" + requestCount.get() + " active=" + activeCalls.size + " evaluated=$evaluated inited=$declared "
    private val app = context.applicationContext
    @Volatile private var qjs: QuickJs? = null
    private val timers = ConcurrentHashMap<Int, Job>()
    private val httpJobs = ConcurrentHashMap<String, Job>()
    private val evaluation = Mutex()
    private suspend fun evaluate(runtime: QuickJs, code: String, file: String) = evaluation.withLock {
        if (disposed || runtime !== qjs || runtime.isClosed) throw CancellationException("音源已切换")
        runtime.evaluate<Any?>(code, file)
    }
    private val activeCalls = ConcurrentHashMap<String, okhttp3.Call>()
    private val pendingResolves = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val resolveStatus = ConcurrentHashMap<String, Int>()
    @Volatile private var loadDeferred: CompletableDeferred<JSONObject>? = null
    @Volatile private var currentMeta: JSONObject = JSONObject()
    @Volatile private var disposed = false
    private val requestCounter = AtomicInteger(0)
    private var engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    var onUpdate: ((MusicSourceUpdateNotice) -> Unit)? = null
    var onLog: ((String, String) -> Unit)? = null

    @Volatile var httpConsent: Boolean = false
    @Volatile var headerConsent: Boolean = false
    @Volatile var allowedHost: String? = null

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .addNetworkInterceptor { chain ->
                val url = chain.request().url
                if ((!url.isHttps && !httpConsent) ||
                    (allowedHost != null && url.host != allowedHost)) throw java.io.IOException("音源网络策略限制")
                chain.proceed(chain.request())
            }
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .dns(okhttp3.Dns.SYSTEM)
            .build()
    }

    val activeHttpCount: Int get() = activeCalls.size

    suspend fun load(arguments: JSONObject): JSONObject {
        dispose()
        engineId = MusicSourceLog.nextId()
        created = android.os.SystemClock.elapsedRealtime()
        declared = false
        evaluated = false
        timerCount.set(0)
        requestCount.set(0)
        disposed = false
        engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        currentMeta = JSONObject()
            .put("id", arguments.optString("id"))
            .put("name", arguments.optString("name"))
            .put("description", arguments.optString("description"))
            .put("author", arguments.optString("author"))
            .put("homepage", arguments.optString("homepage"))
            .put("version", arguments.optString("version"))
            .put("sourceKey", arguments.optString("sourceKey"))
            .put("rawScript", arguments.optString("script"))
        val script = arguments.optString("script")
        val scriptBytes = script.toByteArray(Charsets.UTF_8).size
        if (script.isEmpty() || scriptBytes > kMaxMusicSourceScriptBytes) {
            throw MusicSourceRuntimeException("音源脚本为空或超过 16 MiB")
        }
        val runtime = QuickJs.create(Dispatchers.IO)
        qjs = runtime
        runtime.memoryLimit = 128L * 1024 * 1024
        runtime.maxStackSize = 4L * 1024 * 1024
        runtime.evaluationTimeoutMillis = 30000L
        val loaded = CompletableDeferred<JSONObject>()
        loadDeferred = loaded
        installNative(runtime)
        try {
            MusicSourceLog.lifecycle(trace() + "engine create id=${arguments.optString("id")} runtimeId=${arguments.optString("sourceKey")} sha256=${FusionScript.digest(script)} slot=${Integer.toHexString(System.identityHashCode(this))} scriptBytes=$scriptBytes")
            evaluate(runtime, MusicSourceBootstrap.preload(app), "music_source_preload.js")
            val metadataJson = currentMeta.toString()
            val source = buildString {
                append("music_source_setup(").append(JSONObject.quote(metadataJson)).append(");\n")
                if (MusicSourceMetadataParser.musicFree(script)) {
                    append(context.assets.open("crypto-js-4.2.0.js").bufferedReader().use { it.readText() })
                    append("\n;")
                    append(context.assets.open("musicfree_bridge.js").bufferedReader().use { it.readText() })
                    append("\n;musicFreeLoad(function(module,exports,require){\n").append(script).append("\n});")
                } else append(script)
                append("\n;void 0;")
            }
            val info = withTimeout(kMusicSourceLoadTimeoutMs) {
                MusicSourceLog.lifecycle(trace() + "eval begin")
                evaluate(runtime, source, "music_source.js")
                evaluated = true
                MusicSourceLog.lifecycle(trace() + "evaluation returned declared=" + loaded.isCompleted)
                loaded.await()
            }
            MusicSourceLog.lifecycle(trace() + "engine load ok id=${arguments.optString("id")} sources=${info.optJSONObject("sources")?.length() ?: 0}")
            return info
        } catch (error: TimeoutCancellationException) {
            val why = if (declared) "已收到声明，脚本执行未结束" else if (evaluated) "未收到有效能力声明" else "脚本执行未返回"
            MusicSourceLog.lifecycle(trace() + "engine load timeout id=${arguments.optString("id")}")
            dispose()
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            throw MusicSourceRuntimeException("音源初始化超时，$why")
        } catch (error: MusicSourceRuntimeException) {
            MusicSourceLog.lifecycle(trace() + "engine load failed id=${arguments.optString("id")} reason=${MusicSourceLog.failure(error)}")
            dispose()
            throw error
        } catch (error: Throwable) {
            if (error is CancellationException) {
                dispose()
                throw error
            }
            MusicSourceLog.lifecycle(trace() + "engine load failed id=${arguments.optString("id")} error=${MusicSourceLog.failure(error)}")
            dispose()
            throw MusicSourceRuntimeException(error.message?.take(200)?.ifBlank { "音源初始化失败" } ?: "音源初始化失败")
        }
    }

    suspend fun resolve(arguments: JSONObject, operation:String=""): JSONObject {
        val runtime = qjs ?: throw MusicSourceRuntimeException("请先导入并启用音源")
        if (runtime.isClosed) throw MusicSourceRuntimeException("请先导入并启用音源")
        val requestId = "qjs_${requestCounter.incrementAndGet()}_${System.currentTimeMillis() * 1000L}"
        val deferred = CompletableDeferred<JSONObject>()
        pendingResolves[requestId] = deferred
        resolveStatus[requestId] = 0
        val payload = JSONObject(arguments.toString()).put("requestId", requestId)
        MusicSourceLog.resolve(trace() + "request id=$requestId op=$operation source=${payload.optString("source")} quality=${payload.optString("quality")} song=${payload.optJSONObject("musicInfo")?.optString("name").orEmpty()} singer=${payload.optJSONObject("musicInfo")?.optString("singer").orEmpty()} mid=${payload.optJSONObject("musicInfo")?.optString("songmid").orEmpty()}")
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val source = "__music_source_handle__('resolve', ${JSONObject.quote(payload.toString())})"
        try {
            val result = try {
                withTimeout(kMusicSourceResolveTimeoutMs) {
                    evaluate(runtime, source, "music_source_resolve.js")
                    deferred.await()
                }
            } catch (timeout: TimeoutCancellationException) {
                MusicSourceLog.resolve(trace() + "timeout id=$requestId elapsedMs="+(android.os.SystemClock.elapsedRealtime()-startedAt)+" activeHttp="+activeCalls.size)
                dispose()
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                throw MusicSourceRuntimeException("音源解析超时")
            }
            MusicSourceLog.resolve(trace() + "result id=$requestId elapsedMs="+(android.os.SystemClock.elapsedRealtime()-startedAt))
            return result
        } catch (error: CancellationException) {
            if (qjs === runtime) dispose()
            MusicSourceLog.resolve(trace() + "cancel id=$requestId")
            throw error
        } catch (error: Exception) {
            MusicSourceLog.resolve(trace() + "failure id=$requestId " + MusicSourceLog.failure(error))
            throw error
        } finally {
            pendingResolves.remove(requestId)
            resolveStatus.remove(requestId)
        }
    }

    fun dispose() {
        if (disposed && qjs == null) return
        disposed = true
        activeCalls.values.forEach { runCatching { it.cancel() } }
        activeCalls.clear()
        engineScope.cancel()
        timers.clear()
        httpJobs.clear()
        pendingResolves.values.forEach { if (!it.isCompleted) it.completeExceptionally(MusicSourceRuntimeException("音源运行时已关闭")) }
        pendingResolves.clear()
        resolveStatus.clear()
        loadDeferred?.takeIf { !it.isCompleted }?.completeExceptionally(MusicSourceRuntimeException("音源运行时已关闭"))
        loadDeferred = null
        val runtime = qjs
        qjs = null
        if (runtime != null) {
            runCatching { runtime.interruptEvaluation() }
            if (evaluation.tryLock()) {
                try { runCatching { runtime.close() } } finally { evaluation.unlock() }
            } else CoroutineScope(Dispatchers.IO).launch {
                evaluation.withLock { runCatching { runtime.close() } }
            }
            MusicSourceLog.lifecycle(trace() + "engine disposed")
        }
        currentMeta = JSONObject()
    }

    private fun installNative(runtime: QuickJs) {
        // Background requests and timers are owned by this engine, not an evaluation.
        // Each callback enters QuickJS in its own serial turn.
        val scope = engineScope
        runtime.function<String>("__music_source_native_call__") { args ->
            val action = args.getOrNull(0)?.toString().orEmpty()
            val dataJson = args.getOrNull(1)?.toString().orEmpty()
            val payload = runCatching { JSONObject(dataJson) }.getOrElse { JSONObject() }
            if (disposed || qjs !== runtime) return@function ""
            runCatching { handleNativeCall(runtime, scope, action, payload) }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    MusicSourceLog.lifecycle(trace() + "native call=$action failed ${error.javaClass.simpleName}: ${error.message?.let(DiagnosticPrivacy::scrub)?.take(140)}")
                }
            ""
        }
        runtime.function<String>("__music_source_md5__") { args ->
            val value = args.getOrNull(0)?.toString().orEmpty()
            MessageDigest.getInstance("MD5").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }
        runtime.function<String>("__music_source_bytes_to_b64__") { args ->
            val value = args.getOrNull(0)?.toString().orEmpty()
            val array = runCatching { JSONArray(value) }.getOrElse { JSONArray() }
            val bytes = ByteArray(array.length()) { index -> (array.optInt(index, 0) and 0xff).toByte() }
            Base64.encodeToString(bytes, Base64.NO_WRAP)
        }
        runtime.function<String>("__music_source_b64_to_bytes__") { args ->
            val value = args.getOrNull(0)?.toString().orEmpty()
            val bytes = Base64.decode(value, Base64.DEFAULT)
            JSONArray().apply { bytes.forEach { put(it.toInt() and 0xff) } }.toString()
        }
        runtime.function<String>("__music_source_aes_encrypt__") { args ->
            val data = args.getOrNull(0)?.toString().orEmpty()
            val key = args.getOrNull(1)?.toString().orEmpty()
            val iv = args.getOrNull(2)?.toString().orEmpty()
            val mode = args.getOrNull(3)?.toString().orEmpty()
            aesEncrypt(data, key, iv, mode)
        }
        runtime.function<String>("__music_source_rsa_encrypt__") { args ->
            val data = args.getOrNull(0)?.toString().orEmpty()
            val key = args.getOrNull(1)?.toString().orEmpty()
            val padding = args.getOrNull(2)?.toString().orEmpty()
            rsaEncrypt(data, key, padding)
        }
        runtime.function<Boolean>("__music_source_set_timeout__") { args ->
            val id = (args.getOrNull(0) as? Number)?.toInt() ?: return@function true
            val ms = ((args.getOrNull(1) as? Number)?.toLong() ?: 0L).coerceAtLeast(0L)
            if (disposed || runtime !== qjs) return@function false
            timerCount.incrementAndGet()
            if (ms >= 1000 || !declared) MusicSourceLog.lifecycle(trace() + "timer schedule id=$id delayMs=$ms")
            val timer = scope.launch(start = CoroutineStart.LAZY) {
                delay(ms)
                // Remove before evaluation so clearing a timer from its own callback
                // cannot cancel the rest of that callback or its init declaration.
                if (timers.remove(id, coroutineContext[Job]!!) && runtime === qjs && !disposed) {
                    if (ms >= 1000 || !declared) MusicSourceLog.lifecycle(trace() + "timer fire id=$id delayMs=$ms")
                    deliverEventSuspend(runtime, "timeout", id.toString())
                }
            }
            timers.put(id, timer)?.cancel()
            timer.invokeOnCompletion { timers.remove(id, timer) }
            timer.start()
            true
        }
        runtime.function<Boolean>("__music_source_clear_timeout__") { args ->
            (args.getOrNull(0) as? Number)?.toInt()?.let { timers.remove(it)?.cancel() }
            true
        }
    }

    private val methodToken = Regex("[A-Z0-9_.-]+")

    private fun handleNativeCall(runtime: QuickJs, scope: CoroutineScope, action: String, payload: JSONObject) {
        when (action) {
            "init" -> {
                declared = true
                val complete = loadDeferred
                if (complete == null || complete.isCompleted) { MusicSourceLog.lifecycle(trace()+"duplicate inited"); return }
                loadDeferred = null
                MusicSourceLog.lifecycle(trace() + "init received status=" + payload.optBoolean("status") + " declared=" +
                    (payload.optJSONObject("info")?.optJSONObject("sources")?.length() ?: 0) + " timers=" + timers.size + " http=" + activeCalls.size)
                if (payload.optBoolean("status", false)) {
                    complete.complete(payload.optJSONObject("info") ?: JSONObject())
                } else {
                    val reason = payload.optString("error", "音源初始化失败")
                    complete.completeExceptionally(MusicSourceRuntimeException(reason.ifBlank { "音源初始化失败" }))
                }
            }
            "resolveResult" -> {
                val requestId = payload.optString("requestId", "")
                val complete = pendingResolves[requestId]
                if (complete == null || complete.isCompleted) { MusicSourceLog.lifecycle(trace()+"late resolveResult id=$requestId"); return }
                if (payload.optBoolean("status", false)) {
                    val result = JSONObject().put("url", payload.optString("url", ""))
                        .put("quality",payload.optString("quality",""))
                        .put("expiresAt",payload.optLong("expiresAt",0L))
                        .put("headers",payload.optJSONObject("headers"))
                    MusicSourceLog.resolve(trace() + "response id=$requestId reported="+(MusicQuality.tryFromCode(result.optString("quality"))?.code ?: "unknown")+" expiresAt="+payload.optLong("expiresAt",0L)+" headers="+(result.optJSONObject("headers")?.length() ?: 0))
                    if (payload.has("fileName") && !payload.isNull("fileName")) {
                        result.put("fileName", payload.optString("fileName", ""))
                    }
                    complete.complete(result)
                } else {
                    val rawReason = payload.optString("error", "音源解析失败")
                    val reason = SourceHealth.resolutionError(resolveStatus[requestId], rawReason)
                    MusicSourceLog.resolve(trace() + "failed id=$requestId reason="+payload.optString("reason","source"))
                    complete.completeExceptionally(MusicSourceRuntimeException(reason.ifBlank { "音源解析失败" }))
                }
            }
            "log" -> {
                val level = payload.optString("level", "log")
                val message = payload.optString("message", "")
                onLog?.invoke(level, trace() + message)
            }
            "updateAlert" -> {
                MusicSourceLog.update(trace() + "updateAlert id=${payload.optString("sourceId")} runtimeId=${payload.optString("sourceKey")} url=${DiagnosticPrivacy.scrub(payload.optString("updateUrl")).take(160)} log=${DiagnosticPrivacy.scrub(payload.optString("log")).take(200)}")
                MusicSourceUpdateNotice.fromEvent(payload)?.let { onUpdate?.invoke(it) }
            }
            "httpRequest" -> {
                val requestId = payload.optString("requestId")
                requestCount.incrementAndGet()
                MusicSourceLog.http(trace() + "dispatch requestId=$requestId resolve=" + (pendingResolves.keys.firstOrNull() ?: "background"))
                val task = scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        executeHttp(runtime, requestId, payload)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        ensureActive()
                        MusicSourceLog.http(trace() + "error requestId=$requestId type=" + MusicSourceLog.failure(e))
                        deliverHttp(runtime, requestId, null, e.message?.take(300) ?: MusicSourceLog.failure(e))
                    }
                }
                httpJobs[requestId] = task
                task.invokeOnCompletion { httpJobs.remove(requestId, task) }
                task.start()
            }
            "httpCancel" -> {
                val requestId = payload.optString("requestId")
                httpJobs.remove(requestId)?.cancel()
                activeCalls.remove(requestId)?.let { call ->
                    runCatching { call.cancel() }
                    MusicSourceLog.http(trace() + "cancel requestId=$requestId")
                }
            }
        }
    }

    private suspend fun executeHttp(runtime: QuickJs, requestId: String, payload: JSONObject) {
        val rawUrl = payload.optString("url", "")
        val parsed = rawUrl.toHttpUrlOrNull()
        if (parsed == null || (parsed.scheme != "http" && parsed.scheme != "https")) {
            deliverHttp(runtime, requestId, null, "仅允许 HTTP/HTTPS 请求")
            return
        }
        if (allowedHost != null && parsed.host != allowedHost) {
            deliverHttp(runtime, requestId, null, "此音源仅允许请求 ${allowedHost}")
            return
        }
        if (parsed.scheme == "http" && !httpConsent) {
            deliverHttp(runtime, requestId, null, "该接口需要使用 HTTPS")
            return
        }
        val options = payload.optJSONObject("options") ?: JSONObject()
        val binary = options.optBoolean("binary", false)
        val timeoutMs = (options.opt("timeout") as? Number)?.toLong()?.coerceIn(1000L, 60000L) ?: 15000L
        val requestedMethod = options.optString("method", "GET").trim().uppercase().ifEmpty { "GET" }
        if (!methodToken.matches(requestedMethod)) {
            deliverHttp(runtime, requestId, null, "不支持的 HTTP 请求方法：$requestedMethod")
            return
        }
        val method = requestedMethod
        val headers = linkedMapOf<String, String>()
        options.optJSONObject("headers")?.let { h ->
            val keys = h.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = h.opt(key)?.toString() ?: continue
                headers[key] = value
            }
        }
        for ((name, value) in headers) {
            if (!SourceRepair.validHeaderName(name) || !SourceRepair.validHeaderValue(value) || SourceRepair.isTransportHeader(name)) continue
            if (!SourceRepair.publicHeader(name) && !headerConsent) {
                deliverHttp(runtime, requestId, null, "requires_header: 当前接口不接受此请求头")
                return
            }
        }
        var url: HttpUrl = parsed
        // LX scripts pass query params through qs/params in addition to the URL.
        for (field in listOf("qs", "params")) {
            val extra = options.optJSONObject(field) ?: continue
            val builder = url.newBuilder()
            val keys = extra.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = extra.opt(key)
                when (value) {
                    is JSONArray -> for (index in 0 until value.length()) builder.addQueryParameter(key, value.optString(index))
                    null -> {}
                    else -> builder.addQueryParameter(key, value.toString())
                }
            }
            url = builder.build()
        }
        val hasContentType = headers.keys.any { it.equals("content-type", ignoreCase = true) }
        var bodyBytes: ByteArray? = null
        var contentTypeOverride: String? = null
        var multipart: JSONObject? = null
        val bodyBase64 = options.optString("bodyBase64", "")
        val bodyRaw = if (options.has("body") && !options.isNull("body")) options.opt("body") else null
        val formRaw = if (options.has("form") && !options.isNull("form")) options.opt("form") else null
        val form = formRaw as? JSONObject
        val formData = options.optJSONObject("formData")
        when {
            bodyBase64.isNotEmpty() -> bodyBytes = Base64.decode(bodyBase64, Base64.DEFAULT)
            bodyRaw != null -> {
                when (bodyRaw) {
                    is String -> bodyBytes = bodyRaw.toByteArray(Charsets.UTF_8)
                    is JSONObject, is JSONArray -> {
                        bodyBytes = bodyRaw.toString().toByteArray(Charsets.UTF_8)
                        if (!hasContentType) contentTypeOverride = "application/json; charset=utf-8"
                    }
                    else -> bodyBytes = bodyRaw.toString().toByteArray(Charsets.UTF_8)
                }
            }
            formRaw is String -> {
                bodyBytes = formRaw.toByteArray(Charsets.UTF_8)
                if (!hasContentType) contentTypeOverride = "application/x-www-form-urlencoded"
            }
            form != null -> {
                run {
                    val encoded = StringBuilder()
                    val keys = form.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        if (encoded.isNotEmpty()) encoded.append('&')
                        encoded.append(java.net.URLEncoder.encode(key, "UTF-8")).append('=')
                            .append(java.net.URLEncoder.encode(form.optString(key, ""), "UTF-8"))
                    }
                    bodyBytes = encoded.toString().toByteArray(Charsets.UTF_8)
                }
                if (!hasContentType) contentTypeOverride = "application/x-www-form-urlencoded"
            }
            formData != null -> {
                multipart = formData
                if (!hasContentType) contentTypeOverride = "multipart/form-data"
            }
        }
        val requestBody: RequestBody? = when {
            multipart != null -> {
                val builder = MultipartBody.Builder().setType(MultipartBody.FORM)
                val keys = multipart.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = multipart.opt(key)
                    if (value != null && !(value is JSONObject && value.has("uri"))) {
                        builder.addFormDataPart(key, value.toString())
                    }
                }
                builder.build()
            }
            bodyBytes != null -> bodyBytes.toRequestBody(contentTypeOverride?.toMediaTypeOrNull())
            method in listOf("POST", "PUT", "PATCH") -> ByteArray(0).toRequestBody(contentTypeOverride?.toMediaTypeOrNull())
            else -> null
        }
        val builder = Request.Builder().url(url)
        for ((name, value) in headers) {
            if (!SourceRepair.validHeaderName(name) || !SourceRepair.validHeaderValue(value) ||
                SourceRepair.isTransportHeader(name) || name.equals("Proxy-Authorization", true)) continue
            runCatching { builder.header(name, value) }
        }
        if (!hasContentType && contentTypeOverride != null && multipart == null) {
            builder.header("Content-Type", contentTypeOverride)
        }
        try {
            if (requestBody != null) builder.method(method, requestBody)
            else {
                // OkHttp requires a body for methods outside GET/HEAD; use empty when missing.
                if (method in listOf("GET", "HEAD")) builder.method(method, null)
                else builder.method(method, ByteArray(0).toRequestBody(null))
            }
        } catch (error: Exception) {
            throw IllegalArgumentException("不支持的请求方法：$method")
        }
        val request = builder.build()
        val started = System.currentTimeMillis()
        MusicSourceLog.http(trace() + "owner=${payload.optString("ownerRequestId")} scheme=${url.scheme} port=${url.port} route=${FusionScript.digest(url.encodedPath).take(12)} range=${request.header("Range")} request requestId=$requestId method=$method host=${url.host} headers=${headers.keys.joinToString(",")} binary=$binary timeoutMs=$timeoutMs bodyBytes=${bodyBytes?.size ?: 0}")
        val client = httpClient.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()
        val call = client.newCall(request)
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (qjs !== runtime) return
        activeCalls[requestId] = call
        try {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            call.execute().use { response ->
                // Only annotate a failed resolution. Background traffic and successful
                // script fallbacks must not block this source on the next song.
                if (runtime === qjs && (response.code == 403 || response.code == 429)) {
                    // Late responses cannot recreate a finished request. A rate limit takes precedence.
                    val owner = payload.optString("ownerRequestId")
                    if (response.code == 429) resolveStatus.replace(owner, 429)
                    else resolveStatus.replace(owner, 0, 403)
                }
                val maxBytes = 64L * 1024 * 1024
                val bytes = readLimited(response.body?.byteStream(), maxBytes + 1)
                if (bytes.size > maxBytes) {
                    throw MusicSourceRuntimeException("音源网络响应超过 64 MiB")
                }
                val elapsed = System.currentTimeMillis() - started
                MusicSourceLog.http(trace() + "response requestId=$requestId status=${response.code} contentRange=${response.header("Content-Range")} elapsedMs=$elapsed bytes=${bytes.size} contentType=${response.header("Content-Type").orEmpty()}")
                val headerMap = JSONObject()
                val grouped = response.headers.toMultimap()
                for ((key, values) in grouped) headerMap.put(key.lowercase(), values.joinToString(", "))
                val responseJson = JSONObject()
                    .put("statusCode", response.code)
                    .put("statusMessage", response.message)
                    .put("headers", headerMap)
                    .put("binary", binary)
                    .put("url", response.request.url.toString())
                    .put("ok", response.isSuccessful)
                responseJson.put("payload64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                deliverHttp(runtime, requestId, responseJson, null)
            }
        } finally {
            activeCalls.remove(requestId, call)
        }
    }

    private fun readLimited(input: java.io.InputStream?, limit: Long): ByteArray {
        if (input == null) return ByteArray(0)
        input.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(16384)
            var total = 0L
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                total += count
                if (output.size().toLong() + count > limit) {
                    val allowed = (limit - output.size()).toInt().coerceAtLeast(0)
                    output.write(buffer, 0, allowed)
                    break
                }
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        }
    }

    private suspend fun deliverHttp(runtime: QuickJs, requestId: String, response: JSONObject?, error: String?) {
        val payload = JSONObject().put("requestId", requestId)
        if (response != null) payload.put("response", response)
        if (error != null) payload.put("error", error.take(500))
        deliverEventSuspend(runtime, "httpResponse", payload.toString())
    }

    private suspend fun deliverEventSuspend(runtime: QuickJs, action: String, dataJson: String) {
        if (disposed || runtime.isClosed || qjs !== runtime) return
        val code = "typeof __music_source_handle__ === 'function' && __music_source_handle__(${JSONObject.quote(action)}, ${JSONObject.quote(dataJson)}); true"
        runCatching { evaluate(runtime, code, "music_source_event.js") }
            .onFailure { error ->
                if (error is CancellationException) throw error
                MusicSourceLog.lifecycle(trace() + "deliver event=$action failed ${error.javaClass.simpleName}: ${error.message?.let(DiagnosticPrivacy::scrub)?.take(120)}")
            }
    }

    private fun aesEncrypt(dataBase64: String, keyBase64: String, ivBase64: String, mode: String): String {
        val data = Base64.decode(dataBase64, Base64.DEFAULT)
        val key = Base64.decode(keyBase64, Base64.DEFAULT)
        val sourceIv = if (ivBase64.isEmpty()) ByteArray(0) else Base64.decode(ivBase64, Base64.DEFAULT)
        val transformation = if (mode.lowercase().contains("cbc")) "AES/CBC/PKCS5Padding" else "AES/ECB/PKCS5Padding"
        val cipher = Cipher.getInstance(transformation)
        val secret = SecretKeySpec(key, "AES")
        if (mode.lowercase().contains("cbc")) {
            val iv = ByteArray(16)
            System.arraycopy(sourceIv, 0, iv, 0, minOf(sourceIv.size, 16))
            cipher.init(Cipher.ENCRYPT_MODE, secret, IvParameterSpec(iv))
        } else {
            cipher.init(Cipher.ENCRYPT_MODE, secret)
        }
        return Base64.encodeToString(cipher.doFinal(data), Base64.NO_WRAP)
    }

    private fun rsaEncrypt(dataBase64: String, publicKey: String, padding: String): String {
        if (!padding.uppercase().contains("NO")) throw UnsupportedOperationException("QuickJS RSA only supports no padding")
        val normalized = publicKey
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace(Regex("\\s+"), "")
        val der = Base64.decode(normalized, Base64.DEFAULT)
        val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der)) as java.security.interfaces.RSAPublicKey
        val modulus = key.modulus
        val exponent = key.publicExponent
        val input = Base64.decode(dataBase64, Base64.DEFAULT)
        if (input.size > (modulus.bitLength() + 7) / 8) throw IllegalArgumentException("RSA input too long")
        val message = java.math.BigInteger(1, input)
        val encrypted = message.modPow(exponent, modulus)
        val length = (modulus.bitLength() + 7) / 8
        val output = encrypted.toByteArray()
        val fixed = ByteArray(length)
        if (output.size >= length) {
            System.arraycopy(output, output.size - length, fixed, 0, length)
        } else {
            System.arraycopy(output, 0, fixed, length - output.size, output.size)
        }
        return Base64.encodeToString(fixed, Base64.NO_WRAP)
    }
}

/** Serialized CyShine-style source runtime: load, resolve, update check and event bridge. */
internal class MusicSourceRuntime(private val context: Context, val updates: MusicSourceUpdates = MusicSourceUpdates()) {
    val engine = QuickJsMusicSourceEngine(context)
    private val mutex = Mutex()
    @Volatile private var loadedSourceKey: String? = null
    private val savePrefs = context.getSharedPreferences("source.downloads",0)
    fun saveLevels(record:MusicSourceRecord, platform:String):List<String>? =
        savePrefs.getStringSet(record.runtimeKey+"."+platform,null)?.toList()

    init {
        engine.onUpdate = { notice ->
            updates.receive(notice)
        }
        engine.onLog = { level, message ->
            MusicSourceLog.script(level, message)
        }
    }

    private suspend fun <T> serialized(block: suspend () -> T): T = mutex.withLock { block() }

    suspend fun releaseIfLoaded(id:String) {
        if (loadedSourceKey?.startsWith("$id:") != true) return
        serialized { if (loadedSourceKey?.startsWith("$id:") == true) disposeLocked() }
    }

    suspend fun disposeRuntime() = serialized {
        disposeLocked()
    }

    fun disposeSafely() { disposeLocked() }

    private fun disposeLocked() {
        loadedSourceKey = null
        engine.dispose()
    }

    suspend fun load(record: MusicSourceRecord, script: String, onLoading: () -> Unit = {}): Map<SourcePlatform, List<MusicQuality>> {
        val op = MusicSourceLog.nextId()
        val queued = android.os.SystemClock.elapsedRealtime()
        val ref = "op=$op src=" + record.id.take(12)
        MusicSourceLog.lifecycle("$ref queued")
        var entered = false
        try {
            return serialized {
                entered = true
                onLoading()
                MusicSourceLog.lifecycle("$ref loading waitMs=" + (android.os.SystemClock.elapsedRealtime()-queued))
                loadLocked(record, script)
            }
        } finally {
            MusicSourceLog.lifecycle("$ref finished entered=$entered totalMs=" + (android.os.SystemClock.elapsedRealtime()-queued))
        }
    }

    private suspend fun loadLocked(record: MusicSourceRecord, script: String): Map<SourcePlatform, List<MusicQuality>> {
        val scriptBytes = script.toByteArray(Charsets.UTF_8).size
        if (script.isEmpty() || scriptBytes > kMaxMusicSourceScriptBytes) {
            throw MusicSourceRuntimeException("音源脚本为空或超过 16 MiB")
        }
        loadedSourceKey = null
        val compatible = !FusionScript.isWanTemplateId(record.id)
        engine.httpConsent = compatible
        engine.headerConsent = compatible
        engine.allowedHost = if (FusionScript.isWanTemplateId(record.id)) "api.vsaa.cn" else null
        val payload = JSONObject()
            .put("id", record.id).put("name", record.name).put("description", record.description)
            .put("author", record.author).put("homepage", record.homepage).put("version", record.version)
            .put("sourceKey", record.runtimeKey).put("script", script)
        val info = try {
            engine.load(payload)
        } catch (timeout: TimeoutCancellationException) {
            disposeLocked()
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            throw MusicSourceRuntimeException("音源初始化超时")
        } catch (error: MusicSourceRuntimeException) {
            loadedSourceKey = null
            throw error
        }
        val capabilities = try { MusicSourceRecord.parseRuntimeCapabilities(info) }
        catch (e: Exception) { disposeLocked(); throw e }
        if (capabilities.isEmpty()) {
            disposeLocked()
            throw MusicSourceRuntimeException("音源没有声明可用的 musicUrl 能力")
        }
        val editor = savePrefs.edit()
        for (p in capabilities.keys) {
            val key = record.runtimeKey+"."+p.code
            val levels = info.optJSONObject("sources")?.optJSONObject(p.code)?.optJSONArray("downloads")
            if(levels==null) editor.remove(key)
            else editor.putStringSet(key,(0 until levels.length()).map { levels.optString(it) }.toSet())
        }
        editor.apply()
        MusicSourceLog.capability("id=${record.id} key=${record.runtimeKey} ${capabilities.entries.joinToString(" ") { e -> e.key.code + "=" + e.value.joinToString("/") { it.code } }}")
        loadedSourceKey = record.runtimeKey
        return capabilities
    }

    suspend fun resolveWithSource(
        record: MusicSourceRecord,
        script: String,
        musicInfo: JSONObject,
        sourceCode: String,
        quality: MusicQuality,
    ): ResolvedMusicUrl {
        val start = android.os.SystemClock.elapsedRealtime()
        val op = MusicSourceLog.nextId()
        val ref = "op=$op src=" + record.id.take(12) + " platform=$sourceCode tier=" + quality.code
        MusicSourceLog.resolve("$ref queued")
        var entered = false
        try {
            return serialized {
                entered = true
                val reload = loadedSourceKey != record.runtimeKey || engine.httpConsent != (!FusionScript.isWanTemplateId(record.id))
                MusicSourceLog.resolve("$ref acquired reload=$reload waitMs=" + (android.os.SystemClock.elapsedRealtime()-start))
                if (reload) loadLocked(record, script)
                resolveLocked(musicInfo, sourceCode, quality, op).also {
                    MusicSourceLog.resolve("$ref urlReady totalMs=" + (android.os.SystemClock.elapsedRealtime()-start))
                }
            }
        } catch (e: CancellationException) {
            val outcome = if (e is TimeoutCancellationException) "budget_exhausted" else "cancelled"
            MusicSourceLog.resolve("$ref $outcome entered=$entered totalMs=" + (android.os.SystemClock.elapsedRealtime()-start))
            throw e
        } catch (e: Exception) {
            MusicSourceLog.resolve("$ref failed entered=$entered totalMs=" + (android.os.SystemClock.elapsedRealtime()-start) + " " + MusicSourceLog.failure(e))
            throw e
        }
    }

    suspend fun resolveLoaded(
        record: MusicSourceRecord,
        script: String,
        musicInfo: JSONObject,
        sourceCode: String,
        quality: MusicQuality,
    ): ResolvedMusicUrl = resolveWithSource(record, script, musicInfo, sourceCode, quality)

    /** Reject a script whose initialization reported no usable musicUrl capability. */
    suspend fun loadAndCheck(record: MusicSourceRecord, script: String): Map<SourcePlatform, List<MusicQuality>> {
        val caps = load(record, script)
        if (caps.isEmpty()) throw MusicSourceRuntimeException("音源没有声明可用的 musicUrl 能力")
        return caps
    }

    private suspend fun resolveLocked(
        musicInfo: JSONObject,
        sourceCode: String,
        quality: MusicQuality,
        op: String,
    ): ResolvedMusicUrl {
        val resolvePayload = JSONObject()
            .put("source", sourceCode)
            .put("quality", quality.code)
            .put("musicInfo", musicInfo)
        val result = try {
            withTimeout(kMusicSourceResolveTimeoutMs + 500L) { engine.resolve(resolvePayload,op) }
        } catch (timeout: TimeoutCancellationException) {
            disposeLocked()
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            throw MusicSourceRuntimeException("音源解析超时")
        } catch (error: MusicSourceRuntimeException) {
            if (error.message == "音源解析超时") disposeLocked()
            throw error
        } catch (cancel: CancellationException) {
            disposeLocked()
            throw cancel
        }
        val url = result.optString("url", "").trim()
        if (url.isEmpty()) throw MusicSourceRuntimeException("音源没有返回播放地址")
        val headers = result.optJSONObject("headers")
        val fields = headers?.keys()?.asSequence()?.associateWith { headers.optString(it) }.orEmpty()
        val expiry = result.optLong("expiresAt",0L)
        if (expiry > 0L && expiry <= System.currentTimeMillis()) throw MusicSourceRuntimeException("音源返回的地址已过期")
        val reported = MusicQuality.tryFromCode(result.optString("quality"))
        return ResolvedMusicUrl(url = url, expiresAt = expiry, headers = fields,
            quality = reported ?: quality, requested = quality, reported = reported, operation = op,
            fileName = normalizeResolvedFileName(result.optString("fileName", "")))
    }

    suspend fun checkForUpdates(record: MusicSourceRecord, script: String) = serialized {
        try {
            loadLocked(record, script)
            val started = System.currentTimeMillis()
            val deadline = started + kMusicSourceUpdateCheckTimeoutMs
            var idleSince = 0L
            while (true) {
                currentCoroutineContextEnsureActive()
                val now = System.currentTimeMillis()
                if (engine.activeHttpCount > 0) {
                    idleSince = 0L
                    delay(40L)
                } else {
                    if (idleSince == 0L) idleSince = now
                    // Give scripts a short window after init to issue a delayed
                    // update check before treating the runtime as idle.
                    val elapsed = now - started
                    val idleFor = now - idleSince
                    if (elapsed >= 900L && idleFor >= kMusicSourceUpdateCheckIdleMs) break
                    delay(50L)
                }
                if (now > deadline) throw MusicSourceRuntimeException("音源更新检查超时，请稍后重试")
            }
        } catch (timeout: TimeoutCancellationException) {
            throw MusicSourceRuntimeException("音源更新检查超时，请稍后重试")
        } finally {
            disposeLocked()
        }
    }

    private suspend fun currentCoroutineContextEnsureActive() {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
    }

    private fun normalizeResolvedFileName(raw: String): String {
        val value = raw.trim()
        if (value.isEmpty() || value.equals("null", true) || value.equals("undefined", true)) return ""
        val cleaned = value.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").take(120)
        return cleaned
    }
}

