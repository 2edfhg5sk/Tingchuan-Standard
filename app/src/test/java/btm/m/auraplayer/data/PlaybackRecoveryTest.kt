package btm.m.auraplayer.data

import androidx.media3.common.PlaybackException as E
import androidx.media3.common.util.StuckPlayerException as Stuck
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class PlaybackRecoveryTest {
    @Test fun onlineSecondFailureFallsThroughToAnotherPlatform() {
        val retry=ConnectionRetry()
        val fault=PlaybackFault.NETWORK
        assertTrue(retry.take(fault,true,true,true))
        assertFalse(retry.take(fault,true,true,true))
        assertTrue(shouldMatchPlayback(fault,false,true,true,true,true,0))
        assertTrue(fault.canChangeTransport(false))
        retry.reset()
        assertTrue(retry.take(fault,true,true,true))
        assertTrue(shouldMatchPlayback(PlaybackFault.STREAM,false,true,true,true,true,0))
    }
    @Test fun noAutomaticRecoveryAfterPauseOptOutOrExhaustion() {
        for (mask in 0..15) for (count in 0..3)
            assertEquals(mask==15 && count<3,shouldMatchPlayback(PlaybackFault.NETWORK,false,
                mask and 1!=0,mask and 2!=0,mask and 4!=0,mask and 8!=0,count))
    }
    @Test fun preserveLocalOutputAndPermissionErrors() {
        for (f in PlaybackFault.values()) assertEquals(f.canMatch || f==PlaybackFault.NETWORK,
            shouldMatchPlayback(f,false,true,true,true,true,1))
        assertTrue(shouldMatchPlayback(PlaybackFault.PLAYER,true,true,true,true,true,0))
    }

    private fun fault(code: Int, stuck: Int? = null, cloud: Boolean = true, offline: Boolean = false) =
        playbackFault(code, stuck, cloud, offline)

    @Test fun audioOutputFailuresNeverSwitchSource() {
        listOf(E.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, E.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
            E.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED, E.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED).forEach {
            assertEquals(PlaybackFault.OUTPUT, fault(it))
            assertFalse(fault(it).canMatch)
        }
    }
    @Test fun distinguishStalledPlaybackFromBuffering() {
        assertEquals(PlaybackFault.STALLED, fault(E.ERROR_CODE_TIMEOUT, Stuck.STUCK_PLAYING_NO_PROGRESS))
        assertEquals(PlaybackFault.STALLED, fault(E.ERROR_CODE_TIMEOUT, Stuck.STUCK_PLAYING_NOT_ENDING))
        assertEquals(PlaybackFault.TIMEOUT, fault(E.ERROR_CODE_TIMEOUT, Stuck.STUCK_BUFFERING_NO_PROGRESS))
        assertEquals(PlaybackFault.TIMEOUT, fault(E.ERROR_CODE_TIMEOUT, Stuck.STUCK_SUPPRESSED))
        assertEquals(PlaybackFault.TIMEOUT, fault(E.ERROR_CODE_TIMEOUT))
    }
    @Test fun lostNetworkNeverMarksSourceBad() {
        assertEquals(PlaybackFault.NETWORK, fault(E.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertEquals(PlaybackFault.NETWORK, fault(E.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertEquals(PlaybackFault.NETWORK, fault(E.ERROR_CODE_IO_UNSPECIFIED, offline = true))
        assertFalse(PlaybackFault.NETWORK.canMatch)
    }
    @Test fun localPermissionAndMissingFilesAreActionable() {
        assertEquals(PlaybackFault.LOCAL, fault(E.ERROR_CODE_IO_NO_PERMISSION, cloud = false))
        assertEquals(PlaybackFault.LOCAL, fault(E.ERROR_CODE_IO_FILE_NOT_FOUND, cloud = false))
    }
    @Test fun authAndDeviceErrorsDoNotRetryExternalSources() {
        listOf(E.ERROR_CODE_AUTHENTICATION_EXPIRED, E.ERROR_CODE_PREMIUM_ACCOUNT_REQUIRED,
            E.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED, E.ERROR_CODE_DRM_CONTENT_ERROR,
            E.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED).forEach { assertEquals(PlaybackFault.PERMISSION, fault(it)) }
        assertFalse(PlaybackFault.PERMISSION.canMatch)
        assertFalse(fault(E.ERROR_CODE_DECODER_INIT_FAILED).canMatch)
        assertFalse(fault(E.ERROR_CODE_DECODING_RESOURCES_RECLAIMED).canMatch)
        assertFalse(fault(E.ERROR_CODE_REMOTE_ERROR).canMatch)
    }
    @Test fun rejectedStreamAndBrokenFilesCanUseAlternateRecording() {
        assertTrue(fault(E.ERROR_CODE_IO_BAD_HTTP_STATUS).canMatch)
        assertTrue(fault(E.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE).canMatch)
        assertTrue(fault(E.ERROR_CODE_PARSING_CONTAINER_MALFORMED).canMatch)
        assertTrue(fault(E.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED).canMatch)
    }
    @Test fun lateRecoveryCannotReplaceDuplicatesOrNewerFailures() {
        val old = PlaybackIssue("key", 2, 103, PlaybackFault.STREAM)
        assertTrue(old.matches("key", 2, 103))
        assertFalse(old.matches("key", 3, 103))
        assertFalse(old.matches("key", 2, 105))
        assertFalse(old.matches("key", 2, null))
        assertFalse(old.matches("other", 2, 103))
    }
    @Test fun twoActiveTransfersAndQueuedCancellation() = runBlocking {
        val slots = AudioTransferSlots()
        val gate = CompletableDeferred<Unit>()
        val entered = mutableListOf<Int>()
        val jobs = (1..5).map { id -> launch(start = CoroutineStart.UNDISPATCHED) {
            slots.run { entered.add(id); gate.await() }
        } }
        assertEquals(listOf(1, 2), entered)
        jobs[2].cancelAndJoin()
        jobs.first().cancelAndJoin()
        yield()
        assertEquals(listOf(1, 2, 4), entered)
        gate.complete(Unit)
        jobs.joinAll()
        assertEquals(listOf(1, 2, 4, 5), entered)
    }
    @Test fun failedTransferReleasesSlot() = runBlocking {
        val slots = AudioTransferSlots(1)
        assertTrue(runCatching { slots.run<Unit> { error("test") } }.isFailure)
        assertEquals(5, withTimeout(1000) { slots.run { 5 } })
    }
}
