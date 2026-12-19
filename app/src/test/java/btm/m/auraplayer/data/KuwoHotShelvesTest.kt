// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class KuwoHotShelvesTest {
    private fun item(id: Int) = JSONObject().put("id", "$id").put("name", "歌单$id").put("total", "21")
        .put("img", "http://img1.kuwo.cn/star/userpl2015/cover.jpg")
    private fun data(vararg objects: JSONObject) = JSONObject().put("data", JSONArray(objects.toList()))

    @Test fun ignoresBadRowsWithoutSwitchingToKeywordSearch() {
        val result = KuwoClient.decodeHotShelves(data(item(0), item(1), item(1), item(2).put("name", ""), item(3)), 0)
        assertEquals(listOf("1", "3"), result.items.map { it.id })
        assertTrue(result.items.all { it.editorial && it.count == 21 && it.cover.startsWith("https://") })
        assertFalse(result.hasMore)
    }
    @Test fun rawPageIndexAdvancesEvenWhenSomeRowsAreMissing() {
        val partial = data(item(1)).put("total", "61")
        val second = KuwoClient.decodeHotShelves(partial, 1)
        assertEquals(2, second.nextOffset); assertTrue(second.hasMore)
        assertFalse(KuwoClient.decodeHotShelves(partial, 2).hasMore)
        assertFalse(KuwoClient.decodeHotShelves(data().put("total", 61), 0).hasMore)
    }
    @Test fun missingTotalUsesWireLengthAndAlternativeCount() {
        val batch = data(*(1..30).map { item(it).put("total", 0).put("songnum", "17") }.toTypedArray())
        val page = KuwoClient.decodeHotShelves(batch, 0)
        assertTrue(page.hasMore); assertEquals(17, page.items.first().count)
        assertTrue(runCatching { KuwoClient.decodeHotShelves(batch, -1) }.isFailure)
    }
    @Test fun songCoverDoesNotReplaceACuratedPlaylistImage() {
        val row = CatalogShelf("17", "频道", "https://img1.kuwo.cn/a.jpg", editorial = true)
        val playlist = PlatformPage.Discover(KW, row, false)
        assertTrue(playlist.keepPlaylistCover(row.cover))
        assertFalse(playlist.keepPlaylistCover(""))
        assertFalse(playlist.copy(chart = true).keepPlaylistCover(row.cover))
        assertTrue(PlatformPage.Discover(BD, row.copy(editorial = false), false).keepPlaylistCover(row.cover))
        assertTrue(PlatformPage.Library(KW, "owner", "playlist").keepPlaylistCover(row.cover))
        assertFalse(PlatformPage.Feed(KG, "owner").keepPlaylistCover(row.cover))
        assertTrue(PlatformPage.Shelf(ConceptCollection("1", "x", row.cover, ConceptShelf.PLAYLIST)).keepPlaylistCover(row.cover))
    }
}
