package btm.m.auraplayer.ui

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import btm.m.auraplayer.playback.*
import btm.m.auraplayer.lyrics.RecordingLyrics
import kotlinx.coroutines.*

@Composable private fun InlineChoices(title:String,items:List<String>,index:Int,onPick:(Int)->Unit){
    var open by remember { mutableStateOf(false) }
    Preference(title,items.getOrNull(index)){open=!open}
    if(open) Column(Modifier.fillMaxWidth().padding(start=14.dp)) {
        items.forEachIndexed { i,label ->
            Preference((if(i==index)"✓  " else "")+label){ open=false;onPick(i) }
        }
    }
}

internal val LocalDeskModel=staticCompositionLocalOf<AuraViewModel?> { null }
private val pages=linkedMapOf("home" to "首页","cloud" to "云端","local" to "本地")
private val widgets=linkedMapOf("player" to "正在播放","favorite" to "我的收藏","local" to "本地随机播放","downloads" to "离线音乐","lists" to "本地歌单")
private fun LayoutStudio.blocks(page:String)=values["desktop:$page"].orEmpty().split('|').filter{it in widgets}.distinct()
internal fun LayoutStudio.hasDesk(page:String)=editing || !values["desktop:$page"].isNullOrBlank()

@Composable internal fun DeskOptions(studio:LayoutStudio){
    Preference("三页小组件","首页、云端、本地分别设置"){
        studio.options=false;studio.desk="home"
    }
}
@Composable internal fun DeskPicker(studio:LayoutStudio){
    val page=studio.desk
    if(page !in pages || !studio.editing)return
    val list=studio.blocks(page)
    fun save(ids:List<String>)=studio.set("desktop:$page",ids.joinToString("|"))
    CompactActionPanel(true,{studio.desk=""},"页面小组件",showCloseButton=true){
        InlineChoices("页面",pages.values.toList(),pages.keys.indexOf(page)){
            studio.desk=pages.keys.elementAt(it)
        }
        for(id in list + widgets.keys.filterNot{it in list}){
            SwitchPreference(widgets.getValue(id),null,id in list,true){ save(if(it) list+id else list-id) }
            if(list.indexOf(id)>0) Preference("移至首位 · "+widgets.getValue(id)){save(listOf(id)+(list-id))}
        }
        Preference("完成并保存"){studio.desk="";studio.save()}
    }
}
@Composable internal fun DeskWidgets(studio:LayoutStudio,page:String){
    val m=LocalDeskModel.current ?: return
    val ids=studio.blocks(page)
    Column(Modifier.fillMaxWidth().padding(vertical=6.dp)){
        if(studio.editing) Preference("添加或调整小组件",pages[page]){studio.desk=page}
        if(ids.isNotEmpty())Group(pages.getValue(page)+" · 快捷播放"){
            for(id in ids)key(id){
                when(id){
                    "player" -> {
                        val song=m.current
                        Preference(song?.title ?: "暂无播放",song?.let { it.artist+" · "+if(m.playing)"暂停" else "继续播放" },song!=null){m.togglePlayback()}
                        if(song!=null)Preference("下一首"){m.next()}
                    }
                    "favorite" -> Preference("我的收藏","随机播放本机收藏",m.history.favorites().isNotEmpty()){
                        val tracks=m.deviceFavorites()
                        if(tracks.isNotEmpty())m.play(tracks,shuffle=true)
                    }
                    "local" -> Preference("本地随机播放","共 "+m.songs.size+" 首",m.songs.isNotEmpty()){m.play(m.songs,shuffle=true)}
                    "downloads" -> Preference("离线音乐","已下载 "+m.downloadedSongs.size+" 首",m.downloadedSongs.isNotEmpty()){m.play(m.downloadedSongs)}
                    "lists" -> {
                        var show by remember {mutableStateOf(false)}
                        Preference("本地歌单","选择歌单播放"){show=true}
                        if(show)CompactActionPanel(true,{show=false},"本地歌单",true){
                            val rows=remember {m.history.playlists()}
                            if(rows.isEmpty())Preference("暂无歌单",enabled=false){}
                            rows.forEach { row->Preference(row.name,"共 "+row.songKeys.size+" 首"){
                                val songs=m.localPlaylistTracks(row)
                                if(songs.isNotEmpty())m.play(songs)
                                show=false
                            }}
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun QuickPlayerStyle(model:AuraViewModel,close:()->Unit,more:()->Unit){
    val store=model.app.nowPlaying
    val state by store.state.collectAsState()
    val workshop=model.app.workshop
    CompactActionPanel(true,close,"播放器外观",true){
        InlineChoices("界面主题",listOf("流光","流光模糊","模糊","颜色","全屏","Material","One"),state.theme.ordinal){
            workshop.selectThemePlugin(null,restoreSnapshot=false)
            val theme=PlayerTheme.entries[it]
            store.update { old->old.copy(theme=theme,listeningScene=0) }
        }
        InlineChoices("封面样式",coverThemeLabels(),state.coverTheme.ordinal){ i->
            workshop.selectThemePlugin(null,restoreSnapshot=false)
            store.update { it.copy(coverTheme=CoverTheme.entries[i],landscapeAutoCoverflow=false) }
        }
        InlineChoices("歌词主题",lyricThemeLabels(),state.lyricTheme.ordinal){ i->
            workshop.selectLyricsPlugin(null,restoreSnapshot=false)
            store.update { it.copy(lyricTheme=LyricTheme.entries[i]) }
        }
        InlineChoices("场景动效",sceneMotionLabels(),state.sceneMotion){ i ->
            store.update { it.copy(sceneMotion=i) }
        }
        Preference("更多播放设置",enabled=true){more()}
    }
}

@Composable internal fun TagLyricLookup(model:AuraViewModel,song:Song,title:String,artist:String,apply:(String)->Unit){
    var show by remember { mutableStateOf(false) }
    Preference("搜索在线歌词",title,model.cloudEnabled){show=true}
    if(!show)return
    val platforms=model.settings.value.activePlatforms
    var filter by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf((title+" "+artist).trim()) }
    var submitted by remember { mutableStateOf(query) }
    var retry by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<Song?>(null) }
    var results by remember { mutableStateOf<List<Pair<String,Song>>>(emptyList()) }
    var status by remember { mutableStateOf("") }
    var lrc by remember { mutableStateOf("") }
    LaunchedEffect(submitted,filter,selected,retry){
        val track=selected
        lrc=""
        try {
            if(track==null){
                results=emptyList()
                status="正在搜索…"
                val targets=platforms.getOrNull(filter-1)?.let {setOf(it)} ?: platforms.toSet()
                val hits=FusionSearch.find(model,submitted,targets=targets).ifEmpty {
                    if(submitted==listOf(title,artist).joinToString(" ").trim() && submitted!=title && title.isNotBlank())FusionSearch.find(model,title,targets=targets) else emptyList()
                }
                results=hits.filter{ it.second.cloud }.sortedBy { if(song.duration>0 && it.second.duration>0) kotlin.math.abs(it.second.duration-song.duration) else Long.MAX_VALUE }
                status=if(results.isEmpty())"没有匹配结果，可只输入歌名重试" else ""
            }else{
                status="正在获取歌词…"
                val rows=withContext(Dispatchers.IO){RecordingLyrics.exact(model.app,track)}
                if(rows.isEmpty() || RecordingLyrics.placeholder(rows))status="此版本没有可用歌词"
                else {
                    lrc=rows.filter {it.text.isNotBlank()}.joinToString("\n"){ row->
                        val t=row.start.coerceAtLeast(0)
                        String.format(java.util.Locale.ROOT,"[%02d:%02d.%03d]%s",t/60000,t/1000%60,t%1000,row.text)
                    }
                    status="核对版本后填入草稿，保存标签后写入文件"
                }
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){status="读取失败，请换一个版本或平台"}
    }
    CompactActionPanel(true,{show=false},"搜索在线歌词",true){
        if(selected==null){
            MochiFormField(value=query,onValueChange={query=it.take(150)},label="歌名或歌手",singleLine=true)
            InlineChoices("平台",listOf("全部已启用平台")+platforms.map(::sourceLabel),filter){filter=it}
            Preference("搜索",enabled=query.isNotBlank()){submitted=query.trim();retry++}
            results.take(15).forEach { (_,track)->
                Preference(track.title,sourceLabel(MixRank.source(track))+" · "+track.artist+" · "+track.duration/1000+" 秒"){selected=track}
            }
        }else{
            Preference("返回搜索结果",selected?.title){selected=null}
            if(lrc.isNotBlank())Preference("使用这份歌词",lrc.lineSequence().take(5).joinToString("\n")){apply(lrc);show=false}
        }
        if(status.isNotBlank())Preference(status,enabled=false){}
    }
}
