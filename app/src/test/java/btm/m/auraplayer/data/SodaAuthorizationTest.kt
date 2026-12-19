package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class SodaAuthorizationTest {
    @Test fun requiresClientRegistrationAndPartner() {
        assertEquals(SodaAccess.UNCONFIGURED, sodaAccess(true, false, false))
        assertEquals(SodaAccess.MUSIC_UNAVAILABLE, sodaAccess(true, true, false))
        assertEquals(SodaAccess.MISSING_CLIENT, sodaAccess(false, true, true))
        assertEquals(SodaAccess.READY, sodaAccess(true, true, true))
    }
    @Test fun websiteIsNotLogin() {
        assertNull(musicWebSession(QS, "sessionid=fixture"))
        assertTrue(authClients("https://www.qishui.com/", "aweme://login?state=demo", false, true).isEmpty())
    }
    @Test fun callbackMustMatchAndBeSingleUse() {
        val attempt = SodaAttempt { 10L }
        val state = attempt.start()
        assertFalse(attempt.consume(null))
        assertFalse(attempt.consume("wrong"))
        assertTrue(attempt.consume(state))
        assertFalse(attempt.consume(state))
    }
    @Test fun expiryReplacementAndCancellation() {
        var now = 0L
        val attempt = SodaAttempt { now }
        val old = attempt.start()
        val next = attempt.start()
        assertFalse(attempt.consume(old))
        now += 180001L
        assertFalse(attempt.consume(next))
        val cancelled = attempt.start()
        attempt.cancel()
        assertFalse(attempt.consume(cancelled))
    }
}
