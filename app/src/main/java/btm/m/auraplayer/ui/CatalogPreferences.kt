package btm.m.auraplayer.ui

import top.yukonga.miuix.kmp.basic.Text
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import kotlinx.coroutines.*

internal fun sourceLabel(id:String):String = when (id) {
    MIX -> "全部平台"
    "local" -> tr("home_content_local", "本地")
    "netease" -> tr("netease", "网易云音乐")
    PROVIDER_QQ -> tr("qq_music", "QQ音乐")
    KG -> tr("kugou_music", "酷狗概念版")
    QS -> tr("qishui_music", "汽水音乐")
    BD -> "波点音乐"
    KW -> "酷我音乐"
    else -> id
}
internal fun InstalledWorkshopPlugin.catalogLabel(lang:String):String = manifest.localizedName(lang)
internal fun nativeLabels() = nativeSources.map(::sourceLabel)

@Composable internal fun InputPreference(title:String,summary:String,initial:String,hint:String,
    valid:(String)->Boolean = { true }, save:(String)->Unit) {
    var show by rememberSaveable { mutableStateOf(false) }
    var draft by remember { mutableStateOf(initial) }
    Preference(title, summary) { draft = initial; show = true }
    AuraInputSheet(show, title, { show = false }, { save(draft.trim()); show = false },
        summary = hint, confirmEnabled = valid(draft.trim()), confirmLabel = tr("save", "保存")) {
        MochiFormField(draft, { draft = it.take(4096) }, Modifier.fillMaxWidth(), label = title, singleLine = true)
    }
}

@Composable internal fun CustomCacheSize(model:AuraViewModel) {
    InputPreference("自定义音频缓存", "${model.audioCacheMaxMb} MB", model.audioCacheMaxMb.toString(),
        "输入 128 至 32768 之间的整数，单位 MB。", { (it.toIntOrNull() ?: 0) in 128..32768 }) {
        model.changeAudioCacheMaxMb(it.toInt())
    }
}

