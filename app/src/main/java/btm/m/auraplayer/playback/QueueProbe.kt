// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package btm.m.auraplayer.playback

import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.data.*
import kotlinx.coroutines.*

internal fun Player.queueSlot(index:Int=currentMediaItemIndex):QueueSlot? =
    if (index in 0 until mediaItemCount) QueueSlot(index,getMediaItemAt(index).mediaId) else null

internal fun Player.adjacentSlot(index:Int, backward:Boolean):QueueSlot? {
    val timeline=currentTimeline
    if(index !in 0 until timeline.windowCount || repeatMode==Player.REPEAT_MODE_ONE) return null
    val next=if(backward) timeline.getPreviousWindowIndex(index, repeatMode, shuffleModeEnabled)
        else timeline.getNextWindowIndex(index, repeatMode, shuffleModeEnabled)
    return queueSlot(next)
}

/** No publishing, no stealing a playing reader, and never use HTTP to probe offline rows. */
internal object QueueProbe {
    fun offline(app:AuraApplication)=runCatching {
        app.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork==null
    }.getOrDefault(false)

    fun blocked(app:AuraApplication,song:Song):Boolean {
        if(!song.cloud || !InputTransport.guest(app,song))return false
        val enabled=FusionScript.sources(app).filter { it.enabled }
        return enabled.isNotEmpty() && enabled.all { it.needsKey ||
            SourceHealth.live.blocked(SourceHealth.Route(it.key,"",""))==SourceHealth.Problem.KEY }
    }

    /** Build the exact item we probed, including its transport. Never advance on a URL alone. */
    suspend fun candidate(app:AuraApplication,base:MediaItem,song:Song,policy:RoutePolicy,
                          offline:Boolean,factory:()->DataSource,onFault:(PlaybackFault)->Unit):MediaItem? {
        fun enabled() = !app.settings.value.cloudDisabled && MixRank.source(song) in app.settings.value.activePlatforms
        if(song.cloud && !enabled())return null
        suspend fun opens(item:MediaItem,localOnly:Boolean)=verify(app,item,song,localOnly,factory,onFault=onFault)
        if(offline)return base.takeIf { opens(it,true) }
        if(!song.cloud) {
            // A queue may contain a network URI with no cloud catalogue identity.
            val web=base.localConfiguration?.uri?.scheme in setOf("http","https")
            return base.takeIf { opens(it,!web) }
        }
        if(hasCache(app,base) && opens(base,true))return base
        val started=android.os.SystemClock.elapsedRealtime()
        val config=app.getSharedPreferences("fusion.tools",0)
        val direct=PlaybackInputs.count(app,song)>0 && policy.directAllowed(true,true,config.getBoolean("match",true))
        val first=policy.tryInput(direct,direct && PlaybackInputs.warm(app,song)!=null,InputTransport.guest(app,song))
        suspend fun platform() = if (!policy.allowsPlatform || policy != RoutePolicy.get(app)) null
            else withTimeoutOrNull(1450L) { base.takeIf { opens(it,false) && enabled() } }
        if(!first) platform()?.let { return it }
        if(direct) {
            val left=2450L-(android.os.SystemClock.elapsedRealtime()-started)
            val hit=PlaybackInputs.resolve(app,song,policy,minOf(left,1650L))
            currentCoroutineContext().ensureActive()
            fun allowed(hit:PlaybackInputs.Hit)=enabled() && policy==RoutePolicy.get(app) &&
                MixRank.source(hit.track) in app.settings.value.activePlatforms &&
                (hit.track.key==song.key || config.getBoolean("match",true)) &&
                FusionScript.playbackPlugins(app).any { it.tag==hit.stream.provider && it.supports(MixRank.source(hit.track)) }
            if(hit!=null && allowed(hit)) {
                val item=InputTransport.routed(app,base,song,hit.track,hit.stream,InputTransport.nextId())
                if(opens(item,false) && allowed(hit))return item
            }
        }
        return if(first)platform() else null
    }

