// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Process
import java.io.RandomAccessFile
import btm.m.auraplayer.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/** Only fixed diagnostic categories and counters. Never pass routes, titles, accounts or URLs. */
internal enum class AppEvent {
    BT_ENABLED, BT_DISABLED, BT_ROUTE, BT_LINES, BT_PUBLISHED, BT_PAUSED, BT_WAITING, BT_RESET, BT_STABLE_TITLE,
    BT_WEB_OPEN, BT_WEB_READ, BT_WEB_CLOSE, BT_WEB_FAILED, BT_WEB_DENIED, BT_LOAD_FAILED,
    NAV_OPEN, SCREEN_START, SCREEN_STOP, PLAYBACK_STATE, PLAYBACK_ACTIVE, PLAYBACK_POSITION,
    PLAYBACK_ITEM, PLAYBACK_TOGGLE, PLAYBACK_RETRY, QUEUE_NEXT, QUEUE_PREVIOUS,
    DOWNLOAD_START, DOWNLOAD_SAVED, DOWNLOAD_CANCEL, DOWNLOAD_FAILED, CRASH_FRAME, PROCESS_EXIT,
    RECOVERY_OPEN, RECOVERY_HOME, RECOVERY_LOGS, RECOVERY_FEEDBACK,
    UPDATE_CHECK, UPDATE_READY, UPDATE_FAILED, WARM_READY, WARM_FAILED, WARM_SOURCE, WARM_REUSED, CAST_START, CAST_NEXT, CAST_STOP, CAST_FAILED, START, RESTORED_ROWS, LEGACY_PREFERENCE, PREVIOUS_EXIT, OPEN_HOME, OPEN_CLOUD, OPEN_EXPLORE, OPEN_LIBRARY, OPEN_SHELF,
    OPEN_PLAYLIST, OPEN_FAVORITES, OPEN_RECENT, OPEN_LOGIN, OPEN_SEARCH, OPEN_DOWNLOADS,
    OPEN_LOGS, CHANGE_TAB, CHANGE_CATEGORY, BACK, PAGE_LOADED, PAGE_FAILED,
    PLAY, PLAYBACK_FAILED, QUEUE_EDIT, UNCAUGHT, PLAY_MV,
    TAGS_MATCHED, TAGS_CACHED, TAGS_NO_MATCH, TAGS_FAILED, TAGS_SETUP, TAGS_LOOKUP, TAGS_UNCHANGED, TAGS_SKIPPED,
    TAGS_FOLDER, TAGS_LIBRARY, TAGS_STAGED, TAGS_SAVED, TAGS_WRITE_FAILED, MATCH_START, MATCH_EMPTY, MATCH_READY, CATALOG_DENIED,
    MATCH_RANKED, SOURCE_REJECTED, SOURCE_CANCELLED, SOURCE_SWITCH, MATCH_INPUT, MATCH_MISS, MATCH_AUDIO, MATCH_ROWS, MATCH_FOUND, MATCH_RESTRICTED, MATCH_SEARCH, MATCH_PLAYING, MATCH_FAILED,
    QUALITY_REQUEST, SOURCE_MISS, SOURCE_PREPARE, SOURCE_READY, SOURCE_FALLBACK, SOURCE_UNVERIFIED, SOURCE_FAILED,
}

internal class JournalFile(private val file: File, private val limit: Int = 3 * 1024 * 1024) {
    fun append(lines: List<String>) {
        if (lines.isEmpty()) return
        file.parentFile?.mkdirs()
        val text = lines.joinToString("\n", postfix = "\n")
        if (file.length() + text.length > limit) {
            // The journal only contains ASCII event codes, timestamps and numeric values.
            val bytes = text.toByteArray(Charsets.US_ASCII)
            val retained = (limit / 2 - bytes.size).coerceAtLeast(0)
            val tail = if (retained == 0 || !file.isFile) "" else RandomAccessFile(file, "r").use { input ->
                val offset = (input.length() - retained).coerceAtLeast(0)
                input.seek(offset)
                val buffer = ByteArray((input.length() - offset).toInt())
                input.readFully(buffer)
                String(buffer, Charsets.UTF_8).let { if (offset > 0) it.substringAfter('\n', "") else it }
            }
            val incoming = if (bytes.size <= limit) text else text.takeLast(limit).substringAfter('\n', "")
            file.writeText(tail + incoming)
        } else file.appendText(text)
    }
    fun read(): List<String> = if (!file.isFile) emptyList() else file.readLines().filter { it.isNotBlank() }
    fun clear() { if (file.exists()) file.writeText("") }
}

// Preserve old filter positions while keeping the two Kugou clients separate.
internal val journalPlatforms=listOf("netease","qq","kugou","qishui","kuwo","bodian","mix","local","kugou_music")

