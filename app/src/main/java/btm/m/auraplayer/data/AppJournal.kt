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
    BT_ENABLED, BT_DISABLED, BT_ROUTE, BT_LINES, BT_PUBLISHED, BT_PAUSED, BT_WAITING, BT_RESET,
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

internal object AppJournal {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val recent = ArrayDeque<String>()
    @Volatile private var file: DurableJournal? = null

    @Synchronized fun start(context: Context) {
        if (file != null) return
        val app = context.applicationContext
        file = DurableJournal(app.filesDir.resolve("aura-logs/events.log"))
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
                if(history.isNotEmpty() && checkpoint())prefs.edit().putLong("exit",history.last().timestamp).apply()
            }
        }
    }

    @Synchronized fun record(event: AppEvent, provider: String = "", number: Int? = null,
                             at: Long = System.currentTimeMillis()) {
        emit(event,provider,number,at,"")
    }

    @Synchronized fun navigation(route:String) {
        val page=route.substringBefore(':').substringBefore('?').substringBefore('/')
        val safe=diagnosticPage(page)
        emit(AppEvent.NAV_OPEN,"",null,System.currentTimeMillis(),safe)
    }

    @Synchronized fun crash(error:Throwable) {
        record(AppEvent.UNCAUGHT)
        for(frame in failureSummary(error))emit(AppEvent.CRASH_FRAME,"",null,System.currentTimeMillis(),frame)
        checkpoint()
    }

    private fun emit(event:AppEvent,provider:String,number:Int?,at:Long,detail:String) {
        if (file == null) return
        val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date(at))
        val level = when (event) {
            AppEvent.UNCAUGHT, AppEvent.CRASH_FRAME, AppEvent.DOWNLOAD_FAILED, AppEvent.BT_WEB_FAILED, AppEvent.BT_LOAD_FAILED, AppEvent.PLAYBACK_FAILED, AppEvent.SOURCE_FAILED, AppEvent.MATCH_FAILED, AppEvent.TAGS_FAILED, AppEvent.TAGS_WRITE_FAILED -> 'E'
            AppEvent.RECOVERY_OPEN, AppEvent.BT_WEB_DENIED, AppEvent.CATALOG_DENIED, AppEvent.SOURCE_REJECTED, AppEvent.UPDATE_FAILED, AppEvent.CAST_FAILED, AppEvent.WARM_FAILED, AppEvent.PAGE_FAILED, AppEvent.PREVIOUS_EXIT -> 'W'
            else -> 'I'
        }
        val source = provider.takeIf { it in listOf("netease", "qq", "kugou", "qishui", "kuwo", "bodian", "mix", "local") }
        val line = "$time ${Process.myPid()} ${Process.myTid()} $level AuraJournal: ${event.name}" +
            (source?.let { " $it" } ?: "") + (number?.let { " $it" } ?: "") +
            if(detail.isEmpty()) "" else " #$detail"
        if (recent.size >= 128) recent.removeFirst()
        recent.addLast(line)
        file?.append(line)
        wake.trySend(Unit)
    }

    /**
     * 自由格式活动记录（页面跳转、播放控制、搜索、收藏、歌单、登录、云端回写等）。
     * [tag] 仅保留字母/数字/下划线；[detail] 去除换行/制表符/控制字符并截断，避免破坏诊断导出格式。
     */
    @Synchronized fun activity(tag: String, detail: String = "", at: Long = System.currentTimeMillis()) {
        val target = file ?: return
        val cleanTag = tag.uppercase(Locale.US).filter { it in 'A'..'Z' || it in '0'..'9' || it == '_' }.take(32).ifBlank { "EVENT" }
        val cleanDetail = detail.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ')
            .filter { it >= ' ' }.trim().take(240)
        val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date(at))
        val line = "$time ${Process.myPid()} ${Process.myTid()} I AuraJournal: ACTIVITY $cleanTag" +
            (if (cleanDetail.isNotEmpty()) " $cleanDetail" else "")
        if (recent.size >= 128) recent.removeFirst()
        recent.addLast(line)
        target.append(line)
        runCatching { android.util.Log.i("AuraJournal", "ACTIVITY $cleanTag" + (if (cleanDetail.isNotEmpty()) " $cleanDetail" else "")) }
        wake.trySend(Unit)
    }

    @Synchronized fun breadcrumbs() = recent.toList()
    fun checkpoint() = file?.checkpoint() ?: false
    fun warning() = file?.warning().orEmpty()
    fun read():List<String> = file?.read() ?: breadcrumbs()
    @Synchronized fun clear():Boolean = runCatching {
        checkNotNull(file).clear()
        recent.clear()
    }.isSuccess
}
