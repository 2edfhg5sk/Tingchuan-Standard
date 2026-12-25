@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.*
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.*
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import btm.m.auraplayer.data.AppJournal
import btm.m.auraplayer.sing.AuraSingExport
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.*

internal class CastConversionError(val hint:String,cause:Throwable?=null):IOException(hint,cause)

/** Outputs complete, seekable PCM. No sound card, audio focus or user effects are involved. */
internal object CastWave {
    private const val RESERVE = 128L*1024*1024
    private const val MAX = 768L*1024*1024
    suspend fun make(context:Context,track:CastTrack,compatible:Boolean,save:(File)->Unit):CastTrack = withContext(Dispatchers.IO) {
        val limit=minOf(MAX,context.cacheDir.usableSpace-RESERVE)
        if (limit<1048576L) throw CastConversionError("存储空间不足，无法生成兼容音频")
        val result=File.createTempFile("tc_cast_", ".wav",context.cacheDir)
        try {
            val writer=RandomAccessFile(result,"rw")
            writer.use { out ->
                val complete=CompletableDeferred<Unit>()
                val sink=WaveSink(context,out,limit,track.depth,compatible) { complete.complete(Unit) }
                val renderers=object:DefaultRenderersFactory(context) {
                    override fun buildAudioSink(context:Context,enableFloatOutput:Boolean,enableAudioOutputPlaybackParams:Boolean):AudioSink = sink
                }.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
                    .setEnableDecoderFallback(true)
                val source=DefaultMediaSourceFactory(track.factory,AuraExtractorsFactory())
                val done=withTimeoutOrNull(120000L) {
                    withContext(Dispatchers.Main.immediate) {
                        val engine=ExoPlayer.Builder(context,renderers).setMediaSourceFactory(source).build()
                        try {
                            engine.addListener(object:Player.Listener {
                                override fun onPlaybackStateChanged(playbackState:Int) {
                                    if(playbackState==Player.STATE_ENDED)complete.complete(Unit)
                                }
                                override fun onPlayerError(error:PlaybackException){complete.completeExceptionally(error)}
                            })
                            engine.trackSelectionParameters=engine.trackSelectionParameters.buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO,true).setTrackTypeDisabled(C.TRACK_TYPE_TEXT,true).build()
                            engine.setMediaItem(MediaItem.fromUri(track.uri))
                            engine.prepare()
                            engine.play()
                            complete.await()
                        } finally {engine.release()}
                    }
                    true
                }
                if(done!=true)throw CastConversionError("转换音频超时，请重试或选择原格式直投")
                sink.finish(track.durationMs)
                AppJournal.activity("DLNA_FORMAT", "mode=wav input=${track.format.sample} output=audio/wav hz=${sink.hz} channels=${sink.channels} bits=${sink.bits} bytes=${out.length()}")
                currentCoroutineContext().ensureActive()
                save(result)
                track.copy(uri=Uri.fromFile(result), mime="audio/wav",factory=FileDataSource.Factory(),
                    format=CastFormat("audio/raw","audio/wav"),depth=sink.bits,sampleRate=sink.hz,channels=sink.channels)
            }
        } catch (e: Throwable) {
            result.delete()
            if (e is CancellationException || e is Error) throw e
            val cause=generateSequence(e){it.cause}.filterIsInstance<CastConversionError>().firstOrNull()
            throw cause ?: CastConversionError("无法将 ${AudioDetails.codecFor(track.format.sample)} 转成 WAV，请尝试原格式直投",e)
        }
    }
}

