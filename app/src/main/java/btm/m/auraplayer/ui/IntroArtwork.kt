// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.toSize
import btm.m.auraplayer.data.IntroTiming
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.*

@Composable
internal fun IntroArtwork(style: Int, time: () -> Float, anchors: IntroAnchors, tone: Boolean?, preview: Boolean) {
    val surface = MiuixTheme.colorScheme.surface
    val dark = surface.luminance() < .4f
    val markDark = if (preview) dark else tone ?: isSystemInDarkTheme()
    val image = ImageVector.vectorResource(OpeningMarks.get(style).vector(markDark))
    val vector = rememberVectorPainter(image)
    val window = if (markDark) Color(0xFF080A10) else Color(0xFFF8F9FC)
    val deviceDp = LocalContext.current.resources.displayMetrics.density
    val viewport = remember { mutableStateOf(Size.Zero) }
    val ink = remember(viewport.value, dark, style) {
        if (style == IntroTiming.INK && !viewport.value.isEmpty()) InkLandscape(viewport.value, dark) else null
    }
    val washes = if (ink == null) null else produceState<List<ImageBitmap>?>(null, ink) {
        value = null
        value = withContext(Dispatchers.Default) { ink.textures() }
    }
    Box(Modifier.fillMaxSize().onGloballyPositioned { anchors.origin = it.boundsInRoot().topLeft }
        .onSizeChanged { if (style == IntroTiming.INK) viewport.value = it.toSize() }
        .drawWithCache {
            val view = if (style == IntroTiming.INK && ink == null) null
                else OpeningScene(image, size, window, surface, dark, style, deviceDp, ink, markDark)
            val side = deviceDp * 288f
            onDrawBehind {
                val t = time()
                val pulse = 1f + .115f * IntroMotion.smooth(t, .004f, .169f)
                if (view == null) drawRect(window) else with(view) { render(t, anchors, pulse, washes?.value) }
                val opacity = IntroMotion.mark(t)
                if (opacity > 0f) {
                    val sideNow = side * pulse
                    translate(center.x - sideNow / 2, center.y - sideNow / 2) {
                        with(vector) { draw(Size(sideNow, sideNow), alpha = opacity) }
                    }
                }
            }
        })
}

internal fun recordOffset(width: Float, height: Float) = if (width > height) .183f else .248f

private fun halo(c: Color, r: Float) = Brush.radialGradient(
    0f to c, .46f to c.copy(alpha = .40f), 1f to c.copy(alpha = 0f),
    center = Offset(r, r), radius = r,
)

private fun DrawScope.glow(brush: Brush, at: Offset, radius: Float, opacity: Float) {
    translate(at.x - radius, at.y - radius) {
        drawRect(brush, size = Size(2f * radius, 2f * radius), alpha = opacity)
    }
}

