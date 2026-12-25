// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

/** Ephemeral probe hint cache kept from the Tingchuan scheduling helpers. */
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
