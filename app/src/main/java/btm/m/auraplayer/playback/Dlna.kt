// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.util.Xml
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import android.net.Uri
import java.io.*
import java.net.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.xmlpull.v1.XmlPullParser

internal data class ReceiverStatus(val status:String, val position:Long, val duration:Long, val uri:String)

internal fun transportMillis(text:String?):Long {
    val parts=text?.trim()?.split(':') ?: return -1
    if (parts.size!=3) return -1
    val h=parts[0].toLongOrNull()?.takeIf{it in 0..999} ?: return -1
    val m=parts[1].toIntOrNull()?.takeIf{it in 0..59} ?: return -1
    val s=parts[2].toDoubleOrNull()?.takeIf{it>=0 && it<60} ?: return -1
    return h*3600000L + m*60000L + (s*1000).toLong()
}

internal data class Renderer(val name:String, val endpoint:HttpUrl, val service:String, val peer:InetAddress, val display:ScreenSize?=null)

/** Unicast SSDP responses only. Never follow a device URL to another host or through a proxy. */
internal object Dlna {
    private const val transport="urn:schemas-upnp-org:service:AVTransport:"
    private val client by lazy {
        OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false)
            .connectTimeout(2,TimeUnit.SECONDS).callTimeout(5,TimeUnit.SECONDS).build()
    }
    fun trusted(u:HttpUrl, peer:InetAddress) = peer is Inet4Address && peer.isSiteLocalAddress &&
        u.scheme=="http" && u.host==peer.hostAddress && u.username.isEmpty() && u.password.isEmpty() && u.fragment==null
    fun target(reply:String, peer:InetAddress):HttpUrl? {
        if (!reply.startsWith("HTTP/1.1 200 ",true)) return null
        val location=reply.lineSequence().firstOrNull { it.startsWith("LOCATION:",true) } ?: return null
        return location.substringAfter(':').trim().toHttpUrlOrNull()?.takeIf { trusted(it,peer) }
    }
    fun declaredDisplay(xml:String):ScreenSize? {
        val match=Regex("""<(?:(?:[a-z0-9_-]+):)?(?:X_)?(?:Screen|Display)Resolution>\s*(\d{3,4})\s*[xX×]\s*(\d{3,4})\s*<""",
            RegexOption.IGNORE_CASE).find(xml) ?: return null
        val w=match.groupValues[1].toInt()
        val h=match.groupValues[2].toInt()
        return if(w in 320..8192 && h in 240..8192)ScreenSize(w,h) else null
    }
    fun describe(location:HttpUrl,peer:InetAddress):Renderer? {
        require(trusted(location,peer))
        val xml = client.newCall(Request.Builder().url(location).build()).execute().use {
            require(it.isSuccessful)
            it.peekBody(262145L).bytes().also { data-> require(data.size<=262144) }.toString(Charsets.UTF_8)
        }
        require(!xml.contains("<!DOCTYPE",true) && !xml.contains("<!ENTITY",true))
        val parser=Xml.newPullParser()
        parser.setInput(xml.reader())
        // Ignore icon dimensions and media codec limits. Only trust explicit screen hints.
        val display=declaredDisplay(xml)
        var base=location
        var name=""
        var service=""
        var path=""
        while(parser.next()!=XmlPullParser.END_DOCUMENT){
            if(parser.eventType==XmlPullParser.START_TAG) when(parser.name){
                "URLBase" -> base=parser.nextText().trim().toHttpUrlOrNull()?.takeIf { trusted(it,peer) } ?: location
                "friendlyName" -> if(name.isBlank()) name=parser.nextText().filterNot(Char::isISOControl).trim().take(60)
                "service" -> { service=""; path="" }
                "serviceType" -> service=parser.nextText().trim()
                "controlURL" -> path=parser.nextText().trim()
            }
            if(parser.eventType==XmlPullParser.END_TAG && parser.name=="service" &&
                service.startsWith(transport) && service.removePrefix(transport).toIntOrNull() in 1..4 &&
                service.length==transport.length+1 && path.isNotBlank()){
                val url=base.resolve(path)?.takeIf { trusted(it,peer) } ?: continue
                return Renderer(name.ifBlank { location.host },url,service,peer,display)
            }
        }
        return null
    }
    suspend fun discover():List<Renderer> = withContext(Dispatchers.IO) {
        val locations=linkedMapOf<HttpUrl,InetAddress>()
        DatagramSocket().use { socket ->
            socket.soTimeout=300
            val bytes=listOf("M-SEARCH * HTTP/1.1","HOST: 239.255.255.250:1900","MAN: \"ssdp:discover\"",
                "MX: 1","ST: urn:schemas-upnp-org:device:MediaRenderer:1","","").joinToString("\r\n").toByteArray()
            val query=DatagramPacket(bytes,bytes.size,InetAddress.getByName("239.255.255.250"),1900)
            repeat(2){
                socket.send(query)
                val until=System.nanoTime()+1150000000L
                while(locations.size<12 && System.nanoTime()<until) {
                    ensureActive()
                    val packet=DatagramPacket(ByteArray(4096),4096)
                    try { socket.receive(packet) } catch(_:SocketTimeoutException){ continue }
                    target(String(packet.data,0,packet.length),packet.address)?.let { locations[it]=packet.address }
                }
            }
        }
        locations.map { (url,ip) -> async {
            try { runInterruptible { describe(url,ip) } }
            catch(e:CancellationException){throw e} catch(_:Exception){null}
        } }.awaitAll().filterNotNull().distinctBy { it.endpoint }
    }
    private fun xml(s:String)=s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;")
    fun command(target:Renderer, action:String, url:String="", title:String="",mime:String="audio/mpeg"):String {
        require(trusted(target.endpoint,target.peer))
        val args=when(action) {
            "SetAVTransportURI" -> {
                val kind=if(mime=="video/mp4") "object.item.videoItem.movie" else "object.item.audioItem.musicTrack"
                val meta="""<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"><item id="1" parentID="0" restricted="1"><dc:title>${xml(title.filterNot(Char::isISOControl))}</dc:title><upnp:class>$kind</upnp:class><res protocolInfo="http-get:*:$mime:*">${xml(url)}</res></item></DIDL-Lite>"""
                "<CurrentURI>${xml(url)}</CurrentURI><CurrentURIMetaData>${xml(meta)}</CurrentURIMetaData>"
            }
            "Play" -> "<Speed>1</Speed>"
            "Pause","Stop","GetTransportInfo","GetPositionInfo" -> ""
            "Seek" -> {
                val sec=url.toLong().coerceAtLeast(0)/1000
                val time=String.format(java.util.Locale.ROOT,"%02d:%02d:%02d",sec/3600,sec/60%60,sec%60)
                "<Unit>REL_TIME</Unit><Target>$time</Target>"
            }
            else -> error("action")
        }
        val body="""<?xml version="1.0" encoding="utf-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:$action xmlns:u="${target.service}"><InstanceID>0</InstanceID>$args</u:$action></s:Body></s:Envelope>"""
        val request=Request.Builder().url(target.endpoint).header("SOAPAction","\"${target.service}#$action\"")
            .post(body.toRequestBody("text/xml; charset=utf-8".toMediaType())).build()
        client.newCall(request).execute().use {
            val reply=it.peekBody(65536).string()
            check(it.isSuccessful && reply.contains(action+"Response") && !reply.contains(":Fault"))
            return reply
        }
    }
    private fun fields(reply:String):Map<String,String> {
        require(!reply.contains("<!DOCTYPE",true) && !reply.contains("<!ENTITY",true))
        val parser=Xml.newPullParser()
        parser.setInput(reply.reader())
        val values=mutableMapOf<String,String>()
        while (parser.next()!=XmlPullParser.END_DOCUMENT) {
            if (parser.eventType!=XmlPullParser.START_TAG) continue
            val key=parser.name
            when(key) {
                "CurrentTransportState","RelTime","TrackDuration","TrackURI" -> values[key]=parser.nextText().trim()
            }
        }
        return values
    }
    fun status(target:Renderer):ReceiverStatus {
        val status=fields(command(target,"GetTransportInfo")).getValue("CurrentTransportState")
        val info=runCatching { fields(command(target,"GetPositionInfo")) }.getOrDefault(emptyMap())
        return ReceiverStatus(status,transportMillis(info["RelTime"]),transportMillis(info["TrackDuration"]),
            info["TrackURI"].orEmpty().takeIf{it.startsWith("http://",true)}.orEmpty())
    }
}

