// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

internal enum class QueueAction {
    CONTINUE, NEXT, PREVIOUS, PICK, RETRY, CHANGE;
    val backward get() = this == PREVIOUS
    fun permits(allowPick:Boolean) = when(this) {
        CONTINUE, NEXT, PREVIOUS -> true
        PICK -> allowPick
        RETRY, CHANGE -> false
    }
}

internal data class SkipOptions(val enabled:Boolean = true, val limit:Int = 3,
    val onCast:Boolean = true, val allowPick:Boolean = false, val remember:Boolean = true,
    val notify:Boolean = true) {
    companion object {
        fun read(pref:android.content.SharedPreferences) = SkipOptions(
            pref.getBoolean("skip.failed",true), pref.getInt("skip.limit",3).coerceIn(1,3),
            pref.getBoolean("skip.cast",true), pref.getBoolean("skip.pick",false),
            pref.getBoolean("skip.remember",true),pref.getBoolean("skip.notice",true))
    }
}

internal data class QueueSlot(val index:Int,val key:String)
internal data class SkippedSong(val slot:QueueSlot, val title:String, val fault:PlaybackFault, val at:Long,
                                val checked:Boolean=true)
internal data class SkipCandidate(val slot:QueueSlot, val bypass:List<QueueSlot>)

/** One request survives re-prepare and transport substitutions, even if the URI changes.
 * A queue change or explicit command invalidates any outstanding probe. Main thread only. */
internal class QueueRecovery(
    private val recent:MutableMap<String,Long> = linkedMapOf(),
    private val now:()->Long
) {
    var epoch=0L
        private set
    var action = QueueAction.PICK
        private set
    var target:QueueSlot?=null
        private set
    private val failed = linkedSetOf<QueueSlot>()
    private var firstFailure:Long?=null
    var interrupted = false
        private set
    var resumeAt = 0L
        private set
    fun select(slot:QueueSlot?, intent:QueueAction, reset:Boolean=true) {
        cancel()
        target=slot
        action=intent
        firstFailure=null
        interrupted=false
        resumeAt=0L
        if(reset) failed.clear()
    }
    fun cancel(){ epoch++ }
    fun transition(slot:QueueSlot?,natural:Boolean) {
        if(natural) select(slot,QueueAction.CONTINUE,false)
        else if(slot!=target) select(slot,QueueAction.PICK)
    }
    fun error(position:Long) {
        if(firstFailure==null) firstFailure=now()
        if(position>=1000L) interrupted=true
        resumeAt=maxOf(resumeAt,position)
    }
    val elapsed get()=firstFailure?.let { (now()-it).coerceAtLeast(0) } ?: 0L
    val remaining get()=(15000L-elapsed).coerceAtLeast(0)
    val repairRemaining get()=((when {
        interrupted -> 12000L
        action==QueueAction.NEXT || action==QueueAction.PREVIOUS -> 5600L
        action==QueueAction.CONTINUE -> 7600L
        else -> 13500L
    })-elapsed).coerceAtLeast(0)
    val grace get()=if(interrupted) (10000L-elapsed).coerceAtLeast(0) else 0L
    fun stable(slot:QueueSlot) {
        if(slot!=target)return
        failed.clear()
        recent.remove(slot.key)
        firstFailure=null
        interrupted=false
        resumeAt=0
    }
    fun remember(slot:QueueSlot,enabled:Boolean, fault:PlaybackFault=PlaybackFault.CATALOG) {
        if(!enabled)return
        recent.remove(slot.key)
        recent[slot.key]=now()+when(fault) {
            PlaybackFault.NETWORK -> 30_000L
            PlaybackFault.SOURCE_ONLY -> 30_000L
            PlaybackFault.STREAM, PlaybackFault.FORMAT -> 120_000L
            else -> 1_800_000L
        }
        while(recent.size>100)recent.remove(recent.keys.first())
    }
    fun forget(){ recent.clear() }
    fun known(key:String)=recent[key]?.let { now()<it }==true

    fun allows(options:SkipOptions, issue:PlaybackIssue, repeatOne:Boolean,
               casting:Boolean, manualChange:Boolean, globalFault:Boolean):Boolean =
        options.enabled && action.permits(options.allowPick) && !repeatOne && (!casting || options.onCast) &&
        !manualChange && !globalFault && issue.fault.trackSpecific() &&
        target==QueueSlot(issue.index,issue.key) && target !in failed && failed.size<options.limit && remaining>0

    /** Iterate the player's real order. Duplicate and recently rejected rows count against
     * the traversal limit even when no second connection is opened for them. */
    fun candidates(options:SkipOptions, step:(Int,Boolean)->QueueSlot?): List<SkipCandidate> {
        val current=target ?:return emptyList()
        val visited=mutableSetOf(current.index)
        val keys=failed.mapTo(mutableSetOf()){it.key}.also { it.add(current.key) }
        val bypass=mutableListOf(current)
        val result=mutableListOf<SkipCandidate>()
        var cursor=current
        repeat((options.limit.coerceIn(1,3)-failed.size).coerceAtLeast(0)) {
            val next=step(cursor.index,action.backward) ?:return result
            if(next.index<0 || !visited.add(next.index) || next in failed)return result
            if(keys.add(next.key) && (!options.remember || !known(next.key)))
                result+=SkipCandidate(next,bypass.toList())
            bypass+=next
            cursor=next
        }
        return result
    }
    fun commit(candidate:SkipCandidate) {
        failed.addAll(candidate.bypass)
        select(candidate.slot, if(action.backward) QueueAction.PREVIOUS else QueueAction.CONTINUE,false)
    }
}

internal fun PlaybackFault.trackSpecific()=when(this) {
    PlaybackFault.NETWORK, PlaybackFault.STREAM, PlaybackFault.LENGTH, PlaybackFault.FORMAT, PlaybackFault.QUALITY,
    PlaybackFault.CATALOG, PlaybackFault.CATALOG_REFUSED, PlaybackFault.ALTERNATIVES_FAILED,
    PlaybackFault.LOCAL, PlaybackFault.SOURCE_ONLY -> true
    else -> false
}

/** Both queue owners write here on the application thread. No track IDs are persisted to disk. */
internal class SkipHistory {
    val entries=androidx.compose.runtime.mutableStateListOf<SkippedSong>()
    val recent=linkedMapOf<String,Long>()
    fun add(rows:List<SkippedSong>, state:QueueRecovery, options:SkipOptions) {
        if(!options.remember)return
        // A duplicate or an unprobed offline row must not overwrite an earlier
        // network error with a longer cooldown, nor extend it on every traversal.
        rows.filter { it.checked }.distinctBy { it.slot.key }.forEach { state.remember(it.slot,true,it.fault) }
        entries.addAll(0,rows)
        while(entries.size>50)entries.removeAt(entries.lastIndex)
    }
    fun clear() { entries.clear();recent.clear() }
}
