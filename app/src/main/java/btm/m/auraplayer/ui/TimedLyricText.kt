// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.graphics.*
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import btm.m.auraplayer.lyrics.LyricLine
import kotlin.math.*

internal fun fadeInk(color:Int,factor:Float)=(color and 0xffffff) or ((255*factor.coerceIn(0f,1f)).roundToInt() shl 24)
internal fun mixInk(from:Int,to:Int,amount:Float):Int {
    val t=amount.coerceIn(0f,1f)
    fun m(a:Int,b:Int)=(a+(b-a)*t).roundToInt()
    return Color.rgb(m(Color.red(from),Color.red(to)),m(Color.green(from),Color.green(to)),m(Color.blue(from),Color.blue(to)))
}
internal fun legibleInk(ink:Int,back:Int):Int {
    val dark=Color.luminance(back)<.18f
    val safe=if(dark) Color.WHITE else 0xff10131a.toInt()
    val b=Color.luminance(back)+.05f
    var result=ink
    repeat(6) {
        val f=Color.luminance(result)+.05f
        if(max(f,b)/min(f,b)>=4.5f) return result
        result=mixInk(result,safe,.28f)
    }
    return safe
}

/** Shape once per line with the platform's font fallback, direction and grapheme handling.
 * Playback changes only the clipping boundary and the viewport, never the measured width. */
internal class TimedLyricText(
    text:String,size:Float,face:Typeface?,bold:Boolean=false,spacing:Float=0f,
) {
    val value=text.take(4096).replace('\n',' ').replace('\r',' ')
    private val pen=TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize=size
        typeface=if(bold) Typeface.create(face ?: Typeface.DEFAULT,Typeface.BOLD) else face ?: Typeface.DEFAULT
        letterSpacing=spacing
    }
    private val widthPx=ceil(Layout.getDesiredWidth(value,pen)).toInt().coerceIn(1,1_000_000)+3
    private val layout=StaticLayout.Builder.obtain(value,0,value.length,pen,widthPx)
        .setMaxLines(1).setIncludePad(false).setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE).build()
    val width=layout.getLineWidth(0).coerceAtLeast(0f)
    val height=layout.height.toFloat()
    private val start=layout.getLineLeft(0)
    private val rtl=layout.getParagraphDirection(0)==Layout.DIR_RIGHT_TO_LEFT
    private val fade=Paint(Paint.ANTI_ALIAS_FLAG).apply { blendMode=BlendMode.DST_IN }
    private var fadeSize=-1f
    private val fadeMatrix=Matrix()
    private var sweepInk=0
    private var sweepShader:LinearGradient?=null
    private val sweepMatrix=Matrix()
    private fun cursor(chars:Float):Float {
        if(chars>=value.length) return width
        if(chars<=0) return 0f
        val i=chars.toInt()
        val startAt=layout.getPrimaryHorizontal(i)
        val endAt=layout.getPrimaryHorizontal((i+1).coerceAtMost(value.length))
        val x=startAt+(endAt-startAt)*(chars-i)-start
        return (if(rtl)width-x else x).coerceIn(0f,width)
    }
    fun draw(c:Canvas,left:Float,center:Float,space:Float,ink:Int,opacity:Float=1f,
             line:LyricLine?=null,position:Long=0L,sweep:Boolean=false,centered:Boolean=true,offset:Float=0f) {
        if(space<=1 || value.isBlank() || opacity<=0) return
        val timed=line!=null && line.hasWordTiming()
        val ms=position.coerceIn(0,Int.MAX_VALUE.toLong()).toInt()
        val sung=if(timed)cursor(line!!.sungCharProgress(ms).coerceIn(0f,value.length.toFloat())) else width
        val relative=when {
            timed -> sung/width.coerceAtLeast(1f)
            line!=null && line.end>line.start -> ((ms-line.start).toFloat()/(line.end-line.start)).coerceIn(0f,1f)
            else -> offset.coerceIn(0f,1f)
        }
        val overflow=(width-space).coerceAtLeast(0f)
        val viewport=(relative*width-space*.52f).coerceIn(0f,overflow)
        val pan=if(rtl)overflow-viewport else viewport
        val x=left+(if(centered) ((space-width)*.5f).coerceAtLeast(0f) else 0f)-pan-start
        val y=center-height*.5f
        val save=c.save()
        c.clipRect(left,y-3f,left+space,y+height+3f)
        val fadeEdges=overflow>1f && space>pen.textSize*1.8f
        if(fadeEdges) c.saveLayer(left,y-3f,left+space,y+height+3f,null)
        c.save(); c.translate(x,y)
        pen.color=fadeInk(ink,opacity)
        if(timed && sweep && sung<width) {
            if(sweepShader==null || sweepInk!=ink) {
                val feather=min(pen.textSize*.48f,9f)
                val d=if(rtl)-feather else feather
                sweepInk=ink
                sweepShader=LinearGradient(-d*.45f,0f,d*.55f,0f,ink,fadeInk(ink,.49f),Shader.TileMode.CLAMP)
            }
            sweepMatrix.setTranslate(start+if(rtl)width-sung else sung,0f)
            sweepShader?.setLocalMatrix(sweepMatrix)
            pen.shader=sweepShader
        }
        layout.draw(c)
        pen.shader=null
        c.restore()
        if(fadeEdges) {
            val edge=minOf(space*.14f,pen.textSize*.8f)
            if(fadeSize!=edge) {
                fadeSize=edge
                fade.shader=LinearGradient(0f,0f,edge,0f,Color.TRANSPARENT,Color.BLACK,Shader.TileMode.CLAMP)
            }
            if(pan>1) {
                fadeMatrix.setTranslate(left,0f); fade.shader.setLocalMatrix(fadeMatrix)
                c.drawRect(left,y-3f,left+edge,y+height+3f,fade)
            }
            if(overflow-pan>1) {
                fadeMatrix.setScale(-1f,1f);fadeMatrix.postTranslate(left+space,0f);fade.shader.setLocalMatrix(fadeMatrix)
                c.drawRect(left+space-edge,y-3f,left+space,y+height+3f,fade)
            }
            c.restore()
        }
        c.restoreToCount(save)
    }
}
