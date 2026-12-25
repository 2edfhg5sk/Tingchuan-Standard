// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import kotlinx.coroutines.CompletableDeferred

/** No producer performs I/O, waits for a consumer, formats a date or evaluates a redaction regex.
 * The last slots are reserved for outcomes and export fences. A fence is never evicted. */
internal class DiagnosticBuffer(private val capacity:Int=768, private val reserve:Int=96) {
    init { require(capacity>0 && reserve in 0 until capacity) }
    data class Entry(val tag:String, val detail:String, val at:Long, val tid:Int, val level:Char='I',
                     val source:Boolean=false, val important:Boolean=false,
                     val fence:CompletableDeferred<Boolean>?=null)
    // Merge three FIFO heads by submission order. Historical exit records have older timestamps.
    // Constant-time eviction matters most during a flood of repeated failures.
    private class Pending(val sequence:Long, val entry:Entry)
    private val normal=ArrayDeque<Pending>()
    private val outcomes=ArrayDeque<Pending>()
    private val fences=ArrayDeque<Pending>()
    private val size get()=normal.size+outcomes.size+fences.size
    private var serial=0L
    private var dropped=0L
    private var lostImportant=0L
    private var peak=0
    @Synchronized fun add(entry:Entry):Boolean {
        if(!entry.important && entry.fence==null && size>=capacity-reserve) {
            dropped++
            return false
        }
        if(size>=capacity) {
            when {
                normal.isNotEmpty() -> {normal.removeFirst(); dropped++}
                outcomes.isNotEmpty() -> {outcomes.removeFirst(); lostImportant++}
                else -> {lostImportant++; return false}
            }
        }
        val target=when {
            entry.fence!=null -> fences
            entry.important -> outcomes
            else -> normal
        }
        target.addLast(Pending(serial++,entry))
        peak=maxOf(peak,size)
        return true
    }
    @Synchronized fun take(count:Int):List<Entry> = List(minOf(count,size)) {
        val n=normal.firstOrNull()?.sequence ?: Long.MAX_VALUE
        val k=outcomes.firstOrNull()?.sequence ?: Long.MAX_VALUE
        val f=fences.firstOrNull()?.sequence ?: Long.MAX_VALUE
        when {
            n<k && n<f -> normal
            k<f -> outcomes
            else -> fences
        }.removeFirst().entry
    }
    @Synchronized fun stats()="pending=$size peak=$peak capacity=$capacity dropped=$dropped droppedImportant=$lostImportant"
    @Synchronized fun reset() {
        fences.forEach { it.entry.fence?.complete(false) }
        normal.clear(); outcomes.clear(); fences.clear()
        peak=0; dropped=0; lostImportant=0
    }
}
