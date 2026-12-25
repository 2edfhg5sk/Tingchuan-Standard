// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.content.Context
import btm.m.auraplayer.data.AppJournal
import android.net.wifi.WifiManager
import androidx.compose.runtime.mutableStateOf
import java.io.Closeable
import java.net.*
import java.util.UUID
import kotlinx.coroutines.*

/** Opt-in, single item ContentDirectory. Only the address accepted on the phone can fetch the item. */
internal class SongLibrary(context:Context, private val track:CastTrack, private val scope:CoroutineScope):Closeable {
    private val lan=screenNetwork(context)
    private val address=lan.first
    private val group=InetSocketAddress("239.255.255.250",1900)
    private val card=NetworkInterface.getByInetAddress(address)
    private val wifi=context.applicationContext.getSystemService(WifiManager::class.java)
        ?.createMulticastLock("tingchuan:library")
    private val server=ServerSocket(0,5,address)
    private val root="http://"+address.hostAddress+":"+server.localPort
    private val udn="uuid:"+UUID.randomUUID()
    private val type="urn:schemas-upnp-org:device:MediaServer:1"
    private val cd="urn:schemas-upnp-org:service:ContentDirectory:1"
    private val cm="urn:schemas-upnp-org:service:ConnectionManager:1"
    private val targets=listOf("upnp:rootdevice",udn,type,cd,cm)
    private val worker=CoroutineScope(scope.coroutineContext+SupervisorJob(scope.coroutineContext[Job])+Dispatchers.IO)
    private val udp=try {MulticastSocket(null)}catch(e:Exception){server.close();throw e}
    private val clients=mutableSetOf<Socket>()
    val pending=mutableStateOf(listOf<InetAddress>())
    val allowed=mutableStateOf("")
    @Volatile private var receiver:InetAddress?=null
    @Volatile private var relay:TrackRelay?=null
    @Volatile private var activity=android.os.SystemClock.elapsedRealtime()
    fun playbackRemaining(now:Long, duration:Long):Long {
        val first=relay?.firstTransfer ?: 0L
        return if (first>0L) (duration-(now-first)).coerceAtLeast(0L) else 0L
    }
    val lastSeen get()=maxOf(activity,relay?.lastSeen?:0L)
    @Volatile private var url=""
    private fun local(ip:InetAddress)=ip!=address && sameSubnet(address.address,ip.address,lan.second)
    private fun send(msg:String,dest:SocketAddress) {
        val data=msg.toByteArray()
        runCatching { udp.send(DatagramPacket(data,data.size,dest)) }
    }
    private fun announce(dest:SocketAddress=group,query:String?=null) {
        for(t in targets) {
            if(query!=null && query!="ssdp:all" && !query.equals(t,true))continue
            val prefix=if(query==null)"NOTIFY * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nNT: $t\r\nNTS: ssdp:alive"
                else "HTTP/1.1 200 OK\r\nEXT:\r\nST: $t"
            val id=if(t==udn)t else "$udn::$t"
            send("$prefix\r\nUSN: $id\r\nSERVER: Android/13 UPnP/1.0 TC/1.0\r\nLOCATION: $root/device.xml\r\nCACHE-CONTROL: max-age=90\r\n\r\n",dest)
        }
    }
    init {
        try {
            wifi?.acquire()
            udp.reuseAddress=true
            udp.bind(InetSocketAddress(1900))
            udp.networkInterface=card
            udp.timeToLive=1
            udp.joinGroup(group,card)
        } catch(e:Exception){close();throw e}
        worker.launch {
            while(isActive) {announce();delay(35000)}
        }
        worker.launch {
            val data=ByteArray(4096)
            while(isActive) {
                val packet=DatagramPacket(data,data.size)
                try {udp.receive(packet)}catch(_:Exception){break}
                if(!local(packet.address))continue
                val msg=String(data,0,packet.length)
                if(!msg.startsWith("M-SEARCH * HTTP/1.1",true) || !msg.contains("ssdp:discover",true))continue
                val st=msg.lineSequence().firstOrNull{it.startsWith("ST:",true)}?.substringAfter(':')?.trim() ?: continue
                announce(packet.socketAddress,st)
            }
        }
        worker.launch {
            while(isActive){
                val c=try {server.accept()}catch(_:Exception){break}
                if(!local(c.inetAddress) || synchronized(clients){server.isClosed || clients.size>=6 || !clients.add(c)}){
                    c.close();continue
                }
                launch {
                    try {c.use{serve(it)}}catch(e:Exception){
                        if(!server.isClosed)AppJournal.activity("CAST_ERROR","library_serve=${dlnaFailure(e)}")
                    }
                    finally {synchronized(clients){clients.remove(c)}}
                }
            }
        }
    }
    suspend fun approve(ip:InetAddress) {
        if(ip !in pending.value || receiver!=null || server.isClosed)return
        withContext(Dispatchers.IO){
            synchronized(this@SongLibrary) {
                if(server.isClosed || receiver!=null)return@synchronized
                val peer=Renderer("TV",okhttp3.HttpUrl.Builder().scheme("http").host(ip.hostAddress!!).port(1900).build(),cd,ip)
                val r=TrackRelay(peer,track,scope)
                AppJournal.activity("CAST_LIBRARY","relay_ready")
                relay=r
                url=r.url
                receiver=ip
                activity=android.os.SystemClock.elapsedRealtime()
            }
            announce()
        }
        allowed.value=ip.hostAddress.orEmpty()
        pending.value=emptyList()
    }
    private fun xml(s:String)=s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;")
    private fun device():String {
        fun svc(name:String,urn:String) = "<service><serviceType>$urn</serviceType><serviceId>urn:upnp-org:serviceId:$name</serviceId><SCPDURL>/$name.xml</SCPDURL><controlURL>/$name</controlURL><eventSubURL>/events</eventSubURL></service>"
        return """<root xmlns="urn:schemas-upnp-org:device-1-0"><specVersion><major>1</major><minor>0</minor></specVersion><URLBase>$root/</URLBase><device><deviceType>$type</deviceType><friendlyName>听川 · 本曲</friendlyName><manufacturer>Tingchuan</manufacturer><modelName>TC Music</modelName><UDN>$udn</UDN><serviceList>${svc("ContentDirectory",cd)}${svc("ConnectionManager",cm)}</serviceList></device></root>"""
    }
    private fun schema(directory:Boolean):String {
        val actions=if(directory) mapOf("Browse" to "ObjectID BrowseFlag Filter StartingIndex RequestedCount SortCriteria|Result NumberReturned TotalMatches UpdateID","GetSystemUpdateID" to "|Id","GetSearchCapabilities" to "|SearchCaps","GetSortCapabilities" to "|SortCaps")
            else mapOf("GetProtocolInfo" to "|Source Sink","GetCurrentConnectionIDs" to "|ConnectionIDs","GetCurrentConnectionInfo" to "ConnectionID|RcsID AVTransportID ProtocolInfo PeerConnectionManager PeerConnectionID Direction Status")
        val vars=mutableSetOf<String>()
        val body=actions.map { (name,args) ->
            val text=args.split('|').mapIndexed { i,part ->
                val dir=if(i==0)"in" else "out"
                part.split(' ').filter{it.isNotEmpty()}.joinToString("") {
                    vars.add(it)
                    "<argument><name>$it</name><direction>$dir</direction><relatedStateVariable>A_ARG_TYPE_$it</relatedStateVariable></argument>"
                }
            }.joinToString("")
            "<action><name>$name</name><argumentList>$text</argumentList></action>"
        }.joinToString("")
        val types=vars.joinToString("") {
            val kind=when(it) {
                "StartingIndex","RequestedCount","NumberReturned","TotalMatches","UpdateID","Id"->"ui4"
                "RcsID","AVTransportID","PeerConnectionID","ConnectionID"->"i4"
                else->"string"
            }
            """<stateVariable sendEvents="no"><name>A_ARG_TYPE_$it</name><dataType>$kind</dataType></stateVariable>"""
        }
        return """<scpd xmlns="urn:schemas-upnp-org:service-1-0"><specVersion><major>1</major><minor>0</minor></specVersion><actionList>$body</actionList><serviceStateTable>$types</serviceStateTable></scpd>"""
    }
    private fun browse(ip:InetAddress,body:String):String {
        fun field(name:String)=Regex("<(?:[\\w.-]+:)?$name\\s*>([^<]{0,96})<").find(body)?.groupValues?.get(1)?.trim()
        val rootMeta=field("ObjectID")=="0" && field("BrowseFlag")=="BrowseMetadata"
        val permitted=ip==receiver
        if(permitted)activity=android.os.SystemClock.elapsedRealtime()
        val video=track.mime=="video/mp4"
        val kind=if(video)"videoItem.movie" else "audioItem.musicTrack"
        val title=if(permitted)xml(track.title.filterNot(Char::isISOControl).take(240)) else "请在手机上允许本设备后重新进入"
        val media=if(permitted)"""<res protocolInfo="http-get:*:${track.mime}:*">$url</res>""" else ""
        val content=if(rootMeta)"""<container id="0" parentID="-1" restricted="1" childCount="1"><dc:title>听川</dc:title><upnp:class>object.container</upnp:class></container>"""
            else """<item id="1" parentID="0" restricted="1"><dc:title>$title</dc:title><upnp:class>object.item.$kind</upnp:class>$media</item>"""
        val skip=(field("StartingIndex")?.toIntOrNull() ?: 0)>0
        val count=if(skip)0 else 1
        val result="""<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">${if(skip)"" else content}</DIDL-Lite>"""
        return "<Result>"+xml(result)+"</Result><NumberReturned>$count</NumberReturned><TotalMatches>1</TotalMatches><UpdateID>"+(if(permitted)2 else 1)+"</UpdateID>"
    }
    private fun serve(c:Socket) {
        c.soTimeout=4500
        val input=c.getInputStream().buffered()
        val raw=StringBuilder()
        while(raw.length<8192 && !raw.endsWith("\r\n\r\n")){
            val b=input.read()
            if(b<0)return
            raw.append(b.toChar())
        }
        if(!raw.endsWith("\r\n\r\n"))return
        val headers=raw.lines()
        val path=headers.first().split(' ').getOrNull(1) ?: return
        val ip=c.inetAddress
        fun header(name:String)=headers.firstOrNull{it.startsWith("$name:",true)}?.substringAfter(':')?.trim()
        fun reply(body:String){
            val bytes=body.toByteArray()
            val out=c.getOutputStream()
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/xml; charset=utf-8\r\nContent-Length: "+bytes.size+"\r\nConnection: close\r\n\r\n").toByteArray())
            out.write(bytes)
        }
        if(headers.first().startsWith("GET ")) {
            when(path){
                "/device.xml"->reply(device())
                "/ContentDirectory.xml"->reply(schema(true))
                "/ConnectionManager.xml"->reply(schema(false))
            }
            return
        }
        if(!headers.first().startsWith("POST ") || path !in listOf("/ContentDirectory","/ConnectionManager"))return
        val len=header("Content-Length")?.toIntOrNull()?.takeIf{it in 1..32768} ?: return
        val bytes=ByteArray(len)
        java.io.DataInputStream(input).readFully(bytes)
        val action=header("SOAPAction")?.trim('"')?.substringAfter('#') ?: return
        val service=if(path=="/ContentDirectory")cd else cm
        val args=when(action) {
            "GetProtocolInfo"->"<Source>http-get:*:"+track.mime+":*</Source><Sink/>"
            "GetCurrentConnectionIDs"->"<ConnectionIDs>0</ConnectionIDs>"
            "GetCurrentConnectionInfo"->"<RcsID>-1</RcsID><AVTransportID>-1</AVTransportID><ProtocolInfo>http-get:*:"+track.mime+":*</ProtocolInfo><PeerConnectionManager/><PeerConnectionID>-1</PeerConnectionID><Direction>Output</Direction><Status>OK</Status>"
            "GetSystemUpdateID"->"<Id>"+(if(ip==receiver)2 else 1)+"</Id>"
            "GetSearchCapabilities"->"<SearchCaps/>"
            "GetSortCapabilities"->"<SortCaps/>"
            "Browse"->{
                if(receiver==null)worker.launch(Dispatchers.Main) {
                    if(receiver==null && ip !in pending.value) pending.value=(pending.value+ip).takeLast(6)
                }
                browse(ip,String(bytes))
            }
            else->return
        }
        reply("""<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:${action}Response xmlns:u="$service">$args</u:${action}Response></s:Body></s:Envelope>""")
    }
    @Synchronized override fun close() {
        worker.cancel();udp.close();server.close()
        synchronized(clients){clients.forEach{runCatching{it.close()}}}
        relay?.close()
        if(wifi?.isHeld==true)wifi.release()
    }
}
