@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package btm.m.auraplayer.playback

import androidx.media3.datasource.*
import btm.m.auraplayer.data.MediaOpenTrace
import btm.m.auraplayer.data.SourceHealth
import btm.m.auraplayer.data.AudioPrefixDuration
import btm.m.auraplayer.data.PreviewAudio
import btm.m.auraplayer.data.MusicSourceLog

internal class NoSourceAudio : java.io.IOException("SOURCE_ONLY_UNAVAILABLE")
internal fun Throwable.noSourceAudio() = generateSequence(this) { it.cause }.take(10).any { it is NoSourceAudio }

internal fun android.net.Uri.mediaAttempt(): Long? = if (scheme == "scriptmedia")
    fragment?.substringBefore(';')?.removePrefix("input-")?.removePrefix("check-")?.toLongOrNull() else null

/** A script address never travels via the normal account-aware player client. */
internal class ScriptRoutingSource(
    private val ordinary:DataSource,
    private val isolated:DataSource,
    private val heads:NextSlot<ScriptHead>,
    private val beforePlatformOpen: ((android.net.Uri) -> Unit)? = null,
): DataSource {
    private var current:DataSource=ordinary
    private var guard: AudioPrefixDuration? = null
    private var attempt: Long? = null
    override fun addTransferListener(listener:TransferListener) { ordinary.addTransferListener(listener);isolated.addTransferListener(listener) }
    override fun open(spec:DataSpec):Long {
        if (spec.uri.scheme == "aura" && spec.position == 0L) beforePlatformOpen?.invoke(spec.uri)
        current=if(spec.uri.scheme=="scriptmedia") isolated else ordinary
        attempt = spec.uri.mediaAttempt()
        guard = AudioPrefixDuration.forRead(spec.key, spec.position)
        val downstream = if (AudioPrefixDuration.owns(spec.key) && current !is PlatformAudioSource)
            spec.buildUpon().setKey(null).build() else spec
        if(current===isolated && spec.position==0L && spec.length==-1L && spec.httpMethod==DataSpec.HTTP_METHOD_GET &&
            spec.uri.fragment?.startsWith("input-")==true) {
            heads.take(spec.uri.toString())?.let { head ->
                current=head
                return MediaOpenTrace.open("reused", spec.uri.mediaAttempt(), spec.position) { head.total }
            }
        }
        if (spec.uri.scheme != "scriptmedia" && spec.uri.scheme != "aura") return current.open(downstream)
        val scripted = current === isolated
        if (scripted && SourceHealth.live.hostBlocked(spec.uri.host))
            throw java.io.IOException("AUDIO_HOST_CERTIFICATE")
        val path = when {
            !scripted -> "platform"
            spec.uri.fragment?.startsWith("check-")==true -> "sample"
            else -> "script"
        }
        return MediaOpenTrace.open(path, attempt, spec.position) {
            try { current.open(downstream) } catch(e:Exception) {
                if (scripted) SourceHealth.certificateHost(e,spec.uri.host)?.let { host ->
                    SourceHealth.live.rejectHost(host)
                    MusicSourceLog.resolve("audio certificate rejected transport=$attempt")
                }
                throw e
            }
        }
    }
    override fun read(buffer:ByteArray,offset:Int,length:Int): Int {
        val count = current.read(buffer,offset,length)
        val check = guard ?: return count
        try {
            if (check.inspect(buffer,offset,count)) guard = null
        } catch (short: PreviewAudio) {
            MusicSourceLog.resolve("prefixRejected transport=$attempt expected=" + short.expectedMs + " actual=" + short.actualMs)
            throw short
        }
        return count
    }
    override fun getUri()=current.uri
    override fun getResponseHeaders()=current.responseHeaders
    override fun close() {
        guard = null
        attempt = null
        current.close()
    }
}
