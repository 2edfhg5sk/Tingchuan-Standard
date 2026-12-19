// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.data.HyperIslandLyricsProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 全手机系统灵动岛统一入口：按厂商能力展示歌词岛、实时通知、OriginOS 原子随身听与小米妙播。
 * 所有控件均为 Aura 原生组件与系统设置跳转，不引入外部 UI。
 */
@Composable
internal fun SystemIslandSettingsPage(
    padding: PaddingValues,
    open: (String) -> Unit = {},
) {
    val context = LocalContext.current
    var refreshNonce by remember { mutableStateOf(0) }
    val snapshot by produceState(
        initialValue = null as SystemIslandSnapshot?,
        key1 = refreshNonce,
    ) {
        value = withContext(Dispatchers.IO) { detectSystemIsland(context) }
    }
    val atomStatus by produceState(
        initialValue = tr("system_island_status_reading", "正在读取系统支持信息…"),
        key1 = refreshNonce,
    ) {
        value = withContext(Dispatchers.IO) { originAtomStatus(context) }
    }
    LifecycleResumeEffect(Unit) {
        refreshNonce += 1
        runCatching {
            btm.m.auraplayer.data.AppJournal.activity("LIVE_UPDATES", promotedPermissionDiagnostics(context))
        }
        systemIslandLog(context, "system_island_page")
        onPauseOrDispose {}
    }
    val current = snapshot
    val vendor = current?.vendor
    val app = remember(context) { context.applicationContext as AuraApplication }
    val islandConfig by app.hyperIslandLyrics.state.collectAsState()

    LazyColumn(
        pageContentModifier(),
        contentPadding = padding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "system_island_overview") {
            SeamlessCard(
                Modifier.fillMaxWidth(),
                cornerRadius = 22.5.dp,
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = if (current == null) {
                            tr("system_island_status_reading", "正在读取系统支持信息…")
                        } else {
                            deviceBrandSummary(current.brand)
                        },
                        style = MiuixTheme.textStyles.title4,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (vendor != null) {
                            tr(
                                "system_island_vendor_current",
                                "当前系统灵动岛：%s",
                            ).format(systemIslandVendorName(vendor))
                        } else {
                            tr("system_island_status_reading", "正在读取系统支持信息…")
                        },
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    if (current != null) {
                        val capability = buildList {
                            add(
                                if (current.notificationsEnabled) {
                                    tr("system_island_notifications_enabled", "通知权限已开启")
                                } else {
                                    tr("system_island_notifications_disabled", "通知权限未开启")
                                },
                            )
                            if (current.hyperOsDetected) {
                                add(tr("system_island_hyperos_detected", "已检测到 HyperOS / MIUI"))
                            }
                            if (current.miplaySupported) {
                                add(
                                    if (current.miplayCasting) {
                                        tr("system_island_miplay_casting", "小米妙播正在投送")
                                    } else {
                                        tr("system_island_miplay_ready", "小米妙播服务已就绪")
                                    },
                                )
                            }
                            if (current.islandFeatureProperty) {
                                add(tr("system_island_property_detected", "已声明超级岛系统特性"))
                            }
                            if (current.focusProtocolVersion > 0) {
                                add(
                                    tr(
                                        "system_island_focus_protocol_version",
                                        "焦点通知协议版本 %d",
                                    ).format(current.focusProtocolVersion),
                                )
                            }
                            current.canShowFocus?.let { canShow ->
                                add(
                                    if (canShow) {
                                        tr("system_island_focus_allowed", "焦点通知权限已授予")
                                    } else {
                                        tr("system_island_focus_denied", "焦点通知权限未授予")
                                    },
                                )
                            }
                            if (!islandConfig.enabled) {
                                add(tr("system_island_lyrics_master_off", "歌词岛总开关未开启"))
                            }
                            if (current.liveUpdatesApiLevel) {
                                add(
                                    if (current.canPostPromoted) {
                                        tr("system_island_live_updates_allowed", "Android 实时通知已允许")
                                    } else {
                                        tr("system_island_live_updates_denied", "Android 实时通知未允许")
                                    },
                                )
                            } else {
                                add(tr("system_island_live_updates_unavailable", "当前系统版本不支持实时通知"))
                            }
                        }
                        Text(
                            text = capability.joinToString(" · "),
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }
        item(key = "system_island_entries") {
            Group(tr("system_island_group_lyrics", "歌词岛与系统入口")) {
                Preference(
                    title = islandLyricsTitle(),
                    summary = when (islandConfig.effectiveProvider) {
                        HyperIslandLyricsProvider.LIVE_UPDATE -> tr(
                            "island_lyrics_live_update_summary",
                            "通过 Android 实时通知逐句显示当前歌词",
                        )
                        HyperIslandLyricsProvider.HYPERLYRICS_ENHANCED -> tr(
                            "island_lyrics_provider_hyperlyrics_enhanced",
                            "HyperLyrics Enhanced 兼容实现",
                        )
                        HyperIslandLyricsProvider.AURA_PLAYER -> if (islandConfig.enabled) {
                            tr(
                                "island_lyrics_entry_enabled_summary",
                                "已开启，点击配置摘要态图标、展开样式与 Shizuku 限制绕过",
                            )
                        } else {
                            tr(
                                "island_lyrics_entry_summary",
                                "在小米超级岛同步显示实时歌词，支持摘要态图标、展开卡片与可选 Shizuku 绕过",
                            )
                        }
                        else -> tr(
                            "island_lyrics_entry_summary",
                            "在小米超级岛同步显示实时歌词，支持摘要态图标、展开卡片与可选 Shizuku 绕过",
                        )
                    },
                ) { open("island_lyrics") }
                Preference(
                    title = tr("miplay_title", "小米妙播"),
                    summary = when {
                        current?.miplaySupported == true && current.miplayCasting ->
                            tr("miplay_state_casting", "正在妙播：音频已投送到妙播设备")
                        current?.miplaySupported == true ->
                            tr("miplay_supported_summary", "已检测到妙播服务，可管理与投送入全屋播放")
                        else ->
                            tr("miplay_unsupported_summary", "未检测到小米妙播服务，使用标准媒体通知")
                    },
                ) { open("miplay") }
            }
        }
        item(key = "system_island_origin") {
            Group(tr("system_island_group_origin", "OriginOS 原子岛 / 原子随身听")) {
                Preference(
                    title = tr("system_island_origin_entry", "原子随身听适配"),
                    summary = "$atomStatus · ${tr("system_island_origin_entry_summary", "爱心保存到本机收藏，可在系统原子随身听编辑页管理")}",
                ) {
                    val opened = openOriginAtomEditor(context)
                    runCatching { btm.m.auraplayer.data.AppJournal.activity("ISLAND_ACTION", "origin_atom_editor opened=$opened") }
                    if (!opened) {
                        Toast.makeText(
                            context,
                            tr("system_island_origin_unavailable", "请从系统设置打开原子随身听"),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
        }
        item(key = "system_island_notifications") {
            Group(tr("system_island_group_notifications", "通知与实时通知设置")) {
                Preference(
                    title = tr("system_island_notification_settings", "媒体通知与实时通知设置"),
                    summary = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                        tr(
                            "system_island_notification_settings_summary_live",
                            "管理媒体通知样式，并允许在状态栏显示实时歌词通知",
                        )
                    } else {
                        tr(
                            "system_island_notification_settings_summary",
                            "管理媒体通知、焦点通知与通知渠道",
                        )
                    },
                ) { openSystemNotificationSettings(context) }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                    Preference(
                        title = tr("system_island_live_updates_entry", "Android 实时通知（Live Updates）"),
                        summary = if (current?.canPostPromoted == true) {
                            tr(
                                "system_island_live_updates_entry_allowed",
                                "已允许实时通知；点击管理通知权限",
                            )
                        } else {
                            tr(
                                "system_island_live_updates_entry_denied",
                                "尚未允许实时通知（“优先显示”只是通知渠道优先级，不是实时通知权限）；点击前往开启",
                            )
                        },
                    ) {
                        openSystemNotificationSettings(context, promotion = current?.canPostPromoted != true)
                    }
                }
            }
        }
        item(key = "system_island_vendor_notes") {
            Group(tr("system_island_group_vendor_notes", "各厂商灵动岛接入说明")) {
                Preference(
                    title = tr("system_island_note_xiaomi_title", "小米 HyperOS 超级岛"),
                    summary = tr(
                        "system_island_note_xiaomi_summary",
                        "歌词岛使用焦点通知协议；非 HyperOS 机型自动降级为 Android 实时通知歌词",
                    ),
                ) { open("island_lyrics") }
                Preference(
                    title = tr("system_island_note_vivo_title", "vivo OriginOS 原子随身听"),
                    summary = tr(
                        "system_island_note_vivo_summary",
                        "已接入 broadcast 协议：4095 能力位、歌词与收藏双向同步，并随宿主展示",
                    ),
                ) { open("island_lyrics") }
                Preference(
                    title = tr("system_island_note_oppo_title", "OPPO / 一加 / 真我 ColorOS 流体云"),
                    summary = tr(
                        "system_island_note_oppo_summary",
                        "通过媒体会话 extras 同步 ColorOS 歌词与能力事件，兼容流体云与 Live Updates",
                    ),
                ) {}
                Preference(
                    title = tr("system_island_note_honor_title", "荣耀 MagicOS 灵动胶囊"),
                    summary = tr(
                        "system_island_note_honor_summary",
                        "基于标准 MediaSession，无需额外接入；歌词与封面随系统媒体控件展示",
                    ),
                ) {}
                Preference(
                    title = tr("system_island_note_samsung_title", "三星 One UI Now Bar"),
                    summary = tr(
                        "system_island_note_samsung_summary",
                        "基于标准 MediaSession 与媒体通知，系统自动显示 Now Bar",
                    ),
                ) {}
                Preference(
                    title = tr("system_island_note_meizu_title", "魅族 Flyme 实况通知"),
                    summary = tr(
                        "system_island_note_meizu_summary",
                        "实况通知协议尚未正式开放，当前使用标准媒体通知与悬浮歌词",
                    ),
                ) {}
                Preference(
                    title = tr("system_island_note_android_title", "Android 16 实时通知（Live Updates）"),
                    summary = tr(
                        "system_island_note_android_summary",
                        "面向非媒体场景；音乐播放仍使用媒体通知，歌词岛在 Android 16+ 同步适配",
                    ),
                ) {}
            }
        }
    }
}

private fun deviceBrandSummary(brand: FloatingLyricsBrand): String = when (brand) {
    FloatingLyricsBrand.XIAOMI -> tr("system_island_brand_xiaomi", "小米 / Redmi 设备")
    FloatingLyricsBrand.VIVO -> tr("system_island_brand_vivo", "vivo / iQOO 设备")
    FloatingLyricsBrand.OPPO_GROUP -> tr("system_island_brand_oppo", "OPPO / 一加 / 真我 设备")
    FloatingLyricsBrand.HONOR -> tr("system_island_brand_honor", "荣耀设备")
    FloatingLyricsBrand.SAMSUNG -> tr("system_island_brand_samsung", "三星设备")
    FloatingLyricsBrand.MEIZU -> tr("system_island_brand_meizu", "魅族设备")
    FloatingLyricsBrand.GENERIC_ANDROID -> tr("system_island_brand_generic", "标准 Android 设备")
}

internal fun openSystemNotificationSettings(context: Context, promotion: Boolean = false) {
    runCatching { btm.m.auraplayer.data.AppJournal.activity("LIVE_UPDATES", "open_settings promotion=$promotion " + promotedPermissionDiagnostics(context)) }
    if (promotion && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
        val promotionIntent = Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
            .setData(Uri.parse("package:${context.packageName}"))
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(promotionIntent) }.isSuccess) {
            btm.m.auraplayer.data.AppJournal.activity("LIVE_UPDATES_SETTINGS", "opened promotion page")
            return
        }
        btm.m.auraplayer.data.AppJournal.activity("LIVE_UPDATES_SETTINGS", "promotion page unavailable; fallback app notifications")
    }
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    if (runCatching { context.startActivity(intent) }.isFailure) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
