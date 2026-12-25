// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import android.webkit.*
import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import btm.m.auraplayer.*
import btm.m.auraplayer.data.*
import btm.m.auraplayer.playback.*
import btm.m.auraplayer.ui.I18n
import kotlinx.coroutines.*
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Text

private val WorkshopState.themeMod get()=installed.firstOrNull{it.enabled && it.manifest.id==selectedThemePluginId}

@Composable
private fun scene(model:AuraViewModel,song:Song):JSONObject?{
    val state by model.app.workshop.state.collectAsState()
    val plugin=state.themeMod?:return null
    val landscape=LocalConfiguration.current.orientation==2
    val dark=isSystemInDarkTheme()
    val duration=model.duration.takeIf{it>0}?:song.duration
    return remember(plugin,song,duration,landscape,dark){
        val rules=JSONObject(plugin.rawJson).getJSONObject("payload").optJSONArray("scenes")
        WorkshopBundle.match(rules,when{
            song.workshopPluginId!=null->"WORKSHOP"
            song.cloud->"CLOUD"
            else->"LOCAL"
        },song.artist,duration,landscape,dark)
    }
}
@Composable
internal fun sceneConfig(model:AuraViewModel,song:Song,base:NowPlayingConfig):NowPlayingConfig{
    val a=scene(model,song)?.optJSONObject("appearance")?:return base
    return remember(base,a){
        val t=PlayerTheme.valueOf(a.optString("playerTheme",base.theme.name))
        base.copy(theme=t,
            colorThemes=if(a.has("playerColorTheme"))base.colorThemes+(t to PlayerColorTheme.valueOf(a.getString("playerColorTheme"))) else base.colorThemes,
            coverTheme=CoverTheme.valueOf(a.optString("coverTheme",base.coverTheme.name)),
            coverAnimation=CoverAnimation.valueOf(a.optString("coverAnimation",base.coverAnimation.name)),
            glowProgress=GlowProgressStyle.valueOf(a.optString("glowProgressStyle",base.glowProgress.name)),
            materialBackground=MaterialPlayerBackground.valueOf(a.optString("materialBackground",base.materialBackground.name)),
            showVolume=a.optBoolean("showVolume",base.showVolume),
            showAudioInfo=a.optBoolean("showAudioInfo",base.showAudioInfo),
            immersiveLyrics=a.optBoolean("immersiveLyrics",base.immersiveLyrics))
    }
}

@Composable
internal fun modImage(name:String,modifier:Modifier,label:String?=null):Boolean{
    val app=LocalContext.current.applicationContext as? AuraApplication?:return false
    val state by app.workshop.state.collectAsState()
    val plugin=state.themeMod?:return false
    val path="textures/$name.png"
    if(path !in plugin.resources)return false
    val bitmap by produceState<android.graphics.Bitmap?>(null,plugin,path){
        value=null
        value=withContext(Dispatchers.IO){
            app.workshop.resource(plugin,path)?.let {
                val opt=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
                android.graphics.BitmapFactory.decodeByteArray(it,0,it.size,opt)
                opt.inJustDecodeBounds=false
                val limit=if(label==null)2048 else 256
                opt.inSampleSize=1
                while(maxOf(opt.outWidth,opt.outHeight)/opt.inSampleSize>limit)opt.inSampleSize*=2
                android.graphics.BitmapFactory.decodeByteArray(it,0,it.size,opt)
            }
        }
    }
    val image=bitmap?:return false
    Image(image.asImageBitmap(),label,modifier,contentScale=if(label==null)ContentScale.Crop else ContentScale.Fit)
    return true
}

