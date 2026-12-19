// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 酷我账号每日推荐（openapi recommend/daily/main）解析。响应结构取自官方 12.2.8 实网样例。 */
class KuwoDailyTest {
    private fun item(rid: String, name: String, artist: String, tpay: Int = 1) = JSONObject()
        .put("img", "http://img1.kuwo.cn/star/albumcover/500/s4s52/77/4054574879.jpg")
        .put("title", name).put("subtitle", artist).put("album", name).put("stype", "music")
        .put("data", JSONObject().put("rid", rid).put("name", name).put("artist", artist)
            .put("album", name).put("duration", "250").put("tpay", tpay)
            .put("img", "http://img1.kuwo.cn/star/albumcover/500/s4s52/77/4054574879.jpg"))

    private fun envelope(vararg rows: JSONObject) = JSONObject().put("child", JSONArray().put(
        JSONObject().put("type", "rcm_discover").put("child", JSONArray(rows.toList()))))

    @Test fun decodesOfficialShapeInOrder() {
        val songs = KuwoClient.decodeDaily(envelope(
            item("40495328", "喜欢", "阿肆"),
            item("123", "把回忆拼好给你", "cici_", tpay = 0),
        ))
        assertEquals(listOf(40495328L, 123L), songs.map { it.id })
        val first = songs.first()
        assertEquals("喜欢", first.title)
        assertEquals("阿肆", first.artist)
        assertEquals("喜欢", first.album)
        assertEquals(250_000L, first.duration)
        assertEquals(KW, first.provider)
        assertEquals("aura://catalog/kuwo/40495328", first.uri)
        assertTrue(first.artwork.startsWith("https://img1.kuwo.cn/"))
        assertTrue(first.vip)
        assertFalse(songs.last().vip)
    }

    @Test fun skipsRowsWithoutUsableIdentityAndDeduplicates() {
        val songs = KuwoClient.decodeDaily(envelope(
            JSONObject().put("title", "无 data").put("data", JSONObject().put("name", "缺 rid")),
            JSONObject().put("data", JSONObject().put("rid", "abc").put("name", "非数字")),
            JSONObject().put("title", "只有标题"),
            item("77", "劫", "王雨桐"),
            item("77", "劫", "王雨桐"),
        ))
        assertEquals(listOf(77L), songs.map { it.id })
        assertEquals("劫", songs.single().title)
    }

    @Test fun emptyForMissingOrUnknownEnvelope() {
        assertTrue(KuwoClient.decodeDaily(JSONObject()).isEmpty())
        assertTrue(KuwoClient.decodeDaily(JSONObject().put("code", 200).put("msg", "success")).isEmpty())
        assertTrue(KuwoClient.decodeDaily(JSONObject().put("child", JSONArray().put(JSONObject()))).isEmpty())
    }

    @Test fun fallsBackToTopLevelTitleAndSubtitle() {
        val row = JSONObject().put("title", "青衣").put("subtitle", "某歌手").put("img", "http://img2.kuwo.cn/x.jpg")
            .put("data", JSONObject().put("rid", "9001").put("duration", "0"))
        val song = KuwoClient.decodeDaily(envelope(row)).single()
        assertEquals("青衣", song.title)
        assertEquals("某歌手", song.artist)
        assertEquals(0L, song.duration)
        assertEquals("https://img2.kuwo.cn/x.jpg", song.artwork)
    }
}