internal object AppJournal {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val pending = DiagnosticBuffer()
    private val available = Channel<Unit>(Channel.CONFLATED)
    private val writeLock = Any()
    private val providers=journalPlatforms.toSet()
    private val mirrorTags = setOf("SOURCE_EXCEPTION","SOURCE_CAPABILITY","SOURCE_TEST","SOURCE_PROBE","SOURCE_FALLBACK")
    @Volatile private var workerFailures=0L
    private fun submit(row: DiagnosticBuffer.Entry):Boolean {
        if(!pending.add(row))return false
        available.trySend(Unit)
        return true
    }

    // Fence both source and journal entries before freezing the feedback attachment.
    suspend fun flushForExport(): Boolean {
        if (file == null) return false
        val result = CompletableDeferred<Boolean>()
        if (!submit(DiagnosticBuffer.Entry("","",0L,0,important=true,fence=result)))return false
        return withTimeoutOrNull(3000L) { result.await() } ?: false
    }
    fun stats() = pending.stats()+" writeErrors=$workerFailures sourceWriteErrors=${MusicSourceLog.writeFailures}"

    // Avoid slicing through an untrusted header, URL userinfo or a quoted credential.
    private fun bounded(text:String, limit:Int)=if(text.length<=limit)text else "[超长内容已略去] chars=${text.length}"
    private fun clean(text:String) = DiagnosticPrivacy.scrub(text).replace('\r',' ').replace('\n',' ')
        .replace('\t',' ').filter { it>=' ' }.trim()
    private fun remember(line:String) = synchronized(recent) {
        if(recent.size>=128) recent.removeFirst()
        recent.addLast(line)
    }
    private fun storeBatch(batch:List<DiagnosticBuffer.Entry>, stamp:SimpleDateFormat) {
        val journal=ArrayList<String>(batch.size)
        val sources=ArrayList<String>()
        val auth=ArrayList<String>()
        val pid=Process.myPid()
        var ok=false
        try {
            for(row in batch) {
                if(row.fence!=null)continue
                val time=stamp.format(Date(row.at))
                val payload=if(row.tag.isEmpty())row.detail else {
                    val tag=row.tag.uppercase(Locale.US).filter { it in 'A'..'Z' || it in '0'..'9' || it=='_' }
                        .take(32).ifBlank { "EVENT" }
                    val text=clean(row.detail)
                    if(row.source) {
                        sources.add("$time $tag sid=${MusicSourceLog.session} pid=$pid tid=${row.tid} $text")
                        if(!row.important && tag !in mirrorTags)continue
                    }
                    if (tag=="AUTH_DETAIL" || tag=="AUTH_STAGE")auth.add("$time $text")
                    val short=if(row.source) "sid=${MusicSourceLog.session} $text" else text
                    "ACTIVITY $tag" + if(short.isEmpty()) "" else " "+short.take(320)
                }
                val line="${time.substring(5)} $pid ${row.tid} ${row.level} AuraJournal: $payload"
                journal.add(line)
                remember(line)
                if(BuildConfig.DEBUG && row.important)runCatching { android.util.Log.i("AuraJournal",payload) }
            }
            file?.appendBatch(journal)
            ok=MusicSourceLog.appendBatch(sources)
            AppLogManager.appendAuth(auth)
            if(journal.isNotEmpty())wake.trySend(Unit)
        } catch(_:Exception){workerFailures++;ok=false}
        finally {
            if(batch.any { it.fence!=null }) {
                val done=checkpoint() && ok
                batch.forEach { it.fence?.complete(done) }
            }
        }
    }
    private suspend fun consume() {
        val stamp=SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        for(signal in available) {
            delay(16L)
            while(currentCoroutineContext().isActive) {
                val count=synchronized(writeLock) {
                    val batch=pending.take(48)
                    if(batch.isNotEmpty()) storeBatch(batch,stamp)
                    batch.size
                }
                if (count<48)break
                yield()
            }
        }
    }
    private val recent = ArrayDeque<String>()
    @Volatile private var file: DurableJournal? = null

    @Synchronized fun start(context: Context) {
        if (file != null) return
        val app = context.applicationContext
        MusicSourceLog.init(app)
        file = DurableJournal(app.filesDir.resolve("aura-logs/events.log"))
        // Journal appends are queued off the main thread; high-frequency playback/cloud
        // activity must never block UI rendering or input on low-end devices.
        io.launch { consume() }
        record(AppEvent.START, number = BuildConfig.VERSION_CODE)
        io.launch { for (signal in wake) { delay(750); checkpoint() } }
        io.launch {
            // A native crash, ANR or OS kill can bypass the Java uncaught-exception handler.
            runCatching {
                val prefs = app.getSharedPreferences("aura.journal", Context.MODE_PRIVATE)
                val last=prefs.getLong("exit",0L)
                val history=app.getSystemService(ActivityManager::class.java)
                    .getHistoricalProcessExitReasons(app.packageName,0,24)
                    .filter { it.processName==app.packageName && it.timestamp>last }
                    .sortedBy { it.timestamp }
                for (exit in history) {
                    val abnormal=exit.reason in setOf(ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE,
                        ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_LOW_MEMORY)
                    record(if(abnormal) AppEvent.PREVIOUS_EXIT else AppEvent.PROCESS_EXIT,number=exit.reason,at=exit.timestamp)
                }
                if(history.isNotEmpty() && flushForExport())prefs.edit().putLong("exit",history.last().timestamp).apply()
            }
        }
    }

