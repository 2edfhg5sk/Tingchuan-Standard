// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.BasicText as CastText
import androidx.compose.ui.text.TextStyle
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.data.AppEvent
import btm.m.auraplayer.data.AppJournal
import android.app.ActivityOptions
import android.content.Context
import android.media.AudioManager
import android.view.Display
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import btm.m.auraplayer.playback.*
import btm.m.auraplayer.ui.*
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.SearchDevice
import top.yukonga.miuix.kmp.icon.symbol.VolumeUp
import top.yukonga.miuix.kmp.symbol.toImageVector

// SystemUI can accept a request on a different display. Never treat a launch as a transfer.
private fun openBluetoothSettings(context: Context, displayId: Int?): Boolean {
    val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
    if (displayId != null && displayId != Display.DEFAULT_DISPLAY) {
        if (runCatching {
                val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
                context.startActivity(intent, options.toBundle())
            }.isSuccess) return true
    }
    return runCatching { context.startActivity(intent) }.isSuccess
}

private fun showOutputSwitcher(context: Context, displayId: Int?): Boolean =
    displayId == Display.DEFAULT_DISPLAY && Build.VERSION.SDK_INT >= 34 &&
        runCatching { android.media.MediaRouter2.getInstance(context).showSystemOutputSwitcher() }
            .getOrDefault(false)

