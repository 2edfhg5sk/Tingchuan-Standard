// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.BuildConfig
import btm.m.auraplayer.update.*
import kotlinx.coroutines.*

/** This feed describes the upstream app, never an install candidate for this fork. */
internal object Upstream {
    private fun prefs(c: Context) = c.getSharedPreferences("software_update", Context.MODE_PRIVATE)
    fun enabled(c: Context) = prefs(c).getBoolean("follow_aura", false)
    fun enable(c: Context, value: Boolean) { prefs(c).edit().putBoolean("follow_aura", value).apply() }
    fun due(c: Context) = System.currentTimeMillis() - prefs(c).getLong("aura_last", 0) !in 0L until 86400000L
    fun checked(c: Context) { prefs(c).edit().putLong("aura_last", System.currentTimeMillis()).apply() }
    fun newer(code: Long, seen: Long = 0L) = code > maxOf(1020039L, seen)
    fun shouldNotify(c: Context, info: UpdateInfo) = enabled(c) && newer(info.versionCode, prefs(c).getLong("aura_seen", 0L))
    fun seen(c: Context, info: UpdateInfo) { prefs(c).edit().putLong("aura_seen", info.versionCode).apply() }
}

@Composable
internal fun UpstreamPage(padding: PaddingValues) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(Upstream.enabled(context)) }
    var channel by remember { mutableStateOf(AppUpdateManager.getUpdateChannel(context)) }
    var state by remember { mutableStateOf("点按查询原版发布信息") }
    var generation by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(generation) {
        if (generation == 0) return@LaunchedEffect
        busy = true
        state = "正在检查…"
        try {
            val info = withContext(Dispatchers.IO) { AppUpdateManager.fetchUpdateInfo(channel) }
            check(info.versionCode > 0 && info.versionName.isNotBlank())
            state = "AuraPlayer ${info.versionName.take(50)} · " + if (Upstream.newer(info.versionCode)) "高于听川所用基线，不可直接覆盖" else "未高于听川所用基线"
            Upstream.checked(context)
            if (Upstream.shouldNotify(context, info)) Upstream.seen(context, info)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { state = "未能连接发布源，点按重试或切换通道" }
        finally { busy = false }
    }
    LazyColumn(pageContentModifier(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { SectionTitle("听川 ${BuildConfig.VERSION_NAME} · " + androidx.compose.ui.res.stringResource(btm.m.auraplayer.R.string.edition_title)) }
        tingUpdateItems()
        item { Preference("独立签名版本", "基于 AuraPlayer 独立开发。请使用听川同签名、同版本类型的新安装包升级。原版动态仅供参考。", false) {} }
        item { SwitchPreference("自动检查原版动态", "每天启动时最多检查一次，不下载或安装原版", enabled) {
            enabled = it; Upstream.enable(context, it)
        } }
        item { SwitchPreference("使用备用通道", if (channel == UpdateChannel.GITHUB) "GitHub" else "原版备用发布源", channel != UpdateChannel.GITHUB, !busy) {
            channel = if (it) UpdateChannel.CLOUD_DISK else UpdateChannel.GITHUB
            AppUpdateManager.setUpdateChannel(context, channel); state = "已切换通道，点按重新查询"
        } }
        item { Preference("检查 AuraPlayer 动态", state, !busy) { generation++ } }
        item { Preference("上游发行记录", "ColdP / AuraPlayer") { openUrl(context, "https://github.com/ColdP/AuraPlayer/releases") } }
    }
}
