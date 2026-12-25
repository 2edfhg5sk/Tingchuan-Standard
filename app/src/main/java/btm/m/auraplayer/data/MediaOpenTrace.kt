package btm.m.auraplayer.data

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Correlate the Media3 open with its HTTP response, including a hand-off to OkHttp's dispatcher.
 * Only numeric ranges and known format labels are retained. A trace never owns the URL, body or headers. */
internal object MediaOpenTrace {
    private class Trace(val sequence: String) {
        @Volatile var reply: String? = null
    }
    private val active = ThreadLocal<Trace>()
    private val range = Regex("bytes=[0-9]{1,19}-[0-9]{0,19}")
    private val contentRange = Regex("bytes (?:[0-9]{1,19}-[0-9]{1,19}|[*])/(?:[0-9]{1,19}|[*])")
    private val types = setOf("audio/mpeg", "audio/mp3", "audio/mp4", "audio/x-m4a", "audio/aac", "audio/ogg",
        "audio/flac", "audio/x-flac", "audio/wav", "audio/x-wav", "audio/opus", "application/ogg",
        "application/octet-stream", "application/json", "text/plain", "text/html", "video/mp4")

    internal fun summary(response: Response, redirects: Int? = null): String {
        val code = response.code
        val requested = response.request.header("Range")?.takeIf { it.length <= 46 && range.matches(it) } ?: "-"
        val returned = response.header("Content-Range")?.takeIf { it.length <= 66 && contentRange.matches(it) } ?: "-"
        val mime = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it in types } ?: "other"
        val size = response.body?.contentLength() ?: -1L
        val hops = redirects ?: generateSequence(response.priorResponse) { it.priorResponse }.take(24).count { it.isRedirect }
        return "status=$code length=$size mime=$mime range=$requested contentRange=$returned hops=$hops"
    }

    fun calls(client: OkHttpClient) = object : Call.Factory {
        override fun newCall(request: Request): Call {
            val trace = active.get() ?: return client.newCall(request)
            return client.newCall(request.newBuilder().tag(Trace::class.java, trace).build())
        }
    }

    fun capture(request: Request, response: Response, redirects: Int? = null) {
        val trace = request.tag(Trace::class.java) ?: return
        trace.reply = summary(response, redirects)
    }

    fun open(kind: String, attempt: Long?, position: Long, operation: () -> Long): Long {
        val previous = active.get()
        val trace = Trace(MusicSourceLog.nextId())
        val start = System.nanoTime()
        active.set(trace)
        var bytes = -1L
        var failure: String? = null
        try {
            bytes = operation()
            return bytes
        } catch (e: Exception) {
            failure = e.javaClass.simpleName
            throw e
        } finally {
            if (previous == null) active.remove() else active.set(previous)
            val elapsed = (System.nanoTime() - start) / 1_000_000L
            val detail = trace.reply ?: "response=unobserved"
            MusicSourceLog.resolve("mediaOpen op=" + trace.sequence + " path=$kind transport=$attempt start=$position bytes=$bytes " +
                "$detail elapsedMs=$elapsed result=" + (failure ?: "opened"))
        }
    }
}
