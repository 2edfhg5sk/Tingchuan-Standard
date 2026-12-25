// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.content.Context
import android.os.Build
import android.os.Process
import btm.m.auraplayer.BuildConfig
import btm.m.auraplayer.lyrics.LlmRawOutputExportFormat
import btm.m.auraplayer.lyrics.LlmRawOutputExporter
import btm.m.auraplayer.lyrics.LlmRawOutputHistoryStore
import btm.m.auraplayer.rear.RearPrivilegeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class AppLogLevel(val code: Char, val priority: Int) {
    VERBOSE('V', 2),
    DEBUG('D', 3),
    INFO('I', 4),
    WARN('W', 5),
    ERROR('E', 6),
    ASSERT('F', 7),
    ;

    companion object {
        fun fromChar(ch: Char): AppLogLevel = when (ch.uppercaseChar()) {
            'V' -> VERBOSE
            'D' -> DEBUG
            'I' -> INFO
            'W' -> WARN
            'E' -> ERROR
            'F', 'A' -> ASSERT
            else -> INFO
        }
    }
}

data class AppLogEntry(
    val id: Int,
    val timestamp: String,
    val pid: Int,
    val tid: Int,
    val level: AppLogLevel,
    val tag: String,
    val message: String,
    val rawLine: String,
    val diagnosticGroup:String="",
    val diagnosticSource:String="",
)

data class CrashLogRecord(
    val file: File,
    val fileName: String,
    val timestampMs: Long,
    val summary: String,
    val sizeBytes: Long,
)

enum class LogExportItem {
    APP_LOGCAT,
    CRASH_REPORTS,
    DEVICE_AND_APP_INFO,
    PERFORMANCE_SNAPSHOT,
    PLAYBACK_AUDIO_STATE,
    SETTINGS_SUMMARY,
    LLM_RAW_HISTORY,
}

data class LogExportOptions(
    val items: Set<LogExportItem> = defaultRecommendedItems(),
    val redactSensitive: Boolean = true,
    val filteredLogcatOnly: Boolean = false,
) {
    companion object {
        fun defaultRecommendedItems(): Set<LogExportItem> = linkedSetOf(
            LogExportItem.APP_LOGCAT,
            LogExportItem.CRASH_REPORTS,
            LogExportItem.DEVICE_AND_APP_INFO,
            LogExportItem.PERFORMANCE_SNAPSHOT,
            LogExportItem.PLAYBACK_AUDIO_STATE,
        )

        fun logsOnlyItems(): Set<LogExportItem> = linkedSetOf(
            LogExportItem.APP_LOGCAT,
            LogExportItem.CRASH_REPORTS,
        )

        fun allItems(): Set<LogExportItem> = LogExportItem.entries.toCollection(LinkedHashSet())
    }
}

data class LogExportContext(
    val allLogEntries: List<AppLogEntry>,
    val filteredLogEntries: List<AppLogEntry>,
    val crashRecords: List<CrashLogRecord>,
    val privilegeState: RearPrivilegeState,
    val uiSummary: String,
    val audioPipelineSummary: String,
    val playbackStateDetails: String,
    val settingsSummary: String,
)

