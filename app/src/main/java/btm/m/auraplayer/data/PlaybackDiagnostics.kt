// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

/** Small, deliberately non-identifying index into the detailed logs. Build on export only. */
internal object PlaybackDiagnostics {
    private val events=setOf("PLAY_FLOW","QUEUE_MODE","QUALITY_PLAN","QUALITY_REQUEST","QUALITY_RESULT",
        "SOURCE_READY","SOURCE_REJECTED","SOURCE_FAILED","SOURCE_SWITCH","SOURCE_MISS","SOURCE_FALLBACK",
        "PLAYBACK_FAILED","SKIP_SERVICE","SKIP_COMMIT","CAST_ERROR","CAST_SOCKET","CAST_GAP","DLNA_ERROR","DLNA_GAP",
        "ISLAND_CONFIG","ISLAND_TEST","ISLAND_STATE","ISLAND_DELIVERY","ISLAND_ERROR","SHORTCUT","SKIP_PROBE")
    private val safeFields=setOf("sid","seq","elapsedMs","mode","from","repeat","shuffle","slot","next","count",
        "reason","state","transport","op","posMs","bufferMs","cast","code","action","target","actual","accepted",
        "lengthMismatch","bits","hz","bps","policy","base","goal","to","skipped","fault","verified","local",
        "enabled","provider","channel","api","appop","notif","result","promotion","requested","preview","cause",
        "pinned","supported","callback","opened","phase","throttled","menu","tile","updated","kind","existing","listed","relayHttp","method","type","remaining")
    private val safeValue=Regex("[A-Za-z0-9_.-]{1,40}")
    fun render(journal:List<String>, sourceLog:String, sid:String, stats:String, flushed:Boolean, pid:Int?=null):String {
        // A rotated journal may have lost START. Reject other PIDs and stale tagged records.
        val pidField=pid?.let { " $it " }
        fun inProcess(line:String)=pidField==null || line.startsWith(pidField,18)
        val start=journal.indexOfLast { inProcess(it) && it.contains("AuraJournal: START ") }
        val recent=ArrayDeque<String>()
        val counts=linkedMapOf<String,Int>()
        var total=0
        var first="-"
        var last="-"
        for (i in start.coerceAtLeast(0) until journal.size) {
            val line=journal[i]
            if(!inProcess(line))continue
            val entry=line.substringAfter("AuraJournal: ","").removePrefix("ACTIVITY ")
            val tag=entry.substringBefore(' ')
            if(tag !in events)continue
            if(" sid=" in entry && entry.substringAfter(" sid=").substringBefore(' ')!=sid)continue
            val time=line.take(18)
            if(total++==0)first=time
            last=time
            counts[tag]=1+(counts[tag] ?: 0)
            val fields=entry.substringAfter(' ',"").split(' ').filter { part ->
                if('=' in part)part.substringBefore('=') in safeFields && safeValue.matches(part.substringAfter('='))
                else part.toIntOrNull()!=null || part in nativeSources
            }
            if(recent.size>=180)recent.removeFirst()
            recent.addLast("$time $tag "+fields.joinToString(" "))
        }
        var samples=0;var rejected=0;var unreported=0;var forbidden=0;var limited=0
        var budget=0;var cancelled=0
        for (line in sourceLog.lineSequence()) {
            if(!line.contains(" sid=$sid "))continue
            when {
                " SOURCE_HTTP " in line -> when {
                    "status=403" in line -> forbidden++
                    "status=429" in line -> limited++
                }
                " sample op=" in line -> {samples++; if(" rejected=" in line)rejected++}
                " response id=" in line && " reported=unknown" in line -> unreported++
                " op=" in line && " budget_exhausted " in line -> budget++
                " op=" in line && " cancelled " in line -> cancelled++
            }
        }
        return buildString {
            appendLine("听川播放排查摘要 v1    sid=$sid")
            appendLine("仅统计当前进程最近保留的记录。时间为设备当地时间，位置从 0 开始，-1 表示无值。")
            appendLine("flush=$flushed startMarker=${start>=0} $stats")
            appendLine("events=$total first=$first last=$last retained=${recent.size}")
            appendLine("sourceSamples=$samples sampleReadFailed=$rejected unreported=$unreported http403=$forbidden http429=$limited budgetExhausted=$budget cancelled=$cancelled")
            appendLine(counts.entries.joinToString(" ") { "${it.key}=${it.value}" })
            appendLine("seq 对应播放器切换次数。op 关联取址及样本，check 对应检查连接，transport 对应正式打开。")
            appendLine("QUALITY_PLAN 为预期，QUALITY_RESULT 为解码复核。ready 仅表示本机就绪，投放进度需查看 dlna.log。")
            appendLine("repeat_one 单曲循环，repeat_all 列表循环，shuffle 随机播放，sequential 顺序播放。")
            appendLine("下一首 next 是手动导航位置。单曲循环自然结束时仍重播当前项。")
            recent.forEach { appendLine(it) }
        }
    }
}
