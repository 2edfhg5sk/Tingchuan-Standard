// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.foundation.Image
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.AddFolder
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Hide
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Close1
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.*
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal object StudioOrder {
    fun normalize(stored:String?, current:List<String>):List<String>{
        val keys=current.distinct()
        if(stored.isNullOrEmpty())return keys
        val active=keys.toHashSet()
        val first=stored.split('|').distinct().filter{active.remove(it)}
        return first+keys.filter{it in active}
    }
    fun move(order:List<String>,id:String,delta:Int):List<String>{
        val from=order.indexOf(id)
        if(from<0)return order
        val to=(from+delta).coerceIn(0,order.lastIndex)
        return order.toMutableList().apply{removeAt(from);add(to,id)}
    }
    // Leave temporarily absent modules in their saved slots (offline, guest, no history).
    fun merge(previous:String?, next:List<String>):String {
        val old=previous.orEmpty().split('|').filter{it.isNotEmpty()}.distinct()
        val active=next.toSet()
        val tail=active.iterator()
        val merged=(old.mapNotNull{if(it !in active)it else if(tail.hasNext())tail.next() else null}+tail.asSequence().toList())
        if(merged.size<=128)return merged.joinToString("|")
        val keep=active+old.filterNot{it in active}.takeLast((128-next.size).coerceAtLeast(0))
        return merged.filter{it in keep}.joinToString("|")
    }
}

internal data class StudioTarget(val area:String,val id:String,val title:String,val ids:List<String>,val rename:Boolean=false,val regroup:Boolean=false,val original:String?=null,val horizontal:Boolean=false,val section:Boolean=false){
    val origin get()=if(section)id.substringBefore('/',area) else area
    val originalId get()=if(section)id.substringAfter('/') else id
}
internal val studioGroups=linkedMapOf("sources" to "曲库与来源","appearance" to "浏览与外观","audio" to "播放与声音","surface" to "设备显示","help" to "应用与帮助")
internal class LayoutStudio(context:Context) {
    private val prefs=context.getSharedPreferences("ting.layout.v1",0)
    private fun read()=prefs.all.filterKeys(CardOrder::retained).mapNotNull{(k,v)->(v as? String)?.let {k to it}}.sortedBy{it.first}.toMap()
    var values by mutableStateOf(read()); private set
    private var saved=values
    val dirty get()=values!=saved
    var editing by mutableStateOf(false); private set
    var gestureOwner:Any?=null
    var cloudAvailable by mutableStateOf(true)
    var sodaAvailable by mutableStateOf(true)
    var target by mutableStateOf<StudioTarget?>(null)
    var line by mutableStateOf<String?>(null)
    var desk by mutableStateOf("")
    var options by mutableStateOf(false)
    private val history=StudioHistory()
    var canUndo by mutableStateOf(false);private set
    var canRedo by mutableStateOf(false);private set

    private fun syncHistory(){canUndo=history.canUndo;canRedo=history.canRedo}
    private fun change(next:Map<String,String>){
        if(!editing || next==values)return
        history.remember(values)
        values=next
        syncHistory()
    }
    fun undo(){if(editing){values=history.undo(values);syncHistory()}}
    fun redo(){if(editing){values=history.redo(values);syncHistory()}}
    fun set(key:String,v:String?){
        change(if(v.isNullOrBlank())values-key else values+(key to v))
    }
    fun destinationNames():Map<String,String> {
        val sections=groups()
        return ordered("settings",sections.keys.toList()).associateWith { name("settings",it,sections.getValue(it)) }
    }
    fun nextGroupName():String {
        val used=destinationNames().values.toSet()
        return generateSequence(1){it+1}.map{if(it==1)"新分组" else "新分组 $it"}.first{it !in used}
    }
    fun restoreHidden(){change(values.filterKeys{!it.startsWith("off:")})}
    fun deleteGroup(id:String){
        if("custom:$id" !in values)return
        val next=values.filterNot{ (k,v) -> k in setOf("custom:$id","off:settings:$id","order:group.$id","name:settings:$id") ||
            (k.startsWith("group:") && v==id) }.toMutableMap()
        val order=next["order:settings"]?.split('|')?.filter{it!=id}?.joinToString("|")
        if(order.isNullOrBlank()) next.remove("order:settings") else next["order:settings"]=order
        change(next)
    }
    private fun finish(){
        desk=""
        history.clear();syncHistory()
        gestureOwner=null;editing=false;options=false;target=null;line=null
    }
    fun enter(){if(!editing)saved=values;editing=true;options=false}
    fun cancel(){values=read();finish()}
    fun reset(){change(emptyMap());target=null;line=null;options=false}
    fun save(){
        if(!editing)return
        val e=prefs.edit().clear()
        values.forEach{(k,v)->e.putString(k,v)}
        e.apply()
        finish()
    }
    fun ordered(area:String,ids:List<String>)=StudioOrder.normalize(values["order:$area"],ids)
    fun scope(area:String)=if(area.startsWith("group."))"entry" else area
    fun hidden(area:String,id:String)=values["off:"+scope(area)+":"+id]=="1"
    fun name(area:String,id:String,initial:String)=values["name:"+scope(area)+":"+id]?:initial
    fun move(t:StudioTarget,delta:Int){
        val k="order:"+t.area
        val next=StudioOrder.move(t.ids,t.id,delta)
        if (next!=t.ids) set(k,StudioOrder.merge(values[k],next))
    }
    fun group(id:String,initial:String)=values["group:$id"]?.takeIf{it in groups()} ?: initial
    fun groups()=studioGroups+values.filterKeys{it.startsWith("custom:")}.mapKeys{it.key.substringAfter(':')}
}

