// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.graphics.Canvas.VertexMode
import android.graphics.Paint
import android.graphics.PathMeasure
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import btm.m.auraplayer.data.IntroTiming
import kotlin.math.*

internal const val BAND_STEPS = 80
private val levels = floatArrayOf(0f, .012f, .045f, .14f, .29f, .48f, .64f, .78f, .90f, .966f, .993f, 1f)
private val rows = levels.size
private val triangles = ShortArray(BAND_STEPS * (rows - 1) * 6).also { indices ->
    var i = 0
    for (x in 0 until BAND_STEPS) for (y in 0 until rows - 1) {
        val a = x * rows + y
        indices[i++] = a.toShort(); indices[i++] = (a + rows).toShort(); indices[i++] = (a + 1).toShort()
        indices[i++] = (a + 1).toShort(); indices[i++] = (a + rows).toShort(); indices[i++] = (a + rows + 1).toShort()
    }
}

internal fun mixF(a: Float, b: Float, t: Float) = a + (b - a) * t

private fun mixColor(a: Int, b: Int, t: Float): Int {
    val v = (t * 256f).toInt().coerceIn(0, 256)
    val u = 256 - v
    val rb = ((a and 0xff00ff) * u + (b and 0xff00ff) * v) ushr 8 and 0xff00ff
    val ag = ((a ushr 8 and 0xff00ff) * u + (b ushr 8 and 0xff00ff) * v) and 0xff00ff00.toInt()
    return rb or ag
}

private fun tone(rgb: Int, a: Float = 1f) = ((255f * a).roundToInt().coerceIn(0, 255) shl 24) or (rgb and 0xffffff)
private fun gradient(palette: IntArray, v: Float): Int {
    val x = v.coerceIn(0f, 1f) * palette.lastIndex
    val i = x.toInt().coerceAtMost(palette.lastIndex - 1)
    return mixColor(palette[i], palette[i + 1], x - i)
}

/** Split the actual launcher contour into two arcs, from the upper tip to the lower tip. */
private class Contour(path: Path, start: Offset, end: Offset) {
    private val measure = PathMeasure(path.asAndroidPath(), true)
    private val length = measure.length
    private val point = FloatArray(2)
    private fun nearest(target: Offset): Float {
        var minimum = Float.MAX_VALUE
        var result = 0f
        for (i in 0..256) {
            val d = length * i / 256f
            measure.getPosTan(d, point, null)
            val dx = point[0] - target.x
            val dy = point[1] - target.y
            val error = dx * dx + dy * dy
            if (error < minimum) { minimum = error; result = d }
        }
        return result
    }
    private val from = nearest(start)
    private val distance = (nearest(end) - from + length) % length
    fun sample(u: Float, reverse: Boolean): Offset {
        val d = from + u * (if (reverse) distance - length else distance)
        measure.getPosTan((d + length) % length, point, null)
        return Offset(point[0] - 256f, point[1] - 256f)
    }
}

