package btm.m.auraplayer.data

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import btm.m.auraplayer.download.MusicDownloads
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.TimeUnit

internal object AudioQuality {
    val labels=linkedMapOf("master" to "母带", "atmos_plus" to "全景声增强", "atmos" to "全景声", "hires" to "Hi-Res", "wav" to "WAV", "ape" to "APE", "192k" to "192 kbps", "flac24bit" to "无损 FLAC · 24 bit", "flac" to "无损 FLAC", "320k" to "高品质 · 320 kbps", "128k" to "标准 · 128 kbps",
        "super" to "MusicFree · 超高", "high" to "MusicFree · 高", "standard" to "MusicFree · 标准", "low" to "MusicFree · 低")
    private val tiers = listOf(listOf("low"), listOf("128k","standard"), listOf("192k"), listOf("320k","high"),
        listOf("flac","super"), listOf("flac24bit"), listOf("hires"), listOf("wav"), listOf("ape"), listOf("atmos"), listOf("atmos_plus"), listOf("master"))

    // A protected MP4 sample entry can still have a plausible duration, MIME and
    // bitrate. Never publish such a track as a standalone offline audio file.
    fun hasProtectedAudio(file: File): Boolean = java.io.RandomAccessFile(file,"r").use { input ->
        val path = intArrayOf(0x6d6f6f76,0x7472616b,0x6d646961,0x6d696e66,0x7374626c,0x73747364,0x656e6361)
        var budget = 8192
        fun find(start: Long, end: Long, depth: Int): Boolean {
            var pos = start
            while (end-pos >= 8L && budget-- > 0) {
                input.seek(pos)
                val shortSize = input.readInt().toLong() and 0xffffffffL
                val type = input.readInt()
                val size = when (shortSize) {
                    0L -> end-pos
                    1L -> if (end-pos>=16L) input.readLong() else return false
                    else -> shortSize
                }
                val body = input.filePointer
                if (size < body-pos || size > end-pos) return false
                if (type == path[depth]) {
                    if (depth == path.lastIndex) return true
                    // stsd is a FullBox followed by a sample entry count.
                    if (find(body + if (depth==5) 8L else 0L,pos+size,depth+1)) return true
                }
                pos+=size
            }
            return false
        }
        find(0L,input.length(),0)
    }

    fun completeRange(header:String?,size:Long):Boolean {
        if(size<=0)return false
        return header?.trim()?.equals("bytes 0-${size-1}/$size",ignoreCase=true)==true
    }
    fun sameTier(a:String,b:String) = tiers.any { a.lowercase() in it && b.lowercase() in it }
    // Translate only equivalent tiers. Pass the plugin its own declared code, never
    // invent download permission or promote a lower tier to a higher one.
    fun equivalent(request:String?,offered:List<String>):String? {
        if(request==null) return null
        return offered.firstOrNull { it.equals(request,true) } ?: offered.firstOrNull { sameTier(request,it) }
    }
    fun nearest(request: String, offered: Collection<String>): List<String> {
        val wanted = tiers.indexOfFirst { request.lowercase() in it }
        if (wanted < 0) return emptyList()
        val rank = SourceQuality.codeRank(request) ?: return emptyList()
        return offered.filter { SourceQuality.codeRank(it) != null }.distinctBy { it.lowercase() }
            .sortedWith(compareBy<String> { kotlin.math.abs(SourceQuality.codeRank(it)!! - rank) }
                .thenBy { !it.equals(request,true) }.thenBy { !sameTier(it,request) }
                .thenBy { SourceQuality.tieRank(rank, SourceQuality.codeRank(it)!!) }.thenBy { it.lowercase() != "flac" })
    }

    // A request code describes the upstream request, not the encoding received.
    fun measuredLevel(request:String?, ext:String, rate:Long, bits:Int):String? = when {
        request == null -> null
        ext == "flac" && bits >= 24 -> "flac24bit"
        ext == "flac" -> "flac"
        ext in setOf("mp3","m4a","aac","ogg") && rate >= 300000L -> "320k"
        ext in setOf("mp3","m4a","aac","ogg") && rate in 112000L..159999L -> "128k"
        else -> null
    }

