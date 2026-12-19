package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test
class ProbeRetry257Test {
    @Test fun missingRecordingCanRetry() {
        assertTrue(TrackProbe(ProbeState.FAILED,"missing",retryMatch=true).canTryOtherCatalog())
        assertTrue(TrackProbe(ProbeState.UNSUPPORTED,"unsupported").canTryOtherCatalog())
    }
    @Test fun neverRetryOtherErrorsOrSuccesses() {
        for (s in listOf(ProbeState.SKIPPED,ProbeState.PASSED,ProbeState.ALTERNATIVE))
            assertFalse(TrackProbe(s,"x",retryMatch=true).canTryOtherCatalog())
        assertFalse(TrackProbe(ProbeState.FAILED,"HTTP 403").canTryOtherCatalog())
    }
}
