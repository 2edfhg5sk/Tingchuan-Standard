@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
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
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import btm.m.auraplayer.playback.*
import btm.m.auraplayer.ui.*
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.SearchDevice
import top.yukonga.miuix.kmp.icon.symbol.VolumeUp
import top.yukonga.miuix.kmp.icon.symbol.SoundWave
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.symbol.toImageVector
import ui.feice.mochi.list.MochiListDefaults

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

internal enum class DeviceSection(val label:String) {
    HOME("播放设备"), BLUETOOTH("蓝牙投放"), MIPLAY("小米妙播"), NETWORK("局域网投放"), POWER("息屏保护");
    fun back():DeviceSection?=if(this==HOME)null else HOME
}

internal enum class CastAspect(val label: String, val size: ScreenSize?) {
    AUTO("自动 · 未报告时 16∶9", null),
    WIDE("宽屏 16∶9", ScreenSize(1920, 1080)),
    TRADITIONAL("传统 4∶3", ScreenSize(1024, 768)),
    ULTRAWIDE("超宽 21∶9", ScreenSize(2560, 1080)),
    PORTRAIT("竖屏 9∶16", ScreenSize(1080, 1920));

    companion object {
        fun fromSize(size: ScreenSize?) = entries.firstOrNull { it.size == size } ?: AUTO
    }
}

@Composable
private fun CastOptionRow(
    title: String, colors: PlayerExpressiveColors?, subtitle: String? = null,
    checked: Boolean? = null, onClick: () -> Unit,
) {
    val ink = colors?.onSurface ?: sheetForeground()
    val secondary = colors?.secondaryInk ?: ink.copy(alpha = .68f)
    MochiSheetListRow(
        title = title, subtitle = subtitle, chevron = checked == null, checked = checked == true,
        colors = MochiListDefaults.colors(
            content = ink, secondary = secondary, accent = colors?.activeInk ?: ink,
            chevron = secondary.copy(alpha = .7f),
        ),
        onClick = onClick,
    )
}

