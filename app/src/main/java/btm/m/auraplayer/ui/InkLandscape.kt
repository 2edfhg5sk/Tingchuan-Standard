// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import kotlin.math.*
import kotlin.random.Random

/** Three independent ink washes. Their top edges are also the destination contours of the logo. */
internal class InkLandscape(size: Size, private val dark: Boolean) {
    private val r = size.minDimension
    private val w = size.width
    private val cy = size.height * .5f
    private val span = w * 1.20f
    private val water = cy + .314f * r
    val colors = if (dark) intArrayOf(0x658886, 0x386664, 0x133F41) else intArrayOf(0xABBBB5, 0x658886, 0x254B4B)
    private val pigment = if (dark) Color(0xFFCCD8C9) else Color(0xFF172F30)
    private val wake = if (dark) Color(0xFFADD4C7) else Color(0xFF537D7C)
    private val grid = Array(3) { i ->
        val random = Random(314 + i)
        FloatArray(BAND_STEPS + 1) { j ->
            val x = j.toFloat() / BAND_STEPS * 1.2f - .10f
            fun mass(at: Float, width: Float): Float {
                val d = abs(x - at) / width
                return exp(-d.pow(1.46f))
            }
            val crags = when (i) {
                0 -> .16f * mass(.06f,.17f) + .212f * mass(.26f,.086f) + .059f * mass(.50f,.095f) +
                    .275f * mass(.91f,.095f) + .046f * mass(.76f,.05f)
                1 -> .27f * mass(.08f,.134f) + .13f * mass(.225f,.066f) + .075f * mass(.39f,.073f) +
                    .21f * mass(.97f,.183f) + .05f * mass(.55f,.05f)
                else -> .27f * mass(.0f,.185f) + .072f * mass(.24f,.076f) +
                    .19f * mass(.971f,.13f) + .085f * mass(.77f, .098f)
            }
            val rock = .923f + .073f * sin(x * 67f + i) + .039f * cos(x * 138f) + .15f * random.nextFloat()
            water - r * ((2 - i) * .054f + .015f + crags * rock)
        }
    }
    private val top = cy - .32f * r
    private val unit = span / 1152f
    private val lower = water + .16f * r
    private val hull = Path().apply {
        moveTo(-59f,-8f); cubicTo(-36f, -3f, 32f, -4f, 60f, -10f)
        quadraticTo(46f, 2f, 27f, 2f); lineTo(-38f,2f); close()
        moveTo(-26f,-5f); quadraticTo(-16f,-29f, 13f,-21f); lineTo(25f,-6f); close()
    }
    private val sail = Path().apply {
        moveTo(12f,-75f); quadraticTo(-6f,-53f,-12f,-26f); lineTo(11f,-29f); close()
    }
    private val birds = Path()
    private val wing = Stroke(max(1.2f, r * .0026f), cap = StrokeCap.Round)
    private val mist = Brush.horizontalGradient(listOf(wake.copy(alpha=0f), wake, wake.copy(alpha=0f)),
        startX = -r * .13f, endX = r * .13f)

    fun x(layer: Int, u: Float, t: Float) = (u - .5f) * span + w * .5f + (t - .47f) * r * (.022f + layer * .084f)
    fun ridge(layer: Int, index: Int) = grid[layer][index]
    fun bottom(layer: Int) = water + r * (.062f + layer * .029f)

