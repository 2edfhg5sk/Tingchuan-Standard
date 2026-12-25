// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.data.HyperIslandLyricsProvider
import btm.m.auraplayer.data.LyriconOptions
import btm.m.auraplayer.playback.LyriconProviderConnection
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun lyriconStatus(state: LyriconProviderConnection) = when (state) {
    LyriconProviderConnection.DISABLED -> "等待播放"
    LyriconProviderConnection.CONNECTING -> "正在连接词幕"
    LyriconProviderConnection.CONNECTED -> "已连接词幕"
    LyriconProviderConnection.DISCONNECTED -> "未连接，请检查词幕是否已激活"
}

@Composable
internal fun LyriconSettingsPage(padding: PaddingValues, open: (String) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as AuraApplication
    val store = app.hyperIslandLyrics
    val config by store.state.collectAsState()
    val controller = app.lyriconProviderController
    val state by controller.connection.collectAsState()
    val lines by controller.lineCount.collectAsState()
    val options = config.lyricon
    val legacy = config.enabled && config.effectiveProvider == HyperIslandLyricsProvider.HYPERLYRICS_ENHANCED
    fun edit(change: (LyriconOptions) -> LyriconOptions) = store.update { it.copy(lyricon = change(it.lyricon)) }
    LazyColumn(pageContentModifier(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Group("状态栏歌词") {
                SwitchPreference("同步到词幕", "在本机向词幕发送歌名、歌手、所选歌词与进度。可以和灵动胶囊同时使用。", options.enabled) { on ->
                    edit { it.copy(enabled = on) }
                }
                if (legacy) Preference("HyperLyrics Enhanced 兼容模式",
                    if (options.enabled) "两个入口共用一次连接，优先使用本页设置。"
                    else "兼容模式仍在提供歌词，翻译跟随超级岛。点此可关闭兼容模式。") { open("island_lyrics") }
                if (options.enabled || legacy) {
                    val detail = when (state) {
                        LyriconProviderConnection.CONNECTED -> when (lines) {
                            null -> "等待播放有歌词的歌曲"
                            0 -> "暂无时间轴，已同步歌曲信息"
                            else -> "当前同步 "+lines+" 行歌词，显示样式由词幕控制"
                        }
                        LyriconProviderConnection.CONNECTING -> "正在等待词幕服务响应"
                        else -> "轻点重新连接，不影响听川播放"
                    }
                    Preference(lyriconStatus(state), detail) {
                        if (state == LyriconProviderConnection.DISABLED) controller.setEnabled(true)
                        else if (state != LyriconProviderConnection.CONNECTING) controller.retryRegistration()
                    }
                }
            }
        }
        item {
            Group("同步内容") {
                SwitchPreference("逐字歌词", "跟随原歌词的逐字时间，没有逐字信息时按行显示", options.syllables) { on ->
                    edit { it.copy(syllables = on) }
                }
                SwitchPreference("翻译", if (legacy && !options.enabled) "独立同步开启后生效" else "跟随听川当前选用的译文", options.translation) { on ->
                    edit { it.copy(translation = on) }
                }
                SwitchPreference("罗马音", "同步歌词中已有的注音", options.roma) { on -> edit { it.copy(roma = on) } }
                SwitchPreference("对唱与和声", "保留演唱方和伴唱行，可在词幕中设置对应样式", options.duet) { on ->
                    edit { it.copy(duet = on) }
                }
                val ms = options.offsetMs
                val label = when {
                    ms > 0 -> "提前 " + ms + " 毫秒"
                    ms < 0 -> "延后 " + abs(ms) + " 毫秒"
                    else -> "与播放同步"
                }
                SliderPreference("词幕时间微调", ms.toFloat(), -2000f..2000f, label, defaultValue = 0f, centerValue = 0f) { value ->
                    val next = value.roundToInt()
                    if (ms != next) edit { it.copy(offsetMs = next) }
                }
            }
        }
        item {
            Group("显示与连接") {
                PermissionNote("首次使用", "手机需已安装并激活词幕，状态栏显示依赖词幕的系统环境。听川已内置歌词提供服务，无需另装听川插件或授予悬浮窗权限。")
                Preference("打开词幕", "在「歌词提供服务」中查看听川，并在词幕内设置字体、位置和动画") {
                    runCatching {
                        val intent = context.packageManager.getLaunchIntentForPackage("io.github.proify.lyricon")
                        context.startActivity(requireNotNull(intent))
                    }.onFailure { Toast.makeText(context, "未找到可打开的词幕，请查看官方说明", Toast.LENGTH_SHORT).show() }
                }
                Preference("词幕官方说明", "查看支持的环境和常见问题") {
                    openUrl(context, "https://tomakino.github.io/lyricon/zh-cn/app/")
                }
            }
        }
    }
}
