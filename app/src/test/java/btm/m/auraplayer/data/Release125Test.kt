package btm.m.auraplayer.data
import btm.m.auraplayer.ui.songColumn
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
class Release125Test {
    @Test fun resumeEdges() {
        assertEquals(0L,resumePoint(4999,60000))
        assertEquals(5000L,resumePoint(5000,60000))
        assertEquals(51999L,resumePoint(51999,60000))
        assertEquals(0L,resumePoint(52000,60000))
        assertEquals(0L,resumePoint(11000,0))
    }
    @Test fun verticalOrder() {
        for(n in 0..51) assertEquals((0 until n).toList(),(0 until (n+4)/5).flatMap { songColumn(it,n).toList() })
        assertEquals(listOf(5,6,7,8,9),songColumn(1,12).toList())
    }
    @Test fun declaredVsDownload() {
        val info=FusionScript.parseLevels(JSONObject("""{"tx":{"play":["flac","128k","bogus"],"save":["128k","320k"]},"kg":{"play":["320k"]},"unknown":{}}"""))
        assertEquals(2,info.size);assertEquals(listOf("128k"),info["tx"]!!.save);assertNull(info["kg"]!!.save)
    }
    @Test fun restrictRedirect() {
        val req=okhttp3.Request.Builder().url("https://example.org/a").header("Range","bytes=50-").header("Cookie","dummy").build()
        val next=FusionScript.audioRequest(req,"https://cdn.example.net/b")
        assertNull(next.header("Cookie"));assertEquals("bytes=50-",next.header("Range"))
        val local=FusionScript.audioRequest(req,"https://127.0.0.1/a")
        assertNull(local.header("Cookie"))
        assertEquals("bytes=50-",local.header("Range"))
        listOf("http://example.org/","https://user@example.org").forEach {
            assertTrue(runCatching { FusionScript.audioRequest(req,it) }.isFailure)
        }
        assertEquals("https://example.org:8443/", FusionScript.audioRequest(req,"https://example.org:8443").url.toString())
    }
    @Test fun validateStreamInfo() {
        val bytes=ByteArray(42);"fLaC".toByteArray().copyInto(bytes);bytes[7]=34
        java.nio.ByteBuffer.wrap(bytes,18,8).putLong((44100L shl 44) or (23L shl 36) or (44100L*185))
        assertEquals(24 to 185000L,AudioQuality.flacInfo(bytes));assertNull(AudioQuality.flacInfo(bytes.copyOf(20)))
    }
    @Test fun durationErrors() {
        assertTrue(AudioQuality.valid("320k","mp3",318000,0,182,182010))
        assertFalse(AudioQuality.valid("320k","mp3",318000,0,182000,30000))
        assertFalse(AudioQuality.valid("320k","mp3",128000,0,182000,182100))
    }
    @Test fun profileResponse() {
        assertEquals("35",conceptIdentity(JSONObject("""{"status":1,"data":{"uid":35}}""")).id)
        for(raw in listOf("""{"status":0,"userid":35}""","""{"userid":35,"uid":42}""","{}")) assertTrue(runCatching { conceptIdentity(JSONObject(raw)) }.isFailure)
    }
    @Test fun sourceKinds() {
        assertEquals("洛雪候选",FusionScript.format("@name @version EVENT_NAMES request"))
        assertEquals("MusicFree",FusionScript.format("module.exports getMediaSource"))
        assertTrue(runCatching { FusionScript.format("@name abc") }.isFailure)
    }
}
