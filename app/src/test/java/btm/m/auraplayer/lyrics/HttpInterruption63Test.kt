package btm.m.auraplayer.lyrics

import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import org.junit.Assert.*
import org.junit.Test

class HttpInterruption63Test {
    @Test fun interruptionAndTimeoutAreDifferent() {
        assertTrue(Http.interrupted(InterruptedIOException("thread interrupted")))
        assertTrue(Http.interrupted(InterruptedException()))
        assertFalse(Http.interrupted(SocketTimeoutException("timeout")))
        assertFalse(Http.interrupted(InterruptedIOException("no response")))
    }
}
