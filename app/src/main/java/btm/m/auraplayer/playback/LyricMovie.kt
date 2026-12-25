@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.content.Context
import btm.m.auraplayer.ui.player.FloorPainter
import btm.m.auraplayer.ui.player.floorChars
import btm.m.auraplayer.ui.player.floorIndex
import android.graphics.*
import android.media.*
import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import btm.m.auraplayer.lyrics.LyricLine
import java.io.File
import java.nio.ByteBuffer
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*

internal object LyricMovie {
    private const val W=960
    private const val H=544
    private const val AAC="audio/mp4a-latm"
    private const val AVC="video/avc"
    private const val EOS=MediaCodec.BUFFER_FLAG_END_OF_STREAM

    suspend fun make(context:Context, track:CastTrack, artist:String, duration:Long, rows:List<LyricLine>,
                     cover:Bitmap?, nearby:List<CastNeighbor?>, size:ScreenSize, ready:(File)->Unit):CastTrack {
        require(duration>0)
        val dir=context.cacheDir
        val src=File.createTempFile("tc_input", ".tmp",dir)
        try {
            val data=track.factory.createDataSource()
            try {
                val limit=minOf(384L*1024*1024,dir.usableSpace-128L*1024*1024)
                require(limit>0 && data.open(DataSpec.Builder().setUri(track.uri).build())<=limit)
                src.outputStream().use { out ->
                    val buffer=ByteArray(65536)
                    while(true) {
                        currentCoroutineContext().ensureActive()
                        val n=data.read(buffer,0,buffer.size)
                        if(n<0)break
                        require(out.channel.position()+n<=limit)
                        out.write(buffer,0,n)
                    }
                }
            } finally { data.close() }
            val temp=File.createTempFile("tc_aac",".mp4",dir)
            try {
                val audio=MediaExtractor()
                try {
                    audio.setDataSource(src.path)
                    val index=(0 until audio.trackCount).first { audio.getTrackFormat(it).getString("mime")!!.startsWith("audio/") }
                    audio.selectTrack(index)
                    val fmt=audio.getTrackFormat(index)
                    val input=if(fmt.getString("mime")==AAC)src else {
                        encodeAudio(audio,fmt,temp,currentCoroutineContext())
                        temp
                    }
                    val result=File.createTempFile("tc_screen",".mp4",dir)
                    try {
                        val look=castLook(context)
                        video(look,input,result,track.title,artist,duration,rows,cover,nearby,track.key,size,currentCoroutineContext())
                        currentCoroutineContext().ensureActive()
                        ready(result)
                        return track.copy(uri=Uri.fromFile(result),mime="video/mp4",factory=FileDataSource.Factory())
                    } catch(e:Throwable) { result.delete();throw e }
                } finally {audio.release()}
            } finally {temp.delete()}
        } finally {src.delete()}
    }