internal val LocalStudio=staticCompositionLocalOf<LayoutStudio?> {null}
@Composable internal fun rememberStudio():LayoutStudio {
    val app=LocalContext.current.applicationContext
    return LocalStudio.current ?: (app as? btm.m.auraplayer.AuraApplication)?.layoutStudio
        ?: remember(app){LayoutStudio(app)}
}

@Composable internal fun StudioRoot(content:@Composable ()->Unit){
    val studio=rememberStudio()
    CompositionLocalProvider(LocalStudio provides studio) {
        StudioPanelHost(studio, sheet=false, panel=false, content=content)
    }
}

@Composable internal fun StudioSetting(studio:LayoutStudio,icon:(@Composable ()->Unit)?){
    Preference(if(studio.editing)"完成定制" else "个性化定制模式",startAction=icon) {studio.options=true}
}
internal fun studioIcon(name:String):@Composable ()->Unit = {
    val icon=when(name){
        "edit"->MiuixIcons.Symbol.Edit.toImageVector()
        "ok"->MiuixIcons.Symbol.Ok.toImageVector()
        "new"->MiuixIcons.Symbol.AddFolder.toImageVector()
        "group"->MiuixIcons.Symbol.Folder.toImageVector()
        "reset"->MiuixIcons.Symbol.Refresh.toImageVector()
        "show"->MiuixIcons.Symbol.Add.toImageVector()
        "hide"->MiuixIcons.Symbol.Hide.toImageVector()
        "delete"->MiuixIcons.Symbol.Delete.toImageVector()
        "close"->MiuixIcons.Symbol.Close1.toImageVector()
        else->MiuixIcons.Symbol.ChevronForward.toImageVector()
    }
    Image(icon,null,Modifier.padding(end=10.dp).size(20.dp).graphicsLayer{
        rotationZ=when(name){"up" -> -90f;"down" -> 90f;"left"->180f;else->0f}
    },colorFilter=ColorFilter.tint(MiuixTheme.colorScheme.onSurface))
}
@Composable internal fun StudioSheets(studio:LayoutStudio){
    var reset by remember{mutableStateOf(false)}
    var entry by remember{mutableStateOf<Pair<String,String>?>(null)}
    var text by remember{mutableStateOf("")}
    var regroup by remember{mutableStateOf(false)}
    LaunchedEffect(studio.editing) {
        if (!studio.editing) { entry=null;regroup=false;reset=false }
    }
    fun rename(key:String,title:String){
        entry=key to title;text=title;studio.target=null;studio.options=false
    }
    DeskPicker(studio)
    if(studio.options)CompactActionPanel(show=true,onDismissRequest={studio.options=false},title="个性化定制模式"){
        if(!studio.editing) Preference("开始定制","长按手柄拖动，原地松开可编辑。设置栏目可整组移至其他页面，关联项随主项移动。歌曲列表保持原顺序。",startAction=studioIcon("edit")){studio.enter()}
        else {
            DeskOptions(studio)
            Preference("保存并退出","确认当前顺序、分组、名称与歌词样式",startAction=studioIcon("ok")){studio.save()}
            Preference("新建设置分组","长按设置条目后松手，选择移至其他分组",studio.groups().size<17,startAction=studioIcon("new")){
                rename("custom:g"+System.currentTimeMillis(),studio.nextGroupName())
            }
            val hidden=studio.values.keys.filter{it.startsWith("off:")}
            if(hidden.isNotEmpty())Preference("显示所有隐藏模块","共 "+hidden.size+" 项，保留顺序与自定义名称",startAction=studioIcon("show")){
                studio.restoreHidden();studio.options=false
            }
            Preference("恢复默认布局","仅清除定制模式中的改动，保存后生效",startAction=studioIcon("reset")){studio.options=false;reset=true}
            Preference("放弃本次修改",startAction=studioIcon("close")){studio.cancel()}
        }
    }
    if (reset) CompactActionPanel(show=true,onDismissRequest={reset=false},title="恢复默认布局？") {
        Preference("恢复默认布局","还原布局和逐行歌词样式，可撤销。保留账号、音乐和音源。",startAction=studioIcon("reset")){
            studio.reset();reset=false
        }
        Preference("取消",startAction=studioIcon("close")){reset=false}
    }
    studio.target?.let { t->
        val close={studio.target=null;regroup=false}
        val hidden=studio.hidden(t.origin,t.originalId)
        CompactActionPanel(show=true,onDismissRequest=close,title=if(regroup)"移动「"+t.title+"」" else t.title){
            if(regroup && t.section){
                SectionRoutes.pages.forEach{(dest,page)->
                    val route=page.first
                    val current=t.area==dest
                    val home=t.origin==dest
                    val disabled=studio.hidden("entry",route) || (dest=="settings.cloud.0" && !studio.cloudAvailable) ||
                        SectionRoutes.ownerForGroupDisabled(studio,dest) || (t.originalId=="local_disable_cloud" && dest=="settings.cloud.0")
                    val hint=when{current->"当前位置";disabled->"此页不可用";home->"原始位置";else->null}
                    Preference(studio.name("entry",route,page.second),hint,!current && !disabled,startAction=studioIcon(if(current)"ok" else "group")){
                        studio.set("place:"+SectionRoutes.token(t.origin,t.originalId),if(home)null else dest)
                        close()
                    }
                }
            }else if(regroup) {
                studio.destinationNames().forEach{(key,title)->
                    val current=t.area=="group.$key"
                    val unavailable=studio.hidden("settings",key)
                    val hint=when { current->"当前分组";unavailable->"已隐藏，请先恢复此分组";else->null }
                    Preference(title,hint,!current && !unavailable,startAction=studioIcon(if(current)"ok" else if(unavailable)"hide" else "group")){
                        studio.set("group:"+t.id,key);close()
                    }
                }
            }else{
                if(t.rename)Preference("重命名",startAction=studioIcon("edit")){rename("name:"+studio.scope(t.area)+":"+t.id,t.title)}
                if(t.rename && studio.values.containsKey("name:"+studio.scope(t.area)+":"+t.id)) {
                    Preference("恢复原名称",t.original,startAction=studioIcon("reset")){
                        studio.set("name:"+studio.scope(t.area)+":"+t.id,null)
                        close()
                    }
                }
                if(t.section)Preference("移至其他设置页","整组移动，包括开关与关联选项",startAction=studioIcon("group")){regroup=true}
                if(t.section && t.origin!=t.area)Preference("移回原页面",SectionRoutes.pages[t.origin]?.second,startAction=studioIcon("reset")){
                    studio.set("place:"+SectionRoutes.token(t.origin,t.originalId),null);close()
                }
                if(t.regroup)Preference("移至其他分组",startAction=studioIcon("group")){regroup=true}
                val i=t.ids.indexOf(t.id)
                if(i>0)Preference(if(t.horizontal)"左移" else "上移",startAction=studioIcon(if(t.horizontal)"left" else "up")){studio.move(t,-1);close()}
                if(i in 0 until t.ids.lastIndex)Preference(if(t.horizontal)"右移" else "下移",startAction=studioIcon(if(t.horizontal)"right" else "down")){studio.move(t,1);close()}
                if(t.area=="settings" && studio.values.containsKey("custom:"+t.id))Preference("删除自定义分组","下属项目会回到默认分组",startAction=studioIcon("delete")){
                    studio.deleteGroup(t.id);close()
                }
                val canHide=t.area!="player" || t.ids.any{it!=t.id && !studio.hidden(t.area,it)}
                if(!canHide && !hidden) Preference("保留最后一个播放器模块","请先恢复其他模块",false,startAction=studioIcon("hide")){}
                else if(t.area!="search" || t.id!="input")Preference(if(hidden)"恢复显示" else "从界面移除","编辑时仍可见，不删除实际内容",startAction=studioIcon(if(hidden)"show" else "hide")){
                    studio.set("off:"+studio.scope(t.origin)+":"+t.originalId,if(hidden)null else "1");close()
                }
            }
        }
    }
    entry?.let{ (key,_) ->
        val group=key.startsWith("custom:") || key.startsWith("name:settings:")
        val duplicate=group && studio.destinationNames().any{(id,title)->id!=key.substringAfterLast(':') && title.trim().equals(text.trim(),true)}
        AuraInputSheet(true,if(group)"分组名称" else "自定义名称",{entry=null},{
            if(!duplicate && text.isNotBlank()){studio.set(key,text.trim());entry=null}
        },confirmEnabled=text.isNotBlank() && !duplicate,confirmLabel="确定"){
            MochiFormField(text,{text=it.replace('\n',' ').replace('\r',' ').take(24)},Modifier.fillMaxWidth(),label=if(duplicate)"分组名称已存在" else "名称",maxLines=1)
        }
    }
    StudioLineSheet(studio)
}

