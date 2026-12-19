// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.content.Context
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
    val mgr=context.getSystemService(ConnectivityManager::class.java)
    for (net in mgr.allNetworks) {
        val caps=mgr.getNetworkCapabilities(net) ?: continue
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue
        val addr=mgr.getLinkProperties(net)?.linkAddresses?.firstOrNull {
            it.address is Inet4Address && it.address.isSiteLocalAddress && it.prefixLength in 8..30
        } ?: continue
        return addr.address as Inet4Address to addr.prefixLength
    }
    error("Wi-Fi")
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
    private val control:(String,String,Long)->JSONObject?,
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
    @Volatile var lastSeen=android.os.SystemClock.elapsedRealtime()
    private val job=scope.launch(Dispatchers.IO) {
        while(isActive && !server.isClosed) {
            val c=try { server.accept() } catch(_:IOException) { break }
            if(!sameSubnet(network.first.address,c.inetAddress.address,network.second) ||
                synchronized(clients) { server.isClosed || clients.size>=8 || !clients.add(c) }) {
                c.close(); continue
            }
            launch {
                try { c.use { serve(it) } }
                catch(e:CancellationException){throw e} catch(_:Exception){}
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
    private suspend fun serve(c:Socket) {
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
        val s=song
        if (path==pin && method=="GET")return reply("200 OK","text/html; charset=utf-8",page)
        // A lyric viewer has no access to the audio relay, transport controls or artwork.
        if(lyricsOnly!=null) {
            if(method!="GET" || path!="$pin/lines" || header("X-TC")!="1")return reply()
            val frame=withContext(Dispatchers.Main.immediate) { lyricsOnly.invoke() } ?: return reply()
            lastSeen=android.os.SystemClock.elapsedRealtime()
            return reply("200 OK","application/json; charset=utf-8",frame.toString().toByteArray())
        }
        val parts=path.removePrefix("$pin/").split('/')
        if(method=="GET" && parts.size==6 && parts[0]=="frame" && s!=null &&
            parts[1]==s.id && header("X-TC")=="1") {
            val w=parts[2].toIntOrNull()?.takeIf { it in 1..16384 } ?: return reply()
            val h=parts[3].toIntOrNull()?.takeIf { it in 1..16384 } ?: return reply()
            val ms=parts[4].toLongOrNull()?.takeIf { it in 0..86400000 } ?: return reply()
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
            if (action !in listOf("tick","next","prev","play","pause","seek","end","stop","error") ||
                (action!="tick" && (s==null || s.id!=id)))return reply()
            val ms=value.toLongOrNull()?.takeIf{it in 0..86400000} ?: return reply()
            val status=withContext(Dispatchers.Main.immediate){control(action,id,ms)} ?: return reply()
            lastSeen=android.os.SystemClock.elapsedRealtime()
            if (header("X-TC-Style")==status.optString("styleVersion")) status.remove("appearance")
            val current=song
            if (current!=null) {
                status.put("songVersion",current.version)
                if (header("X-TC-Song")!=current.version || current.id!=id)
                    status.put("song",current.info())
            }
            return reply("200 OK","application/json",status.toString().toByteArray())
        }
        if(s==null || parts.size!=2 || parts[1]!=s.id || method !in listOf("HEAD","GET"))return reply()
        if(parts[0]=="cover" && s.cover!=null)return reply("200 OK","image/jpeg",s.cover)
        if(parts[0]=="left" || parts[0]=="right") {
            val art=s.nearby.getOrNull(if(parts[0]=="left")0 else 1)?.second ?: return reply()
            return reply("200 OK","image/jpeg",art)
        }
        if(parts[0]=="audio")return relayAudio(s.audio,headers,method,output){!server.isClosed && song?.id==s.id}
        reply()
    }
    override fun close(){
        frames.close()
        server.close()
        synchronized(clients){ clients.forEach { runCatching { it.close() } } }
        song=null
        job.cancel()
    }
}
