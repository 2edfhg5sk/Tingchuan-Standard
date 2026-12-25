// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.content.Context
import java.io.File

/** Remove secrets before writing to disk, the shared journal or logcat. */
internal object DiagnosticPrivacy {
    // Never print a URL path, userinfo, fragment or query. Signed paths can carry credentials too.
    private val link = Regex("""(?i)\b(https?|scriptmedia)://[^\s<>"']+""")
    private val encodedLink = Regex("""(?i)\b(?:https?|scriptmedia)%3a%2f%2f[^\s<>"']+""")
    private val authorization = Regex("""(?im)\b(?:proxy-)?authorization[ \t]*[:=][ \t]*(?:Digest|AWS4-HMAC-SHA256)\s+[^\r\n]*?(?=[ \t]+(?:status|elapsedMs|requestId|phase|sid|engine|range|http)=|[\r\n]|$)""")
    private val cookie = Regex("""(?im)\b(?:set-)?cookie2?\b["'\\]*[ \t]*[:=][ \t]*(?:"[^"\r\n]*"|'[^'\r\n]*'|[^\r\n]*?(?=[ \t]+(?:status|elapsedMs|requestId|phase|sid|engine|range|http)=|[\r\n]|$))""")
    private val field = Regex("""(?i)(?<![a-z0-9_])(?:[\w-]*authorization|[\w-]*(?:api[_-]?key|token|secret|signature|password|passwd|credential)|sign|sig|music_u|qm_keyst|qqmusic_key|__csrf|key|sessionid|email|phone|mobile|user[_-]?(?:id|name)|account|open[_-]?id|nickname|device[_-]?id|uid|uin|imei|imsi|auth|pwd|session[_-]?id|access[_-]?key|private[_-]?key|client[_-]?id|密钥|令牌|密码|手机号|邮箱|昵称|用户名)["'\\]*[ \t]*[:=][ \t]*(?:"[^"\r\n]*"|'[^'\r\n]*'|(?:(?:Basic|Bearer|Digest|Token)\s+)?[^\s;,}\]]+)""")
    private val secret = Regex("""(?i)(?:\b(?:Bearer|Basic)\s+[^\s]+|sk-[a-z\d_-]{8,}|AIza[\w-]{20,}|\beyJ[\w-]+\.[\w-]+\.[\w-]+|\b[\w.%+-]+@[\w.-]+\.[a-z]{2,}\b|(?<!\d)(?:\+?86[- ]?)?1[3-9]\d{9}(?!\d))""")
    fun scrub(input: String): String {
        if (input.isEmpty()) return input
        val clean = encodedLink.replace(input, "[隐藏链接]").replace("\\/", "/").replace("\\\"", "\"")
        val links = link.replace(clean) { match ->
            val host = match.value.substringAfter("://").takeWhile { it != '/' && it != '?' && it != '#' }.substringAfterLast('@')
            match.groupValues[1] + "://" + host + "/[已隐藏]"
        }
        val values = field.replace(cookie.replace(authorization.replace(links,"[隐藏凭据]"),"[隐藏凭据]"),"[隐藏凭据]")
        return secret.replace(values,"[隐藏凭据]")
    }
}

internal object MusicSourceLog {
    private val sequence = java.util.concurrent.atomic.AtomicLong()
    internal val session = java.util.UUID.randomUUID().toString().take(8)
    fun nextId() = sequence.incrementAndGet().toString()
    fun failure(t: Throwable): String = DiagnosticPrivacy.scrub(buildString {
        generateSequence(t) { it.cause }.take(3).forEach { cause ->
            if(isNotEmpty())append(" <- ")
            append(cause.javaClass.simpleName).append(": ").append(cause.message.orEmpty().take(300))
            cause.stackTrace.take(4).forEach { append(" at ").append(it) }
        }
    })
    fun failure(where: String, error: Throwable) = write("SOURCE_EXCEPTION", "$where type=${error.javaClass.name} ${failure(error)}")
    private const val MAX_FILE_BYTES = 12L * 1024 * 1024
    @Volatile internal var writeFailures = 0L
        private set
    private var file: File? = null

    @Synchronized
    fun init(context: Context) {
        if (file != null) return
        val root = File(context.applicationContext.filesDir, "aura-logs")
        file = File(root, "music-source.log")
    }

    fun write(tag: String, detail: String) {
        val key = tag=="SOURCE_EXCEPTION" || tag=="SOURCE_TEST" || tag=="SOURCE_CAPABILITY" ||
            tag=="SOURCE_FALLBACK" || detail.startsWith("sample ") || detail.startsWith("switch ") ||
            detail.contains(" failed ") || detail.contains("status=4") || detail.contains("status=5")
        AppJournal.source(tag,detail,key)
    }

    @Synchronized internal fun appendBatch(lines:List<String>):Boolean {
        if(lines.isEmpty())return true
        val target=file ?: return false
        return try {
            val bytes=lines.joinToString("\n",postfix="\n").toByteArray(Charsets.UTF_8)
            target.parentFile?.mkdirs()
            if(target.length()+bytes.size>MAX_FILE_BYTES) {
                val old=File(target.parentFile,"music-source.old.log")
                java.nio.file.Files.move(target.toPath(),old.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
            target.appendBytes(bytes)
            true
        } catch(_:Exception) { writeFailures++;false }
    }

    @Synchronized fun read(limitBytes:Int=Int.MAX_VALUE): String = runCatching {
        val target=file ?: return@runCatching ""
        val old=File(target.parentFile,"music-source.old.log")
        readTail(old,target,limitBytes)
    }.getOrDefault("")

    internal fun readTail(old:File, current:File, limit:Int):String {
        var remaining=limit.coerceAtLeast(0)
        val parts=ArrayDeque<String>()
        for(f in listOf(current,old)) {
            if(remaining<=0 || !f.isFile)continue
            java.io.RandomAccessFile(f,"r").use { input ->
                val length=input.length()
                val size=minOf(remaining.toLong(),length).toInt()
                val start=length-size
                val atBoundary=start==0L || run { input.seek(start-1); input.read()==10 }
                input.seek(start)
                val bytes=ByteArray(size)
                input.readFully(bytes)
                val text=String(bytes,Charsets.UTF_8)
                parts.addFirst(if(atBoundary)text else text.substringAfter('\n',""))
                remaining-=size
            }
        }
        return parts.joinToString("")
    }

    @Synchronized
    fun clear() {
        writeFailures=0
        runCatching { file?.let { if (it.exists()) it.delete() } }
        runCatching { file?.let { File(it.parentFile, "music-source.old.log").delete() } }
    }

    fun lifecycle(detail: String) = write("SOURCE_ENGINE", detail)
    fun store(detail: String) = write("SOURCE_STORE", detail)
    fun metadata(detail: String) = write("SOURCE_META", detail)
    fun capability(detail: String) = write("SOURCE_CAPABILITY", detail)
    fun http(detail: String) = write("SOURCE_HTTP", detail)
    fun resolve(detail: String) = write("SOURCE_RESOLVE", detail)
    fun fallback(detail: String) = write("SOURCE_FALLBACK", detail)
    fun update(detail: String) = write("SOURCE_UPDATE", detail)
    fun backup(detail: String) = write("SOURCE_BACKUP", detail)
    fun probe(detail: String) = write("SOURCE_PROBE", detail)
    fun test(detail: String) = write("SOURCE_TEST", detail)
    fun testActivity(detail: String) = write("SOURCE_TEST", detail)
    fun script(level: String, detail: String) = write("SOURCE_CONSOLE", "[$level] $detail")
}
