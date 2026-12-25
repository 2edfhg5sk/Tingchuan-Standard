package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test
import btm.m.auraplayer.playback.StreamQuality

class QueueRecovery62Test {
    private var time=100L
    private val q=QueueRecovery{time}
    private val slot=QueueSlot(0,"x")
    private val issue=PlaybackIssue("x",0,time,PlaybackFault.NETWORK)
    private fun permits(opt:SkipOptions=SkipOptions(), repeat:Boolean=false,cast:Boolean=false,
                        manual:Boolean=false,global:Boolean=false)=q.allows(opt,issue,repeat,cast,manual,global)
    private fun start(action:QueueAction=QueueAction.CONTINUE) {q.select(slot,action);q.error(0L)}
    @Test fun explicitTapEvenFirstRowRequiresOptInAndRetryIsProtected(){
        start(QueueAction.PICK)
        assertFalse(permits())
        assertTrue(permits(SkipOptions(allowPick=true)))
        for(action in listOf(QueueAction.RETRY,QueueAction.CHANGE)){
            start(action)
            assertFalse(permits(SkipOptions(allowPick=true)))
        }
        start()
        assertFalse(permits(repeat=true))
        assertFalse(permits(manual=true))
        assertFalse(permits(global=true))
        assertFalse(permits(SkipOptions(enabled=false)))
        assertTrue(permits(cast=true))
        assertFalse(permits(SkipOptions(onCast=false),cast=true))
    }
    @Test fun threeDistinctCandidatesAndNoLoopAfterTwoSkipped() {
        start()
        val step={i:Int,_:Boolean->QueueSlot((i+1)%5,"k"+((i+1)%5))}
        val rows=q.candidates(SkipOptions(),step)
        assertEquals(listOf(1,2,3),rows.map { it.slot.index })
        assertEquals(listOf(0,1),rows[1].bypass.map {it.index})
        q.commit(rows[1])
        assertEquals(listOf(3),q.candidates(SkipOptions(),step).map {it.slot.index})
        q.stable(slot)
        assertEquals(1,q.candidates(SkipOptions(),step).size)
        q.stable(rows[1].slot)
        assertEquals(3,q.candidates(SkipOptions(),step).size)
    }
    @Test fun previousFollowsActualShuffledOrderAndSuppressesDuplicateRecordings() {
        start(QueueAction.PREVIOUS)
        val playlist=mapOf(0 to QueueSlot(9,"x"),9 to QueueSlot(6,"a"),6 to QueueSlot(7,"b"))
        val picks=q.candidates(SkipOptions()) {i,backward ->assertTrue(backward);playlist[i]}
        assertEquals(listOf(6,7),picks.map{it.slot.index})
        assertEquals(listOf(0,9),picks.first().bypass.map {it.index})
        val prior=q.epoch
        q.commit(picks.first())
        assertTrue(q.action.backward)
        assertNotEquals(prior,q.epoch)
    }
    @Test fun deadlineIncludesAllRetriesAndManualCancellationInvalidatesLateResult(){
        start(QueueAction.NEXT)
        assertEquals(5600L,q.repairRemaining)
        time+=1600L
        q.error(0)
        assertEquals(4000L,q.repairRemaining)
        q.error(32450L)
        assertEquals(8400L,q.grace)
        assertEquals(10400L,q.repairRemaining)
        time+=10500L
        q.error(0)
        assertEquals(32450L,q.resumeAt)
        assertEquals(0L,q.grace)
        assertEquals(2900L,q.remaining)
        time+=2900
        assertFalse(permits())
        val token=q.epoch
        q.cancel()
        assertNotEquals(token,q.epoch)
    }
    @Test fun memoryIsOptionalAndExpires(){
        start()
        val next=QueueSlot(3,"failed")
        q.remember(next,true)
        assertTrue(q.candidates(SkipOptions()){_,_->next}.isEmpty())
        assertEquals(1,q.candidates(SkipOptions(remember=false)){_,_->next}.size)
        time+=1800000L
        assertFalse(q.known(next.key))
        q.remember(next,true)
        q.forget()
        assertFalse(q.known(next.key))
    }
    @Test fun networkVerificationAndPermissionsAreIndependent(){
        start()
        assertTrue(permits())
        for(fault in listOf(PlaybackFault.OUTPUT,PlaybackFault.DECODER,PlaybackFault.PERMISSION,
            PlaybackFault.TIMEOUT,PlaybackFault.STALLED))assertFalse(fault.trackSpecific())
        assertFalse(canCommitCandidate(false,true,true,false))
        assertFalse(canCommitCandidate(true,false,true,false))
        assertTrue(canCommitCandidate(true,true,false,true))
    }
    @Test fun losslessNeverAcceptsUnmeasuredOrLossyFile() {
        for(actual in listOf("128k","320k","kbps:320","",null))assertFalse(AudioQuality.meetsDownloadFloor("flac",actual))
        assertTrue(AudioQuality.meetsDownloadFloor("flac","flac24bit"))
        assertFalse(AudioQuality.meetsDownloadFloor("hires","flac"))
        assertTrue(AudioQuality.meetsDownloadFloor("128k","192k"))
    }