    // A valid file may be between two preset tiers. Keep its measured rate
    // separate from the requested code and from the plugin's declared capabilities.
    fun measuredCode(level:String?,ext:String,rate:Long,bits:Int):String? {
        if(level!=null && ext in setOf("mp3","m4a","aac","ogg") && rate in 32000L..1536000L) {
            return when(val kb=(rate+500)/1000) {
                128L -> "128k"
                192L -> "192k"
                320L -> "320k"
                else -> "kbps:$kb"
            }
        }
        return measuredLevel(level,ext,rate,bits)
    }
    fun description(code:String?):String? = labels[code?.lowercase()] ?: code?.takeIf{it.startsWith("kbps:")}
        ?.substringAfter(':')?.toIntOrNull()?.takeIf{it in 32..1536}?.let{"约 $it kbps"}
    fun meetsDownloadFloor(requested:String?,actual:String?):Boolean {
        val required=requested?.let(SourceQuality::codeRank) ?:return true
        return required<3 || (observedRank(actual) ?: -1)>=required
    }
    fun observedRank(code:String?):Int? {
        code ?: return null
        SourceQuality.codeRank(code)?.let{return it}
        if(!code.startsWith("kbps:"))return null
        val n=code.substringAfter(':').toIntOrNull() ?: return null
        return when(n){in 32..111->-1;in 112..159->0;in 160..299->1;in 300..1536->2;else->null}
    }
    fun fileIssue(level:String?,ext:String,rate:Long,bits:Int,expected:Long,duration:Long,flexible:Boolean):String? {
        issue(null,ext,rate,bits,expected,duration)?.let{return it}
        val check=when(level?.lowercase()) { "standard"->"128k"; "high"->"320k"; "super"->"flac"; else->level?.lowercase() }
        if(level!=null && ext in setOf("mp3","m4a","aac","ogg") && rate<32000L)
            return "实际码率过低或无法确认"
        val strict=issue(check,ext,rate,bits,expected,duration) ?: return null
        if(!flexible || level?.lowercase() !in labels || expected<=0L) return strict
        // Relax only the requested quality, never length, recognition or transfer integrity.
        if(ext=="flac" && bits in 16..32)return null
        if(ext in setOf("mp3","m4a","aac","ogg") && rate>=32000L)return null
        return strict
    }
    fun valid(level:String?,ext:String,rate:Long,bits:Int,expected:Long,duration:Long):Boolean {
        return issue(level,ext,rate,bits,expected,duration)==null
    }
    fun issue(level:String?,ext:String,rate:Long,bits:Int,expected:Long,duration:Long):String? {
        if(duration<=0) return "无法读取音频时长"
        val target=if(expected in 1..7200L && kotlin.math.abs(expected*1000-duration)<=3000) expected*1000 else expected
        if(target>0 && kotlin.math.abs(duration-target)>maxOf(3000L,minOf(6000L,target/50)))
            return "时长不符 · 目标 ${target/1000} 秒，收到 ${duration/1000} 秒"
        return when {
            level==null -> null
            level !in labels -> "未知音质"
            level.startsWith("flac") && ext!="flac" -> "收到的文件并非 FLAC"
            level=="flac24bit" && bits<=0 -> "无法确认 FLAC 位深"
            level=="flac24bit" && bits<24 -> "实际位深仅 $bits bit"
            level in listOf("320k","192k","128k") && rate<=0 -> "无法确认实际码率"
            (level=="192k" && rate<160000) || (level=="320k" && rate<300000) || (level=="128k" && rate<112000) -> "实际码率仅 ${rate/1000} kbps"
            else -> null
        }
    }
    // STREAMINFO stores sample rate, bit depth and total samples in a packed 64-bit field.
    fun flacInfo(bytes:ByteArray):Pair<Int,Long>? = flacStream(bytes)?.let { it.bits to it.durationMs }
    data class FlacStream(val bits:Int, val hz:Int, val durationMs:Long)
    fun flacStream(bytes:ByteArray):FlacStream? {
        if(bytes.size<42 || String(bytes,0,4,Charsets.US_ASCII)!="fLaC" || (bytes[4].toInt() and 127)!=0 ||
            bytes[5].toInt()!=0 || bytes[6].toInt()!=0 || bytes[7].toInt()!=34) return null
        val field=java.nio.ByteBuffer.wrap(bytes,18,8).long
        val hz=field ushr 44
        val depth=((field ushr 36) and 31).toInt()+1
        val samples=field and 0xfffffffffL
        return if(hz in 1..655350 && depth>=4) FlacStream(depth, hz.toInt(), samples*1000/hz) else null
    }
    // Some Android extractors report only the first frame's bitrate for VBR.
    // Count complete Layer III frames, never artwork, Xing's claims or trailing tags.
    fun measuredMp3Rate(file: File, duration: Long, rejectBrokenTail:Boolean=false, observedDuration: ((Long) -> Unit)? = null): Long? {
        if (duration <= 0 || file.length() < 12) return null
        return file.inputStream().buffered(65536).use { input ->
            val head = input.readNBytes(10)
            if (head.size != 10) return null
            // A valid ID3v1 footer starts on a frame boundary. Some sources
            // append it to a truncated final frame, hiding the missing bytes.
            val footer=if(rejectBrokenTail && file.length()>=128L) {
                java.io.RandomAccessFile(file,"r").use { stream ->
                    stream.seek(file.length()-128L)
                    stream.readUnsignedByte()==84 && stream.readUnsignedByte()==65 && stream.readUnsignedByte()==71
                }
            } else false
            val tag = String(head, 0, 3, Charsets.US_ASCII) == "ID3"
            if (tag) {
                if ((6..9).any { head[it] < 0 }) return null
                val size = (6..9).fold(0L) { n, i -> n * 128 + head[i] }
                if (size > file.length() - 10 || input.skip(size) != size) return null
            }
            val audioBytes=if(footer)file.length()-128L-(if(tag)10L+(6..9).fold(0L){n,i -> n*128+head[i]} else 0L) else 0L
            val rates1 = intArrayOf(0,32,40,48,56,64,80,96,112,128,160,192,224,256,320)
            val rates2 = intArrayOf(0,8,16,24,32,40,48,56,64,80,96,112,128,144,160)
            val frequencies = intArrayOf(44100,48000,32000)
            val buf = ByteArray(1441)
            var hz = 0
            var frames = 0L
            var bytes = 0L
            var samples = 0L
            while (true) {
                val first = frames == 0L && !tag
                val count = if (first) { head.copyInto(buf); 10 } else input.readNBytes(buf, 0, 4)
                if (count == 0) break
                // Some resolvers append only the last part of a tag after the
                // final frame. Android still reports a normal duration. Reject
                // that candidate before publication and continue with the next.
                if(rejectBrokenTail && frames>=4 && (count<4 || buf[0].toInt()!=-1 || (buf[1].toInt() and 0xe6)!=0xe2)) {
                    val rest=input.readNBytes(128-count)
                    val size=count+rest.size
                    if(size<128){
                        val tail=buf.copyOf(count)+rest
                        if(brokenTail(tail)) throw SourceFailure("MP3 末尾存在不完整的音频帧或标签")
                        break
                    }
                    if(buf[0]==84.toByte() && buf[1]==65.toByte() && buf[2]==71.toByte() && input.read()==-1) break
                    return null
                }
                if (count < 4) return null
                if (buf[0] == 84.toByte() && buf[1] == 65.toByte() && buf[2] == 71.toByte() &&
                    input.readNBytes(125).size == 124) break
                val b = buf[1].toInt() and 255
                val c = buf[2].toInt() and 255
                if (buf[0].toInt() != -1 || (b and 0xe6) != 0xe2) return null
                val version = (b shr 3) and 3
                if (version == 1) return null
                val base = frequencies.getOrNull((c shr 2) and 3) ?: return null
                val frequency = base shr (if (version == 3) 0 else if (version == 2) 1 else 2)
                if (hz != 0 && frequency != hz) return null
                hz = frequency
                val kbps = (if (version == 3) rates1 else rates2).getOrNull(c shr 4) ?: return null
                val span = if (version == 3) 1152 else 576
                val length = (span * 125 * kbps / hz) + ((c shr 1) and 1)
                if (length !in count..buf.size) return null
                if (input.readNBytes(buf,count,length-count) != length-count) {
                    if (rejectBrokenTail && frames>=4) throw SourceFailure("MP3 最后一帧不完整，未保存")
                    return null
                }
                if(footer && overlapsTag(bytes,length,audioBytes))
                    throw SourceFailure("MP3 最后一帧不完整，已拒绝损坏的文件")
                bytes += length
                samples += span
                frames++
            }
            if (frames < 4) return null
            val frameMs = samples * 1000 / hz
            observedDuration?.invoke(frameMs)
            if (observedDuration == null && kotlin.math.abs(frameMs - duration) > maxOf(120L, duration / 100)) null
            else bytes * 8 * hz / samples
        }
    }
    internal fun overlapsTag(offset:Long,length:Int,audioBytes:Long):Boolean =
        offset<audioBytes && length>audioBytes-offset
    internal fun brokenTail(tail:ByteArray):Boolean {
        if(tail.size>=128 || tail.all { it==0.toByte() })return false
        val prefix=String(tail,0,minOf(tail.size,8),Charsets.US_ASCII)
        return !prefix.startsWith("APETAGEX") && !prefix.startsWith("ID3")
    }
    fun fallbackRate(file:File,duration:Long):Long {
        if(duration<=0 || file.length()<10) return 0
        val head=file.inputStream().use { it.readNBytes(10) }
        val skip=if(String(head,0,3,Charsets.US_ASCII)=="ID3")
            (6..9).fold(0L) { n,i -> n*128+(head[i].toInt() and 127) }+10 else 0L
        return (file.length()-skip).coerceAtLeast(0)*8000/duration
    }
}
internal open class SourceFailure(message:String):Exception(message)
private class RoutesExhausted(message: String): SourceFailure(message)
// Per save, not per song candidate. Charge only script resolution, never
// transfer time. Keep a separate reserve for other matching recordings.
internal class DownloadBudget(private val policy:RoutePolicy=RoutePolicy.PLATFORM, private val now:()->Long = { android.os.SystemClock.elapsedRealtime() }) {
    companion object { const val RESOLVE_MS = 11000L }
    private var left=45000L
    private var direct=24000L
    private var probes=8000L
    // Scope refusals to one download and one declared platform. A server may
    // disable a single provider while continuing to serve other catalogues.
    private val refusals = mutableMapOf<Pair<String,String>,String>()
    fun refusal(source: String, platform: String) = refusals[source to platform]
    fun recordFailure(source: String, platform: String, reason: String) {
        if (terminalSourceError(reason)) refusals[source to platform] = reason
    }
    // A transient timeout is not a refusal. Give this provider a second, shorter
    // turn within this transfer without letting every quality consume 11 seconds.
    private val timedOut = mutableMapOf<Pair<String,String>, Int>()
    fun timeoutFor(source:String, platform:String, contenders:Int):Long {
        val previous = timedOut[source to platform] ?: 0
        return when {
            previous >= 2 -> 0L
            previous == 1 -> 3200L
            contenders > 1 -> minOf(6000L, policy.downloadProbeMs(contenders))
            else -> policy.downloadProbeMs(contenders)
        }
    }
    fun noteTimeout(source:String, platform:String) {
        val key = source to platform
        timedOut[key] = 1 + (timedOut[key] ?: 0)
    }
    private var reserve = false
    fun reserveFallback(enabled: Boolean) { reserve = enabled }
    private fun remaining(alternative: Boolean): Long {
        val total = left - if (reserve) 10000L else 0L
        return if (alternative) total else minOf(total, direct - if (reserve) 6000L else 0L)
    }
    private val checked=mutableSetOf<String>()

