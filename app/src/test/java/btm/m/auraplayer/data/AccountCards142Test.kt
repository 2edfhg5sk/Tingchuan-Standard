// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AccountCards142Test {
    private fun card(name: String, count: Int, label: String = "") = JSONObject().put("title", name)
        .put("passRecName", label).put("songs", JSONArray().apply {
            repeat(count) { i -> put(JSONObject().put("id", i + 1).put("name", "曲目 $i").put("duration", 233)) }
        })
    private fun shelf(vararg cards: JSONObject) = JSONObject().put("songList", JSONArray(cards.toList()))

    @Test fun noPartialDailyEvenIfTheWireContainsThirtyRows() {
        val small = card("潮趣日推", 3)
        val duplicate = card("潮趣日推", 30).apply { getJSONArray("songs").getJSONObject(29).put("id", 1) }
        for (item in listOf(small, duplicate)) {
            val daily = BodianClient.decodeGroups(shelf(item)).single()
            assertTrue(daily.daily)
            assertTrue(daily.inlineDaily().isEmpty())
        }
    }
    @Test fun fullInlineDailyPreservesServerOrderOnly() {
        val rows = BodianClient.decodeGroups(shelf(card("潮趣日推", 32), card("新歌大赏", 30)))
        assertEquals((1L..30L).toList(), rows.first().inlineDaily().map { it.id })
        assertTrue(rows.last().inlineDaily().isEmpty())
    }
    @Test fun themeAndDailySlotsNeverCollide() {
        val theme = BodianClient.decodeGroups(shelf(card("主题", 3, "from-service")), 12).single()
        val daily = BodianClient.decodeGroups(shelf(card("潮趣日推", 3))).single()
        assertEquals(0, theme.index); assertEquals(0, daily.index)
        assertNotEquals(theme.slot, daily.slot); assertEquals("from-service", theme.recName)
        assertNotEquals(PlatformPage.Feed(BD, "u", theme), PlatformPage.Feed(BD, "u"))
    }
    @Test fun cannotSubstituteAnUnnamedThemeOrAnotherDaily() {
        val rows = BodianClient.decodeGroups(shelf(card("缺参数", 3), card("潮趣日推", 30, "wrong"), card("主题", 3, "raw")), 12)
        assertEquals(2, rows.single().index)
        assertTrue(BodianClient.decodeGroupDetail(rows.single(), JSONObject().put("title", "其他").put("musicList", card("x",30).getJSONArray("songs"))).isEmpty())
    }
    @Test fun stationsAreSeparateAndAccountBound() {
        val encounter = PlatformPage.Feed(BD, "u", station = BodianStation.ENCOUNTER, loginEpoch = 2)
        val favorites = encounter.copy(station = BodianStation.FAVORITE)
        assertNotEquals(encounter, favorites); assertNotEquals(favorites, favorites.copy(loginEpoch = 3))
        assertTrue(runCatching { favorites.copy(provider = KG) }.isFailure)
        assertTrue(runCatching { favorites.copy(group = BodianGroup(0, "x", "y", "")) }.isFailure)
        assertFalse(favorites.accepts(MemberProfile("other", "a", null)))
    }
    @Test fun onlySendThemeKeyWhenUpstreamProvidesIt() {
        val day = BodianGroup(0, "潮趣日推", "", "")
        assertEquals(listOf("index" to "0"), RecommendationRequest.groupDetail(day))
        val theme = day.copy(index = 2, title = "流行", module = 12, recName = "from-server")
        assertEquals(listOf("index" to "2", "passRecName" to "from-server"), RecommendationRequest.groupDetail(theme))
        assertTrue(runCatching { RecommendationRequest.groupDetail(theme.copy(recName = "")) }.isFailure)
    }
}
