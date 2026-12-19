package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test
class Edition120Test {
    @Test fun hosts(){
        assertTrue(FusionScript.permitted("https://dynamic.example.org/song"))
        for (url in listOf("https://127.0.0.1/", "https://device.local/", "http://host.example/", "file:///path", "https://user@example.org/", "https://host.example:8080/")) assertFalse(FusionScript.permitted(url))
        for (ip in listOf("127.0.0.1","10.0.2.2","169.254.169.254","192.168.1.1","100.64.0.1","::1","fd12::1","2002:7f00:1::1")) assertFalse(FusionScript.publicIp(java.net.InetAddress.getByName(ip)))
        assertTrue(FusionScript.publicIp(java.net.InetAddress.getByName("8.8.8.8")))
        for (h in listOf("127.0.0.1","a.local","a.com:80","*.example.com","a..com","a@b.org")) assertFalse(FusionScript.validHost(h))
    }
    @Test fun challenges(){
        assertTrue(supportsChallenge("https://graph.qq.com/oauth2.0/authorize?state=demo",1,true))
        assertFalse(supportsChallenge("https://graph.qq.com.evil.example/oauth2.0/authorize?state=demo",1,true))
        assertFalse(supportsChallenge("https://open.weixin.qq.com/qr.png",2,true))
        assertFalse(supportsChallenge("https://www.douyin.com/",0,false))
    }
    @Test fun search(){
        val a=Song(2,"同名","歌手","专辑",uri="aura://catalog/$KG/a",provider=KG,cloud=true)
        val b=a.copy(provider=QS,uri="aura://catalog/$QS/b")
        val ids=listOf(KG,QS);val pages=listOf(listOf(a,a),listOf(b))
        assertEquals(2,mergedHits(ids,pages,SearchCategory.SONG).items.distinctBy { it.key }.size)
        assertEquals(listOf(a,b),mergedHits(ids,pages,SearchCategory.ARTIST).items.single().group)
        assertEquals(1,mergedHits(ids,pages,SearchCategory.ALBUM).items.size)
        assertEquals(MIX,AuraSettings.normalizeCloudSearchSource(MIX))
    }
}