    /** A small, deterministic brush texture per ridge. Built once, off the frame loop. */
    fun textures(): List<ImageBitmap> = List(3) { index ->
        val bitmap = Bitmap.createBitmap(1152, ceil((lower - top) / unit).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val random = Random(7604 + index)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            color = if (dark) 0xFF06181D.toInt() else 0xFF0C3030.toInt()
        }
        fun yAt(px: Float): Float {
            val sample = px / 1152f * BAND_STEPS
            val j = sample.toInt().coerceIn(0, BAND_STEPS - 1)
            return (mixF(grid[index][j], grid[index][j+1], sample - j) - top) / unit
        }
        val limit = (water - top) / unit
        val factor = r / unit / 960f
        // Short downward dry-brush strokes and sparse silhouettes along the nearest bank.
        for (i in 0..1149 step 2) {
            val px = i.toFloat()
            val py = yAt(px)
            val room = (limit - py).coerceAtLeast(1f)
            val height = min(room * .91f, factor * (18f + random.nextFloat() * 145f))
            val slope = ((yAt(px+2f) - py) * .09f).coerceIn(-.11f, .11f)
            val dx = (slope + .059f * sin(px * .057f)) * height
            pen.strokeWidth = factor * (1f + random.nextFloat() * 6f)
            pen.alpha = random.nextInt(8, 29)
            canvas.drawLine(px, py, px - dx, py + height, pen)
            pen.strokeWidth = factor * .9f
            pen.alpha = random.nextInt(8, 36)
            canvas.drawLine(px, py, px - dx * .54f, py + height * .61f, pen)
            if (index > 0 && room > 38f * factor && random.nextFloat() < .35f) {
                val tree = factor * (3f + random.nextFloat() * (if (index == 2) 30f else 15f))
                pen.alpha = random.nextInt(62, 155)
                pen.strokeWidth = max(.74f, tree * .048f)
                canvas.drawLine(px, py + 4f, px + .04f * tree, py - tree, pen)
                for (k in 1..8) {
                    val y = py - tree * (1f - k * .11f)
                    val reach = k * .035f * tree * (.4f + random.nextFloat())
                    canvas.drawLine(px - reach, y + reach * .37f, px + reach * .76f, y + .12f * reach, pen)
                }
            }
            for (k in 1..8) {
                val f = random.nextFloat()
                pen.alpha = ((1f - f) * random.nextInt(25, 102)).toInt()
                val y = py - factor * 4f + f * height
                canvas.drawCircle(px + random.nextFloat()*6f, y, factor * (.55f + 2.2f * random.nextFloat()), pen)
            }
        }
        bitmap.asImageBitmap()
    }

    fun DrawScope.paintLandscape(t: Float, alpha: Float, textures: List<ImageBitmap>?) {
        val settle = IntroMotion.smooth(t,.409f,.46f) * (1f - IntroMotion.smooth(t,.531f,.58f))
        // The grain remains in the same coordinate system as the ridge it belongs to.
        if (textures != null && settle > 0f) for (i in 0..2) {
            translate(x(i,0f,t),top) {
                scale(unit, unit, Offset.Zero) { drawImage(textures[i], alpha = settle * .80f) }
            }
        }
        for (i in 0..17) {
            val px = w * (.5f + .415f * sin(i * 3.77f)) + r * .018f * sin(t * 4f + i)
            val y = water + r * (.012f + i * .009f)
            translate(px, y) {
                drawLine(mist, Offset(-r*.13f,0f), Offset(r*.13f,0f), r * .0016f, alpha = alpha * (1f - i/18f)*.55f)
            }
        }
        val boat = Offset(w * .5f + r * (.046f - .19f * t), water + r * .045f)
        translate(boat.x, boat.y) {
            scale(r / 890f, r / 890f, Offset.Zero) {
                rotate(sin(t * 11.5f) * 1.6f, Offset.Zero) {
                    drawPath(hull,pigment,alpha)
                    drawPath(sail,pigment,alpha*.85f)
                    drawLine(pigment, Offset(12f,-4f), Offset(14f,-80f),2.4f,alpha=alpha)
                    drawCircle(Color(0xFFDE5C38), 3.6f, Offset(-24f,-14f),alpha)
                }
                for (i in 0..4) {
                    val dx = sin(t * 19f + i * 1.88f) * 9f
                    drawLine(pigment,Offset(-41f+i*8f+dx,5f+i*4f),Offset(44f-i*8f+dx,5f+i*4f),
                        1.8f, alpha=alpha * (.47f - i*.085f))
                }
            }
        }
        for (i in 0..2) {
            val px = w*.5f + r * (.17f + t * .10f + i*.041f)
            val py = cy - r * (.071f + i*.021f + .024f*t)
            val span = r * (.013f - i * .0017f)
            val dy = span * (.34f + .56f * sin(t*21f - i))
            birds.rewind()
            birds.moveTo(px-span, py-dy)
            birds.quadraticTo(px-span*.27f,py-dy*.52f,px,py)
            birds.quadraticTo(px+span*.43f,py-dy*.68f,px+span,py-dy)
            drawPath(birds,pigment,alpha * .92f,style=wing)
        }
    }
}
