package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class PlaybackHints77Test {
    private val issue = PlaybackIssue("song", 4, 301L, PlaybackFault.LENGTH)

    @Test fun enabledCanOfferRetryForEveryFailure() {
        PlaybackFault.entries.forEach { fault ->
            val failure = issue.copy(fault = fault)
            assertSame(failure, PlaybackFailureState(failure, true).prompt)
        }
    }

    @Test fun mutedFailureStillBelongsToTheRightQueueSlot() {
        val state = PlaybackFailureState(issue, false)
        assertNull(state.prompt)
        assertTrue(state.issue!!.matches("song", 4, 301L))
        assertFalse(state.issue.matches("song", 5, 301L))
    }

    @Test fun mutingAnActiveDialogKeepsTheReasonForManualRetry() {
        val state = PlaybackFailureState(issue, true).silence()
        assertNull(state.prompt)
        assertEquals(PlaybackFault.LENGTH, state.issue?.fault)
    }

    @Test fun noDialogWithoutAFailure() {
        assertNull(PlaybackFailureState(null, true).prompt)
        assertNull(PlaybackFailureState().issue)
    }
}
