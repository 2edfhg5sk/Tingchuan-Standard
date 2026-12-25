// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import btm.m.auraplayer.data.AppJournal
import btm.m.auraplayer.playback.CastAccess
import btm.m.auraplayer.playback.CastLan
import btm.m.auraplayer.playback.CastNetworkService
import btm.m.auraplayer.ui.FloatingLyricsBrand
import btm.m.auraplayer.ui.FloatingLyricsBrandAdapter
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.symbol.toImageVector

internal fun castBrandHint(brand:FloatingLyricsBrand)=when(brand) {
    FloatingLyricsBrand.XIAOMI -> "省电策略选「无限制」，允许后台自启动和 WLAN 联网。系统电池优化是单独一项。"
    FloatingLyricsBrand.VIVO -> "在电池设置允许听川后台运行，检查后台联网。自启动可在 i 管家 → 应用管理 → 权限管理中设置。"
    FloatingLyricsBrand.OPPO_GROUP -> "在应用耗电管理允许后台活动，在自启动管理中允许听川，检查 WLAN 联网权限。"
    FloatingLyricsBrand.HUAWEI, FloatingLyricsBrand.HONOR -> "在应用启动管理中改为手动管理，允许后台活动和自启动，并在休眠时保持网络连接。"
    FloatingLyricsBrand.SAMSUNG -> "在后台使用限制中将听川移出休眠和深度休眠列表，在应用电池设置允许后台使用。"
    FloatingLyricsBrand.MEIZU -> "在手机管家检查后台管理、自启动与联网管理，允许听川后台运行及 Wi-Fi 联网。"
    FloatingLyricsBrand.GENERIC_ANDROID -> "请在应用电池设置允许后台使用，检查省电模式和后台联网。"
}

internal class CastPermissions(private val context: Context) {
    var status by mutableStateOf(CastAccess.read(context))
        private set
    private var pending: ((CastLan) -> Unit)? = null
    var denied by mutableStateOf(false)
        private set
    internal lateinit var ask: (String) -> Unit
    internal lateinit var openDetails: () -> Unit
    internal lateinit var permanentlyDenied: (String) -> Boolean
    internal var noticeBusy by mutableStateOf(false)
    internal var awaiting by mutableStateOf(false)
        private set
    internal fun refresh() {
        status=CastAccess.read(context)
        if (status.granted) denied=false
    }
    internal fun finishRequest(granted:Boolean) {
        val task=pending
        pending=null
        awaiting=false
        refresh()
        denied=!granted || !status.granted
        AppJournal.activity("PERMISSION","cast_lan allowed=${!denied} sdk=${Build.VERSION.SDK_INT}")
        if (denied) tell("局域网权限未开启，请允许「附近设备」或「局域网」后重试")
        else if (task!=null) run(task)
    }
    fun tell(text:String)=Toast.makeText(context,text,Toast.LENGTH_LONG).show()
    fun run(action:(CastLan)->Unit) {
        if (awaiting || noticeBusy) return
        refresh()
        val key=status.permission
        if (!status.granted && key!=null) {
            pending=action
            awaiting=true
            AppJournal.activity("PERMISSION","cast_lan request sdk=${Build.VERSION.SDK_INT}")
            runCatching { if (permanentlyDenied(key)) openDetails() else ask(key) }
                .onFailure { finishRequest(false) }
            return
        }
        val lan=status.lan
        if (lan==null) tell(status.missingNetwork) else action(lan)
    }
    fun settings(intent:Intent) {
        if (runCatching { context.startActivity(intent) }.isFailure && !FloatingLyricsBrandAdapter.details(context))
            tell("请从系统设置打开听川的应用信息")
    }
    fun notices() {
        if (noticeBusy || awaiting) return
        val key=Manifest.permission.POST_NOTIFICATIONS
        if (context.checkSelfPermission(key)!=PackageManager.PERMISSION_GRANTED && !permanentlyDenied(key)) {
            noticeBusy=true
            runCatching {ask(key)}.onFailure {noticeBusy=false; tell("请在系统设置中允许听川发送通知")}
        } else {
            val channel=status.notifications && !status.channel
            settings(Intent(if (channel) Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS else Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE,context.packageName).apply {
                    if (channel) putExtra(Settings.EXTRA_CHANNEL_ID,CastNetworkService.CHANNEL)
                })
        }
    }
}

@Composable
internal fun rememberCastPermissions():CastPermissions {
    val context=LocalContext.current
    val activity=LocalActivity.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val permissions=remember(context) { CastPermissions(context) }
    val prefs=remember(context) {context.getSharedPreferences("cast.permissions",0)}
    val launcher=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (permissions.noticeBusy) {
            permissions.noticeBusy=false
            permissions.refresh()
            AppJournal.activity("PERMISSION","cast_notifications granted=$granted")
            if (!permissions.status.notifications) permissions.tell("投放仍可使用。要查看投放状态，请在通知设置中开启。")
        } else permissions.finishRequest(granted)
    }
    val details=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        permissions.finishRequest(CastAccess.localGranted(context))
    }
    SideEffect {
        permissions.permanentlyDenied={ key -> prefs.getBoolean(key,false) && activity?.shouldShowRequestPermissionRationale(key)==false }
        permissions.ask={ key ->
            launcher.launch(key)
            prefs.edit().putBoolean(key,true).apply()
        }
        permissions.openDetails={
            details.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.fromParts("package",context.packageName,null)))
        }
    }
    LaunchedEffect(lifecycle,permissions) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while(isActive) { permissions.refresh(); delay(2500) }
        }
    }
    return permissions
}

@Composable
internal fun CastPermissionRows(permissions:CastPermissions, colors:PlayerExpressiveColors?, full:Boolean=false) {
    val status=permissions.status
    val info=MiuixIcons.Symbol.Info.toImageVector()
    if (status.permission!=null && (!status.granted || full)) {
        val name=if(Build.VERSION.SDK_INT>=37) "局域网访问" else "附近 Wi-Fi 设备"
        val hint=when {
            status.granted -> "已允许搜索和连接同一局域网内的设备"
            permissions.denied -> "点按允许「附近设备」后重试"
            else -> "搜索和连接设备需要此权限"
        }
        SheetActionRow(info,name,hint,!status.granted && !permissions.awaiting,colors) { permissions.run {} }
    } else if (Build.VERSION.SDK_INT==36 && full) {
        SheetActionRow(info,"Android 16 局域网兼容设置","仅在系统限制局域网时使用。点按检查附近 Wi-Fi 设备权限。",true,colors) {
            CastAccess.sawAccessDenial();permissions.run {}
        }
    }
    if (status.lan==null) SheetActionRow(info,"连接局域网",status.missingNetwork,true,colors) {
        permissions.settings(Intent(Settings.ACTION_WIFI_SETTINGS))
    }
    if (!status.notifications || !status.channel || full) SheetActionRow(info,"投放状态通知",when {
        !status.notifications -> "可选 · 关闭也能投放"
        !status.channel -> "「投放与蓝牙播放」通知类别已关闭，点按检查。"
        else -> "已允许 · 投放与蓝牙播放"
    },!permissions.noticeBusy,colors) { permissions.notices() }
    if (status.restrictedData) {
        val context=LocalContext.current
        SheetActionRow(info,"流量节省程序","当前网络按流量计费，后台在线取流可能受限。点按查看听川的流量使用设置。",true,colors) {
            permissions.settings(Intent(Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS,Uri.fromParts("package",context.packageName,null)))
        }
    }
}
