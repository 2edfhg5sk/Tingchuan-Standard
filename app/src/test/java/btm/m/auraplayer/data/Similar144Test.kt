// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 波点相似歌曲（/rec/music/ip/relation）解析。只读响应结构，不发起网络请求。 */
class Similar144Test {
    private fun track(id: Long, name: String = "曲目$id") = JSONObject()
        .put("id", id).put("name", name).put("artist", "歌手$id").put("duration", 200)

    private fun page(vararg rows: JSONObject, hasNext: Boolean) = JSONObject()
        .put("list", JSONArray(rows.toList())).put("hasNextPage", hasNext)

    @Test fun keepsServerOrderAndDropsDuplicates() {
        val result = BodianClient.decodeSimilar(page(track(11), track(12), track(11), track(13), hasNext = true), 1)
        assertEquals(listOf(11L, 12L, 13L), result.items.map { it.id })
        assertEquals(BD, result.items.first().provider)
        assertTrue(result.items.all { it.uri == "aura://catalog/bodian/11" || it.uri.startsWith("aura://catalog/bodian/") })
        assertTrue(result.hasMore)
        assertEquals(1, result.nextOffset)
    }

    @Test fun malformedRowsAreSkippedButValidOnesKept() {
        val bad = JSONObject().put("name", "缺少标识")
        val noName = JSONObject().put("id", 99)
        val result = BodianClient.decodeSimilar(page(bad, noName, track(21), hasNext = true), 2)
        assertEquals(listOf(21L), result.items.map { it.id })
    }

    @Test fun hasNextPageWithoutPlayableRowsStops() {
        val result = BodianClient.decodeSimilar(page(JSONObject().put("name", "无效"), hasNext = true), 3)
        assertTrue(result.items.isEmpty())
        assertFalse(result.hasMore)
    }

    @Test fun missingListIsAnEmptyFinalPage() {
        val result = BodianClient.decodeSimilar(JSONObject(), 1)
        assertTrue(result.items.isEmpty())
        assertFalse(result.hasMore)
        assertNull(result.total)
    }

    @Test fun similarPageRequiresBodianOwnerAndNumericSeed() {
        val ok = PlatformPage.Similar(BD, "1001", "188215744", 7)
        assertTrue(ok.accepts(MemberProfile("1001", "用户", null)))
        assertFalse(ok.accepts(MemberProfile("1002", "其他", null)))
        assertFalse(ok.accepts(null))
        assertThrows(IllegalArgumentException::class.java) { PlatformPage.Similar(KG, "1001", "188215744") }
        assertThrows(IllegalArgumentException::class.java) { PlatformPage.Similar(BD, "1001", "abc") }
        assertThrows(IllegalArgumentException::class.java) { PlatformPage.Similar(BD, " ", "188215744") }
    }
}
