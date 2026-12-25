// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.View
import btm.m.auraplayer.data.*
import kotlin.math.*

/** Album art and a left-aligned title sit above a live line, both remain legible over the lower glow. */
internal class CapsuleHeading(context:Context):View(context) {
    var movingCover=false
        set(value) { if(field!=value) {field=value;invalidate()} }
    private val d=resources.displayMetrics.density
    private var track=""
    private var frame:SurfaceFrame?=null
    private val bounds=RectF()
    private val src=Rect()
    private val mask=Path()
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var title:TimedLyricText?=null
    private var words:TimedLyricText?=null
    private var last:TimedLyricText?=null
    private var lineAt=0L
    private var config=CapsuleConfig()
    private var motion=false
    private var ink=Color.WHITE
    fun bind(f:SurfaceFrame,c:CapsuleConfig,animated:Boolean,tint:Int) {
        val changed=track!=f.song.key || config!=c || f.face!==frame?.face
        frame=f;config=c;motion=animated && !f.reduced;ink=mixInk(tint,Color.WHITE,.56f)
        val scale=resources.configuration.fontScale.coerceIn(.85f,1.22f)
        if(changed) {
            track=f.song.key
            title=TimedLyricText(f.byline.ifBlank { "听川" },d*scale*14.5f,null,true,.008f)
        }
        val caption=if(c.text==PillText.TITLE) "" else f.active?.text.orEmpty()
        val translation=if(c.second && f.active!=null) SurfacePolicy.second(c,f.active,f.next,f.byline) else ""
        val line=if(c.second && translation.isNotBlank() && c.text==PillText.LYRIC)translation
            else caption.ifBlank { f.device.ifBlank { if(c.quality)f.quality else "" } }
        if(changed || line!=words?.value.orEmpty()) {
            last=words.takeIf { motion && !changed };lineAt=SystemClock.elapsedRealtime()
            words=line.takeIf { it.isNotBlank() }?.let { TimedLyricText(it,d*scale*c.size.coerceIn(12,16),if(c.useLyricFont)f.face else null,c.bold) }
            contentDescription=listOfNotNull(title?.value,words?.value).joinToString("，")
        }
        invalidate()
    }
    override fun onDraw(c:Canvas) {
        val f=frame ?:return
        val now=SystemClock.elapsedRealtime()
        val at=f.position(now)
        val mid=height*.56f
        val side=min(height*.68f,width*.18f)
        var x=min(24f*d,width*.065f)
        if(config.cover && !movingCover) {
            bounds.set(x,mid-side/2,x+side,mid+side/2)
            val radius=side*.17f
            mask.rewind();mask.addRoundRect(bounds,radius,radius,Path.Direction.CW)
            c.save();c.clipPath(mask)
            val cover=f.cover
            if(cover!=null && !cover.isRecycled) {
                val edge=min(cover.width,cover.height)
                src.set((cover.width-edge)/2,(cover.height-edge)/2,(cover.width+edge)/2,(cover.height+edge)/2)
                paint.color=Color.WHITE;c.drawBitmap(cover,src,bounds,paint)
            } else {
                paint.color=mixInk(f.accent,Color.BLACK,.38f);c.drawRect(bounds,paint)
                paint.color=Color.WHITE;paint.strokeWidth=side*.064f;paint.strokeCap=Paint.Cap.ROUND
                for(i in -2..2) {
                    val dx=bounds.centerX()+i*side*.12f
                    val h=side*(.23f-abs(i)*.067f)
                    c.drawLine(dx,mid-h,dx,mid+h,paint)
                }
            }
            c.restore()
        }
        if(config.cover)x+=side+13f*d
        val room=width-x-8f*d
        val sub=words
        val upper=title ?:return
        val time=if(motion && f.clock.isPlaying)((at%12500L-1750L)/8400f).coerceIn(0f,1f) else 0f
        val gap=if(sub!=null)(upper.height+sub.height)*.25f+2f*d else 0f
        upper.draw(c,x,mid-gap,room,Color.WHITE,centered=false,offset=time)
        val t=if(last==null || !motion)1f else CapsuleMotion.step((now-lineAt)/275f)
        if(t<1f)last?.draw(c,x,mid+gap-6*d*t,room,ink,1f-t,centered=false) else last=null
        sub?.draw(c,x,mid+gap+6*d*(1f-t),room,ink,t,f.active?.takeIf { it.text==sub.value },at,config.sweep,centered=false)
        if(isShown && motion && (t<1f || f.clock.isPlaying && (upper.width>room || (sub?.width ?: 0f)>room || config.sweep && f.active?.hasWordTiming()==true)))postInvalidateOnAnimation()
    }
}
