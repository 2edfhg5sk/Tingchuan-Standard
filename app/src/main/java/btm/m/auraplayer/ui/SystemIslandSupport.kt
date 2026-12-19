// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.core.content.ContextCompat
import btm.m.auraplayer.data.DeviceProfile
import btm.m.auraplayer.playback.isMiplaySupported
import btm.m.auraplayer.playback.readMiplayCastState
import btm.m.auraplayer.playback.isMiplayCasting
import btm.m.auraplayer.playback.queryHyperFocusPermission
import btm.m.auraplayer.playback.queryHyperFocusProtocolVersion

/**
 * Vendor family that owns the system "dynamic island" surface on this device.
 * iOS ActivityKit is out of scope for the Android client.
 */
internal enum class SystemIslandVendor {
    XIAOMI,
    VIVO,
    OPPO_GROUP,
    HONOR,
    SAMSUNG,
    MEIZU,
    ANDROID,
}

internal fun systemIslandVendorFor(brand: FloatingLyricsBrand): SystemIslandVendor = when (brand) {
    FloatingLyricsBrand.XIAOMI -> SystemIslandVendor.XIAOMI
    FloatingLyricsBrand.VIVO -> SystemIslandVendor.VIVO
    FloatingLyricsBrand.OPPO_GROUP -> SystemIslandVendor.OPPO_GROUP
    FloatingLyricsBrand.HONOR -> SystemIslandVendor.HONOR
    FloatingLyricsBrand.SAMSUNG -> SystemIslandVendor.SAMSUNG
    FloatingLyricsBrand.MEIZU -> SystemIslandVendor.MEIZU
    FloatingLyricsBrand.GENERIC_ANDROID -> SystemIslandVendor.ANDROID
}

internal fun systemIslandVendorName(vendor: SystemIslandVendor): String = when (vendor) {
    SystemIslandVendor.XIAOMI -> tr("system_island_vendor_xiaomi", "小米 HyperOS 超级岛")
    SystemIslandVendor.VIVO -> tr("system_island_vendor_vivo", "vivo OriginOS 原子岛 / 原子随身听")
    SystemIslandVendor.OPPO_GROUP -> tr("system_island_vendor_oppo", "OPPO / 一加 / 真我 ColorOS 流体云")
    SystemIslandVendor.HONOR -> tr("system_island_vendor_honor", "荣耀 MagicOS 灵动胶囊")
    SystemIslandVendor.SAMSUNG -> tr("system_island_vendor_samsung", "三星 One UI Now Bar")
    SystemIslandVendor.MEIZU -> tr("system_island_vendor_meizu", "魅族 Flyme 实况通知")
    SystemIslandVendor.ANDROID -> tr("system_island_vendor_android", "Android 实时通知（Live Updates）")
}

/** Read-only capability snapshot shown on the unified system island settings page. */
internal data class SystemIslandSnapshot(
    val brand: FloatingLyricsBrand,
    val vendor: SystemIslandVendor,
    val hyperOsDetected: Boolean,
    val islandFeatureProperty: Boolean,
    val focusProtocolVersion: Int,
    val canShowFocus: Boolean?,
    val notificationsEnabled: Boolean,
    val liveUpdatesApiLevel: Boolean,
    val canPostPromoted: Boolean,
    val miplaySupported: Boolean,
    val miplayCasting: Boolean,
)

internal fun detectSystemIsland(context: Context): SystemIslandSnapshot {
    val brand = FloatingLyricsBrandAdapter.detectBrand()
    val vendor = systemIslandVendorFor(brand)
    val nm = context.getSystemService(NotificationManager::class.java)
    val notificationsEnabled = nm?.areNotificationsEnabled() == true
    val liveUpdatesApiLevel = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA
    val canPostPromoted = canPostPromotedNotifications(context)
    val hyperOsDetected = DeviceProfile.systemProperty("ro.mi.os.version.code").isNotEmpty() ||
        DeviceProfile.systemProperty("ro.miui.ui.version.name").isNotEmpty() ||
        DeviceProfile.systemProperty("persist.sys.feature.island").isNotEmpty()
    val islandFeatureProperty = DeviceProfile.systemProperty("persist.sys.feature.island").isNotEmpty()
    val focusProtocol = if (vendor == SystemIslandVendor.XIAOMI || hyperOsDetected) {
        runCatching { queryHyperFocusProtocolVersion(context) }.getOrDefault(0)
    } else {
        0
    }
    // canShowFocus is a blocking IPC on HyperOS only; keep it scoped to Xiaomi devices.
    val canShowFocus = if (vendor == SystemIslandVendor.XIAOMI || hyperOsDetected) {
        runCatching { queryHyperFocusPermission(context) }.getOrNull()
    } else {
        null
    }
    return SystemIslandSnapshot(
        brand = brand,
        vendor = vendor,
        hyperOsDetected = hyperOsDetected,
        islandFeatureProperty = islandFeatureProperty,
        focusProtocolVersion = focusProtocol,
        canShowFocus = canShowFocus,
        notificationsEnabled = notificationsEnabled,
        liveUpdatesApiLevel = liveUpdatesApiLevel,
        canPostPromoted = canPostPromoted,
        miplaySupported = isMiplaySupported(context),
        miplayCasting = isMiplayCasting(readMiplayCastState(context)),
    )
}

