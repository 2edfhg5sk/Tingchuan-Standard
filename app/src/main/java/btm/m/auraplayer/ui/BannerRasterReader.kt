// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import androidx.compose.foundation.Image
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import btm.m.auraplayer.data.MotionPhotoSupport
import kotlinx.coroutines.*
import java.nio.ByteBuffer

/** A frame owns its copy of the pixels. The decoder's scratch buffer never leaves the JNI call. */
@Keep
internal class BannerRasterReader(private val job: Job) {
    data class Frame(val bitmap: ImageBitmap, val durationMs: Long)
    private val frames = ArrayList<Frame>()
    private external fun read(fd:Int):Boolean
    @Keep
    fun append(width:Int, height:Int, duration:Int, pixels:ByteBuffer):Boolean {
        if (!job.isActive) return false
        val bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        pixels.rewind()
        bitmap.copyPixelsFromBuffer(pixels)
        frames += Frame(bitmap.asImageBitmap(), duration.toLong())
        return true
    }
    fun load(uri:String):List<Frame> {
        val file=MotionPhotoSupport.resolveLocalFile(uri) ?: return emptyList()
        return try {
            System.loadLibrary("tingchuan_motion")
            ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                if (read(descriptor.fd) && frames.size>1) frames else emptyList()
            }
        } catch (_: Exception) {emptyList()} catch (_: LinkageError) {emptyList()}
    }
}

@Composable
internal fun ReverseBannerRaster(uri:String, visible:Boolean, replay:Int, modifier:Modifier) {
    val frames by produceState(emptyList<BannerRasterReader.Frame>(),uri) {
        value=withContext(Dispatchers.Default) { BannerRasterReader(coroutineContext.job).load(uri) }
    }
    if(frames.isEmpty())return
    var index by remember(frames,replay) { mutableIntStateOf(frames.lastIndex) }
    LaunchedEffect(frames,visible,replay) {
        if(!visible)return@LaunchedEffect
        while (isActive) {
            delay(frames[index].durationMs)
            index=if (index==0) frames.lastIndex else index-1
        }
    }
    Image(frames[index].bitmap,null,modifier,contentScale=ContentScale.Crop)
}