    suspend fun <T> resolve(alternative:Boolean, probe:String?=null, contenders:Int=1, windowMs:Long=Long.MAX_VALUE, block:suspend ()->T):T? {
        currentCoroutineContext().ensureActive()
        if (probe!=null && !checked.add(probe)) return null
        val cap=if (probe!=null) minOf(3500L,probes) else policy.downloadProbeMs(contenders)
        val limit=minOf(cap, remaining(alternative),windowMs)
        if (limit<=0L) return null
        val start=now()
        return try { withTimeoutOrNull(limit) { block() } }
            catch(e:CancellationException) { throw e }
            catch(_:Exception) { null }
            finally {
                val cost=(now()-start).coerceAtLeast(0L)
                left-=cost
                if (!alternative) direct-=cost
                if (probe!=null) probes-=cost
            }
    }
    fun exhausted(alternative:Boolean)=remaining(alternative)<=0L
}

internal object AuthorizedAudio {
    private val client by lazy { FusionScript.audioClient.newBuilder().callTimeout(3,TimeUnit.MINUTES).readTimeout(25,TimeUnit.SECONDS).build() }
    private suspend fun fetch(link:String,file:File,maxBytes:Long,song:Song,quality:String?,flexible:Boolean,progress:(String)->Unit,measured:(String?)->Unit,window:DownloadSelection.Window?,allowCleartext:Boolean=false,requestHeaders:AudioRequestHeaders?=null):String {
        val allowed=FusionScript.httpsAllowed(link) || (allowCleartext && FusionScript.httpMediaAllowed(link))
        if(!allowed) throw SourceFailure("音频地址不可用，请检查音源返回的链接或使用公开 HTTPS 直链")
        val task=currentCoroutineContext().job
        val request=okhttp3.Request.Builder().url(link).apply {
            if(allowCleartext) header(FusionScript.CLEAR_HTTP_HEADER,"1")
            requestHeaders?.values.orEmpty().forEach { (name, value) -> header(name, value) }
        }.build()
        val call=client.newCall(request)
        val hook=CoroutineScope(currentCoroutineContext()).launch(Dispatchers.Default,start=CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            call.execute().use { response ->
                val body=requireNotNull(response.body)
                val size=body.contentLength()
                if(response.code!=200 && !(response.code==206 && AudioQuality.completeRange(response.header("Content-Range"),size)))
                    throw SourceFailure("音频请求失败或仅返回片段 · HTTP ${response.code}")
                if(size>maxBytes) throw SourceFailure("音频超过单文件保护上限")
                if(!SourceRoute.plausible(response.peekBody(4096).bytes(),size,song.duration,if(flexible)null else quality))
                    throw SourceFailure("音频头、时长或文件大小异常，已跳过此来源")
                // A not-yet-created relay target reports zero usable bytes on Android.
                val directory = file.absoluteFile.parentFile ?: throw StorageFailure()
                if(!directory.isDirectory || directory.usableSpace < maxOf(1024*1024L,size*2)) throw StorageFailure()
                task.ensureActive()
                window?.transferStarted()
                body.byteStream().use { input -> file.outputStream().use { out ->
                    val buf=ByteArray(65536);var total=0L;var last=0L
                    while(true) {
                        task.ensureActive()
                        val n=input.read(buf);if(n<0)break
                        total+=n;require(total<=maxBytes)
                        val now=android.os.SystemClock.elapsedRealtime()
                        if(now-last>=300L) {
                            last=now
                            progress(if(size>0) "下载中 · ${total*100/size}%" else "下载中 · ${total/1024} KB")
                        }
                        try { out.write(buf,0,n) } catch(_:java.io.IOException){ throw StorageFailure() }
                    }
                    require(total>256 && (size<0 || size==total))
                } }
            }
        } finally { hook.cancel() }
        task.ensureActive()
        progress("校验时长和音质")
        val verified=verifyStagedAudio(file,song.duration,quality,flexible)
        measured(verified.measured)
        return verified.extension
    }
    private class StorageFailure:Exception()
    private data class Staged(val file: File, val extension: String, val source: FusionScript.Source?, val track: Song, val requested: String?)
    // Only network/format failures advance to another provider. Publishing is never retried.
    suspend fun stage(app:Context,song:Song,file:File,url:String?,quality:String?,relay:Boolean=false, alternative:Boolean=false, allowed:()->Boolean={true}, progress:(String)->Unit={}, budget:DownloadBudget=DownloadBudget(), grants:Set<String> = emptySet(), measured:(String?)->Unit={}, tried:MutableSet<String> = hashSetOf(), window:DownloadSelection.Window? = null, origin:Song=song, only:FusionScript.Source?=null, contenders:Int=1, chosen:(FusionScript.Source)->Unit={}):String = withContext(Dispatchers.IO) {
        val lane=FusionScript.lane(song,if(relay)"relay" else "save:"+quality)
        val ordered = if (only == null) FusionScript.ordered(app,song,quality) else listOf(only)
        val candidates=if(url!=null) emptyList() else ordered.filter { source ->
            val known=FusionScript.cachedLevels(song,source,grants)
            source.key !in tried &&
                (known==null || if(relay)known.isNotEmpty() else AudioQuality.equivalent(quality,known)!=null)
        }
        val sources=if(url!=null) listOf(null) else candidates
        var reason="没有音源提供所选音质，请检查「音源与插件」或更换音质"
        var attempted=0
        for(source in sources) {
            if (budget.exhausted(alternative)) {
                reason="音源解析超时，请重试或检查音源健康情况"
                break
            }
            ensureActive()
            if (!allowed()) throw SourceFailure("来源或平台设置已更改")
            if (source != null) {
                val refusal = budget.refusal(source.key, FusionScript.platform(song))
                if (refusal != null) {
                    if (attempted == 0) reason = refusal
                    continue
                }
            }
            val levels=if(source==null) emptyList() else FusionScript.cachedLevels(song,source,grants)
                ?: budget.resolve(alternative,source.key) {
                    FusionScript.qualities(app,song,source)
                    FusionScript.cachedLevels(song,source,grants)
                } ?: continue
            val level=if(relay) listOf("128k","standard","320k","low").firstOrNull { it in levels } ?: continue else if(source==null) quality else AudioQuality.equivalent(quality,levels) ?: continue
            val remainingSources = maxOf(1, candidates.size - attempted, contenders)
            val sourceWindow = source?.let { budget.timeoutFor(it.key,FusionScript.platform(song),remainingSources) } ?: Long.MAX_VALUE
            if (sourceWindow==0L) { if (attempted==0) reason="音源连续两次响应超时，请稍后重试"; continue }
            if (source != null && !tried.add(source.key)) continue
            // Capability inspection is not an audio request.
            progress(if(source==null) "连接音频地址" else "匹配 · ${source.name}")
            MusicSourceLog.resolve("download stage song=${song.title.take(60)} source=${source?.name ?: "直链"} quality=$quality level=$level tried=${source?.key.orEmpty()}")
            attempted++
            try {
                val routeStarted=android.os.SystemClock.elapsedRealtime()
                var launched=false
                var issue:String?=null
                val resolved = if (url != null) null else budget.resolve(alternative,contenders=remainingSources,windowMs=sourceWindow) {
                    FusionScript.forDownload(app,song,requireNotNull(source),requireNotNull(level),grants,note={ if(issue==null)issue=it },onStart={launched=true;FusionScript.began(lane,requireNotNull(source))})
                }
                val link = url ?: resolved?.uri
                ensureActive()
                if (!allowed()) throw SourceFailure("来源或平台设置已更改")
                if(link==null) {
                    val elapsed = android.os.SystemClock.elapsedRealtime() - routeStarted
                    if (source!=null && launched && issue==null && elapsed >= sourceWindow-50L) {
                        budget.noteTimeout(source.key,FusionScript.platform(song))
                        issue="取址超时，耗时 $elapsed ms"
                    }
                    MusicSourceLog.resolve("download resolve failed song=${song.title.take(60)} source=${source?.name ?: "直链"} quality=$quality reason=${issue?.take(120).orEmpty()}")
                    // A queued renderer timeout gives no evidence about the script.
                    if (!launched && source!=null) tried.remove(source.key)
                    if (source != null) budget.recordFailure(source.key, FusionScript.platform(song), issue.orEmpty())
                    if (launched && !budget.exhausted(alternative)) source?.let { FusionScript.outcome(app,song,it,"download:"+level,false) }
                    if(attempted==1) reason=issue ?: if(!launched)"音源引擎忙，未开始请求"
                        else "音源未返回可用的完整音频地址，请尝试其他音质"
                    continue
                }
                source?.let { FusionScript.rememberDelay(app,song,it,"download:"+level,routeStarted) }
                try {
                    val ext=fetch(link,file,if(relay)12582912L else 268435456L,song,level,source!=null && !relay && song.duration>0,progress,measured,window,source!=null && source.httpConsent && SourceRepair.supportsHttp(source),resolved?.audioRequest)
                    MusicSourceLog.resolve("download ok song=${song.title.take(60)} source=${source?.name ?: "直链"} quality=$quality ext=$ext")
                    if(relay && ext!="mp3") throw SourceFailure("接力需要 MP3")
                    if(source!=null && source !in FusionScript.sources(app)) continue
                    if(source!=null){FusionScript.won(lane);chosen(source)}
                    return@withContext ext
                } catch(e:CancellationException){ throw e } catch(_:StorageFailure){throw SourceFailure("无法写入缓存，请检查存储空间和目录权限")}
                catch(e:SourceFailure){reason=e.message.orEmpty()}
                catch(_:java.io.IOException){reason="音频连接失败或传输不完整"}
                catch(_:Exception){reason="文件超限或不是可用音频"}
                ensureActive()
            } catch (cancelled: CancellationException) {
                source?.let { tried.remove(it.key) }
                throw cancelled
            }
            source?.let { FusionScript.outcome(app,song,it,"download:"+level,false) }
        }
        throw RoutesExhausted(reason)
    }
    suspend fun save(app:Context,song:Song,url:String?,quality:String?,alternatives:suspend ()->List<Song> = {emptyList()},allowed:(Song)->Boolean={true},grants:Set<String> = emptySet(), onLevel:(String)->Unit={},stagedResult:((File,String,String?)->Unit)?=null,progress:(String)->Unit={})=withContext(Dispatchers.IO) {
        val temporary=File.createTempFile("authorized-",".part",app.cacheDir)
        val scratch = mutableListOf(temporary)
        var selected = temporary
        try {
            var source:FusionScript.Source?=null
            val policy=RoutePolicy.get(app)
            val budget=DownloadBudget(policy)
            var input = song
            var received: String? = null
            var used: String? = null
            var order:List<String> = emptyList()
            var otherRows: List<Song>? = null
            suspend fun matches(): List<Song> = otherRows ?: alternatives()
                .distinctBy(Song::key).filterNot { it.key == song.key }.also { otherRows = it }

            val tried = mutableMapOf<String,MutableSet<String>>()
            suspend fun fetchOne(file: File, track: Song, level: String?, window: DownloadSelection.Window? = null,
                                 only: FusionScript.Source? = null, contenders: Int = 1): DownloadSelection.Pick<Staged> {
                var owner: FusionScript.Source? = null
                var actual: String? = null
                val ext = stage(app,track.copy(duration=song.duration),file,url,level,
                    alternative=track.key != song.key,budget=budget,origin=song,grants=grants,allowed={ allowed(track) },
                    progress=progress,window=window,only=only,contenders=contenders,tried=tried.getOrPut(track.key+"|"+level) { hashSetOf() },measured={actual=it}) { owner=it }
                return DownloadSelection.Pick(Staged(file,ext,owner,track,level),actual)
            }
            suspend fun resolve(): String {
                if (url != null || quality == null) {
                    val direct = fetchOne(temporary, song, quality)
                    received = direct.measured
                    source = direct.value.source
                    used = direct.value.requested
                    return direct.value.extension
                }
                val enabled = FusionScript.ordered(app, song, quality).distinctBy { it.key }
                order=enabled.map { it.key }
                val prior=if(policy==RoutePolicy.SMART)SourceHealth.live.lastDownload(song,quality,order) else null
                val available=if(prior==null)enabled else enabled.sortedBy { it.key!=prior.source }
                val declared = available.associateWith { FusionScript.downloadCapabilities(app, it) }
                val origin = MixRank.source(song)
                val levels = AudioQuality.nearest(quality, AudioQuality.labels.keys)
                    .filter { AudioQuality.meetsDownloadFloor(quality,it) }
                    .distinctBy { code -> AudioQuality.labels.keys.first { AudioQuality.sameTier(it, code) } }
                val canMatch = app.getSharedPreferences("fusion.tools",0).getBoolean("match",true) &&
                    song.album.isNotBlank() && song.duration > 0L
                val rotate = policy == RoutePolicy.SMART && available.size >= 8 && !song.vip && canMatch
                var last: RoutesExhausted? = null
                // One turn per source, covering its original and verified alternate
                // catalogue IDs. Never run a later plugin just because it supports
                // the original platform. A direct hit does not need a network search.
                suspend fun attemptLevel(file: File, level: String,
                                         window: DownloadSelection.Window? = null): DownloadSelection.Pick<Staged>? {
                    for ((i,plugin) in available.withIndex()) {
                        currentCoroutineContext().ensureActive()
                        if (!allowed(song)) throw SourceFailure("来源或平台设置已更改")
                        if (budget.exhausted(true)) break
                        if (plugin !in FusionScript.ordered(app, song, level)) continue
                        val contenders = available.size - i
                        fun eligible(row: Song): Boolean {
                            if (!SourceHealth.live.accepted(plugin.key,song,row) || plugin.key in tried[row.key+"|"+level].orEmpty()) return false
                            val known = FusionScript.cachedLevels(row,plugin,grants)
                            return known == null || AudioQuality.equivalent(level,known) != null
                        }
                        suspend fun attempt(row: Song, transfer: DownloadSelection.Window?): DownloadSelection.Pick<Staged>? {
                            if (!allowed(row) || budget.exhausted(row.key != song.key) || !eligible(row)) return null
                            return try {
                                fetchOne(file,row,level,transfer,plugin,contenders)
                            } catch (e: RoutesExhausted) {
                                last = e
                                null
                            }
                        }
                        if(canMatch && prior?.source==plugin.key && prior.track.key!=song.key &&
                            level==quality && MixRank.source(prior.track) in FusionScript.downloadTargets(
                                declared[plugin],origin,nativeSources,level,true)) {
                            attempt(prior.track,window)?.let { return it }
                        }
                        if (eligible(song)) {
                            val original = if (window == null && rotate && contenders > 1)
                                DownloadSelection.initial(3900L) { attempt(song,this) }
                            else attempt(song,window)
                            if (original != null) return original
                        }
                        if (!canMatch || budget.exhausted(true)) continue
                        val targets = FusionScript.downloadTargets(declared[plugin], origin, nativeSources, level, true)
                        if (targets.isEmpty()) continue
                        if (otherRows == null) progress("核对其他平台的同版录音")
                        val rows = matches().filter { MixRank.source(it) in targets && allowed(it) && eligible(it) }
                        if (window != null) {
                            for (row in rows) attempt(row,window)?.let { return it }
                        } else {
                            DownloadSelection.round(rows, if (rotate) 3250L else 7000L) { row ->
                                attempt(row,this)
                            }?.let { return it }
                        }
                    }
                    return null
                }

                for (level in levels) {
                    budget.reserveFallback(level == quality && available.any { src ->
                        levels.drop(1).any { AudioQuality.equivalent(it,FusionScript.cachedLevels(song,src,grants).orEmpty()) != null } ||
                            (src.key in grants && canMatch)
                    })
                    val first = attemptLevel(temporary, level) ?: continue
                    // A validated response keeps its file and provenance while the
                    // optional refinement probes for a closer measured encoding.
                    val result = DownloadSelection.refine(quality,level,first,timeoutMs=policy.refineMs()) {
                        val other = File.createTempFile("quality-",".part",app.cacheDir)
                        scratch.add(other)
                        try {
                            attemptLevel(other,level,this) ?: run {
                                val offered = available.flatMap { plugin ->
                                    FusionScript.cachedLevels(first.value.track,plugin,grants).orEmpty()
                                }
                                val near = DownloadSelection.nearerTier(quality,level,first.measured,offered)
                                if (near == null) null else attemptLevel(other,near,this)
                            }
                        } catch (_: java.io.IOException) { null }
                          catch (e: SourceFailure) {
                            if (!allowed(song)) throw e
                            null
                        }
                    }
                    if(!AudioQuality.meetsDownloadFloor(quality,result.measured))continue
                    input = result.value.track
                    selected = result.value.file
                    used = result.value.requested
                    source = result.value.source
                    received = result.measured
                    return result.value.extension
                }
                throw (last ?: RoutesExhausted("没有可保存的完整音频"))
            }
            val ext = resolve()
            if(!AudioQuality.meetsDownloadFloor(quality,received))throw SourceFailure("未取得所选音质，已取消保存")
            fun validate() {
                if (!allowed(input) || source?.let { it !in FusionScript.sources(app) } == true)
                    throw SourceFailure("来源或平台设置已更改，未发布文件")
            }
            validate()
            if (stagedResult != null) {
                stagedResult(selected,ext,received)
                return@withContext
            }
            progress("写入本地音乐库")
            val mime=when(ext){"mp3"->"audio/mpeg";"m4a"->"audio/mp4";else->"audio/$ext"}
            val resolver=app.contentResolver
            val task=currentCoroutineContext().job
            task.ensureActive()
            val name=(song.artist+" - "+song.title).replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""),"_").take(68)
            val values=ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME,"$name.$ext"); put(MediaStore.Audio.Media.MIME_TYPE,if(ext=="ogg") "audio/ogg" else mime)
                put(MediaStore.Audio.Media.RELATIVE_PATH,"Music/听川/");put(MediaStore.Audio.Media.IS_PENDING,1)
            }
            val collection=MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val title=MediaStore.Audio.Media.DISPLAY_NAME
            fun alternate() = "$name - ${java.util.UUID.randomUUID().toString().take(10)}.$ext"
            // Some providers resolve collisions on insert, others only when releasing IS_PENDING.
            val uri = try { resolver.insert(collection,values) } catch (_: IllegalStateException) { null }
                ?: resolver.insert(collection,values.apply { put(title,alternate()) })
                ?: throw SourceFailure("无法创建本地音乐文件，请检查存储空间")
            var storedName=values.getAsString(title)
            try {
                checkNotNull(resolver.openOutputStream(uri)).use { output -> selected.inputStream().use { it.copyTo(output) } }
                task.ensureActive()
                validate()
                val publish=ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING,0) }
                try {
                    check(resolver.update(uri,publish,null,null)==1)
                } catch (_: IllegalStateException) {
                    task.ensureActive()
                    validate()
                    storedName=alternate()
                    publish.put(title,storedName)
                    if(resolver.update(uri,publish,null,null)!=1) throw SourceFailure("无法写入本地音乐库")
                }
            } catch(e:Exception) { resolver.delete(uri,null,null);throw e }
            used?.let { level ->
                // Attribute success to the request that worked, never invent a
                // capability in another protocol from the received codec.
                source?.let { plugin ->
                    FusionScript.recorded(app,input,plugin,level,received)
                    if(quality!=null && received?.let { AudioQuality.sameTier(quality,it) }==true)
                        SourceHealth.live.saved(song,quality,plugin.key,input,order)
                }
                onLevel(received.orEmpty())
            }
            MusicDownloads.markDownloaded(app,song.copy(fileName=runCatching {
                resolver.query(uri,arrayOf(title),null,null,null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull() ?: storedName),"file:${uri.lastPathSegment}",uri.toString(),
                measured=received,sourceName=source?.name ?: "自定义地址",sourcePlatform=MixRank.source(input))
        } finally { scratch.forEach { it.delete() } }
    }
}
