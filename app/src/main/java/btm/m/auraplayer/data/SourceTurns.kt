// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

/** Preserve health/preference order on the first pass. After budget exhaustion, let
 * untried eligible sources go first. A queue wait is not an attempt. No URLs stored. */
internal class SourceTurns {
    private val attempts=linkedMapOf<String,MutableSet<String>>()
    @Synchronized fun start(lane:String,key:String) {
        attempts.getOrPut(lane){linkedSetOf()}.add(key)
        if(attempts.size>96)attempts.remove(attempts.keys.first())
    }
    @Synchronized fun reset() { attempts.clear() }
    @Synchronized fun clear(lane:String) { attempts.remove(lane) }
    @Synchronized fun order(lane:String,rows:List<FusionScript.Source>,preferred:String?):List<FusionScript.Source>{
        val seen=attempts[lane] ?: return rows
        if(rows.all { it.key in seen }){ attempts.remove(lane);return rows }
        return rows.sortedBy { if(it.key !in seen)0 else if(it.key==preferred)1 else 2 }
    }
}

internal class SampleHints {
    private val entries=linkedMapOf<Pair<String,String>,Pair<String,Long>>()
    @Synchronized fun mark(song:String,source:String,level:String,at:Long){
        entries.remove(song to source)
        entries[song to source]=level to at
        if(entries.size>128)entries.remove(entries.keys.first())
    }
    @Synchronized fun bonus(song:String,source:String,quality:String?,now:Long):Int{
        val (level,time)=entries[song to source] ?: return 0
        if(now-time !in 0L..600000L)return 0
        if(level.isEmpty() && quality!=null)return 0
        return if(quality==null || AudioQuality.sameTier(quality,level)) 9 else 5
    }
    @Synchronized fun forget(source:String){entries.keys.removeAll{it.second==source}}
    @Synchronized fun forget(song:String,source:String){entries.remove(song to source)}
}
