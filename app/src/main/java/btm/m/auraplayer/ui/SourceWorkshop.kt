// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import btm.m.auraplayer.playback.StreamQuality
import btm.m.auraplayer.ui.player.qualityName
import kotlinx.coroutines.*

@Composable
internal fun SourceOverview(model:AuraViewModel, sources:List<FusionScript.Source>, revision:Int, busy:Boolean,
                            manage:(FusionScript.Source)->Unit, onRefresh:()->Unit) {
    val app=model.app
    val ready=sources.filter { it.ready }
    val primary=ready.firstOrNull() ?:sources.firstOrNull()
    var open by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf("") }
    val current=ready.firstOrNull { it.key==selected } ?:primary
    val info=remember(revision,current){MusicSourceController.get(app).state().records.firstOrNull { it.id==current?.key }}
    val platforms=info?.capabilities.orEmpty().keys.filter { it!=SourcePlatform.ALL }
    val scope=rememberCoroutineScope()
    val results=remember(current,model.current?.key){mutableStateListOf<String>()}
    var job by remember { mutableStateOf<Job?>(null) }
    val running=job!=null
    DisposableEffect(current,model.current?.key) { onDispose { job?.cancel() } }
    val song=model.current
    val canTest=current?.ready==true && !busy && !running && model.cloudEnabled && song?.cloud==true
    fun runCheck(tiers:Boolean=false,only:String?=null,quick:Boolean=false) {
        val source=current ?:return
        if(busy || running)return
        results.clear()
        val work=scope.launch(start=CoroutineStart.LAZY) {
            try {
                when {
                    quick -> {
                        val meta=withContext(Dispatchers.IO){FusionScript.probeCapabilities(app,source)}
                        results+=if(meta.isNullOrEmpty())"无法读取平台声明，请检查配置" else "已读取 ${meta.size} 个平台的声明"
                    }
                    tiers -> checkSourceTiers(model,source,only){results+=it}
                    song!=null -> results+=TrackProbeSession(model,song).run(source).message
                }
                ensureActive()
                onRefresh()
            } catch(e:CancellationException){throw e}
            catch(_:Exception){results+="未完成，请检查网络和音源配置"}
            finally { if(job===coroutineContext[Job])job=null }
        }
        job=work
        work.start()
    }
    Group("当前音源") {
        if(current==null)Preference("还没有音源","在下方导入脚本，配置一次即可用于支持的平台。",false){}
        else {
            val role=if(!current.ready) "待配置或启用" else if(current==primary) "主音源" else "备用音源"
            val version=info?.version?.takeIf{ it.isNotBlank() && it !in current.name }?.let { " · $it" }.orEmpty()
            Preference(current.name+version,"$role · ${platforms.size} 个平台声明 · 配置与更新",!busy && !running){manage(current)}
            if(ready.size>1) GlassDropdownPreference("查看音源",ready.map { it.name },
                ready.indexOf(current).coerceAtLeast(0),enabled=!busy && !running,backdrop=LocalToolbarBackdrop.current) {
                selected=ready[it].key
                detail=""
            }
            Preference("平台状态与检测",platforms.joinToString(" · "){it.label}.ifBlank { "尚未取得平台声明" },current.ready && !busy) {open=true}
        }
    }
    if(open && current!=null)CompactActionPanel(true,{job?.cancel();open=false},"平台状态与检测",showCloseButton=true) {
        WorkshopNote("点击平台查看各档结果。检测只读取音频头，实际起播和完整下载分别记录。")
        val cached=FusionScript.downloadCapabilities(app,current)
        platforms.forEach { platform ->
            val code=platform.code
            Preference(platform.label,SourceHealth.live.summary(current.key,code)) {
                detail=if(detail==code)"" else code
            }
            if(detail==code) {
                val tiers=info?.qualitiesFor(platform).orEmpty().joinToString(" / "){it.code}
                val save=cached?.get(code)?.save
                WorkshopNote("播放档位  "+tiers.ifBlank { "未列出具体档位" })
                WorkshopNote("下载档位  "+(save?.joinToString(" / ")?.ifBlank { "未开放" } ?: "未单独声明"))
                val rows=SourceHealth.live.details(current.key,code)
                rows.forEach { line-> WorkshopNote(line) }
                Preference("复测此平台","对当前歌曲逐档检测，遵循流量与同版匹配设置",canTest){runCheck(true,code)}
            }
        }
        if(running)Preference("取消检测","已收到 ${results.size} 条结果"){job?.cancel();results+="已取消检测"}
        else {
            Preference("快速检测","核对脚本配置与平台声明",!busy){runCheck(quick=true)}
            Preference("当前歌曲检测",song?.takeIf { it.cloud }?.title ?: "请先选择一首在线歌曲",canTest){runCheck()}
            Preference("全面检测","按当前歌曲查找同版录音，逐平台、逐档读取音频头，可能消耗流量",canTest){runCheck(true)}
        }
        results.forEach { WorkshopNote(it) }
        var editions by remember { mutableIntStateOf(SourceHealth.live.rejectedEditions()) }
        if(editions>0)Preference("恢复已排除的版本","本次运行中标记了 $editions 条错误匹配，最长暂避 24 小时。点击后允许再次匹配。",!running){
            SourceHealth.live.restoreEditions()
            editions=0
        }
    }
    Spacer(Modifier.height(12.dp))
}

