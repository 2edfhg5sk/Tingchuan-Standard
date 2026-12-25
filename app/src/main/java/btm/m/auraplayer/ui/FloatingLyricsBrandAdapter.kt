// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import btm.m.auraplayer.data.DeviceProfile
import java.util.Locale

enum class FloatingLyricsBrand {
    XIAOMI,
    OPPO_GROUP,
    VIVO,
    SAMSUNG,
    HONOR,
    HUAWEI,
    MEIZU,
    GENERIC_ANDROID,
}

/**
 * Mainstream Android OEM/ROM compatibility helper for SYSTEM_ALERT_WINDOW floating lyrics
 * (Xiaomi HyperOS, OPPO/OnePlus/Realme ColorOS/OxygenOS, vivo/iQOO OriginOS,
 * Samsung OneUI, Honor MagicOS, Meizu Flyme, Pixel/Motorola/Nothing/AOSP and Android-compatible Huawei phones).
 */
object FloatingLyricsBrandAdapter {

    fun detectBrand(): FloatingLyricsBrand {
        val manufacturer = Build.MANUFACTURER.orEmpty().lowercase(Locale.US)
        val brand = Build.BRAND.orEmpty().lowercase(Locale.US)
        val combined = "$manufacturer $brand"
        return when {
            DeviceProfile.isHyperOs || listOf("xiaomi","redmi","poco").any(combined::contains) -> FloatingLyricsBrand.XIAOMI

            combined.contains("oppo") ||
                combined.contains("oneplus") ||
                combined.contains("realme") ||
                DeviceProfile.systemProperty("ro.build.version.oplusrom").isNotEmpty() -> FloatingLyricsBrand.OPPO_GROUP

            combined.contains("vivo") ||
                combined.contains("iqoo") ||
                DeviceProfile.systemProperty("ro.vivo.os.version").isNotEmpty() -> FloatingLyricsBrand.VIVO

            combined.contains("samsung") -> FloatingLyricsBrand.SAMSUNG

            combined.contains("honor") -> FloatingLyricsBrand.HONOR

            combined.contains("huawei") -> FloatingLyricsBrand.HUAWEI

            combined.contains("meizu") -> FloatingLyricsBrand.MEIZU

            else -> FloatingLyricsBrand.GENERIC_ANDROID
        }
    }

