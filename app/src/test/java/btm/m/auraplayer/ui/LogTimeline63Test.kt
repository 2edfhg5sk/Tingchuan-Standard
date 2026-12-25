// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import btm.m.auraplayer.data.AppLogLevel
import btm.m.auraplayer.data.AppLogManager
import org.junit.Assert.*
import org.junit.Test

class LogTimeline63Test {
    private val stamp="12-24 20:54:40.937"
    private val failed="$stamp 23 24 E AuraJournal: PLAYBACK_FAILED bodian 2000"
    private val system="$stamp    23    24 W AudioTrack: underrun"
    private val resolve="$stamp 23 25 I AuraJournal: ACTIVITY SOURCE_RESOLVE sid=abc platform=kw tier=flac"
    private fun live(vararg rows:String)=AppLogManager.parseLogcatLines(rows.toList())

    @Test fun logcatUnavailableStillShowsJournalAndRefreshKeepsOldRows() {
        val history=LogTimeline.merge(emptyList(),emptyList(),listOf(failed))
        assertEquals("播放与队列",history.single().diagnosticGroup)
        val next=LogTimeline.merge(history,live(system),listOf(resolve))
        assertEquals(listOf(1,2,3),next.map { it.id })
        assertEquals(setOf(system,resolve,failed),next.map { it.rawLine }.toSet())
        assertSame(next,LogTimeline.merge(next,live(system),listOf(resolve)))
    }
    @Test fun paddedMirrorDuplicatesDisappearButSeparateEventsAtOneTimeSurvive() {
        val mirror=failed.replace("23 24", "    23    24")
        val all=LogTimeline.merge(emptyList(),live(mirror,system),listOf(failed,failed,resolve))
        assertEquals(4,all.size)
        assertEquals(2,all.count { it.level==AppLogLevel.ERROR })
        assertEquals(1,all.count { it.tag=="AudioTrack" })
        assertSame(all,LogTimeline.merge(all,live(mirror,system),listOf(failed,failed,resolve)))
    }
    @Test fun systemMirrorHasASeparateClockButDoesNotCollapseRapidRealEvents() {
        val first=failed.replace(stamp,"12-24 20:54:39.999")
        val second=failed.replace(stamp,"12-24 20:54:40.001")
        val mirror=failed.replace("23 24", "   23   24").replace(stamp,"12-24 20:54:40.002")
        val later=mirror.replace("40.002","40.010")
        val logs=live(first,second,mirror,mirror,later)
        val all=LogTimeline.merge(emptyList(),logs,listOf(first,second))
        assertEquals(listOf(first,second,later),all.map { it.rawLine })
        assertSame(all,LogTimeline.merge(all,logs,listOf(second)))
        assertEquals(2,LogTimeline.merge(emptyList(),live(mirror,mirror),listOf(second)).size)
        assertEquals(2,LogTimeline.merge(emptyList(),live(mirror.replace("23   24","23   25")),listOf(second)).size)
    }
    @Test fun onlyMotionEventsCanPairAcrossAFrame() {
        val motion="$stamp 23 24 I AuraJournal: ACTIVITY LYRIC_MOTION fps=55"
        val delayed=motion.replace("23 24", "    23    24").replace(".937",".959")
        val action=failed.replace("23 24", "    23    24").replace(".937",".947")
        val all=LogTimeline.merge(emptyList(),live(delayed,action),listOf(motion,failed))
        assertEquals(listOf(motion,failed,action),all.map { it.rawLine })
    }
    @Test fun kugouClientsRemainSeparateAndUnknownProviderIsNeverAccepted() {
        val app=failed.replace("bodian","kugou_music")
        val concept=failed.replace("bodian","kugou")
        val result="$stamp 23 24 I AuraJournal: ACTIVITY QUALITY_RESULT sid=abc provider=kugou_music actual=hires"
        val all=LogTimeline.merge(emptyList(),emptyList(),listOf(app,concept,result))
        fun rows(name:String)=LogFilters(platform=DiagnosticReader.platforms.indexOf(name)).applyTo(all).map { it.rawLine }
        assertEquals(setOf(app,result),rows("kugou_music").toSet())
        assertEquals(listOf(concept),rows("kugou"))
        assertNull(DiagnosticReader.parse(failed.replace("bodian","invalid_name")))
        assertEquals(DiagnosticReader.platforms.size,DiagnosticReader.names.size)
        assertTrue(DiagnosticReader.platforms.containsAll(btm.m.auraplayer.data.nativeSources))
    }
    @Test fun mediaKeysYieldOnlyWhitelistedPlatformCodes() {
        fun provider(id:String?)=btm.m.auraplayer.playback.playbackProvider(id)
        for(code in btm.m.auraplayer.data.nativeSources)assertEquals(code,provider("cloud:$code:1234"))
        assertEquals("local",provider("local:private-file"))
        assertEquals("netease",provider("cloud:1234"))
        for(key in listOf(null,"unknown","cloud:","cloud:qq:","cloud:unknown:42","cloud:private-file"))
            assertEquals("unknown",provider(key))
    }
    @Test fun decemberPrecedesJanuaryWhenClocksHaveNoYear() {
        val old=failed.replace(stamp,"12-31 23:59:59.999")
        val fresh=system.replace(stamp,"01-01 00:00:00.001")
        val entries=LogTimeline.merge(emptyList(),live(fresh),listOf(old),1)
        assertEquals(listOf(old,fresh),entries.map { it.rawLine })
        assertEquals(listOf(fresh,old),LogFilters().applyTo(entries).map { it.rawLine })
    }
    @Test fun searchPlatformCategoryAndLevelUseOneDataSet() {
        val entries=LogTimeline.merge(emptyList(),live(system),listOf(failed,resolve))
        val byPlatform=LogFilters(query="音源与匹配",category=2,platform=DiagnosticReader.platforms.indexOf("kuwo"))
        assertEquals(resolve,byPlatform.applyTo(entries).single().rawLine)
        assertTrue(byPlatform.copy(minLevel=AppLogLevel.WARN).applyTo(entries).isEmpty())
        assertEquals(failed,LogFilters(minLevel=AppLogLevel.ERROR).applyTo(entries).single().rawLine)
        assertEquals(system,LogFilters(query="UNDERRUN").applyTo(entries).single().rawLine)
        assertEquals(failed,AppLogManager.formatEntriesAsText(LogFilters(query="2000").applyTo(entries),true))
    }
    @Test fun highVolumeLogcatCannotEvictDurableEvents() {
        val live=AppLogManager.parseLogcatLines((1..5100).map { "$system $it" })
        val all=LogTimeline.merge(emptyList(),live,List(1200){ failed })
        assertEquals(6200,all.size)
        assertEquals(1200,all.count { it.diagnosticGroup.isNotBlank() })
        assertEquals(all.size,all.distinctBy { it.id }.size)
    }
}
