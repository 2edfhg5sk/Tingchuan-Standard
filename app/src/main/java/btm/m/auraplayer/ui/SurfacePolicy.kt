// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import btm.m.auraplayer.data.*
import btm.m.auraplayer.lyrics.LyricLine
import kotlin.math.roundToInt

/** Ignore a brief echo of the old position between releasing the scrubber and the player reply. */
internal class SurfaceSeekHold(private val key:String,private val target:Long,private val sentAt:Long) {
    fun position(song:String,current:Long,duration:Long,at:Long):Long? {
        if(song!=key || at-sentAt !in 0L..520L || target !in 0L..duration) return null
        if(kotlin.math.abs(current-target)<=850L) return null
        return target
    }
}

/** All coordinates are relative to the safe display area. Store drag positions as fractions. */
internal object SurfacePolicy {
    fun width(usable:Int, maxDpPx:Int, measured:Int, cfg:CapsuleConfig, expanded:Boolean, mini:Boolean):Int {
        val available=usable.coerceAtLeast(1)
        val upper=minOf(available,maxDpPx,(available*cfg.maxWidth/100f).roundToInt()).coerceAtLeast(1)
        val lower=minOf(upper,(available*cfg.minWidth/100f).roundToInt())
        return when {
            expanded -> maxOf(upper,measured).coerceAtMost(minOf(available,maxDpPx))
            mini -> measured.coerceIn(1,available)
            cfg.adaptive -> measured.coerceIn(lower,upper)
            else -> upper
        }
    }
    fun top(start:Int,span:Int,offset:Int,fraction:Int)=start+(if (fraction<0) offset
        else (span*fraction/1000f).roundToInt()).coerceIn(0,span.coerceAtLeast(0))
    fun fraction(y:Int,start:Int,span:Int)=if (span<=0) 0 else ((y-start)*1000f/span).roundToInt().coerceIn(0,1000)
    fun index(lines:List<LyricLine>,position:Long):Int {
        var lo=0; var hi=lines.size
        while(lo<hi) {
            val mid=(hi+lo) ushr 1
            if(lines[mid].start<=position) lo=mid+1 else hi=mid
        }
        return lo-1
    }
    fun canResumePage(locked:Boolean,enabled:Boolean,playing:Boolean,calling:Boolean)=
        locked && enabled && playing && !calling
    fun pausedOut(delay:Int,pausedFor:Long)=delay>0 && pausedFor>=delay*1000L
    fun canAuto(entry:LockEntry,playerWasVisible:Boolean,locked:Boolean,playing:Boolean,interactive:Boolean,
                calling:Boolean,alreadyShown:Boolean) = interactive && !alreadyShown &&
        canResumePage(locked,entry==LockEntry.AUTO || (entry==LockEntry.PLAYER && playerWasVisible),playing,calling)
    fun showCapsule(c:CapsuleConfig,inApp:Boolean,landscape:Boolean,locked:Boolean,interactive:Boolean,
                    playing:Boolean,pausedFor:Long,hasSong:Boolean)=c.enabled && interactive && !locked && hasSong &&
        !(inApp && c.hideInApp) && !(landscape && c.hideLandscape) && (playing || !pausedOut(c.pauseSeconds,pausedFor))
    fun second(c:CapsuleConfig,active:LyricLine?,next:String,byline:String):String = when(c.sub) {
        PillSub.AUTO -> active?.translation.orEmpty().ifBlank { active?.roma.orEmpty().ifBlank { next } }
        PillSub.ROMA -> active?.roma.orEmpty().ifBlank { active?.translation.orEmpty().ifBlank { next } }
        PillSub.NEXT -> next
        PillSub.ARTIST -> byline
    }
    fun seek(duration:Long,fraction:Float,current:String?,expected:String):Long? =
        if (current!=expected || duration<=0L || !fraction.isFinite()) null
        else (duration*fraction.coerceIn(0f,1f).toDouble()).toLong().coerceAtMost(duration)
    fun time(ms:Long):String {
        val total=ms.coerceAtLeast(0)/1000
        val seconds=(total%60).toString().padStart(2,'0')
        return if(total>=3600) "${total/3600}:${(total/60%60).toString().padStart(2,'0')}:$seconds" else "${total/60}:$seconds"
    }
}
