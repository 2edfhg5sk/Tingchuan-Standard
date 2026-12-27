package btm.m.auraplayer.ui

import android.widget.Toast
import androidx.compose.runtime.*
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import btm.m.auraplayer.download.MusicDownloads
import kotlinx.coroutines.*

internal val LocalDownloads=staticCompositionLocalOf<()->Unit> { {} }
internal data class FileTransfer(val song:Song,val quality:String?,val stage:String,val failed:Boolean=false)

internal fun AuraViewModel.startAudioFile(song:Song,url:String?,quality:String?,menu:List<Song> = emptyList(),
                                         batchGrants:Set<String>? = null): Boolean {
    fun notify(message:String) {
        if (batchGrants == null) Toast.makeText(app,message,Toast.LENGTH_LONG).show()
    }
    val key=song.key
    if(!cloudEnabled || key in fileJobs || (song.netease && downloadBusy)) {
        notify(if(!cloudEnabled) "请启用云端功能" else "已有任务正在准备，请稍后重试"); return false
    }
    fun allowed(track: Song): Boolean {
        if (!cloudEnabled || MixRank.source(song) !in settings.value.activePlatforms ||
            (url == null && FusionScript.sources(app).none { it.ready })) return false
        return track.key == song.key || (FusionSearch.matching(this,song) &&
            FusionSearch.downloadRows(song,listOf(track),settings.value.activePlatforms).isNotEmpty())
    }
    val grants=batchGrants ?: if (url == null) FusionScript.sources(app).filter { it.ready }.mapTo(hashSetOf()) { it.key } else emptySet()
    if (MixRank.source(song) !in settings.value.activePlatforms || (url == null && grants.isEmpty())) {
        notify("平台或音源已停用"); return false
    }
    var actual=quality
    AppJournal.record(AppEvent.DOWNLOAD_START,MixRank.source(song))
    val row=FileTransfer(song,quality,"排队中")
    fileTransfers[key]=row
    fun failed(message:String, reason:String=message) {
        AppJournal.record(AppEvent.DOWNLOAD_FAILED,MixRank.source(song))
        AppJournal.activity("DOWNLOAD_FAILED_DETAIL", "${MixRank.source(song)} | ${song.title.take(60)} - ${song.artist.take(60)} | ${diagnosticDetail(reason)}")
        fileTransfers[key]=row.copy(stage=message,failed=true)
        notify(message)
    }
    val work=viewModelScope.launch(start=CoroutineStart.LAZY) {
        val owner=coroutineContext.job
        try {
            transferSlots.run {
                if (!cloudEnabled) throw CancellationException("Cloud disabled")
                fileTransfers[key] = row.copy(stage = "准备下载")
                AuthorizedAudio.save(app, song, url, quality,
                    alternatives = { withContext(Dispatchers.Main.immediate) {
                        val model = this@startAudioFile
                        if (!FusionSearch.matching(model,song)) return@withContext emptyList<Song>()
                        val origin = MixRank.source(song)
                        val active = model.settings.value.activePlatforms
                        val targets = FusionScript.downloadTargets(app,origin,active,null,grants)
                        val exact = FusionScript.downloadTargets(app,origin,active,quality,grants)
                        FusionSearch.transferRows(song,menu,targets,exact) {
                            FusionSearch.downloadMatches(model,song,grants=grants)
                        }
                    } },
                    allowed = ::allowed, grants = grants, onLevel = { actual=it }) { stage ->
                    viewModelScope.launch(Dispatchers.Main.immediate) {
                        if (owner.isActive && fileJobs[key] === owner) fileTransfers[key] = row.copy(stage = stage)
                    }
                }
            }
            AppJournal.record(AppEvent.DOWNLOAD_SAVED,MixRank.source(song))
            refreshDownloadedSongs();refreshLibrary()
            val label=AudioQuality.description(actual)
            notify(when {
                actual == "" -> "已保存至 Music/听川 · 实际音质未确认"
                label != null && quality != null && (SourceQuality.codeRank(quality) != AudioQuality.observedRank(actual) || actual?.startsWith("kbps:")==true) ->
                    "未匹配 " + (AudioQuality.labels[quality] ?: quality) + "，已保存相近版本 · " + label
                label != null -> "实际保存音质 · $label · Music/听川"
                else -> "已保存至本地 · Music/听川"
            })
        } catch(e:CancellationException){AppJournal.record(AppEvent.DOWNLOAD_CANCEL,MixRank.source(song));throw e}
        catch(e:SourceFailure){ failed(e.message ?: "没有可保存的完整音频") }
        catch(e:Exception){
            android.util.Log.w("AudioSave","storage: ${e.javaClass.simpleName}")
            failed("无法保存至音乐库，请检查存储空间与系统权限", "${e.javaClass.simpleName}: ${e.message.orEmpty()}")
        }
        finally {
            if (fileJobs[key] === owner) {
                fileJobs.remove(key)
                if (fileTransfers[key]?.failed != true) fileTransfers.remove(key)
            }
        }
    }
    fileJobs[key]=work
    work.start()
    return true
}

