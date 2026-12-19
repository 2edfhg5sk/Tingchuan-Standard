package btm.m.auraplayer.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class CatalogRouteTest {
    private val url = "https://a.kuwo.cn/track.mp3"
    @Test fun missingTierFallsInOrderUntilValidStream() {
        val calls = mutableListOf<String>()
        val link = BodianClient.resolveTier("7", "flac") { _,br ->
            calls += br
            JSONObject().put("musicId",7).apply { if (br == "128kmp3") put("audioHttpsUrl", url) }
        }
        assertEquals(listOf("2000kflac","320kmp3","128kmp3"),calls)
        assertEquals(url,link)
    }
    @Test fun successfulAndStandardResponsesNeverRepeat() {
        for (tier in listOf("flac","320","128")) {
            var n = 0
            BodianClient.resolveTier("7", tier) { _,_ ->
                n++
                JSONObject().apply { if (tier != "128") put("audioHttpsUrl", url) }
            }
            assertEquals(1,n)
        }
    }
    @Test fun doNotTryAfterDenialPreviewWrongIdOrUnsafeLink() {
        for (r in listOf(JSONObject().put("preview",true),JSONObject().put("error_code",20018),
            JSONObject().put("music_id",8),JSONObject().put("audioUrl","file:///tmp/no"))) {
            var n = 0
            assertNull(BodianClient.resolveTier("7","flac") { _,_ -> n++; r })
            assertEquals(1,n)
        }
    }
    @Test fun ioIsNotAnEmptyStream() {
        var n = 0
        val error = runCatching { BodianClient.resolveTier("7","320") { _,_ -> n++; throw IOException() } }.exceptionOrNull()
        assertTrue(error is IOException)
        assertNull(error?.catalogFailure())
        assertEquals(1,n)
    }
    @Test fun retainDeniedReasonAcrossLoaderWrapping() {
        val error = IOException(IOException(CatalogNoStream(true)))
        assertTrue(error.catalogFailure()?.denied == true)
        assertFalse(CatalogNoStream().catalogFailure()!!.denied)
    }
    @Test fun incompleteMembershipFlagsAreNotAvailabilitySignals() {
        for (id in listOf(BD, QS)) for (member in listOf(true,false)) for (vip in listOf(true,false)) {
            assertTrue(needsCatalogAlternative(vip,member,true,false,id))
            assertTrue(needsCatalogAlternative(vip,member,false,true,id))
            assertFalse(needsCatalogAlternative(vip,member,false,false,id))
        }
        for (id in listOf(KG, KW)) assertFalse(needsCatalogAlternative(false,false,true,false,id))
    }
}