internal data class CastTrack(val key:String,val title:String,val uri:Uri,val mime:String,val factory:DataSource.Factory)

/** The renderer receives a per-session expiring path, never a file path, account URL or headers. */
internal class TrackRelay(private val target:Renderer, private val track:CastTrack, scope:CoroutineScope):Closeable {
    private val local=DatagramSocket().use { it.connect(target.peer,target.endpoint.port); it.localAddress }
    private val server=ServerSocket(0,4,local)
    private val path="/"+java.util.UUID.randomUUID()+when(track.mime) {
        "video/mp4"->".mp4";"audio/flac"->".flac";"audio/mp4","audio/mp4a-latm"->".m4a";"audio/ogg"->".ogg";"audio/wav"->".wav";else->".mp3"
    }
    val url="http://"+local.hostAddress+":"+server.localPort+path
    private val clients=mutableSetOf<Socket>()
    private val worker=scope.launch(Dispatchers.IO) {
        while(isActive && !server.isClosed){
            val client=try { server.accept() }catch(_:IOException){break}
            if(client.inetAddress!=target.peer || synchronized(clients){ server.isClosed || clients.size>=3 || !clients.add(client) }){
                client.close()
                continue
            }
            launch {
                try { client.use { serve(it) } }
                catch(_:IOException){} catch(_:RuntimeException){}
                finally { synchronized(clients){ clients.remove(client) } }
            }
        }
    }
    private fun serve(client:Socket) {
        client.soTimeout=5000
        val input=client.getInputStream().buffered()
        val output=client.getOutputStream().buffered()
        fun send(text:String){ output.write(("HTTP/1.1 "+text+"\r\nConnection: close\r\n\r\n").toByteArray());output.flush() }
        val header=StringBuilder()
        while(header.length<8192 && !header.endsWith("\r\n\r\n")) {
            val ch=input.read()
            if(ch<0) return
            header.append(ch.toChar())
        }
        if(!header.endsWith("\r\n\r\n")) return send("431 Headers Too Large")
        val lines=header.lines()
        val request=lines[0].split(' ')
        if(request.size!=3 || request[0] !in listOf("HEAD","GET") || request[1]!=path) return send("404 Not Found")
        relayAudio(track,lines,request[0],output){!server.isClosed}
    }
    override fun close(){
        server.close()
        synchronized(clients){ clients.forEach { runCatching { it.close() } } }
        worker.cancel()
    }
}


