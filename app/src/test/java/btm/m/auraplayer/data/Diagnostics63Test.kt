package btm.m.auraplayer.data

import btm.m.auraplayer.ui.DiagnosticExtras
import btm.m.auraplayer.ui.DiagnosticReader
import btm.m.auraplayer.ui.LogSnapshot
import btm.m.auraplayer.update.FeedbackClient
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Diagnostics63Test {
    @get:Rule val temp=TemporaryFolder()

    @Test fun boundedBurstKeepsOutcomesAndFlushOrder() {
        val buffer=DiagnosticBuffer(32,6)
        val fence=CompletableDeferred<Boolean>()
        repeat(10000) { buffer.add(DiagnosticBuffer.Entry("info","$it",it.toLong(),1)) }
        assertTrue(buffer.add(DiagnosticBuffer.Entry("barrier","",0L,1,fence=fence)))
        repeat(9) { buffer.add(DiagnosticBuffer.Entry("PLAY_FLOW","$it",0L,1,important=true)) }
        val first=buffer.take(14)
        val rows=first+buffer.take(70)
        assertEquals(32,rows.size)
        assertSame(fence,rows[rows.size-10].fence)
        assertEquals((0..8).map { it.toString() },rows.takeLast(9).map { it.detail })
        assertTrue(buffer.stats().contains("droppedImportant=0"))
        assertTrue(buffer.stats().contains("peak=32"))
        val next=CompletableDeferred<Boolean>()
        buffer.add(DiagnosticBuffer.Entry("flush","",0L,1,fence=next))
        buffer.reset()
        assertTrue(next.isCompleted)
        assertTrue(buffer.take(10).isEmpty())
    }
    @Test fun batchAppendPreservesOriginalRowsAndSkipsForgedNewlines() {
        val file=temp.newFile()
        val log=DurableJournal(file)
        val lines=List(130) { "切换 $it" }
        log.appendBatch(lines+"bad\nevent")
        assertTrue(log.checkpoint())
        assertEquals(lines,log.read())
        assertEquals(lines,DurableJournal(file).read())
        assertTrue(log.warning().isNotBlank())
    }
    @Test fun boundedSourceTailSkipsPartialUtf8AndKeepsNewEvents() {
        val old=temp.newFile();val current=temp.newFile()
        old.writeText("最早一行\n第二行\n")
        current.writeText("最新结果\n")
        val limit=(current.length()+"第二行\n".toByteArray().size+2).toInt()
        assertEquals("第二行\n最新结果\n",MusicSourceLog.readTail(old,current,limit))
        assertEquals(old.readText()+current.readText(),MusicSourceLog.readTail(old,current,Int.MAX_VALUE))
        assertEquals("第二行\n最新结果\n",MusicSourceLog.readTail(old,current,limit-2))
        assertEquals(current.readText(),MusicSourceLog.readTail(old,current,current.length().toInt()))
    }
    @Test fun rotatedSessionsIgnoreOtherProcessesAndReusedPids() {
        fun row(pid:Int,value:String)="12-24 19:41:56.610 $pid 42 I AuraJournal: $value"
        val journal=listOf(row(112,"START 123"),row(112,"PLAYBACK_FAILED qq 3003"),
            row(12,"ACTIVITY PLAY_FLOW sid=older slot=5 code=3021"),
            row(12,"ACTIVITY PLAY_FLOW sid=here slot=3 code=0"),row(12,"PLAYBACK_FAILED qishui 2000"))
        val summary=PlaybackDiagnostics.render(journal,"","here","",true,12)
        assertTrue(summary.contains("startMarker=false"))
        assertTrue(summary.contains("events=2 "))
        assertTrue(summary.contains("slot=3 code=0"))
        assertTrue(summary.contains("qishui 2000"))
        assertFalse(summary.contains("3003"))
        assertFalse(summary.contains("3021"))
    }
    @Test fun logStormRetainsFencesAndNewestOutcomesInOrder() {
        val buffer=DiagnosticBuffer(6,1)
        fun normal(id:String)=DiagnosticBuffer.Entry("test",id,1L,1)
        fun barrier(id:String)=normal(id).copy(fence=CompletableDeferred<Boolean>())
        fun outcome(id:String)=normal(id).copy(important=true)
        for(row in listOf(normal("a"),outcome("b"),barrier("c"),normal("d"),barrier("e")))assertTrue(buffer.add(row))
        repeat(20000) { assertTrue(buffer.add(outcome(it.toString()))) }
        assertEquals(listOf("c","e","19996","19997","19998","19999"),buffer.take(6).map { it.detail })
        assertTrue(buffer.stats().contains("dropped=2 droppedImportant=19997"))
        repeat(6) { assertTrue(buffer.add(barrier(it.toString()))) }
        assertFalse(buffer.add(outcome("x")))
        assertEquals((0..5).map { it.toString() },buffer.take(6).map { it.detail })
    }
    @Test fun compactingNeverLeaksTheMiddleOfASingleCredentialLine() {
        val huge="Cookie: "+"X".repeat(400000)+"sensitive_tail_63"
        val snapshot=checkNotNull(LogSnapshot.build(emptyList(),DiagnosticExtras(dlnaLog=huge)))
        val text=files(snapshot.zip).getValue("dlna.log")
        assertFalse(text.contains("sensitive_tail_63"))
        assertTrue(text.contains("已省略"))
    }
    @Test fun reportScopesSessionsAndNeverClaimsSourceLabelsAreMeasurements() {
        val prefix="12-24 19:41:56.610 12 42 I AuraJournal: "
        val journal=listOf("PLAYBACK_FAILED qq 3003","START 1021035",
            "ACTIVITY QUEUE_MODE sid=new mode=shuffle slot=2 next=4",
            "ACTIVITY PLAY_FLOW sid=new slot=2 transport=73 op=7 code=3003",
            "ACTIVITY QUALITY_RESULT sid=new op=7 target=hires actual=lossless accepted=false name=private",
            "PLAYBACK_FAILED bodian 3003").map { prefix+it }
        val source=listOf("a SOURCE_HTTP sid=old status=403","b SOURCE_HTTP sid=new status=403",
            "c SOURCE_RESOLVE sid=new response id=3 reported=unknown",
            "d SOURCE_RESOLVE sid=new sample op=7 rejected=invalid_prefix_or_duration").joinToString("\n")
        val summary=PlaybackDiagnostics.render(journal,source,"new","dropped=2",true)
        for (field in listOf("http403=1","sampleReadFailed=1","unreported=1","PLAYBACK_FAILED=1","mode=shuffle","target=hires actual=lossless","dropped=2"))
            assertTrue(field,summary.contains(field))
        assertFalse(summary.contains("private"))
        assertFalse(summary.contains("qq 3003"))
        assertEquals("播放与队列",DiagnosticReader.parse(journal[4])?.group)
        val extra=DiagnosticExtras(journalLines=journal,sourceLog=source+"\nAuthorization: Bearer exampleCredentialABC123\n",playbackSummary=summary)
        val snap=checkNotNull(LogSnapshot.build(journal.asReversed().mapNotNull(DiagnosticReader::parse),extra))
        val files=files(snap.zip)
        assertEquals(summary,files["playback-summary.txt"])
        assertFalse(files.values.any { "exampleCredentialABC123" in it })
        assertTrue(snap.bytes<=FeedbackClient.MAX_LOG_BYTES)
    }
    @Test fun oversizedFeedbackKeepsTheFailureAndRecentContextWithinBudget() {
        val data=ByteArray(1900000).also { java.util.Random(42).nextBytes(it) }
        val source=java.util.Base64.getEncoder().encodeToString(data).chunked(200).joinToString("\n")
        val sample=DiagnosticExtras(sourceLog=source+"\nlast sample rejected",dlnaLog=source+"\nCAST_CLOSE",playbackSummary="failure op=98")
        val snapshot=checkNotNull(LogSnapshot.build(emptyList(),sample,220000))
        val files=files(snapshot.zip)
        assertTrue(snapshot.bytes<=220000)
        assertTrue(snapshot.compacted)
        assertTrue(files.getValue("music-source.log").contains("last sample rejected"))
        assertTrue(files.getValue("dlna.log").contains("CAST_CLOSE"))
        assertEquals("failure op=98",files.getValue("playback-summary.txt"))
    }
    private fun files(zip:ByteArray)=ZipInputStream(ByteArrayInputStream(zip)).use { input ->
        buildMap<String,String> {
            while(true) {
                val e=input.nextEntry ?:break
                put(e.name,String(input.readBytes()))
            }
        }
    }
}
