// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.content.*
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*

/** Offer a genuine local alternative on systems which skip the chooser for a single app. */
internal fun Context.shareDiagnostics(send:Intent,title:String) {
    val uri=requireNotNull(send.clipData?.getItemAt(0)?.uri)
    val save=Intent(this,SaveDiagnosticActivity::class.java).setDataAndType(uri,send.type)
    val chooser=Intent.createChooser(send,title).apply {
        putExtra(Intent.EXTRA_INITIAL_INTENTS,arrayOf(save))
        clipData=send.clipData
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    startActivity(chooser)
}

class SaveDiagnosticActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val uri=intent.data
        val type=intent.type
        if(uri==null || uri.scheme!="content" || uri.authority!=packageName+".preset-files" ||
            uri.pathSegments.firstOrNull() !in setOf("diagnostics","logs") ||
            type !in setOf("text/plain","application/zip")) {finish();return}
        val save=registerForActivityResult(ActivityResultContracts.CreateDocument(requireNotNull(type))){target->
            if(target==null)finish() else lifecycleScope.launch{
                val ok=withContext(Dispatchers.IO){
                    runCatching {
                        requireNotNull(contentResolver.openInputStream(uri)).use{input->
                            requireNotNull(contentResolver.openOutputStream(target,"wt")).use{output->input.copyTo(output)}
                        }
                    }.isSuccess
                }
                Toast.makeText(this@SaveDiagnosticActivity,if(ok)"日志已保存" else "无法保存日志",Toast.LENGTH_SHORT).show()
                finish()
            }
        }
        if(savedInstanceState==null)runCatching {
            save.launch(uri.lastPathSegment ?: "听川诊断")
        }.onFailure{finish()}
    }
}
