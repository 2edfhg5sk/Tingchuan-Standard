// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.lyrics

import android.graphics.Canvas
import android.graphics.Paint
import btm.m.auraplayer.ui.player.LyricPvEffect
import kotlin.math.*

internal fun traceCursor(line: LyricLine, ms: Int): Float {
    val count = line.text.length.toFloat()
    if (line.hasWords()) return line.sungChars(ms).coerceIn(0f, count)
    val duration = line.end.toLong() - line.start
    if (duration <= 0L) return if (ms >= line.start) count else 0f
    return count * ((ms.toLong()-line.start).toFloat() / duration).coerceIn(0f,1f)
}

/** Small margin cues move with the singer, and hold still on pause. */
internal fun drawLineMotif(canvas: Canvas, effect: LyricPvEffect, p: Paint, color: Int, t: Float, alpha: Float) {
    p.color=color; p.alpha=(alpha*239f).toInt(); p.style=Paint.Style.FILL
    p.strokeWidth=1.35f; p.strokeCap=Paint.Cap.ROUND
    when(effect) {
        LyricPvEffect.RIVER_SEAL -> {
            canvas.rotate(-7f)
            canvas.drawRoundRect(-4.7f,-6.2f,4.7f,6.2f,1.35f,1.35f,p)
            p.color=0xffffead1.toInt();p.alpha=(alpha*225f).toInt();p.strokeWidth=1.08f
            for(i in -1..1) canvas.drawLine(2.25f*i,-2.6f,2.25f*i-(if(i==-1) .59f else 0f),2.8f,p)
        }
        LyricPvEffect.GROOVE -> {
            p.style=Paint.Style.STROKE
            canvas.drawCircle(0f,0f,2f,p)
            canvas.drawArc(-5f,-5f,5f,5f,360f*t,264f,false,p)
        }
        LyricPvEffect.STATION -> {
            canvas.drawLine(0f,-8f,0f,8f,p)
            canvas.drawCircle(0f,0f,3.6f,p)
            p.color=0xff152842.toInt();p.alpha=(alpha*255f).toInt()
            canvas.drawCircle(0f,0f,1.7f,p)
        }
        LyricPvEffect.PLANKTON -> {
            for(i in 0..2) canvas.drawCircle(2.3f*cos(3.14159f*t+i*2.1f),6f*(i-1f)-2.4f*t,1.25f+i*.46f,p)
        }
        LyricPvEffect.SOLAR_LIMB -> {
            p.style=Paint.Style.STROKE
            canvas.drawArc(-4.5f,-4.5f,4.5f,4.5f,-92f,359f*t,false,p)
            p.style=Paint.Style.FILL
            canvas.drawCircle(0f,0f,2.15f,p)
        }
        else -> Unit
    }
    p.style=Paint.Style.FILL
}
