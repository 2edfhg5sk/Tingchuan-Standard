// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextUtils
import android.text.TextPaint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import btm.m.auraplayer.lyrics.LyricLine
import btm.m.auraplayer.playback.lyricScaleMultiplier


internal fun floorIndex(lines: List<LyricLine>, ms: Long): Int {
    var low = 0
    var high = lines.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (lines[mid].start <= ms) low = mid + 1 else high = mid
    }
    val line = lines.getOrNull(low - 1) ?: return -1
    return if (ms < floorEnd(line, lines.getOrNull(low))) low - 1 else -1
}

internal fun floorEnd(line: LyricLine, next: LyricLine?): Long =
    minOf(next?.start?.toLong() ?: Long.MAX_VALUE,
        line.end.toLong().takeIf { it > line.start } ?: (next?.start?.toLong() ?: line.start + 4500L))

internal fun floorChars(line: LyricLine, next: LyricLine?, ms: Long): Float {
    if (line.hasWordTiming()) return line.sungCharProgress(ms.coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
        .coerceIn(0f, line.text.length.toFloat())
    return line.text.length * ((ms - line.start).toFloat() /
        (floorEnd(line, next) - line.start).coerceAtLeast(1L)).coerceIn(0f, 1f)
}

internal fun floorInk(argb: Int, dark: Boolean): Int {
    val hi = maxOf((argb ushr 16) and 255, (argb ushr 8) and 255, argb and 255)
    val lo = minOf((argb ushr 16) and 255, (argb ushr 8) and 255, argb and 255)
    // Preserve neutral themes. Deepen highlights by hue instead of multiplying pastels into grey.
    fun channel(bits: Int): Int {
        val v = (argb ushr bits) and 255
        return if (dark) (v + (255 - hi) * .72f).toInt().coerceIn(0,255)
        else (hi * .52f - (hi - v) * 1.3f - (if (hi == lo) hi * .18f else 0f)).toInt().coerceIn(12,140)
    }
    return (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

// Boundaries are UTF-16 offsets, just like the timed syllables. Prefer word breaks.
internal fun captionPages(text: String, fit: (Int) -> Int): List<Int> {
    val ends = ArrayList<Int>()
    var from = 0
    val chars = java.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT).apply { setText(text) }
    val words = java.text.BreakIterator.getLineInstance(java.util.Locale.ROOT).apply { setText(text) }
    while (from < text.length) {
        var end = (from + fit(from)).coerceIn(from, text.length)
        if (end < text.length) {
            if (!chars.isBoundary(end)) end = chars.preceding(end)
            if (end <= from) end = chars.following(from)
            val word = if (words.isBoundary(end)) end else words.preceding(end)
            if (word > from && word - from >= (end - from) / 3 && chars.isBoundary(word)) end = word
            while (end < text.length && text[end].isWhitespace()) end++
        }
        ends.add(end)
        from = end
    }
    return ends
}

internal class FloorPainter(private val spec: LyricThemeSpec, private val dark: Boolean) {
    private val p = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val face = Typeface.create(spec.fontFamilyName, Typeface.NORMAL)
    private val main = Typeface.create(face, spec.mainWeight, spec.italicMain)
    private val sub = Typeface.create(face, maxOf(500,spec.subWeight), spec.italicSub)
    private val ink = floorInk(spec.inkColor.toArgb(), dark)
    private val accent = floorInk(spec.accentArgb, dark)
    private val second = floorInk(spec.secondaryAccentArgb, dark)
    private val effect = spec.pvEffect
    private val halo = if (dark) 0xb800001a.toInt() else 0xf5ffffff.toInt()
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG)
    private var previous = ""
    private var previousWidth = -1f
    private var previousSize = -1f
    private var pages = emptyList<Int>()
    private var gradient: android.graphics.Shader? = null
    private var shaderWidth = -1f
    private val glint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = android.graphics.RadialGradient(0f, 0f, 1f, accent, accent and 0xffffff,
            android.graphics.Shader.TileMode.CLAMP)
    }
    private fun beam(c: Canvas, x: Float, y: Float, w: Float, h: Float) {
        c.save()
        c.translate(x,y)
        c.scale(w,h)
        c.drawCircle(0f,0f,1f,glint)
        c.restore()
    }
    private fun ornament(c: Canvas, x: Float, y: Float, w: Float, em: Float) {
        if (effect == LyricPvEffect.NONE) return
        edge.strokeWidth = maxOf(1f,em*.045f)
        edge.strokeCap = Paint.Cap.ROUND
        edge.color = second
        edge.alpha = 166
        val mid = x+w/2
        glint.alpha = 108
        beam(c,mid,y,w*.54f,em*.09f)
        when (effect) {
            LyricPvEffect.LYRIC_TRACE -> {
                edge.color=accent
                c.drawLine(x,y,x+w,y,edge)
                beam(c,x+w*.64f,y,em*.24f,em*.19f)
                c.drawCircle(x+w*.64f,y,em*.084f,edge)
            }
            LyricPvEffect.RIVER_SEAL, LyricPvEffect.GROOVE, LyricPvEffect.STATION,
            LyricPvEffect.PLANKTON, LyricPvEffect.SOLAR_LIMB -> {
                val mark=c.save()
                c.translate(mid,y)
                c.scale(em*.021f,em*.021f)
                btm.m.auraplayer.lyrics.drawLineMotif(c,effect,edge,second,.74f,1f)
                c.restoreToCount(mark)
            }
            LyricPvEffect.PRISM_SLASH -> for (i in -1..1) {
                val u = mid + i*em*.23f
                edge.color = if (i==0) accent else second
                c.drawLine(u-em*.07f,y+em*.06f,u+em*.08f,y-em*.09f,edge)
            }
            LyricPvEffect.CYBER_GLITCH -> {
                c.drawLine(x,y,x+w*.41f,y,edge)
                edge.color = accent
                c.drawLine(x+w*.55f,y,x+w*.96f,y,edge)
            }
            LyricPvEffect.CONSTELLATION, LyricPvEffect.SPACE_WARP -> {
                for (i in -2..2) c.drawCircle(mid+i*w*.18f,y,em*if(i==0).066f else .031f,edge)
            }
            LyricPvEffect.CAUSTIC_WAVE, LyricPvEffect.WATER_MIRROR ->
                c.drawArc(x,y-em*.2f,x+w,y+em*.04f,18f,144f,false,
                    edge.apply { style=Paint.Style.STROKE })
            LyricPvEffect.CINEMA_GATE -> for (i in 0..6) c.drawRect(x+i*w*.15f,y,w*.07f+x+i*w*.15f,y+em*.05f,edge)
            LyricPvEffect.TOKYO_SKYLINE -> for (i in 0..12) {
                val u=x+w*(i+1)/14f
                c.drawLine(u,y,u,y-em*.02f*(i*7%6),edge)
            }
            LyricPvEffect.PAINTERLY_BLOOM -> beam(c,mid,y,w*.39f,em*.18f)
            LyricPvEffect.VERTICAL_CALLIGRAPHY -> c.drawRect(x+w-em*.15f,y-em*.075f,x+w,y+em*.075f,edge)
            LyricPvEffect.POP_STICKER -> c.drawCircle(mid,y,em*.09f,edge)
        }
        edge.style=Paint.Style.FILL
    }
    fun draw(canvas: Canvas, width: Float, height: Float, text: String, size: Float, chars: Float?) {
        if (text.isBlank() || size < 1f || width < 4f || height < 4f) return
        val side = chars == null
        p.typeface = if (side) sub else main
        p.letterSpacing = spec.letterSpacing + if (side) .025f else 0f
        p.textSize = minOf(if (side) size else size * spec.heroScale, height * if (side) .67f else .58f)
        val room = width * .92f
        val full = p.measureText(text)
        if (full > room) {
            p.letterSpacing = minOf(p.letterSpacing, .01f)
            p.textSize *= (room / p.measureText(text)).coerceIn(if (side) .80f else .81f, 1f)
        }
        if (previous != text || previousWidth != room || previousSize != p.textSize) {
            previous = text
            previousWidth = room
            previousSize = p.textSize
            pages = captionPages(text) { from -> p.breakText(text,from,text.length,true,room,null) }
            if (side && pages.size > 1) {
                // Balance a wrapped title so a single trailing character is not left on a line.
                val target = p.measureText(text)*.57f
                if (target < room) {
                    val balanced = captionPages(text) { from -> p.breakText(text,from,text.length,true,target,null) }
                    if (balanced.size == 2) pages = balanced
                }
            }
        }
        val progress = (chars ?: 0f).coerceIn(0f,text.length.toFloat())
        val page = if (side) 0 else pages.indexOfFirst { it > progress }.let { if (it<0) pages.lastIndex else it }
        val from = pages.getOrNull(page-1) ?: 0
        val two = side && pages.size>1 && height >= size*1.64f
        if (two) p.textSize = minOf(p.textSize,height*.345f)
        val em = p.textSize
        val value = if (!side) text.substring(from,pages[page]).trimEnd()
            else if (two) text.substring(0,pages.first()).trim()
            else TextUtils.ellipsize(text,p,room,TextUtils.TruncateAt.END).toString()
        if (value.isBlank()) return
        if (shaderWidth != width) {
            shaderWidth = width
            gradient = android.graphics.LinearGradient(width*.07f,0f,width*.93f,0f,
                intArrayOf(accent,second,accent),null,android.graphics.Shader.TileMode.CLAMP)
        }
        val pos = progress.minus(from).coerceIn(0f,value.length.toFloat())
        val index = pos.toInt()
        val start = if (index in 1 until value.length && value[index].isLowSurrogate()) index - 1 else index
        val end = if (start < value.length) start + Character.charCount(value.codePointAt(start)) else start
        val sung = p.measureText(value,0,start) + if (start==end) 0f else
            p.measureText(value,start,end) * (pos-start)/(end-start)
        val w = p.measureText(value)
        val x = (width-w)/2
        val center = height * (if (two) .27f else if (side) .46f else .43f)
        val baseline = center - (p.ascent()+p.descent())*.5f
        canvas.save()
        canvas.clipRect(0f,0f,width,height)
        fun lettering(label: String, left: Float, y: Float) {
            p.shader = null
            p.color = ink
            p.alpha = if (side) 255 else 181
            p.setShadowLayer(em*.14f,0f,.8f,halo)
            if (effect == LyricPvEffect.CYBER_GLITCH) {
                p.color = second
                p.alpha = 170
                canvas.drawText(label,left-em*.036f,y+em*.015f,p)
                p.color = accent
                p.alpha = 160
                canvas.drawText(label,left+em*.036f,y-em*.015f,p)
            }
            p.color = ink
            p.alpha = if (side) 255 else if (dark) 182 else 205
            if (effect != LyricPvEffect.NONE) {
                p.shader = gradient
                if (!side) p.alpha = if (dark) 148 else 161
            }
            canvas.drawText(label,left,y,p)
            p.shader = null
        }
        lettering(value,x,baseline)
        if (two) {
            val tail = TextUtils.ellipsize(text.substring(pages.first()).trim(),p,room,TextUtils.TruncateAt.END).toString()
            lettering(tail,(width-p.measureText(tail))/2,baseline+height*.403f)
        }
        ornament(canvas,x,height*(if (two) .93f else if(side) .86f else .855f),w,em)
        if (!side) {
            p.color = accent
            p.shader = gradient
            p.setShadowLayer(em*(spec.glowRadiusDp/32f).coerceIn(.09f,.34f),0f,0f,
                if (dark && spec.glowRadiusDp>0) spec.glowArgb else halo)
            canvas.save()
            canvas.clipRect(0f,0f,x+sung,height)
            canvas.drawText(value,x,baseline,p)
            canvas.restore()
            p.shader = null
            val r = em*.085f*spec.wordGlowBoost.coerceIn(1f,1.3f)
            val dot = (x+sung).coerceIn(r,maxOf(r,width-r))
            glint.alpha = 195
            beam(canvas,dot,height*.855f,minOf(width*.22f,r*13),r*1.9f)
            p.setShadowLayer(r*3,0f,0f,accent)
            canvas.drawCircle(dot,height*.855f,r,p)
            p.clearShadowLayer()
            p.color = android.graphics.Color.WHITE
            canvas.drawCircle(dot,height*.855f,r*.5f,p)
        }
        canvas.restore()
    }
}