@Composable
internal fun CastPanel(model:btm.m.auraplayer.AuraViewModel,colors:PlayerExpressiveColors?, close:()->Unit){
    val context=LocalContext.current
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val audio = remember(context) { context.getSystemService(AudioManager::class.java) }
    var routed by remember { mutableStateOf<Boolean?>(null) }
    var switcherRequested by remember { mutableStateOf(false) }
    var settingsFailed by remember { mutableStateOf(false) }
    fun settings() {
        settingsFailed = !openBluetoothSettings(context, view.display?.displayId)
    }
    LaunchedEffect(audio, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                routed = audio?.let { bluetoothMediaRoute(it) }
                delay(1500)
            }
        }
    }
    val service=PlaybackService.activeInstance
    val cast=service?.casting
    val state=cast?.state?.value ?: CastState()
    val scope=rememberCoroutineScope()
    var lyrics by remember { mutableStateOf(model.playbackPreferences.bluetoothLyricsEnabled) }
    var devices by remember { mutableStateOf(emptyList<Renderer>()) }
    var video by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(0) }
    val library=cast?.library?.value
    var searching by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("搜索同一局域网内的电视或音响") }
    fun scan() {
        if(searching)return
        cast?.clearError()
        searching=true
        devices=emptyList()
        note="正在搜索…"
        scope.launch {
            try {
                devices=Dlna.discover()
                note=if(devices.isEmpty()) "未发现接收端，请连接同一 Wi-Fi 后重试" else "选择设备，按当前队列连续播放"
            } catch(e:CancellationException){ throw e }
              catch(_:Exception){ note="无法搜索，请检查网络和局域网权限" }
            finally { searching=false }
        }
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        runCatching { AppJournal.activity("PERMISSION", "NEARBY_WIFI callback granted=$granted mode=$mode") }
        if(granted) { when(mode){ 1->cast?.openScreen();2->cast?.openLibrary(video);3->service?.openLyricViewer();else->scan() } }
        else if(mode==3) {
            service?.lyricStatus?.value="未授予局域网权限，可点按重试"
            AppJournal.record(AppEvent.BT_WEB_DENIED)
        } else note="未授予局域网权限，可点此重试"
    }
    CompactActionPanel(show=true,onDismissRequest=close,title="播放设备",showCloseButton=true){
        SheetActionCard(colors) {
            val available = state.device.isEmpty() && !state.busy
            val summary = when {
                !available -> "请先结束 DLNA 投放"
                settingsFailed -> "无法打开设置，请手动连接蓝牙设备"
                routed == true -> "已选蓝牙输出 · 点按切换设备"
                routed == false -> "当前未使用蓝牙 · 点按选择设备"
                else -> "在系统中选择耳机、音响或车机"
            }
            SheetActionRow(MiuixIcons.Symbol.VolumeUp.toImageVector(), "蓝牙投放", summary, available, colors) {
                settingsFailed = false
                switcherRequested = showOutputSwitcher(context, view.display?.displayId)
                if (!switcherRequested) settings()
            }
            if (switcherRequested && available) {
                SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(), "打开蓝牙设置",
                    "未看到选择器？在这里连接设备", true, colors) { settings() }
            }
            val lyricHint = when {
                !lyrics -> "在车机或音响的标题栏显示歌词"
                routed == false -> "等待蓝牙音频连接"
                !model.playing -> "播放有歌词的歌曲时生效"
                model.lyrics.isEmpty() -> "等待当前歌曲的定时歌词"
                else -> "随标题逐行更新，需车机或音响支持动态标题"
            }
            SwitchPreference("蓝牙歌词",lyricHint,lyrics,true) {
                lyrics=it
                model.playbackPreferences.bluetoothLyricsEnabled=it
                service?.refreshBluetoothLyrics()
                if (it) model.current?.let { song -> service?.supplyBluetoothLyrics(song.key, model.lyrics) }
            }
            if (lyrics && service!=null) {
                val address=service.lyricAddress.value
                SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(),
                    if(address.isEmpty())"开启蓝牙歌词网页" else "关闭蓝牙歌词网页",
                    service.lyricStatus.value.ifBlank { "可选 · 同一可信 Wi-Fi，HTTP 明文共享歌词，音频保持原输出" },
                    address.isNotEmpty() || available,colors) {
                    if(address.isNotEmpty())service.closeLyricViewer()
                    else {
                        mode=3
                        val key="android.permission.ACCESS_LOCAL_NETWORK"
                        if(Build.VERSION.SDK_INT>=37 && context.checkSelfPermission(key)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                            permission.launch(key) else service.openLyricViewer()
                    }
                }
                if(address.isNotEmpty()) CastText(address+"\n仅一台设备 · HTTP 明文 · 空闲 2 分钟或满 1 小时关闭",
                    modifier=Modifier.padding(horizontal=12.dp,vertical=8.dp),
                    style=TextStyle(fontSize=14.sp,color=colors?.secondaryInk ?: sheetForeground()))
            }
        }
        Spacer(Modifier.height(12.dp))
        if (!state.busy && state.device.isBlank() && library == null) {
            CastText("HTTP 明文传输，仅在可信局域网开启投放或共享。",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                style = TextStyle(fontSize = 13.sp, color = colors?.secondaryInk ?: sheetForeground().copy(alpha = .78f)))
        }
        SheetActionCard(colors){
            if(library!=null && cast!=null) {
                val device=library.allowed.value
                val hint=if(device.isEmpty())"在电视的 DLNA 媒体库打开「听川 · 本曲」，然后在下方允许电视访问"
                    else "已允许 "+device+"，请在电视上重新进入本曲并控制播放"
                SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(),"关闭本曲共享",hint+" · 一小时后自动关闭",expressive=colors){cast.stop()}
                library.pending.value.forEach { ip ->
                    SheetActionRow(MiuixIcons.Symbol.VolumeUp.toImageVector(),"允许 "+ip.hostAddress,
                        "仅确认自己的电视，允许读取当前曲目",expressive=colors){cast.allowPeer(ip)}
                }
            } else if(state.device.isNotBlank()) {
                if(cast?.screenAddress?.isNotBlank()==true) {
                    CastText("在同一局域网的浏览器打开\n" + cast.screenAddress,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        style = TextStyle(fontSize = 15.sp, color = colors?.onSurface ?: sheetForeground()))
                    SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(),"复制地址",
                        "仅限首台设备",expressive=colors) {
                        val clip=android.content.ClipData.newPlainText("听川临时播放页",cast.screenAddress)
                        clip.description.extras=android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE",true) }
                        context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip)
                    }
                }
                SheetActionRow(MiuixIcons.Symbol.VolumeUp.toImageVector(),if(state.busy) "正在切换" else if(state.paused) "继续投放" else "暂停投放",
                    state.device+" · "+state.message.ifBlank { "已选中 · 队列连播" },!state.busy,colors){cast?.toggle()}
                SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(),if(cast?.screenAddress?.isNotBlank()==true)"关闭浏览器播放页" else "结束 DLNA 投放",expressive=colors){cast?.stop()}
            } else {
                SwitchPreference("电视歌词画面", "跟随正在播放界面，逐曲生成 MP4，耗时耗电。纯音频设备请关闭",video,!state.busy) { video=it }
                if(video && cast!=null) {
                    val choices=listOf(null,ScreenSize(1920,1080),ScreenSize(1024,768),ScreenSize(2560,1080),ScreenSize(1080,1920))
                    var selection by remember { mutableIntStateOf(choices.indexOf(cast.videoDisplay).coerceAtLeast(0)) }
                    GlassDropdownPreference("电视画面比例",listOf("自动 · 未报告时 16∶9","宽屏 16∶9","传统 4∶3","超宽 21∶9","竖屏 9∶16"),selection,enabled=!state.busy) {
                        selection=it
                        cast.videoDisplay=choices[it]
                    }
                }
                SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(),"DLNA 投放",if(searching) note else state.message.ifBlank{note},!searching && !state.busy,colors){
                    mode=0
                    val key="android.permission.ACCESS_LOCAL_NETWORK"
                    if(Build.VERSION.SDK_INT>=37 && context.checkSelfPermission(key)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                        permission.launch(key) else scan()
                }
                if(state.busy) SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(),"取消连接",expressive=colors){cast?.stop()}
                if(!state.busy) SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(),"浏览器播放页",
                    "前台同步播放器画面，后台保留歌词和播放控制",cast!=null && !searching,colors) {
                    mode=1
                    val key="android.permission.ACCESS_LOCAL_NETWORK"
                    if(Build.VERSION.SDK_INT>=37 && context.checkSelfPermission(key)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                        permission.launch(key) else cast?.openScreen()
                }
                if(!state.busy) SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(),"DLNA 媒体库",
                    "电视浏览本曲，手机确认",cast!=null && !searching,colors) {
                    mode=2
                    val key="android.permission.ACCESS_LOCAL_NETWORK"
                    if(Build.VERSION.SDK_INT>=37 && context.checkSelfPermission(key)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                        permission.launch(key) else cast?.openLibrary(video)
                }
                if(!state.busy) devices.forEach { device ->
                    // Keep device touch targets inside the panel even when discovery adds rows.
                    SheetActionRow(MiuixIcons.Symbol.VolumeUp.toImageVector(),device.name,device.endpoint.host+if(video)" · 视频和歌词" else " · 仅音频",cast!=null,colors){
                        cast?.start(device,video)
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }
}
