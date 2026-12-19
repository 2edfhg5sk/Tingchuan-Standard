// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.content.Context

internal enum class RoutePolicy(val label:String, val detail:String) {
    SMART("智能调度","优先复用近期验证过的同曲音源，否则先用平台。"),
    PLATFORM("平台优先","先尝试平台，失败后按已有授权和匹配设置重试。"),
    SOURCE("音源优先","普通曲目先尝试已启用的音源，超时回到平台。");

    fun tryInput(eligible:Boolean, warm:Boolean):Boolean =
        eligible && (this==SOURCE || this==SMART && warm)

    // Explicit downloads never change delivery type (platform file, source
    // file or custom URL). Only schedule authorized, enabled candidates.
    fun downloadProbeMs(contenders:Int):Long = when {
        contenders<=3 -> DownloadBudget.RESOLVE_MS
        this==SMART && contenders>=12 -> 2300L
        this==SOURCE -> 4300L
        else -> 3800L
    }
    fun refineMs():Long = when(this) { SMART -> 4500L; PLATFORM -> 7000L; SOURCE -> 6000L }

    companion object {
        const val FAST="qishui.fast"
        fun fast(c:Context,song:Song):Boolean {
            if(song.provider!=QS || !song.cloud || song.vip)return false
            val p=c.getSharedPreferences("fusion.tools",0)
            return p.getBoolean(FAST,false) && p.getBoolean("match",true)
        }
        const val KEY="route.policy"
        fun parse(value:String?)=entries.firstOrNull{it.name==value} ?: SMART
        fun get(c:Context)=parse(c.getSharedPreferences("fusion.tools",0).getString(KEY,null))
    }
}
