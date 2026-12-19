// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraViewModel

/** MV 播放设置：默认清晰度、仅 Wi-Fi 播 MV、自动横屏。仅作用于在线歌曲的 MV 播放。 */
@Composable
fun MvSettingsPage(model: AuraViewModel, padding: PaddingValues) {
    // AuraSettings.value is a Compose snapshot state; reading it here subscribes to updates.
    val value = model.settings.value
    val listState = rememberLazyListState()
    val qualityOptions = listOf(
        tr("mv_quality_auto", "自动（最高清晰度）"),
        tr("mv_quality_high", "优先高清"),
        tr("mv_quality_low", "省流（较低清晰度）"),
    )
    val qualityKeys = listOf("auto", "high", "low")

    HandleSettingsHighlightScroll(listState) { targetId ->
        when (targetId) {
            "mv_default_quality", "mv_wifi_only" -> 0
            "mv_auto_landscape" -> 1
            else -> null
        }
    }

    LazyColumn(
        pageContentModifier(),
        state = listState,
        contentPadding = padding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "mv_playback_quality") {
            Group(tr("mv_group_playback", "画质与网络")) {
                SettingsHighlightItem("mv_default_quality") {
                    GlassDropdownPreference(
                        title = tr("mv_default_quality", "默认清晰度"),
                        items = qualityOptions,
                        selectedIndex = qualityKeys.indexOf(value.mvDefaultQuality).coerceAtLeast(0),
                        backdrop = LocalToolbarBackdrop.current,
                    ) { index ->
                        model.updateSettings { it.copy(mvDefaultQuality = qualityKeys[index]) }
                    }
                }
                SettingsHighlightItem("mv_wifi_only") {
                    SwitchPreference(
                        title = tr("mv_wifi_only", "仅 Wi-Fi 播放 MV"),
                        summary = tr("mv_wifi_only_summary_short", "移动网络下打开 MV 前提示，避免消耗流量"),
                        checked = value.mvWifiOnly,
                    ) { enabled ->
                        model.updateSettings { it.copy(mvWifiOnly = enabled) }
                    }
                }
            }
        }
        item(key = "mv_playback_display") {
            Group(tr("mv_group_display", "画面与方向")) {
                SettingsHighlightItem("mv_auto_landscape") {
                    SwitchPreference(
                        title = tr("mv_auto_landscape", "打开 MV 自动横屏"),
                        summary = tr("mv_auto_landscape_summary", "进入 MV 播放页时自动切换横屏，退出后恢复方向"),
                        checked = value.mvAutoLandscape,
                    ) { enabled ->
                        model.updateSettings { it.copy(mvAutoLandscape = enabled) }
                    }
                }
            }
        }
    }
}
