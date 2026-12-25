// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.lyrics

import android.graphics.*
import kotlin.math.*

/** A right-to-left, upright Chinese reading surface. Tap regions follow the moving columns.
 * Mixed writing, annotations, simultaneous vocals and the full browsing list use horizontal layout. */
internal class RiverScroll {
    private val writing = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { textAlign=Paint.Align.CENTER }
    private val stamp = Paint(Paint.ANTI_ALIAS_FLAG).apply {strokeCap=Paint.Cap.ROUND}
    private val boxes=Array(7){RectF()}
    private val indices=IntArray(7){-1}
    private var count=0
    private var anchor=-1
    private var previous=-1
    private var started=0L
    private var direction=1
    var amount=0f
        private set
    private var capacity=0
    private var em=0f
    private var pitch=0f
    private var wide=false
    private var initial=true
    private var admitted=BooleanArray(0)
    private var maxLength=-1
    fun reset(){ anchor=-1; previous=-1; count=0; amount=0f; initial=true; maxLength=-1 }
    fun hit(x:Float,y:Float):Int {
        if(amount<.52f)return -1
        for(k in count-1 downTo 0) if(boxes[k].contains(x,y))return indices[k]
        return -1
    }
    fun bounds(index:Int):RectF? {
        for(k in count-1 downTo 0) if(indices[k]==index) return RectF(boxes[k])
        return null
    }
    fun update(lines:List<LyricLine>, index:Int, mode:Int, allowed:Boolean, size:Float,
               w:Float,h:Float,dt:Float,now:Long,browsing:Boolean,still:Boolean,landscape:Boolean):Boolean {
        val line = lines.getOrNull(index)
        em=size*1.086f
        capacity=verticalCapacity(h,em)
        pitch=em*1.59f
        wide=landscape
        val room = w*(if(wide).66f else .453f)
        val maxColumns=if(pitch>0f) 1+floor((room-em*.74f)/pitch).toInt().coerceIn(0,2) else 0
        val limit=if(capacity>=5 && maxColumns>=2)capacity*maxColumns else 0
        if (limit!=maxLength){
            admitted=columnPassages(lines,mode,limit)
            maxLength=limit
        }
        val eligible=allowed && !browsing && line!=null && admitted[index]
        val target=if(eligible)1f else 0f
        amount=if(initial || still)target else LyricMotion.approach(amount,target,dt,.082f)
        if(abs(amount-target)<.006f)amount=target
        if(eligible && anchor!=index){
            val adjacent = abs(index-anchor)==1 && anchor in lines.indices && amount>.6f
            previous = if (adjacent && !still) anchor else -1
            direction = if(index>anchor)1 else -1
            anchor=index; started=now
        }
        if(!eligible && amount==0f) { previous=-1;anchor=-1;count=0 }
        initial=false
        return amount!=target || previous>=0 && now-started<640L
    }
    private fun suitable(l:LyricLine,mode:Int) = !l.opposite && l.bg==null && l.under(mode)==null && columnText(l.text)
    private fun columns(l:LyricLine) = (l.text.length+capacity.coerceAtLeast(1)-1)/capacity.coerceAtLeast(1)
    fun render(c:Canvas, lines:List<LyricLine>, mode:Int,w:Float,h:Float,now:Long,ms:Int,
               typeface:Typeface,baseInk:Int,still:Boolean,printer:VersePrint) {
        count=0
        val selected=lines.getOrNull(anchor) ?: return
        if (capacity<1 || amount<=0f) return
        val progress=if(previous<0 || still)1f else ((now-started)/610f).coerceIn(0f,1f)
        val hold=(1f-progress).pow(3)
        val cx = w * (if(wide).66f else .453f)
        val bank=if(wide)w else w*.687f
        // Columns converge on the same stroke as the previous phrase recedes to the right.
        val travel=if(direction>0)columns(lines.getOrNull(previous)?:selected) else columns(selected)
        val x=cx-hold*direction*pitch*travel
        writing.typeface=typeface
        var next=x+pitch
        for(i in anchor-1 downTo max(0,anchor-2)) {
            val l=lines[i]
            if(!suitable(l,mode))break
            val at=next+pitch*(columns(l)-1)
            if(at>bank-.48f*em && i!=previous)break
            val a = if (i==previous) hold else 0f
            val quiet=(if (wide) .56f else .49f) * ((bank-at-.30f*em)/(.63f*em)).coerceIn(0f,1f)
            column(c,l,i,at,w,h,ms,a,quiet,baseInk,still)
            next=at+pitch
        }
        var following=x-pitch*columns(selected)
        for (i in anchor+1..min(anchor+3,lines.lastIndex)) {
            val l=lines[i]
            if(!suitable(l,mode))break
            if(following-(columns(l)-1)*pitch<em*.62f)break
            val a = if(i==previous)hold else 0f
            column(c,l,i,following,w,h,ms,a,if(i==anchor+1).656f else .465f,baseInk,still)
            following-=pitch*columns(l)
        }
        column(c,selected,anchor,x,w,h,ms,1f-hold,.55f,baseInk,still,printer)
    }
    private fun column(c:Canvas,l:LyricLine,i:Int,x:Float,w:Float,h:Float,ms:Int,f:Float,rest:Float,baseInk:Int,still:Boolean,printer:VersePrint?=null){
        val scale=.704f+.296f*f
        val gap=em*1.145f*scale
        val cols=columns(l)
        val chars=(l.text.length+cols-1)/cols
        val height=chars*gap
        val top=((h-height)*(.315f+(1f-f)*(.31f+.2f*sin(i*1.22f)))).coerceAtLeast(h*.054f)
        val pen=traceCursor(l,ms)
        val opacity=amount*(rest+(1f-rest)*f)
        if(opacity<.018f)return
        val left=x-(cols-1)*pitch
        if(count<indices.size && x>0f && left<w) {
            indices[count]=i
            boxes[count++].set(left-em*.63f,top-em*.13f,x+em*.63f,top+height+.39f*em)
        }
        writing.textSize=em*scale
        val center=(writing.ascent()+writing.descent())*-.5f
        if(!still && printer!=null)for(k in 0 until cols){
            val length=min(chars,l.text.length-k*chars)*gap
            printer.calligraphicWash(c,x-k*pitch,top-.33f*em,length+.65f*em,em,f*amount,
                .33f+.67f*((pen-k*chars)/chars).coerceIn(0f,1f),true)
        }
        for(j in l.text.indices) {
            val dx=x-(j/chars)*pitch
            val dy=top+gap*(j%chars+.5f)
            val hot=(1f-abs(pen-j-.5f)/1.43f).coerceIn(0f,1f)*f
            val written = (pen-j+.15f).coerceIn(0f,1f)
            writing.color=if(hot>.42f) 0xffffdda1.toInt() else baseInk
            writing.alpha = (255*opacity*(1f-(1f-written)*f*.33f)).toInt().coerceIn(0,255)
            if(!still) writing.setShadowLayer(em*(.073f+.096f*hot),0f,.041f*em,if(hot>.1f)0xc5faac60.toInt() else 0xfa001922.toInt())
            else writing.clearShadowLayer()
            val saved=c.save()
            if (!still && hot>.01f) {
                c.scale(1f+hot*.157f,1f+hot*.157f,dx,dy)
                stamp.style=Paint.Style.FILL;stamp.color=0xffffcc81.toInt()
                for(n in 0..9){
                    val u=((n*.257f+ms*.00067f)%1f)
                    stamp.alpha=(hot*amount*sin(u*3.14159f)*236f).toInt().coerceIn(0,255)
                    val sx=dx+(if(n%2==0)1 else -1)*(.504f+.158f*u)*em
                    c.drawCircle(sx,dy+em*(.74f-u*1.53f),em*(.018f+n%3*.008f),stamp)
                }
            }
            c.drawText(l.text,j,j+1,dx,dy+center,writing)
            c.restoreToCount(saved)
        }
        if(f>.028f){
            val s=c.save();val r=em*.035f
            c.translate(x+em*.49f,top-.165f*em)
            c.scale(r,r)
            drawLineMotif(c,btm.m.auraplayer.ui.player.LyricPvEffect.RIVER_SEAL,stamp,0xffdb4f39.toInt(),0f,f*amount)
            c.restoreToCount(s)
        }
    }
}
