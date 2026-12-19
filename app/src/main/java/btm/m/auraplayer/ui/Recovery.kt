// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraApplication
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import btm.m.auraplayer.data.AppJournal
import btm.m.auraplayer.data.AppEvent
import kotlinx.coroutines.*

internal object Recovery {
    fun loop(exits:List<Pair<Long,Int>>,now:Long,ack:Long):Long? {
        val recent=exits.filter {now-it.first in 0L..300000L && it.second in setOf(
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR
        )}.map{it.first}.distinct()
        return recent.maxOrNull()?.takeIf { recent.size>=2 && it>ack }
    }

    // Do not swallow exceptions, change the user's data, or repeatedly restart a crashing task.
    suspend fun previous(context:Context):Long?=withContext(Dispatchers.IO){
        runCatching {
            val records=context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(context.packageName,0,12)
                .filter { it.processName==context.packageName }.map{it.timestamp to it.reason}
            loop(records,System.currentTimeMillis(),context.getSharedPreferences("aura.journal",0).getLong("ack",0))
        }.getOrNull()
    }

    fun show(a:ComponentActivity,stamp:Long,open:()->Unit) = with(a){
        AppJournal.record(AppEvent.RECOVERY_OPEN)
        setContent {
            ProvideAuraAppTheme(settings=(application as AuraApplication).settings.value) {
                AuraAdaptiveLayout {
                    AuraMochiTheme {
                        // Keep the normal navigation stack and player unmounted during recovery.
                        var tool by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
                        if(tool.isNotEmpty()){
                            androidx.activity.compose.BackHandler { tool="" }
                            top.yukonga.miuix.kmp.basic.Scaffold(containerColor=MiuixTheme.colorScheme.surface) {
                                Column(Modifier.fillMaxSize().systemBarsPadding()) {
                                    Preference("返回闪退保护"){ tool="" }
                                    Box(Modifier.weight(1f)) {
                                        if(tool=="logs") DiagnosticsPage(PaddingValues(16.dp))
                                        else FeedbackPage(PaddingValues(16.dp))
                                    }
                                }
                            }
                            return@AuraMochiTheme
                        }
                        val detail by produceState("正在读取最近的诊断事件…") {
                            value=withContext(Dispatchers.IO) {
                                try {
                                    val rows=AppJournal.read().asReversed().asSequence()
                                        .mapNotNull(DiagnosticReader::parse).take(40).toList()
                                    if(rows.isEmpty()) "暂无诊断记录" else DiagnosticReader.render(rows)
                                } catch(e:CancellationException){throw e}
                                  catch(_:Exception){"诊断记录暂不可用"}
                            }
                        }
                        LazyColumn(
                            Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface).systemBarsPadding(),
                            contentPadding=PaddingValues(20.dp), verticalArrangement=Arrangement.spacedBy(16.dp)
                        ) {
                            item { Group("闪退保护") {
                                Text("短时间内多次异常退出，已暂停恢复上次页面。账号、歌单和设置未更改。",modifier=Modifier.padding(16.dp))
                                Preference("重新打开首页"){
                                    getSharedPreferences("aura.journal",0).edit().putLong("ack",stamp).apply()
                                    AppJournal.record(AppEvent.RECOVERY_HOME)
                                    open()
                                }
                                Preference("退出"){a.finish()}
                            } }
                            item { Group("诊断与反馈") {
                                Preference("导出或分享日志","先查看脱敏事件，再选择保存或分享"){ AppJournal.record(AppEvent.RECOVERY_LOGS); tool="logs" }
                                Preference("反馈与联系方式","可选附加日志 · 回执可在设置中查看"){ AppJournal.record(AppEvent.RECOVERY_FEEDBACK); tool="feedback" }
                            } }
                            item { Group("最近的诊断事件") { Text(detail,modifier=Modifier.padding(16.dp)) } }
                        }
                    }
                }
            }
        }
    }
}