/** Everything, including the exit paths, is on one clock and in viewport coordinates. */
private class OpeningScene(
    image: ImageVector, size: Size, private val window: Color, private val surface: Color,
    private val dark: Boolean, private val style: Int, dp: Float, private val ink: InkLandscape?, markDark: Boolean,
) {
    private val r = size.minDimension
    private val vinyl = if (style == 1) Vinyl(r, dark) else null
    private val scale = dp * 288f / image.viewportWidth
    private val faces = image.root.filterIsInstance<VectorGroup>().flatMap { group ->
        group.filterIsInstance<VectorPath>().map { it.pathData.toPath(Path()) }
    }
    private val bands = Array(3) { IntroBand(it, style, faces[it * 2], size, dark, ink, markDark) }
    private val head = MovingNote(faces[6], style, r)
    private val base = when {
        ink != null -> if (dark) Color(0xFF091D22) else Color(0xFFFAF6EB)
        dark -> Color(0xFF06080F)
        else -> Color(0xFFF8F9FC)
    }
    private val tint = when (style) {
        1 -> if (dark) Color(0xFF524DB1) else Color(0xFFD1C6F8)
        2 -> if (dark) Color(0xFF2F7AA8) else Color(0xFFB9EAED)
        IntroTiming.INK -> if (dark) Color(0xFF4D7473) else Color(0xFFCCDDD6)
        else -> if (dark) Color(0xFF3558DB) else Color(0xFFA6CDFF)
    }
    private val light = halo(tint, r * .76f)
    private val accent = halo(if (style == 0) Color(0xFFFFCBBB) else Color(0xFFFFD3A1), .20f * r)
    private val glint = halo(Color.White, .038f * r)
    private val mist = halo(if (dark) Color(0xFFFFDEC2) else Color.White, .32f * r)
    // The heading reaches the top before the page is revealed down to the navigation controls.
    private val curtain = Brush.verticalGradient(0f to surface.copy(alpha = 0f), .18f to surface.copy(alpha = .05f),
        .5f to surface.copy(alpha = .5f), .82f to surface.copy(alpha = .95f), 1f to surface, endY = size.height)
    private val previewDock = Rect(.12f * size.width, .82f * size.height, .77f * size.width, .82f * size.height + .08f*r)
    private val previewButton = Rect(Offset(.84f * size.width, .82f * size.height + .04f*r), .04f * r)

    fun DrawScope.render(t: Float, anchors: IntroAnchors, pulse: Float, washes: List<ImageBitmap>?) {
        val reveal = IntroMotion.reveal(t)
        if (reveal == 0f) {
            val paper = lerp(lerp(window, base, IntroMotion.smooth(t, .015f, .30f)), surface,
                IntroMotion.smooth(t, .53f, .71f))
            drawRect(paper)
        } else if (reveal < 1f) {
            val y = size.height * (2f * reveal - 1f)
            translate(top = y) { drawRect(curtain, topLeft = Offset(0f, -y), size = size) }
        }
        val material = IntroMotion.material(t)
        if (material <= 0f) return
        val details = IntroMotion.details(t)
        val offset = -anchors.origin
        val icon = anchors.welcomeIcon?.translate(offset)
        val dock = anchors.bar?.translate(offset) ?: previewDock
        val search = anchors.search?.translate(offset) ?: previewButton
        val opening = scale * pulse
        val opacity = if (icon != null) material * (1f - IntroMotion.smooth(t, .90f, .974f))
            else material * (1f - .85f * IntroMotion.smooth(t, .787f, .975f))
        for (band in bands) band.prepare(t)
        val focus = when (style) {
            1 -> center + Offset(0f, recordOffset(size.width, size.height) * r)
            2 -> center + Offset(r * (.014f + .064f * t), r * (.189f - .166f * t))
            IntroTiming.INK -> center + Offset(r * (.065f + .089f * t), r * (.126f - .137f * t))
            else -> bands[1].light()
        }
        if (details > 0f) {
            glow(light, center + Offset(0f, r * .24f), r * .76f, details * if (dark) .43f else .70f)
            if (style == 2) glow(mist, focus, r*.32f, details * .77f)
            if (vinyl != null) with(vinyl) { record(t, IntroMotion.disc(t)) }
            if (style != 1) glow(accent, focus, r*.20f, details * if (ink != null) .15f else .42f)
        }
        val front = if (ink != null || style == 2) 1 else 3
        for (i in 0..3) {
            if (i == front) head.draw(this, t, focus, search, icon, opening, opacity)
            if (i < bands.size) bands[i].draw(this, t, dock, icon, opening, opacity *
                (if (style == 1) 1f - .83f * IntroMotion.disc(t) else 1f))
        }
        if (style == 0 && details > 0f) glow(glint, focus, r*.038f, .84f * details * (1f - IntroMotion.smooth(t, .56f, .62f)))
        if (ink != null && details > 0f) with(ink) { paintLandscape(t, details, washes) }
    }
}

