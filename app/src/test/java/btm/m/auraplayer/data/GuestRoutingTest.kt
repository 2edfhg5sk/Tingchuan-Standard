package btm.m.auraplayer.data

import btm.m.auraplayer.lyrics.*
import btm.m.auraplayer.playback.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetAddress

class GuestRoutingTest {
    private val song=Song(4,"同一首歌","甲 / 乙","原专辑",duration=198000L,
        uri="aura://catalog/qishui/123456789100",cloud=true,provider=QS)
    @Test fun sameProviderThenExactAlternative(){
        val second=song.copy(uri="aura://catalog/qishui/123456789101",duration=198700L)
        val other=song.copy(provider=KW,uri="aura://catalog/kuwo/22",artist="乙 / 甲")
        val rows=listOf(other,song,second,second)
        assertEquals(listOf(second,other),RecordingLyrics.rank(song,rows,nativeSources))
        assertEquals(listOf(second),RecordingLyrics.rank(song,rows,listOf(QS)))
    }
    @Test fun rejectWrongVersions(){
        val candidate=song.copy(provider=KW,uri="aura://catalog/kuwo/23")
        val rows=listOf(candidate.copy(title="同一首歌 (Live)"),candidate.copy(artist="甲"),
            candidate.copy(duration=209100),candidate.copy(album="现场"), candidate.copy(title="同一首歌 (伴奏)"))
        assertTrue(RecordingLyrics.rank(song,rows,nativeSources).isEmpty())
    }
    @Test fun missingNotInstrumental(){
        fun row(text:String)=LyricLine(text,null,0,1000,false,null,null,null)
        assertTrue(RecordingLyrics.placeholder(listOf(row("暂无歌词"))))
        assertFalse(RecordingLyrics.placeholder(listOf(row("纯音乐，请欣赏"))))
        assertFalse(RecordingLyrics.placeholder(listOf(row("暂无歌词"),row("唱给你听"))))
    }
    @Test fun noRetriesOnlyOnDefinitiveMiss(){
        assertTrue(definitiveMiss(IOException(CatalogNoStream())))
        assertTrue(definitiveMiss(IOException("UNAVAILABLE_SONG")))
        assertFalse(definitiveMiss(java.net.SocketTimeoutException()))
        assertFalse(definitiveMiss(IOException("CATALOG_UNAVAILABLE")))
    }
    @Test fun v6OnlyPreserved(){
        val a=InetAddress.getByName("2001:db8::1")
        val b=InetAddress.getByName("2001:db8::2")
        val v4=InetAddress.getByName("192.0.2.8")
        val all=listOf(a,b,v4)
        assertEquals(all,playbackAddresses(all,true))
        assertEquals(listOf(a,b),playbackAddresses(listOf(a,b),false))
        assertEquals(listOf(v4,a),playbackAddresses(all,false))
    }
    @Test fun publicSodaTicketRotation(){
        val id="7654496187366426641"
        val url="https://v1.douyinvod.com/ticket/abcdefghijklmnopqrstuvwxyz12345678/?br=128&mime_type=audio"
        val key=CatalogClient.sodaFileKey(id,url)
        assertNotNull(key)
        assertEquals(key,CatalogClient.sodaFileKey(id,url.replace("v1.","v2.").replace("ticket","newticket")))
        assertNotEquals(key,CatalogClient.sodaFileKey(id,url.replace("128","320")))
        assertNotEquals(key,CatalogClient.sodaFileKey(id,url.replace("abcd","abcd1")))
        assertNotEquals(key,CatalogClient.sodaFileKey(id+"0",url))
        assertNull(CatalogClient.sodaFileKey(id,url.replace("v1.","fake")))
        assertNull(CatalogClient.sodaFileKey(id,url.replace("https","http")))
    }
    @Test fun bluetoothPositionAfterSeek(){
        val rows=listOf(100,800,800,2000).map{ LyricLine("x",null,it,it+500,false,null,null,null) }
        assertEquals(-1,bluetoothIndex(rows,99))
        assertEquals(2,bluetoothIndex(rows,800))
        assertEquals(3,bluetoothIndex(rows,3500))
        assertEquals(0,bluetoothIndex(rows,300))
        assertEquals(-1,bluetoothIndex(emptyList(),300))
    }
    @Test fun remoteClockIsBounded(){
        assertEquals(3723450L,transportMillis("01:02:03.450"))
        for (bad in listOf(null,"NOT_IMPLEMENTED","00:00:NaN","00:75:10","00:00:63","-1:01:01"))
            assertEquals(-1L,transportMillis(bad))
    }
    @Test fun remoteStopIsNotAlwaysCompletion(){
        assertFalse(finishedRemotely(180000,15000,0))
        assertFalse(finishedRemotely(180000,-1,180000))
        assertFalse(finishedRemotely(-1,170000,0))
        assertTrue(finishedRemotely(180000,178000,0))
        assertTrue(finishedRemotely(180000,175000,180000))
        assertFalse(finishedRemotely(4000,1200,0))
    }
    @Test fun dlnaBoundToResponder(){
        val peer=InetAddress.getByName("192.168.20.8")
        fun check(path:String)=Dlna.target("HTTP/1.1 200 OK\r\nLocation: $path\r\n\r\n",peer)
        assertNotNull(check("http://192.168.20.8:1400/device.xml"))
        assertNull(check("http://localhost/device.xml"))
        assertNull(check("http://192.168.20.9/control"))
        assertNull(check("http://name@192.168.20.8/control"))
        assertNull(check("http://192.168.20.8.example.com/control"))
        assertFalse(Dlna.trusted("http://127.0.0.1/control".toHttpUrl(),InetAddress.getByName("127.0.0.1")))
    }
}
