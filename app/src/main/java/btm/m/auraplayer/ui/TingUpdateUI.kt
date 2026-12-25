package btm.m.auraplayer.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.lazy.LazyListScope
import btm.m.auraplayer.update.*
import btm.m.auraplayer.data.*
import kotlinx.coroutines.*

@Composable
internal fun StartupTingUpdate(disabled:Boolean,open:(String)->Unit) {
    val ctx=LocalContext.current
    var pending by remember { mutableStateOf<TingRelease?>(null) }
    var message by remember { mutableStateOf("") }
    LaunchedEffect(disabled) {
        if(disabled || !TingUpdate.auto(ctx) || !TingUpdate.due(ctx))return@LaunchedEffect
        delay(4500)
        try {
            val r=TingUpdate.checkAuto(ctx) ?: return@LaunchedEffect
            if(!TingUpdate.auto(ctx)) return@LaunchedEffect
            AppJournal.activity("UPDATE", "auto_check | found ${r.version} | build ${r.build}")
            val detail=r.changes.trim().take(600)
            message=if(detail.isBlank()) "发现新版本 ${r.version}，可前往软件更新查看并安装。"
                else "发现新版本 ${r.version}\n\n$detail"
            pending=r
            if(!NetworkTrafficPolicy.isMetered(ctx)) {
                try {
                    TingUpdate.download(ctx,r){}
                    if(TingUpdate.auto(ctx) && pending?.version==r.version) {
                        message="新版本 ${r.version} 已下载并通过校验，安装需要系统确认。"
                    }
                } catch(e:CancellationException){throw e}
                  catch(_:Exception){ AppJournal.record(AppEvent.UPDATE_FAILED) }
            }
        } catch(e:CancellationException){throw e}
          catch(_:Exception){AppJournal.record(AppEvent.UPDATE_FAILED)}
    }
    val release=pending
    if(release!=null) {
        AuraConfirmationDialog(true,"发现新版本 ${release.version}",message,
            if(message.contains("已下载")) "去安装" else "查看更新",
            { pending=null }, cancelLabel="稍后") {
            pending=null
            open("software_update")
        }
    }
}

@Composable
internal fun StartupTingAnnouncements(disabled:Boolean) {
    val ctx=LocalContext.current
    var pending by remember { mutableStateOf<List<TingAnnouncement>>(emptyList()) }
    LaunchedEffect(disabled) {
        if(disabled) return@LaunchedEffect
        delay(1800)
        try {
            val items=TingAnnouncements.fetch(ctx)
            if(items.isNotEmpty()) {
                pending=items
                AppJournal.activity("ANNOUNCEMENT", "popup | ${items.size} | " + items.joinToString(",") { it.id.toString() })
            }
        } catch(e:CancellationException){ throw e }
          catch(_:Exception){ /* announcements are best-effort and must never block startup */ }
    }
    val current=pending.firstOrNull()
    LaunchedEffect(current?.id) {
        if(current!=null) runCatching { TingAnnouncements.markSeen(ctx,listOf(current.id)) }
    }
    if(current!=null) {
        val kindLabel=when(current.kind) {
            "update" -> "版本更新"; "warning" -> "重要提醒"; "event" -> "活动"; else -> "公告"
        }
        val summary=if(current.linkUrl.isNotBlank()) current.content+"\n\n点击「查看详情」在浏览器打开链接。"
            else current.content
        AuraConfirmationDialog(true,"$kindLabel · ${current.title}",summary,
            if(current.linkUrl.isNotBlank()) "查看详情" else "知道了",
            { pending=pending.drop(1) }, cancelLabel="关闭") {
            if(current.linkUrl.isNotBlank()) {
                runCatching {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(current.linkUrl))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            pending=pending.drop(1)
        }
    }
}

internal fun LazyListScope.tingUpdateItems() {
    item {
        val ctx=LocalContext.current
        val scope=rememberCoroutineScope()
        var auto by remember { mutableStateOf(TingUpdate.auto(ctx)) }
        var latest by remember { mutableStateOf<TingRelease?>(null) }
        var status by remember { mutableStateOf(if (TingUpdate.channel == "parallel") "独立签名版仅接收同签名的独签安装包" else "仅检查当前版本类型，不会切换版本") }
        var busy by remember { mutableStateOf(false) }
        var ready by remember { mutableStateOf(false) }
        fun checkVersion(){
            if(busy)return
            busy=true
            latest=null
            ready=false
            status="正在检查…"
            scope.launch {
                try {
                    latest=TingUpdate.checkNow(ctx)
                    status=latest?.let{"发现新版本 "+it.version} ?: "暂无适用于本版本的新安装包"
                    ready=false
                } catch(e:CancellationException){throw e}
                  catch(_:Exception){status="检查失败，请检查网络或发布配置后重试";AppJournal.record(AppEvent.UPDATE_FAILED)}
                finally {busy=false}
            }
        }
        LaunchedEffect(Unit){checkVersion()}
        Group("听川更新") {
            SwitchPreference("自动更新","启动时每天最多自动检查 2 次（间隔至少 6 小时），非计费网络自动下载。发现新版本弹窗提示，安装需你确认。",auto) {
                auto=it;TingUpdate.enable(ctx,it)
            }
            Preference("检查听川更新",status,!busy){checkVersion()}
            latest?.let { r->
                Preference(if(ready)"安装更新" else "下载并校验 "+r.version,
                    r.changes.ifBlank{"核对 SHA-256、包名、版本、版本类型和签名后交给系统安装"},!busy){
                    busy=true
                    scope.launch {
                        try {
                            if(ready){
                                TingUpdate.install(ctx,r)
                                status="请在系统安装界面确认"
                            }else{
                                status="正在下载…"
                                TingUpdate.download(ctx,r){pct->status="下载中 · "+pct+"%"}
                                ready=true;status="SHA-256 和安装包校验通过，请点按安装更新"
                            }
                        } catch(e:CancellationException){throw e}
                          catch(_:Exception){
                              status=if(ready)"无法启动安装，请检查安装权限或重新下载" else "下载或校验失败，已阻止安装"
                              ready=false;AppJournal.record(AppEvent.UPDATE_FAILED)
                          } finally {busy=false}
                    }
                }
            }
        }
    }
}
