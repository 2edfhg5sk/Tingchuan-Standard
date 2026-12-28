// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.content.*
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import btm.m.auraplayer.BuildConfig
import btm.m.auraplayer.data.*
import kotlinx.coroutines.*
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Raw log material that must accompany every diagnostic export and feedback attachment. */
internal data class DiagnosticExtras(
    val journalLines: List<String> = emptyList(),
    val logcat: List<AppLogEntry> = emptyList(),
    val musicLog: String = "",
    val sourceLog: String = "",
    val crashes: List<Pair<String, String>> = emptyList(),
    val deviceInfo: String = "",
    val dlnaLog: String = "",
    val playbackSummary:String = "",
    val boundedCapture:Boolean = false,
) {
    companion object {
        val EMPTY = DiagnosticExtras()
    }
}

internal object DiagnosticArchive {
    fun castingReport(app:Context,journal:List<String>,flushed:Boolean):String = buildString {
            appendLine("投放 ${BuildConfig.VERSION_NAME} | journalFlushed=$flushed | " + AppJournal.warning())
            appendLine("时间为设备当地时间。PLAYBACK_ACTIVE 仅代表手机解码器，DLNA_POLL 为接收端实际回报，-1 为缺失值。")
            appendLine("DLNA_ACK 仅为命令应答，播放状态以其后轮询为准。PROCESS_EXIT 是系统历史事件。")
            appendLine("mode=web 为浏览器，mode=dlna 为 DLNA。CAST_SOCKET 是单次连接事件，需结合 CAST_GAP 和接收端进度判断。relayHttp 是手机返回的响应码。")
            appendLine("CAST_CLIENT 为浏览器上报，failure 1 为请求超时、2 为网络错误、3 为响应解析错误，uiError 为页面显示失败，bufferMs 为已缓冲时长，其他 HTTP 错误按状态码记录。")
            appendLine("CAST_WEB 为播放页，CAST_POWER 为手机投放服务，CAST_GAP 为心跳或进度异常。PLAYBACK_ACTIVE 不代表外部音频状态。")
            appendLine("CAST_POWER 的 sleepMs 为设备休眠时长估算，mainDelayMs 为主线程应答延时。reason=10 为系统用户请求类，无法单凭编号确定触发方。")
            appendLine("DLNA_LINK 记录投放时的网络和系统唤醒锁回调。DLNA_STREAM 的 sendBytes 是系统报告的发送缓冲大小，不能视为音响已缓冲。rangeStart 是本次请求的起始字节。")
            appendLine("DLNA_DEVICE 是所选接收端公开的厂商、型号、型号编号、固件和软件版本。unreported 表示未提供或已过滤。avTransport 是协议版本。")
            appendLine("DLNA_RECHECK 为耗时过长的状态复查。UPnP 401 表示不支持该动作，701 表示当前状态不允许，710/711 表示定位方式或位置不受支持。")
            journal.filter { row ->
                val event = row.substringAfter("AuraJournal: ", "")
                event.startsWith("ACTIVITY CAST_") || event.startsWith("BT_") || event.startsWith("ACTIVITY DLNA_") || event.startsWith("CAST_") ||
                    event.startsWith("ACTIVITY ISLAND_") || event.startsWith("ACTIVITY MIPLAY ") ||
                    event.startsWith("ACTIVITY PLAY_FLOW ") || event.startsWith("ACTIVITY QUEUE_MODE ") ||
                    event.startsWith("ACTIVITY PLAYBACK_TOGGLE ") || event.startsWith("PLAYBACK_ACTIVE ") ||
                    event.startsWith("SCREEN_") || event.startsWith("PROCESS_EXIT ") ||
                    event.startsWith("PREVIOUS_EXIT ") || event.startsWith("START ")
            }.takeLast(1000).forEach { appendLine(it) }
            runCatching {
                val history = app.getSystemService(android.app.ActivityManager::class.java)
                    .getHistoricalProcessExitReasons(app.packageName, 0, 12)
                    .filter { it.processName == app.packageName }.take(6)
                appendLine("systemExitRecords=${history.size}")
                for (exit in history) {
                    val summary=exit.processStateSummary?.decodeToString().orEmpty()
                    val mode=summary.substringBeforeLast(':',summary).takeIf { it.matches(Regex("tc3:[a-z_+]{1,48}")) } ?: "unknown"
                    val off=summary.substringAfterLast(':').toLongOrNull() ?: 0L
                    val sinceOff=if(mode!="unknown" && off>0 && exit.timestamp>=off) exit.timestamp-off else -1L
                    val detail=exit.description.orEmpty().lowercase(Locale.ROOT)
                    val kind=listOf("force stop","force-stop","remove task","remove-task","recents","stop app","low memory","freeze","anr","crash","power","battery")
                        .firstOrNull { it in detail }?.replace(' ','_') ?: "unknown"
                    appendLine("exitTimeMs=${exit.timestamp} pid=${exit.pid} reason=${exit.reason} status=${exit.status} importance=${exit.importance} cast=$mode detail=$kind screenOffMs=$sinceOff")
                }
            }.onFailure { appendLine("systemExitRecords=unavailable") }
        }