    /** The queue, error, user preference and owner must still agree after every suspension. */
    suspend fun search(app:AuraApplication,player:Player,state:QueueRecovery,issue:PlaybackIssue,
                       options:SkipOptions,policy:RoutePolicy,valid:()->Boolean,
                       probe:suspend (QueueSlot,Boolean,(PlaybackFault)->Unit)->MediaItem?,
                       commit:(SkipCandidate,MediaItem,List<SkippedSong>)->Unit):Boolean {
        val candidates=state.candidates(options,player::adjacentSlot)
        if(candidates.isEmpty())return false
        val offline=offline(app)
        val mode=player.repeatMode
        val shuffle=player.shuffleModeEnabled
        val goal=ListeningGoal.get(app)
        val prefs=app.getSharedPreferences("fusion.tools",0)
        val match=prefs.getBoolean("match",true)
        val platforms=app.settings.value.activePlatforms.toSet()
        val cloud=app.settings.value.cloudDisabled
        val serial=state.epoch
        fun current()=valid() && serial==state.epoch && mode==player.repeatMode && shuffle==player.shuffleModeEnabled &&
            policy==RoutePolicy.get(app) && goal==ListeningGoal.get(app) && SkipOptions.read(prefs)==options &&
            match==prefs.getBoolean("match",true) && cloud==app.settings.value.cloudDisabled &&
            platforms==app.settings.value.activePlatforms.toSet() && state.remaining>0L
        val faults=mutableMapOf(issue.index to issue.fault)
        delay(state.grace)
        for(candidate in candidates) {
            val slot=candidate.slot
            if(!current() || player.queueSlot(slot.index)!=slot)break
            val localOnly=offline || offline(app)
            var completed=false
            var observed:PlaybackFault?=null
            val verified=try {
                withTimeoutOrNull(minOf(state.remaining,2650L)) {
                    probe(slot,localOnly){ observed=it }.also { completed=true }
                }
            } catch(e:CancellationException){throw e} catch(_:Exception){null}
            currentCoroutineContext().ensureActive()
            if(!current() || player.queueSlot(slot.index)!=slot)break
            val source=verified?.mediaMetadata?.extras?.getString("sourceTag")
            if(source?.startsWith("script:")==true && FusionScript.sources(app).none { it.ready && it.tag==source })break
            AppJournal.activity("SKIP_PROBE","from=${issue.index} to=${slot.index} local=$localOnly verified=${verified!=null}")
            if(verified==null) {
                val uri=player.getMediaItemAt(slot.index).localConfiguration?.uri
                val local=uri?.scheme in setOf("file","content","android.resource")
                if(!localOnly || local)faults[slot.index]=observed ?:when {
                    local -> PlaybackFault.LOCAL
                    !completed -> PlaybackFault.NETWORK
                    else -> PlaybackFault.STREAM
                }
                continue
            }
            if(!canCommitCandidate(true,current(),!offline(app),localOnly))continue
            if(candidate !in state.candidates(options,player::adjacentSlot))break
            val rows=candidate.bypass.map { skipped ->
                val title=player.getMediaItemAt(skipped.index).mediaMetadata.title?.toString().orEmpty().ifBlank { "未知歌曲" }
                SkippedSong(skipped,title,faults[skipped.index] ?:PlaybackFault.STREAM,System.currentTimeMillis(),
                    checked=skipped.index in faults)
            }
            state.commit(candidate)
            app.skipHistory.add(rows,state,options)
            commit(candidate,verified,rows)
            return true
        }
        return false
    }

    private const val MAX_BYTES=96*1024
    suspend fun hasCache(app:AuraApplication, item:MediaItem):Boolean=withContext(Dispatchers.IO){
        val uri=item.localConfiguration?.uri ?:return@withContext false
        ReplayCache.find(app,uri,item.mediaMetadata.durationMs ?: 0L)!=null
    }

    suspend fun verify(app:AuraApplication, item:MediaItem, song:Song, localOnly:Boolean,
                       factory:()->DataSource, requested:StreamQuality?=null,
                       onFault:(PlaybackFault)->Unit={}):Boolean {
        val floor = if (song.cloud && ListeningGoal.get(app)==ListeningGoal.EXACT)
            DefaultUpgrade.goal(requested ?: FusionScript.automaticQuality(app,song).target) else null
        return inspect(app,item,song,localOnly,factory,floor,onFault) != null
    }

    internal data class Sample(val details:AudioDetails, val rank:Int?)

    suspend fun inspect(app:AuraApplication, item:MediaItem, song:Song, localOnly:Boolean,
                        factory:()->DataSource, minimum:Int?=null, onFault:(PlaybackFault)->Unit={},
                        onInvalid:(String)->Unit={}):Sample? {
        val uri=item.localConfiguration?.uri ?:return null
        if (!localOnly && !RoutePolicy.get(app).allowsAudio(uri.scheme,uri.host)) {
            onFault(PlaybackFault.SOURCE_ONLY)
            return null
        }
        return try {
            runInterruptible(Dispatchers.IO) {
                val replay=if(localOnly) ReplayCache.find(app,uri,song.duration) else null
                if(replay!=null && replay.duration>0L) {
                    val info=replay.info
                    val audio=AudioDetails(info.codec,info.sampleRate,info.bits,info.bitrate)
                    val rank=SourceQuality.measured(audio)?.ordinal
                    return@runInterruptible if(minimum==null || rank!=null && rank>=minimum) Sample(audio,rank) else null
                }
                val key=replay?.key
                if(localOnly && key==null && uri.scheme !in setOf("file","content","android.resource"))
                    return@runInterruptible null
                val reader=if(key!=null) CacheDataSource.Factory().setCache(PlaybackAudioCache.get(app))
                    .createDataSource() else DefaultDataSource(app,factory())
                try {
                    val total=reader.open(DataSpec.Builder().setUri(uri).setKey(key).build())
                    fun readMore(buffer:ByteArray, start:Int):ByteArray {
                        var count=start
                        while(count<buffer.size) {
                            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
                            val n=reader.read(buffer,count,buffer.size-count)
                            if(n<=0)break
                            count+=n
                        }
                        return if(count==buffer.size) buffer else buffer.copyOf(count)
                    }
                    val head=readMore(ByteArray(MAX_BYTES),0)
                    if(head.size<512)return@runInterruptible null
                    val expected=if(song.cloud) song.duration else 0L
                    if(!SourceRoute.plausible(head,total,expected) || SourceRoute.shortSample(head,expected)) {
                        onInvalid("invalid_prefix_or_duration")
                        return@runInterruptible null
                    }
                    // Metadata (especially embedded artwork) can occupy the entire first window.
                    // Retry once, on the same reader, without downloading the remainder of the file.
                    val first = try { extract(head,total,expected,minimum) }
                        catch(e:java.io.InterruptedIOException) { throw e }
                        catch(_:java.io.IOException) { null }
                    if(first!=null || head.size<MAX_BYTES || total==head.size.toLong())return@runInterruptible first
                    val extended=readMore(head.copyOf(MAX_BYTES*5),head.size)
                    if(extended.size==head.size)return@runInterruptible null
                    extract(extended,total,expected,minimum)
                } finally { reader.close() }
            }
        } catch(cancel:CancellationException){throw cancel}
        catch(e:Exception){
            val network=generateSequence<Throwable>(e){it.cause}.take(8).any {
                it is java.net.SocketException || it is java.net.SocketTimeoutException ||
                    it is java.net.UnknownHostException || it is javax.net.ssl.SSLException ||
                    it is java.io.EOFException
            }
            onFault(when {
                e.insufficientQuality() -> PlaybackFault.QUALITY
                uri.scheme in setOf("file","content","android.resource") -> PlaybackFault.LOCAL
                network -> PlaybackFault.NETWORK
                else -> PlaybackFault.STREAM
            })
            MusicSourceLog.resolve("queue verification scheme=${uri.scheme} rejected=${e.javaClass.simpleName}")
            null
        }
    }