@Composable internal fun StudioSettingsGroup(studio:LayoutStudio,id:String,title:String,content:@Composable ColumnScope.()->Unit) {
    if(!studio.editing) {
        Group(title,content)
        return
    }
    val style=LocalAppUiStyle.current
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(start=12.dp,end=7.dp).heightIn(min=30.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Text(title,Modifier.weight(1f),fontSize=14.sp,color=when(style){
                AppUiStyle.MATERIAL -> rememberActiveExpressiveScheme().primary
                AppUiStyle.ONE -> androidx.compose.ui.graphics.Color(rememberActiveOneUiPalette().subText)
                AppUiStyle.HYPER -> MiuixTheme.colorScheme.onSurfaceVariantSummary
            })
            DragHint(studio.hidden("settings",id),title)
        }
        when(style) {
            AppUiStyle.MATERIAL -> MaterialExpressiveSegmentedColumn(content=content)
            AppUiStyle.ONE -> OneUiCardColumn(content=content)
            AppUiStyle.HYPER -> SeamlessCard(Modifier.fillMaxWidth(),cornerRadius=26.dp,insideMargin=PaddingValues(0.dp),content=content)
        }
    }
}

@Composable internal fun StudioFrame(studio:LayoutStudio,t:StudioTarget,content:@Composable ()->Unit){
    val off=studio.hidden(t.origin,t.originalId)
    if(!studio.editing){ if(!off)content();return }
    val header=t.area=="actions" || (t.area=="local" && t.id=="song_categories")
    val nested=t.area=="settings" || header
    Box(Modifier.fillMaxWidth().directStudioDrag(studio,t)){
        Column(Modifier.fillMaxWidth().padding(end=if(nested)0.dp else 40.dp).alpha(if(off).38f else 1f)){
            if(header)Box(Modifier.fillMaxWidth().heightIn(min=40.dp).padding(start=14.dp,end=44.dp),contentAlignment=Alignment.CenterStart){
                Text(t.title,color=MiuixTheme.colorScheme.onSurfaceVariantSummary,fontSize=14.sp)
            }
            content()
        }
        val center=t.area.startsWith("fields.") || t.regroup || t.area.startsWith("actions.") || t.area=="local.categories" || t.area=="player"
        if(t.area!="settings") DragHint(off,t.title,Modifier.align(if(center)Alignment.CenterEnd else Alignment.TopEnd).padding(7.dp))
    }
}

