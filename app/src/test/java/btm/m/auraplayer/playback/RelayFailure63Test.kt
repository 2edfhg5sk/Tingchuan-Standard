@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSourceException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.SocketException
import org.junit.Test
import org.junit.Assert.*

class RelayFailure63Test {
    @Test fun aRangeRequestIsNotEvidenceThatTheOffsetIsInvalid() {
        assertEquals(RelayFailure.SOURCE,RelayFailure.classify(IOException(),true))
        assertEquals(RelayFailure.SOURCE,RelayFailure.classify(SocketException(),true))
        assertEquals(RelayFailure.TIMEOUT,RelayFailure.classify(IOException(SocketTimeoutException()),true))
        assertEquals(RelayFailure.TIMEOUT,RelayFailure.classify(SocketTimeoutException(),false))
        val timeout=DataSourceException(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
        assertEquals(RelayFailure.TIMEOUT,RelayFailure.classify(timeout,true))
    }
    @Test fun explicitMediaPositionErrorIsMappedTo416OnlyForRangeRequests() {
        val error=IOException(DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE))
        assertEquals(RelayFailure.RANGE,RelayFailure.classify(error,true))
        assertEquals(RelayFailure.SOURCE,RelayFailure.classify(error,false))
        assertTrue(RelayFailure.RANGE.http.startsWith("416 "))
        assertTrue(RelayFailure.SOURCE.http.startsWith("502 "))
    }
    @Test fun browserAndRendererUseDifferentDiagnostics() {
        assertEquals("CAST_ERROR",RelayMode.WEB.failureEvent)
        assertEquals("DLNA_ERROR",RelayMode.DLNA.failureEvent)
        assertEquals("CAST_ERROR",RelayMode.LYRICS.failureEvent)
        assertEquals(3,RelayMode.entries.map { it.label }.distinct().size)
    }
}
