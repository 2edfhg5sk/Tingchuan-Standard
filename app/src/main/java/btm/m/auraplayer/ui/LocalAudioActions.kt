package btm.m.auraplayer.ui

import android.app.Activity
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.viewModelScope
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import btm.m.auraplayer.download.MusicDownloads
import kotlinx.coroutines.*

@Composable internal fun AudioFileActions(model:AuraViewModel,song:Song,dismiss:()->Unit) {
    val app=model.app
    fun notify(text:String)=Toast.makeText(app,text,Toast.LENGTH_LONG).show()
    if(!song.cloud) {
        val uri=Uri.parse(song.uri)
        if(uri.scheme!="content" || uri.authority!=MediaStore.AUTHORITY) return
        val trash=rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if(result.resultCode==Activity.RESULT_OK) {
                val prefs=MusicDownloads.completedPreferences(app)
                val edit=prefs.edit()
                prefs.all.forEach { (key,v) -> if(runCatching { org.json.JSONObject(v.toString()).optString("uri") }.getOrNull()==song.uri) edit.remove(key) }
                edit.apply();model.refreshDownloadedSongs();model.refreshLibrary();dismiss()
            }
        }
        Preference("移到系统回收站",song.fileName.ifBlank { song.title }) {
            try {
                val intent=MediaStore.createTrashRequest(app.contentResolver,listOf(uri),true)
                trash.launch(IntentSenderRequest.Builder(intent.intentSender).build())
            } catch(_:Exception){notify("此文件无法通过系统回收站移除")}
        }
        return
    }
    if(!model.cloudEnabled) {
        Preference("下载到本地", "请先在设置中启用云端功能", false) {}
        return
    }
    var open by remember(song.key) { mutableStateOf(false) }
    val job=model.fileJobs[song.key]
    fun save(url:String?,quality:String?,matches:List<Song> = emptyList()) {
        open=false
        model.startAudioFile(song,url,quality,matches)
    }
    val manage=LocalDownloads.current
    if(open || job!=null) Preference("下载管理", "查看进度和已保存的音乐") { dismiss(); manage() }
    val platform = when { song.isQq -> "QQ 音乐"; song.isCatalog -> sourceLabel(song.provider); else -> "当前平台" }
    Preference(when { job!=null -> "取消下载"; song.netease -> "音源或自定义地址下载"; else -> "下载到本地 · $platform" },
        when { job!=null -> "正在保存 ${song.title}"; song.netease -> "先选音质，自动匹配已启用音源"; song.isCatalog -> "优先匹配已启用音源，下载需获得对应授权"; else -> "当前没有平台直下接口，可使用已授权音源或自定义地址" }) {
        if(job!=null) job.cancel() else open=!open
    }
    if(open && job==null) {
        var probing by remember { mutableStateOf(true) }
        var retry by remember { mutableIntStateOf(0) }
        var choices by remember { mutableStateOf(setOf<String>()) }
        val platforms = model.settings.value.activePlatforms
        // Sheet-scoped only. Closing the sheet or retrying discards this lookup.
        var alternatives by remember(song.key, platforms, retry) { mutableStateOf(emptyList<Song>()) }
        var pending by remember { mutableIntStateOf(0) }
        var nextProbe by remember(song.key,platforms) { mutableIntStateOf(0) }
        var hint by remember(song.key) { mutableStateOf("") }
        LaunchedEffect(song.key, retry, platforms) {
            probing = true
            choices = emptySet()
            try {
                val sources = withContext(Dispatchers.IO) { FusionScript.ordered(app,song,save=true) }
                val cross=sources.filter { it.kind!="MusicFree" }
                val grants = sources.mapTo(hashSetOf()) { it.key }
                fun updateChoices() {
                    choices=buildSet {
                        for (source in sources) addAll(FusionScript.cachedLevels(song,source,grants).orEmpty())
                        for (row in alternatives) for (source in cross)
                            addAll(FusionScript.cachedLevels(row,source,grants).orEmpty())
                    }
                    pending=sources.count { FusionScript.cachedLevels(song,it)==null }
                }
                updateChoices()
                // Reveal cached results immediately. A slow script must not delay
                // catalog lookup on platforms without a native download source.
                coroutineScope {
                    suspend fun loadAlternatives(exclude:Set<String>) {
                        if (cross.isNotEmpty() && FusionSearch.matching(model,song)) {
                            val previous = alternatives
                            FusionSearch.downloadMatches(model,song,exclude=exclude,grants=grants) { rows ->
                                alternatives = previous + rows
                                updateChoices()
                            }
                        }
                    }
                    // Search cached declarations first. Unknown scripts are probed
                    // separately, then only newly declared platforms need a query.
                    val known=FusionScript.downloadTargets(app,MixRank.source(song),platforms,null,grants)
                    val early=if (known.isNotEmpty()) launch { loadAlternatives(emptySet()) } else null
                    // Retry unresolved declarations only. Do not lose valid cached
                    // choices or wait seven seconds per file on large imports.
                    val unknown=sources.filter { FusionScript.cachedLevels(song,it)==null || (retry>0 && FusionScript.cachedLevels(song,it,grants).isNullOrEmpty()) }
                    val offset=if (unknown.isEmpty()) 0 else nextProbe % unknown.size
                    withTimeoutOrNull(if (retry>0) 15000L else 10000L) {
                        for ((index,source) in (unknown.drop(offset)+unknown.take(offset)).withIndex()) {
                            ensureActive()
                            nextProbe=offset+index+1
                            try {
                                withTimeoutOrNull(if (retry>0) 6500L else 3500L) {
                                    FusionScript.qualities(app,song,source,retry>0)
                                }
                            } catch(e:CancellationException) { throw e }
                              catch(_:Exception) { /* isolate malformed scripts */ }
                            updateChoices()
                        }
                    }
                    early?.join()
                    loadAlternatives(known)
                    updateChoices()
                    val targets=FusionScript.downloadTargets(app,MixRank.source(song),platforms,null,grants)
                    hint=if(sources.isEmpty()) "暂无已启用的音源" else SourceRoute.downloadHint(pending,targets.isNotEmpty(),FusionSearch.matching(model,song),
                        song.album.isNotBlank() && song.duration>0)
                }
            } finally { probing = false }
        }
        val preferred=app.getSharedPreferences("fusion.tools",0).getString("download.preferred","flac") ?: "flac"
        AudioQuality.labels.entries.sortedByDescending { AudioQuality.sameTier(it.key,preferred) }.forEach { (key,label) -> if(key in choices) {
            val lossless=(SourceQuality.codeRank(key) ?: -1)>=3
            Preference(label+if(AudioQuality.sameTier(key,preferred))" · 首选" else "",
                if(lossless)"仅保存达到所选档位的完整音频" else "优先所选音质，不可用时尝试相近音质") { save(null,key,alternatives) }
        } }
        if (probing) Preference("正在匹配音源和同版录音…","可直接选择已列出的音质",false) {}
        else if (pending>0 || choices.isEmpty()) Preference(
            if (choices.isEmpty()) hint else "还有 $pending 个音源未确认下载能力",
            when {
                pending>0 -> "$pending 个音源尚未确认 · 点击继续检查，已列出的音质可直接使用"
                else -> "请检查音源状态或使用授权直链 · 点击重新匹配"
            }) { retry++ }
        InputPreference("自定义 HTTPS 直链","下载到本地音乐库","","请确认有权保存。仅支持公开 HTTPS 音频直链，不附带账号或 Cookie。",{FusionScript.permitted(it)}) { save(it,null) }
    }
}
