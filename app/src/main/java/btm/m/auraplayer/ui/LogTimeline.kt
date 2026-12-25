// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import btm.m.auraplayer.data.AppJournal
import btm.m.auraplayer.data.AppLogEntry
import btm.m.auraplayer.data.AppLogManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class LogFilters(
    val minLevel:btm.m.auraplayer.data.AppLogLevel?=null, val query:String="", val auraOnly:Boolean=false,
    val tag:String?=null, val newestFirst:Boolean=true, val category:Int=0, val platform:Int=0,
) {
    fun applyTo(rows:List<AppLogEntry>):List<AppLogEntry> {
        val list=AppLogManager.filterEntries(if(category==0 && platform==0)rows else rows.filter {
            (category==0 || it.diagnosticGroup==DiagnosticReader.groups.getOrNull(category)) &&
                (platform==0 || it.diagnosticSource==DiagnosticReader.platforms.getOrNull(platform))
        }, minLevel,query,auraOnly,tag)
        return if(newestFirst)list.asReversed() else list
    }
}

internal class FilteredTimeline(val entries:List<AppLogEntry>,val filters:LogFilters) {
    val rows=filters.applyTo(entries)
    val errors=entries.count { it.level==btm.m.auraplayer.data.AppLogLevel.ERROR || it.level==btm.m.auraplayer.data.AppLogLevel.ASSERT }
    val warnings=entries.count { it.level==btm.m.auraplayer.data.AppLogLevel.WARN }
}

