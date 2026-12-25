package btm.m.auraplayer.data

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class MediaOpenTraceTest {
    private fun response(range: String, returned: String, type: String): Response {
        val request = Request.Builder().url("https://example.invalid/song?sig=private-value")
            .header("Range", range).header("Cookie", "private-value").header("Authorization", "private-value").build()
        val redirect = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(302).message("private-value").build()
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(206).message("private-value")
            .priorResponse(redirect).header("Content-Type", type).header("Content-Range", returned)
            .header("Set-Cookie", "private-value").body("abcd".toResponseBody()).build()
    }
    @Test fun recordsRangesAndStatusWithoutReadingDataOrCredentials() {
        response("bytes=300-303", "bytes 300-303/304", "audio/mpeg; name=private-value").use { r ->
            val msg = MediaOpenTrace.summary(r)
            assertEquals("status=206 length=4 mime=audio/mpeg range=bytes=300-303 contentRange=bytes 300-303/304 hops=1", msg)
            assertEquals("abcd", r.body!!.string())
        }
    }
    @Test fun rejectsUnexpectedMetadataAndCountsManualHops() {
        response("bytes=9- private-value", "bytes 9-12/13 private-value", "audio/private-value").use { r ->
            assertEquals("status=206 length=4 mime=other range=- contentRange=- hops=3", MediaOpenTrace.summary(r, 3))
        }
    }
}
