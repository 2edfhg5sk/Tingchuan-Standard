// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.lyrics

import android.graphics.*
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.*

/** The light lives inside the real glyphs. Same cursor and baselines as selection, with no
 * separate text layout. Matrices move the cached brushes, including after backwards seeks. */
internal class VerseLight {
    private val brush=Paint(Paint.ANTI_ALIAS_FLAG).apply {strokeCap=Paint.Cap.ROUND}
    private val caption=Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textAlign=Paint.Align.CENTER; typeface=Typeface.create(Typeface.MONOSPACE,Typeface.BOLD)
    }
    private val move=Matrix()
    private val warm=0xffffcb80.toInt()
    private val pearl=0xfffff2d8.toInt()
    private val ink=0xff09172d.toInt()
    private fun gradient(vararg colors:Long) = LinearGradient(-1f,0f,1f,0f,
        IntArray(colors.size){colors[it].toInt()},floatArrayOf(0f,.367f,.481f,.532f,.698f,1f),Shader.TileMode.CLAMP)
    private val ribbon=gradient(0xffc5acff,0xff8ef7ff,0xffffffff,0xffffffff,0xcfb2e3ff,0x93b0c8f5)
    private val gold=gradient(0xffffe8ac,0xffffc873,0xfffffcdb,0xffffffff,0xcfffe1ca,0x9aeddbd2)
    private val violet=gradient(0xff9aeaf7,0xff9dcdff,0xfff5efff,0xffffeaff,0xcce8bfff,0x9ec7eaff)
    private val bronze=gradient(0xfff7dc9c,0xffffce9e,0xfffffeea,0xffffffff,0xbff8eee6,0x97f1d8cd)
    private val parchment=gradient(0xffffe6aa,0xffffebce,0xfffffbdb,0xfffcf9ea,0xd4e4ede4,0xacf1faf4)
    private val signs=gradient(0xffffd697,0xffffe2a0,0xffffffff,0xfffffff4,0xd6ffefdc,0xaff1f4fe)
    private val aura=RadialGradient(0f,0f,1f,intArrayOf(0xb9fff8cd.toInt(),0x50ffab38,0x00ffab38),floatArrayOf(0f,.225f,1f),Shader.TileMode.CLAMP)
    private val haze=RadialGradient(0f,0f,1f,intArrayOf(0xb3ccfaff.toInt(),0x4733b4ef,0x0033b4ef),null,Shader.TileMode.CLAMP)

    fun highlight(kind:VerseComposition, x:Float, em:Float, rtl:Boolean):Shader {
        val shader=when(kind){
            VerseComposition.TRACKS -> bronze
            VerseComposition.FLOAT -> violet
            VerseComposition.POEM -> parchment
            VerseComposition.STOPS -> signs
            VerseComposition.CORONA -> gold
            else -> ribbon
        }
        val spread = if (kind==VerseComposition.CORONA) 1.78f else if (kind==VerseComposition.STOPS) .95f else 2.35f
        move.setScale(em*spread*(if(rtl)-1f else 1f),1f);move.postTranslate(x,0f)
        shader.setLocalMatrix(move)
        return shader
    }

    fun fill(c:Canvas,layout:StaticLayout, paint:TextPaint, xs:FloatArray, line:LyricLine, ms:Int,
             kind:VerseComposition, alpha:Float, clock:Float) {
        val cursor=traceCursor(line,ms)
        paint.color=Color.WHITE
        paint.alpha=(255*alpha).roundToInt().coerceIn(0,255)
        val em=paint.textSize
        val ripple = kind==VerseComposition.FLOAT && columnText(line.text)
        val text=line.text
        val ch=cursor.toInt().coerceIn(0,(text.length-1).coerceAtLeast(0))
        val active=layout.getLineForOffset(ch)
        for (n in 0 until layout.lineCount) {
            val left=layout.getLineLeft(n)
            val right=layout.getLineRight(n)
            val reverse=layout.getParagraphDirection(n)<0
            val from=if(reverse) right else left
            val to=if(reverse) left else right
            val end=layout.getLineEnd(n)
            val x=when {
                n<active -> to + (if(reverse)-1f else 1f)*em*3f
                n>active -> from + (if(reverse)1f else -1f)*em*3f
                xs.isEmpty() || ch>=xs.size -> from
                else -> { val xb=if(ch+1<end && ch+1<xs.size)xs[ch+1] else to
                    (xs[ch]+(xb-xs[ch])*(cursor-ch)).coerceIn(min(left,right),max(left,right)) }
            }
            paint.shader=highlight(kind,x,em,reverse)
            if (ripple) {
                for (i in layout.getLineStart(n) until end) {
                    val lift=em*(.061f*sin(i*.817f-clock*2.327f)-.081f*(1f-abs(i+.5f-cursor)*.68f).coerceAtLeast(0f))
                    c.drawTextRun(text,i,i+1,layout.getLineStart(n),end,xs[i],layout.getLineBaseline(n)+lift,false,paint)
                }
            } else if (layout.lineCount==1) layout.draw(c)
            else {
                val save=c.save()
                c.clipRect(-em,if(n==0)-em else layout.getLineTop(n).toFloat(),layout.width+em,
                    if(n+1==layout.lineCount)layout.height+em else layout.getLineBottom(n).toFloat())
                layout.draw(c);c.restoreToCount(save)
            }
        }
        paint.shader=null; paint.alpha=255
    }

    private fun tint(color:Int,amount:Float){
        brush.shader=null; brush.style=Paint.Style.FILL;brush.color=color
        brush.alpha=(255f*amount).roundToInt().coerceIn(0,255)
    }
    private fun bloom(c:Canvas,at:Float,y:Float,width:Float,height:Float,energy:Float,warm:Boolean){
        val save=c.save();c.translate(at,y);c.scale(width,height)
        tint(Color.WHITE,energy);brush.shader=if(warm)aura else haze
        c.drawCircle(0f,0f,1f,brush);brush.shader=null;c.restoreToCount(save)
    }
    private fun badge(c:Canvas,str:String,x:Float,y:Float,size:Float,color:Int,a:Float){
        caption.textSize=size;caption.color=color;caption.alpha=(255*a).roundToInt().coerceIn(0,255)
        c.drawText(str,x,y-(caption.ascent()+caption.descent())*.5f,caption)
    }

    private var stationY=Float.NaN
    private var stationAlpha=0f
    fun beginRoute() { stationY=Float.NaN }

    /** Both singers share the same rail in viewport space. Join successive moving nodes
     * directly so that the delayed spring of the next lyric never breaks the connection. */
    fun station(c:Canvas,label:String,edge:Float,bottom:Float,y:Float,
                gutter:Float,emphasis:Float,opacity:Float,progress:Float,unit:Float,first:Boolean,last:Boolean) {
        if (opacity<.012f) return
        val a=opacity.coerceIn(0f,1f)
        val e=emphasis.coerceIn(0f,1f)
        val x=edge-gutter*.246f
        val mid=edge-gutter*.716f
        val s=min(unit,gutter/53f)
        if (s<.15f) return
        val from=if (stationY.isNaN()) { if(first)y else 0f } else stationY
        val ring=(3.9f+2.16f*e)*s
        val start=if(stationY.isNaN())from else from+4.5f*s
        if (y-ring>start){
            val weight=if(stationY.isNaN())a else (a+stationAlpha)*.5f
            tint(pearl,weight*.64f);brush.strokeWidth=1.31f*s
            c.drawLine(x,start,x,y-ring,brush)
            if(e>.01f) {
                tint(warm,a*e);brush.strokeWidth=1.91f*s
                c.drawLine(x,start,x,start+(y-ring-start)*e,brush)
            }
        }
        if(!last && bottom>=c.height) {
            tint(pearl,a*.58f);brush.strokeWidth=s*1.31f;c.drawLine(x,y+ring,x,c.height.toFloat(),brush)
        }
        stationY=y; stationAlpha=a
        tint(if(e>.1f)warm else pearl,a);c.drawCircle(x,y,ring,brush)
        tint(ink,a);c.drawCircle(x,y,ring*.52f,brush)
        if(e>.01f){
            tint(warm,a*e);brush.strokeWidth=s*1.37f;brush.style=Paint.Style.STROKE
            c.drawArc(x-ring-2*s,y-ring-2*s,x+ring+2*s,y+ring+2*s,-90f,360f*progress,false,brush)
        }
        val pt=if(label.length>5)9.4f else 10.75f
        badge(c,label,mid,y,pt*s,if(e>.2f)warm else pearl,min(1f,a*1.24f))
    }

    /** Labels are generated once per line, including the true start time of a railway stop. */
    fun structure(c:Canvas,kind:VerseComposition,label:String,layout:StaticLayout,contentStart:Float,
                  contentEnd:Float,height:Float,gutter:Float,gap:Float,emphasis:Float,opacity:Float,
                  progress:Float,unit:Float,opposite:Boolean,last:Boolean,pressed:Boolean) {
        if (opacity<.012f || unit<=0f) return
        val y=layout.getLineBottom(0)*.5f
        val a=opacity.coerceIn(0f,1f)
        val e=emphasis.coerceIn(0f,1f)
        val l=contentStart;val r=contentEnd
        val sign=if(opposite) -1f else 1f
        val edge=if(opposite)r else l
        when(kind) {
            VerseComposition.TRACKS -> {
                val x=edge-sign*gutter*.65f
                val s=min(unit,gutter/34f)
                if(s<=.15f)return
                if (e>.02f && !pressed) {
                    bloom(c,edge+sign*34f*s,y,134f*s,45f*s,.24f*e*a,true)
                    val radius=15f*s
                    tint(warm,a*e*.9f);brush.strokeWidth=s*1.67f;brush.style=Paint.Style.STROKE
                    c.drawArc(x-radius,y-radius,x+radius,y+radius,-97f,328f,false,brush)
                    val angle=progress*6.2831853f-1.57f
                    tint(pearl,a*e);c.drawCircle(x+cos(angle)*radius,y+sin(angle)*radius,2.31f*s,brush)
                }
                badge(c,label,x,y,(if(label.length>2)10.1f else 13.18f)*s,warm,min(1f,a*1.23f)*if(pressed)1f-e else 1f)
                if (!last && !pressed){
                    tint(pearl,.3f*a);brush.strokeWidth=.87f*s
                    val lower=height+gap*.49f
                    c.drawLine(l,lower,r,lower,brush)
                }
            }
            VerseComposition.POEM -> if(e>.025f) {
                val save=c.save();c.translate(edge-sign*10f*unit,y);c.scale(unit,unit)
                drawLineMotif(c,btm.m.auraplayer.ui.player.LyricPvEffect.RIVER_SEAL,brush,0xffdb4f39.toInt(),progress,e*a)
                c.restoreToCount(save)
            }
            else -> Unit
        }
    }
}
