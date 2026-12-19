// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.playback.isMiplayCasting
import btm.m.auraplayer.playback.isMiplaySupported
import btm.m.auraplayer.playback.openMiplayPanel
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 小米妙播 / 米家全屋播放原生控制页：读取 System Settings.Global 妙播状态，
 * 提供妙播面板入口、全屋播放引导与系统适配说明。
 */
@Composable
internal fun MiplaySettingsPage(padding: PaddingValues) {
    val context = LocalContext.current
    val app = context.applicationContext as AuraApplication
    val castState by app.miplayCastMonitor.state.collectAsState()
    val supported = remember(context) { isMiplaySupported(context) }
    val casting = isMiplayCasting(castState)
    LifecycleResumeEffect(Unit) {
        app.miplayCastMonitor.refresh()
        onPauseOrDispose {}
    }

    LazyColumn(
        pageContentModifier(),
        contentPadding = padding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "miplay_overview") {
            SeamlessCard(
                Modifier.fillMaxWidth(),
                cornerRadius = 22.5.dp,
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = tr("miplay_title", "小米妙播"),
                        style = MiuixTheme.textStyles.title4,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (casting) {
                            tr("miplay_state_casting", "正在妙播：音频已投送到妙播设备")
                        } else {
                            tr("miplay_state_idle", "未在妙播：当前由本机输出播放")
                        },
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Text(
                        text = if (supported) {
                            tr("miplay_supported_summary", "已检测到妙播服务，可管理与投送入全屋播放")
                        } else {
                            tr("miplay_unsupported_summary", "未检测到小米妙播服务，使用标准媒体通知")
                        },
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
        item(key = "miplay_actions") {
            Group(tr("miplay_group_actions", "投送与全屋播放")) {
                Preference(
                    title = tr("miplay_open_panel", "打开妙播控制面板"),
                    summary = if (supported) {
                        tr(
                            "miplay_open_panel_summary",
                            "在系统妙播面板中选择音箱、小爱设备或全屋播放分组",
                        )
                    } else {
                        tr(
                            "miplay_open_panel_unsupported_summary",
                            "当前设备未提供妙播面板，可尝试从控制中心手动投送",
                        )
                    },
                    enabled = supported,
                ) {
                    if (!openMiplayPanel(context)) {
                        Toast.makeText(
                            context,
                            tr("miplay_open_panel_failed", "无法打开妙播面板，请从控制中心手动投送"),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
                Preference(
                    title = tr("miplay_group_playback", "全屋播放分组"),
                    summary = tr(
                        "miplay_group_playback_summary",
                        "在小爱音箱 App 中创建音箱分组（最多 8 台同账号、同一 Wi-Fi），再回到妙播面板选择该分组",
                    ),
                ) {
                    Toast.makeText(
                        context,
                        tr(
                            "miplay_group_playback_tip",
                            "全屋播放由小爱音箱 App 创建分组，妙播面板选择分组即可同步播放",
                        ),
                        Toast.LENGTH_LONG,
                    ).show()
                }
                Preference(
                    title = tr("miplay_group_cast", "多设备同步投送"),
                    summary = tr(
                        "miplay_group_cast_summary",
                        "在妙播面板中同时勾选手机、音箱、电视等设备，实现多房间同步播放",
                    ),
                ) {
                    if (!openMiplayPanel(context)) {
                        Toast.makeText(
                            context,
                            tr("miplay_open_panel_failed", "无法打开妙播面板，请从控制中心手动投送"),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
        }
        item(key = "miplay_adaptation") {
            Group(tr("miplay_group_adaptation", "系统适配说明")) {
                Preference(
                    title = tr("miplay_adaptation_metadata_title", "媒体元数据适配"),
                    summary = tr(
                        "miplay_adaptation_metadata_summary",
                        "听川 已通过标准 MediaSession 与 USAGE_MEDIA 发布歌曲元数据、封面与播放状态，妙播投送时可直接显示",
                    ),
                ) {
                    Toast.makeText(
                        context,
                        tr(
                            "miplay_adaptation_metadata_tip",
                            "妙播依赖系统媒体会话读取歌曲信息，无需额外授权",
                        ),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                Preference(
                    title = tr("miplay_adaptation_state_title", "妙播状态监听"),
                    summary = tr(
                        "miplay_adaptation_state_summary",
                        "通过系统 Global 设置项 miplay_audio_cast_state 实时读取投送状态，部分 ROM 不提供该状态时按未投送处理",
                    ),
                ) {
                    app.miplayCastMonitor.refresh()
                    Toast.makeText(
                        context,
                        tr("miplay_state_refreshed", "已刷新妙播状态"),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                Preference(
                    title = tr("miplay_adaptation_sdk_title", "官方妙播 SDK"),
                    summary = tr(
                        "miplay_adaptation_sdk_summary",
                        "官方妙播控制 SDK 需要企业资质申请；当前使用系统妙播面板入口与状态监听，不依赖闭源 SDK",
                    ),
                ) {
                    Toast.makeText(
                        context,
                        tr(
                            "miplay_adaptation_sdk_tip",
                            "官方 SDK 需企业资质，当前通过系统面板完成投送与控制",
                        ),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }
}