@Composable
internal fun SourcePlaybackOptions(model:AuraViewModel, busy:Boolean) {
    val app=model.app
    val prefs=remember { app.getSharedPreferences("fusion.tools",0) }
    var goalOpen by remember { mutableStateOf(false) }
    var goal by remember { mutableStateOf(ListeningGoal.get(app)) }
    var quality by remember { mutableStateOf(false) }
    var limits by remember { mutableStateOf(false) }
    var records by remember { mutableStateOf(false) }
    var options by remember { mutableStateOf(SkipOptions.read(prefs)) }
    fun save(next:SkipOptions) {
        prefs.edit().putBoolean("skip.failed",next.enabled).putBoolean("skip.cast",next.onCast)
            .putBoolean("skip.pick",next.allowPick).putBoolean("skip.remember",next.remember)
            .putBoolean("skip.notice",next.notify).putInt("skip.limit",next.limit).apply()
        options=next
        if(!next.remember)model.clearSkippedSongs()
    }
    Preference("音质偏好",goal.title,!busy){goalOpen=true}
    if(goalOpen)CompactActionPanel(true,{goalOpen=false},"音质偏好",showCloseButton=true) {
        ListeningGoal.entries.forEach { mode ->
            Preference(mode.title,mode.help,startAction=if(mode==goal)studioIcon("ok") else null) {
                goal=mode
                prefs.edit().putString(ListeningGoal.KEY,mode.name).apply()
                goalOpen=false
            }
        }
    }
    Preference("播放与下载音质",goal.help,!busy){quality=true}
    Preference("播放失败自动跳过",if(!options.enabled)"已关闭" else
        "先恢复当前歌曲，再检查后续音频 · 最多 ${options.limit} 首",!busy){limits=true}
    if(quality)CompactActionPanel(true,{quality=false},"播放与下载音质",showCloseButton=true) {
        val choices=StreamQuality.entries.take(5)
        val labels=choices.map { qualityName(it) }
        val declared=CatalogClient.declaredPreferences(app,model.settings.value.activePlatforms,FusionScript.playbackPlugins(app))
        val playbackChoices=(choices+declared).distinct().sorted()
        val playbackLabels=playbackChoices.map { qualityName(it) + if(it>StreamQuality.HIRES) " · 音源可尝试" else "" }
        var counter by remember { mutableIntStateOf(0) }
        val all=remember(counter,model.neteaseQuality,model.qqQuality) {
            catalogSources.associateWith { CatalogClient.quality(app,it) }+
                mapOf("netease" to model.neteaseQuality,PROVIDER_QQ to model.qqQuality)
        }
        val unified=all.values.distinct().singleOrNull()
        val selected=unified?.let { playbackChoices.indexOf(it) } ?: -1
        val hasBackup=prefs.contains("quality.before.netease")
        fun apply(levels:Map<String,StreamQuality>) {
            catalogSources.forEach { id -> levels[id]?.let { CatalogClient.setQuality(app,id,it) } }
            levels["netease"]?.let(model::changeNeteaseQuality)
            levels[PROVIDER_QQ]?.let(model::changeQqQuality)
            counter++
        }
        WorkshopChoice("默认播放音质",playbackLabels,selected,
            unified?.let { qualityName(it) } ?: "各平台分别设置") { i ->
            if(!hasBackup || unified==null) {
                val editor=prefs.edit()
                all.forEach { (id,level)->editor.putString("quality.before.$id",level.name) }
                editor.apply()
            }
            apply(all.mapValues { playbackChoices[i] })
        }
        if(hasBackup)Preference("恢复各平台音质","恢复上次统一选择前的各平台设置") {
            val saved=all.mapValues { (id,level) ->
                StreamQuality.entries.firstOrNull { it.name==prefs.getString("quality.before.$id",null) } ?:level
            }
            val editor=prefs.edit()
            all.keys.forEach { editor.remove("quality.before.$it") }
            editor.apply()
            apply(saved)
        }
        else WorkshopNote("统一选择后，可恢复各平台原来的音质。")
        WorkshopChoice("移动网络上限",listOf("跟随默认音质")+labels,
            model.cellularQuality?.let { q->choices.indexOf(q).takeIf { it>=0 }?.plus(1) ?: -1 } ?: 0,
            model.cellularQuality?.let { qualityName(it) }.orEmpty()) {
            model.changeCellularQuality(choices.getOrNull(it-1))
        }
        val codes=listOf("128k","192k","320k","flac","hires")
        var target by remember {mutableStateOf(prefs.getString("download.preferred","flac"))}
        WorkshopChoice("首选下载音质",labels,codes.indexOf(target),"无损"){
            target=codes[it]
            prefs.edit().putString("download.preferred",target).apply()
        }
        WorkshopNote("下载前独立校验音质。选择无损后，不会自动保存为有损文件。")
    }
    if(limits)CompactActionPanel(true,{limits=false},"自动跳过",showCloseButton=true) {
        SwitchPreference("自动寻找可播放的歌曲","仅在确认候选音频可读后移动队列。断网时只检查本地文件与完整缓存。",options.enabled){save(options.copy(enabled=it))}
        if(options.enabled){
            WorkshopChoice("连续跳过上限",listOf("1 首","2 首","3 首"),options.limit-1){ save(options.copy(limit=it+1)) }
            SwitchPreference("手动点歌也允许跳过","主动重试、手动切音质和单曲循环始终保留当前歌曲。",options.allowPick){save(options.copy(allowPick=it))}
            SwitchPreference("投放时同步跳过","投放设备失联时保留歌曲",options.onCast){save(options.copy(onCast=it))}
            val hints = model.settings.value.showPlaybackHints
            SwitchPreference("跳过时显示提示", if (hints) null else "已关闭播放提示，原有选择会保留。",
                checked=hints && options.notify, enabled=hints){save(options.copy(notify=it))}
            SwitchPreference("暂时避开失败曲目","网络异常暂避 30 秒，音频异常 2 分钟，其余最长 30 分钟。手动点歌仍可重试。关闭后清除记录。",options.remember){save(options.copy(remember=it))}
        }
        Preference("最近跳过的歌曲","${model.skippedSongs.size} 首 · 点击可重试",model.skippedSongs.isNotEmpty()){limits=false;records=true}
    }
    if(records)CompactActionPanel(true,{records=false},"最近跳过的歌曲",showCloseButton=true){
        Preference("清除记录","不会修改队列和收藏"){model.clearSkippedSongs();records=false}
        model.skippedSongs.toList().forEach { row ->
            val here=model.queue.getOrNull(row.slot.index)?.key==row.slot.key
            val reason=if(row.checked)row.fault.title else "本轮未重新请求"
            Preference(row.title,reason+if(here)" · 重试" else " · 队列已变更",here){
                if(model.retrySkipped(row))records=false
            }
        }
    }
}

@Composable
private fun WorkshopChoice(title:String,labels:List<String>,index:Int,fallback:String="",set:(Int)->Unit) {
    var expanded by remember { mutableStateOf(false) }
    Preference(title,labels.getOrNull(index) ?: fallback){ expanded=!expanded }
    if(expanded) {
        Column(Modifier.padding(start=12.dp,end=4.dp)) {
            labels.forEachIndexed { i,label ->
                Preference(label,startAction=if(i==index)studioIcon("ok") else null) {
                    expanded=false
                    if(i!=index)set(i)
                }
            }
        }
    }
}

@Composable
private fun WorkshopNote(message:String) {
    top.yukonga.miuix.kmp.basic.Text(message,
        modifier=Modifier.fillMaxWidth().padding(horizontal=18.dp,vertical=8.dp),
        color=top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.onSurface.copy(alpha=.7f),
        fontSize=13.sp,lineHeight=19.sp)
}