internal class StudioBlocks {
    val entries=linkedMapOf<String,Pair<String,@Composable ()->Unit>>()
    fun part(id:String,name:String,content:@Composable ()->Unit){entries[id]=name to content}
}
@Composable internal fun StudioStack(area:String,between:@Composable (Int)->Unit={},block:StudioBlocks.()->Unit){
    val studio=rememberStudio()
    val parts=StudioBlocks().apply(block).entries
    val ids=studio.ordered(area,parts.keys.toList())
    var n=0
    ids.forEach{id->
        if(studio.editing || !studio.hidden(area,id))key(id){
            if(n>0)between(n)
            val (name,content)=parts.getValue(id)
            StudioFrame(studio,StudioTarget(area,id,name,ids),content)
            n++
        }
    }
}

private class StudioList(val host:LazyListScope,val studio:LayoutStudio,val area:String):LazyListScope by host {
    val entries=linkedMapOf<String,MutableList<LazyListScope.(List<String>)->Unit>>()
    override fun item(key:Any?,contentType:Any?,content:@Composable LazyItemScope.()->Unit){
        if(key !is String || key.length>60 || '|' in key || key in setOf("retry","loading","permission","empty","load_error","fallback","edit")){
            flush();host.item(key,contentType,content);return
        }
        val k=if(area.startsWith("settings.")) SectionRoutes.root(area,key) else key.removeSuffix("_title").removeSuffix("_content").removeSuffix("-card")
        entries.getOrPut(k){mutableListOf()}.add {ids->
            item(key,contentType) {
                val label=when(if(this@StudioList.area.startsWith("settings.")) k else k.removePrefix("qq_")){
                    "appearance_color_mode" -> "浅色与深色"
                    "appearance_theme_and_material" -> "主题与材质"
                    "appearance_bottom_navigation" -> "底部导航栏"
                    "appearance_gestures_and_display" -> "手势与显示"
                    "local_disable_cloud" -> "云端开关"
                    "local_fill" -> "歌曲信息"
                    "resume_progress" -> "播放进度"
                    "library_categories" -> "本地页顶部入口"
                    "local_devices" -> "设备与媒体通知"
                    "local_display" -> "首页展示"
                    "player_group_1", "appearance" -> "外观"
                    "player_group_2" -> "功能"
                    "player_group_3" -> "歌词"
                    "player_group_4" -> "实验性功能"
                    "cloud_home_cards" -> "首页与音乐卡片"
                    "discovery_soda" -> "汽水音乐 · 听歌模式"
                    "platform_controls" -> "启用音乐平台"
                    "cloud_general_display" -> "内容与显示"
                    "cloud_shortcuts" -> "相关设置"
                    "cloud_general_cache" -> "流量与缓存"
                    "theme_style" -> "主题"
                    "theme_colors" -> "颜色"
                    "theme_note" -> "颜色说明"
                    "audio_playback" -> "播放与解码"
                    "audio_scan" -> "扫描"
                    "audio_experimental" -> "实验性功能"
                    "artists" -> "艺术家"
                    "albums" -> "专辑"
                    "scope" -> "搜索内容与来源"
                    "local_matching" -> "本地搜索匹配"
                    "behavior" -> "交互与体验"
                    "history" -> "搜索历史"
                    "profile","welcome","identity","account","accounts","user"->"首页资料"
                    "singles","suggestions"->if(this@StudioList.area=="home.mix")"跨平台精选" else "推荐单曲"
                    "transfers"->"下载任务"
                    "downloadOrder"->"下载排序"
                    "downloadSearch"->"搜索下载"
                    "local-shortcuts"->"本地快捷入口"
                    "recent","recent_songs"->"最近播放"
                    "continue","netease_continue"->"接着听"
                    "playlists","recommend","kuwo-playlists"->"推荐歌单"
                    "library","library_card"->"我的音乐"
                    "charts"->"排行榜"
                    "shortcuts","quick_cards","daily_radar","spotlight"->"快捷卡片"
                    "song_categories"->"本地分类"
                    "downloads"->"下载管理"
                    "lyrics_source_library"->"歌词来源"
                    "lyrics_translation_interaction"->"翻译与交互"
                    "lyrics_external_display"->"外部歌词"
                    "home_profile"->"首页资料"
                    "home_motion"->"页面背景"
                    "shared_home_banner"->"通用首页横幅"
                    "discovery_layout"->"首页栏目排序"
                    "cloud_taste"->"本机推荐与排序"
                    else->"页面模块 · "+(ids.indexOf(k)+1)
                }
                val scope=this
                val section=this@StudioList.area+"."+k
                CompositionLocalProvider(LocalStudioSection provides section) {
                    val owner=this@StudioList.studio
                    if(k!=key && this@StudioList.area.startsWith("settings.")) {
                        if(owner.editing || !owner.hidden(this@StudioList.area,k))content(scope)
                    } else StudioFrame(owner,StudioTarget(this@StudioList.area,k,label,ids)){content(scope)}
                }
            }
        }
    }
    override fun items(count:Int,key:((Int)->Any)?,contentType:(Int)->Any?,itemContent:@Composable LazyItemScope.(Int)->Unit){
        flush();host.items(count,key,contentType,itemContent)
    }
    fun flush(){
        val ids=studio.ordered(area,entries.keys.toList())
        for(id in ids)if(studio.editing || !studio.hidden(area,id))entries[id]?.forEach{it(host,ids)}
        entries.clear()
    }
}
internal fun LazyListScope.studioList(studio:LayoutStudio,area:String,block:LazyListScope.()->Unit){
    val page=area.substringBefore('.')
    if((page=="home" || page=="cloud" || page=="local") && studio.hasDesk(page))
        item("desktop.$page") { DeskWidgets(studio,page) }
    val scope=StudioList(this,studio,area)
    scope.block();scope.flush()
}

