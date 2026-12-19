// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RecordingIdentityTest {
    @Test fun bodianKeepsRecordingAndMilliseconds() {
        val row = JSONObject().put("id",9).put("musicId",132).put("name","Test").put("duration",180123)
        val song = BodianClient.song(row)!!
        assertEquals("aura://catalog/bodian/132",song.uri)
        assertEquals(180123L,song.duration)
        assertEquals(181500L,BodianClient.song(row.put("duration",181.5))!!.duration)
        assertEquals(182300L,BodianClient.song(row.put("durationMs",182300))!!.duration)
    }
    @Test fun bodianUsesCodecQualifiedRates() {
        assertEquals("flac" to "2000kflac",BodianClient.audioFormat("flac"))
        assertEquals("mp3" to "320kmp3",BodianClient.audioFormat("320"))
        assertEquals("mp3" to "128kmp3",BodianClient.audioFormat("128"))
    }
    @Test fun bodianRejectsPreviewAndWrongRecording() {
        val url="https://media.example.org/1.mp3"
        val data=JSONObject().put("audioHttpsUrl","null").put("audioUrl",url).put("musicId","1")
        assertEquals(url,BodianClient.audioLink(data,"1"))
        assertNull(BodianClient.audioLink(data,"2"))
        assertNull(BodianClient.audioLink(data.put("isTrial",true),"1"))
    }
    @Test fun sodaTrackIdWinsOverFeedId() {
        val song=CatalogClient.sodaSong(JSONObject().put("id","10000000000")
            .put("track_id","7117929159632881672").put("name","Test").put("duration_ms",183567))!!
        assertEquals("aura://catalog/qishui/7117929159632881672",song.uri)
        assertEquals(183567L,song.duration)
    }
    @Test fun sodaPlaylistMatchesFeedAndStopsAtRepeatedCursor() {
        val item=JSONObject().put("track",JSONObject().put("id","7117929159632881672").put("name","Test"))
        val page=JSONObject().put("media_resources",JSONArray().put(item).put(item))
            .put("has_more",true).put("next_cursor",40).put("total",203)
        val first=SodaClient.decodePlaylistDetail(JSONObject().put("data",page),20)
        assertEquals(1,first.items.size)
        assertEquals(203,first.total)
        assertTrue(first.hasMore)
        assertFalse(SodaClient.decodePlaylistDetail(page,40).hasMore)
    }
    @Test fun sodaNeverAcceptsContradictoryTrialFlag() {
        val row=JSONObject().put("url","https://media.example.org/file").put("status_code",0)
            .put("hasCopyright",true).put("encrypt",false).put("group_playable_level","free")
            .put("duration",180).put("previewStart",0).put("previewEnd",180).put("is_trial",true)
        assertNull(CatalogClient.publicAudio(row))
    }
}