/** 记录灵动岛/厂商适配快照：只记录布尔/枚举/协议版本，不包含账号或页面内容。 */
internal fun systemIslandLog(context: Context, source: String, extra: String = "") {
    val s = runCatching { detectSystemIsland(context) }.getOrNull() ?: return
    val detail = buildString {
        append(source).append(" | vendor=").append(s.vendor.name)
        append(" hyper=").append(s.hyperOsDetected)
        append(" feature=").append(s.islandFeatureProperty)
        append(" focusVer=").append(s.focusProtocolVersion)
        append(" focusPerm=").append(s.canShowFocus)
        append(" notif=").append(s.notificationsEnabled)
        append(" liveApi=").append(s.liveUpdatesApiLevel)
        append(" promoted=").append(s.canPostPromoted)
        append(" miplay=").append(s.miplaySupported).append('/').append(s.miplayCasting)
        if (extra.isNotBlank()) append(" | ").append(extra)
    }
    runCatching { btm.m.auraplayer.data.AppJournal.activity("ISLAND_STATE", detail) }
}

private const val POST_PROMOTED_PERMISSION = "android.permission.POST_PROMOTED_NOTIFICATIONS"
private const val POST_PROMOTED_APPOP = "android:post_promoted_notifications"

/** Diagnostic snapshot for Live Updates permission checks (logged in settings/diagnostics). */
internal fun promotedPermissionDiagnostics(context: Context): String {
    val nm = context.getSystemService(NotificationManager::class.java)
    val api = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
        runCatching { nm?.canPostPromotedNotifications() == true }.getOrDefault(false)
    val appOps = context.getSystemService(AppOpsManager::class.java)
    val mode = runCatching {
        appOps?.unsafeCheckOpNoThrow(POST_PROMOTED_APPOP, Process.myUid(), context.packageName)
    }.getOrNull()
    val perm = ContextCompat.checkSelfPermission(context, POST_PROMOTED_PERMISSION) == PackageManager.PERMISSION_GRANTED
    val notif = nm?.areNotificationsEnabled() == true
    val promoIntent = runCatching {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
            .setData(android.net.Uri.parse("package:${context.packageName}"))
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) != null
    }.getOrDefault(false)
    val channel = runCatching { nm?.getNotificationChannel("aura.hyper_island_lyrics_v2")?.importance }.getOrNull()
    return "sdk=${Build.VERSION.SDK_INT} api=$api appop=$mode perm=$perm notif=$notif promoIntent=$promoIntent channel=$channel"
}

/**
 * Android 16 Live Updates permission detection.
 *
 * canPostPromotedNotifications() is authoritative when true. On Android 16 / QPR1 and some OEM
 * builds the system "实时通知 / Live updates" toggle is the POST_PROMOTED_NOTIFICATIONS app-op /
 * normal|appop permission while the API can still return false (feature-flag/OEM mismatch), so
 * fall back to that state instead of showing a false "not allowed".
 */
internal fun canPostPromotedNotifications(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return false
    val nm = context.getSystemService(NotificationManager::class.java) ?: return false
    if (runCatching { nm.canPostPromotedNotifications() }.getOrDefault(false)) return true
    val appOps = context.getSystemService(AppOpsManager::class.java)
    val mode = runCatching {
        appOps?.unsafeCheckOpNoThrow(POST_PROMOTED_APPOP, Process.myUid(), context.packageName)
    }.getOrNull()
    if (mode == AppOpsManager.MODE_ALLOWED) return true
    if (mode == AppOpsManager.MODE_IGNORED) return false
    val granted = ContextCompat.checkSelfPermission(context, POST_PROMOTED_PERMISSION) == PackageManager.PERMISSION_GRANTED
    return granted && nm.areNotificationsEnabled()
}

/** Reads vivo OriginOS atom companion support list without claiming the protocol is unusable. */
internal fun originAtomStatus(context: Context): String = runCatching {
    val pkg = "com.vivo.musicwidgetmix"
    val res = context.packageManager.getResourcesForApplication(pkg)
    val id = res.getIdentifier("framework_support_list", "array", pkg)
    when {
        id == 0 -> "OriginOS · 已按原子随身听协议接入（系统名单不可读，实际展示以系统为准）"
        context.packageName in res.getStringArray(id) -> "OriginOS · 已列入支持名单，原子随身听可用"
        else -> "OriginOS · 已按原子随身听协议接入（未列入系统内置名单时以系统策略为准）"
    }
}.getOrDefault("未检测到 vivo 原子岛组件，使用标准媒体通知")

internal fun openOriginAtomEditor(context: Context): Boolean {
    val intent = Intent().setClassName(
        "com.vivo.musicwidgetmix",
        "com.vivo.musicwidgetmix.activity.WidgetAppEditActivity",
    ).putExtra("key_context", "听川").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { context.startActivity(intent) }.isSuccess
}
