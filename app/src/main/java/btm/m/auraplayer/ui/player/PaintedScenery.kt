// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.LruCache
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import btm.m.auraplayer.R
import btm.m.auraplayer.playback.LyricTheme
import btm.m.auraplayer.ui.LocalLowPower
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

/** The bank, town and reflections stay in the same place on the canvas and in AGSL.
 * Horizontal players crop about the horizon, tall phones crop about the light source. */
internal enum class Scenery(val res: Int, val horizon: Float, val anchor: Float) {
    AURORA(R.drawable.ting_aurora,.531f,.71f),
    WALNUT(R.drawable.ting_walnut,.662f,.59f),
    RIVER(R.drawable.ting_river,.556f,.75f),
    REEF(R.drawable.ting_reef,.39f,.73f),
    COAST(R.drawable.ting_coast,.505f,.71f),
    DUNES(R.drawable.ting_dunes,.50f,.77f),
    SKYLINE(R.drawable.ting_city,.661f,.85f),
    CANOPY(R.drawable.ting_canopy,.32f,.65f),
    RIDGE(R.drawable.ting_ridge,.55f,.5f),
    SILK(R.drawable.ting_silk,.568f,.62f),
    ORBIT(R.drawable.ting_orbit,.281f,.776f);

    companion object {
        fun lyrics(theme: LyricTheme) = when(theme) {
            LyricTheme.LUMINOUS_DRIFT -> AURORA
            LyricTheme.MIDNIGHT_VINYL -> WALNUT
            LyricTheme.INK_RIVER -> RIVER
            LyricTheme.JELLYFISH -> REEF
            LyricTheme.COASTAL_RAIL -> COAST
            LyricTheme.ECLIPSE -> DUNES
            else -> null
        }
        fun listening(motion: Int) = when (motion) {
            3 -> SILK
            4 -> ORBIT
            5 -> RIDGE
            6 -> SKYLINE
            7 -> CANOPY
            else -> null
        }
    }
}

internal data class SceneryCrop(val x: Float, val y: Float, val width: Float, val height: Float)

internal fun sceneryCrop(w: Float, h: Float, sourceW: Int, sourceH: Int, horizon: Float, anchor: Float): SceneryCrop {
    val scale = max(w/sourceW.coerceAtLeast(1), h/sourceH.coerceAtLeast(1))
    val width = max(w,sourceW*scale)
    val height = max(h,sourceH*scale)
    return SceneryCrop((w-width)*anchor,(h-height)*horizon,width,height)
}

/** Shared decoded pixels only. Each composition owns its own crop and shader. */
private object SceneryPixels : LruCache<Int,Bitmap>(12*1024*1024) {
    override fun sizeOf(key: Int, value: Bitmap) = value.allocationByteCount
}

@Composable
internal fun rememberScenery(scene: Scenery?): PaintedScenery? {
    if (scene == null) return null
    val resources = LocalContext.current.applicationContext.resources
    val economy = LocalLowPower.current
    val cacheKey = if (economy) -scene.res else scene.res
    // key() also clears the last, unrelated image before the next decode completes.
    return key(cacheKey) {
        val image by produceState<Bitmap?>(SceneryPixels.get(cacheKey), cacheKey) {
            if (value != null) return@produceState
            value = withContext(Dispatchers.IO) {
                SceneryPixels.get(cacheKey) ?: BitmapFactory.decodeResource(resources, scene.res, BitmapFactory.Options().apply {
                    inScaled = false
                    inSampleSize = if (economy) 2 else 1
                })?.also { it.prepareToDraw(); SceneryPixels.put(cacheKey,it) }
            }
        }
        remember(image) { image?.let { PaintedScenery(it,scene) } }
    }
}

internal class PaintedScenery(private val bitmap: Bitmap, val scene: Scenery) {
    private val dest = RectF()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var width = 0f
    private var height = 0f
    private val uv = FloatArray(4)
    val texture by lazy(LazyThreadSafetyMode.NONE) {
        BitmapShader(bitmap, Shader.TileMode.CLAMP,Shader.TileMode.CLAMP).apply {
            setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        }
    }

    fun placement(w: Float,h: Float): FloatArray {
        if (width != w || height != h) {
            width = w; height = h
            val bounds = sceneryCrop(w,h,bitmap.width,bitmap.height,scene.horizon,scene.anchor)
            dest.set(bounds.x,bounds.y,bounds.x+bounds.width,bounds.y+bounds.height)
            uv[0] = -bounds.x
            uv[1] = -bounds.y
            uv[2] = bitmap.width/bounds.width
            uv[3] = bitmap.height/bounds.height
        }
        return uv
    }
    fun draw(scope: DrawScope, alpha: Float = 1f) {
        if (alpha <= 0f || scope.size.minDimension <= 0f) return
        placement(scope.size.width,scope.size.height)
        paint.alpha = (alpha*255+.5f).toInt().coerceIn(0,255)
        scope.drawIntoCanvas { it.nativeCanvas.drawBitmap(bitmap,null,dest,paint) }
    }

    fun drawWater(scope: DrawScope, mesh: RiverMesh, angle: Float, alpha: Float) {
        placement(scope.size.width,scope.size.height)
        mesh.place(dest.left,dest.top,dest.width(),dest.height(),scope.size.height,scope.size.minDimension,angle)
        paint.alpha = (alpha*255+.5f).toInt().coerceIn(0,255)
        scope.drawIntoCanvas {
            it.nativeCanvas.drawBitmapMesh(bitmap,mesh.cols,mesh.rows,mesh.vertices,0,null,0,paint)
        }
    }
}