    suspend fun collect(context: Context, feedback:Boolean=false): DiagnosticExtras = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        // The journal is attached separately. Do not read, parse and zip it again as logcat.
        val logcat = try { AppLogManager.collectLogcat(if(feedback)1800 else 5000,includeJournal=false) }
            catch(cancel:CancellationException){throw cancel} catch(_:Exception){emptyList()}
        val crashRows = runCatching {
            AppLogManager.listCrashReports(app).let { if(feedback)it.take(4) else it }.mapNotNull { record ->
                val content = AppLogManager.readCrashReport(record)
                if (content.isNotBlank()) record.fileName to (if(feedback)content.take(96*1024) else content) else null
            }
        }.getOrDefault(emptyList())
        currentCoroutineContext().ensureActive()
        val flushed = AppJournal.flushForExport()
        val music = runCatching { AppLogManager.musicLog() }.getOrDefault("")
        val source = runCatching { MusicSourceLog.read(if(feedback) 2*1024*1024 else Int.MAX_VALUE) }.getOrDefault("")
        val journal = runCatching { AppJournal.read() }.getOrDefault(emptyList())
        val dlna = castingReport(app,journal,flushed)
        val dm = app.resources.displayMetrics
        val device = buildString {
            runCatching {
                val appearance=(app as btm.m.auraplayer.AuraApplication).nowPlaying.state.value
                appendLine("theme="+appearance.theme+" cover="+appearance.coverTheme+" lyric="+appearance.lyricTheme+" scene="+appearance.listeningScene+" reduced="+app.settings.value.disableAdvancedMaterial)
                val options = app.getSharedPreferences("fusion.tools",0)
                val island = app.hyperIslandLyrics.state.value
                appendLine("island enabled=${island.enabled} provider=${island.effectiveProvider} posted=${app.hyperIslandLyricsController.islandPosted.value} lyricon=${island.lyricon.enabled} connected=${app.lyriconProviderController.connection.value} seekGuard=${DeviceProfile.isHyperOs}")
                val skip=SkipOptions.read(options)
                appendLine("route=${RoutePolicy.get(app)} goal=${ListeningGoal.get(app)} match=${options.getBoolean("match",true)} metered=${NetworkTrafficPolicy.isMetered(app)}")
                appendLine("skip=${skip.enabled} skipLimit=${skip.limit} allowPick=${skip.allowPick} cast=${skip.onCast}")
                appendLine("active="+app.settings.value.activePlatforms.filter { it in nativeSources }.joinToString(","))
                appendLine("diagnostics=${AppJournal.stats()} flushed=$flushed sid=${MusicSourceLog.session}")
                btm.m.auraplayer.data.FusionScript.orderedSources(app).forEachIndexed { index,source ->
                    appendLine("source[$index] id="+source.key.take(12)+" kind="+source.kind+" enabled="+source.enabled+" configured="+source.configured+" ready="+source.ready)
                }
            }
            appendLine("听川 设备与版本信息")
            appendLine("导出时间：" + SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()))
            appendLine("应用版本：" + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ") · " + BuildConfig.BUILD_DATE)
            appendLine("包名：" + app.packageName)
            appendLine("设备：" + Build.MANUFACTURER + " " + Build.MODEL + " (" + Build.DEVICE + ")")
            appendLine("Android：" + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")")
            appendLine("ABI：" + Build.SUPPORTED_ABIS.joinToString(", "))
            appendLine("屏幕：" + dm.widthPixels + "x" + dm.heightPixels + " (" + dm.densityDpi + " dpi)")
            appendLine("语言：" + Locale.getDefault().toLanguageTag())
            appendLine("PID：" + android.os.Process.myPid())
        }
        DiagnosticExtras(boundedCapture=feedback, journalLines = journal, logcat = logcat, musicLog = music, sourceLog = source, crashes = crashRows, deviceInfo = device, dlnaLog = dlna,
            playbackSummary=PlaybackDiagnostics.render(journal,source,MusicSourceLog.session,AppJournal.stats(),flushed,android.os.Process.myPid()))
    }

    fun writeZip(
        output: OutputStream,
        rows: List<Diagnostic>,
        all: Boolean,
        extras: DiagnosticExtras,
        redact: Boolean = true,
    ) {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())
        fun maybe(text: String): String = if (redact) AppLogManager.redactSensitiveText(text) else btm.m.auraplayer.data.DiagnosticPrivacy.scrub(text)
        ZipOutputStream(output.buffered()).use { zip ->
            zip.setLevel(3)
            fun add(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            val scope = when {
                extras.boundedCapture -> "近期诊断记录与原始事件，附件大小受限，各通道保留范围可能不同"
                all -> "全部日志与原始事件"
                else -> "当前筛选的诊断记录与全部原始日志"
            }
            add(
                "README.txt",
                "听川诊断日志压缩包\n导出时间：$stamp\n范围：$scope\n诊断记录数：${rows.size}\n" +
                    "包含：诊断日志.txt、playback-summary.txt、app-events.log、dlna.log、app-logcat.txt、music-auth.log、music-source.log、lyric-motion.log、崩溃记录（如有）、device-info.txt\n" +
                    "敏感信息：${if (redact) "已脱敏令牌、Cookie、密钥与邮箱" else "已隐藏凭据和链接，请勿公开分享"}\n" +
                    "编码：UTF-8；压缩：ZIP/DEFLATE\n",
            )
            add("音源排查说明.txt", "按 id、sha256 定位脚本。sid 是进程会话，slot 是引擎槽位，engine 是本次加载编号。waitMs 是排队时间，ms 自创建起算。init received 是声明到达，evaluation returned 是顶层执行完成。timers 和 http 分别记录当前和累计任务数，active 是网络调用数。用 owner、requestId、op 关联取址、响应、回退及最终结果。凭据和个人信息已脱敏。\n")
            if (extras.playbackSummary.isNotBlank())add("playback-summary.txt",maybe(extras.playbackSummary))
            add("诊断日志.txt", maybe(DiagnosticReader.render(rows)))
            add("app-events.log", maybe(extras.journalLines.joinToString("\n", postfix = if (extras.journalLines.isEmpty()) "" else "\n")))
            if (extras.dlnaLog.isNotEmpty()) add("dlna.log", maybe(extras.dlnaLog))
            add("app-logcat.txt", maybe(AppLogManager.formatEntriesAsText(extras.logcat, redact = false)))
            add("music-auth.log", maybe(extras.musicLog.ifBlank { "无授权阶段记录" } + "\n"))
            add("lyric-motion.log",maybe(btm.m.auraplayer.ui.player.LyricMotionLog.snapshot().ifBlank{"暂无歌词动画记录"}))
            add("music-source.log", maybe(extras.sourceLog.ifBlank { "暂无音源运行记录" } + "\n"))
            extras.crashes.forEach { (name, body) ->
                val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80).ifBlank { "crash.log" }
                add("crashes/$safe", maybe(body))
            }
            if (extras.deviceInfo.isNotBlank()) add("device-info.txt", maybe(extras.deviceInfo))
        }
    }
}