internal fun LazyListScope.catalogSettings(model:AuraViewModel, id:String, open:(String)->Unit) {
    val app = model.app
    item("$id:access") {
        SettingsHighlightItem("cloud_${id}_account") {
            SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
                CatalogAccountRows(model, id, open)
            }
        }
    }
    item("$id:display") {
        val settings = model.settings.value
        Group(sourceLabel(id)) {
            SettingRows("catalogSettings.Group.$id") {
                field("label_3321796ee", "我的音乐") { rowTitle ->
                    Preference(rowTitle, "最近播放、收藏与账号歌单") { open("catalog_cloud:$id") }
                }
                field("label_81b6f3549", "浏览曲库") { rowTitle ->
                    Preference(rowTitle, "查找歌曲与歌单") { open("catalog:$id") }
                }
                field("show_vip_badge", tr("show_vip_badge", "显示 VIP 歌曲标识")) { rowTitle ->
                    SwitchPreference(rowTitle, checked = id in settings.catalogVipBadges) { enabled ->
                        model.updateSettings { it.copy(catalogVipBadges = if (enabled) it.catalogVipBadges + id else it.catalogVipBadges - id) }
                    }
                }
            }
        }
    }
    if (id == BD || id == KW) item("$id:layout") {
        val target = if (id == BD) HomeSectionTarget.BODIAN else HomeSectionTarget.KUWO
        val layout = model.settings.value.homeLayout(target)
        Group("首页布局") {
            Preference("首页排序", "拖动调整顺序或隐藏栏目 · 仅用于${sourceLabel(id)}") { open("home_order:$id") }
            if (layout != HomeSectionLayoutConfig().normalized(target)) {
                Preference("恢复默认顺序", "恢复此平台的排序并显示隐藏栏目") {
                    model.updateSettings { it.withHomeLayout(target) { HomeSectionLayoutConfig() } }
                }
            }
        }
    }
    if(id==KG || id==QS) item("$id:layout") {
        val settings = model.settings.value
        val soda = id == QS
        val inherited = if (soda) settings.sodaHomeLayout == null else settings.kugouHomeLayout == null
        val parent = if (soda) "网易云音乐" else "QQ音乐"
        Group("首页布局") {
            Preference("首页排序", if (inherited) "跟随$parent · 编辑后独立保存" else "仅用于${sourceLabel(id)}") { open("home_order:$id") }
            if (!inherited) Preference("恢复跟随$parent", "重置本页的排序和隐藏项") {
                model.updateSettings { if (soda) it.copy(sodaHomeLayout = null) else it.copy(kugouHomeLayout = null) }
            }
        }
    }
    if((id==KG || id==QS) && !model.settings.value.sharedHomeBanner) item("$id:banner") {
        Group("首页横幅") { HomeBannerSettings(model, if (id == QS) HomeBannerTarget.SODA else HomeBannerTarget.KUGOU) }
    }
    item("$id:service") {
        var base by remember(id) { mutableStateOf(CatalogClient.endpoint(app,id)) }
        var quality by remember(id) { mutableStateOf(CatalogClient.quality(app,id)) }
        Group(tr("playback", "播放")) {
            if (id == QS) LegacySodaOptions(model)
            SettingRows("catalogSettings.playback.$id") {
                if(id==KG || id==QS) field("endpoint","音源服务地址") { rowTitle ->
                    InputPreference(rowTitle, base.ifEmpty { if (id==KG) "内置酷狗服务 · 访客使用公开目录" else "未配置 · 使用内置目录" }, base,
                        "仅填写你信任且有权使用的 HTTPS 服务地址。服务会收到搜索词和曲目标识，不含其他平台账号。留空可还原。",
                        CatalogClient::validBase) { value ->
                        base = value.trimEnd('/')
                        CatalogClient.prefs(app).edit().putString("$id.base",base).apply()
                    }
                }
                field("quality",if(id==QS) "播放音质偏好" else tr("default_playback_quality","默认播放音质")) { rowTitle ->
                    GlassDropdownPreference(rowTitle,
                        listOf(tr("quality_standard","标准"),tr("quality_high","极高"),tr("quality_lossless","无损")),
                        CatalogClient.qualities.indexOf(quality).coerceAtLeast(0),backdrop = LocalToolbarBackdrop.current) { index ->
                        quality = CatalogClient.qualities[index]
                        CatalogClient.setQuality(app,id,quality)
                    }
                    if (id==QS) Text("多档服务和同曲音源按偏好选取。单档歌曲按原流播放，实际音质受来源和流量设置影响。", Modifier.padding(horizontal=18.dp,vertical=6.dp),style=top.yukonga.miuix.kmp.theme.MiuixTheme.textStyles.footnote1)
                }
                field("aura_workshop", tr("aura_workshop","音源与插件")) { rowTitle ->
                    Preference(rowTitle, "洛雪 / MusicFree · ${FusionScript.label(app)}") { open("aura_workshop") }
                }
            }
        }
    }
    item("$id:cloud_write") {
        val settings = model.settings.value
        val scrobbleKey = when (id) {
            KG -> "酷狗概念版"; QS -> "汽水音乐"; BD -> "波点音乐"; KW -> "酷我音乐"; else -> sourceLabel(id)
        }
        val cloudWrite = when (id) {
            KG -> settings.kugouCloudWriteEnabled
            QS -> settings.sodaCloudWriteEnabled
            BD -> settings.bodianCloudWriteEnabled
            KW -> settings.kuwoCloudWriteEnabled
            else -> false
        }
        Group("云端回传") {
            SwitchPreference(
                title = "同步播放记录至${scrobbleKey}",
                summary = "播放${scrobbleKey}歌曲时回传官方播放记录，计入最近播放与听歌统计；关闭时仅记录本机（可选）",
                checked = when (id) {
                    KG -> settings.kugouScrobbleEnabled
                    QS -> settings.sodaScrobbleEnabled
                    BD -> settings.bodianScrobbleEnabled
                    KW -> settings.kuwoScrobbleEnabled
                    else -> false
                },
                enabled = model.cloudEnabled,
            ) { enabled ->
                model.updateSettings {
                    when (id) {
                        KG -> it.copy(kugouScrobbleEnabled = enabled)
                        QS -> it.copy(sodaScrobbleEnabled = enabled)
                        BD -> it.copy(bodianScrobbleEnabled = enabled)
                        KW -> it.copy(kuwoScrobbleEnabled = enabled)
                        else -> it
                    }
                }
            }
            run {
                SwitchPreference(
                    title = "红心同步至${scrobbleKey}",
                    summary = if (id == QS) "关闭时收藏仅修改本机；开启后在听川点红心/取消红心时尽力同步汽水音乐云端「我的喜欢」（可选）"
                    else if (id == KG || id == QS || id == BD || id == KW) "关闭时收藏/歌单仅修改本机；开启后点红心/取消红心以及自建歌单新建/改名/删除/加删歌会尽力同步${scrobbleKey}云端（可选）"
                    else "关闭时收藏仅修改本机；开启后在听川点红心/取消红心时尽力同步${scrobbleKey}云端「我喜欢」（可选）",
                    checked = cloudWrite,
                    enabled = model.cloudEnabled,
                ) { enabled ->
                    model.updateSettings {
                        when (id) {
                            KG -> it.copy(kugouCloudWriteEnabled = enabled)
                            QS -> it.copy(sodaCloudWriteEnabled = enabled)
                            BD -> it.copy(bodianCloudWriteEnabled = enabled)
                            KW -> it.copy(kuwoCloudWriteEnabled = enabled)
                            else -> it
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun ScriptPreferences(model:AuraViewModel, workshopQuery:String) {
    var keyEditor by remember { mutableStateOf<FusionScript.Source?>(null) }
    var sourceQuery by remember { mutableStateOf("") }
    val query = listOf(workshopQuery, sourceQuery).joinToString(" ").trim()
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val app = model.app
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf(FusionScript.sources(app)) }
    var pinned by remember { mutableStateOf(FusionScript.preferredKey(app)) }
    var busy by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf("") }
    val probes=remember { mutableStateMapOf<String,Pair<String,TrackProbe>>() }
    val alternatives=remember { mutableStateMapOf<String,Pair<String,String>>() }
    LaunchedEffect(model.current?.key){ alternatives.clear() }
    var testing by remember { mutableStateOf("") }
    val reports=remember { mutableStateMapOf<String,List<String>>().apply {
        list.forEach { item -> FusionScript.report(app,item)?.let { put(item.key,it) } }
    } }
    var checked by remember { mutableIntStateOf(0) }
    var status by remember(workshopQuery) { mutableIntStateOf(0) }
    var page by remember(query,status) { mutableIntStateOf(0) }
    var batch by remember(query, status) { mutableStateOf<Pair<Set<String>,Boolean>?>(null) }
    val filters = listOf("全部", "已启用", "已停用", "待检查", "洛雪", "MusicFree")
    val enabled = remember(list) { list.filter { it.ready } }
    val due = remember(list,busy) {
        val now = System.currentTimeMillis()
        enabled.filter { FusionScript.needsCheck(app,it,now) }
    }
    val visible = remember(list,query,status,due,checked) {
        FusionScript.filterSources(list, query.takeUnless { it in listOf("音源", "音源插件", "脚本", "js") }.orEmpty().replace("落雪","洛雪").let { if(it=="lx") "洛雪" else it }, status, reports, due.mapTo(hashSetOf()) { it.key })
    }
    val lastPage = ((visible.size - 1) / 10).coerceAtLeast(0)
    val currentPage = page.coerceIn(0,lastPage)
    val positions = remember(list) { list.mapIndexed { i, s -> s.key to i }.toMap() }
    var removing by remember { mutableStateOf<FusionScript.Source?>(null) }
    var confirmHttp by remember { mutableStateOf<FusionScript.Source?>(null) }
    fun refresh() {
        alternatives.clear()
        pinned=FusionScript.preferredKey(app)
        val updated=FusionScript.sources(app)
        for(item in list) if(item !in updated) probes.remove(item.key)
        list=updated
        list.filter { it.needsKey }.forEach { source ->
            FusionScript.report(app,source)?.let { reports[source.key]=it }
        }
    }
    fun report(text:String) = Toast.makeText(app,text,Toast.LENGTH_SHORT).show()
    fun changeHttp(item:FusionScript.Source,allow:Boolean) {
        if(busy)return
        if(FusionScript.setHttpConsent(app,item,allow)){
            reports.remove(item.key)
            probes.remove(item.key)
            report(if(allow)"已允许此音源使用明文 HTTP" else "已关闭此音源的 HTTP 接口")
        } else report("音源已变化，请重新确认")
        refresh()
    }
    confirmHttp?.let { item ->
        AuraInputSheet(true,"允许明文 HTTP？",{ confirmHttp=null },{
            if(!busy){ confirmHttp=null; changeHttp(item,true) }
        },summary="仅为「${item.name}」开启。播放、下载和检查时，网络中的其他人可能看到歌曲信息、篡改返回内容。仅允许可信脚本，优先使用 HTTPS。授权请求头仍会被拦截。可随时关闭。",
            confirmEnabled=!busy,confirmLabel="了解风险并开启",initiallyExpanded=true) {}
    }
    var imported by remember { mutableStateOf(ScheduleStore.custom(app)) }
    var preview by remember { mutableStateOf<SourceSchedule?>(null) }
    var restoring by remember { mutableStateOf(false) }
    fun applySchedule(plan:SourceSchedule?) {
        if(busy)return
        busy=true
        scope.launch {
            try {
                withContext(Dispatchers.IO){ ScheduleStore.replace(app,plan) }
                alternatives.clear()
                imported=plan
                preview=null
                restoring=false
                report(if(plan==null)"已恢复内置调度" else "已导入调度，将在下次选源时生效")
            } catch(e:CancellationException){throw e}
            catch(_:Exception){ report("调度保存失败，保留原有设置") }
            finally {busy=false}
        }
    }
    val schedulePicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null && !busy)scope.launch {
            busy=true
            try {
                val plan=withContext(Dispatchers.IO) {
                    require(uri.scheme=="content")
                    requireNotNull(app.contentResolver.openInputStream(uri)).use { SourceSchedule.read(it) }
                }
                refresh()
                if(plan.matchCount(list.mapTo(hashSetOf()){it.key})==0) report("没有匹配的本地音源，已保留原调度")
                else preview=plan
            } catch(e:CancellationException){throw e}
            catch(_:Exception){ report("无法读取调度文件，请检查版本、格式和大小（最多 128 KiB）") }
            finally {busy=false}
        }
    }
    preview?.let { plan ->
        CompactActionPanel(true,{if(!busy)preview=null},"导入音源调度文件"){
            Preference("应用 ${plan.count} 条规则","匹配 ${plan.matchCount(positions.keys)} 个已安装音源，其中 ${plan.matchCount(enabled.mapTo(hashSetOf()){it.key})} 个可用。此次导入替换上次导入，所列平台和用途优先按文件顺序尝试，其余沿用内置预设。不会启用音源或授予下载权限。",!busy){applySchedule(plan)}
            Preference("取消",enabled=!busy){preview=null}
        }
    }
    if(restoring) CompactActionPanel(true,{if(!busy)restoring=false},"恢复内置调度"){
        Preference("确认恢复","移除导入的规则。保留音源、密钥和调度策略。",!busy){applySchedule(null)}
        Preference("取消",enabled=!busy){restoring=false}
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
        if (files.isNotEmpty()) scope.launch {
            busy=true
            try {
                val before = list.mapTo(hashSetOf()) { it.key }
                var added=0;var duplicate=0
                withContext(Dispatchers.IO) {
                    for (uri in files) {
                        ensureActive()
                        try { if (FusionScript.install(app,uri)) added++ else duplicate++ }
                        catch (e:CancellationException) { throw e } catch (_:Exception) { /* report batch totals */ }
                    }
                }
                refresh()
                list.firstOrNull { it.wanTemplate && it.key !in before && it.needsKey }?.let {
                    keyEditor = it
                }
                report("导入 $added · 重复 $duplicate · 未导入 ${files.size-added-duplicate}")
            } finally { busy=false }
        }
    }
    keyEditor?.let { source ->
        var draft by remember(source) { mutableStateOf("") }
        fun saveKey(value: String) {
            busy=true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { FusionScript.configureWan(app,source,value) }
                    reports.remove(source.key);probes.remove(source.key)
                    refresh()
                    draft=""
                    keyEditor=null
                    report(if(value.isBlank()) "已清除万象密钥" else "密钥已保存，尚未验证服务可用性")
                } catch (e: CancellationException) { throw e }
                catch (_:Exception) { report("保存失败，请检查设备安全存储") }
                finally { busy=false }
            }
        }
        AuraInputSheet(true,"万象音乐源密钥",{ if(!busy) keyEditor=null },{ saveKey(draft.trim()) },
            summary="仅供原版万象 1.5.0 使用。密钥加密保存在本机，请求仅发往 api.vsaa.cn，不回显已保存的内容。",
            confirmEnabled=!busy && FusionScript.validWanKey(draft.trim()),confirmLabel="保存",dismissEnabled=!busy) {
            androidx.compose.foundation.text.BasicTextField(
                value=draft,onValueChange={ if(it.length<=256) draft=it },
                singleLine=true,enabled=!busy,
                visualTransformation=androidx.compose.ui.text.input.PasswordVisualTransformation(),
                keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Password),
                textStyle=androidx.compose.ui.text.TextStyle(color=top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.onSurface),
                modifier=Modifier.fillMaxWidth().padding(20.dp),
                decorationBox={ field -> Box { if(draft.isEmpty()) Text("请输入自己的 API 密钥"); field() } }
            )
            if(source.configured) Preference("清除已保存的密钥",enabled=!busy) { saveKey("") }
        }
    }
    var showRoutes by rememberSaveable { mutableStateOf(false) }
    var showTools by rememberSaveable { mutableStateOf(false) }
    var importNotice by remember { mutableStateOf(false) }
    val prefs=remember { app.getSharedPreferences("fusion.tools",0) }
    var folded by remember { mutableStateOf(prefs.getBoolean("folded",false)) }
    var scan by remember { mutableStateOf<Job?>(null) }
    var testingTrack by remember { mutableStateOf<String?>(null) }
    if(importNotice) CompactActionPanel(true,{importNotice=false},"导入音源脚本",showCloseButton=true) {
        Preference("仅导入可信且有权使用的脚本","脚本导入后立即启用，可向公网发送歌曲信息。明文 HTTP 接口需逐源确认，部分音频也可能跳转至 HTTP，传输可能被观察或篡改。",false){}
        Preference("选择本地脚本","洛雪 / MusicFree · 可多选",!busy){importNotice=false;pick.launch(arrayOf("*/*"))}
    }
    Group("播放与下载") {
        var match by remember { mutableStateOf(prefs.getBoolean("match",true)) }
        var policy by remember { mutableStateOf(RoutePolicy.get(app)) }
        var choosePolicy by remember { mutableStateOf(false) }
        val activePlan=imported ?: ScheduleStore.current(app)
        val planStatus=if(imported==null)"内置预设" else "已导入"
        Preference("调度策略 · "+policy.label,"$planStatus · ${activePlan.count} 条规则",!busy){choosePolicy=true}
        Preference(if(showRoutes)"收起播放设置" else "播放设置与调度文件",
            if(showRoutes)null else if(match)"同曲匹配已开启" else "同曲匹配已关闭",!busy){showRoutes=!showRoutes}
        if(showRoutes) {
        Preference("导入音源调度文件","$planStatus · ${activePlan.count} 条规则 · 匹配 ${activePlan.matchCount(positions.keys)} 个音源。按平台分别排列播放和下载顺序。",!busy) {
            schedulePicker.launch(arrayOf("*/*"))
        }
        if(imported!=null)Preference("恢复内置调度","清除已导入的调度规则",!busy){restoring=true}
        }
        if(choosePolicy) CompactActionPanel(true,{choosePolicy=false},"调度策略"){
            RoutePolicy.entries.forEach { option ->
                Preference(option.label,option.detail,option!=policy,
                    startAction=studioIcon(if(option==policy)"ok" else "group")){
                    prefs.edit().putString(RoutePolicy.KEY,option.name).apply()
                    policy=option
                    choosePolicy=false
                }
            }
            Preference("下载仍需单独选择","仅调整入口顺序，不代替下载授权。关闭同曲匹配后不会自动调用音源。",false){}
        }
        if(showRoutes){
        SwitchPreference("跨平台同曲匹配","允许按同版录音匹配歌曲及歌词，可能向启用的音源和平台发送曲名、歌手和歌曲标识。",match,!busy) {
            match=it;prefs.edit().putBoolean("match",it).apply()
        }
        var fast by remember { mutableStateOf(prefs.getBoolean(RoutePolicy.FAST,false)) }
        SwitchPreference("汽水音乐 · 极速播放",
            if(match) "自动起播先用可用的同版录音，不等待默认音质。仍遵守流量限制，可在播放器手动换档。"
            else "需先启用跨平台同曲匹配",fast && match,match && !busy) {
            fast=it
            prefs.edit().putBoolean(RoutePolicy.FAST,it).apply()
        }
        SwitchPreference("切换音源前询问","手动选取当前来源不支持的音质时，先询问是否使用已启用的音源。",
            model.settings.value.askSourceQuality,!busy) { enabled ->
            model.updateSettings { it.copy(askSourceQuality = enabled) }
        }
        }
    }
    Spacer(Modifier.height(12.dp))
    Group("音源管理 · ${enabled.size}/${list.size} 已启用") {
        Preference("导入本地脚本","洛雪 / MusicFree · 仅导入可信脚本",!busy){importNotice=true}
        if(list.isNotEmpty()) Preference(if(showTools)"收起检查与批量操作" else "检查与批量操作",
            if(scan!=null)"正在检查 · 已处理 $checked" else if(showTools)null else "音源健康、本曲实测、启用与停用",!busy){showTools=!showTools}
        LaunchedEffect(model.current?.key,model.cloudEnabled,testingTrack) {
            if(scan!=null && (!model.cloudEnabled || (testingTrack!=null && testingTrack!=model.current?.key)))
                scan?.cancel()
        }
        if(list.isNotEmpty()) {
            var total by remember { mutableIntStateOf(0) }
            fun inspectSources(targets: List<FusionScript.Source>) {
                if (targets.isEmpty() || busy || scan != null || !model.cloudEnabled) return
                folded = false
                checked = 0
                total = targets.size
                val task = scope.launch(start = CoroutineStart.LAZY) {
                    busy = true
                    try {
                        for (item in targets) {
                            ensureActive()
                            reports[item.key] = try { FusionScript.health(app, item) }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { listOf("无法检查此音源") }
                            checked++
                            delay(60)
                        }
                    } finally { busy = false; scan = null }
                }
                scan = task
                task.start()
            }
            if(showTools || scan!=null || testing.isNotBlank()) {
            if(testing.isNotBlank())Preference("取消当前歌曲实测","不会改变歌曲或播放队列"){scan?.cancel()}
            if (testing.isBlank() && (query.isBlank() || scan != null)) Preference(if (scan != null) (if(testingTrack!=null)"取消本曲实测" else "取消检查")+" · $checked/$total" else "一键检查音源健康",
                if(testingTrack!=null)"逐个测试当前歌曲，切歌时停止" else "检查初始化及声明，不代表可播放。已检查 ${enabled.count { reports.containsKey(it.key) }}/${enabled.size}",
                scan != null || (!busy && model.cloudEnabled && enabled.isNotEmpty())) {
                if (scan != null) scan?.cancel() else inspectSources(enabled)
            }
            if (testing.isBlank() && (scan==null || testingTrack!=null) && query.isBlank() && model.current!=null) {
                val current=model.current
                val tested=enabled.mapNotNull{probes[it.key]}.filter { it.first==current?.key }
                Preference(if(testingTrack==null) "批量实测当前歌曲" else "正在逐个验证音频头",
                    TrackProbe.summary(tested.map { it.second },enabled.size)+" · 仅检查音频头，可能消耗流量",
                    !busy && enabled.isNotEmpty() && model.cloudEnabled) {
                    val song=current ?: return@Preference
                    val task=scope.launch(start=CoroutineStart.LAZY){
                        busy=true;checked=0;total=enabled.size;testingTrack=song.key;folded=false
                        try {
                            probes.clear();alternatives.clear()
                            val session=TrackProbeSession(model,song)
                            for(source in enabled){
                                ensureActive()
                                if(!model.cloudEnabled || model.current?.key!=song.key)break
                                val msg=try {
                                    session.run(source)
                                } catch(e:CancellationException){throw e}
                                  catch(_:Exception){TrackProbe(ProbeState.FAILED,"测试未完成")}
                                ensureActive()
                                if(model.current?.key!=song.key || !model.cloudEnabled)break
                                probes[source.key]=song.key to msg
                                checked++
                                delay(120)
                            }
                            if(model.current?.key==song.key && model.cloudEnabled)report(TrackProbe.summary(
                                probes.values.map { it.second },enabled.size))
                        } finally {busy=false;scan=null;testingTrack=null}
                    }
                    scan=task;task.start()
                }
            }
            if (query.isBlank() && scan == null && due.isNotEmpty() && due.size < enabled.size) {
                Preference("仅复查待检音源 · ${due.size} 个", "未检查、上次失败或超过 7 天", !busy && model.cloudEnabled) {
                    inspectSources(due)
                }
            }
            if (showTools && scan == null && visible.size > 1) {
                for (turnOn in listOf(true, false)) {
                    val action = if(turnOn) "启用" else "停用"
                    val targets = remember(visible, turnOn) { visible.filter { !it.needsKey && it.enabled != turnOn }.mapTo(hashSetOf()) { it.key } }
                    if (targets.isNotEmpty()) Preference("批量$action · ${targets.size} 个", "从当前筛选结果中勾选音源，默认不选中", !busy) { batch=targets to turnOn }
                }
            }
        }
            }
    }
    if(list.isNotEmpty()){
        Spacer(Modifier.height(12.dp))
        Group("我的音源") {
            Preference(if(folded) "展开音源列表" else "折叠音源列表", "${list.size} 个音源") {
                folded=!folded
                prefs.edit().putBoolean("folded",folded).apply()
            }
            if (!folded || query.isNotBlank()) {
                Box(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp)) {
                    WorkshopSearchBar(sourceQuery, "搜索音源名称、平台、协议或音质", {
                        sourceQuery=it.take(100)
                        selected=""
                    }, { keyboard?.hide() })
                }
            }
        if(!folded || query.isNotBlank()) {

            GlassDropdownPreference("筛选音源 · ${visible.size} 个", filters, status, backdrop=LocalToolbarBackdrop.current) { status=it }
            if (visible.isEmpty()) Preference("没有匹配的音源", "可按名称、协议或健康报告中的平台和音质搜索", false) {}
            if (lastPage > 0) GlassDropdownPreference("音源列表", (0..lastPage).map { "第 ${it+1} / ${lastPage+1} 页" }, currentPage,
                backdrop=LocalToolbarBackdrop.current) { page=it; selected="" }
        }
        if(!folded || query.isNotBlank()) visible.subList(currentPage*10,minOf(visible.size,currentPage*10+10)).forEach { item -> key(item.key) {
            val index=positions.getValue(item.key)
            val expanded=selected==item.key
            Preference("${index+1} · ${item.name}${if (item.key==pinned && item.ready) " · 优先" else ""}","${if(item.wanTemplate) "洛雪" else item.kind} · ${if (item.needsKey) "待填写密钥" else if (item.enabled && item.wanTemplate) "已配置 · 启用" else if (item.enabled) "启用" else "停用"}${if(expanded)" · 隔离运行" else ""}${if(item.httpConsent) " · HTTP 明文风险" else ""}", !busy) {
                if (item.wanTemplate && item.needsKey && !expanded) {
                    keyboard?.hide()
                    keyEditor=item
                }
                selected=if (expanded) "" else item.key
            }
            if(expanded && SourceRepair.supportsHttp(item)) {
                SwitchPreference("允许 HTTP 接口",
                    if(item.httpConsent)"已开启 · 明文传输可能被监听或篡改。关闭后对后续请求生效。"
                    else "默认关闭。仅用于可信音源的公网 HTTP GET 请求，不发送授权请求头。",
                    item.httpConsent,!busy) { allow ->
                    if(allow)confirmHttp=item else changeHttp(item,false)
                }
            }
            if (expanded) Preference("复制调度指纹",item.key.take(12)+"… · 复制完整的 64 位音源指纹",!busy) {
                copyToClipboard(app,"听川音源指纹",item.key)
            }
            if (expanded && item.wanTemplate) Preference(if(item.configured) "更换或清除密钥" else "填写密钥", enabled=!busy) {
                keyboard?.hide()
                keyEditor=item
            }
            probes[item.key]?.takeIf { (expanded || showTools) && item.ready && it.first==model.current?.key }?.let { (_,message) ->
                Text("本曲实测 · "+message.message,Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=6.dp))
            }
            val lines=reports[item.key]?.takeIf{expanded || showTools}?.takeUnless { item.wanTemplate && item.needsKey }
            if(lines!=null) {
                if(expanded) lines.forEach { line -> Text(line,Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=4.dp)) }
                else Preference(if(lines.size>1 && lines.first().contains("声明播放")) lines.dropLast(1).joinToString(" / ") { it.substringBefore(" · ") } else lines.first(),
                    if(lines.size>1) lines.last()+" · 展开查看" else "展开查看",!busy) { selected=item.key }
            }
            if (expanded && item.needsKey) {
                Preference("移除此音源",enabled=!busy) { removing=item }
            } else if (expanded) {
                SwitchPreference("参与自动切换","优先匹配平台、音质和近期成功记录。超时重试优先尚未尝试的音源，需开启同曲匹配。",item.enabled,!busy) {
                    FusionScript.edit(app,item,enable=it);refresh()
                }
                SwitchPreference("优先使用", "内置调度下优先尝试，失败后自动换源。已导入的对应规则优先。", item.key==pinned, !busy && (item.ready || item.key==pinned)) {
                    if (it) FusionScript.edit(app,item,first=true) else FusionScript.clearPreferred(app)
                    refresh()
                }
                Preference("测试当前歌曲",if(testing==item.key) "正在验证音频…" else model.current?.title ?: "请先选择歌曲",item.ready && model.current!=null && !busy && model.cloudEnabled) {
                    val song=model.current ?: return@Preference
                    val task=scope.launch(start=CoroutineStart.LAZY){
                        busy=true
                        testing=item.key;testingTrack=song.key;probes.remove(item.key);alternatives.remove(item.key)
                        try {
                            val result=TrackProbeSession(model,song).run(item)
                            ensureActive()
                            if(model.current?.key!=song.key || !model.cloudEnabled)return@launch
                            probes[item.key]=song.key to result
                            report(when {
                                result.state==ProbeState.PASSED -> "音频头已验证，非整曲测试"
                                result.state==ProbeState.ALTERNATIVE -> "仅找到备选音质，详情见音源列表"
                                else -> "未通过，详情见音源列表"
                            })
                        } catch(e:CancellationException){throw e}
                          catch(_:Exception){probes[item.key]=song.key to TrackProbe(ProbeState.FAILED,"此音源测试未完成，请重试")}
                        finally { testing="";busy=false;scan=null;testingTrack=null }
                    }
                    scan=task;task.start()
                }

                val current=model.current
                if(current!=null && item.ready && probes[item.key]?.let { it.first==current.key && it.second.state==ProbeState.FAILED }==true){
                    val previous=alternatives[item.key]?.takeIf { it.first==current.key }?.second
                    Preference("按调度试其他音源",previous ?: "最多检查 3 个已启用的同平台候选，找到可用音频头后停止。保留原结果。",!busy && model.cloudEnabled){
                        val task=scope.launch(start=CoroutineStart.LAZY){
                            busy=true;testing=item.key;testingTrack=current.key
                            try {
                                val done=probes.filterValues { it.first==current.key }.keys
                                val candidates=enabled.filter { FusionScript.compatible(app,current,it) }
                                val ranked=ScheduleStore.ranked(app,current,false,candidates,pinned)
                                val options=SourceRepair.alternatives(ranked,item.key,done)
                                var summary=if(options.isEmpty()) "没有尚未测试的同平台候选" else "本次未找到可用音频头"
                                for(other in options){
                                    ensureActive()
                                    if(model.current?.key!=current.key || !model.cloudEnabled)return@launch
                                    val test=try { FusionScript.probe(app,current,other) }
                                        catch(e:CancellationException){throw e}
                                        catch(_:Exception){TrackProbe(ProbeState.FAILED,"测试未完成")}
                                    ensureActive()
                                    if(model.current?.key!=current.key || !model.cloudEnabled)return@launch
                                    probes[other.key]=current.key to test
                                    if(test.accepted){
                                        summary=other.name+" · "+test.message
                                        break
                                    }
                                }
                                alternatives[item.key]=current.key to summary
                                report(summary)
                            } finally { testing="";busy=false;scan=null;testingTrack=null }
                        }
                        scan=task;task.start()
                    }
                }
                Preference("移除此音源",enabled=!busy) { removing=item }
            }
        } }
        }
    }
    batch?.let { (keys,turnOn) ->
        val action = if(turnOn) "启用" else "停用"
        val eligible = list.filter { it.key in keys && it.enabled != turnOn }
        val allowed = eligible.mapTo(linkedSetOf()) { it.key }
        var picks by remember(keys, turnOn) { mutableStateOf(emptySet<String>()) }
        val chosen = picks.intersect(allowed)
        AuraInputSheet(true, "批量$action · ${chosen.size}/${allowed.size}", { batch = null }, {
            if (chosen.isNotEmpty() && !busy) {
                val count = FusionScript.setEnabled(app, chosen, turnOn)
                batch = null; selected = ""; page = 0; refresh(); report("已$action $count 个音源")
            }
        }, summary = if (turnOn) "仅勾选可信脚本。运行时可能向公网发送歌曲信息。" else "只停用勾选项，保留原顺序和检查记录。",
            confirmEnabled = chosen.isNotEmpty() && !busy, confirmLabel = action, initiallyExpanded = true) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CatalogLink("全选", Modifier.weight(1f)) { picks = allowed }
                CatalogLink("反选", Modifier.weight(1f)) { picks = allowed - chosen }
                CatalogLink("清空", Modifier.weight(1f)) { picks = emptySet() }
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                items(eligible, key = { it.key }) { item ->
                    SwitchPreference("${positions.getValue(item.key)+1} · ${item.name}", item.kind, item.key in chosen, !busy) { checked ->
                        picks = if (checked) picks + item.key else picks - item.key
                    }
                }
            }
        }
    }
    removing?.let { item -> AuraInputSheet(true,"移除 ${item.name}？",{ removing=null },{
        FusionScript.edit(app,item,remove=true);reports.remove(item.key);probes.remove(item.key);refresh();removing=null;selected=""
    },confirmLabel="移除") {} }
}

