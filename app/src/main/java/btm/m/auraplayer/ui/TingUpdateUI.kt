package btm.m.auraplayer.ui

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
            val r=TingUpdate.checkNow(ctx) ?: return@LaunchedEffect
            if(!TingUpdate.auto(ctx)) return@LaunchedEffect
            message="已发现新版本"
            if(!NetworkTrafficPolicy.isMetered(ctx)) {
                try {
                    TingUpdate.download(ctx,r){}
                    message="安装包已下载并通过校验，安装需要系统确认"
                } catch(e:CancellationException){throw e}
                  catch(_:Exception){message="自动下载未完成，请在软件更新中重试"}
            }
            if(TingUpdate.auto(ctx))pending=r
        } catch(e:CancellationException){throw e}
          catch(_:Exception){AppJournal.record(AppEvent.UPDATE_FAILED)}
    }
    AuraConfirmationDialog(pending!=null,"听川 "+pending?.version.orEmpty(),message,"查看更新",{pending=null}){
        pending=null
        open("software_update")
    }
}

internal fun LazyListScope.tingUpdateItems() {
    item {
        val ctx=LocalContext.current
        val scope=rememberCoroutineScope()
        var auto by remember { mutableStateOf(TingUpdate.auto(ctx)) }
        var latest by remember { mutableStateOf<TingRelease?>(null) }
        var status by remember { mutableStateOf("仅检查当前版本类型，不会切换版本") }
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
            SwitchPreference("自动更新","启动时每天检查一次，非计费网络自动下载。安装需你确认。",auto) {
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
