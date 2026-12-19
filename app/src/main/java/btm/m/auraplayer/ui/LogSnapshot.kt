// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import btm.m.auraplayer.update.FeedbackClient

// The preview and the attachment are the very same immutable snapshot.
// Budget includes header, UTF-8 and newlines. Never split a row or a character.
internal class LogSnapshot private constructor(
    val rows:List<Diagnostic>, val text:String, val bytes:Int, val omitted:Int
) {
    val label get() = "${rows.size} 条 · $bytes 字节" + if(omitted>0)" · 已略去最早 $omitted 条" else ""
    companion object {
        fun build(rows:List<Diagnostic>, limit:Int=FeedbackClient.MAX_LOG_BYTES):LogSnapshot? {
            if(rows.isEmpty())return null
            var count=0
            var budget=DiagnosticReader.render(emptyList()).toByteArray().size-1
            for (row in rows) {
                budget+=row.row().toByteArray().size+1
                if(budget+(count+1).toString().length>limit)break
                count++
            }
            if(count==0)return null
            val kept=rows.take(count)
            val body=DiagnosticReader.render(kept)
            val size=body.toByteArray().size
            check(size<=limit)
            return LogSnapshot(kept,body,size,rows.size-count)
        }
    }
}