/** Preserve the notehead contour, round it into the scene's focal point, then land on the real control. */
private class MovingNote(path: Path, private val style: Int, private val r: Float) {
    private val shape = Path()
    private val source: Array<Offset>
    private val circle: Array<Offset>
    private val fill = Brush.verticalGradient(listOf(Color(0xFFFFBE83), Color(0xFFFF6B5E), Color(0xFFEF3861)), -1f, 1f)
    private val vermilion = Brush.verticalGradient(listOf(Color(0xFFFD9C6A), Color(0xFFDB4135), Color(0xFFB82F37)), -1f, 1f)
    private val pearl = Brush.radialGradient(0f to Color(0xFFFFFADE), .55f to Color(0xFFFFE6C9),
        .89f to Color(0xFFFFC198), 1f to Color(0xFFEC9B83), center = Offset(-.19f, -.31f), radius = 1.32f)
    private val ring = Stroke(.024f)
    private val origin = when (style) {
        1 -> Offset(218f,351f)
        2 -> Offset(214f,360f)
        IntroTiming.INK -> Offset(204f,365f)
        else -> Offset(216f,367f)
    }
    init {
        val measure = PathMeasure().apply { setPath(path, true) }
        source = Array(72) { i -> measure.getPosition(i * measure.length / 72f) - origin }
        circle = Array(source.size) { i -> source[i] / source[i].getDistance().coerceAtLeast(1f) }
    }
    fun draw(scope: DrawScope, t: Float, focus: Offset, search: Rect, icon: Rect?, scale: Float, alpha: Float) = with(scope) {
        val expand = IntroMotion.smooth(t, .127f, if (style == 1) .318f else .392f)
        val land = IntroMotion.smooth(t, .604f, .917f)
        val pose = expand * (1f - land)
        val start = center + (origin - Offset(256f, 256f)) * scale
        val end = if (icon != null) icon.center + (origin - Offset(256f, 256f)) * (icon.width / 512f) else search.center
        val pos = start + (focus - start) * expand
        val arc = if (icon == null) r * .27f * land * (1f - land) else 0f
        val at = pos + (end - pos) * land - Offset(0f, arc)
        val endRadius = if (icon != null) 64f * icon.width / 512f else search.width / 2
        val rad = r * when (style) { 1 -> .108f; 2 -> .084f; IntroTiming.INK -> .061f; else -> .019f }
        val rx = mixF(mixF(64f * scale, rad, expand), endRadius, land)
        val ry = rx * if (style == 1) 1f - pose * (.53f - .036f * sin(t*4f)) else 1f
        val round = if (icon == null) expand else pose
        shape.rewind()
        for (i in source.indices) {
            val p = source[i] * ((1f - round)/64f) + circle[i] * round
            if (i == 0) shape.moveTo(p.x, p.y) else shape.lineTo(p.x,p.y)
        }
        shape.close()
        translate(at.x, at.y) {
            scale(rx, ry, Offset.Zero) {
                drawPath(shape, when (style) { IntroTiming.INK -> vermilion; 2 -> pearl; else -> fill }, alpha)
                if (style == 1 && pose > 0f) {
                    drawCircle(Color.White, .85f, Offset.Zero, pose * .7f, style = ring)
                    drawCircle(Color(0xFF201B32), .15f, Offset.Zero, pose)
                    drawCircle(Color.White, .135f, Offset.Zero, pose * .85f, style = ring)
                }
            }
        }
    }
}

private class Vinyl(private val r: Float, dark: Boolean) {
    private val white = Color.White
    private val hair = max(.85f, r * .0009f)
    private val thin = Stroke(hair)
    private val radius = .44f * r
    private val side = Brush.horizontalGradient(
        listOf(Color(0xFF151426), Color(0xFF9AA6C4), Color(0xFF32384D), Color(0xFF020413), Color(0xFF685F92)),
        -radius, radius,
    )
    private val mirror = Brush.sweepGradient(
        0f to Color(0xFF0B0D17), .09f to Color(0xFF24233D), .151f to Color(0xFF6876B8),
        .181f to Color(0xFF8DAFE0), .213f to Color(0xFF393867), .27f to Color(0xFF151722),
        .35f to Color(0xFF34394C), .40f to Color(0xFF0A0D17), .59f to Color(0xFF22233C),
        .65f to Color(0xFF9C7ECD), .68f to Color(0xFFD1C5F1), .71f to Color(0xFF7555A1),
        .77f to Color(0xFF201D36), .85f to Color(0xFF323752), 1f to Color(0xFF0B0D17), center = Offset.Zero,
    )
    private val ambient = halo(if (dark) Color(0xFF6E3AAC) else Color(0xFF353561), radius * 1.22f)
    private val grooves = Brush.radialGradient(
        *buildList {
            add(0f to Color.Transparent)
            for (i in 0..41) {
                val v = .284f + i * .0166f
                add(v to Color.Transparent)
                add((v + .003f) to if (i % 7 == 0) Color.White.copy(.25f) else Color.Black.copy(.39f))
                add((v + .007f) to Color.Transparent)
            }
            add(1f to Color.Transparent)
        }.toTypedArray(), center = Offset.Zero, radius = radius,
    )
    private val rim = Stroke(.003f * r)
    private val ring = if (dark) Color(0xFFB9C6FF) else Color(0xFF776BC7)
    fun DrawScope.record(t: Float, alpha: Float) {
        if (alpha <= 0f) return
        val plane = .47f + .036f * sin(t * 4f)
        translate(center.x, center.y + recordOffset(size.width, size.height) * r) {
            scale(1f, plane, Offset.Zero) {
                glow(ambient, Offset(0f, r * .137f), radius * 1.22f, alpha * .50f)
                drawCircle(side, radius, Offset(0f, .022f * r), alpha)
                drawRect(side, Offset(-radius, 0f), Size(2f * radius, .022f * r), alpha)
                rotate(t * 119f + 24f, Offset.Zero) { drawCircle(mirror, radius, Offset.Zero, alpha) }
                drawCircle(ring, radius, Offset.Zero, alpha * .67f, style = rim)
                drawCircle(white, radius * .984f, Offset.Zero, alpha * .57f, style = thin)
                drawCircle(grooves, radius, Offset.Zero, alpha)
            }
        }
    }
}
