// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import btm.m.auraplayer.BuildConfig
import btm.m.auraplayer.data.AppEvent

internal data class Diagnostic(val time:String,val level:String,val group:String,val event:String,val source:String,val value:String) {
    fun row() = listOf(time,level,group,event,source,value).joinToString("\t")
}

internal object DiagnosticReader {
    val groups=listOf("全部","播放与队列","音源与匹配","预加载","投放","更新","标签","页面","系统","闪退保护","蓝牙歌词","下载","全部活动","登录与账号","权限与灵动岛")
    val platforms=listOf("全部") + btm.m.auraplayer.data.journalPlatforms
    val names=listOf("全部","网易云","QQ 音乐","酷狗概念版","汽水","酷我","波点","聚合","本机","酷狗音乐")
    private val codes=AppEvent.entries.map{it.name}.toSet()
    private val pattern=Regex("""(\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}) \d+ \d+ ([EWI]) AuraJournal: ([A-Z_]+)(?: ([a-z_]+))?(?: (-?\d+))?""")
    private val activityPattern=Regex("""(\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}) \d+ \d+ ([EWI]) AuraJournal: ACTIVITY ([A-Z0-9_]+)(?: (.*))?""")
    private val providerField=Regex("""(?:^|\s)(?:provider|platform|origin)=([a-z_]+)(?=\s|$|[|,])""")
    private val providerCodes=mapOf("wy" to "netease", "tx" to "qq", "kg" to "kugou", "qs" to "qishui", "kw" to "kuwo", "bd" to "bodian")
    private fun provider(detail:String):String {
        val first=detail.substringBefore(' ')
        val name=if(first in platforms)first else providerField.find(detail)?.groupValues?.get(1).orEmpty()
        return providerCodes[name] ?: name.takeIf { it in platforms }.orEmpty()
    }
    fun parse(raw:String):Diagnostic? {
        activityPattern.matchEntire(raw)?.let { m ->
            val (time,level,tag,detail)=m.destructured
            val index = when {
                tag.startsWith("LOGIN") || tag.startsWith("ACCOUNT_") -> 13
                tag.startsWith("ISLAND_") || tag in setOf("PERMISSION","SHORTCUT","LIVE_UPDATES","LIVE_UPDATES_SETTINGS","MIPLAY") -> 14
                tag.startsWith("LYRIC_LOOKUP") || tag.startsWith("RECOMMEND_") || tag.startsWith("PLAY") || tag.startsWith("QUEUE") || tag.startsWith("QUALITY_") || tag.startsWith("SKIP_") || tag == "SEEK" -> 1
                tag.startsWith("SOURCE") || tag.startsWith("SCRIPT_") || tag.startsWith("MATCH") || tag.startsWith("CATALOG") -> 2
                tag.startsWith("CAST") || tag.startsWith("DLNA_") -> 4
                tag.startsWith("UPDATE") -> 5
                tag.startsWith("TAG") -> 6
                tag.startsWith("DOWNLOAD") -> 11
                tag.startsWith("BT_") -> 10
                tag.startsWith("PAGE") || tag.startsWith("NAV") || tag.startsWith("SCREEN") || tag.startsWith("OPEN") ||
                    tag.startsWith("SEARCH") || tag.startsWith("CHANGE") || tag == "BACK" || tag.startsWith("SETTINGS") -> 7
                else -> 12
            }
            return Diagnostic(time,level,groups[index],"活动 · "+tag,provider(detail),detail.trim())
        }
        val body=raw.substringBefore(" #")
        val (time,level,event,source,value)=pattern.matchEntire(body)?.destructured ?: return null
        val detail=raw.substringAfter(" #","")
        if(body!=raw && (source.isNotEmpty() || value.isNotEmpty() || when(event) {
                "CRASH_FRAME" -> !detail.matches(Regex("[a-zA-Z0-9_.$:-]{1,220}"))
                "NAV_OPEN" -> detail!=btm.m.auraplayer.data.diagnosticPage(detail)
                else -> true
            }))return null
        if(event !in codes || (source.isNotEmpty() && source !in platforms))return null
        val group=when(event.substringBefore('_')){
            "PLAY","PLAYBACK","QUEUE","QUALITY" -> 1
            "MATCH","SOURCE","CATALOG" -> 2
            "WARM" -> 3
            "CAST" -> 4
            "UPDATE" -> 5
            "TAGS" -> 6
            "OPEN","CHANGE","PAGE","BACK","NAV","SCREEN" -> 7
            "RECOVERY","CRASH","UNCAUGHT","PREVIOUS" -> 9
            "BT" -> 10
            "DOWNLOAD" -> 11
            else -> 8
        }
        return Diagnostic(time,level,groups[group],event,source,detail.ifEmpty { value })
    }
    fun render(list:List<Diagnostic>)=buildString {
        appendLine("听川 独立版 "+BuildConfig.VERSION_NAME+" ("+BuildConfig.VERSION_CODE+")")
        appendLine("本次导出 · 共 ${list.size} 条 · 写入顺序从新到旧")
        appendLine("时间\t级别\t分类\t事件\t平台\t数值或说明")
        list.forEach{appendLine(it.row())}
    }
}

