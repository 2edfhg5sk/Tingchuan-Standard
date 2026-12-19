package btm.m.auraplayer.data

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever as Metadata
import android.provider.MediaStore
import btm.m.auraplayer.download.MusicDownloads
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.TimeUnit

internal object AudioQuality {
    val labels=linkedMapOf("flac24bit" to "无损 FLAC · 24 bit", "flac" to "无损 FLAC", "320k" to "高品质 · 320 kbps", "128k" to "标准 · 128 kbps",
        "super" to "MusicFree · 超高", "high" to "MusicFree · 高", "standard" to "MusicFree · 标准", "low" to "MusicFree · 低")
    private val tiers = listOf(listOf("low"), listOf("128k","standard"), listOf("320k","high"),
        listOf("flac","super"), listOf("flac24bit"))

    fun completeRange(header:String?,size:Long):Boolean {
        if(size<=0)return false
        return header?.trim()?.equals("bytes 0-${size-1}/$size",ignoreCase=true)==true
    }
    fun sameTier(a:String,b:String) = tiers.any { a in it && b in it }
    // Translate only equivalent tiers. Pass the plugin its own declared code, never
    // invent download permission or promote a lower tier to a higher one.
    fun equivalent(request:String?,offered:List<String>):String? {
        if(request==null) return null
        return offered.firstOrNull { it==request } ?: offered.firstOrNull { sameTier(request,it) }
    }
    fun nearest(request: String, offered: Collection<String>): List<String> {
        val wanted = tiers.indexOfFirst { request in it }
        if (wanted < 0) return emptyList()
        return tiers.indices.sortedWith(compareBy<Int> { kotlin.math.abs(it-wanted) }.thenBy { it })
            .flatMap { tiers[it].sortedBy { level -> level != request } }.filter { it in offered }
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
                320L -> "320k"
                else -> "kbps:$kb"
            }
        }
        return measuredLevel(level,ext,rate,bits)
    }
    fun description(code:String?):String? = labels[code] ?: code?.takeIf{it.startsWith("kbps:")}
        ?.substringAfter(':')?.toIntOrNull()?.takeIf{it in 32..1536}?.let{"约 $it kbps"}
    fun observedRank(code:String?):Int? {
        code ?: return null
        SourceQuality.codeRank(code)?.let{return it}
        if(!code.startsWith("kbps:"))return null
        val n=code.substringAfter(':').toIntOrNull() ?: return null
        return when(n){in 32..111->-1;in 112..159->0;in 160..299->1;in 300..1536->2;else->null}
    }
    fun fileIssue(level:String?,ext:String,rate:Long,bits:Int,expected:Long,duration:Long,flexible:Boolean):String? {
        issue(null,ext,rate,bits,expected,duration)?.let{return it}
        val check=when(level) { "standard"->"128k"; "high"->"320k"; "super"->"flac"; else->level }
        if(level!=null && ext in setOf("mp3","m4a","aac","ogg") && rate<32000L)
            return "实际码率过低或无法确认"
        val strict=issue(check,ext,rate,bits,expected,duration) ?: return null
        if(!flexible || level !in labels || expected<=0L) return strict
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
            level in listOf("320k","128k") && rate<=0 -> "无法确认实际码率"
            (level=="320k" && rate<300000) || (level=="128k" && rate<112000) -> "实际码率仅 ${rate/1000} kbps"
            else -> null
        }
    }
    // STREAMINFO stores sample rate, bit depth and total samples in a packed 64-bit field.
    fun flacInfo(bytes:ByteArray):Pair<Int,Long>? {
        if(bytes.size<42 || String(bytes,0,4,Charsets.US_ASCII)!="fLaC" || (bytes[4].toInt() and 127)!=0 ||
            bytes[5].toInt()!=0 || bytes[6].toInt()!=0 || bytes[7].toInt()!=34) return null
        val field=java.nio.ByteBuffer.wrap(bytes,18,8).long
        val hz=field ushr 44
        val depth=((field ushr 36) and 31).toInt()+1
        val samples=field and 0xfffffffffL
        return if(hz in 1..655350 && depth>=4) depth to (samples*1000/hz) else null
    }
    // Some Android extractors report only the first frame's bitrate for VBR.
    // Count complete Layer III frames, never artwork, Xing's claims or trailing tags.
    fun measuredMp3Rate(file: File, duration: Long, rejectBrokenTail:Boolean=false): Long? {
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
                if (length !in count..buf.size || input.readNBytes(buf,count,length-count) != length-count) return null
                if(footer && overlapsTag(bytes,length,audioBytes))
                    throw SourceFailure("MP3 最后一帧不完整，已拒绝损坏的文件")
                bytes += length
                samples += span
                frames++
            }
            if (frames < 4 || kotlin.math.abs(samples * 1000 / hz - duration) > maxOf(120L, duration / 100)) null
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
    private var reserve = false
    fun reserveFallback(enabled: Boolean) { reserve = enabled }
    private fun remaining(alternative: Boolean): Long {
        val total = left - if (reserve) 10000L else 0L
        return if (alternative) total else minOf(total, direct - if (reserve) 6000L else 0L)
    }
    private val checked=mutableSetOf<String>()

    suspend fun <T> resolve(alternative:Boolean, probe:String?=null, contenders:Int=1, block:suspend ()->T):T? {
        currentCoroutineContext().ensureActive()
        if (probe!=null && !checked.add(probe)) return null
        val cap=if (probe!=null) minOf(3500L,probes) else policy.downloadProbeMs(contenders)
        val limit=minOf(cap, remaining(alternative))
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
    private suspend fun fetch(link:String,file:File,maxBytes:Long,song:Song,quality:String?,flexible:Boolean,progress:(String)->Unit,measured:(String?)->Unit,window:DownloadSelection.Window?):String {
        if(!FusionScript.permitted(link)) throw SourceFailure("请使用公开 HTTPS 音频直链")
        val task=currentCoroutineContext().job
        val call=client.newCall(okhttp3.Request.Builder().url(link).build())
        val hook=CoroutineScope(currentCoroutineContext()).launch(Dispatchers.Default,start=CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            call.execute().use { response ->
                val body=requireNotNull(response.body)
                val size=body.contentLength()
                if(response.code!=200 && !(response.code==206 && AudioQuality.completeRange(response.header("Content-Range"),size)))
                    throw SourceFailure("音频请求失败或仅返回片段 · HTTP ${response.code}")
                require(size<=maxBytes)
                if(!SourceRoute.plausible(response.peekBody(64).bytes(),size,song.duration,if(flexible)null else quality))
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
        val r=Metadata()
        try {
            r.setDataSource(file.path)
            fun field(key:Int)=r.extractMetadata(key).orEmpty()
            require(field(Metadata.METADATA_KEY_HAS_AUDIO)=="yes" && field(Metadata.METADATA_KEY_HAS_VIDEO)!="yes")
            val ext=when(field(Metadata.METADATA_KEY_MIMETYPE).lowercase()) {
                "audio/mpeg","audio/mp3"->"mp3";"audio/flac","audio/x-flac"->"flac";"audio/mp4","audio/m4a","audio/x-m4a"->"m4a"
                "audio/ogg","application/ogg"->"ogg";"audio/x-wav","audio/wav"->"wav";"audio/aac","audio/aac-adts"->"aac";else->error("format")
            }
            val info=if(ext=="flac") file.inputStream().use { AudioQuality.flacInfo(it.readNBytes(42)) } else null
            val duration=info?.second?.takeIf { it>0 } ?: field(Metadata.METADATA_KEY_DURATION).toLongOrNull() ?: 0L
            val bits=info?.first ?: field(Metadata.METADATA_KEY_BITS_PER_SAMPLE).toIntOrNull() ?: 0
            val rate=(if(ext=="mp3") AudioQuality.measuredMp3Rate(file,duration,rejectBrokenTail=true) else null)
                ?: field(Metadata.METADATA_KEY_BITRATE).toLongOrNull()?.takeIf { it>0 }
                ?: if(ext=="mp3") AudioQuality.fallbackRate(file,duration) else 0L
            AudioQuality.fileIssue(quality,ext,rate,bits,song.duration,duration,flexible)?.let { throw SourceFailure(it) }
            measured(AudioQuality.measuredCode(quality,ext,rate,bits))
            return ext
        } finally { r.release() }
    }
    private class StorageFailure:Exception()
    private data class Staged(val file: File, val extension: String, val source: FusionScript.Source?, val track: Song, val requested: String?)
    // Only network/format failures advance to another provider. Publishing is never retried.
    suspend fun stage(app:Context,song:Song,file:File,url:String?,quality:String?,relay:Boolean=false, alternative:Boolean=false, allowed:()->Boolean={true}, progress:(String)->Unit={}, budget:DownloadBudget=DownloadBudget(), grants:Set<String> = emptySet(), measured:(String?)->Unit={}, tried:MutableSet<String> = hashSetOf(), window:DownloadSelection.Window? = null, origin:Song=song, chosen:(FusionScript.Source)->Unit={}):String = withContext(Dispatchers.IO) {
        val lane=FusionScript.lane(song,if(relay)"relay" else "save:"+quality)
        val candidates=if(url!=null) emptyList() else FusionScript.ordered(app,song,quality).filter { source ->
            val known=FusionScript.cachedLevels(song,source,grants)
            source.key !in tried && (!alternative || source.kind!="MusicFree") &&
                (known==null || if(relay)known.isNotEmpty() else AudioQuality.equivalent(quality,known)!=null)
        }.sortedBy { source ->
            val known=FusionScript.cachedLevels(song,source,grants)
            when { known==null -> 1; relay && known.isNotEmpty() || AudioQuality.equivalent(quality,known)!=null -> 0; else -> 2 }
        }
        val sources=if(url!=null) listOf(null) else FusionScript.schedule(app,ScheduleStore.ruleTrack(app,song,origin,true),lane,candidates,save=true,level=quality)
        var reason="没有音源提供所选音质，请检查「音源与插件」或更换音质"
        var attempted=0
        for(source in sources) {
            if (budget.exhausted(alternative)) {
                reason="音源解析超时，请重试或检查音源健康情况"
                break
            }
            ensureActive()
            if (!allowed()) throw SourceFailure("来源或平台设置已更改")
            if (alternative && source?.kind == "MusicFree") continue
            val levels=if(source==null) emptyList() else FusionScript.cachedLevels(song,source,grants)
                ?: budget.resolve(alternative,source.key) {
                    FusionScript.qualities(app,song,source)
                    FusionScript.cachedLevels(song,source,grants)
                } ?: continue
            val level=if(relay) listOf("128k","standard","320k","low").firstOrNull { it in levels } ?: continue else if(source==null) quality else AudioQuality.equivalent(quality,levels) ?: continue
            if (source != null && !tried.add(source.key)) continue
            // Capability inspection is not an audio request.
            progress(if(source==null) "连接音频地址" else "匹配 · ${source.name}")
            attempted++
            try {
                val routeStarted=android.os.SystemClock.elapsedRealtime()
                var launched=false
                var issue:String?=null
                val link=url ?: budget.resolve(alternative,contenders=candidates.size-attempted+1) {
                    FusionScript.forDownload(app,song,requireNotNull(source),requireNotNull(level),grants,note={ if(issue==null)issue=it },onStart={launched=true;FusionScript.began(lane,requireNotNull(source))})?.uri
                }
                ensureActive()
                if (!allowed()) throw SourceFailure("来源或平台设置已更改")
                if(link==null) {
                    // A queued renderer timeout gives no evidence about the script.
                    if (!launched && source!=null) tried.remove(source.key)
                    if (launched && !budget.exhausted(alternative)) source?.let { FusionScript.outcome(app,song,it,"download:"+level,false) }
                    if(attempted==1) reason=issue ?: if(!launched)"音源引擎忙，未开始请求"
                        else "音源未返回可用的完整音频地址，请尝试其他音质"
                    continue
                }
                source?.let { FusionScript.rememberDelay(app,song,it,"download:"+level,routeStarted) }
                try {
                    val ext=fetch(link,file,if(relay)12582912L else 268435456L,song,level,source!=null && !relay && song.duration>0,progress,measured,window)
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
    suspend fun save(app:Context,song:Song,url:String?,quality:String?,alternatives:suspend ()->List<Song> = {emptyList()},allowed:(Song)->Boolean={true},grants:Set<String> = emptySet(), onLevel:(String)->Unit={},progress:(String)->Unit={})=withContext(Dispatchers.IO) {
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
            var otherRows: List<Song>? = null
            suspend fun matches(): List<Song> = otherRows ?: alternatives()
                .distinctBy(Song::key).filterNot { it.key == song.key }.also { otherRows = it }

            val tried = mutableMapOf<String,MutableSet<String>>()
            suspend fun fetchOne(file: File, track: Song, level: String?, window: DownloadSelection.Window? = null): DownloadSelection.Pick<Staged> {
                var owner: FusionScript.Source? = null
                var actual: String? = null
                val ext = stage(app,track.copy(duration=song.duration),file,url,level,
                    alternative=track.key != song.key,budget=budget,origin=song,grants=grants,allowed={ allowed(track) },
                    progress=progress,window=window,tried=tried.getOrPut(track.key+"|"+level) { hashSetOf() },measured={actual=it}) { owner=it }
                return DownloadSelection.Pick(Staged(file,ext,owner,track,level),actual)
            }
            suspend fun prepare(row: Song, level: String?, initial: DownloadSelection.Pick<Staged>? = null): String {
                val first = initial ?: fetchOne(temporary,row,level)
                var attempt = 0
                val result = if (url != null || first.value.source == null) first else
                    DownloadSelection.refine(quality,level,first,timeoutMs=policy.refineMs()) {
                        // If an enabled service returned the wrong encoding, try an independent
                        // match before exhausting the rest of the same upstream aliases.
                        val destination = if (attempt++ == 0) {
                            withTimeoutOrNull(3500L) { matches().firstOrNull {
                                it.key != row.key && !it.vip && allowed(it) &&
                                    FusionScript.sources(app).any { src ->
                                        src.ready && src.kind != "MusicFree" &&
                                            AudioQuality.equivalent(level,FusionScript.cachedLevels(it,src,grants).orEmpty())!=null
                                    }
                            } } ?: row
                        } else row
                        if (budget.exhausted(destination.key != song.key)) return@refine null
                        progress("已保留 "+(AudioQuality.description(first.measured) ?: "可用版本")+"，正在匹配更接近的音质")
                        try {
                            val other = File.createTempFile("quality-",".part",app.cacheDir)
                            scratch.add(other)
                            try {
                                fetchOne(other,destination,level,this)
                            } catch (e: RoutesExhausted) {
                                if (destination.key != row.key) {
                                    try { return@refine fetchOne(other,row,level,this) }
                                    catch (_: RoutesExhausted) { /* try a closer declared tier below */ }
                                }
                                val offered = FusionScript.sources(app).flatMap { src ->
                                    FusionScript.cachedLevels(row,src,grants).orEmpty()
                                }
                                val next = DownloadSelection.nearerTier(quality,level,first.measured,offered)
                                    ?: return@refine null
                                fetchOne(other,row,next,this)
                            }
                        } catch (_: RoutesExhausted) { null }
                          catch (_: java.io.IOException) { null }
                          catch (e: SourceFailure) {
                            if (!allowed(row)) throw e
                            null
                        }
                    }
                input = result.value.track
                selected = result.value.file
                used = result.value.requested
                source = result.value.source
                received = result.measured
                return result.value.extension
            }
            suspend fun resolve(): String {
                if (url != null || quality == null) return prepare(song, quality)
                val available = FusionScript.ordered(app,song,quality)
                var last: RoutesExhausted? = null
                val levels = AudioQuality.nearest(quality,AudioQuality.labels.keys).distinctBy { code -> AudioQuality.labels.keys.first { AudioQuality.sameTier(it,code) } }
                for (level in levels) {
                    tried.clear()
                    budget.reserveFallback(level == quality && available.any { src ->
                        levels.drop(1).any { AudioQuality.equivalent(it,FusionScript.cachedLevels(song,src,grants).orEmpty())!=null } ||
                            (src.key in grants && src.kind != "MusicFree")
                    })
                    if (!allowed(song)) throw SourceFailure("来源或平台设置已更改")
                    var resumeOriginal=false
                    val rotate=policy==RoutePolicy.SMART && available.size>=8 && !song.vip &&
                        app.getSharedPreferences("fusion.tools",0).getBoolean("match",true)
                    if (!budget.exhausted(false) && (level == quality ||
                            available.any { AudioQuality.equivalent(level,FusionScript.cachedLevels(song,it,grants).orEmpty())!=null })) {
                        try {
                            if(!rotate) return prepare(song,level)
                            val first=DownloadSelection.initial(3900L) {
                                try { fetchOne(temporary,song,level,this) }
                                catch(e:RoutesExhausted) { last=e; null }
                            }
                            if(first!=null) return prepare(song,level,first)
                            resumeOriginal=!budget.exhausted(false)
                        } catch (e: RoutesExhausted) { last = e }
                    }
                    if (otherRows == null) progress("核对其他平台的同版录音")
                    val rows = matches().filter { row ->
                        allowed(row) && FusionScript.ordered(app,row,level).any { src ->
                            src.kind != "MusicFree" && FusionScript.cachedLevels(row,src,grants)?.let { AudioQuality.equivalent(level,it)!=null } != false
                        }
                    }
                    val first = DownloadSelection.round(rows,if(rotate) 3250L else 7000L) { row ->
                        if (!allowed(row) || budget.exhausted(true)) return@round null
                        try {
                            fetchOne(temporary,row,level,this)
                        } catch (e: RoutesExhausted) {
                            last = e
                            null
                        }
                    }
                    // Refinement is outside the first-pass time slice. Never lose a
                    // complete, validated file while checking another encoding.
                    if (first != null) return prepare(first.value.track, level, first)
                    if(resumeOriginal && !budget.exhausted(false) && allowed(song)) {
                        try { return prepare(song,level) }
                        catch(e:RoutesExhausted) { last=e }
                    }
                }
                throw (last ?: RoutesExhausted("没有可保存的完整音频"))
            }
            val ext = resolve()
            fun validate() {
                if (!allowed(input) || source?.let { it !in FusionScript.sources(app) } == true)
                    throw SourceFailure("来源或平台设置已更改，未发布文件")
            }
            validate()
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
                source?.let { FusionScript.recorded(app,input,it,level,received) }
                onLevel(received.orEmpty())
            }
            MusicDownloads.markDownloaded(app,song.copy(fileName=runCatching {
                resolver.query(uri,arrayOf(title),null,null,null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull() ?: storedName),"file:${uri.lastPathSegment}",uri.toString())
        } finally { scratch.forEach { it.delete() } }
    }
}