/** One connected surface per stroke. No per-frame Path tessellation, shader compilation or bitmaps. */
internal class IntroBand(
    private val index: Int, private val style: Int, path: Path, size: Size,
    private val dark: Boolean, private val ink: InkLandscape?, markDark: Boolean,
) {
    private val w = size.width
    private val h = size.height
    private val r = size.minDimension
    private val first = FloatArray((BAND_STEPS + 1) * 4)
    private val scene = FloatArray(first.size)
    private val vertices = FloatArray((BAND_STEPS + 1) * rows * 2)
    private val pigments = IntArray(vertices.size / 2)
    private val source = IntArray(pigments.size)
    private val colors = IntArray(pigments.size)
    private val paint = Paint().apply { color = android.graphics.Color.WHITE }
    private val xWave = FloatArray(7)
    private val widthWave = FloatArray(7)
    private val rim = floatArrayOf(-.66f, -.635f, -.60f, -.46f, -.32f, -.115f, .07f, .25f, .39f, .46f, .495f, .525f)

    init {
        val identity = OpeningMarks.get(style)
        val tips = identity.tips
        val step = index * 4
        val contour = Contour(path, Offset(tips[step], tips[step+1]), Offset(tips[step+2], tips[step+3]))
        val base = identity.ramp(markDark, index)
        val spectrum = when (index) {
            0 -> intArrayOf(0x122989,0x5755EB,0x82A4FF,0xD1BAFF,0xFF8DA8,0xCB7FFF,0x664DF5,0x1529A1)
            1 -> intArrayOf(0x151341,0x225BEB,0x63E8FF,0x2867F3,0x211A90,0x7850ED,0xE6CAFF,0x694FF7,0x2436C4)
            else -> intArrayOf(0x122676,0x2176F6,0x70E8FF,0x605BF5,0x2F32A9,0x867EED,0x73CBFF,0x4844F8,0x17267B)
        }
        val sheen = floatArrayOf(.76f,.52f,-.33f,-.61f,-.36f,-.12f,.11f,.25f,.49f,.72f,.94f,.74f)
        val record = intArrayOf(0x7186FD,0xA9F0FF,0x477AF3,0x6956ED,0xC7A3FF,0x5A78DF,0x9CE8FF)
        val blues = if (dark) intArrayOf(0x72B9D7, 0x4189B3, 0x1A507E) else intArrayOf(0xB0E0DC, 0x76B6DA, 0x5889BD)
        for (j in 0..BAND_STEPS) {
            val u = j.toFloat() / BAND_STEPS
            val a = contour.sample(u, false)
            val b = contour.sample(u, true)
            val i = j * 4
            first[i] = a.x; first[i + 1] = a.y; first[i + 2] = b.x; first[i + 3] = b.y
            val edge = gradient(spectrum, u)
            val ends = IntroMotion.smooth(min(u, 1f - u), 0f, .085f)
            for (k in levels.indices) {
                val v = levels[k]
                val at = j * rows + k
                val weight = if (k == 0 || k == rows - 1) 0f else 1f
                val tint = gradient(base, .07f + u * .88f - (v - .5f) * .13f)
                source[at] = tone(tint, weight)
                pigments[at] = when (style) {
                    1 -> tone(gradient(record, (u + index / 4f) % 1f), weight * (.93f - v * .50f))
                    2 -> {
                        val edgeLight = if (dark) 0xE3FCFF else 0xF8FCFF
                        val haze = IntroMotion.smooth(v, 0f, .16f) * (1f - IntroMotion.smooth(v, .16f, 1f))
                        val falloff = if (index == 0) .42f else if (index == 1) .72f else .94f
                        val soft = mixColor(blues[index], edgeLight, (.55f - v * 1.37f).coerceAtLeast(0f))
                        tone(soft, ends * haze * falloff)
                    }
                    IntroTiming.INK -> tone(ink!!.colors[index], ends * weight * (1f - v) * (1f - .60f * v) * .94f)
                    else -> tone(mixColor(edge, if (sheen[k] < 0) 0x000B33 else 0xEFFFFF, abs(sheen[k])),
                        weight * if (index == 1) .98f else .84f)
                }
            }
        }
    }

    private fun cubic(curve: FloatArray, u: Float): Float {
        val i = if (u < .5f) 0 else 3
        val x = if (i == 0) 2f * u else 2f * u - 1f
        val y = 1f - x
        return y*y*y*curve[i] + 3f*x*y*y*curve[i+1] + 3f*x*x*y*curve[i+2] + x*x*x*curve[i+3]
    }

    private fun wave(t: Float) {
        val p = 1.88f + t * 4.9f - index * .94f
        val amp = r * (.21f + index * .023f)
        val line = h * .5f + r * (.21f + (index - 1) * .047f)
        val crest = line + amp * .25f * sin(p)
        val slope = amp * (.82f * cos(p) - .3f)
        xWave[0] = line + amp * (.6f * sin(p + 1.7f) - .46f)
        xWave[1] = line + amp * (1.64f * cos(p + .7f) - .38f)
        xWave[2] = crest - slope; xWave[3] = crest; xWave[4] = crest + slope
        xWave[5] = line - amp * (1.56f * cos(p - .36f) + .24f)
        xWave[6] = line - amp * (.38f + .98f * sin(p + 2.25f))
        val thick = r * (if (index == 1) .24f else .17f)
        for (j in 0..6) widthWave[j] = thick * sin(j * 1.35f + p * .84f)
        val mid = thick * .42f * sin(p + 2.14f)
        val twist = thick * 1.33f * cos(p + .42f)
        widthWave[2] = mid - twist; widthWave[3] = mid; widthWave[4] = mid + twist
        for (j in 0..BAND_STEPS) {
            val u = j.toFloat() / BAND_STEPS
            val x = (u * 1.20f - .10f) * w
            val y = cubic(xWave, u)
            val raw = cubic(widthWave, u)
            val breadth = sqrt(raw * raw + r * r * .00018f) * IntroMotion.smooth(min(u,1f-u), 0f, .093f)
            setLine(j, x, y - .66f * breadth, x, y + .525f * breadth)
        }
    }

    private fun setLine(j: Int, x: Float, y: Float, x2: Float, y2: Float) {
        val i = j * 4
        scene[i] = x; scene[i+1] = y; scene[i+2] = x2; scene[i+3] = y2
    }

    fun prepare(t: Float) {
        when (style) {
            1 -> {
                // Increase curvature along the strip itself. Linear interpolation of closed rings
                // makes them cross their own centres when straightening toward the navigation bar.
                val curl = IntroMotion.curl(t)
                val rad = (.417f - index * .104f) * r
                val ellipse = .47f + .036f * sin(t * 4f)
                val cy = h * .5f + recordOffset(w, h) * r
                val range = r * (.86f - .095f * index)
                val circumference = mixF(range, rad * 2f * PI.toFloat(), curl * curl)
                val curvature = (2f * PI.toFloat() * curl).coerceAtLeast(.0005f)
                val bendRadius = circumference / curvature
                for (j in 0..BAND_STEPS) {
                    val u = j.toFloat() / BAND_STEPS
                    val angle = curvature * (u - .5f)
                    val dx = sin(angle); val dy = cos(angle)
                    val x = w * .5f + bendRadius * dx
                    val y = cy + (bendRadius * (1f - dy) - rad * curl + (index - 1) * .127f * r * (1f - curl)) * ellipse
                    val width = r * .069f * (.13f * curl + .87f * sin(u * PI.toFloat()))
                    setLine(j, x, y, x - width * dx, y + width * dy * ellipse)
                }
            }
            2 -> {
                for (j in 0..BAND_STEPS) {
                    val u = j.toFloat() / BAND_STEPS
                    val x = w * (u * 1.2f - .1f)
                    val drift = 1.73f * t + index * 1.02f
                    val y = h * .5f + r * (.088f + .092f * index + .075f * sin(u * 6.8f + drift) +
                        .043f * cos(11f*u - 2f*t + index*.49f) - .04f * sin(4.9f*u - t*1.8f))
                    val softness = (.42f + .04f * index) * r
                    setLine(j, x, y - .043f * r, x, y + softness)
                }
            }
            IntroTiming.INK -> for (j in 0..BAND_STEPS) {
                val x = ink!!.x(index, j.toFloat() / BAND_STEPS, t)
                val y = ink.ridge(index, j)
                setLine(j, x, y, x, ink.bottom(index))
            }
            else -> wave(t)
        }
    }

    fun light(): Offset {
        val i = BAND_STEPS / 2 * 4
        return Offset(scene[i], mixF(scene[i + 1], scene[i + 3], .93f))
    }

    fun draw(scope: DrawScope, t: Float, dock: Rect, icon: Rect?, startScale: Float, opacity: Float) {
        val enter = if (style == 1) IntroMotion.smooth(t, .125f + index * .011f, .299f + index * .010f)
            else IntroMotion.unfold(t, index)
        val settle = if (style == 1) IntroMotion.smooth(t, .652f + .009f * index, .91f + .011f * index)
            else IntroMotion.returnStroke(t, index)
        val bend = 4f * settle * (1f - settle)
        val morph = 4f * enter * (1f - enter)
        val pitch = if (icon != null) -.022f else .038f
        val blend = IntroMotion.smooth(enter, 0f, .38f) *
            if (icon != null) 1f - IntroMotion.smooth(settle, .76f, .995f) else 1f
        val shrink = (1f - enter) * startScale
        val strength = enter * (1f - settle)
        val cx = w/2f; val cy = h/2f
        val rad = min(dock.width / 6f, dock.height * .5f)
        val part = dock.width / 3f
        val margin = min(1.2f * scope.density, dock.width / 96f)
        val toBar = if (icon == null) IntroMotion.smooth(settle, .67f, .98f) else 0f
        val finalColor = when (style) {
            IntroTiming.INK -> if (dark) 0x80ADA6 else 0x477A74
            2 -> if (dark) 0x6CC6E4 else 0x569CCA
            else -> if (dark) 0x92AEFF else 0x5688FA
        }
        for (j in 0..BAND_STEPS) {
            val u = j.toFloat() / BAND_STEPS
            val i = j * 4
            val yArc = r * (pitch * (u - .5f) * bend + (index - 1) * .019f * morph)
            val xArc = r * (index - 1) * (.061f * morph + .035f * bend)
            val x = cx * (1f - enter) + xArc
            val y = cy * (1f - enter) + yArc
            val leftX: Float; val leftY: Float; val rightX: Float; val rightY: Float
            if (icon == null) {
                val px = margin + u * (part - 2f*margin)
                val dx = (rad - min(px - margin, part - margin - px)).coerceAtLeast(0f)
                val dy = sqrt((rad*rad - dx*dx).coerceAtLeast(0f))
                leftX = dock.left + part * index + px; rightX = leftX
                leftY = dock.center.y - dy; rightY = dock.center.y + dy
            } else {
                val scale = icon.width / 512f
                leftX = icon.center.x + first[i] * scale; leftY = icon.center.y + first[i+1] * scale
                rightX = icon.center.x + first[i+2] * scale; rightY = icon.center.y + first[i+3] * scale
            }
            val taper = if (style == 2 || style == IntroTiming.INK) {
                IntroMotion.smooth(min(u, 1f - u), 0f, .12f) * .92f + .08f
            } else 1f
            val laneCurve = if (icon != null) 4f * settle * (1f-settle) * (index - 1) * .038f * r else 0f
            val ax = (x + first[i] * shrink) * (1f - settle) + scene[i] * strength + leftX * settle
            val ay = (y + first[i+1] * shrink) * (1f - settle) + scene[i+1] * strength + leftY * settle + laneCurve
            val bx = (x + first[i+2] * shrink) * (1f - settle) + scene[i+2] * strength + rightX * settle
            val bottom = mixF(scene[i+1], scene[i+3], taper)
            val by = (y + first[i+3] * shrink) * (1f - settle) + bottom * strength + rightY * settle + laneCurve
            for (k in levels.indices) {
                val at = j * rows + k
                val v = if (style == 0) mixF(levels[k], (rim[k] + .66f) / 1.185f, strength) else levels[k]
                vertices[2*at] = mixF(ax, bx, v)
                vertices[2*at+1] = mixF(ay, by, v)
                val surface = if (blend >= 1f) pigments[at] else mixColor(source[at], pigments[at], blend)
                colors[at] = if (toBar <= 0f) surface else mixColor(surface,
                    tone(finalColor, if (k == 0 || k == rows - 1) 0f else .49f), toBar)
            }
        }
        paint.alpha = (opacity * 255f).roundToInt().coerceIn(0, 255)
        scope.drawContext.canvas.nativeCanvas.drawVertices(VertexMode.TRIANGLES, vertices.size, vertices, 0,
            null, 0, colors, 0, triangles, 0, triangles.size, paint)
    }
}
