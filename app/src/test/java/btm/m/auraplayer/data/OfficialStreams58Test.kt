package btm.m.auraplayer.data
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
class OfficialStreams58Test {
    @Test fun keepCloserDecodedTierWhenExactIsAbsent() {
        val target=btm.m.auraplayer.playback.StreamQuality.HIGH
        assertTrue(ManualQuality.keepOfficialCandidate(0,1,target))
        assertTrue(ManualQuality.keepOfficialCandidate(null,2,target))
        assertFalse(ManualQuality.keepOfficialCandidate(1,0,target))
        assertFalse(ManualQuality.keepOfficialCandidate(0,null,target))
    }
    @Test fun qqPublicAlternativeMustBeTheSameRecording() {
        val a=Song(12,"Song","Artist","Album",duration=180000L,uri="aura://qqmusic/abc",provider="qq",cloud=true)
        val b=a.copy(uri="aura://catalog/kuwo/12",provider=KW)
        assertEquals(b,SourceRoute.freePlaybackRecording(a,listOf(b)))
        assertNull(SourceRoute.freePlaybackRecording(a,listOf(b.copy(album="Other"))))
        assertNull(SourceRoute.freePlaybackRecording(a,listOf(b.copy(vip=true))))
    }

    @Test fun qqSelectsFullMatchingRow() {
        val data=JSONObject("""{"sip":["","https://cdn.example.org/"],"midurlinfo":[{"songmid":"other","purl":"wrong.mp3"},{"purl":"L400preview.mp3"},{"purl":"full.mp3"}]}""")
        assertEquals("https://cdn.example.org/full.mp3",OfficialStreams.qq(data,"track"))
        assertNull(OfficialStreams.qq(data.put("isTrial",true),"track"))
    }
    @Test fun nestedBackupAndRecordingIdentity() {
        val data=JSONObject("""{"data":{"url":["","invalid"],"backup_url":[{"url":"//cdn.example.org/full.mp3"}],"hash":"ABC"}}""")
        assertEquals("https://cdn.example.org/full.mp3",OfficialStreams.kugou(data,"abc"))
        assertNull(OfficialStreams.kugou(data,"def"))
        assertNull(OfficialStreams.kugou(data.put("preview",1),"abc"))
    }
    @Test fun bodianNestedMedia() {
        val data=JSONObject("""{"audioInfo":{"music_id":"4","audio_https_url":"https://cdn.example.org/a"}}""")
        assertEquals("https://cdn.example.org/a",BodianClient.audioLink(data,"4"))
        assertNull(BodianClient.audioLink(data,"3"))
    }
    @Test fun publicSearchHandlesGroupedAndFlatRows() {
        val data=JSONObject("""{"data":{"result_groups":[{"data":[{"entity":{"track":{"id":"1234567890123","name":"A","artists":[]}}}]}],"tracks":[{"trackId":"1234567890124","title":"B"}]}}""")
        assertEquals(2,WorkshopClient.searchTracks(data).size)
        assertTrue(WorkshopClient.searchTracks(data.put("status_code",1)).isEmpty())
    }
}
