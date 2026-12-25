// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.content.Context
import btm.m.auraplayer.data.AppJournal
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.media3.common.MediaItem
import btm.m.auraplayer.lyrics.LyricLine
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import java.io.*
import java.net.*
import java.security.SecureRandom
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

internal suspend fun screenCover(context:Context, item:MediaItem):Bitmap? {
    val data=item.mediaMetadata.artworkData ?: item.mediaMetadata.artworkUri ?: return null
    return withTimeoutOrNull(3500) {
        try {
            val request=ImageRequest.Builder(context).data(data).size(512,512).allowHardware(false).build()
            (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image?.toBitmap()
        } catch(e:CancellationException){throw e} catch(_:Exception){null}
    }
}

internal data class ScreenSong(val id:String, val audio:CastTrack, val artist:String, val duration:Long,
                               val rows:List<LyricLine>, val cover:ByteArray?,
                               val nearby:List<Pair<String,ByteArray?>?> = emptyList()) {
    val version = java.util.UUID.randomUUID().toString()
    fun info() = JSONObject().apply {
        put("id",id); put("title",audio.title); put("artist",artist)
        put("duration",duration); put("cover",cover!=null)
        put("nearby",JSONArray().apply {
            nearby.forEach { put(JSONArray().put(it?.first.orEmpty()).put(it?.second!=null)) }
        })
        put("lyrics",JSONArray().apply {
            for (l in rows.take(1500)) {
                val timing=JSONArray()
                if (l.hasWordTiming()) {
                    val starts=l.syllableStarts
                    val ends=l.syllableEnds
                    val chars=l.characterEnds
                    for(i in 0 until minOf(starts.size,400)) {
                        timing.put(starts[i]).put(ends[i]).put(chars[i].coerceIn(0,400))
                    }
                }
                put(JSONArray().put(l.start).put(l.text.take(400)).put(l.translation.orEmpty().take(400))
                    .put(l.end).put(timing).put(l.roma.orEmpty().take(400)))
            }
        })
    }
}

internal fun screenNetwork(context:Context):Pair<Inet4Address, Int> {
    val lan = castLan(context) ?: error("Wi-Fi")
    return lan.address to lan.prefix
}

@Suppress("DEPRECATION")
internal fun castLan(context:Context):CastLan? {
    val mgr=context.getSystemService(ConnectivityManager::class.java)
    val current = mgr.activeNetwork
    for (net in mgr.allNetworks.sortedByDescending { it == current }) {
        val caps=mgr.getNetworkCapabilities(net) ?: continue
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue
        val addr=mgr.getLinkProperties(net)?.linkAddresses?.firstOrNull {
            it.address is Inet4Address && it.address.isSiteLocalAddress && it.prefixLength in 8..30
        } ?: continue
        return CastLan(net, addr.address as Inet4Address, addr.prefixLength,
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
    }
    return null
}
internal fun sameSubnet(local:ByteArray, peer:ByteArray, prefix:Int):Boolean {
    if (local.size!=4 || peer.size!=4 || prefix !in 8..30) return false
    return (0..3).all { i ->
        val bits=(prefix-i*8).coerceIn(0,8)
        ((local[i].toInt() xor peer[i].toInt()) and (255 shl (8-bits)) and 255)==0
    }
}

/** One temporary address, one LAN peer. Session closes on disconnect or inactivity. */
internal class ScreenCast(context:Context, scope:CoroutineScope,
    private val control:(String,String,Long,Int)->JSONObject?,
    private val lyricsOnly:(()->JSONObject?)?=null) : Closeable {
    private val page=context.assets.open(if(lyricsOnly==null)"screen267.html" else "lyrics268.html").use { it.readBytes() }
    private val network=screenNetwork(context)
    private val pin="/"+(10000000+SecureRandom().nextInt(90000000))
    private val server=ServerSocket(0,6,network.first)
    private val host=network.first.hostAddress+":"+server.localPort
    val address="http://$host$pin"
    private var peer:InetAddress?=null
    private var attempts=0
    private val clients=mutableSetOf<Socket>()
    private val frames=PlayerFrames()
    private val rendering=java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile var song:ScreenSong?=null
    // Retain at most one preceding stream during a handoff. A peer that has not
    // acknowledged the new track may still be making range requests on that stream.
    @Volatile private var prior:ScreenSong?=null
    @Volatile private var priorUntil=0L
    val hasPrior get()=prior!=null && android.os.SystemClock.elapsedRealtime()<priorUntil
    fun publish(next: ScreenSong) {
        if (!hasPrior) prior=song
        priorUntil=android.os.SystemClock.elapsedRealtime()+15_000L
        song=next
    }
    fun accepted(id:String) {
        if (song?.id==id) prior=null
    }
    fun restorePrevious():ScreenSong? {
        val old=prior?.takeIf { hasPrior } ?: return null
        song=old
        prior=null
        return old
    }
    private fun serves(id:String)=!closing && (song?.id==id || (hasPrior && prior?.id==id))
    @Volatile var lastSeen=android.os.SystemClock.elapsedRealtime()
    private val relayMode=if(lyricsOnly==null) RelayMode.WEB else RelayMode.LYRICS
    private val mode=relayMode.label
    @Volatile private var closing=false
    private val order=CastOrder()
    @Volatile private var lastSample=0L
    private var lastError=0L
    private var lastSocket=-1L
    @Synchronized private fun failure(phase:String, e:Exception) {
        val now=android.os.SystemClock.elapsedRealtime()
        // A browser may cancel a speculative connection, an old range or a completed
        // control request. Keep the evidence separate from actual source read failures.
        if(e is SocketException && (phase=="headers" || phase=="control_reply" || phase=="audio")) {
            if(!server.isClosed && (lastSocket<0L || now-lastSocket>=5000L)) {
                lastSocket=now
                AppJournal.activity("CAST_SOCKET","mode=$mode phase=$phase type=socket")
            }
            return
        }
        if(!server.isClosed && (lastError==0L || now-lastError>5000L)){
            lastError=now
            AppJournal.activity("CAST_ERROR","mode=$mode phase=$phase type=${dlnaFailure(e)} exception=${e.javaClass.simpleName}")
        }
    }
    private val job=scope.launch(Dispatchers.IO) {
        while(isActive && !server.isClosed) {
            val c=try { server.accept() } catch(e:IOException) { failure("accept",e); break }
            if(!sameSubnet(network.first.address,c.inetAddress.address,network.second) ||
                synchronized(clients) { server.isClosed || clients.size>=8 || !clients.add(c) }) {
                c.close(); continue
            }
            launch {
                var phase="headers"
                try { c.use { serve(it){step->phase=step} } }
                catch(e:CancellationException){throw e} catch(e:Exception){if(!closing && !(phase=="headers" && e is SocketTimeoutException))failure(phase,e)}
                finally { synchronized(clients){clients.remove(c)} }
            }
        }
    }
    @Synchronized private fun accept(address:InetAddress, path:String):Boolean {
        if (peer!=null && peer!=address) return false
        if (path!=pin && !path.startsWith("$pin/")) {
            if (peer==null && path!="/favicon.ico") attempts++
            return false
        }
        if (peer==null && (attempts>=12 || path!=pin)) return false
        peer=address
        return true
    }
    private suspend fun serve(c:Socket, phase:(String)->Unit) {
        c.soTimeout=5000
        val input=c.getInputStream().buffered()
        val output=c.getOutputStream().buffered()
        val raw=StringBuilder()
        while(raw.length<8192 && !raw.endsWith("\r\n\r\n")) {
            val b=input.read()
            if(b<0)return
            raw.append(b.toChar())
        }
        if(!raw.endsWith("\r\n\r\n"))return
        val headers=raw.lines()
        val request=headers.first().split(" ")
        if(request.size!=3)return
        val method=request[0]
        val path=request[1]
        fun header(key:String)=headers.firstOrNull{it.startsWith("$key:",true)}?.substringAfter(':')?.trim()
        var stageInfo=""
        fun reply(status:String="404 Not Found",mime:String="text/plain",data:ByteArray=byteArrayOf()) {
            output.write(("HTTP/1.1 $status\r\nContent-Type: $mime\r\nContent-Length: ${data.size}\r\n"+
                stageInfo+"Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n"+
                "Content-Security-Policy: default-src 'self'; img-src 'self' blob:; script-src 'unsafe-inline'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'\r\n"+
                "Connection: close\r\n\r\n").toByteArray())
            if(method!="HEAD")output.write(data)
            output.flush()
        }
        if(header("Host")!=host || header("Origin")?.let{it!="http://$host"}==true ||
            !accept(c.inetAddress,path))return reply()
        if(closing)return reply("410 Gone")
        val s=song
        phase("page")
        if (path==pin && method=="GET") {
            lastSeen=android.os.SystemClock.elapsedRealtime()
            AppJournal.activity("CAST_PAGE","mode=$mode loaded")
            return reply("200 OK","text/html; charset=utf-8",page)
        }
        // A lyric viewer has no access to the audio relay, transport controls or artwork.
        if(lyricsOnly!=null) {
            if(method!="GET" || path!="$pin/lines" || header("X-TC")!="1")return reply()
            val misses=header("X-TC-Misses")?.toIntOrNull()?.coerceIn(0,9999) ?: 0
            if(misses>0)AppJournal.activity("CAST_GAP","mode=lyrics retries=$misses")
            phase("lyrics")
            val frame=withContext(Dispatchers.Main.immediate) { lyricsOnly.invoke() } ?: return reply()
            lastSeen=android.os.SystemClock.elapsedRealtime()
            return reply("200 OK","application/json; charset=utf-8",frame.toString().toByteArray())
        }
        val parts=path.removePrefix("$pin/").split('/')
        if(method=="GET" && parts.size==6 && parts[0]=="frame" && s!=null &&
            parts[1]==s.id && header("X-TC")=="1") {
            phase("frame")
            val w=parts[2].toIntOrNull()?.takeIf { it in 1..16384 } ?: return reply()
            val h=parts[3].toIntOrNull()?.takeIf { it in 1..16384 } ?: return reply()
            val ms=parts[4].toLongOrNull()?.takeIf { it >= 0L && it <= Long.MAX_VALUE/1000L } ?: return reply()
            if(!rendering.compareAndSet(false,true)) return reply("204 No Content")
            try {
                val bytes=frames.jpeg(s.audio.key,w,h,ms,parts[5]=="1",clean=true)
                frames.caption?.let { stageInfo="X-TC-Caption: "+it.header()+"\r\n" }
                if(bytes!=null && song?.id==s.id) return reply("200 OK","image/jpeg",bytes)
                return reply("204 No Content")
            } finally { rendering.set(false) }
        }
        if (method=="POST" && parts.size==3 && header("X-TC")=="1") {
            val (action,id,value)=parts
            if (action !in listOf("tick","next","prev","play","pause","seek","end","stop","error","reject") ||
                (action!="tick" && (s==null || s.id!=id)))return reply()
            val ms=value.toLongOrNull()?.takeIf{it >= 0L && it <= Long.MAX_VALUE/1000L} ?: return reply()
            val now=android.os.SystemClock.elapsedRealtime()
            fun field(name:String)=header("X-TC-$name")?.toIntOrNull()?.coerceIn(0,999999) ?: -1
            phase("control")
            val seq=header("X-TC-Seq")?.toLongOrNull()?.takeIf{it>0} ?: return reply("400 Bad Request")
            val ack=header("X-TC-Ack")?.toIntOrNull() ?: -1
            val misses=field("Misses")
            val error=field("Error")
            if(misses>0 || field("UI")>0 || lastSample==0L || now-lastSample>=10000L || action!="tick") {
                lastSample=now
                AppJournal.activity(if(misses>0 || error>0 || field("UI")>0)"CAST_GAP" else "CAST_CLIENT",
                    "mode=web op=$action retries=$misses failure=${field("Failure")} outageMs=${field("Outage")} paused=${field("Paused")} ready=${field("Ready")} error=$error ms=$ms bufferMs=${field("Buffer")} uiError=${field("UI")}")
            }
            val (status,current)=withContext(Dispatchers.Main.immediate){
                if(closing || !order.accept(seq)) null else {
                    if (action=="tick" && error==0 && field("Ready")>=2 && ack>=0) accepted(id)
                    control(action,id,ms,ack)?.let { it to song }
                }
            } ?: return reply(if(closing)"410 Gone" else "409 Conflict")
            val queued=android.os.SystemClock.elapsedRealtime()-now
            if(queued>1500) AppJournal.activity("CAST_GAP","mode=web mainQueueMs=$queued op=$action")
            phase("control_reply")
            lastSeen=android.os.SystemClock.elapsedRealtime()
            if (header("X-TC-Style")==status.optString("styleVersion")) status.remove("appearance")
            if (current!=null) {
                status.put("songVersion",current.version)
                if (header("X-TC-Song")!=current.version || current.id!=id)
                    status.put("song",current.info())
            }
            return reply("200 OK","application/json",status.toString().toByteArray())
        }
        phase("art")
        if(s==null || parts.size!=2 || method !in listOf("HEAD","GET"))return reply()
        if(parts[1]!=s.id) {
            val old=prior?.takeIf { it.id==parts[1] && hasPrior && parts[0]=="audio" } ?: return reply()
            phase("audio")
            return relayAudio(old.audio,headers,method,output,relayMode){serves(old.id)}
        }
        if(parts[0]=="cover" && s.cover!=null)return reply("200 OK","image/jpeg",s.cover)
        if(parts[0]=="left" || parts[0]=="right") {
            val art=s.nearby.getOrNull(if(parts[0]=="left")0 else 1)?.second ?: return reply()
            return reply("200 OK","image/jpeg",art)
        }
        if(parts[0]=="audio") {
            phase("audio")
            lastSeen=android.os.SystemClock.elapsedRealtime()
            AppJournal.activity("CAST_AUDIO","mode=web method=$method range=${header("Range")!=null}")
            return relayAudio(s.audio,headers,method,output,relayMode){lastSeen=android.os.SystemClock.elapsedRealtime(); !server.isClosed && serves(s.id)}
        }
        reply()
    }
    override fun close(){
        if(closing)return
        closing=true
        prior=null
        song=null
        frames.close()
        synchronized(clients){ clients.forEach { runCatching { it.close() } } }
        // Deliver explicit revocation even when the browser has buffered the whole song.
        // No requests can access media or controls during this bounded drain.
        if(peer==null) { server.close(); job.cancel(); return }
        CoroutineScope(Dispatchers.IO).launch {
            delay(6500)
            server.close()
            synchronized(clients){ clients.forEach { runCatching { it.close() } } }
            job.cancel()
        }
    }
}
