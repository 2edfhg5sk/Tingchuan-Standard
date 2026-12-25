// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.lyrics

import btm.m.auraplayer.playback.LyricTheme
import kotlin.math.*

/** All in-verse proportions are negotiated before StaticLayout: no post-layout truncation. */
internal enum class VerseComposition(
    val focus: Float, val width: Float, val gapDp: Float, val typeScale:Float,
    val subScale:Float, val restScale:Float, val liftDp:Float, val unlit:Float,
) {
    ORIGINAL(.15f,1f,22f,1f,1f,1f,1.8f,.40f),
    CASCADE(.29f,.926f,27f,1f,.96f,.79f,3.3f,.48f),
    POEM(.327f,.713f,31f,1.064f,.95f,.74f,.66f,.52f),
    TRACKS(.376f,.655f,25f,.924f,.887f,.84f,1.15f,.46f),
    STOPS(.397f,.769f,29f,.872f,.919f,.91f,0f,.56f),
    FLOAT(.336f,.735f,32f,1.025f,.962f,.764f,3.0f,.44f),
    CORONA(.575f,.901f,39f,.971f,.911f,.741f,.5f,.46f);

    val ornate get() = this != ORIGINAL
    val center get() = this == CORONA
    fun textWidth(available:Int, scale:Float, density:Float = 1f):Int {
        val minimum = if (this==STOPS || this==TRACKS) .80f else 1f
        val ease = max((scale-1f)*.66f,(305f-available / density.coerceAtLeast(.1f))/235f).coerceIn(0f,1f)
        return (available*(width + (max(width,minimum)-width)*ease)).roundToInt().coerceIn(1,max(available,1))
    }
    fun gutter(available:Float,unit:Float):Float = when(this){
        STOPS -> min(available*.178f,unit*62f)
        TRACKS -> min(available*.16f,unit*44f)
        else -> 0f
    }
    fun lane(index: Int, distance: Float, time: Float, emphasis:Float):Float = when(this) {
        ORIGINAL -> 0f
        CASCADE -> when(index%6){0->.036f;1->.832f;2->.304f;3->.948f;4->.17f;else->.507f}
        POEM -> if(index%2==0) .042f else .165f
        TRACKS -> .185f * min(1f,abs(distance)*2.58f).pow(1.45f)
        STOPS -> 0f
        FLOAT -> (.124f+.117f*sin(time*.59f+index*1.976f)+.375f*(1f-emphasis)*(.5f+.5f*cos(index*1.437f))).coerceIn(.032f,.71f)
        CORONA -> .5f
    }
    fun alpha(distance: Float, emphasis:Float):Float {
        val v=abs(distance)
        val idle = when(this) {
            ORIGINAL -> .4f
            CASCADE -> .69f-.47f*min(1f,v*1.34f)
            POEM -> .72f-.45f*min(1f,v*1.48f)
            TRACKS -> .68f-.34f*min(1f,v*1.959f)
            STOPS -> .694f-.31f*min(1f,v*1.83f)
            FLOAT -> .66f-.42f*min(1f,v*1.56f)
            CORONA -> .609f-.562f*min(1f,v*2.5f)
        }
        return (idle+(1f-idle)*emphasis).coerceIn(0f,1f)
    }
    fun anchor(viewport:Float, span:Float, through:Float):Float {
        val normal = viewport * focus
        if(!ornate || viewport<=0f)return normal
        // Keep the entire overlap group (up to four singers) in view if it fits.
        val top = min(.108f*viewport,normal)
        val firstY = (normal-through).coerceIn(top, max(top,.893f*viewport-span))
        return firstY+through
    }
    companion object {
        fun of(theme:LyricTheme) = when(theme) {
            LyricTheme.LUMINOUS_DRIFT -> CASCADE
            LyricTheme.INK_RIVER -> POEM
            LyricTheme.MIDNIGHT_VINYL -> TRACKS
            LyricTheme.COASTAL_RAIL -> STOPS
            LyricTheme.JELLYFISH -> FLOAT
            LyricTheme.ECLIPSE -> CORONA
            else -> ORIGINAL
        }
    }
}

/** The light goes out on the last glyph of a wrap, then blooms at the next one. */
internal fun wrapEnvelope(cursor:Float, start:Int, end:Int, length:Int):Float {
    val startGain=if (start==0) 1f else (cursor-start)*1.85f
    val endGain=if (end==length) 1f else (end-cursor)*1.85f
    val v=min(startGain,endGain).coerceIn(0f,1f)
    return v*v*(3f-2f*v)
}

internal fun verseTimestamp(millis:Int): String {
    val value=millis.coerceAtLeast(0)/1000
    return (value/60).toString().padStart(2,'0')+":"+(value%60).toString().padStart(2,'0')
}

internal fun columnText(text:String):Boolean {
    if(text.isEmpty() || text.length>32)return false
    // Avoid splitting emoji, Latin words, ruby marks, directional runs and combining sequences.
    return text.all { it in '㐀'..'鿿' || it in "，。！？、；：·「」《》…" } &&
        text.any { it in '㐀'..'鿿' }
}

/** Only sustained passages switch to columns. An isolated Chinese refrain in a bilingual
 * section otherwise turns the whole viewport twice within a few seconds. */
internal fun columnPassages(lines:List<LyricLine>,mode:Int,maxChars:Int):BooleanArray {
    val result=BooleanArray(lines.size)
    var start=0
    for(i in 0..lines.size) {
        val l=lines.getOrNull(i)
        if(l!=null && !l.opposite && l.bg==null && l.under(mode)==null && l.text.length<=maxChars &&
            columnText(l.text) && (i==0 || lines[i-1].end<=l.start) && (i==lines.lastIndex || l.end<=lines[i+1].start)) continue
        if(i-start>=min(4,lines.size)) result.fill(true,start,i)
        start=i+1
    }
    return result
}

internal fun verticalCapacity(height:Float, em:Float):Int =
    if (height<=0f || em<=0f) 0 else floor((height*.795f)/(em*1.145f)).toInt().coerceIn(0,12)
