// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.graphics.*
import kotlin.math.*

/** A progress trace driven entirely by media position. No audio capture, sampling or separate timer. */
internal class RiverLine(private val density:Float) {
    private val brush=Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND }
    private val river=Path()
    fun draw(canvas:Canvas,start:Float,end:Float,y:Float,t:Float,ink:Int,ms:Long,moving:Boolean,large:Boolean=false) {
        val span=end-start
        if(span<=density*2) return
        val edge=start+span*t.coerceIn(0f,1f)
        brush.strokeWidth=density*(if(large)2.3f else 1.15f)
        brush.style=Paint.Style.STROKE;brush.color=fadeInk(ink,.25f)
        canvas.drawLine(start,y,end,y,brush)
        val phase=(ms%4200L)/4200.0*2.0*PI
        val amp=if(large)3.4f else 1.35f
        brush.color=ink
        if(moving && edge>start+3*density) {
            river.rewind();river.moveTo(start,y)
            val n=((edge-start)/(2.7f*density)).roundToInt().coerceIn(4,148)
            for(i in 1..n) {
                val x=start+(edge-start)*i/n
                val u=(edge-x)/(density*if(large)46f else 25f)
                val wave=sin(u*5.2+phase)*sin(min(1f,u)*PI/2)*exp(-u*.52)*sin(min(1f,(x-start)/(density*8))*PI/2)
                river.lineTo(x,y+density*amp*wave.toFloat())
            }
            canvas.drawPath(river,brush)
        } else canvas.drawLine(start,y,edge,y,brush)
        brush.style=Paint.Style.FILL
        val dot=density*if(large)4.3f else 1.95f
        brush.color=fadeInk(ink,.16f);canvas.drawCircle(edge,y,dot*1.95f,brush)
        brush.color=ink;canvas.drawCircle(edge,y,dot,brush)
    }
}