// Capture the enabled sources once at confirmation. AuthorizedAudio rechecks
// availability when a queued song gets a transfer slot.
internal fun AuraViewModel.queueAudioBatch(tracks: List<Song>, quality: String): Int {
    val grants = FusionScript.sources(app).filter { it.ready }.mapTo(hashSetOf()) { it.key }
    if (grants.isEmpty() || !cloudEnabled || downloadBusy) return 0
    return tracks.distinctBy(Song::key).count { song ->
        song.cloud && startAudioFile(song, null, quality, batchGrants = grants)
    }
}

@Composable internal fun TransferPanel(model:AuraViewModel) {
    var platform by remember { mutableStateOf(emptyList<MusicDownloads.Transfer>()) }
    val scope=rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, model, model.downloadBusy, model.downloadedSongs) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            do {
                platform = withContext(Dispatchers.IO) { MusicDownloads.transfers(model.app) }
                if (platform.isEmpty() && !model.downloadBusy) break
                delay(if (platform.any { it.cancellable }) 1000L else 2500L)
            } while (isActive)
        }
    }
    val rows = model.fileTransfers.values.sortedBy { when {
        it.failed -> 2
        it.stage == "排队中" -> 1
        else -> 0
    } }
    val retryable = rows.filter { it.failed && it.quality != null && it.song.key !in model.fileJobs &&
        (!it.song.netease || !model.downloadBusy) }
    val waiting = rows.count { it.stage == "排队中" }
    if(rows.isNotEmpty() || platform.isNotEmpty() || model.downloadBusy) Group("下载任务") {
        if (waiting > 0) Preference("$waiting 项排队中", "音源和直链最多同时下载 2 首，点按对应任务可取消", false) {}
        if (retryable.size > 1 && model.cloudEnabled) Preference("重试 ${retryable.size} 项音源下载", "保留原音质，重新匹配可用音源") {
            val accepted = retryable.groupBy { it.quality }.entries.sumOf { (quality, group) ->
                model.queueAudioBatch(group.map { it.song }, checkNotNull(quality))
            }
            Toast.makeText(model.app, if (accepted > 0) "已重新排队 $accepted 首" else "未加入队列，请检查音源和平台设置", Toast.LENGTH_SHORT).show()
        }
        if(model.downloadBusy) Preference("正在请求平台下载许可",enabled=false) {}
        for(item in platform) Preference(item.title,item.detail+if(item.cancellable) " · 点击取消" else "",item.cancellable) {
            scope.launch(Dispatchers.IO) { MusicDownloads.cancelTransfer(model.app,item.id) }
        }
        for(item in rows) key(item.song.key) {
            val action=when {
                !item.failed -> "点击取消"
                item.quality!=null -> "点击重试"
                else -> "请重新输入直链 · 点击关闭"
            }
            val label=AudioQuality.labels[item.quality] ?: "自定义直链"
            Preference(item.song.title,"$label · ${item.stage} · $action") {
                when {
                    !item.failed -> model.fileJobs[item.song.key]?.cancel()
                    item.quality!=null -> model.startAudioFile(item.song,null,item.quality)
                    else -> model.fileTransfers.remove(item.song.key)
                }
            }
        }
        if(rows.any { it.failed }) Preference("清除失败记录") { rows.filter { it.failed }.forEach { model.fileTransfers.remove(it.song.key) } }
    }

}
