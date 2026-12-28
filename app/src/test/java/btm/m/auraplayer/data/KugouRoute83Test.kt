package btm.m.auraplayer.data

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class KugouRoute83Test {
    @Test fun conceptWinsWithoutOpeningRegularAccount() {
        assertEquals("concept", kugouAudioRoute(KG_APP, true, { "concept" }, { error("unexpected") }))
    }
    @Test fun missingRejectedOrUnavailableFallsBackOnce() {
        for (case in 0..2) {
            val calls = mutableListOf<String>()
            val result = kugouAudioRoute(KG_APP, true, {
                calls += KG
                when (case) { 0 -> null; 1 -> ""; else -> throw IOException() }
            }, { calls += KG_APP; "regular" })
            assertEquals("regular", result)
            assertEquals(listOf(KG, KG_APP), calls)
        }
    }
    @Test fun disabledConceptIsNeverRead() {
        var opened = false
        assertNull(kugouAudioRoute(KG_APP, false, { opened = true; null }, { null }))
        assertFalse(opened)
    }
    @Test fun conceptNeverUsesRegularAccount() {
        assertNull(kugouAudioRoute(KG, true, { null }, { error("unexpected") }))
    }
    @Test(expected=CancellationException::class) fun cancellationStopsFallback() {
        kugouAudioRoute(KG_APP, true, { throw CancellationException() }, { error("unexpected") })
    }
}