@Composable
internal fun CastPanel(model:btm.m.auraplayer.AuraViewModel,colors:PlayerExpressiveColors?, close:()->Unit){
    val context=LocalContext.current
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var section by remember { mutableStateOf(DeviceSection.HOME) }
    val miState by model.app.miplayCastMonitor.state.collectAsState()
    var miAvailable by remember { mutableStateOf(false) }
    val audio = remember(context) { context.getSystemService(AudioManager::class.java) }
    var exempt by remember { mutableStateOf(FloatingLyricsBrandAdapter.isIgnoringBatteryOptimizations(context)) }
    var restricted by remember { mutableStateOf(false) }
    var linkState by remember { mutableStateOf(CastNetworkService.linkState) }
    val brand = remember { FloatingLyricsBrandAdapter.detectBrand() }
    val xiaomi = brand == FloatingLyricsBrand.XIAOMI
    var routed by remember { mutableStateOf<Boolean?>(null) }
    var switcherRequested by remember { mutableStateOf(false) }
    var settingsFailed by remember { mutableStateOf(false) }
    fun settings() {
        settingsFailed = !openBluetoothSettings(context, view.display?.displayId)
    }
    LaunchedEffect(audio, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            model.app.miplayCastMonitor.refresh()
            miAvailable=withContext(Dispatchers.IO) { isMiplaySupported(context) }
            exempt=FloatingLyricsBrandAdapter.isIgnoringBatteryOptimizations(context)
            restricted=context.getSystemService(android.app.ActivityManager::class.java)?.isBackgroundRestricted==true
            while (isActive) {
                linkState = CastNetworkService.linkState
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
    val castPrefs=remember(context) { context.getSharedPreferences("fusion.tools",0) }
    var audioMode by remember(castPrefs) {
        mutableStateOf(CastEncoding.entries.getOrNull(castPrefs.getInt("cast.audio.encoding", 0)) ?: CastEncoding.AUTO)
    }
    val permissions=rememberCastPermissions()
    var foundOn by remember { mutableStateOf<CastLan?>(null) }
    val library=cast?.library?.value
    var searching by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("搜索同一局域网内的电视或音响") }
    LaunchedEffect(permissions.status.lan, permissions.status.granted) {
        if (foundOn!=null && (!permissions.status.granted || foundOn!=permissions.status.lan)) {
            devices=emptyList()
            foundOn=null
            note="网络或授权已更改，请重新搜索设备"
        }
    }
    fun scan(lan:CastLan) {
        if(searching)return
        cast?.clearError()
        searching=true
        foundOn=null
        devices=emptyList()
        note="正在搜索…"
        scope.launch {
            try {
                val result=Dlna.discover(lan)
                permissions.refresh()
                val current=permissions.status
                if (current.lan!=lan || !current.granted) {
                    note="网络或授权已更改，请重新搜索设备"
                } else {
                    foundOn=lan
                    devices=result
                    note=if(result.isEmpty()) current.emptySearch else "选择设备，按当前队列连续播放"
                }
            } catch(e:CancellationException){ throw e }
              catch(e:Exception){
                val denied=e.lanDenied()
                AppJournal.activity("CAST_SCAN","error=${e.javaClass.simpleName} denied=$denied")
                if(denied) CastAccess.sawAccessDenial()
                permissions.refresh()
                note=when {
                    !permissions.status.granted -> "系统已限制局域网访问，请点按授权后重新搜索"
                    denied -> "系统拒绝局域网通信，请检查 WLAN 联网权限及 VPN 设置"
                    permissions.status.lan!=lan -> "局域网已更改，请重新连接并搜索"
                    else -> "无法发送设备搜索请求，请检查 Wi-Fi 和路由器组播设置"
                }
                if (denied && Build.VERSION.SDK_INT==36 && !permissions.status.granted && !permissions.denied &&
                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && section==DeviceSection.NETWORK) {
                    permissions.run { scan(it) }
                }
            }
            finally { searching=false }
        }
    }
    val inUse=library!=null || state.device.isNotBlank()
    // This panel has its own window. A popup hosted by the activity ends up behind it.
    var choosingOutput by remember(section, video, cast, inUse, state.busy) { mutableStateOf(false) }
    val outputTitle = if (video) "电视画面比例" else "DLNA 音频格式"
    val aspect = CastAspect.fromSize(cast?.videoDisplay)
    val dismiss: () -> Unit = {
        if (choosingOutput) choosingOutput = false
        else section.back()?.let { section = it } ?: close()
    }
    // A single dialog owns the subpanels. Keep the permission launcher, discoveries, display
    // options and pending authorizations alive when the user returns to the device list.
    CompactActionPanel(show=true,onDismissRequest=dismiss,title=if (choosingOutput) outputTitle else section.label,showCloseButton=true,
        onBack=if(section==DeviceSection.HOME)null else dismiss) {
        if (choosingOutput) {
            SheetActionCard(colors) {
                if (video && cast != null) {
                    CastAspect.entries.forEach { option ->
                        CastOptionRow(option.label, colors, checked = option == aspect) {
                            cast.videoDisplay = option.size
                            choosingOutput = false
                        }
                    }
                } else {
                    CastEncoding.entries.forEach { option ->
                        val hint = when (option) {
                            CastEncoding.AUTO -> "优先直投，必要时转为 WAV"
                            CastEncoding.ORIGINAL -> "保留原音频，需音响支持"
                            CastEncoding.WAVE -> "转为 16 位 WAV，准备更久、更耗电"
                        }
                        CastOptionRow(option.label, colors, hint, checked = option == audioMode) {
                            audioMode = option
                            castPrefs.edit().putInt("cast.audio.encoding", option.ordinal).apply()
                            choosingOutput = false
                        }
                    }
                }
            }
            return@CompactActionPanel
        }
        if((section==DeviceSection.HOME || section==DeviceSection.NETWORK) && (inUse || state.busy)) {
            SheetActionCard(colors) {
                if(library!=null) {
                    val device=library.allowed.value
                    val hint=if(device.isEmpty())"在电视的 DLNA 媒体库打开「听川 · 本曲」，然后在下方允许电视访问"
                        else "已允许 "+device+"，请在电视上重新进入本曲并控制播放"
                    SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(),"关闭本曲共享",hint+" · 播放结束后空闲 2 分钟关闭",expressive=colors){cast.stop()}
                    library.pending.value.forEach { ip ->
                        SheetActionRow(MiuixIcons.Symbol.VolumeUp.toImageVector(),"允许 "+ip.hostAddress,
                            "仅确认自己的电视，允许读取当前曲目",expressive=colors){permissions.run { cast.allowPeer(ip) }}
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
                        state.device+" · "+state.message.ifBlank { "已选中 · 队列连播" },!state.busy,colors){
                            if(state.paused)permissions.run { cast?.toggle() } else cast?.toggle()
                        }
                    SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(),if(cast?.screenAddress?.isNotBlank()==true)"关闭浏览器播放页" else "结束 DLNA 投放",expressive=colors){cast?.stop()}
                } else {
                    SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(),"取消连接",
                        state.message.ifBlank { "正在连接设备" },expressive=colors){cast?.stop()}
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        when(section) {
            DeviceSection.HOME -> {
                SheetActionCard(colors) {
                    SheetActionRow(MiuixIcons.Symbol.VolumeUp.toImageVector(),"蓝牙投放",
                        if(routed==true && !inUse) "当前输出 · 蓝牙" else "设备与车载歌词",expressive=colors) {
                        section=DeviceSection.BLUETOOTH
                    }
                    SheetActionRow(MiuixIcons.Symbol.SoundWave.toImageVector(),"小米妙播",
                        when { isMiplayCasting(miState) -> "正在妙播"; miAvailable -> "全屋播放"; else -> "未检测到服务" },
                        expressive=colors) { section=DeviceSection.MIPLAY }
                    if(!inUse && !state.busy)SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(),"局域网投放",
                        "DLNA 与浏览器",expressive=colors) { section=DeviceSection.NETWORK }
                }
                Spacer(Modifier.height(10.dp))
                SheetActionCard(colors) {
                    SheetActionRow(MiuixIcons.Symbol.Info.toImageVector(),"息屏保护",
                        when { restricted -> "后台运行受限"; exempt -> "已豁免电池优化"; else -> "后台运行设置" },
                        expressive=colors) { section=DeviceSection.POWER }
                }
            }
            DeviceSection.POWER -> SheetActionCard(colors) {
                    CastPermissionRows(permissions,colors,full=true)
                    val detail = when (linkState) {
                        "available" -> "当前 Wi-Fi 连接已申请维持"
                        "requested" -> "正在确认 Wi-Fi 连接"
                        "lost", "changed" -> "原 Wi-Fi 已断开或更换，请在同一网络重新投放"
                        "blocked" -> "系统已限制网络，请检查听川的后台联网权限"
                        "off" -> "播放 DLNA 音频时自动维持当前 Wi-Fi，暂停或结束时释放"
                        else -> "系统未接受连接请求，仍可用当前网络投放"
                    }
                    SheetActionRow(MiuixIcons.Symbol.Info.toImageVector(),"DLNA 连接保护",
                        detail+"。投放期间会增加耗电。",true,colors) {
                        FloatingLyricsBrandAdapter.details(context)
                    }
                    SheetActionRow(MiuixIcons.Symbol.VolumeUp.toImageVector(),"后台运行设置",
                        (if(restricted)"已限制后台运行" else if(exempt)"已豁免电池优化" else "尚未豁免电池优化")+
                        " · "+castBrandHint(brand),
                        true,colors) {
                        val opened=FloatingLyricsBrandAdapter.openBatteryOptimizationSettings(context)
                        AppJournal.activity("CAST_SETTINGS","opened=$opened restricted=$restricted exempt=$exempt")
                    }
                    if (brand!=FloatingLyricsBrand.GENERIC_ANDROID) SheetActionRow(MiuixIcons.Symbol.VolumeUp.toImageVector(), if(xiaomi)"小米后台权限" else "后台权限和联网管理",
                        if(xiaomi) "检查后台自启动和联网控制中的 WLAN。若系统启用了锁屏清理，请保留听川并在最近任务中锁定。" else "检查系统管家对听川的自启动、后台联网和清理限制。不同系统版本的菜单名称可能不同。", true, colors) {
                        FloatingLyricsBrandAdapter.openBrandPermissionsSettings(context)
                    }
                    if (brand!=FloatingLyricsBrand.GENERIC_ANDROID) SheetActionRow(MiuixIcons.Symbol.Info.toImageVector(), "系统电池优化",
                        if (exempt) "已豁免。仍中断时请检查上方省电策略和后台联网。" else "检查听川是否受到系统电池优化限制。",
                        true, colors) {
                        runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                            .onFailure { FloatingLyricsBrandAdapter.details(context) }
                    }
                    val product=cast?.receiverProduct
                    CastText(buildString {
                        if(product!=null)append(product.description()).append("\n")
                        append("若仍然中断，请在音箱或电视的设置或配套应用中检查固件更新和自动待机。")
                        if(product==null)append("连接 DLNA 后，这里会显示设备公开的型号和版本。")
                    },modifier=Modifier.padding(horizontal=18.dp,vertical=14.dp),
                        style=TextStyle(fontSize=13.sp,color=colors?.secondaryInk ?: sheetForeground()))
            }
            DeviceSection.MIPLAY -> SheetActionCard(colors) {
                val available=miAvailable || isMiplayCasting(miState)
                SheetActionRow(MiuixIcons.Symbol.SoundWave.toImageVector(),"妙播控制面板",
                    when { !available -> "此设备未提供妙播服务"; inUse || state.busy -> "请先结束当前投放"
                        isMiplayCasting(miState) -> "正在妙播"; else -> "选择音箱或全屋分组" },
                    available && !inUse && !state.busy, colors) {
                    if(!openMiplayPanel(context))android.widget.Toast.makeText(context,"请从控制中心打开妙播",android.widget.Toast.LENGTH_LONG).show()
                }
                CastText(if(available)"在小爱音箱应用中创建同一账号、同一 Wi-Fi 下的分组，再从妙播面板选择设备同步播放。"
                    else "小米妙播需要系统服务。也可以用蓝牙连接音箱，或在同一 Wi-Fi 下使用 DLNA。",
                    modifier=Modifier.padding(horizontal=18.dp,vertical=14.dp),
                    style=TextStyle(fontSize=14.sp,color=colors?.secondaryInk ?: sheetForeground()))
                if(!available && !inUse && !state.busy)SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(),"局域网投放",expressive=colors){
                    section=DeviceSection.NETWORK
                }
            }
            DeviceSection.BLUETOOTH -> {
            SheetActionCard(colors) {
                val available = !inUse && !state.busy
                val summary = when {
                    !available -> "请先结束当前投放"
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
                val islandConfig by model.app.hyperIslandLyrics.state.collectAsState()
                val lyricHint = when {
                    !lyrics -> "使用蓝牙歌词网页或车机标题栏同步歌词"
                    routed == false -> "等待蓝牙音频连接"
                    !model.playing -> "播放有歌词的歌曲时生效"
                    model.lyrics.isEmpty() -> "等待当前歌曲的定时歌词"
                    else -> "可打开歌词网页，车机标题显示方式见下方设置"
                }
                SwitchPreference("蓝牙歌词",lyricHint,lyrics,true) {
                    lyrics=it
                    model.playbackPreferences.bluetoothLyricsEnabled=it
                    service?.refreshBluetoothLyrics()
                    if (it) model.current?.let { song -> service?.supplyBluetoothLyrics(song.key, model.lyrics) }
                }
                if (lyrics) btm.m.auraplayer.ui.BluetoothTitlePreference(model.playbackPreferences, islandConfig)
                if (service!=null && (lyrics || service.lyricAddress.value.isNotEmpty())) {
                    val address=service.lyricAddress.value
                    SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(),
                        if(address.isEmpty())"开启蓝牙歌词网页" else "关闭蓝牙歌词网页",
                        service.lyricStatus.value.ifBlank { "可选 · 同一可信 Wi-Fi，HTTP 明文共享歌词，音频保持原输出" },
                        address.isNotEmpty() || available,colors) {
                        if(address.isNotEmpty())service.closeLyricViewer()
                        else permissions.run { service.openLyricViewer() }
                    }
                    if (permissions.denied && address.isEmpty()) CastPermissionRows(permissions,colors)
                    if(address.isNotEmpty()) CastText(address+"\n仅一台设备 · HTTP 明文 · 空闲 2 分钟后关闭",
                        modifier=Modifier.padding(horizontal=12.dp,vertical=8.dp),
                        style=TextStyle(fontSize=14.sp,color=colors?.secondaryInk ?: sheetForeground()))
                }
            }
            }
            DeviceSection.NETWORK -> if(!inUse && !state.busy) {
                CastText("仅在可信局域网使用，音频和歌词以 HTTP 明文传输。",
                    modifier=Modifier.padding(horizontal=18.dp,vertical=10.dp),
                    style=TextStyle(fontSize=13.sp,color=colors?.secondaryInk ?: sheetForeground()))
                SheetActionCard(colors) {
                        SwitchPreference("电视歌词画面", "跟随正在播放界面，逐曲生成 MP4，耗时耗电。纯音频设备请关闭",video,!state.busy) { video=it }
                        if(!video) {
                            CastOptionRow(outputTitle, colors, audioMode.label) { choosingOutput = true }
                            CastText(when(audioMode) {
                                CastEncoding.AUTO -> "优先直投。设备未明确支持苹果无损等格式时转为 WAV，会多用电量、时间和临时空间。"
                                CastEncoding.ORIGINAL -> "保留原音频。需要音响支持文件的封装和编码。"
                                CastEncoding.WAVE -> "将可解码的音频转成 16 位、44.1 或 48 kHz WAV，最多双声道。准备时间较长，会多用电量和临时空间。"
                            },modifier=Modifier.padding(horizontal=18.dp,vertical=8.dp),
                                style=TextStyle(fontSize=13.sp,color=colors?.secondaryInk ?: sheetForeground()))
                        }
                        if(video && cast!=null) {
                            CastOptionRow(outputTitle, colors, aspect.label) { choosingOutput = true }
                        }
                        val failure=CastNetworkService.startFailure ?: state.message.takeIf { it.isNotBlank() }
                            ?: note.takeIf { it.startsWith("未发现") || it.startsWith("系统") || it.startsWith("无法") }
                        SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(),"DLNA 投放",if(searching || failure==null) note else "点按重新搜索",cast!=null && !searching && !state.busy,colors){
                            permissions.run(::scan)
                        }
                        SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(),"浏览器播放页",
                            "前台同步播放器画面，后台保留歌词和播放控制",cast!=null && !searching,colors) {
                            permissions.run { cast?.openScreen() }
                        }
                        SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(),"DLNA 媒体库",
                            "电视浏览本曲，手机确认",cast!=null && !searching,colors) {
                            permissions.run { cast?.openLibrary(video) }
                        }
                        devices.forEach { device ->
                            // Keep device touch targets inside the panel even when discovery adds rows.
                            val product=listOfNotNull(device.product.model ?: device.product.number,device.endpoint.host).joinToString(" · ")
                            SheetActionRow(MiuixIcons.Symbol.VolumeUp.toImageVector(),device.name,product+if(video)" · 视频和歌词" else " · 仅音频",cast!=null,colors){
                                permissions.run { lan ->
                                    if (foundOn==lan && device in devices) cast?.start(device,video)
                                    else { note="网络已更改，请重新搜索设备"; devices=emptyList() }
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                        if (!searching && !failure.isNullOrBlank()) {
                            CastText(failure,modifier=Modifier.padding(horizontal=18.dp,vertical=8.dp),
                                style=TextStyle(fontSize=13.sp,color=colors?.secondaryInk ?: sheetForeground()))
                        }
                        CastPermissionRows(permissions,colors)
                        SheetActionRow(MiuixIcons.Symbol.Info.toImageVector(),"息屏保护", "检查投放服务、后台联网与电池限制",true,colors) { section=DeviceSection.POWER }
                }
            } else Unit
        }
    }
}