object AppLogManager {
    // Only fixed stage names. WebView can evict an entire authorization attempt from logcat.
    private val musicStages=ArrayDeque<String>()
    private var authLogFile: java.io.File?=null
    private val allowedStages=setOf("opened","loading","page_error","site_ready","redirect","manual_sync",
        "return_to_site","waiting","session_timeout","verifying","network_retry","account_mismatch",
        "session_changed","verified","network_error","invalid_response","verification_error","bridge_response",
        "provider_rejected","invalid_profile","returned","recreating","closed_without_result","saved","save_failed")
    /** Keep authorization records across process restarts and logcat eviction. */
    internal fun initAuthLog(context:Context) {
        authLogFile=context.applicationContext.filesDir.resolve(LOG_ROOT_DIR).resolve("music-auth.log")
    }
    @Synchronized internal fun appendAuth(entries:List<String>) {
        if(entries.isEmpty())return
        for(entry in entries) {
            if(musicStages.size>=64) musicStages.removeFirst()
            musicStages.addLast(entry)
        }
        val file=authLogFile ?: return
        val text=entries.joinToString("\n",postfix="\n")
        runCatching {
            file.parentFile?.mkdirs()
            if (file.length()>512*1024L) file.writeText(text) else file.appendText(text)
        }
    }
    internal fun traceMusicStage(stage:String) {
        if(stage in allowedStages)AppJournal.activity("AUTH_STAGE","kg $stage")
    }
    /** Structural diagnostics only. The shared writer scrubs them before persistence. */
    internal fun traceMusicDetail(detail:String) = AppJournal.activity("AUTH_DETAIL",detail)
    @Synchronized internal fun musicLog():String {
        val stored=authLogFile?.takeIf { it.exists() }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }
        return stored?.takeIf { it.isNotBlank() } ?: musicStages.joinToString("\n")
    }
    @Synchronized internal fun clearMusicLog() {
        musicStages.clear()
        authLogFile?.let { runCatching { it.delete() } }
    }
    private const val LOG_ROOT_DIR = "aura-logs"
    private const val CRASH_DIR = "crashes"
    private const val SHARE_DIR = "log-share"
    private const val MAX_CRASH_FILES = 20
    private const val DEFAULT_MAX_LINES = 5000

    private val THREADTIME_REGEX = Regex(
        """^(\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d{3})\s+(\d+)\s+(\d+)\s+([VDIWEFA])\s+(.+?)\s*:\s?(.*)$""",
    )

    private val AURA_TAG_PREFIXES = listOf(
        "Aura",
        "UsbAudio",
        "UsbExclusive",
        "UsbStreaming",
        "HyperIsland",
        "Lyricon",
        "Netease",
        "QqMusic",
        "MusicAuth",
        "RearScreen",
        "ExoPlayer",
        "Media3",
        "AudioTrack",
        "AudioFlinger",
        "FFmpeg",
        "Ffmpeg",
        "AndroidRuntime",
        "FATAL",
    )

    @Volatile
    private var crashHandlerInstalled = false

    fun installCrashHandler(context: Context) {
        if (crashHandlerInstalled) return
        synchronized(this) {
            if (crashHandlerInstalled) return
            val appContext = context.applicationContext
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching { AppJournal.crash(throwable) }
                runCatching { writeCrashReport(appContext, thread, throwable) }
                runCatching { AppJournal.activity("CRASH_REPORT", "saved | ${throwable.javaClass.simpleName}") }
                previous?.uncaughtException(thread, throwable)
            }
            crashHandlerInstalled = true
        }
    }

    private fun crashDir(context: Context): File =
        context.applicationContext.filesDir.resolve(LOG_ROOT_DIR).resolve(CRASH_DIR)

    fun shareDir(context: Context): File =
        context.applicationContext.cacheDir.resolve(SHARE_DIR).apply { mkdirs() }

    private fun writeCrashReport(context: Context, thread: Thread, throwable: Throwable) {
        val dir = crashDir(context)
        if (!dir.exists()) dir.mkdirs()
        val now = Date()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(now)
        val file = dir.resolve("crash_$stamp.log")
        val stack = StringWriter().also { sw ->
            throwable.printStackTrace(PrintWriter(sw))
        }.toString()
        val content = buildString {
            appendLine("=== 听川 Crash Report ===")
            appendLine("Time: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(now)}")
            appendLine("Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${BuildConfig.BUILD_DATE}")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString(", ")}")
            appendLine("Thread: ${thread.name} (id=${thread.id})")
            appendLine("Exception: ${throwable.javaClass.name}: ${throwable.message.orEmpty()}")
            appendLine()
            append(stack)
            appendLine()
            appendLine("=== Recent app events ===")
            appendLine(AppJournal.breadcrumbs().joinToString("\n"))
        }
        file.outputStream().use { stream ->
            stream.write(redactSensitiveText(content).toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        pruneOldCrashFiles(dir)
    }

    private fun pruneOldCrashFiles(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".log") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        if (files.size > MAX_CRASH_FILES) {
            files.drop(MAX_CRASH_FILES).forEach { runCatching { it.delete() } }
        }
    }

    suspend fun listCrashReports(context: Context): List<CrashLogRecord> = withContext(Dispatchers.IO) {
        val dir = crashDir(context)
        if (!dir.isDirectory) return@withContext emptyList()
        dir.listFiles { f -> f.isFile && f.name.endsWith(".log") }
            ?.sortedByDescending { it.lastModified() }
            ?.map { file ->
                val summary = runCatching {
                    file.bufferedReader(Charsets.UTF_8).useLines { lines ->
                        lines.firstOrNull { it.startsWith("Exception:") }
                            ?.removePrefix("Exception:")
                            ?.trim()
                            ?.ifBlank { null }
                            ?: lines.firstOrNull { it.isNotBlank() }
                            ?: file.name
                    }
                }.getOrDefault(file.name)
                CrashLogRecord(
                    file = file,
                    fileName = file.name,
                    timestampMs = file.lastModified(),
                    summary = DiagnosticPrivacy.scrub(summary),
                    sizeBytes = file.length(),
                )
            }
            .orEmpty()
    }

    suspend fun readCrashReport(record: CrashLogRecord): String = withContext(Dispatchers.IO) {
        runCatching { DiagnosticPrivacy.scrub(record.file.readText(Charsets.UTF_8)) }.getOrDefault("")
    }

    suspend fun deleteCrashReport(record: CrashLogRecord): Boolean = withContext(Dispatchers.IO) {
        runCatching { record.file.delete() }.getOrDefault(false)
    }

    suspend fun clearCrashReports(context: Context): Int = withContext(Dispatchers.IO) {
        val dir = crashDir(context)
        if (!dir.isDirectory) return@withContext 0
        var removed = 0
        dir.listFiles { f -> f.isFile && f.name.endsWith(".log") }?.forEach { file ->
            if (runCatching { file.delete() }.getOrDefault(false)) removed++
        }
        removed
    }

    internal fun mergeLogLines(system: List<String>, journal: List<String>, limit: Int): List<AppLogEntry> {
        // Reserve room for independent diagnostics even on a device with a noisy logcat buffer.
        if (limit <= 0) return emptyList()
        val reserved = if (system.isEmpty()) limit else minOf(1000, (limit / 2).coerceAtLeast(1))
        val events = parseLogcatLines(journal.takeLast(reserved))
        val live = parseLogcatLines(system).takeLast((limit - events.size).coerceAtLeast(0))
        return (live + events).sortedBy { it.timestamp }.mapIndexed { i, row -> row.copy(id = i + 1) }
    }

    suspend fun collectLogcat(maxLines: Int = DEFAULT_MAX_LINES, includeJournal:Boolean=true, recentOnly:Boolean=false): List<AppLogEntry> = withContext(Dispatchers.IO) {
        val limit = maxLines.coerceIn(100, DEFAULT_MAX_LINES)
        val pid = Process.myPid()
        val lines = try {
            coroutineScope {
                val process = ProcessBuilder("logcat", "-d", "-v", "threadtime", "--pid=$pid", "-t", limit.toString())
                    .redirectErrorStream(true).start()
                try {
                    val output = async(Dispatchers.IO) {
                        runCatching { process.inputStream.bufferedReader().useLines { lines ->
                            lines.take(limit + 64).map { it.take(4096) }.toList()
                        } }.getOrDefault(emptyList())
                    }
                    if (process.waitFor(1500, java.util.concurrent.TimeUnit.MILLISECONDS) && process.exitValue() == 0) {
                        output.await().filter { THREADTIME_REGEX.matchEntire(it)?.groupValues?.get(2)?.toIntOrNull() == pid }
                    } else emptyList()
                } finally {
                    process.destroy()
                    if (process.isAlive) process.destroyForcibly()
                    runCatching { process.inputStream.close() }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { emptyList() }
        val events=when {
            !includeJournal -> emptyList()
            recentOnly -> AppJournal.breadcrumbs()
            else -> AppJournal.read()
        }
        mergeLogLines(lines,events,limit)
    }

    suspend fun clearLogcatBuffer(): Boolean = withContext(Dispatchers.IO) {
        val cleared = AppJournal.clear()
        runCatching {
            val process = ProcessBuilder("logcat", "-c").redirectErrorStream(true).start()
            try { process.waitFor(1, java.util.concurrent.TimeUnit.SECONDS) } finally { process.destroy() }
        }
        cleared
    }

    internal fun parseLogcatLines(lines: List<String>): List<AppLogEntry> {
        val result = ArrayList<AppLogEntry>(lines.size)
        var nextId = 1
        for (raw in lines) {
            if (raw.isBlank() || raw.startsWith("--------- beginning of")) continue
            val match = THREADTIME_REGEX.matchEntire(raw)
            if (match != null) {
                val ts = match.groupValues[1]
                val pid = match.groupValues[2].toIntOrNull() ?: 0
                val tid = match.groupValues[3].toIntOrNull() ?: 0
                val level = AppLogLevel.fromChar(match.groupValues[4].firstOrNull() ?: 'I')
                val tag = match.groupValues[5].trim()
                val message = match.groupValues[6]
                result.add(
                    AppLogEntry(
                        id = nextId++,
                        timestamp = ts,
                        pid = pid,
                        tid = tid,
                        level = level,
                        tag = tag,
                        message = message,
                        rawLine = raw,
                    ),
                )
            } else if (result.isNotEmpty()) {
                val prev = result[result.lastIndex]
                result[result.lastIndex] = prev.copy(
                    message = if (prev.message.isEmpty()) raw else "${prev.message}\n$raw",
                    rawLine = "${prev.rawLine}\n$raw",
                )
            } else {
                result.add(
                    AppLogEntry(
                        id = nextId++,
                        timestamp = "",
                        pid = Process.myPid(),
                        tid = 0,
                        level = AppLogLevel.INFO,
                        tag = "logcat",
                        message = raw,
                        rawLine = raw,
                    ),
                )
            }
        }
        return result
    }

    fun isAuraRelatedTag(tag: String): Boolean {
        if (tag.isBlank()) return false
        return AURA_TAG_PREFIXES.any { prefix ->
            tag.contains(prefix, ignoreCase = true)
        }
    }

    fun filterEntries(
        entries: List<AppLogEntry>,
        minLevel: AppLogLevel?,
        query: String,
        auraTagsOnly: Boolean,
        pinnedTag: String?,
    ): List<AppLogEntry> {
        val trimmedQuery = query.trim()
        val pinned = pinnedTag?.trim()?.takeIf { it.isNotEmpty() }
        if(minLevel==null && !auraTagsOnly && pinned==null && trimmedQuery.isEmpty())return entries
        return entries.filter { entry ->
            if (minLevel != null && entry.level.priority < minLevel.priority) return@filter false
            if (auraTagsOnly && !isAuraRelatedTag(entry.tag)) return@filter false
            if (pinned != null && !entry.tag.equals(pinned, ignoreCase = true)) return@filter false
            if (trimmedQuery.isNotEmpty()) {
                val matched = entry.diagnosticGroup.contains(trimmedQuery,ignoreCase=true) ||
                    entry.diagnosticSource.contains(trimmedQuery,ignoreCase=true) ||
                    entry.tag.contains(trimmedQuery, ignoreCase = true) ||
                    entry.message.contains(trimmedQuery, ignoreCase = true) ||
                    entry.timestamp.contains(trimmedQuery, ignoreCase = true)
                if (!matched) return@filter false
            }
            true
        }
    }

    fun formatEntriesAsText(entries: List<AppLogEntry>, redact: Boolean): String {
        val raw = entries.joinToString("\n") { it.rawLine }
        return if (redact) redactSensitiveText(raw) else DiagnosticPrivacy.scrub(raw)
    }

    internal fun redactSensitiveText(text: String): String {
        if (text.isEmpty()) return text
        var out = DiagnosticPrivacy.scrub(text)
        // Redact Bearer tokens and Authorization headers.
        out = out.replace(Regex("""(?i)(Authorization\s*[:=]\s*Bearer\s+)[^\s,;'"}\]]+"""), "$1[REDACTED]")
        out = out.replace(Regex("""(?i)(Bearer\s+)[A-Za-z0-9._\-]{12,}"""), "$1[REDACTED]")
        // Redact common cookie / session / token key-value pairs.
        out = out.replace(
            Regex("""(?i)\b(MUSIC_U|qm_keyst|qqmusic_key|__csrf|cookie|set-cookie|api[_-]?key|access[_-]?token|refresh[_-]?token|secret|password|passwd|token)\s*([:=])\s*([^\s;,&'"}\]]+)"""),
            "$1$2[REDACTED]",
        )
        // Redact OpenAI / Anthropic / Gemini style keys.
        out = out.replace(Regex("""\b(sk-[A-Za-z0-9_\-]{12,}|AIza[0-9A-Za-z_\-]{20,})\b"""), "[REDACTED_KEY]")
        // Redact email addresses.
        if ('@' in out) out = out.replace(Regex("""(?<![A-Za-z0-9._%+\-])[A-Za-z0-9._%+\-]++@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}\b"""), "[REDACTED_EMAIL]")
        return out
    }

    fun suggestedZipFileName(now: Date = Date()): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now)
        return "听川_Logs_$stamp.zip"
    }

    fun suggestedTxtFileName(now: Date = Date()): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now)
        return "听川_诊断日志_$stamp.txt"
    }

    suspend fun writeExportZip(
        context: Context,
        options: LogExportOptions,
        exportContext: LogExportContext,
        output: OutputStream,
    ) = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val redact = options.redactSensitive
        fun maybeRedact(input: String): String = if (redact) redactSensitiveText(input) else DiagnosticPrivacy.scrub(input)

        val includedEntries = mutableListOf<String>()
        val now = Date()
        val isoTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(now)

        ZipOutputStream(output.buffered()).use { zip ->
            // Manual full exports run once on Dispatchers.IO. Feedback uses the bounded archive writer.
            zip.setLevel(java.util.zip.Deflater.BEST_COMPRESSION)
            fun addTextEntry(path: String, content: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                includedEntries.add(path)
            }

            if (LogExportItem.APP_LOGCAT in options.items) {
                val targetEntries = if (options.filteredLogcatOnly) {
                    exportContext.filteredLogEntries
                } else {
                    exportContext.allLogEntries
                }
                val header = buildString {
                    appendLine("# 听川 诊断日志 / Timeline")
                    appendLine("# Exported: $isoTime")
                    appendLine("# Scope: ${if (options.filteredLogcatOnly) "Filtered" else "Full"} (${targetEntries.size} entries)")
                    appendLine("# Redacted: $redact")
                    appendLine()
                }
                val body = formatEntriesAsText(targetEntries, redact)
                addTextEntry("logs/app-logcat.txt", header + body + "\n")
                if(!options.filteredLogcatOnly) {
                    val flushed=AppJournal.flushForExport()
                    val journal=AppJournal.read()
                    val source=MusicSourceLog.read(2*1024*1024)
                    addTextEntry("logs/app-events.txt",maybeRedact(journal.joinToString("\n",postfix="\n")))
                    val diagnosticRows=journal.asReversed().mapNotNull(btm.m.auraplayer.ui.DiagnosticReader::parse)
                    addTextEntry("logs/诊断日志.txt",maybeRedact(btm.m.auraplayer.ui.DiagnosticReader.render(diagnosticRows)))
                    addTextEntry("logs/dlna.log", maybeRedact(btm.m.auraplayer.ui.DiagnosticArchive.castingReport(appContext,journal,flushed)))
                    addTextEntry("logs/lyric-motion.log",maybeRedact(btm.m.auraplayer.ui.player.LyricMotionLog.snapshot().ifBlank { "暂无歌词动画记录" }))
                    addTextEntry("logs/music-source.log","# 最近至多 2 MiB 的完整音源事件\n"+maybeRedact(source))
                    addTextEntry("logs/playback-summary.txt",maybeRedact(PlaybackDiagnostics.render(
                        journal,source,MusicSourceLog.session,AppJournal.stats(),flushed,Process.myPid())))
                    addTextEntry("logs/music-auth.txt", maybeRedact(musicLog()).ifBlank { "无授权阶段记录" } + "\n")
                }
            }

            if (LogExportItem.CRASH_REPORTS in options.items && exportContext.crashRecords.isNotEmpty()) {
                for (record in exportContext.crashRecords) {
                    val content = runCatching { DiagnosticPrivacy.scrub(record.file.readText(Charsets.UTF_8)) }.getOrDefault("")
                    if (content.isNotEmpty()) {
                        addTextEntry("crashes/${record.fileName}", maybeRedact(content))
                    }
                }
            }

            if (LogExportItem.DEVICE_AND_APP_INFO in options.items) {
                val deviceInfo = buildDeviceInfoText(appContext, exportContext.privilegeState, exportContext.uiSummary, isoTime)
                addTextEntry("device-info.txt", maybeRedact(deviceInfo))
            }

            if (LogExportItem.PERFORMANCE_SNAPSHOT in options.items) {
                val cpuSampler = ProcessCpuSampler()
                val refreshRate = runCatching { appContext.display?.refreshRate ?: 60f }.getOrDefault(60f)
                val perfSnapshot = PerformanceMonitorCollector.collectStandard(
                    context = appContext,
                    fps = 0f,
                    frameTimeMs = 0f,
                    refreshRateHz = refreshRate,
                    jankFrames = 0,
                    totalFrames = 0,
                    cpuSampler = cpuSampler,
                )
                val diskCache = PerformanceMonitorCollector.collectDiskCache(appContext)
                val report = PerformanceMonitorCollector.buildDiagnosticReport(
                    snapshot = perfSnapshot,
                    diskCache = diskCache,
                    privileged = null,
                    privilegeState = exportContext.privilegeState,
                    audioPipelineSummary = exportContext.audioPipelineSummary,
                    uiSummary = exportContext.uiSummary,
                )
                addTextEntry("performance-snapshot.txt", maybeRedact(report) + "\n")
            }

            if (LogExportItem.PLAYBACK_AUDIO_STATE in options.items) {
                addTextEntry("audio-playback-state.txt", maybeRedact(exportContext.playbackStateDetails) + "\n")
            }

            if (LogExportItem.SETTINGS_SUMMARY in options.items) {
                addTextEntry("settings-summary.txt", maybeRedact(exportContext.settingsSummary) + "\n")
            }

            if (LogExportItem.LLM_RAW_HISTORY in options.items) {
                val records = runCatching { LlmRawOutputHistoryStore.list(appContext.cacheDir) }.getOrDefault(emptyList())
                val usedNames = hashSetOf<String>()
                for (record in records) {
                    val baseName = LlmRawOutputExporter.suggestedFileName(record, LlmRawOutputExportFormat.JSON)
                    var candidate = baseName
                    var suffix = 2
                    while (!usedNames.add(candidate)) {
                        candidate = "${baseName.removeSuffix(".json")}_$suffix.json"
                        suffix++
                    }
                    val payload = LlmRawOutputExporter.export(record, LlmRawOutputExportFormat.JSON)
                    addTextEntry("llm-raw-history/$candidate", maybeRedact(payload))
                }
            }

            val manifest = buildString {
                appendLine("听川 Diagnostic Log Bundle")
                appendLine("Exported At: $isoTime")
                appendLine("App Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${BuildConfig.BUILD_DATE}")
                appendLine("Sensitive Data Redacted: $redact")
                appendLine("Filtered Logcat Only: ${options.filteredLogcatOnly}")
                appendLine("Selected Categories: ${options.items.joinToString(", ") { it.name }}")
                appendLine()
                appendLine("Included Files (${includedEntries.size}):")
                includedEntries.forEach { appendLine(" - $it") }
            }
            addTextEntry("README.txt", manifest)
        }
    }

    private fun buildDeviceInfoText(
        context: Context,
        privilegeState: RearPrivilegeState,
        uiSummary: String,
        exportedAt: String,
    ): String = buildString {
        val dm = context.resources.displayMetrics
        appendLine("听川 Environment & Device Info")
        appendLine("Exported At: $exportedAt")
        appendLine("Package: ${context.packageName}")
        appendLine("Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        appendLine("Build Date: ${BuildConfig.BUILD_DATE}")
        appendLine("Manufacturer: ${Build.MANUFACTURER}")
        appendLine("Brand: ${Build.BRAND}")
        appendLine("Model: ${Build.MODEL} (${Build.DEVICE})")
        appendLine("Product: ${Build.PRODUCT}")
        appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        appendLine("Security Patch: ${Build.VERSION.SECURITY_PATCH}")
        appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString(", ")}")
        appendLine("Screen: ${dm.widthPixels}x${dm.heightPixels} (${dm.densityDpi} dpi)")
        appendLine("Locale: ${Locale.getDefault().toLanguageTag()}")
        appendLine("Privilege: ${privilegeState.name}")
        appendLine("UI Pipeline: $uiSummary")
        appendLine("PID: ${Process.myPid()}")
    }
}