    // Read a real audio sample. A URL, HTTP 200 or ID3 marker alone is insufficient.
    internal fun parseAudio(bytes:ByteArray,total:Long,expected:Long,minimum:Int?=null):Boolean =
        extract(bytes,total,expected,minimum) != null

    private fun extract(bytes:ByteArray,total:Long,expected:Long,minimum:Int?):Sample? {
        val input=object:MediaDataSource() {
            override fun getSize()=total.takeIf { it>=bytes.size } ?: -1L
            override fun readAt(position:Long, buffer:ByteArray, offset:Int, size:Int):Int {
                if(position<0 || position>=bytes.size)return -1
                val n=minOf(size,bytes.size-position.toInt())
                bytes.copyInto(buffer,offset,position.toInt(),position.toInt()+n)
                return n
            }
            override fun close()=Unit
        }
        val reader=MediaExtractor()
        try {
            reader.setDataSource(input)
            for(i in 0 until reader.trackCount) {
                val format=reader.getTrackFormat(i)
                if(format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/")!=true)continue
                if(format.containsKey(MediaFormat.KEY_DURATION) &&
                    wrongRecordingLength(expected,format.getLong(MediaFormat.KEY_DURATION)/1000)) continue
                val mime=format.getString(MediaFormat.KEY_MIME)
                fun number(key:String) = if(format.containsKey(key)) format.getInteger(key) else 0
                val stream=if(mime=="audio/flac" || mime=="audio/x-flac" || mime=="audio/raw")
                    AudioQuality.flacStream(bytes) else null
                val codec=if(stream!=null) "FLAC" else AudioDetails.codecFor(mime)
                val bits=stream?.bits ?: if(codec=="ALAC" || codec=="FLAC") {
                    val config=format.getByteBuffer("csd-0")?.duplicate()?.let { b ->
                        if (b.remaining() > 65536) null else ByteArray(b.remaining()).also { b.get(it) }
                    }
                    val encoded=config?.let { if(codec=="ALAC") AudioDetails.alacBits(it) else AudioDetails.flacBits(it) }
                    encoded?.takeIf { it>0 } ?: number("bits-per-sample")
                } else if (codec=="PCM") AudioDetails.pcmBits(number(MediaFormat.KEY_PCM_ENCODING))
                    .takeIf { it>0 } ?: number("bits-per-sample") else number("bits-per-sample")
                val details=AudioDetails(codec,stream?.hz ?: number(MediaFormat.KEY_SAMPLE_RATE),bits,
                    number(MediaFormat.KEY_BIT_RATE))
                val rank=when {
                    codec=="FLAC" && bits<16 -> null
                    codec in setOf("MP3","AAC","Opus","Vorbis") && details.bitrate<=0 ->
                        SourceRoute.approximateRank(bytes,total,expected)?.coerceAtMost(2)
                    else -> SourceQuality.measured(details)?.ordinal
                }
                if(minimum!=null && (rank ?: -1)<minimum)continue
                reader.selectTrack(i)
                if(reader.sampleTrackIndex==i && reader.sampleSize in 1L..MAX_BYTES.toLong() &&
                    reader.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0) {
                    val sample=java.nio.ByteBuffer.allocate(reader.sampleSize.toInt())
                    if(reader.readSampleData(sample,0)>0)return Sample(details,rank)
                }
                reader.unselectTrack(i)
            }
            return null
        } finally { reader.release();input.close() }
    }
}
