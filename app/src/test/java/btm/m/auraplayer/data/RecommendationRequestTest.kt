// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RecommendationRequestTest {
    @Test fun conceptDistinguishesEntryAndContinuation() {
        assertEquals("android", RecommendationRequest.conceptDay["platform"])
        assertEquals("login", RecommendationRequest.conceptRadio(1)["action"])
        for (n in listOf(2, 3, 9)) assertEquals("play", RecommendationRequest.conceptRadio(n)["action"])
        assertTrue(runCatching { RecommendationRequest.conceptRadio(0) }.isFailure)
    }
    @Test fun bodianScrollIsNotSearchPagination() {
        val first = RecommendationRequest.bodianScroll(1, 10001).toMap()
        val second = RecommendationRequest.bodianScroll(2, 10001).toMap()
        assertEquals(9, first.size)
        assertEquals("1", first["scrollNum"]); assertEquals("20", first["totalNum"])
        assertEquals("10001", first["lastColdStartTime"]); assertEquals("normal", first["recoMode"])
        assertFalse(first.keys.any { it in setOf("pn", "rn", "select_card") })
        assertEquals(first + ("scrollNum" to "2"), second)
        assertTrue(runCatching { RecommendationRequest.bodianScroll(0, 1) }.isFailure)
    }
    @Test fun moduleDiscoveryKeepsOrderWithoutPromotingAdsOrDuplicateModules() {
        val rows = JSONArray().put(JSONObject().put("id", 12)).put(JSONObject().put("id", 0))
            .put(JSONObject().put("moduleId", 1)).put(JSONObject().put("id", 12))
            .put(JSONObject().put("moduleId", 10)).put(JSONObject().put("type", 3))
        assertEquals(listOf(12, 1, 10), RecommendationRequest.modules(JSONObject().put("moduleList", rows)))
        assertTrue(RecommendationRequest.modules(JSONObject()).isEmpty())
    }
}