@Composable internal fun DevicePreferences(model:AuraViewModel, open: (String) -> Unit = {}) {
    val app = model.app
    val status by produceState("正在读取系统支持信息…",app) { value = withContext(Dispatchers.IO) { originStatus(app) } }
    Group("设备与媒体通知") {
        SettingRows("DevicePreferences.设备与媒体通知") {
            field("system_island_device_entry", tr("system_island_title", "系统灵动岛")) { rowTitle ->
                Preference(rowTitle, tr("system_island_entry_summary", "识别本机厂商灵动岛能力，统一管理歌词岛、小米妙播与 OriginOS 原子随身听")) { open("system_island") }
            }
            field("miplay_device_entry", tr("miplay_title", "小米妙播")) { rowTitle ->
                Preference(rowTitle, tr("miplay_entry_summary", "小米妙播与米家全屋播放投送入口")) { open("miplay") }
            }
            field("label_03334643c", "OriginOS 原子随身听") { rowTitle ->
                Preference(rowTitle,if(status.startsWith("OriginOS")) "$status · 爱心保存到本机收藏" else status,status.startsWith("OriginOS")) {
                    runCatching { app.startActivity(Intent().setClassName("com.vivo.musicwidgetmix","com.vivo.musicwidgetmix.activity.WidgetAppEditActivity")
                        .putExtra("key_context", "听川").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { Toast.makeText(app,"请从系统设置打开原子随身听",Toast.LENGTH_SHORT).show() }
                }
            }
            field("label_72fbbcafc", "媒体通知设置") { rowTitle ->
                Preference(rowTitle) {
                    runCatching { app.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,app.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }
        }
    }
    EditionTools(model)
}
private fun originStatus(app:Context):String = runCatching {
    val pkg = "com.vivo.musicwidgetmix"
    val res = app.packageManager.getResourcesForApplication(pkg)
    val id = res.getIdentifier("framework_support_list", "array", pkg)
    when {
        id == 0 -> "OriginOS · 无法读取原子岛支持名单"
        app.packageName in res.getStringArray(id) -> "OriginOS · 包名已列入支持名单，实际展示以系统为准"
        else -> "OriginOS · 未列入支持名单，使用标准媒体通知"
    }
}.getOrDefault("未检测到 vivo 原子岛组件，使用标准媒体通知")
