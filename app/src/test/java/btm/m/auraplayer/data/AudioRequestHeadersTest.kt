package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class AudioRequestHeadersTest {
    @Test fun sameUrlIndependentSourcesRemainIsolated() {
        val a = mutableMapOf("X-Probe" to "alpha")
        val first = Song(4, "A", "B", "C", uri = "https://example.invalid/shared",
            provider = "script:a", audioRequest = AudioRequestHeaders(a))
        a["X-Probe"] = "beta"
        val second = first.copy(provider = "script:b", audioRequest = AudioRequestHeaders(a))
        val third = first.copy(provider = "script:c", audioRequest = null)
        val batch = listOf(first, second, third)
        assertEquals(listOf("alpha", "beta", null), batch.map { it.audioRequest?.values?.get("X-Probe") })
        val routes = PlaybackHeaderBindings()
        batch.forEachIndexed { i, s -> routes.bind("r$i", s.audioRequest) }
        for (i in listOf(1, 0, 2, 1)) assertEquals(batch[i].audioRequest?.values.orEmpty(), routes.get("r$i"))
        assertTrue(routes.get(first.uri).isEmpty())
        assertFalse(first.toString().contains("alpha"))
        assertFalse(second.toString().contains("beta"))
        assertTrue(java.lang.reflect.Modifier.isTransient(Song::class.java.getDeclaredField("audioRequest").modifiers))
    }

    @Test fun lookupInvalidationDoesNotStripHeadersFromLiveMedia() {
        val hit = Song(1L,"a","b","c",uri="fixture",audioRequest=AudioRequestHeaders(mapOf("X-Probe" to "active")))
        try {
            FusionScript.bindHeaders("test-active", hit)
            FusionScript.clearRoutes()
            assertEquals("active", FusionScript.headersForRoute("test-active")["X-Probe"])
            assertTrue(FusionScript.headersForRoute("test-other").isEmpty())
        } finally { FusionScript.releasePlaybackHeaders() }
        assertTrue(FusionScript.headersForRoute("test-active").isEmpty())
    }

    @Test fun boundedBindingsKeepActiveSeeksAndDropOnlyTheOldest() {
        val routes = PlaybackHeaderBindings(3)
        for (i in 1..3) routes.bind(i.toString(), AudioRequestHeaders(mapOf("X-P" to i.toString())))
        for (i in 4..540) {
            assertEquals("1", routes.get("1")["X-P"])
            routes.bind(i.toString(), AudioRequestHeaders(mapOf("X-P" to i.toString())))
        }
        assertTrue(routes.get("538").isEmpty())
        assertEquals("539", routes.get("539")["X-P"])
        assertEquals("540", routes.get("540")["X-P"])
        routes.bind("1", null)
        assertTrue(routes.get("1").isEmpty())
        routes.clear()
        assertTrue(routes.get("539").isEmpty())
    }
}
