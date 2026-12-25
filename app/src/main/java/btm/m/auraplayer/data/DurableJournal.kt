// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Two bounded generations. Append before returning so a process kill cannot
 * discard a queue. Rotated segments are stored gzip-compressed; checkpoints sync
 * the live segment immediately and on a crash. */
internal class DurableJournal(private val current:File, private val segmentBytes:Long=1536L*1024) {
    private val previous=File(current.parentFile,current.name+".previous")
    private val previousGz=File(current.parentFile,current.name+".previous.gz")
    private val previousTmp=File(current.parentFile,current.name+".previous.gz.tmp")
    private val retry=ArrayDeque<String>()
    private var dropped=0L
    private var failed=false
    private var dirty=false
    private fun store(line:String) {
        val bytes=(line+"\n").toByteArray(Charsets.UTF_8)
        require(bytes.size<=segmentBytes)
        current.parentFile?.mkdirs()
        if(current.length()+bytes.size>segmentBytes) {
            if(dirty) syncFile()
            rotate()
            dirty=false
        }
        RandomAccessFile(current,"rw").use { out ->
            var end=out.length()
            // A previous process may have stopped in the middle of a line.
            while(end>0L) {
                out.seek(end-1)
                if(out.read()==10)break
                end--
            }
            if(end<out.length())out.setLength(end)
            out.seek(end)
            out.write(bytes)
            dirty=true
        }
    }
    private fun rotate() {
        if(!current.isFile || current.length()==0L) {
            runCatching { Files.deleteIfExists(current.toPath()) }
            return
        }
        val compressed=runCatching {
            current.inputStream().use { input ->
                GZIPOutputStream(previousTmp.outputStream().buffered(),64*1024).use { gz -> input.copyTo(gz) }
            }
            Files.move(previousTmp.toPath(),previousGz.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            Files.deleteIfExists(previous.toPath())
            Files.deleteIfExists(current.toPath())
            true
        }.getOrDefault(false)
        if(!compressed) {
            runCatching { previousTmp.delete() }
            Files.move(current.toPath(),previous.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            runCatching { previousGz.delete() }
        }
    }
    private fun syncFile() {
        if(dirty && current.isFile)RandomAccessFile(current,"rw").use { it.fd.sync() }
        dirty=false
    }
    private fun drain() {
        while(retry.isNotEmpty()) {
            val count=minOf(48,retry.size)
            if(count==1) {
                store(retry.first())
                retry.removeFirst()
                continue
            }
            var bytes=0L
            var used=0
            for(i in 0 until count) {
                val size=retry[i].toByteArray(Charsets.UTF_8).size+1
                if(bytes+size>segmentBytes)break
                bytes+=size;used++
            }
            if(used==0){retry.removeFirst();dropped++;continue}
            store(retry.take(used).joinToString("\n"))
            repeat(used){retry.removeFirst()}
        }
    }
    @Synchronized fun append(line:String) = appendBatch(listOf(line))
    @Synchronized fun appendBatch(lines:List<String>) {
        if(lines.isEmpty())return
        // Each entry is sanitized before reaching disk. Keep a retry budget in lines,
        // not batches, even if storage is unavailable throughout a long session.
        for(line in lines) {
            if('\n' in line || '\r' in line || line.length+1>segmentBytes) { dropped++; continue }
            if(retry.size>=4096){retry.removeFirst();dropped++}
            retry.addLast(line)
        }
        try { drain() } catch(_:Exception) { failed=true }
    }
    @Synchronized fun checkpoint():Boolean = try {
        drain()
        syncFile()
        failed=false
        true
    } catch(_:Exception){failed=true;false}
    @Synchronized fun warning():String = when {
        dropped!=0L -> "存储不可用，已丢失 $dropped 条，待重试 ${retry.size} 条"
        failed || retry.isNotEmpty() -> "本机读写异常，待重试 ${retry.size} 条"
        else -> ""
    }
    @Synchronized fun read():List<String> = buildList {
        fun collectText(text:String) {
            val complete=text.lastIndexOf('\n')
            if(complete>=0)text.substring(0,complete).lineSequence().filter(String::isNotBlank).forEach { add(it) }
        }
        if(previousGz.isFile)try {
            GZIPInputStream(previousGz.inputStream().buffered()).bufferedReader(Charsets.UTF_8).use { collectText(it.readText()) }
        } catch(_:Exception){failed=true}
        else if(previous.isFile)try { collectText(previous.readText()) } catch(_:Exception){failed=true}
        if(current.isFile)try { collectText(current.readText()) } catch(_:Exception){failed=true}
        addAll(retry)
    }
    @Synchronized fun clear() {
        for(file in listOf(previous,previousGz,previousTmp,current))if(file.isFile) runCatching {
            if(file==current) RandomAccessFile(file,"rw").use { it.setLength(0); it.fd.sync() } else file.delete()
        }
        retry.clear();dropped=0;failed=false;dirty=false
    }
}

internal fun failureSummary(error:Throwable):List<String> = buildList {
    for(cause in generateSequence(error){it.cause}.take(8)) {
        add(cause.javaClass.name)
        cause.stackTrace.asSequence().filter{ it.className.startsWith("btm.m.auraplayer.") }
            .take(12).forEach { add(it.className+"."+it.methodName+":"+it.lineNumber) }
    }
}.map { it.take(220).replace(Regex("[^a-zA-Z0-9_.$:-]"),"_") }
private val diagnosticPages=setOf("catalog_login","platform_explore","catalog_cloud","catalog_recent",
    "catalog_saved","catalog_search","catalog","downloads","download_manager","music_search","settings",
    "home","library","playlist","albumInfo","artistInfo","diagnostics","feedback","player","search",
    "workshop","queue","sources","update","local","recent","favorites")
internal fun diagnosticPage(name:String)=name.takeIf { it in diagnosticPages } ?: "other"