private class WaveSink(context:Context,private val output:RandomAccessFile,private val limit:Long,
                       private val depth:Int, private val compatible:Boolean, private val drained:()->Unit):
    ForwardingAudioSink(DefaultAudioSink.Builder(context).build()) {
    var hz=0
    var channels=0
    var bits=0
    private var inputChannels=0
    private var inputRate=0
    private var resampler:SonicAudioProcessor?=null
    private var pcm=C.ENCODING_INVALID
    private var frames=0L
    private var position=0L
    private var ended=false
    private val scratch=ByteArray(65536)
    override fun getFormatSupport(format:Format) = if(format.sampleMimeType==MimeTypes.AUDIO_RAW &&
        format.pcmEncoding in btm.m.auraplayer.audio.AuraAudioProcessor.encodings)
        AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else AudioSink.SINK_FORMAT_UNSUPPORTED
    override fun supportsFormat(format:Format)=getFormatSupport(format)!=AudioSink.SINK_FORMAT_UNSUPPORTED
    override fun getFormatOffloadSupport(format:Format)=AudioOffloadSupport.Builder().build()
    override fun configure(inputFormat:Format,specifiedBufferSize:Int,outputChannels:IntArray?) {
        val samples=inputFormat.sampleRate
        val count=inputFormat.channelCount
        val encoding=inputFormat.pcmEncoding
        if (samples !in 8000..384000 || count !in 1..8 || !supportsFormat(inputFormat)) throw AudioSink.ConfigurationException("Invalid PCM",inputFormat)
        if(inputRate!=0) {
            if(inputRate!=samples || count!=inputChannels || pcm!=encoding)
                throw AudioSink.ConfigurationException("PCM format changed", inputFormat)
            return
        }
        inputRate=samples
        hz=if(compatible) compatibleRate(samples) else samples
        inputChannels=count
        channels=count.coerceAtMost(2)
        pcm=encoding
        bits=if(!compatible && depth>16 && AudioDetails.pcmBits(encoding)>16)24 else 16
        if(hz!=inputRate) {
            // Downmix and convert to PCM16 before rate conversion. Keep one processor
            // for the entire file so fractional frames survive decoder buffer boundaries.
            resampler=SonicAudioProcessor().apply {
                setOutputSampleRateHz(hz)
                configure(AudioProcessor.AudioFormat(samples,channels,C.ENCODING_PCM_16BIT))
                flush(AudioProcessor.StreamMetadata.DEFAULT)
            }
        }
        output.seek(44)
        ended=false
    }
    override fun getCurrentPositionUs(sourceEnded:Boolean)=position
    override fun playToEndOfStream(){
        // The sink has no device buffer. End once the decoder drains all frames.
        // STATE_ENDED can otherwise wait for the standalone playback clock to catch up.
        if (!ended) {
            resampler?.let { rate ->
                rate.queueEndOfStream()
                drain(rate)
                if(!rate.isEnded)throw CastConversionError("采样率转换未完成")
            }
            ended=true
            drained()
        }
    }
    override fun hasPendingData()=false
    override fun isEnded()=ended
    private fun writeFrames(n:Int) {
        val stride=channels*(bits/8)
        require(n%stride==0)
        if(output.filePointer+n>limit)throw CastConversionError("兼容音频超过可用空间，请选择原格式直投")
        output.write(scratch,0,n)
        frames+=n/stride
    }
    private fun drain(rate:SonicAudioProcessor) {
        val data=rate.output
        while(data.hasRemaining()) {
            val n=minOf(scratch.size,data.remaining())
            data.get(scratch,0,n)
            writeFrames(n)
        }
    }
    private fun emit(n:Int) {
        val rate=resampler ?: return writeFrames(n)
        val data=ByteBuffer.wrap(scratch,0,n).order(ByteOrder.nativeOrder())
        rate.queueInput(data)
        check(!data.hasRemaining())
        drain(rate)
    }
    override fun handleBuffer(buffer:ByteBuffer,presentationTimeUs:Long,encodedAccessUnitCount:Int):Boolean {
        if(!buffer.hasRemaining())return true
        val stride=AudioDetails.pcmBits(pcm)/8*inputChannels
        require(stride>0 && buffer.remaining()%stride==0)
        val count=buffer.remaining()/stride
        if (pcm==C.ENCODING_PCM_16BIT && inputChannels==channels) {
            while(buffer.hasRemaining()) {
                val n=minOf(buffer.remaining(),scratch.size)
                buffer.get(scratch,0,n)
                emit(n)
            }
        } else {
            WaveSamples.write(buffer,pcm,inputChannels,bits,scratch,::emit)
        }
        position=maxOf(position,presentationTimeUs+count*1_000_000L/inputRate)
        return true
    }
    fun finish(durationMs:Long) {
        if(frames==0L || hz<=0 || output.length()!=44+frames*channels*(bits/8)) throw CastConversionError("未解码出完整的音频")
        val actual=frames*1000/hz
        if(durationMs>0 && kotlin.math.abs(actual-durationMs)>maxOf(1200L,durationMs/50))throw CastConversionError("转换后时长与原曲不符，已取消投放")
        output.seek(0)
        output.write(AuraSingExport.buildWavHeader(output.length()-44,hz,channels,bits))
    }
}

