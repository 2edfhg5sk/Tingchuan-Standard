@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.util.Xml
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.HttpDataSource
import btm.m.auraplayer.data.AppJournal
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

internal data class Renderer(val name:String, val endpoint:HttpUrl, val service:String, val peer:InetAddress,
    val display:ScreenSize?=null, val product:DlnaProduct=DlnaProduct(), val lan:CastLan?=null,
    val connection:ConnectionService?=null)
internal data class ConnectionService(val url:HttpUrl,val type:String)

/** Unicast SSDP responses only. Never follow a device URL to another host or through a proxy. */
internal fun dlnaFailure(t: Exception) = when(t) {
    is java.net.SocketTimeoutException -> "timeout"
    is java.net.ConnectException -> "connect"
    is java.net.NoRouteToHostException -> "no_route"
    is java.io.InterruptedIOException -> "interrupted"
    is java.io.IOException -> "io"
    is SecurityException -> "permission"
    else -> "invalid_response"
}

internal object Dlna {
    private const val transport="urn:schemas-upnp-org:service:AVTransport:"
    private val client by lazy {
        OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false)
            .connectTimeout(2,TimeUnit.SECONDS).callTimeout(5,TimeUnit.SECONDS).build()
    }
    internal fun clientFor(network:android.net.Network)=client.newBuilder().socketFactory(network.socketFactory).build()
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
    fun describe(location:HttpUrl,peer:InetAddress,lan:CastLan):Renderer? {
        require(trusted(location,peer))
        val xml = lan.http.newCall(Request.Builder().url(location).build()).execute().use {
            require(it.isSuccessful)
            it.peekBody(262145L).bytes().also { data-> require(data.size<=262144) }.toString(Charsets.UTF_8)
        }
        return parseDescription(xml,location,peer)?.copy(lan=lan)
    }
    internal fun parseDescription(xml:String,location:HttpUrl,peer:InetAddress):Renderer? {
        require(trusted(location,peer) && xml.length<=262144)
        require(!xml.contains("<!DOCTYPE",true) && !xml.contains("<!ENTITY",true))
        val parser=Xml.newPullParser()
        parser.setInput(xml.reader())
        // Ignore icon dimensions and media codec limits. Only trust explicit screen hints.
        val display=declaredDisplay(xml)
        var base=location
        var name=""
        var service=""
        var path=""
        class Device(val depth:Int,var name:String="",var product:DlnaProduct=DlnaProduct(),var connection:ConnectionService?=null)
        val stack=ArrayDeque<Device>()
        var owner:Device?=null
        var result:Renderer?=null
        while(parser.next()!=XmlPullParser.END_DOCUMENT){
            val field=parser.name?.substringAfterLast(':')
            if(parser.eventType==XmlPullParser.START_TAG) when(field){
                "device" -> { require(stack.size<16); stack.addLast(Device(parser.depth)) }
                "URLBase" -> base=parser.nextText().trim().toHttpUrlOrNull()?.takeIf { trusted(it,peer) } ?: location
                "friendlyName" -> {
                    val text=parser.nextText().filterNot(Char::isISOControl).trim().take(60)
                    if(name.isBlank()) name=text
                    stack.lastOrNull()?.name=text
                }
                "service" -> { service=""; path="" }
                "serviceType" -> service=parser.nextText().trim()
                "controlURL" -> path=parser.nextText().trim()
                else -> {
                    val device=stack.lastOrNull()
                    if (device!=null && parser.depth==device.depth+1 && field!=null && DlnaProduct.accepts(field)) {
                        device.product=device.product.with(field,parser.nextText())
                    }
                }
            }
            if (parser.eventType==XmlPullParser.END_TAG && field=="device" && stack.isNotEmpty())stack.removeLast()
            if(parser.eventType==XmlPullParser.END_TAG && field=="service" && path.isNotBlank() &&
                service.matches(Regex("urn:schemas-upnp-org:service:ConnectionManager:[1-4]"))) {
                base.resolve(path)?.takeIf { trusted(it,peer) }?.let { endpoint ->
                    stack.lastOrNull()?.connection=ConnectionService(endpoint,service)
                }
            }
            if(result==null && parser.eventType==XmlPullParser.END_TAG && field=="service" &&
                service.startsWith(transport) && service.removePrefix(transport).toIntOrNull() in 1..4 &&
                service.length==transport.length+1 && path.isNotBlank()){
                val url=base.resolve(path)?.takeIf { trusted(it,peer) } ?: continue
                owner=stack.lastOrNull()
                result=Renderer(name.ifBlank { location.host },url,service,peer,display)
            }
        }
        val found=result ?:return null
        return found.copy(name=owner?.name?.ifBlank { found.name } ?: found.name,product=owner?.product ?: DlnaProduct(),connection=owner?.connection)
    }
    suspend fun discover(lan:CastLan):List<Renderer> = withContext(Dispatchers.IO) {
        val locations=linkedMapOf<HttpUrl,InetAddress>()
        DatagramSocket(null).use { socket ->
            socket.bind(InetSocketAddress(lan.address, 0))
            lan.network.bindSocket(socket)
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
            try { runInterruptible { describe(url,ip,lan) } }
            catch(e:CancellationException){throw e} catch(e:Exception){if (e.lanDenied()) throw e else null}
        } }.awaitAll().filterNotNull().distinctBy { it.endpoint }
    }
    private fun xml(s:String)=s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;")
    // Optional and restricted to the selected device. Some audio receivers omit this service.
    fun capabilities(target: Renderer):CastCapabilities {
        val info=target.connection ?: return CastCapabilities()
        if(!trusted(info.url,target.peer) || !info.type.matches(Regex("urn:schemas-upnp-org:service:ConnectionManager:[1-4]")))return CastCapabilities()
        val body="""<?xml version="1.0" encoding="utf-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:GetProtocolInfo xmlns:u="${info.type}"/></s:Body></s:Envelope>"""
        val request=Request.Builder().url(info.url).header("SOAPAction","\"${info.type}#GetProtocolInfo\"")
            .post(body.toRequestBody("text/xml; charset=utf-8".toMediaType())).build()
        val call=(target.lan?.http ?: client).newCall(request)
        call.timeout().timeout(1100L,TimeUnit.MILLISECONDS)
        return try {
            call.execute().use {
                if(!it.isSuccessful)return CastCapabilities()
                val reply=it.peekBody(65537).string()
                if(reply.length>65536 || !reply.contains("GetProtocolInfoResponse"))return CastCapabilities()
                CastCapabilities.parse(fields(reply)["Sink"].orEmpty())
            }
        } catch(e:CancellationException){throw e} catch(_:Exception){CastCapabilities()}
    }
    fun command(target:Renderer, action:String, url:String="", title:String="",mime:String="audio/mpeg"):String {
        require(trusted(target.endpoint,target.peer))
        val args=when(action) {
            "SetAVTransportURI", "SetNextAVTransportURI" -> {
                val kind=if(mime=="video/mp4") "object.item.videoItem.movie" else "object.item.audioItem.musicTrack"
                val meta="""<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"><item id="1" parentID="0" restricted="1"><dc:title>${xml(title.filterNot(Char::isISOControl))}</dc:title><upnp:class>$kind</upnp:class><res protocolInfo="http-get:*:$mime:*">${xml(url)}</res></item></DIDL-Lite>"""
                val tag = if (action == "SetAVTransportURI") "CurrentURI" else "NextURI"
                val metadata = if (url.isEmpty()) "" else xml(meta)
                "<$tag>${xml(url)}</$tag><${tag}MetaData>$metadata</${tag}MetaData>"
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
        val started = android.os.SystemClock.elapsedRealtime()
        var http = -1
        var fault = -1
        try {
            (target.lan?.http ?: client).newCall(request).execute().use {
                http = it.code
                val reply=it.peekBody(65536).string()
                if (!it.isSuccessful || !reply.contains(action+"Response") || reply.contains(":Fault")) {
                    fault = Regex("""<(?:[A-Za-z0-9_-]+:)?errorCode>\s*([0-9]{1,5})\s*</""",RegexOption.IGNORE_CASE)
                        .find(reply)?.groupValues?.get(1)?.toIntOrNull() ?: -1
                    throw TransportRejected(fault)
                }
                if (!action.startsWith("Get")) btm.m.auraplayer.data.AppJournal.activity("DLNA_RESPONSE",
                    "action=$action http=$http elapsedMs=${android.os.SystemClock.elapsedRealtime()-started}")
                return reply
            }
        } catch (e: Exception) {
            val optional = action == "SetNextAVTransportURI" || (action == "Pause" && fault == 701)
            btm.m.auraplayer.data.AppJournal.activity(if (optional) "DLNA_RESPONSE" else "DLNA_ERROR",
                "action=$action type=${dlnaFailure(e)} http=$http upnp=$fault elapsedMs=${android.os.SystemClock.elapsedRealtime()-started}")
            throw e
        }
    }
    private fun fields(reply:String):Map<String,String> {
        require(!reply.contains("<!DOCTYPE",true) && !reply.contains("<!ENTITY",true))
        val parser=Xml.newPullParser()
        parser.setInput(reply.reader())
        val values=mutableMapOf<String,String>()
        while (parser.next()!=XmlPullParser.END_DOCUMENT) {
            if (parser.eventType!=XmlPullParser.START_TAG) continue
            val key=parser.name.substringAfterLast(':')
            when(key) {
                "CurrentTransportState","RelTime","TrackDuration","TrackURI","Sink" -> values[key]=parser.nextText().trim()
            }
        }
        return values
    }
    fun status(target:Renderer):ReceiverStatus {
        val start=android.os.SystemClock.elapsedRealtime()
        val first=sample(target)
        val elapsed=android.os.SystemClock.elapsedRealtime()-start
        if (!DlnaCompatibility.stale(elapsed))return first
        // The two SOAP replies can straddle a sleep gap. Discard a mixed sample, even if
        // it says STOPPED. One bounded recheck avoids acting on old position or ownership.
        AppJournal.activity("DLNA_RECHECK","queryMs=$elapsed")
        val second=sample(target)
        if (DlnaCompatibility.stale(android.os.SystemClock.elapsedRealtime()-start-elapsed))
            throw SocketTimeoutException("stale AVTransport status")
        return second
    }
    private fun sample(target:Renderer):ReceiverStatus {
        val status=fields(command(target,"GetTransportInfo")).getValue("CurrentTransportState")
        val info=try { fields(command(target,"GetPositionInfo")) } catch (e:Exception) {
            if(e.lanDenied())throw e
            emptyMap()
        }
        return ReceiverStatus(status,transportMillis(info["RelTime"]),transportMillis(info["TrackDuration"]),
            DlnaCompatibility.trackUri(info["TrackURI"]))
    }
}

internal class TransportRejected(val fault:Int) : java.io.IOException("DLNA command rejected")

internal data class CastTrack(val key:String,val title:String,val uri:Uri,val mime:String,val factory:DataSource.Factory,
                              val durationMs:Long = -1L, val format:CastFormat=CastFormat(mime,mime),
                              val depth:Int=0, val sampleRate:Int=0, val channels:Int=0)

/** The renderer receives a per-session expiring path, never a file path, account URL or headers. */
internal class TrackRelay(private val target:Renderer, private val track:CastTrack, scope:CoroutineScope):Closeable {
    val local: InetAddress = target.lan?.address ?: DatagramSocket().use { it.connect(target.peer,target.endpoint.port); it.localAddress }
    private val signal = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    val health = DlnaTransferHealth()
    fun requestPoll() { signal.trySend(Unit) }
    suspend fun waitForPoll(ms:Long) { withTimeoutOrNull(ms) { signal.receiveCatching() } }
    private val server=ServerSocket(0,4,local)
    private val path="/"+java.util.UUID.randomUUID()+relayExtension(track.mime)
    val url="http://"+local.hostAddress+":"+server.localPort+path
    fun select() { Dlna.command(target,"SetAVTransportURI",url,track.title,track.mime) }
    fun announceNext() { Dlna.command(target,"SetNextAVTransportURI",url,track.title,track.mime) }
    private val clients=mutableSetOf<Socket>()
    @Volatile var lastSeen=android.os.SystemClock.elapsedRealtime()
        private set
    @Volatile var firstTransfer=0L
        private set
    private val worker=scope.launch(Dispatchers.IO) {
        while(isActive && !server.isClosed){
            val client=try { server.accept() }catch(_:IOException){break}
            if(client.inetAddress!=target.peer || synchronized(clients){ server.isClosed || clients.size>=3 || !clients.add(client) }){
                client.close()
                continue
            }
            launch {
                try { client.use { serve(it) } }
                catch(e:Exception) {
                    if (!server.isClosed) {
                        val peerClosed = e is java.net.SocketException && firstTransfer > 0
                        AppJournal.activity(if (peerClosed) "DLNA_RELAY" else "DLNA_ERROR",
                            "relay=${dlnaFailure(e)} reason=${e.javaClass.simpleName} started=${firstTransfer > 0} idleMs=${android.os.SystemClock.elapsedRealtime()-lastSeen}")
                    }
                }
                finally { synchronized(clients){ clients.remove(client) } }
            }
        }
    }
    private fun serve(client:Socket) {
        client.soTimeout=5000
        runCatching { client.keepAlive = true }
        val input=client.getInputStream().buffered()
        val output=client.getOutputStream().buffered(64 * 1024)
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
        var ticket=0L
        val audio = track.mime.startsWith("audio/")
        try {
            relayAudio(track,lines,request[0],output,RelayMode.DLNA,body={ start, total ->
                ticket=health.opened()
                if (audio) {
                    val hint=DlnaTransfer.bufferHint(total,track.durationMs)
                    val effective=runCatching {
                        if(client.sendBufferSize < hint) client.sendBufferSize=hint
                        client.sendBufferSize
                    }.getOrDefault(-1)
                    AppJournal.activity("DLNA_STREAM", "rangeStart=$start total=$total sendBytes=$effective requested=$hint")
                }
            },sent={
                val now=android.os.SystemClock.elapsedRealtime()
                if (firstTransfer==0L) firstTransfer=now
                lastSeen=now
            }) { !server.isClosed }
        } catch (e:IOException) {
            if (audio && !server.isClosed && health.interrupted(ticket,android.os.SystemClock.elapsedRealtime())) requestPoll()
            throw e
        }
    }
    override fun close(){
        signal.close()
        server.close()
        synchronized(clients){ clients.forEach { runCatching { it.close() } } }
        worker.cancel()
    }
}


internal enum class RelayMode(val label:String,val failureEvent:String) {
    DLNA("dlna","DLNA_ERROR"), WEB("web","CAST_ERROR"), LYRICS("lyrics","CAST_ERROR")
}

/** Client range errors and upstream I/O failures require different responses. */
internal enum class RelayFailure(val http:String) {
    RANGE("416 Range Not Satisfiable"), TIMEOUT("504 Gateway Timeout"), SOURCE("502 No Audio");
    companion object {
        fun classify(error:IOException,hasRange:Boolean):RelayFailure {
            val causes=generateSequence<Throwable>(error){it.cause}.take(8)
            if(hasRange && causes.any {
                (it is DataSourceException && it.reason==PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) ||
                    (it is HttpDataSource.InvalidResponseCodeException && it.responseCode==416)
            })return RANGE
            return if(causes.any { it is SocketTimeoutException || (it is DataSourceException &&
                it.reason==PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT) }) TIMEOUT else SOURCE
        }
    }
}

internal fun relayAudio(track:CastTrack,lines:List<String>,method:String,output:BufferedOutputStream,
                        mode:RelayMode,body:((Long,Long)->Unit)?=null,sent:(()->Unit)?=null,open:()->Boolean) {
        fun send(text:String,reason:String="response"){
            val code = text.take(3).toIntOrNull() ?: -1
            if (code in 200..299) AppJournal.activity("CAST_AUDIO","mode=${mode.label} http=$code method=$method")
            if (code >= 400) AppJournal.activity(mode.failureEvent,"mode=${mode.label} phase=relay relayHttp=$code reason=$reason method=$method")
            output.write(("HTTP/1.1 "+text+"\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray());output.flush() }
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
                catch(e:IOException){
                    val fault=RelayFailure.classify(e,range!=null)
                    return send(fault.http,"open_${fault.name.lowercase()}")
                }
            if(size==0L && range!=null)return send(RelayFailure.RANGE.http,"end_of_stream")
            if(size==0L || size>Long.MAX_VALUE-from)return send(RelayFailure.SOURCE.http,"invalid_length")
            val last=if(size>0) minOf(end,from+size-1) else end
            var left=if(last==Long.MAX_VALUE) -1L else last-from+1
            val partial=range!=null && last!=Long.MAX_VALUE
            if(!partial && from!=0L)return send(RelayFailure.SOURCE.http,"unknown_length")
            val status=if(partial) "206 Partial Content\r\nContent-Range: bytes $from-$last/"+(if(size>0) (size+from).toString() else "*") else "200 OK"
            send(status+"\r\nAccept-Ranges: bytes\r\ntransferMode.dlna.org: Streaming\r\nContent-Type: "+track.mime+
                if(left>=0) "\r\nContent-Length: $left" else "")
            if(method=="HEAD") return
            body?.invoke(from,if(size>0) from+size else -1)
            val buf=ByteArray(32768)
            while(left!=0L && open()) {
                val len=try { src.read(buf,0,if(left<0) buf.size else minOf(left,buf.size.toLong()).toInt()) }
                catch(e:IOException) {
                    AppJournal.activity(mode.failureEvent,"mode=${mode.label} phase=read type=${dlnaFailure(e)}")
                    if(mode==RelayMode.DLNA)throw e
                    break
                }
                if(len<=0) {
                    if(left>0) AppJournal.activity(mode.failureEvent,"mode=${mode.label} phase=read type=short remaining=$left")
                    if(left>0 && mode==RelayMode.DLNA)throw EOFException("early relay EOF")
                    break
                }
                output.write(buf,0,len)
                sent?.invoke()
                if(left>0) left-=len
            }
            output.flush()
        } finally { src.close() }
    }