    fun canDrawOverlays(context: Context): Boolean {
        if (!runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)) return false
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return true
        val mode = runCatching {
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                Process.myUid(),
                context.packageName,
            )
        }.getOrDefault(AppOpsManager.MODE_ALLOWED)
        return mode == AppOpsManager.MODE_ALLOWED || mode == AppOpsManager.MODE_DEFAULT
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return false
        return runCatching { pm.isIgnoringBatteryOptimizations(context.packageName) }.getOrDefault(false)
    }

    /**
     * Some OEMs (notably OriginOS i-Manager and ColorOS SafeCenter) warn or clip overlays
     * that cross system bar/cutout bounds with FLAG_LAYOUT_NO_LIMITS. Keep overlays inside
     * inset-adjusted safe bounds on all brands while respecting cutout margins.
     */
    fun useStrictInsetBounds(brand: FloatingLyricsBrand = detectBrand()): Boolean =
        brand == FloatingLyricsBrand.VIVO ||
            brand == FloatingLyricsBrand.OPPO_GROUP ||
            brand == FloatingLyricsBrand.SAMSUNG

    /**
     * Android 12+ enforces untrusted-touch occlusion opacity checks for FLAG_NOT_TOUCHABLE
     * overlay windows. Keeping locked window alpha slightly below 1.0 (while keeping text
     * crisp) and tight window bounds prevents pass-through touch blocking across OEM ROMs.
     */
    internal fun passThroughAlpha(context:Context):Float = runCatching {
        context.getSystemService(android.hardware.input.InputManager::class.java)?.maximumObscuringOpacityForTouch ?: .8f
    }.getOrDefault(.8f).coerceIn(0f,.78f)

    fun brandDisplayName(brand: FloatingLyricsBrand = detectBrand()): String = when (brand) {
        FloatingLyricsBrand.XIAOMI -> tr("floating_lyrics_brand_xiaomi", "小米澎湃 OS")
        FloatingLyricsBrand.OPPO_GROUP -> tr("floating_lyrics_brand_oppo", "OPPO / 一加 / 真我（ColorOS）")
        FloatingLyricsBrand.VIVO -> tr("floating_lyrics_brand_vivo", "vivo / iQOO（OriginOS）")
        FloatingLyricsBrand.SAMSUNG -> tr("floating_lyrics_brand_samsung", "三星（One UI）")
        FloatingLyricsBrand.HONOR -> tr("floating_lyrics_brand_honor", "荣耀（MagicOS）")
        FloatingLyricsBrand.HUAWEI -> "华为（Android 兼容机型）"
        FloatingLyricsBrand.MEIZU -> tr("floating_lyrics_brand_meizu", "魅族（Flyme）")
        FloatingLyricsBrand.GENERIC_ANDROID -> tr("floating_lyrics_brand_generic", "标准 Android（AOSP / Pixel）")
    }

    fun brandPermissionGuide(brand: FloatingLyricsBrand = detectBrand()): String = when (brand) {
        FloatingLyricsBrand.XIAOMI -> tr(
            "floating_lyrics_guide_xiaomi",
            "在应用信息 → 其他权限中开启「显示悬浮窗」。若双击无法回听川，请再检查「后台弹出界面」。",
        )
        FloatingLyricsBrand.OPPO_GROUP -> tr(
            "floating_lyrics_guide_oppo",
            "在应用管理中允许听川使用「悬浮窗」或「显示在其他应用上层」。若双击无法回听川，请检查后台弹出选项。",
        )
        FloatingLyricsBrand.VIVO -> tr(
            "floating_lyrics_guide_vivo",
            "在设置或 i 管家 → 应用权限中允许听川使用「悬浮窗」。若双击无法回听川，请再核对「后台弹出界面」。",
        )
        FloatingLyricsBrand.SAMSUNG -> tr(
            "floating_lyrics_guide_samsung",
            "在应用程序 → 听川中开启「出现在其他应用顶部」。播放中断时再检查休眠和深度休眠列表。",
        )
        FloatingLyricsBrand.HUAWEI -> "在应用管理中检查听川的悬浮窗。后台中断时，可在应用启动管理中核对允许后台活动。"
        FloatingLyricsBrand.HONOR -> tr(
            "floating_lyrics_guide_honor",
            "在权限管理中允许「悬浮窗」，若播放中断可再检查应用启动管理中的后台活动。",
        )
        FloatingLyricsBrand.MEIZU -> tr(
            "floating_lyrics_guide_meizu",
            "在应用信息或手机管家中允许「悬浮窗」，若播放中断可检查后台运行限制。",
        )
        FloatingLyricsBrand.GENERIC_ANDROID -> tr(
            "floating_lyrics_guide_generic",
            "在特殊应用权限中开启「显示在其他应用上层」。如有多个听川，请核对安装版本。",
        )
    }

    fun openOverlayPermissionSettings(context: Context): Boolean {
        val pkg = context.packageName
        val candidates = buildList {
            // Some devices open the full app list even when the package URI is supplied.
            add(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$pkg"),
                ),
            )
            when (detectBrand()) {
                FloatingLyricsBrand.XIAOMI -> {
                    add(
                        Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                            setClassName(
                                "com.miui.securitycenter",
                                "com.miui.permcenter.permissions.PermissionsEditorActivity",
                            )
                            putExtra("extra_pkgname", pkg)
                        },
                    )
                }
                FloatingLyricsBrand.VIVO -> {
                    add(
                        Intent().apply {
                            component = ComponentName(
                                "com.vivo.permissionmanager",
                                "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity",
                            )
                            putExtra("packagename", pkg)
                        },
                    )
                }
                FloatingLyricsBrand.OPPO_GROUP -> {
                    add(
                        Intent().apply {
                            component = ComponentName(
                                "com.oplus.safecenter",
                                "com.oplus.safecenter.sysfloatwindow.FloatWindowListActivity",
                            )
                            putExtra("packageName", pkg)
                        },
                    )
                    add(
                        Intent().apply {
                            component = ComponentName(
                                "com.coloros.safecenter",
                                "com.coloros.safecenter.sysfloatwindow.FloatWindowListActivity",
                            )
                            putExtra("packageName", pkg)
                        },
                    )
                }
                FloatingLyricsBrand.MEIZU -> {
                    add(
                        Intent("com.meizu.safe.security.SHOW_APPSEC").apply {
                            putExtra("packageName", pkg)
                        },
                    )
                }
                else -> Unit
            }
            add(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$pkg"),
                ),
            )
        }
        return launchFirstResolvable(context, candidates)
    }

    fun openBrandPermissionsSettings(context: Context): Boolean {
        val pkg = context.packageName
        val candidates = buildList {
            when (detectBrand()) {
                FloatingLyricsBrand.XIAOMI -> {
                    add(
                        Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                            setClassName(
                                "com.miui.securitycenter",
                                "com.miui.permcenter.permissions.PermissionsEditorActivity",
                            )
                            putExtra("extra_pkgname", pkg)
                        },
                    )
                }
                FloatingLyricsBrand.VIVO -> {
                    add(
                        Intent().apply {
                            component = ComponentName(
                                "com.vivo.permissionmanager",
                                "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity",
                            )
                            putExtra("packagename", pkg)
                        },
                    )
                }
                FloatingLyricsBrand.OPPO_GROUP -> {
                    add(
                        Intent().apply {
                            component = ComponentName(
                                "com.oplus.securitypermission",
                                "com.oplus.securitypermission.permission.PermissionGroupsActivity",
                            )
                            putExtra("packageName", pkg)
                        },
                    )
                }
                else -> Unit
            }
            add(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$pkg"),
                ),
            )
        }
        return launchFirstResolvable(context, candidates)
    }

    fun openBatteryOptimizationSettings(context: Context): Boolean {
        val pkg = context.packageName
        val candidates = buildList {
            when (detectBrand()) {
                FloatingLyricsBrand.XIAOMI -> {
                    add(
                        Intent().apply {
                            component = ComponentName(
                                "com.miui.powerkeeper",
                                "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
                            )
                            putExtra("package_name", pkg)
                            putExtra("package_label", context.applicationInfo.loadLabel(context.packageManager).toString())
                        },
                    )
                }
                else -> Unit
            }
            add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            add(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$pkg"),
                ),
            )
        }
        return launchFirstResolvable(context, candidates)
    }

    private fun appInfo(context:Context) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.parse("package:${context.packageName}"))
    internal fun details(context:Context) = launchFirstResolvable(context,listOf(appInfo(context)))
    internal fun notifications(context:Context,entry:Boolean):Boolean {
        val pkg=context.packageName
        val channel=runCatching { context.getSystemService(android.app.NotificationManager::class.java)?.getNotificationChannel(LOCK_ENTRY_CHANNEL) }.getOrNull()
        return launchFirstResolvable(context,buildList {
            if(entry && channel!=null) add(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE,pkg).putExtra(Settings.EXTRA_CHANNEL_ID,LOCK_ENTRY_CHANNEL))
            add(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,pkg))
            add(appInfo(context))
        })
    }
    private fun launchFirstResolvable(context: Context, intents: List<Intent>): Boolean {
        (context.applicationContext as? btm.m.auraplayer.AuraApplication)?.floatingLyricsController?.surfaces?.systemPage()
        for (raw in intents) {
            // Package visibility can hide a settings component from resolveActivity even when it is startable.
            val intent = Intent(raw).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) {
                runCatching { btm.m.auraplayer.data.AppJournal.activity("PERMISSION", "settings opened brand=${detectBrand().name} target=${intent.component?.packageName ?: intent.action}") }
                return true
            }
        }
        runCatching { btm.m.auraplayer.data.AppJournal.activity("PERMISSION", "overlay_settings unavailable brand=${detectBrand().name}") }
        return false
    }
}
