// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class RecordingSample63Test {
    private var now=1L
    private val health=SourceHealth { now }
    private val route=SourceHealth.Route("one","kw","flac")
    @Test fun shortClipCannotRepeatOnRotatingUrlButCanTryOtherTiersAndTracks() {
        health.address(route,"attempt1","12","recording")
        health.reject("attempt1",wrongVersion=true)
        assertTrue(health.recentlyInvalid(route,"recording"))
        assertFalse(health.recentlyInvalid(route,"other"))
        assertFalse(health.recentlyInvalid(route.copy(source="two"),"recording"))
        assertFalse(health.recentlyInvalid(route.copy(platform="tx"),"recording"))
        assertFalse(health.recentlyInvalid(route.copy(tier="320k"),"recording"))
        assertNull(health.blocked(route))
        now+=1000
        health.reject("attempt1")
        now+=61_000
        assertFalse(health.recentlyInvalid(route,"recording"))
        assertTrue(health.invalid("attempt1"))
        assertFalse(health.invalid("attempt2"))
    }
    @Test fun transientNetworkFailureAllowsUrlRefreshAndForgettingSourceClearsClipBlock() {
        health.address(route,"a",recordingKey="r")
        health.reject("a")
        assertFalse(health.recentlyInvalid(route,"r"))
        health.reject("a",invalidSample=true)
        assertTrue(health.recentlyInvalid(route,"r"))
        health.forget("one")
        assertFalse(health.recentlyInvalid(route,"r"))
    }
}
