// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import btm.m.auraplayer.ui.DiagnosticReader
import btm.m.auraplayer.playback.bluetoothTitle
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class Repair268Test {
    @get:Rule val tmp=TemporaryFolder()
    private val head="12-19 15:00:00.000 12 34 I AuraJournal: "
    @Test fun restartAndDuplicates() {
        val f=tmp.newFile()
        val w=DurableJournal(f)
        repeat(250){w.append("repeat")}
        assertEquals(List(250){"repeat"},DurableJournal(f).read())
        assertTrue(w.checkpoint())
    }
    @Test fun interruptedTailIsNotMerged() {
        val f=tmp.newFile()
        f.writeText("good\nincomplete")
        val w=DurableJournal(f)
        assertEquals(listOf("good"),w.read())
        w.append("new")
        assertEquals(listOf("good","new"),DurableJournal(f).read())
    }
    @Test fun boundedRotationAndExplicitClear() {
        val f=tmp.newFile()
        val w=DurableJournal(f,6)
        for(i in 10..16)w.append(i.toString())
        assertEquals(listOf("14","15","16"),DurableJournal(f).read())
        w.clear()
        assertTrue(DurableJournal(f).read().isEmpty())
    }
    @Test fun transientWriteFailure() {
        val obstacle=tmp.newFile()
        val w=DurableJournal(File(obstacle,"test"))
        w.append("first")
        assertFalse(w.checkpoint())
        assertTrue(w.warning().isNotEmpty())
        assertTrue(obstacle.renameTo(File(tmp.root,"moved")))
        w.append("second")
        assertTrue(w.checkpoint())
        assertTrue(w.warning().isEmpty())
        assertEquals(listOf("first","second"),w.read())
    }
    @Test fun noSensitiveMessage() {
        val cause=IllegalArgumentException("private")
        cause.stackTrace=arrayOf(StackTraceElement("btm.m.auraplayer.Player","resume","file",84))
        val frames=failureSummary(RuntimeException("https://example.invalid",cause))
        assertTrue(frames.contains("btm.m.auraplayer.Player.resume:84"))
        assertFalse(frames.any { "private" in it || "example" in it })
        frames.forEach {assertNotNull(DiagnosticReader.parse(head+"CRASH_FRAME #"+it))}
    }
    @Test fun categoryAndDetails() {
        assertEquals("蓝牙歌词",DiagnosticReader.parse(head+"BT_PUBLISHED 22")?.group)
        assertEquals("-2",DiagnosticReader.parse(head+"BT_ROUTE -2")?.value)
        assertEquals("下载",DiagnosticReader.parse(head+"DOWNLOAD_FAILED qq")?.group)
        assertEquals("闪退保护",DiagnosticReader.parse(head+"PREVIOUS_EXIT 5")?.group)
        assertNull(DiagnosticReader.parse(head+"BT_ROUTE #private"))
        assertNull(DiagnosticReader.parse(head+"CRASH_FRAME #https://example.invalid"))
        assertNull(DiagnosticReader.parse(head+"NAV_OPEN #secret"))
        assertEquals("artistInfo",DiagnosticReader.parse(head+"NAV_OPEN #artistInfo")?.value)
        assertEquals("other",diagnosticPage("account-id"))
    }
    @Test fun allEventsSurviveExport() {
        val rows=AppEvent.entries.map{requireNotNull(DiagnosticReader.parse(head+it.name))}
        assertEquals(rows.size*2,DiagnosticReader.render(rows+rows).lineSequence().count { it.startsWith("12-19 ") })
    }
    @Test fun safeSingleLine() {
        assertEquals("山间 来信",bluetoothTitle("  山间\r\n来信\u0000"))
        assertNull(bluetoothTitle("\t\n "))
        assertNull(bluetoothTitle(null))
        assertEquals(239,bluetoothTitle("春".repeat(239)+"🌿")!!.length)
    }
    @Test fun concurrentWriters() {
        val f=tmp.newFile()
        val w=DurableJournal(f)
        (1..4).map { i->kotlin.concurrent.thread {repeat(120){w.append("$i-$it")}} }.forEach { it.join() }
        assertEquals(480,DurableJournal(f).read().distinct().size)
    }
}
