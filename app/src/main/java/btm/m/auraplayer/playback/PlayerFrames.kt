// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

internal data class ScreenSize(val width:Int, val height:Int) {
    val inset get() = (minOf(width,height)*.035f).roundToInt()
    val density get() = when {
        width>height*1.08f -> (height/480f).coerceIn(width/1240f,width/600f)
        height<width*1.42f -> height/760f
        else -> (width/432f).coerceAtLeast(.6f)
    }
}

internal fun screenSize(width:Int,height:Int):ScreenSize {
    val w=width.coerceIn(240,8192)
    val h=height.coerceIn(240,8192)
    val scale=minOf(1280f/maxOf(w,h), kotlin.math.sqrt(921600f/(w*h)))
    return ScreenSize((w*scale).roundToInt().coerceAtLeast(320),(h*scale).roundToInt().coerceAtLeast(320))
}

internal fun videoSize(width:Int,height:Int): ScreenSize {
    if(width !in 320..8192 || height !in 240..8192)return ScreenSize(960,544)
    val ratio=(width.toFloat()/height).coerceIn(.56f,2.4f)
    fun block(px:Float)=(px/16).roundToInt().coerceAtLeast(16)*16
    val longer=minOf(960,maxOf(width,height)).toFloat()
    return if(ratio>=1f)ScreenSize(block(longer),block(longer/ratio))
        else ScreenSize(block(longer*ratio),block(longer))
}

internal data class CaptionBox(val x:Float,val y:Float,val width:Float,val height:Float,val font:Float) {
    fun header() = listOf(x,y,width,height,font).joinToString(",")
}

internal class FrameTicket(val owner:PlayerFrames, val key:String, val size:ScreenSize,
                           val position:Long, val movie:Boolean, val playing:Boolean, val clean:Boolean) {
    @Volatile var caption:CaptionBox?=null
    val drawn=CompletableDeferred<Unit>()
    val result=CompletableDeferred<Bitmap?>()
}

/** Only the playback surface can supply pixels. Never capture a window, dialog or notification. */
internal class PlayerFrames {
    companion object {
        val requested=mutableStateOf<FrameTicket?>(null)
        @Volatile var lyricPage=false
        @Volatile var foreground=false
    }
    @Volatile var caption:CaptionBox?=null
        private set
    private val lock=Mutex()
    @Volatile private var closed=false

    fun close() {
        closed=true
        requested.value?.takeIf{it.owner===this}?.let {
            requested.value=null
            it.result.complete(null)
        }
    }
    suspend fun render(key:String,size:ScreenSize,ms:Long,movie:Boolean,playing:Boolean=true,clean:Boolean=false):Bitmap? = lock.withLock {
        if(closed) return@withLock null
        val ticket=FrameTicket(this,key,size,ms,movie,playing,clean)
        withContext(Dispatchers.Main.immediate) {
            if (!closed) requested.value=ticket else ticket.result.complete(null)
        }
        val image=withTimeoutOrNull(if(movie) 1700L else 1100L) { ticket.result.await() }
        if(image==null) {
            ticket.result.complete(null)
            if(requested.value===ticket) requested.value=null
        }
        caption=ticket.caption
        if(clean && requested.value===ticket) requested.value=null
        image
    }
    suspend fun jpeg(key:String,w:Int,h:Int,ms:Long,playing:Boolean,clean:Boolean=false):ByteArray? {
        val bitmap=render(key,screenSize(w,h),ms,false,playing,clean) ?: return null
        return try {
            ByteArrayOutputStream().use { out ->
                if(!bitmap.compress(Bitmap.CompressFormat.JPEG,86,out)) return null
                out.toByteArray()
            }
        } finally { bitmap.recycle() }
    }
}
