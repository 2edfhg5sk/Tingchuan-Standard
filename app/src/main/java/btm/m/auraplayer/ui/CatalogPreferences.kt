package btm.m.auraplayer.ui
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import top.yukonga.miuix.kmp.theme.MiuixTheme

import top.yukonga.miuix.kmp.basic.Text
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import org.json.JSONObject

internal fun sourceLabel(id:String):String = when (id) {
    MIX -> "全部平台"
    "local" -> tr("home_content_local", "本地")
    "netease" -> tr("netease", "网易云音乐")
    PROVIDER_QQ -> tr("qq_music", "QQ音乐")
    KG -> "酷狗概念版"
    KG_APP -> "酷狗音乐"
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
    InputPreference("自定义音频缓存", "${model.audioCacheMaxMb} MB · 完整歌曲优先从缓存重播，超出上限后按最近使用时间清理", model.audioCacheMaxMb.toString(),
        "输入 128 至 32768 之间的整数，单位 MB。各策略共用缓存，重启后可复用完整歌曲。非计费网络下会补齐因跳转进度漏读的片段。仅音源只复用已启用音源的歌曲。", { (it.toIntOrNull() ?: 0) in 128..32768 }) {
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
    if(id==KG_APP && !model.app.workshop.state.value.kugouPluginEnabled) return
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
    if(id==KG || id==KG_APP || id==QS) item("$id:layout") {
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
    if(id in catalogSources && !model.settings.value.sharedHomeBanner) item("$id:banner") {
        Group("首页横幅") { HomeBannerSettings(model, HomeBannerTarget.fromPage(id)) }
    }
    item("$id:service") {
        var base by remember(id) { mutableStateOf(CatalogClient.endpoint(app,id)) }
        var quality by remember(id) { mutableStateOf(CatalogClient.quality(app,id)) }
        Group(tr("playback", "播放")) {
            if (id == QS) LegacySodaOptions(model)
            SettingRows("catalogSettings.playback.$id") {
                if(id==KG || id==KG_APP || id==QS) field("endpoint","音源服务地址") { rowTitle ->
                    InputPreference(rowTitle, base.ifEmpty { if (id==KG || id==KG_APP) "内置酷狗服务 · 访客使用公开目录" else "未配置 · 使用内置目录" }, base,
                        "仅填写你信任且有权使用的 HTTPS 服务地址。服务会收到搜索词和曲目标识，不含其他平台账号。留空可还原。",
                        CatalogClient::validBase) { value ->
                        base = value.trimEnd('/')
                        CatalogClient.prefs(app).edit().putString("$id.base",base).apply()
                    }
                }
                field("quality",if(id==QS) "播放音质偏好" else tr("default_playback_quality","默认播放音质")) { rowTitle ->
                    val choices = CatalogClient.preferencesFor(app,id)
                    GlassDropdownPreference(rowTitle,
                        choices.map { btm.m.auraplayer.ui.player.qualityName(it) },
                        choices.indexOf(quality).coerceAtLeast(0),backdrop = LocalToolbarBackdrop.current) { index ->
                        quality = choices[index]
                        CatalogClient.setQuality(app,id,quality)
                    }
                    if (id==QS) Text("多档服务和同曲音源按偏好选取。单档歌曲按原流播放，实际音质受来源和流量设置影响。", Modifier.padding(horizontal=18.dp,vertical=6.dp),style=top.yukonga.miuix.kmp.theme.MiuixTheme.textStyles.footnote1)
                }
                field("aura_workshop", tr("aura_workshop","音源与插件")) { rowTitle ->
                    Preference(rowTitle, "CyShine 兼容音源 · ${FusionScript.label(app)}") { open("aura_workshop") }
                }
            }
        }
    }
    item("$id:cloud_write") {
        val settings = model.settings.value
        val scrobbleKey = when (id) {
            KG -> "酷狗概念版"; KG_APP -> "酷狗音乐"; QS -> "汽水音乐"; BD -> "波点音乐"; KW -> "酷我音乐"; else -> sourceLabel(id)
        }
        val cloudWrite = when (id) {
            KG -> settings.kugouCloudWriteEnabled
            KG_APP -> settings.kugouAppCloudWriteEnabled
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
                    KG_APP -> settings.kugouAppScrobbleEnabled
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
                        KG_APP -> it.copy(kugouAppScrobbleEnabled = enabled)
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
                    else if (id == KG || id == KG_APP || id == QS || id == BD || id == KW) "关闭时收藏/歌单仅修改本机；开启后点红心/取消红心以及自建歌单新建/改名/删除/加删歌会尽力同步${scrobbleKey}云端（可选）"
                    else "关闭时收藏仅修改本机；开启后在听川点红心/取消红心时尽力同步${scrobbleKey}云端「我喜欢」（可选）",
                    checked = cloudWrite,
                    enabled = model.cloudEnabled,
                ) { enabled ->
                    model.updateSettings {
                        when (id) {
                            KG -> it.copy(kugouCloudWriteEnabled = enabled)
                            KG_APP -> it.copy(kugouAppCloudWriteEnabled = enabled)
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

// Keep the full list number when filtering. Disabled sources have no playback priority.
internal fun batchSourceRows(
    sources: List<FusionScript.Source>,
    keys: Set<String>,
    turnOn: Boolean,
): List<IndexedValue<FusionScript.Source>> = sources.withIndex().filter { (_, source) ->
    source.key in keys && !source.needsKey && source.enabled != turnOn
}

@Composable internal fun ScriptPreferences(model:AuraViewModel, workshopQuery:String,viewport:SourceViewport) {
    var keyEditor by remember { mutableStateOf<FusionScript.Source?>(null) }
    var networkPicker by remember { mutableStateOf(false) }
    var networkUrl by remember { mutableStateOf("") }
    var networkEntries by remember { mutableStateOf<List<SourceNetwork.Entry>?>(null) }
    var networkFailures by remember { mutableStateOf<List<String>>(emptyList()) }
    var networkBusy by remember { mutableStateOf(false) }
    var networkError by remember { mutableStateOf<String?>(null) }
    var sourceQuery by remember { mutableStateOf("") }
    val query = listOf(workshopQuery, sourceQuery).joinToString(" ").trim()
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val app = model.app
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf(FusionScript.orderedSources(app)) }
    var pinned by remember { mutableStateOf(FusionScript.preferredKey(app)) }
    var revision by remember { mutableIntStateOf(0) }
    val updates = remember(list, revision) { list.mapNotNull { item -> FusionScript.latestUpdateFor(app, item)?.let { item to it } }.toMap() }
    var backupBusy by remember { mutableStateOf(false) }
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
    var page by remember(workshopQuery) { mutableIntStateOf(0) }
    var batch by remember(query, status) { mutableStateOf<Pair<Set<String>,Boolean>?>(null) }
    val filters = listOf("全部", "已启用", "已停用", "待检查", "洛雪", "MusicFree")
    val enabled = remember(list) { list.filter { it.ready } }
    val due = remember(list,busy) {
        val now = System.currentTimeMillis()
        enabled.filter { FusionScript.needsCheck(app,it,now) }
    }
    fun sourceSearch(text:String)=text.trim().takeUnless { it in listOf("音源", "音源插件", "脚本", "js") }.orEmpty()
        .replace("落雪","洛雪").let { if(it=="lx") "洛雪" else it }
    val visible = remember(list,query,status,due,checked) {
        FusionScript.filterSources(list,sourceSearch(query),status,reports,due.mapTo(hashSetOf()) { it.key })
    }
    val lastPage = ((visible.size - 1) / 10).coerceAtLeast(0)
    val currentPage = page.coerceIn(0,lastPage)
    val enabledPositions = remember(enabled) { enabled.mapIndexed { i, s -> s.key to i }.toMap() }
    var removing by remember { mutableStateOf<FusionScript.Source?>(null) }
    var probeDialog by remember { mutableStateOf<Pair<String,TrackProbe>?>(null) }
    fun refresh() {
        alternatives.clear()
        pinned=FusionScript.preferredKey(app)
        val updated=FusionScript.orderedSources(app)
        for(item in list) if(item !in updated) probes.remove(item.key)
        list=updated
        revision++
        list.filter { it.needsKey }.forEach { source ->
            FusionScript.report(app,source)?.let { reports[source.key]=it }
        }
    }
    LaunchedEffect(app) {
        if (list.any { it.kind == "识别中" }) {
            ScriptKinds.prepare(app)
            refresh()
        }
    }
    fun report(text:String) = Toast.makeText(app,text,Toast.LENGTH_SHORT).show()
    val enabledKeys=remember(enabled) { enabled.map { it.key } }
    val density=LocalDensity.current.density
    val reorder=remember(viewport,enabledKeys,visible,currentPage,density,query,status) {
        SourceReorder(viewport,enabledKeys,visible.map { it.key },currentPage,density)
    }
    val dragging=reorder.active
    LaunchedEffect(reorder,dragging) { if(dragging!=null)reorder.follow(dragging) }
    var reveal by remember { mutableStateOf<Pair<String,Boolean>?>(null) }
    LaunchedEffect(reorder,reveal) {
        val request=reveal ?: return@LaunchedEffect
        try { reorder.reveal(request.first,request.second) }
        finally { if(reveal==request)reveal=null }
    }
    fun moveSource(key:String,destination:Int,fromMenu:Boolean) {
        val to=enabledKeys.getOrNull(destination) ?: return
        if(busy || key==to)return
        val expected=enabledKeys
        val oldPage=currentPage
        if(!fromMenu)page=visible.indexOfFirst { it.key==to }.coerceAtLeast(0)/10
        busy=true
        scope.launch {
            try {
                val changed=withContext(Dispatchers.IO) { MusicSourceController.get(app).reorderById(key,to,expected) }
                refresh()
                if(!changed) {
                    page=oldPage
                    report("音源列表已变化，请重新选择位置")
                    return@launch
                }
                if(fromMenu) {
                    selected="";sourceQuery="";status=1
                    val search=sourceSearch(workshopQuery)
                    val shown=FusionScript.filterSources(list,search,1,reports,emptySet())
                    page=shown.indexOfFirst { it.key==key }.takeIf { it>=0 }?.div(10) ?: (destination/10)
                } else {
                    page=list.filter { status==0 || it.ready }.indexOfFirst { it.key==key }.coerceAtLeast(0)/10
                }
                reveal=key to fromMenu
            } catch(e:CancellationException){throw e}
            catch(_:Exception){page=oldPage;report("调整顺序失败")}
            finally {busy=false}
        }
    }
    val saveBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            backupBusy = true
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val data = FusionScript.exportSourceBackup(app)
                    app.contentResolver.openOutputStream(uri, "w")?.use { it.write(data.toString().toByteArray(Charsets.UTF_8)) }
                        ?: error("无法写入备份文件")
                }.isSuccess
            }
            backupBusy = false
            report(if (ok) "已导出 CyShine 音源备份" else "导出音源备份失败")
        }
    }
    val restoreBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            backupBusy = true
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val text = app.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                        ?: error("无法读取备份文件")
                    FusionScript.restoreSourceBackup(app, JSONObject(text))
                }
            }
            backupBusy = false
            if (outcome.isSuccess) { refresh(); report("已恢复 CyShine 音源备份") }
            else report("恢复失败：" + (outcome.exceptionOrNull()?.message?.take(60) ?: "备份文件无效"))
        }
    }
    fun recordProbe(source:FusionScript.Source, songKey:String, result:TrackProbe) {
        probes[source.key]=songKey to result
        val state=when(result.state){ProbeState.PASSED->"通过";ProbeState.ALTERNATIVE->"备选";ProbeState.FAILED->"失败";ProbeState.UNSUPPORTED->"平台不符";ProbeState.SKIPPED->"跳过"}
        runCatching { MusicSourceLog.test(source.name.take(40)+" | "+state+" | "+result.message.take(180)) }
    }
    var importReport by remember { mutableStateOf<String?>(null) }
    importReport?.let { summary ->
        CompactActionPanel(true, { importReport=null }, "音源导入结果", showCloseButton=true) {
            Text(summary, Modifier.fillMaxWidth().heightIn(max=320.dp).verticalScroll(rememberScrollState()).padding(20.dp))
        }
    }
    suspend fun importAll(count:Int, skipped:Int=0, install:suspend (Int)->FusionScript.ImportResult) = withContext(Dispatchers.IO) {
        var enabled = 0
        var duplicate = 0
        var failed = 0
        val inactive = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val batch = MusicSourceLog.nextId()
        repeat(count) { index ->
            ensureActive()
            val ref = "batch=$batch item=" + (index+1)
            MusicSourceLog.store("$ref start")
            try {
                val item = install(index)
                when {
                    item.duplicate -> duplicate++
                    item.enabled -> enabled++
                    else -> inactive.add("第 " + (index+1) + " 项已保存未启用 · " + item.reason.orEmpty())
                }
                MusicSourceLog.store("$ref end enabled=" + item.enabled + " duplicate=" + item.duplicate)
            } catch (e:CancellationException) { throw e }
            catch (e:Exception) {
                failed++
                errors.add("第 " + (index+1) + " 项导入失败 · " + diagnosticDetail(e.message).take(100).ifBlank { "请检查脚本格式" })
                MusicSourceLog.store("$ref failed " + MusicSourceLog.failure(e))
            }
        }
        val summary = "已启用 $enabled · 已保存未启用 " + inactive.size + " · 重复 $duplicate · 导入失败 $failed" +
            if (skipped>0) " · 未解析 $skipped" else ""
        MusicSourceLog.store("batch=$batch $summary")
        (listOf(summary)+inactive+errors).joinToString("\n")
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
        if (files.isNotEmpty()) scope.launch {
            busy=true
            try {
                val before = list.mapTo(hashSetOf()) { it.key }
                val result = importAll(files.size) { FusionScript.install(app, files[it]) }
                refresh()
                importReport = result
                list.firstOrNull { it.wanTemplate && it.key !in before && it.needsKey }?.let { keyEditor = it }
            } finally { busy=false }
        }
    }
    fun loadNetwork(raw: String) {
        if (busy || networkBusy) return
        val parts = SourceNetwork.splitInput(raw)
        if (parts.isEmpty()) { report("请输入链接"); return }
        if (parts.none { SourceNetwork.normalizeUrl(it) != null }) { report("链接格式或域名不受支持"); return }
        networkBusy = true
        networkError = null
        networkEntries = null
        networkFailures = emptyList()
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { SourceNetwork.fetch(app, raw.trim(), true) }
                networkEntries = result.entries
                networkFailures = result.failures
                networkPicker = false
                networkUrl = ""
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val msg = e.message?.take(180)?.takeIf { it.isNotBlank() } ?: "网络安装失败"
                networkPicker=false
                networkError=msg
            } finally { networkBusy = false }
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
    if (networkPicker) AuraInputSheet(true, "通过网络安装脚本/插件", { if (!networkBusy) networkPicker = false }, {
            if (!networkBusy) {
                val u = networkUrl.trim()
                if (u.isBlank()) report("请输入链接") else loadNetwork(u)
            }
        }, summary = "支持 LX、MusicFree、局域网直链、订阅和批量链接。请确认链接来自可信来源。",
            confirmEnabled = !networkBusy, confirmLabel = if (networkBusy) "解析中…" else "解析链接", dismissEnabled = !networkBusy) {
            MochiFormField(
                value = networkUrl, onValueChange = { if (it.length <= 8192) networkUrl = it },
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                label = "订阅 / 脚本链接（可粘贴多条）", enabled = !networkBusy, singleLine = true
            )
        }
    networkError?.let { err ->
        CompactActionPanel(true, { networkError = null }, "网络安装失败") {
            Preference("无法安装", err.take(300), false) {}
            Preference("关闭", enabled = true) { networkError = null }
        }
    }
    networkEntries?.let { entries ->
        if (entries.isNotEmpty()) {
            val failures = networkFailures
            AuraInputSheet(true, "发现 ${entries.size} 个脚本/插件", { if (!busy && !networkBusy) networkEntries = null }, {
                if (!busy && !networkBusy) {
                    val items = entries
                    val skipped = failures.size
                    networkEntries = null
                    busy = true
                    scope.launch {
                        try {
                            val before = list.mapTo(hashSetOf()) { it.key }
                            val result = importAll(items.size, skipped) { index ->
                                val entry = items[index]
                                FusionScript.installCode(app, entry.code, entry.name, origin = entry.url)
                            }
                            refresh()
                            list.firstOrNull { it.wanTemplate && it.key !in before && it.needsKey }?.let { keyEditor = it }
                            importReport = result
                        } finally { busy = false }
                    }
                }
            }, summary = "导入后会尝试自动启用，可发送歌曲信息和自带请求头，明文 HTTP 流量可能被查看或篡改。请确认下列脚本均可信且有权使用。",
                confirmEnabled = !busy && !networkBusy, confirmLabel = "确认风险并导入全部", dismissEnabled = !busy && !networkBusy) {
                if (failures.isNotEmpty()) {
                    Text("有 ${failures.size} 个条目未解析：${failures.first().take(120)}", Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
                }
                Column(Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                    entries.forEach { e ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Text(e.name)
                            Text("${e.kind} · ${e.url.substringBefore('?').take(96)}")
                        }
                    }
                }
            }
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
        Preference("仅导入可信且有权使用的脚本","导入后自动启用，允许 HTTP 和脚本自带请求头。脚本可向服务端发送歌曲信息，明文通信可能被查看或篡改。",false){}
        Preference("确认风险并选择本地脚本","LX / MusicFree · 可多选",!busy){importNotice=false;pick.launch(arrayOf("*/*"))}
    }
    SourceOverview(model,list,revision,busy,{ source ->
        if(source.wanTemplate && source.needsKey) keyEditor=source
        else {
            folded=false
            sourceQuery=""
            status=0
            page=list.indexOf(source).coerceAtLeast(0)/10
            selected=source.key
        }
    },::refresh)
    Group("播放偏好") {
        SourcePlaybackOptions(model,busy)
        var match by remember { mutableStateOf(prefs.getBoolean("match",true)) }
        var policy by remember { mutableStateOf(RoutePolicy.get(app)) }
        var choosePolicy by remember { mutableStateOf(false) }
        Preference("匹配与高级设置",
            if(match)"同曲匹配已开启" else "同曲匹配已关闭",!busy){showRoutes=!showRoutes}
        SettingsHighlightItem("show_playback_hints") {
            SwitchPreference("播放提示", "关闭后不再弹出匹配、音质、试听、跳过和播放失败等提示。需要确认的操作仍会询问。",
                model.settings.value.showPlaybackHints, !busy) { enabled ->
                model.updateSettings { it.copy(showPlaybackHints = enabled) }
            }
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
            Preference("下载仍需单独选择","关闭跨平台匹配后，仍可使用当前平台已启用的音源。下载需单独选择。",false){}
        }
        if(showRoutes) CompactActionPanel(true,{showRoutes=false},"播放设置",showCloseButton=true) {
        SwitchPreference("跨平台同曲匹配","允许按同版录音匹配歌曲及歌词，可能向启用的音源和平台发送曲名、歌手和歌曲标识。",match,!busy) {
            match=it;prefs.edit().putBoolean("match",it).apply()
        }
        Preference("调度策略 · "+policy.label,policy.detail,!busy){showRoutes=false;choosePolicy=true}
        SwitchPreference("切换音源前询问","手动选取当前来源不支持的音质时，先询问是否使用已启用的音源。",
            model.settings.value.askSourceQuality,!busy) { enabled ->
            model.updateSettings { it.copy(askSourceQuality = enabled) }
        }
        }
    }
    Spacer(Modifier.height(12.dp))
    Group("音源管理 · ${enabled.size}/${list.size} 已启用") {
        LxImportButton(model,!busy)
        Preference("导入本地脚本","LX / MusicFree",!busy){importNotice=true}
        Preference("通过网络安装","LX / MusicFree · 支持局域网、直链、订阅和插件列表",!busy && !networkBusy){networkUrl=""; networkError=null; networkFailures=emptyList(); networkPicker=true}
        if(list.isNotEmpty()) Preference("更新、备份与批量管理",
            if(scan!=null)"正在检查 · 已处理 $checked" else "健康检查、歌曲实测、启用与停用",!busy){showTools=!showTools}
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
            if(showTools) CompactActionPanel(true,{showTools=false},"音源管理",showCloseButton=true) {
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
                                  catch(e:Exception){TrackProbe(ProbeState.FAILED,"测试未完成："+e.javaClass.simpleName)}
                                ensureActive()
                                if(model.current?.key!=song.key || !model.cloudEnabled)break
                                recordProbe(source,song.key,msg)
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
            Preference("备份音源配置", "导出音源索引与全部脚本（JSON），以便换机或恢复", !backupBusy) {
                runCatching { saveBackup.launch("听川音源备份-" + System.currentTimeMillis() + ".json") }
                    .onFailure { report("系统文件选择器不可用") }
            }
            Preference("恢复音源配置", "校验脚本能力后原子替换", !backupBusy) {
                runCatching { restoreBackup.launch(arrayOf("application/json", "text/plain", "*/*")) }
                    .onFailure { report("系统文件选择器不可用") }
            }
            Preference("检查全部音源更新", "LX 和 MusicFree · 检查新版", !busy) {
                if (busy) return@Preference
                busy = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { FusionScript.checkAllForUpdates(app) }
                        refresh()
                        val found = FusionScript.latestUpdates(app)
                        report(if (found.isEmpty()) "未检测到可用更新" else "检测到 ${found.size} 个音源更新")
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { report("检查更新失败，请稍后重试") }
                    finally { busy = false }
                }
            }
            }
            }
    }
    if(list.isNotEmpty()){
        Spacer(Modifier.height(12.dp))
        Group("我的音源") {
            Preference(if(folded) "展开音源列表" else "折叠音源列表", if(enabled.size>1)"${list.size} 个音源 · 长按排序，靠近边缘自动滚动 · 已启用 ${enabled.size}" else "${list.size} 个音源 · 可配置与更新") {
                folded=!folded
                prefs.edit().putBoolean("folded",folded).apply()
            }
            if (!folded || query.isNotBlank()) {
                Box(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp)) {
                    WorkshopSearchBar(sourceQuery, "搜索音源名称、平台、协议或音质", {
                        sourceQuery=it.take(100)
                        page=0
                        selected=""
                    }, { keyboard?.hide() })
                }
            }
        if(!folded || query.isNotBlank()) {

            GlassDropdownPreference("筛选音源 · ${visible.size} 个", filters, status, backdrop=LocalToolbarBackdrop.current) { status=it; page=0 }
            if (visible.isEmpty()) Preference("没有匹配的音源", "可按名称、协议或健康报告中的平台和音质搜索", false) {}
            if (lastPage > 0) GlassDropdownPreference("音源列表", (0..lastPage).map { "第 ${it+1} / ${lastPage+1} 页" }, currentPage,
                backdrop=LocalToolbarBackdrop.current) { page=it; selected="" }
        }
        if(!folded || query.isNotBlank()) visible.subList(reorder.first,reorder.end).forEach { item -> key(item.key) {
            val priority=enabledPositions[item.key] ?: -1
            val index=if(priority>=0)priority else list.indexOf(item)
            val expanded=selected==item.key
            val canDrag=priority>=0 && !busy && enabled.size>=2 && sourceSearch(query).isBlank() && status in 0..1 && selected.isEmpty()
            val held=dragging==item.key
            val rank=if(priority<0)index else reorder.rank(index)
            DisposableEffect(reorder,item.key) { onDispose { reorder.forget(item.key) } }
            // The pointer receiver never moves with the overlay. Its child alone is translated.
            Box(Modifier.fillMaxWidth().zIndex(if(held)2f else 0f)
                .onGloballyPositioned { reorder.measured(item.key,it) }
                .pointerInput(reorder,item.key,canDrag) {
                    if(!canDrag)return@pointerInput
                    try {
                        detectDragGesturesAfterLongPress(
                            onDragStart={ reorder.start(item.key,it.y) },
                            onDragCancel={ reorder.finish(item.key,true) },
                            onDragEnd={ reorder.finish(item.key)?.let { moveSource(item.key,it,false) } },
                        ) { change,drag ->
                            change.consume()
                            reorder.drag(item.key,drag.y)
                        }
                    } finally { reorder.finish(item.key,true) }
                }) {
                Box(Modifier.fillMaxWidth().graphicsLayer { translationY=reorder.shift(priority) }
                    .then(if(held)Modifier.background(MiuixTheme.colorScheme.surface,RoundedCornerShape(18.dp))
                        .background(MiuixTheme.colorScheme.primary.copy(alpha=.14f),RoundedCornerShape(18.dp)) else Modifier)) {
                    val summary="${if(item.wanTemplate) "洛雪" else item.kind} · ${if (item.needsKey) "待填写密钥" else if (item.enabled && item.wanTemplate) "已配置 · 启用" else if (item.enabled) "启用" else "停用"}${if(expanded)" · 隔离运行" else ""}"
                    Preference("${rank+1} · ${item.name}${if (dragging==null && item.key==pinned && item.ready && enabled.size>1) " · 主音源" else ""}",
                        if(held)"松开放到第 ${rank+1} 位 · 共 ${enabled.size} 个" else summary,!busy) {
                        if(item.wanTemplate && item.needsKey && !expanded) {
                            keyboard?.hide()
                            keyEditor=item
                        }
                        selected=if(expanded) "" else item.key
                    }
                }
            }
            if (expanded) CompactActionPanel(true,{selected=""}, item.name,showCloseButton=true) {
            if (expanded && item.ready && enabled.size>1) {
                GlassDropdownPreference("移动到指定位置",enabled.indices.map { i->"第 ${i+1} 位 · 第 ${i/10+1} 页" },
                    index,enabled=!busy,backdrop=LocalToolbarBackdrop.current) { dest ->
                    if(dest!=index) moveSource(item.key,dest,true)
                }
            }
            if (expanded) Preference("复制音源标识",item.key.take(12)+"… · 复制完整的 CyShine 音源 ID",!busy) {
                copyToClipboard(app,"听川音源 ID",item.key)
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
                if(expanded) {
                    var details by remember(item.key) { mutableStateOf(false) }
                    Preference(if(details) "收起音质详情" else "平台与音质",lines.filter { "声明播放" in it }.joinToString(" · ") { it.substringBefore(" · ") }.ifBlank { lines.firstOrNull().orEmpty() }) { details=!details }
                    if(details) lines.forEach { line -> Text(line,Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=4.dp)) }
                }
                else Preference(if(lines.size>1 && lines.first().contains("声明播放")) lines.dropLast(1).joinToString(" / ") { it.substringBefore(" · ") } else lines.first(),
                    if(lines.size>1) lines.last()+" · 展开查看" else "展开查看",!busy) { selected=item.key }
            }
            if (expanded && item.needsKey) {
                Preference("移除此音源",enabled=!busy) { removing=item }
            } else if (expanded) {
                SwitchPreference("参与自动切换","按列表顺序尝试",item.enabled,!busy) {
                    if (busy) return@SwitchPreference
                    busy = true
                    scope.launch {
                        try { withContext(Dispatchers.IO) { FusionScript.edit(app, item, enable = it) }; refresh() }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { refresh(); report("切换失败 · " + DiagnosticPrivacy.scrub(e.message ?: "请重试").take(100)) }
                        finally { busy = false }
                    }
                }
                if(enabled.size>1) SwitchPreference("优先使用", "移到已启用音源的首位，解析时最先尝试，失败后自动换源。", item.key==pinned, !busy && (item.ready || item.key==pinned)) {
                    if (busy) return@SwitchPreference
                    busy = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { if (it) FusionScript.edit(app, item, first = true) else FusionScript.clearPreferred(app) }
                            refresh()
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { report("保存优先音源失败") }
                        finally { busy = false }
                    }
                }
                val notice = updates[item]
                if (notice != null) {
                    Text("更新提示 · " + notice.log.take(200), Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp))
                    Preference("应用更新", "下载并校验名称/作者一致后原子替换脚本，失败自动回滚", !busy) {
                        if (busy) return@Preference
                        busy = true
                        scope.launch {
                            try {
                                val changed = withContext(Dispatchers.IO) { FusionScript.applyUpdate(app, notice) }
                                refresh()
                                report(if (changed) "音源已更新并通过初始化验证" else "更新脚本与当前版本一致")
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { refresh(); report("更新失败，已回滚：" + (e.message?.take(60) ?: "未知错误")) }
                            finally { busy = false }
                        }
                    }
                    Preference("忽略此更新提示", "仅关闭本次会话内的提示", !busy) { FusionScript.dismissUpdate(app, notice); refresh() }
                } else if (item.ready) {
                    Preference("检查更新", "检查插件或原安装地址", !busy) {
                        if (busy) return@Preference
                        busy = true
                        scope.launch {
                            try {
                                val found = withContext(Dispatchers.IO) { FusionScript.checkForUpdate(app, item) }
                                refresh()
                                report(if (found) "发现音源更新，已显示更新提示" else "已是最新或作者未提供更新说明")
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { report("检查更新失败：" + (e.message?.take(60) ?: "请稍后重试")) }
                            finally { busy = false }
                        }
                    }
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
                            recordProbe(item,song.key,result)
                            probeDialog=item.name to result
                            report(when {
                                result.state==ProbeState.PASSED -> "音频头已验证，非整曲测试"
                                result.state==ProbeState.ALTERNATIVE -> "仅找到备选音质："+result.message
                                else -> "未通过："+result.message
                            })
                        } catch(e:CancellationException){throw e}
                          catch(e:Exception){
                              val failed=TrackProbe(ProbeState.FAILED,"此音源测试未完成，请重试："+e.javaClass.simpleName)
                              recordProbe(item,song.key,failed); probeDialog=item.name to failed; report("未通过："+failed.message)
                          }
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
                                val options=SourceRepair.alternatives(candidates,item.key,done)
                                var summary=if(options.isEmpty()) "没有尚未测试的同平台候选" else "本次未找到可用音频头"
                                for(other in options){
                                    ensureActive()
                                    if(model.current?.key!=current.key || !model.cloudEnabled)return@launch
                                    val test=try { FusionScript.probe(app,current,other) }
                                        catch(e:CancellationException){throw e}
                                        catch(_:Exception){TrackProbe(ProbeState.FAILED,"测试未完成")}
                                    ensureActive()
                                    if(model.current?.key!=current.key || !model.cloudEnabled)return@launch
                                    recordProbe(other,current.key,test)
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
            }
        } }
        }
    }
    probeDialog?.let { (name,res) ->
        val title=when(res.state){ProbeState.PASSED->"音频头验证通过";ProbeState.ALTERNATIVE->"仅找到备选音质";ProbeState.UNSUPPORTED->"平台不符";ProbeState.SKIPPED->"已跳过";else->"测试未通过"}
        CompactActionPanel(true,{probeDialog=null},"测试结果 · $name"){
            Preference(title,res.message,false){}
            if(res.message.isNotBlank()) Preference("复制失败原因", "复制本次测试结果的完整说明", !busy) {
                runCatching { copyToClipboard(app,"听川音源测试结果",res.message) }
                report("已复制测试结果")
            }
            Preference("关闭",enabled=true){probeDialog=null}
        }
    }
    batch?.let { (keys,turnOn) ->
        val action = if(turnOn) "启用" else "停用"
        val eligible = remember(list, keys, turnOn) { batchSourceRows(list, keys, turnOn) }
        val allowed = eligible.mapTo(linkedSetOf()) { it.value.key }
        var picks by remember(keys, turnOn) { mutableStateOf(emptySet<String>()) }
        val chosen = picks.intersect(allowed)
        AuraInputSheet(true, "批量$action · ${chosen.size}/${allowed.size}", { batch = null }, {
            if (chosen.isNotEmpty() && !busy) {
                busy = true
                scope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) { FusionScript.setEnabled(app, chosen, turnOn) }
                        batch = null; selected = ""; page = 0; refresh()
                        val summary = "已$action ${result.changed} 个音源"
                        report(if (result.failures.isEmpty()) summary else
                            "$summary，${result.failures.size} 个失败\n" + result.failures.first())
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { report("批量${action}失败，请重试") }
                    finally { busy = false }
                }
            }
        }, summary = if (turnOn) "仅勾选可信脚本。运行时可能向公网发送歌曲信息。" else "只停用勾选项，保留原顺序和检查记录。",
            confirmEnabled = chosen.isNotEmpty() && !busy, confirmLabel = action, initiallyExpanded = true) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CatalogLink("全选", Modifier.weight(1f)) { picks = allowed }
                CatalogLink("反选", Modifier.weight(1f)) { picks = allowed - chosen }
                CatalogLink("清空", Modifier.weight(1f)) { picks = emptySet() }
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                items(eligible, key = { it.value.key }) { (index, item) ->
                    SwitchPreference("${index + 1} · ${item.name}", item.kind, item.key in chosen, !busy) { checked ->
                        picks = if (checked) picks + item.key else picks - item.key
                    }
                }
            }
        }
    }
    removing?.let { item -> AuraInputSheet(true,"移除 ${item.name}？",{ removing=null },{
        if (busy) return@AuraInputSheet
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { FusionScript.edit(app, item, remove = true) }
                reports.remove(item.key); probes.remove(item.key); refresh(); selected = ""
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { report("移除音源失败") }
            finally { busy = false; removing = null }
        }
    },confirmLabel="移除") {} }
}