    // Pump codecs without keeping a full PCM song in memory.
    private class Sink(path:String,val codec:MediaCodec,private val audio:MediaExtractor?=null) {
        private val mux=MediaMuxer(path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        private val info=MediaCodec.BufferInfo()
        private var track=-1
        private val music=audio?.let{mux.addTrack(it.getTrackFormat(it.sampleTrackIndex))} ?: -1
        private val chunk=if(audio==null)null else ByteBuffer.allocateDirect(262144)
        private val ai=MediaCodec.BufferInfo()
        var done=false
        fun drain(timeout:Long=0) {
            if(done)return
            val i=codec.dequeueOutputBuffer(info,timeout)
            if(i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track=mux.addTrack(codec.outputFormat)
                mux.start()
            } else if(i>=0) {
                if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0) {
                    copyAudio(info.presentationTimeUs)
                    mux.writeSampleData(track,codec.getOutputBuffer(i)!!,info)
                }
                done=info.flags and EOS!=0
                codec.releaseOutputBuffer(i,false)
            }
        }
        private fun copyAudio(until:Long) {
            val a=audio ?: return
            // AAC priming packets may precede time zero. Only a missing track signals EOS.
            while(a.sampleTrackIndex >= 0 && a.sampleTime <= until) {
                if(a.sampleTime < 0) {
                    if(!a.advance()) break
                    continue
                }
                chunk!!.clear()
                val n=a.readSampleData(chunk,0)
                if(n<0)break
                ai.set(0,n,a.sampleTime,MediaCodec.BUFFER_FLAG_KEY_FRAME)
                mux.writeSampleData(music,chunk,ai)
                if(!a.advance())break
            }
        }
        fun finish(ctx:CoroutineContext) {
            while(!done){ctx.ensureActive();drain(10000)}
            copyAudio(Long.MAX_VALUE)
            mux.stop()
        }
        fun close()=mux.release()
    }
    private fun encodeAudio(a:MediaExtractor,fmt:MediaFormat,file:File,ctx:CoroutineContext) {
        val hz=fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels=fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        require(channels in 1..2 && hz in 8000..96000)
        val dec=MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        try {
            fmt.setInteger(MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT)
            dec.configure(fmt,null,null,0)
            dec.start()
            val enc=MediaCodec.createEncoderByType(AAC)
            try {
                val format=MediaFormat.createAudioFormat(AAC,hz,channels).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE,MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE,96000*channels)
                }
                enc.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
                enc.start()
                val sink=Sink(file.path,enc)
                try {
                    val info=MediaCodec.BufferInfo()
                    var inputDone=false
                    var frames=0L
                    while(true) {
                        ctx.ensureActive()
                        sink.drain()
                        if(!inputDone) {
                            val k=dec.dequeueInputBuffer(1000)
                            if(k>=0) {
                                val n=a.readSampleData(dec.getInputBuffer(k)!!,0)
                                inputDone=n<0
                                dec.queueInputBuffer(k,0,n.coerceAtLeast(0),a.sampleTime.coerceAtLeast(0),if(inputDone) EOS else 0)
                                if(!inputDone)a.advance()
                            }
                        }
                        val i=dec.dequeueOutputBuffer(info,2000)
                        if(i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            val f=dec.outputFormat
                            require(f.getInteger(MediaFormat.KEY_PCM_ENCODING,2)==2 &&
                                f.getInteger(MediaFormat.KEY_SAMPLE_RATE)==hz && f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)==channels)
                        }
                        if(i<0)continue
                        val pcm=dec.getOutputBuffer(i)!!
                        val last=info.flags and EOS!=0
                        while(pcm.hasRemaining() || last) {
                            ctx.ensureActive()
                            sink.drain()
                            val k=enc.dequeueInputBuffer(3000)
                            if(k<0)continue
                            val buf=enc.getInputBuffer(k)!!
                            buf.clear()
                            val len=minOf(pcm.remaining(),buf.remaining(),1024*channels*2)
                            val end=pcm.limit()
                            pcm.limit(pcm.position()+len)
                            buf.put(pcm)
                            pcm.limit(end)
                            val done=last && !pcm.hasRemaining()
                            enc.queueInputBuffer(k,0,len,frames*1000000L/hz,if(done)EOS else 0)
                            frames+=len/(channels*2)
                            if(done)break
                        }
                        dec.releaseOutputBuffer(i,false)
                        if(last)break
                    }
                    sink.finish(ctx)
                } finally {sink.close()}
            } finally {enc.release()}
        } finally {dec.release()}
    }

    private suspend fun video(look:CastLook,file:File,out:File,title:String,artist:String,duration:Long,rows:List<LyricLine>,cover:Bitmap?,nearby:List<CastNeighbor?>,key:String,size:ScreenSize,ctx:CoroutineContext) {
        val config=look.config
        val a=MediaExtractor()
        try {
            a.setDataSource(file.path)
            a.selectTrack((0 until a.trackCount).first{a.getTrackFormat(it).getString("mime")==AAC})
            val enc=runCatching { MediaCodec.createByCodecName("c2.android.avc.encoder") }.getOrElse{MediaCodec.createEncoderByType(AVC)}
            try {
                val format=MediaFormat.createVideoFormat(AVC,size.width,size.height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                    setInteger(MediaFormat.KEY_BIT_RATE,650000)
                    setInteger(MediaFormat.KEY_FRAME_RATE,4)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,5)
                }
                enc.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
                enc.start()
                val scene by lazy { Scene(look,title,artist,duration,rows,cover,nearby) }
                val frames=PlayerFrames()
                val sink=Sink(out.path,enc,a)
                try {
                    val times=sortedSetOf<Long>()
                    val baseStep=if(look.movieTheme==CoverTheme.COVERFLOW || config.sceneMotion!=0 || config.weatherSettings.enabled || config.glowProgress!=GlowProgressStyle.OFF)250L
                        else if(config.theme in listOf(PlayerTheme.AURORA,PlayerTheme.AURORA_BLUR))500L else 1000L
                    // Budget GPU readbacks for long tracks. Line boundaries still get exact timestamps.
                    val step=maxOf(baseStep,(duration+599L)/600L)
                    for(ms in 0L until duration step step)times.add(ms)
                    for(row in rows) {
                        if(row.start in 0 until duration && times.size<920)times.add(row.start.toLong())
                    }
                    // Freeze only the artwork. Compose the timed caption on the encoder thread.
                    val lyrics = PlayerFrames.lyricPage
                    val stage = if (lyrics) null else frames.render(key,size,0L,true,clean=true)
                    val area = frames.caption
                    val layer = if (stage!=null && area!=null) Bitmap.createBitmap(size.width,size.height,Bitmap.Config.ARGB_8888) else null
                    val canvas = layer?.let { Canvas(it) }
                    val caption = FloorPainter(look.spec,look.dark)
                    var liveLyrics=lyrics
                    val pixels=Pixels(size)
                    for(ms in times+duration) {
                        var k:Int
                        do {
                            ctx.ensureActive()
                            sink.drain()
                            k=enc.dequeueInputBuffer(3000)
                        } while(k<0)
                        val last=ms==duration
                        if(!last) {
                            val snapshot=if(liveLyrics) frames.render(key,size,ms,true) else null
                            if (snapshot==null) liveLyrics=false
                            try {
                                val output=when {
                                    snapshot!=null -> snapshot
                                    stage==null -> scene.draw(ms)
                                    canvas==null || area==null || !config.coverflowCaptions -> stage
                                    else -> {
                                        canvas.drawBitmap(stage,0f,0f,null)
                                        val index=floorIndex(rows,ms)
                                        rows.getOrNull(index)?.let { row ->
                                            canvas.save()
                                            canvas.translate(area.x,area.y)
                                            caption.draw(canvas,area.width,area.height,row.text,area.font,
                                                floorChars(row,rows.getOrNull(index+1),ms))
                                            canvas.restore()
                                        }
                                        layer
                                    }
                                }
                                pixels.write(output,enc.getInputImage(k)!!)
                            } finally { snapshot?.recycle() }
                        }
                        enc.queueInputBuffer(k,0,if(last)0 else size.width*size.height*3/2,ms*1000,if(last)EOS else 0)
                    }
                    stage?.recycle()
                    layer?.recycle()
                    sink.finish(ctx)
                } finally {frames.close();sink.close()}
            } finally {enc.release()}
        } finally {a.release()}
    }
    private class Scene(val look:CastLook,title:String,artist:String,val duration:Long,val rows:List<LyricLine>,cover:Bitmap?,nearby:List<CastNeighbor?>) {
        private val config=look.config
        private val flow=look.movieTheme==CoverTheme.COVERFLOW
        private val floor=FloorPainter(look.spec,look.dark)
        private val backdrop=Bitmap.createBitmap(W,H,Bitmap.Config.ARGB_8888)
        private val frame=Bitmap.createBitmap(W,H,Bitmap.Config.ARGB_8888)
        private val c=Canvas(frame)
        private val p=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        private fun text(canvas:Canvas,s:String,x:Float,y:Float,size:Float,w:Float,color:Int,bold:Boolean=false) {
            p.color=color;p.textSize=size;p.isFakeBoldText=bold
            val n=p.breakText(s,true,w,null)
            canvas.drawText(if(n==s.length)s else s.take((n-1).coerceAtLeast(0))+"…",x,y,p)
        }
        private val baseFrame=Bitmap.createBitmap(W,H,Bitmap.Config.ARGB_8888)
        private val background:Bitmap?
        private val glow:Shader
        private val pale=look.secondary
        private val mint=look.accent
        init {
            val b=Canvas(backdrop)
            background=cover?.let { Bitmap.createScaledBitmap(it,28,16,true) }
            val center=background?.getPixel(14,8) ?: 0xff487879.toInt()

            val base=Canvas(baseFrame)
            val colors=look.palette.copyOf()
            if (config.listeningScene==0) {
                val amount=if(config.theme==PlayerTheme.MATERIAL)config.materialColorMix/200f else
                    if(config.theme==PlayerTheme.COLOR).44f else .24f
                colors[0]=androidx.core.graphics.ColorUtils.blendARGB(colors[0],center,amount)
            }
            p.shader=LinearGradient(0f,0f,0f,H.toFloat(),colors,null,Shader.TileMode.CLAMP)
            base.drawPaint(p);p.shader=null
            if(cover!=null && config.usesArtworkBackground) {
                val width=(W/(1+config.blurRadius/3)).toInt().coerceIn(12,W)
                val bitmap=Bitmap.createScaledBitmap(cover,width,width,true)
                base.drawBitmap(bitmap,Rect(0,(width-width*H/W)/2,width,(width+width*H/W)/2),Rect(0,0,W,H),p)
                val alpha=if(config.theme==PlayerTheme.FULLSCREEN && !config.fullscreenGlass)148 else 190
                base.drawColor(Color.argb(alpha,if(look.dark)8 else 255,if(look.dark)15 else 255,if(look.dark)20 else 255))
            }
            val tint=background?.getPixel(7,5) ?: 0xff62ceb5.toInt()
            glow=RadialGradient(0f,0f,520f,(tint and 0xffffff) or 0x55000000,tint and 0xffffff,Shader.TileMode.CLAMP)
            text(b,"听川     /     大屏播放",56f,54f,17f,360f,mint,true)
            fun card(bitmap:Bitmap?,x:Float,y:Float,size:Float,mirror:Boolean=false) {
                val rect=RectF(x,y,x+size,y+size)
                b.save()
                if (mirror) {
                    b.clipRect(x,y+size+2,x+size,y+size+53)
                    b.scale(1f,-1f,x+size/2,y+size+1)
                    p.alpha=46
                } else p.alpha=255
                b.clipPath(Path().apply { addRoundRect(rect,14f,14f,Path.Direction.CW) })
                if(bitmap!=null) {
                    val edge=minOf(bitmap.width,bitmap.height)
                    val a=(bitmap.width-edge)/2
                    val d=(bitmap.height-edge)/2
                    b.drawBitmap(bitmap,Rect(a,d,a+edge,d+edge),rect,p)
                } else if(!mirror) {
                    b.drawColor(0xff24373c.toInt())
                    for(i in 0..20) {
                        p.color=if(i%2==0)0xff182526.toInt() else 0xff1e2f30.toInt()
                        b.drawCircle(x+size/2,y+size/2,size*(.47f-i*.018f),p)
                    }
                    p.color=mint
                    b.drawCircle(x+size/2,y+size/2,size*.11f,p)
                }
                b.restore()
                p.alpha=255
            }
            if (flow) {
                val names = FloorPainter(look.titleSpec, look.dark)
                for ((index,item) in nearby.withIndex()) {
                    if (item==null) continue
                    val x=if(index==0)64f else 666f
                    card(item.cover,x,100f,230f,true)
                    card(item.cover,x,100f,230f)
                    b.save()
                    b.translate(x-26f,334f)
                    b.scale(1f,.93f)
                    if(config.coverflowCaptions) names.draw(b,282f,46f,item.title,22f * look.mainSize.coerceIn(.88f,1.23f),null)
                    b.restore()
                }
                card(cover,334f,63f,292f,true)
                card(cover,334f,63f,292f)
                text(b,title,56f,463f,25f,512f,look.ink,true)
                text(b,artist,596f,463f,19f,300f,pale)
            } else {
                val tile=look.movieTheme==CoverTheme.TILED
                if(tile) {
                    nearby.getOrNull(0)?.let { card(it.cover,36f,91f,113f) }
                    nearby.getOrNull(1)?.let { card(it.cover,246f,268f,113f) }
                }
                val edge=if(tile)216f else if(config.immersiveCover)320f else 292f
                card(cover,202f-edge/2,234f-edge/2,edge)
                text(b,title,56f,425f,27f,330f,look.ink,true)
                text(b,artist,56f,459f,19f,330f,pale)
            }
        }
        fun draw(ms:Long):Bitmap {
            c.drawBitmap(baseFrame,0f,0f,null)
            val phase=ms/4000.0
            if(config.theme==PlayerTheme.AURORA || config.theme==PlayerTheme.AURORA_BLUR ||
                (config.theme==PlayerTheme.MATERIAL && config.materialBackground.name.startsWith("AURORA"))) {
                c.save()
                c.translate(440f+350f*kotlin.math.sin(phase).toFloat(),250f+214f*kotlin.math.cos(phase*.76).toFloat())
                p.shader=glow
                c.drawCircle(0f,0f,520f,p)
                p.shader=null
                c.restore()
            }
            val w=config.weatherSettings
            if(w.enabled && w.style!=WeatherStyle.OFF) {
                val drift=ms/1000f*w.speed/100f
                val wet=w.style in listOf(WeatherStyle.RAIN,WeatherStyle.DRIZZLE,WeatherStyle.STORM,WeatherStyle.SLEET)
                val cloud=w.style==WeatherStyle.MIST || w.style==WeatherStyle.CLOUD
                for(j in 0 until (if(cloud)7 else 78)*w.density/100) {
                    val x=(j*359+W*1000f+drift*w.wind*0.6f)%W
                    val y=(j*157+drift*(if(wet)144f else if(w.style==WeatherStyle.SNOW)28f else 2f))%H
                    p.color=Color.argb((w.opacity*(if(cloud).12 else 1.5)*(.6+.35*kotlin.math.sin(phase+j))).toInt(),229,245,255)
                    val r=(if(cloud)115f else 1.8f)*w.size/100f
                    if(wet){p.strokeWidth=r;c.drawLine(x,y,x+w.wind*.04f,y+8*r,p)}
                    else c.drawCircle(x,y,r,p)
                }
            }
            if(config.sceneMotion!=0) {
                p.color=(mint and 0xffffff) or 0x48000000
                for(j in 0..150) {
                    val x=j*6.4f
                    val y=if(config.sceneMotion==1) 397f+24f*kotlin.math.sin(x*.013+phase).toFloat()
                        else (j*157f+phase.toFloat()*13)%H
                    c.drawCircle(x,y,if(config.sceneMotion==1)2.6f else 1.5f,p)
                }
            }
            c.drawBitmap(backdrop,0f,0f,null)
            val i=floorIndex(rows,ms)
            if (flow) {
                if(config.coverflowCaptions) rows.getOrNull(i)?.let { line ->
                    c.save()
                    c.translate(58f,382f)
                    floor.draw(c,844f,55f,line.text,27f*look.mainSize,floorChars(line,rows.getOrNull(i+1),ms))
                    c.restore()
                }
            } else {
                if(rows.isEmpty())text(c,"暂无定时歌词",420f,263f,27f,490f,pale)
                val focus=if(i>=0)i else rows.indexOfFirst{it.start>ms}.takeIf{it>=0} ?: rows.lastIndex
                val gap=if (look.mainSize>1.25f || look.subSize>1.15f) 91f else 78f
                p.typeface=Typeface.create(Typeface.create(look.spec.fontFamilyName,Typeface.NORMAL),
                    look.spec.mainWeight,look.spec.italicMain)
                p.letterSpacing=look.spec.letterSpacing
                for(j in -2..2) {
                    val l=rows.getOrNull(focus+j) ?: continue
                    val y=247f+j*gap
                    val active=focus+j==i
                    val size=if(active)31f*look.mainSize else 21f*look.subSize
                    val secondary=listOfNotNull(l.roma?.takeIf{look.pronunciation},
                        l.translation?.takeIf{look.translation}).joinToString("  ")
                    if(active && p.apply{textSize=size}.measureText(l.text)>488f) {
                        c.save()
                        c.clipRect(410f,y-size-5,900f,y+size*.3f)
                        val progress=floorChars(l,rows.getOrNull(i+1),ms)/l.text.length.coerceAtLeast(1)
                        val overflow=(p.measureText(l.text)-488f).coerceAtLeast(0f)
                        p.color=mint
                        c.drawText(l.text,410f-overflow*progress,y,p)
                        c.restore()
                    } else text(c,l.text,410f,y,size,490f,if(active)mint else pale)
                    if(secondary.isNotEmpty())text(c,secondary,410f,y+29,15f*look.subSize,490f,pale)
                }
                p.typeface=Typeface.DEFAULT
                p.letterSpacing=0f
            }
            return frame
        }
    }
    private class Pixels(size:ScreenSize) {
        private val W=size.width
        private val H=size.height
        private val rgb=IntArray(W*H)
        private val bytes=ByteArray(W)
        private val fitted by lazy { Bitmap.createBitmap(W,H,Bitmap.Config.ARGB_8888) }
        private val filtering=Paint(Paint.FILTER_BITMAP_FLAG)
        fun write(bitmap:Bitmap,image:Image) {
            val frame=if(bitmap.width==W && bitmap.height==H) bitmap else {
                val ratio=minOf(W.toFloat()/bitmap.width,H.toFloat()/bitmap.height)
                val x=(W-bitmap.width*ratio)/2f
                val y=(H-bitmap.height*ratio)/2f
                Canvas(fitted).apply {
                    drawColor(Color.BLACK)
                    drawBitmap(bitmap,null,RectF(x,y,W-x,H-y),filtering)
                }
                fitted
            }
            frame.getPixels(rgb,0,W,0,0,W,H)
            for((index,plane) in image.planes.withIndex()) {
                val step=if(index==0)1 else 2
                val buf=plane.buffer
                val stride=plane.rowStride
                val pixel=plane.pixelStride
                for(y in 0 until H/step) {
                    val offset=y*step*W
                    for(x in 0 until W/step) {
                        val v=rgb[offset+x*step]
                        val r=v shr 16 and 255;val g=v shr 8 and 255;val b=v and 255
                        val sample=when(index){
                            0->((66*r+129*g+25*b+128) shr 8)+16
                            1->((-38*r-74*g+112*b+128) shr 8)+128
                            else->((112*r-94*g-18*b+128) shr 8)+128
                        }
                        if(pixel==1)bytes[x]=sample.toByte() else buf.put(y*stride+x*pixel,sample.toByte())
                    }
                    if(pixel==1){buf.position(y*stride);buf.put(bytes,0,W/step)}
                }
            }
        }
    }
}