/** One chronological list, with a bounded in-memory tail for optional refreshes. */
internal object LogTimeline {
    private const val MAX_EVENTS=32000
    private const val MAX_LIVE=5000
    private fun annotate(row:AppLogEntry):AppLogEntry {
        if(row.tag!="AuraJournal")return row
        val canonical="${row.timestamp} ${row.pid} ${row.tid} ${row.level.code} AuraJournal: ${row.message}"
        val item=DiagnosticReader.parse(canonical) ?:return row
        return row.copy(diagnosticGroup=item.group,diagnosticSource=item.source)
    }
    // Compare the parsed columns: logcat pads PID/TID while the persistent journal does not.
    private data class Key(val timestamp:String,val pid:Int,val tid:Int,val tag:String,val level:btm.m.auraplayer.data.AppLogLevel,val message:String)
    private fun AppLogEntry.key()=Key(timestamp,pid,tid,tag,level,message)
    private fun AppLogEntry.yearOrder(currentMonth:Int):Int {
        if(currentMonth !in 1..12 || timestamp.length<2)return 1
        val month=(timestamp[0]-'0')*10+(timestamp[1]-'0')
        return if(month in (currentMonth+1)..12)0 else 1
    }
    private fun compareTime(a:AppLogEntry,b:AppLogEntry,month:Int):Int {
        val year=a.yearOrder(month)-b.yearOrder(month)
        return if(year!=0)year else a.timestamp.compareTo(b.timestamp)
    }
    // Earlier exports contain both synthetic journal rows and Android's padded threadtime
    // mirror. On those devices the system stamped the mirror 0–4 ms after the original.
    private fun AppLogEntry.isSystemCopy():Boolean = tag=="AuraJournal" &&
        (minOf(pid,tid)>=10_000 || !rawLine.startsWith("$timestamp $pid $tid "))
    private fun AppLogEntry.clockMs():Long {
        if(timestamp.length!=18)return -1
        fun pair(i:Int)=(timestamp[i]-'0')*10+(timestamp[i+1]-'0')
        val seconds=((pair(6)*60+pair(9))*60+pair(12))
        return seconds*1000L+pair(15)*10+(timestamp[17]-'0')
    }
    private fun withoutMirrors(history:List<AppLogEntry>,events:List<AppLogEntry>,live:List<AppLogEntry>):List<AppLogEntry> {
        if(live.none { it.isSystemCopy() })return live
        // Only index the messages and dates that actually have a potential mirror.
        fun AppLogEntry.signature()=Key(timestamp.take(5),pid,tid,tag,level,message)
        val candidates=HashMap<Key,ArrayDeque<Long>>()
        for(row in live)if(row.isSystemCopy())candidates.getOrPut(row.signature()) { ArrayDeque() }
        fun record(row:AppLogEntry) {
            if(row.tag=="AuraJournal")candidates[row.signature()]?.addLast(row.clockMs())
        }
        // A refresh reads only the last 128 journal rows. Include older rows still visible.
        if(history.isNotEmpty()) {
            val first=events.minOfOrNull { it.timestamp }
            for(row in history)if(first==null || row.timestamp<first)record(row)
        }
        events.forEach(::record)
        return live.filterNot { row ->
            if(!row.isSystemCopy())return@filterNot false
            val pending=candidates[row.signature()] ?: return@filterNot false
            val now=row.clockMs()
            // Animation stats can cross a display frame. User actions use the narrower window.
            val allowance=if(row.message.startsWith("ACTIVITY LYRIC_MOTION "))32L else 5L
            while(pending.isNotEmpty() && pending.first()<now-allowance)pending.removeFirst()
            if(pending.isNotEmpty() && now>=0 && pending.first()<=now) {
                pending.removeFirst()
                true
            } else false
        }
    }
    fun merge(history:List<AppLogEntry>,live:List<AppLogEntry>,journal:List<String>,
              currentMonth:Int=0):List<AppLogEntry> {
        // Match one occurrence at a time, preserving identical events within a single batch.
        val events=AppLogManager.parseLogcatLines(journal).map(::annotate)
        val incoming=ArrayList<AppLogEntry>(events.size+live.size)
        val mirrors=HashMap<Key,Int>()
        val independent=withoutMirrors(history,events,live)
        if(independent.any { it.tag=="AuraJournal" && !it.isSystemCopy() })events.groupingBy { it.key() }.eachCountTo(mirrors)
        incoming.addAll(events)
        for(row in independent) {
            if(row.tag=="AuraJournal" && !row.isSystemCopy()) {
                val k=row.key()
                val count=mirrors[k] ?: 0
                if(count>0){ mirrors[k]=count-1; continue }
            }
            incoming.add(annotate(row))
        }
        if(incoming.isEmpty())return history
        val rows=if(history.isEmpty())incoming else {
            val overlap=incoming.groupingBy { it.key() }.eachCountTo(HashMap())
            val oldest=incoming.minWith { a,b -> compareTime(a,b,currentMonth) }
            for(i in history.indices.reversed()) {
                val old=history[i]
                if(compareTime(old,oldest,currentMonth)<0)break
                val key=old.key()
                val n=overlap[key] ?:continue
                if(n>1)overlap[key]=n-1 else overlap.remove(key)
                if(overlap.isEmpty())return history
            }
            ArrayList<AppLogEntry>(history.size+overlap.size).apply {
                addAll(history)
                incoming.forEach { item ->
                    val key=item.key()
                    val n=overlap[key] ?: return@forEach
                    add(item)
                    if(n>1)overlap[key]=n-1 else overlap.remove(key)
                }
            }
        }
        // Android threadtime omits the year. Around New Year, December precedes January.
        rows.sortWith { a,b -> compareTime(a,b,currentMonth) }
        val eventCount=rows.count { it.tag=="AuraJournal" }
        var discardEvents=eventCount-MAX_EVENTS
        var discardLive=rows.size-eventCount-MAX_LIVE
        val kept=ArrayList<AppLogEntry>(rows.size)
        for(row in rows) {
            if(row.tag=="AuraJournal") { if(discardEvents-- > 0)continue }
            else if(discardLive-- > 0)continue
            val id=kept.size+1
            kept.add(if(row.id==id)row else row.copy(id=id))
        }
        return kept
    }
    suspend fun collect(previous:List<AppLogEntry>?=null):List<AppLogEntry> = withContext(Dispatchers.IO) {
        if(previous==null)AppJournal.flushForExport()
        val live=AppLogManager.collectLogcat(if(previous==null)MAX_LIVE else 1200,includeJournal=false)
        val journal=if(previous==null)AppJournal.read().takeLast(MAX_EVENTS) else AppJournal.breadcrumbs()
        val month=java.util.Calendar.getInstance().get(java.util.Calendar.MONTH)+1
        merge(previous.orEmpty(),live,journal,month)
    }
}
