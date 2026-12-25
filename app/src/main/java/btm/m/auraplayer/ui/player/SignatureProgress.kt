// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import btm.m.auraplayer.playback.GlowProgressStyle
import kotlin.math.*

internal fun progressDistance(span: Float, fraction: Float): Float =
    if (fraction.isFinite() && span.isFinite()) span.coerceAtLeast(0f) * fraction.coerceIn(0f, 1f) else 0f

internal fun spectrumSmoothing(dt: Float, rising: Boolean): Float =
    if (dt.isFinite() && dt > 0f) 1f - exp(-dt / if (rising) .042f else .168f) else 0f

/** A stale sink (cast, pause, decoder reset) must not keep drawing the previous sound. */
internal fun spectrumIsFresh(now: Long, updated: Long) = now - updated in 0L until 280_000_000L

internal fun spectrumHeight(value: Float): Float =
    if (value.isFinite()) 8.6f * sqrt(value.coerceIn(0f, 1f)) else 0f

/** Player, coverflow dock and widget share the exact same drawing coordinates. */
internal class SignatureProgress(accent: Color, track: Color, private val light: Boolean) {
    private val base = if (light) Color(0xff131c32) else Color.White
    private val active = lerp(accent, base, if (light) .22f else .33f).copy(alpha = 1f)
    private val line = active.toArgb()
    private val core = lerp(active, base, .84f).toArgb()
    private val rail = lerp(track, base, .11f).copy(alpha = track.alpha.coerceIn(.24f,.44f)).toArgb()
    private val counter = if (light) 0xfffbfcff.toInt() else 0xff111729.toInt()
    private val colorLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val wave = Path()
    private val wash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0f,0f,1f,
            intArrayOf(active.copy(.66f).toArgb(), active.copy(.24f).toArgb(),active.copy(0f).toArgb()),
            floatArrayOf(0f,.37f,1f),Shader.TileMode.CLAMP)
    }
    private val trail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(-1f,0f,0f,0f,active.copy(0f).toArgb(),core,Shader.TileMode.CLAMP)
    }
    private val meterColors = IntArray(64) {
        val f = it / 63f
        val a = if (light) Color(0xff008279) else Color(0xff60f2bf)
        val b = if (light) Color(0xffb76709) else Color(0xffffd774)
        val c = if (light) Color(0xffbc3748) else Color(0xffff7361)
        when { f < .56f -> lerp(active, a, f / .56f); f < .83f -> lerp(a, b, (f-.56f)/.27f)
            else -> lerp(b, c, (f-.83f)/.17f) }.toArgb()
    }

    private val aurora by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f,0f,1f,0f,
                if (light) intArrayOf(0xff00706f.toInt(),0xff156dc0.toInt(),0xff6542ac.toInt(),0xffb43572.toInt())
                else intArrayOf(0xff74f7cc.toInt(),0xff75dfff.toInt(),0xffb1a2ff.toInt(),0xffffa5da.toInt()),
                null,Shader.TileMode.CLAMP)
        }
    }

    fun DrawScope.drawTrack(style: GlowProgressStyle, fraction: Float, turn: Float, dragging: Boolean,
                            bands: FloatArray? = null) {
        if (size.minDimension <= 0f) return
        drawIntoCanvas {
            val c = it.nativeCanvas
            val id = c.save()
            c.translate(0f, size.height * .5f)
            paint(c,style,size.width,min(density,size.height/21f),fraction,turn,dragging,bands)
            c.restoreToCount(id)
        }
    }

    // Only the ornament moves. The playhead always sits on the source scrub coordinate.
    fun paint(c: Canvas, style: GlowProgressStyle, length: Float, unit: Float, fraction: Float, turn: Float, dragging: Boolean, bands: FloatArray? = null) {
        if (unit <= 0f || length <= 0f) return
        val save = c.save()
        c.scale(unit, unit)
        val w = length / unit
        val x = progressDistance(w, fraction)
        val t = turn * 6.2831853f
        val pulse = .5f + .5f * cos(t*2f)
        val thumb = if (dragging) 6.7f else 4.15f
        val p = colorLine
        p.style = Paint.Style.FILL
        p.color = rail
        p.strokeWidth = if (style == GlowProgressStyle.TRANSIT) 3.15f else 2.4f
        if (style != GlowProgressStyle.SCALE && style != GlowProgressStyle.METER) {
            c.drawLine(if (style == GlowProgressStyle.TIDE) x else 0f, 0f, w, 0f, p)
        }
        when (style) {
            GlowProgressStyle.SPECTRUM -> {
                // The complete strip spans bass to treble. Only the bright portion encodes elapsed time.
                // Work in normalized X, preserving the very same gradient while scrubbing or resizing.
                val local = c.save()
                c.scale(w,1f)
                val brush = aurora
                if (bands != null && bands.isNotEmpty()) {
                    wave.rewind()
                    wave.moveTo(0f,-1.05f)
                    val step = 1f / bands.size
                    var y = -1.05f
                    for (i in bands.indices) {
                        val target = -1.05f - spectrumHeight(bands[i])
                        val mid = (i + .5f) * step
                        val delta = (if (i==0) .25f else .48f) * step
                        wave.cubicTo(mid-delta,y, mid-delta,target, mid,target)
                        y = target
                    }
                    wave.cubicTo(1f-step*.25f,y, 1f-step*.25f,-1.05f, 1f,-1.05f)
                    wave.lineTo(1f,0f); wave.lineTo(0f,0f); wave.close()
                    // A quieter reflection under the track keeps the thumb legible on art of either tone.
                    for (side in 0..1) {
                        if (side==1) c.scale(1f,-.62f)
                        brush.alpha = if (side==0) 92 else 45
                        c.drawPath(wave,brush)
                        val part = c.save()
                        c.clipRect(0f,-11f,x/w,1f)
                        brush.alpha = if (side==0) 209 else 108
                        c.drawPath(wave,brush)
                        c.restoreToCount(part)
                    }
                }
                c.restoreToCount(local)
                val baseLine = c.save()
                c.scale(w,1f)
                brush.alpha = 255
                c.drawRect(0f,-1.52f,x/w,1.52f,brush)
                c.restoreToCount(baseLine)
                p.color = core; p.strokeWidth = 1.1f; p.alpha = 182
                c.drawLine(0f,0f,x,0f,p)
                bloom(c,x,11f,10f)
                p.color=counter; val r = if (dragging) 3.7f else 2.7f
                c.drawRoundRect(x-r,-10.2f,x+r,10.2f,r,r,p)
                p.color=core; val inset = r-1f
                c.drawRoundRect(x-inset,-9.2f,x+inset,9.2f,inset,inset,p)
            }
            GlowProgressStyle.COMET -> {
                p.color = line; p.strokeWidth = 3.1f
                c.drawLine(0f,0f,x,0f,p)
                val tail = min(x, 85f + pulse * 14f)
                if (tail > .3f) {
                    val mark = c.save()
                    c.translate(x,0f); c.scale(tail,1f)
                    c.drawRect(-1f,-1.45f,0f,1.45f,trail)
                    c.scale(1f,2.7f); trail.alpha = 55
                    c.drawRect(-1f,-1.15f,0f,1.15f,trail); trail.alpha = 255
                    c.restoreToCount(mark)
                    for (i in 0..9) {
                        val u = (turn*3f + i*.417f) % 1f
                        val k = sin(u*3.14159f)
                        p.color = core; p.alpha = (k * 173f).toInt()
                        c.drawCircle(x-u*tail, (if (i%2==0) 1 else -1)*(2f+(i%4)*1.1f)*k, .42f+.52f*k, p)
                    }
                }
                bloom(c,x,thumb*3.1f,thumb*(1.8f+.41f*pulse))
                dot(c,x,thumb,core,line)
            }
            GlowProgressStyle.SCALE -> {
                val count = (w/25f).roundToInt().coerceIn(3,25)*5
                for (i in 0..count) {
                    val at = w*i/count
                    val strength = (1f-abs(at-x)/19f).coerceIn(0f,1f)
                    val h = (if (i%5 == 0) 5.5f else 2.25f) + strength*(1.45f+pulse*.74f)
                    p.strokeWidth = if (i%5 == 0) 2.25f else 1.55f
                    p.color = if (at<=x) line else rail
                    c.drawLine(at,-h,at,h,p)
                }
                bloom(c,x,8f,10f)
                p.color = core
                val r = if (dragging) 2.9f else 1.85f
                c.drawRoundRect(x-r,-9.2f,x+r,9.2f,r,r,p)
            }
            GlowProgressStyle.TIDE -> {
                val n = ceil(x / 2.35f).toInt().coerceIn(1,304)
                for (k in 1 downTo 0) {
                    wave.rewind(); wave.moveTo(0f,0f)
                    for (i in 1..n) {
                        val at = x*i/n
                        val edge = min(1f,min(at,x-at)/16f).coerceAtLeast(0f)
                        val amp = if (k==0) 5.75f else -4.1f
                        val y = amp * edge * sin(.113f*at - 3f*t + k*.55f) * (.73f+.27f*sin(.041f*at+t))
                        wave.lineTo(at,y)
                    }
                    p.style = Paint.Style.STROKE; p.strokeWidth = if (k==0) 2.45f else 1.7f
                    p.color = if (k==0) line else core
                    if (k==1) p.alpha = 144
                    c.drawPath(wave,p)
                }
                p.style = Paint.Style.FILL
                bloom(c,x,12f,10f); dot(c,x,thumb+1.1f,line,counter)
            }
            GlowProgressStyle.METER -> {
                val count = (w/6.3f).roundToInt().coerceIn(9,120)
                val step = w/count
                val gap = min(step*.31f,1.95f)
                for (i in 0 until count) {
                    val left = step*i + .5f*gap
                    val right = step*(i+1) - .5f*gap
                    val hue = meterColors[i*63/(count-1)]
                    val h = if (i%5 == 0) 5.45f else 4.2f
                    p.color = rail
                    c.drawRoundRect(left,-h,right,h,.95f,.95f,p)
                    if (left<x) {
                        p.color = hue
                        c.drawRoundRect(left,-h,min(x,right),h,.95f,.95f,p)
                        p.alpha = (42f + 21f*pulse).toInt()
                        c.drawRoundRect(left,-h-1.6f,min(x,right),h+1.6f,1.4f,1.4f,p)
                    }
                }
                p.color=core
                val r = if (dragging) 2.4f else 1.45f
                c.drawRoundRect(x-r,-8.6f,x+r,8.6f,r,r,p)
            }
            GlowProgressStyle.TRANSIT -> {
                p.color = line; p.strokeWidth = 3.45f
                c.drawLine(0f,0f,x,0f,p)
                val stops = (w/42f).roundToInt().coerceIn(3,12)
                for (i in 0..stops) {
                    val at = w*i/stops
                    val r = if (i%3==0 || i==stops) 3.65f else 2.55f
                    if (abs(at-x) < thumb+1f) continue
                    p.color=if(at<=x) line else rail
                    c.drawCircle(at,0f,r,p)
                    if (r>3f) { p.color=counter; c.drawCircle(at,0f,1.48f,p) }
                }
                p.color=line; p.style=Paint.Style.STROKE; p.strokeWidth=1.2f
                p.alpha=(105f*(1f-pulse)).toInt(); c.drawCircle(x,0f,thumb+2.5f+3f*pulse,p)
                p.style=Paint.Style.FILL
                dot(c,x,thumb+1.35f,core,counter)
            }
            else -> Unit
        }
        c.restoreToCount(save)
    }

    private fun bloom(c: Canvas, x: Float, rx: Float, ry: Float) {
        val k=c.save(); c.translate(x,0f); c.scale(rx,ry); c.drawCircle(0f,0f,1f,wash); c.restoreToCount(k)
    }
    private fun dot(c: Canvas,x: Float,r: Float,outer: Int,inner: Int) {
        colorLine.color=outer; c.drawCircle(x,0f,r,colorLine)
        colorLine.color=inner; c.drawCircle(x,0f,r*.49f,colorLine)
    }
}
