package btm.m.auraplayer.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KuwoGuessTest {
    @Test fun decodesTabTopRowsAndKeepsOnlyCompleteTracks() {
        val json = JSONObject("""{"code":200,"msg":"success","data":{"list":[
            {"rid":"57565305","name":"Where memory had stopped","artist":"Youth Romance","album":"记忆停留","duration":"243","img":"http://img2.kuwo.cn/star/albumcover/500/a.jpg","tpay":1,"fpay":0,"traceid":"rcm_feeds_music_20261216_558"},
            {"rid":"","name":"无效行","artist":"x","duration":"10"},
            {"rid":"57565306","name":"来与不来我都在等你","artist":"孟小笛","album":"单曲","duration":"214","img":"","tpay":0,"fpay":0}
        ]}}""")
        val page = KuwoClient.decodeTabTop(json, 0, 30)
        assertEquals(2, page.items.size)
        assertEquals(57565305L, page.items[0].id)
        assertEquals("Where memory had stopped", page.items[0].title)
        assertEquals("Youth Romance", page.items[0].artist)
        assertEquals(243000L, page.items[0].duration)
        assertTrue(page.items[0].artwork.startsWith("https://"))
        assertTrue(page.items[0].vip)
        assertTrue(page.items[0].uri == "aura://catalog/kuwo/57565305")
        assertEquals("kuwo-cover://57565306", page.items[1].artwork)
        assertFalse(page.items[1].vip)
        assertFalse(page.hasMore)
        assertEquals(30, page.nextOffset)
    }

    @Test fun tabTopMarksMoreWhenFullPageAndHandlesMissingList() {
        val rows = StringBuilder()
        for (i in 0 until 30) {
            if (i > 0) rows.append(',')
            rows.append("""{"rid":"${57570000 + i}","name":"歌曲$i","artist":"歌手","duration":200,"img":""}""")
        }
        val page = KuwoClient.decodeTabTop(JSONObject("""{"data":{"list":[$rows]}}"""), 0, 30)
        assertEquals(30, page.items.size)
        assertTrue(page.hasMore)
        val empty = KuwoClient.decodeTabTop(JSONObject("""{"data":{}}"""), 30, 30)
        assertTrue(empty.items.isEmpty())
        assertFalse(empty.hasMore)
        assertEquals(30, empty.nextOffset)
    }
}