@Composable
internal fun ReflectionCaption(params: CoverThemeStageParams, title: String, center: Boolean) {
    val model = params.model
    val style = params.appearance
    val dark = params.activeInk.luminance() > .45f
    val theme = if (center) style.lyricTheme else style.resolvedTitleTheme
    val painter = remember(theme, dark) { FloorPainter(lyricThemeSpec(theme), dark) }
    val scale = (model.playerLyricScale * lyricScaleMultiplier(style.mainLyricScalePercent)).coerceIn(.65f, 1.65f)
    val label = remember(title) { title.trim().replace('\n', ' ').replace('\r', ' ') }
    val lines = if (center) model.lyrics else emptyList()
    val tick = remember { mutableLongStateOf(0L) }
    val frame=LocalCastFrame.current
    val moving = frame==null && center && lines.isNotEmpty() && params.active && !params.lyricsOpen && !params.queueOpen && model.playing
    val position = if (center) frame?.position ?: model.position else 0L
    val anchor = remember(position, moving, params.song.key) { android.os.SystemClock.uptimeMillis() }
    LaunchedEffect(moving) {
        while (moving) {
            withFrameNanos { tick.longValue = android.os.SystemClock.uptimeMillis() }
            kotlinx.coroutines.delay(24)
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val font = (size.width * .048f).coerceIn(12f * density, 22f * density) * fontScale.coerceIn(.85f, 1.4f)
        if (!center) {
            painter.draw(drawContext.canvas.nativeCanvas, size.width, size.height, label, (size.width * .068f).coerceIn(11f * density, 19f * density) *
                fontScale.coerceIn(.9f, 1.28f) * scale.coerceIn(.88f, 1.23f), null)
        } else {
            val ms = position + if (moving) ((tick.longValue - anchor).coerceIn(0L, 950L) * model.playbackSpeed).toLong() else 0L
            val i = floorIndex(lines, ms)
            val line = lines.getOrNull(i) ?: return@Canvas
            painter.draw(drawContext.canvas.nativeCanvas, size.width, size.height, line.text, font * scale,
                floorChars(line, lines.getOrNull(i + 1), ms))
        }
    }
}