    @Test fun isolatedFailureExpiresSoonerAndIsSharedUntilStable() {
        val shared=linkedMapOf<String,Long>()
        val a=QueueRecovery(shared){time}
        val b=QueueRecovery(shared){time}
        a.remember(slot,true,PlaybackFault.NETWORK)
        time+=29999
        assertTrue(b.known(slot.key))
        time++
        assertFalse(b.known(slot.key))
        b.remember(slot,true,PlaybackFault.STREAM)
        time+=119999
        assertTrue(a.known(slot.key))
        a.select(slot,QueueAction.RETRY)
        a.stable(slot)
        assertFalse(b.known(slot.key))
    }
    @Test fun qualityRunsAllPlatformsBeforeLowerTiers() {
        val target=StreamQuality.LOSSLESS
        assertEquals(listOf(target,StreamQuality.HIGH,StreamQuality.HIGHER,StreamQuality.STANDARD),
            ListeningGoal.QUALITY.passes(target))
        for(mode in listOf(ListeningGoal.SPEED,ListeningGoal.EXACT))
            assertEquals(listOf(target),mode.passes(target))
        assertEquals(listOf(StreamQuality.STANDARD),ListeningGoal.QUALITY.passes(StreamQuality.STANDARD))
        assertEquals(listOf(StreamQuality.HIGHER,StreamQuality.STANDARD),ListeningGoal.QUALITY.passes(StreamQuality.HIGHER))
    }
    @Test fun missingTierUsesDeclaredNeighborWithoutExceedingDataCeiling() {
        val standard=StreamQuality.STANDARD
        val higher=StreamQuality.HIGHER
        val high=StreamQuality.HIGH
        assertEquals(listOf(high),ListeningGoal.QUALITY.passes(standard,setOf(2)))
        assertEquals(listOf(standard),ListeningGoal.QUALITY.passes(standard,setOf(2),standard))
        assertEquals(listOf(high,standard),ListeningGoal.QUALITY.passes(higher,setOf(0,2)))
        assertEquals(listOf(standard),ListeningGoal.QUALITY.passes(higher,setOf(0,2),higher))
        assertEquals(listOf(higher),ListeningGoal.EXACT.passes(higher,setOf(0,2)))
    }
    @Test fun unverifiedRowsDoNotExtendFailureMemory() {
        val history=SkipHistory()
        val q=QueueRecovery(history.recent){time}
        val duplicate=slot.copy(index=7)
        val other=QueueSlot(9,"other")
        history.add(listOf(SkippedSong(slot,"song",PlaybackFault.NETWORK,1),
            SkippedSong(duplicate,"song",PlaybackFault.STREAM,1,false),
            SkippedSong(other,"offline",PlaybackFault.STREAM,1,false)),q,SkipOptions())
        assertEquals(3,history.entries.size)
        assertTrue(q.known(slot.key))
        assertFalse(q.known(other.key))
        time+=30000
        assertFalse(q.known(slot.key))
    }
}
