package btm.m.auraplayer.playback

import androidx.media3.common.Player
import btm.m.auraplayer.data.*
import org.junit.Assert.*
import org.junit.Test

class QueueModeTest {
    @org.junit.Test fun networkLockFollowsTheTransportAndNotTheDisplayedTitle() {
        for (pair in listOf("file" to null, "content" to "media", "android.resource" to "local"))
            org.junit.Assert.assertTrue(localWakeOnly(pair.first, pair.second))
        for (scheme in listOf(null, "aura", "scriptmedia", "http", "https", "content"))
            org.junit.Assert.assertFalse(localWakeOnly(scheme, "documents"))
    }

    @Test fun savedPositionRespectsEndAndRemoteOwnership() {
        assertEquals(0L, queueResumePosition(true, 189000L, 178000L))
        assertEquals(0L, queueResumePosition(true, 189000L, null))
        assertEquals(25000L, queueResumePosition(false, 900L, 25000L))
        assertEquals(0L, queueResumePosition(false, 900L, 0L))
        assertEquals(900L, queueResumePosition(false, 900L, -1L))
        assertEquals(900L, queueResumePosition(false, 900L, null))
        assertEquals(0L, queueResumePosition(false, -1L, null))
    }
    @Test fun media3ModesRemainDistinctAfterRestore() {
        assertEquals(LIST_LOOP, queueMode(Player.REPEAT_MODE_ALL, false))
        assertEquals(TRACK_LOOP, queueMode(Player.REPEAT_MODE_ONE, false))
        assertEquals(SEQUENTIAL, queueMode(Player.REPEAT_MODE_OFF, false))
        assertEquals(SHUFFLE, queueMode(Player.REPEAT_MODE_ALL, true))
        assertEquals(TRACK_LOOP, queueMode(Player.REPEAT_MODE_ONE, true))
    }
    @Test fun playerAndWidgetCycleReturnsToList() {
        assertEquals(listOf(0,1,2,5,0),generateSequence(LIST_LOOP,::nextQueueMode).take(5).toList())
    }
    @Test fun noFailureWrapInSequentialOrRepeatOne() {
        fun skip(mode:Int, next:Int, prior:Set<Int> = emptySet()):Boolean {
            val q = QueueRecovery { 100L }
            q.select(QueueSlot(2,"2"),QueueAction.CONTINUE)
            prior.forEach { q.remember(QueueSlot(it,"$it"),true) }
            return q.allows(SkipOptions(),PlaybackIssue("2",2,100L,PlaybackFault.STREAM),
                mode==TRACK_LOOP,false,false,false) &&
                q.candidates(SkipOptions()){_,_->QueueSlot(next,"$next")}.isNotEmpty()
        }
        assertFalse(skip(SEQUENTIAL,-1))
        assertFalse(skip(TRACK_LOOP,0))
        assertFalse(skip(LIST_LOOP,0,setOf(0)))
        assertTrue(skip(LIST_LOOP,0))
    }
}
