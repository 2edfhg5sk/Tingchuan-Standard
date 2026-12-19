// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.content.Context

internal object ScheduleStore {
    private const val KEY="custom"
    private fun prefs(c:Context)=c.getSharedPreferences("source.schedule.v1",0)
    private data class Plans(val builtin:SourceSchedule,val custom:SourceSchedule?) {
        val effective=builtin.overlay(custom)
    }
    @Volatile private var active:Plans?=null
    private fun plans(c:Context):Plans=active ?: synchronized(this){
        active ?: run {
            val preset=c.assets.open("source-schedule.txt").use { SourceSchedule.read(it) }
            val entry=prefs(c).getString(KEY,null)
            Plans(preset,entry?.let { runCatching { SourceSchedule.parse(it) }.getOrNull() }).also { active=it }
        }
    }
    fun custom(c:Context)=plans(c).custom
    fun current(c:Context)=plans(c).effective
    @Synchronized fun replace(c:Context,plan:SourceSchedule?) {
        val previous=plans(c)
        val store=prefs(c)
        if(!store.edit().putString(KEY,plan?.encode()).commit()){
            store.edit().putString(KEY,previous.custom?.encode()).apply()
            throw java.io.IOException()
        }
        active=Plans(previous.builtin,plan)
        FusionScript.resetSchedule()
    }
    fun ranked(c:Context,song:Song,save:Boolean,rows:List<FusionScript.Source>,pin:String?,cooling:Set<String> = emptySet()):List<FusionScript.Source>{
        val platform=MixRank.source(song)
        val p=plans(c)
        val explicit=p.custom?.covers(platform,save)==true
        val ranked=p.effective.order(platform,save,rows,if(explicit)emptySet() else cooling){ it.key }
        return if(pin==null || explicit)ranked
            else ranked.sortedBy { it.key!=pin }
    }
    // Match eligibility always belongs to the actual catalogue. An explicit
    // originating rule can change only the order of those eligible sources.
    fun ruleTrack(c:Context,track:Song,origin:Song,save:Boolean=false):Song =
        if(origin!==track && custom(c)?.covers(MixRank.source(origin),save)==true) origin else track
    fun explicit(c:Context,song:Song)=custom(c)?.covers(MixRank.source(song),false)==true
}

