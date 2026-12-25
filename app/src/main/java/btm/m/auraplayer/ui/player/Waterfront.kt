// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

// The shoreline is fixed by sceneryCrop in portrait, landscape and split screen. Only
// samples below the quay move. The wave numbers in time are whole cycles per 24 s.
private const val CITY_WATER = """
uniform shader uScenery;
uniform float4 uPixelPlacement;
uniform float uPhotometric;
uniform float2 uResolution;
uniform float uTime;
uniform float2 uTilt;
uniform float4 uTintA;
uniform float4 uTintB;

half4 main(float2 pixel) {
    float2 uv = pixel / uResolution + .01 * uTilt;
    float2 tex = (pixel + uPixelPlacement.xy) * uPixelPlacement.zw;
    float a = uPhotometric;
    if (uv.y <= .666) return half4(uScenery.eval(tex).rgb * a, a);
    float s = min(uResolution.x,uResolution.y);
    float d = clamp((uv.y-.666)/.334,0.,1.);
    float x = pixel.x / s;
    float z = sqrt(.042+d);
    float rise = smoothstep(.0,.087,d);
    float t = uTime;
    float longWave = sin(x*13.5+z*46.-t*8.) + .52*sin(x*23.-z*91.+t*12.);
    float crossWave = sin(x*36. + z*161. + t*15. + 1.45*longWave);
    float ripple = sin(z*357.-t*21.+crossWave*1.9+sin(x*47. - t*6.));
    float chop = .48*longWave + .32*crossWave + .20*ripple;
    float2 delta = float2((.009+.019*d)*chop, (.0026+.0042*d)*(.61*crossWave + .39*ripple));
    float2 gate = smoothstep(float2(0.),float2(.027,.009),min(uv,1.-uv));
    float2 drift = delta * rise * gate * s * uPixelPlacement.zw;
    float3 color = uScenery.eval(tex+drift).rgb;
    float lum = dot(color,float3(.235,.675,.090));
    float crest = smoothstep(.62,1.0,.62*ripple+.38*crossWave);
    float3 glint = mix(uTintA.rgb,uTintB.rgb,smoothstep(-.06,.18,color.r-color.b));
    color *= 1. + rise*(.105*chop+.145*crossWave);
    color += glint*rise*crest*(.042+.37*lum);
    return half4(clamp(color,0.,1.)*a,a);
}
"""

/** The Canvas fallback deforms just the reflection field in one mesh draw. */
internal class RiverMesh {
    val cols = 14
    val rows = 96
    val vertices = FloatArray((cols+1)*(rows+1)*2)
    fun place(x: Float, y: Float, width: Float, height: Float, screenHeight: Float, s: Float, t: Float) {
        var p = 0
        for (row in 0..rows) {
            val py = y + height*row/rows
            val d = ((py/screenHeight - .666f)/.334f).coerceIn(0f,1f)
            // Leave one complete mesh row still above the first moving triangle.
            val envelope = ((py - height/rows - .666f*screenHeight)/(.036f*screenHeight)).coerceIn(0f,1f)
            val radius = s * envelope * (.0045f+.0108f*d)
            for (col in 0..cols) {
                val px = x + width*col/cols
                val mobile = radius > 0f && row != rows && col != 0 && col != cols && py <= screenHeight + height/rows
                val wave = if (mobile) sin(row*1.21f+col*1.64f-t*9f)+.61f*cos(row*2.1f-col*.81f+t*14f) else 0f
                vertices[p++] = px + radius*wave
                vertices[p++] = py + min(radius*.25f,height/rows*.18f)*wave
            }
        }
    }
}

/** All drops travel to their own projected point on the water. A new landing site is
 * selected only while a drop is offscreen. The final impact joins the next cycle. */