/** Kept as a named entry point for diagnostic exports and source compatibility tests. */
internal fun writeDiagnosticZip(
    output: OutputStream,
    rows: List<Diagnostic>,
    all: Boolean,
    extras: DiagnosticExtras = DiagnosticExtras.EMPTY,
) {
    DiagnosticArchive.writeZip(output, rows, all, extras)
}

/** Standalone recovery view. Normal settings use the merged AppLogPage timeline. */
@Composable
internal fun DiagnosticsPane(
    padding: PaddingValues,
    modifier: Modifier = pageContentModifier(),
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var generation by remember { mutableIntStateOf(0) }
    var all by remember { mutableStateOf(emptyList<Diagnostic>()) }
    var group by rememberSaveable { mutableIntStateOf(0) }
    var platform by rememberSaveable { mutableIntStateOf(0) }
    var issues by rememberSaveable { mutableStateOf(false) }

    var picking by remember { mutableIntStateOf(0) }
    var confirm by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("本机最多保留 3 MiB（轮换段已压缩） · 重启保留") }
    val r = DiagnosticReader
    LaunchedEffect(generation) {
        val (rows,warning)=withContext(Dispatchers.IO) {
            AppJournal.read().asReversed().mapNotNull(r::parse) to AppJournal.warning()
        }
        all=rows
        status = warning.ifBlank { if (all.isEmpty() && status.startsWith("记录已清空")) status else "本机最多保留 3 MiB（轮换段已压缩） · 重启保留" }
    }
    val filtered = remember(all, group, platform, issues) {
        all.filter { (group == 0 || it.group == r.groups[group]) && (platform == 0 || it.source == r.platforms[platform]) && (!issues || it.level != "I") }
    }
    var pending by remember { mutableStateOf<Pair<List<Diagnostic>, Boolean>?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val data = pending
        pending = null
        if (uri != null && data != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val extras = DiagnosticArchive.collect(ctx)
                    requireNotNull(ctx.contentResolver.openOutputStream(uri, "w")).use { out ->
                        writeDiagnosticZip(out, data.first, data.second, extras)
                    }
                }.isSuccess
            }
            status = if (ok) "已保存 ${data.first.size} 条记录与全部日志（压缩包）" else "写入失败，请重新选择目录"
        } else status = if (uri == null) "已取消保存" else "请重新导出"
    }
    fun shareRecords(rows: List<Diagnostic>?, all: Boolean = false) {
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val folder = File(ctx.cacheDir, "log-share").apply { mkdirs() }
                    val extras = DiagnosticArchive.collect(ctx)
                    File.createTempFile("听川诊断-", ".zip", folder).apply {
                        outputStream().buffered().use { out ->
                            writeDiagnosticZip(out, rows ?: AppJournal.read().asReversed().mapNotNull(r::parse), all, extras)
                        }
                    }
                }
                val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".preset-files", file)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "application/zip"; putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newRawUri("听川诊断", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                ctx.shareDiagnostics(send, "分享诊断日志")
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status = "无法分享，请尝试保存到本地" }
        }
    }
    LazyColumn(modifier, contentPadding = padding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Group("诊断记录 · ${filtered.size} / ${all.size}") {
            Preference("事件分类", r.groups[group]) { picking = 1 }
            Preference("音乐平台", r.names[platform]) { picking = 2 }
            SwitchPreference("仅看异常", "错误和警告", issues) { issues = it }
            Preference("刷新日志", status) { generation++ }
        } }
        item { Group("完整诊断记录") {
            Preference("分享全部日志", "压缩包包含全部诊断事件、应用事件、实时 Logcat、授权日志、崩溃记录与设备信息", all.isNotEmpty()) { shareRecords(null, true) }
            Preference("导出全部日志", "导出为 ZIP 压缩包，包含全部留存日志；默认脱敏令牌、Cookie、密钥与邮箱", all.isNotEmpty()) {
                scope.launch {
                    val rows = withContext(Dispatchers.IO) { AppJournal.read().asReversed().mapNotNull(r::parse) }
                    pending = rows to true
                    runCatching { save.launch("听川全部诊断-" + System.currentTimeMillis() + ".zip") }
                        .onFailure { pending = null; status = "系统文件选择器不可用" }
                }
            }
        } }
        item { Group("处理筛选结果") {
            Preference("保存到本地", "导出为 ZIP 压缩包（含筛选诊断记录与全部原始日志）", filtered.isNotEmpty()) {
                pending = filtered to false
                runCatching { save.launch("听川诊断-" + System.currentTimeMillis() + ".zip") }.onFailure { pending = null; status = "系统文件选择器不可用" }
            }
            Preference("分享日志", "选择聊天软件或其他应用（ZIP 压缩包）", filtered.isNotEmpty()) {
                shareRecords(filtered, false)
            }
            Preference("清空全部记录", "包含诊断事件、实时日志、授权日志与崩溃记录，不影响已导出的文件") { confirm = true }
        } }
        item { SectionTitle("事件明细 · 新到旧") }
        items(filtered.size) { i ->
            val e = filtered[i]
            val label = when (e.level) { "W" -> "警告"; "E" -> "错误"; else -> "信息" }
            FeedbackMessage(e.group + " · " + e.event, listOf(e.time, label, e.source, e.value).filter { it.isNotBlank() }.joinToString(" · "))
        }
    }
    if (picking != 0) AuraActionSheet(show = true, onDismissRequest = { picking = 0 }, title = if (picking == 1) "事件分类" else "音乐平台", initiallyExpanded = true) {
        (if (picking == 1) r.groups else r.names).forEachIndexed { i, label ->
            Preference(label, if (i == if (picking == 1) group else platform) "已选中" else null) {
                if (picking == 1) group = i else platform = i
                picking = 0
            }
        }
    }
    AuraConfirmationDialog(confirm, "清空全部日志？", "将清除全部诊断事件、实时日志、授权日志与本地崩溃记录。", "清空", { confirm = false }, destructive = true) {
        confirm = false
        scope.launch {
            status = if (withContext(Dispatchers.IO) {
                    runCatching {
                        check(AppLogManager.clearLogcatBuffer())
                        AppLogManager.clearCrashReports(ctx)
                    }.isSuccess
                }) "记录已清空" else "清空失败"
            generation++
        }
    }
}

@Composable
internal fun DiagnosticsPage(padding: PaddingValues) {
    DiagnosticsPane(padding)
}