internal fun relayAudio(track:CastTrack,lines:List<String>,method:String,output:BufferedOutputStream,open:()->Boolean) {
        fun send(text:String){ output.write(("HTTP/1.1 "+text+"\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray());output.flush() }
        val range=lines.firstOrNull { it.startsWith("Range:",true) }?.substringAfter(':')?.trim()
        val match=range?.let { Regex("bytes=([0-9]+)-([0-9]*)",RegexOption.IGNORE_CASE).matchEntire(it) }
        if(range!=null && match==null) return send("416 Range Not Satisfiable")
        val from=if(match==null) 0L else match.groupValues[1].toLongOrNull() ?: return send("416 Range Not Satisfiable")
        val end=if(match==null || match.groupValues[2].isBlank()) Long.MAX_VALUE
            else match.groupValues[2].toLongOrNull() ?: return send("416 Range Not Satisfiable")
        if(from>end) return send("416 Range Not Satisfiable")
        val src=track.factory.createDataSource()
        try {
            val size=try { src.open(DataSpec.Builder().setUri(track.uri).setPosition(from).build()) }
                catch(_:IOException){ return send(if(range==null) "502 No Audio" else "416 Range Not Satisfiable") }
            if(size==0L || size>Long.MAX_VALUE-from) return send("416 Range Not Satisfiable")
            val last=if(size>0) minOf(end,from+size-1) else end
            var left=if(last==Long.MAX_VALUE) -1L else last-from+1
            val partial=range!=null && last!=Long.MAX_VALUE
            if(!partial && from!=0L) return send("416 Range Not Satisfiable")
            val status=if(partial) "206 Partial Content\r\nContent-Range: bytes $from-$last/"+(if(size>0) (size+from).toString() else "*") else "200 OK"
            send(status+"\r\nAccept-Ranges: bytes\r\ntransferMode.dlna.org: Streaming\r\nContent-Type: "+track.mime+
                if(left>=0) "\r\nContent-Length: $left" else "")
            if(method=="HEAD") return
            val buf=ByteArray(32768)
            while(left!=0L && open()) {
                val len=src.read(buf,0,if(left<0) buf.size else minOf(left,buf.size.toLong()).toInt())
                if(len<=0) break
                output.write(buf,0,len)
                if(left>0) left-=len
            }
            output.flush()
        } finally { src.close() }
    }