    fun record(event: AppEvent, provider: String = "", number: Int? = null,
                             at: Long = System.currentTimeMillis()) {
        emit(event,provider,number,at,"")
    }

    fun navigation(route:String) {
        val page=route.substringBefore(':').substringBefore('?').substringBefore('/')
        val safe=diagnosticPage(page)
        emit(AppEvent.NAV_OPEN,"",null,System.currentTimeMillis(),safe)
    }

    @Synchronized fun crash(error:Throwable) {
        emit(AppEvent.UNCAUGHT,"",null,System.currentTimeMillis(),"",immediate=true)
        for(frame in failureSummary(error))emit(AppEvent.CRASH_FRAME,"",null,System.currentTimeMillis(),frame,immediate=true)
        checkpoint()
    }

    private fun emit(event:AppEvent,provider:String,number:Int?,at:Long,detail:String,immediate:Boolean=false) {
        if (file == null) return
        val level = when (event) {
            AppEvent.UNCAUGHT, AppEvent.CRASH_FRAME, AppEvent.DOWNLOAD_FAILED, AppEvent.BT_WEB_FAILED, AppEvent.BT_LOAD_FAILED, AppEvent.PLAYBACK_FAILED, AppEvent.SOURCE_FAILED, AppEvent.MATCH_FAILED, AppEvent.TAGS_FAILED, AppEvent.TAGS_WRITE_FAILED -> 'E'
            AppEvent.RECOVERY_OPEN, AppEvent.BT_WEB_DENIED, AppEvent.CATALOG_DENIED, AppEvent.SOURCE_REJECTED, AppEvent.UPDATE_FAILED, AppEvent.CAST_FAILED, AppEvent.WARM_FAILED, AppEvent.PAGE_FAILED, AppEvent.PREVIOUS_EXIT -> 'W'
            else -> 'I'
        }
        val source = provider.takeIf { it in providers }
        val payload = event.name + (source?.let { " $it" } ?: "") + (number?.let { " $it" } ?: "") +
            if(detail.isEmpty()) "" else " #$detail"
        if(immediate) {
            // Only the uncaught-exception handler may bypass the asynchronous writer.
            val time=SimpleDateFormat("MM-dd HH:mm:ss.SSS",Locale.US).format(Date(at))
            val line="$time ${Process.myPid()} ${Process.myTid()} $level AuraJournal: $payload"
            remember(line)
            runCatching { file?.append(line) }
            return
        }
        val important=level!='I' || event==AppEvent.START || event==AppEvent.SOURCE_READY ||
            event==AppEvent.SOURCE_SWITCH || event==AppEvent.QUALITY_REQUEST || event==AppEvent.PLAYBACK_ITEM
        submit(DiagnosticBuffer.Entry("",payload,at,Process.myTid(),level,important=important))
    }

    fun activity(tag:String,detail:String="",at:Long=System.currentTimeMillis()) {
        if(file==null)return
        val warning=tag.endsWith("_ERROR") || tag.endsWith("_GAP") || tag.endsWith("_ERROR_DETAIL") ||
            tag.endsWith("_FAILED_DETAIL")
        val important=warning || tag=="LOCK_PLAYER" || tag=="CAPSULE_MOTION" || tag=="PLAY_FLOW" || tag=="QUEUE_MODE" || tag=="QUALITY_RESULT" || tag=="QUALITY_PLAN" ||
              tag=="SKIP_COMMIT" || tag=="SKIP_SERVICE" || tag=="DLNA_DEVICE"
        submit(DiagnosticBuffer.Entry(tag.take(48),bounded(detail,1536),at,Process.myTid(),if(warning)'W' else 'I',important=important))
    }
    fun source(tag:String,detail:String,important:Boolean) {
        if(file==null)return
        submit(DiagnosticBuffer.Entry(tag.take(48),bounded(detail,if(important)4096 else 2048),
            System.currentTimeMillis(),Process.myTid(),source=true,important=important))
    }
    fun breadcrumbs() = synchronized(recent){recent.toList()}
    fun checkpoint() = file?.checkpoint() ?: false
    fun warning() = file?.warning().orEmpty()
    fun read():List<String> = file?.read() ?: breadcrumbs()
    fun clear():Boolean = synchronized(writeLock) { runCatching {
        pending.reset()
        checkNotNull(file).clear()
        AppLogManager.clearMusicLog()
        MusicSourceLog.clear()
        synchronized(recent){recent.clear()}
        workerFailures=0
    }.isSuccess }
}

/** Sanitizes a diagnostic detail: keeps paths and causes, drops URL queries and known secrets. */
internal fun diagnosticDetail(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    val clean = raw.replace(Regex("""(https?://[^\s?#]+)[?#][^\s]*"""), "$1")
    return runCatching { AppLogManager.redactSensitiveText(clean) }.getOrDefault("[脱敏失败]")
        .replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim().take(220)
}
