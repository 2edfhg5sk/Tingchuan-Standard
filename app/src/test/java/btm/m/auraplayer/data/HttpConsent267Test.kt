package btm.m.auraplayer.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class HttpConsent267Test {
    private val source=FusionScript.Source("a","测试","洛雪候选",true)
    private val allowed=source.copy(httpConsent=true)
    private val fields=mapOf("user-agent" to "fixture","ver" to "2.0.0","source-ver" to "1.0.0","tag" to "0a1b")
    private fun ok(item:FusionScript.Source=allowed,url:String="http://source.example.org/song/1",
                   method:String="GET",headers:Map<String,String> = fields,body:String="") =
        SourceRepair.httpAllowed(item,url.toHttpUrl(),method,headers,body)

    @Test fun optInIsPerSource(){
        assertFalse(ok(source))
        assertTrue(ok())
        assertFalse(ok(allowed.copy(enabled=false)))
        assertFalse(ok(allowed.copy(httpConsent=false)))
        assertFalse(ok(source.copy(key="b")))
        assertNotEquals(source,allowed)
        assertFalse(FusionScript.permitted("http://source.example.org/song/1"))
        assertTrue(FusionScript.permitted("https://source.example.org/song/1"))
        assertTrue(FusionScript.httpsAllowed("https://source.example.org:8443/song/1"))
        assertTrue(FusionScript.httpsAllowed("https://88.lxmusic.xn--fiqs8s/rconfig?e=x&v=8"))
        assertTrue(FusionScript.httpMediaAllowed("http://source.example.org:8928/audio.mp3"))
        assertTrue(FusionScript.httpsAllowed("https://127.0.0.1:8443/song/1"))
    }
    @Test fun wanTemplateNeverUsesHttp(){
        val wan=FusionScript.Source("3035916d00df1a4c44e5cd19fb00ee7f7b3da0cca6847e2df55c152146c3b4a7","wan","洛雪 · 待配置",true,configured=true)
        assertFalse(SourceRepair.supportsHttp(wan))
        assertFalse(ok(allowed.copy(key=wan.key,configured=true)))
        assertTrue(FusionScript.permitted("https://api.vsaa.cn/api/music/"))
    }
    @Test fun trustedEndpointsPermitLocalNamesAndCustomPorts(){
        for(address in listOf("http://localhost","http://127.0.0.1","http://[::1]","http://foo.local",
            "http://10.0.0.1/a","http://192.168.1.2/a")) assertTrue(address,ok(url=address))
        for(address in listOf("http://u:p@host.example.org","http://host.example.org/#value","https://host.example.org"))
            assertFalse(address,ok(url=address))
        assertTrue(ok(url="http://host.example.org:8080/song/1"))
        assertTrue(ok(url="http://175.27.166.236:8928/kwstream?id=1"))
        assertTrue(ok(url="http://103.79.184.97/api/music/url?source=kg&key=fixture"))
        assertFalse(FusionScript.client.followRedirects)
        assertFalse(FusionScript.client.followSslRedirects)
    }
    @Test fun allMethodsBodiesQueriesAndHeadersWorkWhenEnabled(){
        assertTrue(ok(method="POST",body="title=test"))
        assertTrue(ok(method="POST",body="x".repeat(65536)))
        assertFalse(ok(method="POST",body="x".repeat(65537)))
        for(method in listOf("PUT","PATCH","DELETE","HEAD","OPTIONS","PROPFIND","REPORT")) assertTrue(method,ok(method=method))
        assertFalse(ok(method="GET",body="x"))
        assertFalse(ok(method="TRACE"))
        assertTrue(ok(url="http://host.example.org/?key=fixture&token=fixture&card_key=fixture"))
        assertFalse(ok(headers=fields+("cookie" to "x")))
        assertFalse(ok(headers=fields+("authorization" to "x")))
        assertFalse(ok(headers=fields+("x-card-key" to "x")))
        val withHeaders=allowed.copy(headerConsent=true)
        assertTrue(SourceRepair.supportsHeaders(withHeaders))
        assertTrue(ok(item=withHeaders,headers=fields+("cookie" to "x")+("authorization" to "Bearer y")+("x-card-key" to "z")+("referer" to "https://example.org/")))
        assertFalse(ok(item=withHeaders,headers=fields+("host" to "evil.example.org")))
        assertFalse(ok(item=withHeaders,headers=fields+("user-agent" to "bad\nvalue")))
        assertFalse(ok(headers=fields+("user-agent" to "bad\nvalue")))
        assertFalse(ok(headers=fields+("tag" to "abc")))
    }
    @Test fun bothAdaptersStayScoped(){
        assertTrue(ok(allowed.copy(kind="MusicFree"),headers=emptyMap()))
        val mfHeaders=allowed.copy(kind="MusicFree",headerConsent=true)
        assertTrue(ok(mfHeaders,headers=mapOf("x-api-key" to "fixture")))
        for(id in listOf("4f677c4c655ffe353116db8921fd8b14aa06bb6c94787f317863ec33a637e2c4",
            "dfbba18d9e949a9fcfc74e4ca8a8be64ae7105524110314ed29159372307ce3f")){
            assertTrue(ok(allowed.copy(key=id)))
            assertTrue(SourceRepair.advisory(id,true)!!.contains("已开启"))
            assertEquals("当前接口需要 HTTPS 地址", SourceRepair.advisory(id,false))
            assertFalse(SourceRepair.advisory(id,false)!!.contains("允许 HTTP 接口"))
        }
    }
}
