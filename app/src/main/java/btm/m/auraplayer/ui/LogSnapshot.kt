// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import btm.m.auraplayer.update.FeedbackClient
import java.io.ByteArrayOutputStream

// The preview and the attachment are the very same immutable snapshot.
// The attachment is a compressed ZIP containing diagnostic events plus every raw log source.
internal class LogSnapshot private constructor(
    val rows: List<Diagnostic>,
    val zip: ByteArray,
    val bytes: Int,
    val omitted: Int,
    val compacted:Boolean,
) {
    val label get() = "${rows.size} 条诊断记录 · ZIP $bytes 字节" +
        (if (omitted > 0) " · 已略去最早 $omitted 条" else "") + if(compacted) " · 已精简原始日志" else ""
    val attachmentName get() = "Tingchuan-diagnostics.zip"
    val attachmentType get() = "application/zip"

    companion object {
        suspend fun capture(context: android.content.Context): LogSnapshot? =
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val extras = DiagnosticArchive.collect(context,feedback=true)
                build(extras.journalLines.asReversed().mapNotNull(DiagnosticReader::parse), extras)
            }

        fun build(
            rows: List<Diagnostic>,
            extras: DiagnosticExtras = DiagnosticExtras.EMPTY,
            limit: Int = FeedbackClient.MAX_LOG_BYTES,
        ): LogSnapshot? {
            val hasRawLogs = extras.dlnaLog.isNotBlank() || extras.journalLines.isNotEmpty() || extras.logcat.isNotEmpty() ||
                extras.sourceLog.isNotBlank() || extras.musicLog.isNotBlank() || extras.playbackSummary.isNotBlank() || extras.crashes.isNotEmpty()
            if ((rows.isEmpty() && !hasRawLogs) || limit <= 0) return null
            fun encode(diag:List<Diagnostic>,data:DiagnosticExtras):ByteArray {
                val out=ByteArrayOutputStream(minOf(limit,128*1024))
                DiagnosticArchive.writeZip(out,diag,true,data)
                return out.toByteArray()
            }
            fun tail(text:String, amount:Int):String {
                if(text.length<=amount)return text
                if(amount<64)return ""
                val start=text.length-amount+24
                // Drop partial lines whole. Their missing prefixes may be credential labels.
                val first=if(text[start-1]=='\n')start else text.indexOf('\n',start).let { if(it<0)text.length else it+1 }
                return if(first>=text.length)"[超长日志行已省略]\n" else "[已截取最近日志]\n"+text.substring(first)
            }
            // Bound the inputs before redaction and Deflate. Every reduction keeps recent context
            // from each channel rather than repeatedly recompressing an unbounded archive.
            var data=extras.copy(journalLines=extras.journalLines.takeLast(4800),logcat=extras.logcat.takeLast(1800),
                sourceLog=tail(extras.sourceLog,1400*1024),musicLog=tail(extras.musicLog,96*1024),
                dlnaLog=tail(extras.dlnaLog,384*1024),crashes=extras.crashes.take(4).map { it.first to it.second.take(96*1024) })
            var compacted=data!=extras || extras.boundedCapture
            var kept=rows.take(4800)
            repeat(4) {
                val zip=encode(kept,data)
                if(zip.size<=limit)return LogSnapshot(kept,zip,zip.size,rows.size-kept.size,compacted)
                compacted=true
                val ratio=(limit.toDouble()/zip.size*0.76).coerceIn(0.04,0.60)
                fun shrink(count:Int)=(count*ratio).toInt()
                kept=kept.take(shrink(kept.size).coerceAtLeast(1))
                data=data.copy(journalLines=data.journalLines.takeLast(shrink(data.journalLines.size).coerceAtLeast(12)),
                    logcat=data.logcat.takeLast(shrink(data.logcat.size)),sourceLog=tail(data.sourceLog,shrink(data.sourceLog.length)),
                    musicLog=tail(data.musicLog,shrink(data.musicLog.length)),dlnaLog=tail(data.dlnaLog,shrink(data.dlnaLog.length).coerceAtLeast(512)),
                    crashes=data.crashes.take(1).map { r -> r.first to r.second.take(shrink(r.second.length)) })
            }
            // Very small custom limits still deserve the diagnostic index and last receiver messages.
            val minimal=DiagnosticExtras(dlnaLog=data.dlnaLog,playbackSummary=data.playbackSummary)
            val latest=kept.take(1)
            if(latest.isEmpty() && minimal.dlnaLog.isBlank() && minimal.playbackSummary.isBlank())return null
            val zip=encode(latest,minimal)
            return if(zip.size<=limit)LogSnapshot(latest,zip,zip.size,rows.size-latest.size,true) else null
        }
    }
}