@Composable
internal fun WorkshopActions(model:AuraViewModel,song:Song){
    val list=scene(model,song)?.optJSONArray("shortcuts")
    val state by model.app.workshop.state.collectAsState()
    val panels=state.installed.filter{it.enabled && "panel/index.html" in it.resources}
    var active by remember{mutableStateOf<InstalledWorkshopPlugin?>(null)}
    if(list!=null){
        val actions=List(list.length()){i->
            val item=list.getJSONObject(i)
            val key=item.keys().next()
            key to item.getInt(key)
        }.distinct()
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())){
            actions.forEach{(key,n)->
                Text(when(key){
                    "seekSeconds"->(if(n>0)"+" else "")+"$n 秒"
                    "speedPercent"->"${n/100f} 倍速"
                    else->"$n 分钟后停止"
                },modifier=Modifier.clickable {
                    when(key){
                        "seekSeconds"->if(model.duration>0)model.seekTo((model.position+n*1000L).coerceIn(0,model.duration))
                        "speedPercent"->model.changePlaybackSpeed(n/100f,true)
                        "sleepMinutes"->model.setSleepTimer(n)
                    }
                }.padding(14.dp))
            }
        }
    }
    panels.forEach { p->
        Text("打开面板 · "+p.manifest.localizedName(I18n.language)+"（可读取当前曲目信息）",
            modifier=Modifier.fillMaxWidth().clickable{active=p}.padding(12.dp))
    }
    active?.takeIf{it in panels}?.let{p->
        Dialog(onDismissRequest={active=null}){
            Column(Modifier.fillMaxWidth().fillMaxHeight(.8f).background(androidx.compose.ui.graphics.Color.DarkGray)){
                Text("关闭面板",color=androidx.compose.ui.graphics.Color.White,modifier=Modifier.clickable{active=null}.padding(16.dp))
                Panel(model,p)
            }
        }
    }
}
private fun perform(model:AuraViewModel,u:Uri){
    if(u.scheme!="aura-mod" || u.query!=null || u.fragment!=null)return
    val arg=u.pathSegments.singleOrNull()?.toLongOrNull()
    when(u.authority){
        "toggle"->model.togglePlayback()
        "previous"->model.previous()
        "next"->model.next()
        "seek"->if(arg!=null && arg>=0 && model.duration>0)model.seekTo(arg.coerceAtMost(model.duration))
        "speed"->if(arg!=null && arg in 50L..200L)model.changePlaybackSpeed(arg/100f,true)
        "sleep"->if(arg!=null && arg in 1L..120L)model.setSleepTimer(arg.toInt())
    }
}
@Suppress("SetJavaScriptEnabled")
@Composable
private fun Panel(model:AuraViewModel,p:InstalledWorkshopPlugin){
    val ctx=LocalContext.current
    val origin=remember(p){"https://"+java.util.UUID.randomUUID()+".invalid"}
    val view=remember(p){ WebView(ctx).apply {
        settings.apply {
            allowFileAccess=false
            allowContentAccess=false
            blockNetworkLoads=true
            javaScriptEnabled=true
            domStorageEnabled=false
            cacheMode=WebSettings.LOAD_NO_CACHE
            mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically=false
        }
        setDownloadListener { _,_,_,_,_-> }
        webViewClient=object:WebViewClient(){
            override fun shouldOverrideUrlLoading(v:WebView,r:WebResourceRequest):Boolean{
                if(r.isForMainFrame && r.hasGesture() && v.hasWindowFocus() && v.url=="$origin/panel/index.html")perform(model,r.url)
                return true
            }
            override fun shouldInterceptRequest(v:WebView,r:WebResourceRequest):WebResourceResponse{
                val path=r.url.path.orEmpty().removePrefix("/")
                val data=if(r.url.toString().startsWith("$origin/panel/") && path.startsWith("panel/"))
                    model.app.workshop.resource(p,path) else null
                if(data==null)return WebResourceResponse("text/plain","UTF-8",null)
                val mime=when(path.substringAfterLast('.')){
                    "js"->"application/javascript"
                    "css"->"text/css"
                    "html"->"text/html"
                    "woff2"->"font/woff2"
                    "jpg"->"image/jpeg"
                    else->"image/"+path.substringAfterLast('.')
                }
                val policy="default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; font-src 'self'; base-uri 'none'; form-action 'none'; worker-src 'none'; frame-src 'none'"
                return WebResourceResponse(mime,"UTF-8",200,"OK",mapOf("Content-Security-Policy" to policy,"Cache-Control" to "no-store"),data.inputStream())
            }
        }
    }}
    AndroidView(factory={view},modifier=Modifier.fillMaxSize())
    DisposableEffect(view){
        view.loadUrl("$origin/panel/index.html")
        onDispose{view.stopLoading();view.destroy()}
    }
    LaunchedEffect(view){
        var last:String?=null
        var track=0
        while(isActive){
            val song=model.current
            if(song!=null && view.hasWindowFocus() && view.url=="$origin/panel/index.html"){
                if(last!=song.key){last=song.key;track++}
                val msg=JSONObject().put("type","aura.state").put("language",I18n.language).put("track",track.toString())
                    .put("title",song.title).put("artist",song.artist).put("album",song.album)
                    .put("playing",model.playing).put("speed",model.playbackSpeed.toDouble())
                    .put("position",model.position).put("duration",model.duration)
                view.postWebMessage(WebMessage(msg.toString()),Uri.parse(origin))
            }
            delay(400)
        }
    }
}