internal class RiverDrop(val id: Int) {
    private val layer = id % 3
    private val speed = 12 + layer*5 + id%5
    private val start = ((id*347)%997)/997f
    private val landTime = .70f + .032f*(id%4)
    private val depth = layer*.36f + (id*17%29)/104f
    val y = .677f + .312f*depth
    val length = .014f + depth*.044f
    val opacity = .104f + depth*.226f
    val weight = .00112f + depth*.00139f
    var x = 0f
    var head = 0f
    var ring = 0f
    fun sample(turn: Float) {
        val beat = start + turn*speed
        val index = beat.toInt()
        val part = beat-index
        val flight = (part/landTime).coerceIn(0f,1f)
        val seed = (id*73 + (index % speed)*193 + id*id*3) % 1031
        x = seed/1031f*1.19f-.124f
        head = (y+.045f)*flight-.045f
        ring = ((part-landTime)/(1f-landTime)).coerceIn(0f,1f)
    }
}

internal class Waterfront(size: Size, picture: PaintedScenery?, high: Boolean, private val economy: Boolean) {
    private val advanced = if (high && !economy && picture != null) LyricThemeShaderRenderer(CITY_WATER,picture) else null
    private val mesh by lazy(LazyThreadSafetyMode.NONE) { RiverMesh() }
    private val rain = Array(if (economy) 0 else if (high) 268 else 140) { RiverDrop(it) }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val frost = Color(0xffbcdfff)
    private val amber = Color(0xffffdaa5)
    private val w = size.width
    private val h = size.height
    private val s = size.minDimension
    private var reported: Boolean? = null

    fun DrawScope.render(picture: PaintedScenery, angle: Float, alpha: Float) {
        if (alpha <= .001f || s <= 0f) return
        if (economy) { picture.draw(this,alpha); return }
        val gpu = advanced?.draw(this,angle,Offset.Zero,frost,amber,alpha) == true
        if (!gpu) picture.drawWater(this,mesh,angle,alpha)
        if (reported != gpu) {
            reported = gpu
            LyricMotionLog.event("renderer skyline=" + (if (gpu) "gpu" else "mesh") + " drops=" + rain.size)
        }
        val turn = angle/6.2831855f
        val canvas = drawContext.canvas.nativeCanvas
        val slant = .159f + .019f*sin(angle*3f) + .014f*sin(angle*5f)
        val wind = min(h*.28f,w*.36f)
        for (drop in rain) {
            drop.sample(turn)
            val px = drop.x*w
            val py = drop.y*h
            val f = drop.ring
            stroke.color = 0xffcae2ff.toInt()
            if (f <= 0f) {
                // Wind approaches zero at impact. Near drops have a brighter, shorter head.
                val x = px + (drop.y-drop.head) * wind * (slant/.28f)
                if (x < -s*.02f || x > w) continue
                val y = h*drop.head
                val len = drop.length*s
                val dx = len * wind/h * (slant/.28f)
                val strength = alpha*drop.opacity
                stroke.style = Paint.Style.STROKE
                stroke.strokeWidth = s*drop.weight
                stroke.alpha = (strength*137).toInt()
                canvas.drawLine(x+dx, y-len, x, y, stroke)
                stroke.alpha = (strength*194).toInt()
                canvas.drawLine(x+dx*.46f, y-len*.46f, x, y, stroke)
            } else if (drop.id % 4 == 0 && px in 0f..w) {
                val radius = s*(.004f+drop.length*.63f)*(1f-(1f-f)*(1f-f))
                val ry = radius*(.14f+.07f*drop.y)
                val energy = (1f-f)*(1f-f)*alpha
                stroke.style = Paint.Style.STROKE
                stroke.strokeWidth = s*.00137f
                stroke.alpha = (energy*114).toInt()
                canvas.drawOval(px-radius, py-ry, px+radius, py+ry, stroke)
                if (f < .43f) {
                    stroke.alpha = (energy*109).toInt()
                    canvas.drawLine(px,py,px,py-s*.005f*(1f-f/.43f),stroke)
                }
            }
        }
    }
}