@Composable internal fun DevicePreferences(model:AuraViewModel, open: (String) -> Unit = {}) {
    val app = model.app
    val status by produceState("正在读取系统支持信息…",app) { value = withContext(Dispatchers.IO) { originStatus(app) } }
    Group("设备与媒体通知") {
        SettingRows("DevicePreferences.设备与媒体通知") {
            field("system_island_device_entry", tr("system_island_title", "系统灵动岛")) { rowTitle ->
                Preference(rowTitle, tr("system_island_entry_summary", "管理歌词岛、通知与 OriginOS 原子随身听")) { open("system_island") }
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

@Composable private fun LxImportButton(model:AuraViewModel,enabled:Boolean){
    val scope=rememberCoroutineScope()
    var preview by remember { mutableStateOf<LxPlaylist.Preview?>(null) }
    var reading by remember { mutableStateOf(false) }
    fun message(text:String)=Toast.makeText(model.app,text,Toast.LENGTH_LONG).show()
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)scope.launch{
            reading=true
            try {
                preview=withContext(Dispatchers.IO){
                    model.app.contentResolver.openInputStream(uri)?.use { LxPlaylist.read(it) } ?: error("文件不可读")
                }
            } catch(e:CancellationException){throw e}
            catch(_:Exception){message("无法导入，请选择洛雪导出的单个或全部歌单文件")}
            finally {reading=false}
        }
    }
    Preference(if(reading)"正在读取歌单" else "导入洛雪歌单","保存到本地 · LXMC / JSON",enabled && !reading){
        picker.launch(arrayOf("*/*"))
    }
    preview?.let { parsed ->
        val lists=parsed.lists
        var selected by remember(parsed) { mutableStateOf(lists.indices.toSet()) }
        CompactActionPanel(true,{preview=null},"导入洛雪歌单",showCloseButton=true){
            Preference("新建本地歌单 · 不覆盖原有歌单","已去重 ${parsed.duplicates} 首 · 跳过不支持的平台或无效曲目 ${parsed.skipped} 首",false){}
            if(lists.size>1)Preference(if(selected.size==lists.size)"取消全选" else "全选"){
                selected=if(selected.size==lists.size) emptySet() else lists.indices.toSet()
            }
            lists.forEachIndexed { i,list ->
                SwitchPreference(list.name,"${list.songs.size} 首",i in selected,true){
                    selected=if(it)selected+i else selected-i
                }
            }
            Preference("导入选中歌单 · ${selected.size} 个",enabled=selected.isNotEmpty()){
                val chosen=lists.filterIndexed { i,_-> i in selected }
                preview=null
                scope.launch {
                    reading=true
                    try {
                        val count=withContext(Dispatchers.IO){ model.importLxLists(chosen) }
                        message("已新建 $count 个本地歌单，完全相同的歌单已跳过")
                    } finally { reading=false }
                }
            }
        }
    }
}
