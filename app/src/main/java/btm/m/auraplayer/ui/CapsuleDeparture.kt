// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.WindowManager
import btm.m.auraplayer.MainActivity
import kotlin.math.*

/** A single small frame from our own main surface. Never reads the display, other apps or dialogs. */
internal class CapsuleDeparture private constructor() {
    private var pending=true
    private val started=SystemClock.elapsedRealtime()
    private var firstDrawAt=-1L
    private var status="pending"
    private var picture:Bitmap?=null
    private val source=Rect()
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var drawn=false
    val used get()=drawn
    val report get()="copy=$status firstMs=$firstDrawAt"
    fun waitForFrame(at:Long,ms:Int):Boolean {
        val elapsed=(at-started).coerceAtLeast(0L)
        if(firstDrawAt<0)firstDrawAt=elapsed
        // Allow a brief hand-off within the exit budget, never show a late snapshot over the launcher.
        if(!pending)return false
        if(CapsuleMotion.waitForPage(firstDrawAt,elapsed,ms))return true
        release()
        return false
    }
    fun release(){if(pending)status="expired";pending=false;picture=null}
    fun draw(canvas:Canvas,box:RectF,opacity:Float) {
        if(opacity<=.001f) { if(drawn)release();return }
        val image=picture ?: return
        drawn=true
        // Crop as the outline rounds instead of stretching the page into a narrow strip.
        val fit=max(box.width()/image.width,box.height()/image.height)
        val w=(box.width()/fit).roundToInt().coerceIn(1,image.width)
        val h=(box.height()/fit).roundToInt().coerceIn(1,image.height)
        val left=(image.width-w)/2;val top=(image.height-h)/2
        source.set(left,top,left+w,top+h)
        paint.color=fadeInk(Color.WHITE,opacity)
        canvas.drawBitmap(image,source,box,paint)
    }
    companion object {
        fun request(activity:MainActivity,visible:Boolean):CapsuleDeparture {
            val page=CapsuleDeparture()
            val win=activity.window
            val decor=win.peekDecorView()
            if(!visible || !activity.capsulePage || activity.isFinishing || activity.isDestroyed || activity.isInPictureInPictureMode ||
                win.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE!=0 || decor==null || !decor.isAttachedToWindow ||
                decor.width<4 || decor.height<4 || !decor.isShown) {
                page.pending=false;page.status="silhouette";return page
            }
            runCatching {
                val scale=min(1f,800f/max(decor.width,decor.height))
                val thumb=Bitmap.createBitmap((decor.width*scale).roundToInt().coerceAtLeast(1),
                    (decor.height*scale).roundToInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
                PixelCopy.request(win,thumb,{ result ->
                    if(page.pending) {
                        if(result==PixelCopy.SUCCESS)page.picture=thumb
                        page.status="$result@${SystemClock.elapsedRealtime()-page.started}"
                        page.pending=false
                    }
                },Handler(Looper.getMainLooper()))
            }.onFailure { page.pending=false;page.status="unavailable" }
            return page
        }
    }
}
