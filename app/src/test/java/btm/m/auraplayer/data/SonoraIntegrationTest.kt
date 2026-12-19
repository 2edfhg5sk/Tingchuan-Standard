package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test

class SovelynthraIntegrationTest {
    @Test fun neverDispatchHomeOrImages() {
        for (u in listOf("https://www.kugou.com/","https://www.kugou.com/q.png?x=1","https://kugou.com/x.jpg")) assertFalse(catalogLink(u,true,true))
        assertTrue(catalogLink("https://www.kugou.com/",true,false))
    }
    @Test fun restrictHostsAndPorts() {
        for (u in listOf("https://kugou.com.invalid/auth","https://a@kugou.com/auth","https://kugou.com:234/auth","http://kugou.com/auth","intent://kugou.com/authorize","https://kugou.com\\@evil.com/x")) assertFalse(catalogLink(u,true,true))
    }
    @Test fun providerIsolation() {
        assertTrue(catalogLink("https://test.douyin.com/fixture?state=1",false,true))
        assertFalse(catalogLink("https://test.douyin.com/fixture?state=1",true,true))
        assertFalse(catalogLink("https://test.kugou.com/fixture",false,true))
    }
    @Test fun fingerprintAndType() {
        val lx="lx.on(EVENT_NAMES.request);send(EVENT_NAMES.inited,{})"
        assertEquals("洛雪",FusionScript.format(lx))
        assertEquals("MusicFree",FusionScript.format("module.exports={getMediaSource(){}}"))
        assertTrue(runCatching {FusionScript.format("plain text")}.isFailure)
        assertEquals(64,FusionScript.digest(lx).length)
        assertNotEquals(FusionScript.digest(lx),FusionScript.digest(lx+"2"))
    }
    @Test fun skipOnlyTriedScript() {
        val a=FusionScript.Source("a","同名","洛雪",true)
        val b=a.copy(key="b",kind="MusicFree")
        val list=listOf(a,a.copy(key="c",enabled=false),b)
        assertEquals(listOf(a,b),FusionScript.candidates(list,emptySet()))
        assertEquals(listOf(b),FusionScript.candidates(list,setOf(a.tag)))
        assertTrue(FusionScript.candidates(list,setOf(a.tag,b.tag)).isEmpty())
    }
}