/** Pack PCM in little-endian order, preserving high-resolution samples up to 24 bits. */
internal object WaveSamples {
    fun write(buf:ByteBuffer,encoding:Int,channels:Int,bits:Int,bytes:ByteArray,emit:(Int)->Unit) {
        val order=buf.order()
        val big=encoding==C.ENCODING_PCM_16BIT_BIG_ENDIAN || encoding==C.ENCODING_PCM_24BIT_BIG_ENDIAN || encoding==C.ENCODING_PCM_32BIT_BIG_ENDIAN
        buf.order(if(big)ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
        var used=0
        fun read():Int=when(encoding){
            C.ENCODING_PCM_8BIT -> ((buf.get().toInt() and 255)-128) shl 16
            C.ENCODING_PCM_16BIT,C.ENCODING_PCM_16BIT_BIG_ENDIAN -> buf.short.toInt() shl 8
            C.ENCODING_PCM_24BIT -> (buf.get().toInt() and 255) or ((buf.get().toInt() and 255) shl 8) or (buf.get().toInt() shl 16)
            C.ENCODING_PCM_24BIT_BIG_ENDIAN -> (buf.get().toInt() shl 16) or ((buf.get().toInt() and 255) shl 8) or (buf.get().toInt() and 255)
            C.ENCODING_PCM_32BIT,C.ENCODING_PCM_32BIT_BIG_ENDIAN -> buf.int shr 8
            C.ENCODING_PCM_FLOAT -> (buf.float*8388608f).toInt().coerceIn(-8388608,8388607)
            else -> error("unsupported PCM")
        }
        fun put(v:Int){
            val frameBytes=channels.coerceAtMost(2)*(bits/8)
            if(used%frameBytes==0 && used+frameBytes>bytes.size){emit(used);used=0}
            if(bits==24)bytes[used++]=v.toByte()
            bytes[used++]=(v shr 8).toByte()
            bytes[used++]=(v shr 16).toByte()
        }
        try {
            while(buf.hasRemaining()){
                if(channels<=2)put(read()) else {
                    // ITU front channels with centre and surround folded into each side.
                    var left=read()*1.0;var right=read()*1.0;var gain=1.0
                    for(ch in 2 until channels){
                        val v=read()
                        when {
                            ch==2 && channels!=4 -> {left+=v*0.707;right+=v*0.707;gain+=0.707}
                            ch==3 && channels>=6 -> {left+=v*0.25;right+=v*0.25;gain+=0.25}
                            (channels-ch)%2==0 -> {left+=v*0.707;gain+=0.707}
                            else -> right+=v*0.707
                        }
                    }
                    put((left/gain).toInt().coerceIn(-8388608,8388607));put((right/gain).toInt().coerceIn(-8388608,8388607))
                }
            }
            if(used>0)emit(used)
        }finally{buf.order(order)}
    }
}
