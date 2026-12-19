// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.content.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import btm.m.auraplayer.BuildConfig
import btm.m.auraplayer.data.*
import kotlinx.coroutines.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@Composable
internal fun DiagnosticsPage(padding:PaddingValues) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var generation by remember { mutableIntStateOf(0) }
    var all by remember { mutableStateOf(emptyList<Diagnostic>()) }
    var group by rememberSaveable { mutableIntStateOf(0) }
    var platform by rememberSaveable { mutableIntStateOf(0) }
    var issues by rememberSaveable { mutableStateOf(false) }

    var picking by remember { mutableIntStateOf(0) }
    var confirm by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("本机最多保留 3 MiB（轮换段已压缩） · 重启保留") }
    val r=DiagnosticReader
    LaunchedEffect(generation){
        all=withContext(Dispatchers.IO){AppJournal.read().asReversed().mapNotNull(r::parse)}
        status=AppJournal.warning().ifBlank { if(all.isEmpty() && status.startsWith("记录已清空"))status else "本机最多保留 3 MiB（轮换段已压缩） · 重启保留" }
    }
    val filtered=remember(all,group,platform,issues) {
        all.filter{(group==0 || it.group==r.groups[group]) && (platform==0 || it.source==r.platforms[platform]) && (!issues || it.level!="I")}
    }
    var pending by remember { mutableStateOf<Pair<List<Diagnostic>,Boolean>?>(null) }
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){uri->
        val data=pending
        pending=null
        if(uri!=null && data!=null)scope.launch {
            val ok=withContext(Dispatchers.IO){runCatching {
                requireNotNull(ctx.contentResolver.openOutputStream(uri,"w")).use { out ->
                    writeDiagnosticZip(out, data.first, data.second)
                }
            }.isSuccess}
            status=if(ok) "已保存 ${data.first.size} 条记录（压缩包）" else "写入失败，请重新选择目录"
        } else status=if(uri==null)"已取消保存" else "请重新导出"
    }
    fun shareRecords(rows:List<Diagnostic>?, all:Boolean=false) {
                scope.launch {
                    try {
                        val file=withContext(Dispatchers.IO){
                            val folder=File(ctx.cacheDir,"log-share").apply{mkdirs()}
                            File.createTempFile("听川诊断-", ".zip",folder).apply{
                                outputStream().buffered().use { out -> writeDiagnosticZip(out, rows ?: AppJournal.read().asReversed().mapNotNull(r::parse), all) }
                            }
                        }
                        val uri=FileProvider.getUriForFile(ctx,ctx.packageName+".preset-files",file)
                        val send=Intent(Intent.ACTION_SEND).apply {
                            type="application/zip";putExtra(Intent.EXTRA_STREAM,uri)
                            clipData=ClipData.newRawUri("听川诊断",uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        ctx.shareDiagnostics(send,"分享诊断日志")
                    } catch(e:CancellationException){throw e}
                      catch(_:Exception){status="无法分享，请尝试保存到本地"}
                }
    }
    LazyColumn(pageContentModifier(),contentPadding=padding,verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item { Group("诊断日志 · ${filtered.size} / ${all.size}") {
            Preference("事件分类",r.groups[group]){picking=1}
            Preference("音乐平台",r.names[platform]){picking=2}
            SwitchPreference("仅看异常","错误和警告",issues){issues=it}
            Preference("刷新日志",status){generation++}
        } }
        item { Group("完整诊断记录") {
            Preference("分享全部日志","压缩包包含所有留存事件与原始日志，忽略筛选条件",all.isNotEmpty()){shareRecords(null,true)}
            Preference("导出全部日志","导出为压缩包，包含所有留存事件、原始日志和异常代码位置，不含歌词正文、账号或链接",all.isNotEmpty()){
                scope.launch {
                    val rows=withContext(Dispatchers.IO){AppJournal.read().asReversed().mapNotNull(r::parse)}
                    pending=rows to true
                    runCatching {save.launch("听川全部诊断-"+System.currentTimeMillis()+".zip")}
                        .onFailure {pending=null;status="系统文件选择器不可用"}
                }
            }
        } }
        item { Group("处理筛选结果") {
            Preference("保存到本地","导出为 ZIP 压缩包",filtered.isNotEmpty()){
                pending=filtered to false
                runCatching {save.launch("听川诊断-"+System.currentTimeMillis()+".zip")}.onFailure {pending=null;status="系统文件选择器不可用"}
            }
            Preference("分享日志","选择聊天软件或其他应用（ZIP 压缩包）",filtered.isNotEmpty()){
                shareRecords(filtered,false)
            }
            Preference("清空全部记录","包含未显示的分类，不影响已导出的文件"){confirm=true}
        } }
        item { SectionTitle("事件明细 · 新到旧") }
        items(filtered.size){i->
            val e=filtered[i]
            val label=when(e.level){"W"->"警告";"E"->"错误";else->"信息"}
            FeedbackMessage(e.group+" · "+e.event,listOf(e.time,label,e.source,e.value).filter{it.isNotBlank()}.joinToString(" · "))
        }

    }
    if(picking!=0) AuraActionSheet(show=true,onDismissRequest={picking=0},title=if(picking==1)"事件分类" else "音乐平台",initiallyExpanded=true){
        (if(picking==1)r.groups else r.names).forEachIndexed{i,label->
            Preference(label,if(i==if(picking==1)group else platform)"已选中" else null){
                if(picking==1)group=i else platform=i
                picking=0
            }
        }
    }
    AuraConfirmationDialog(confirm,"清空全部日志？","将清除应用内全部分类的记录。","清空",{confirm=false},destructive=true) {
        confirm=false
        scope.launch {
            status=if(withContext(Dispatchers.IO){AppJournal.clear()})"记录已清空" else "清空失败"
            generation++
        }
    }
}

private fun writeDiagnosticZip(output:java.io.OutputStream, rows:List<Diagnostic>, all:Boolean) {
    val stamp=SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z",Locale.US).format(Date())
    ZipOutputStream(output.buffered()).use { zip ->
        zip.setLevel(java.util.zip.Deflater.BEST_COMPRESSION)
        fun add(name:String,text:String) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(text.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        add("README.txt", "听川诊断日志压缩包\n导出时间：$stamp\n范围：${if(all)"全部日志与原始事件" else "当前筛选结果"}\n记录数：${rows.size}\n编码：UTF-8；压缩：ZIP/DEFLATE\n")
        add("诊断日志.txt", DiagnosticReader.render(rows))
        if(all) {
            add("app-events.log", AppJournal.read().joinToString("\n", postfix="\n"))
            add("music-auth.log", AppLogManager.musicLog().ifBlank{"无授权阶段记录"}+"\n")
        }
    }
}
