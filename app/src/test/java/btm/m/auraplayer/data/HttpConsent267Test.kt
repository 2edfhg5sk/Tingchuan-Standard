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
    }
    @Test fun neverForAccountTemplates(){
        val wan="3035916d00df1a4c44e5cd19fb00ee7f7b3da0cca6847e2df55c152146c3b4a7"
        val card="cc5150108b833a2e1d92a0d43cca7667e571055043c51bcfca1348cca610c681"
        assertFalse(ok(allowed.copy(key=wan,configured=true)))
        assertFalse(ok(allowed.copy(key=card)))
        assertFalse(ok(allowed.copy(kind="洛雪 · 待配置")))
    }
    @Test fun noPrivateOrNonstandardEndpoint(){
        for(address in listOf("http://localhost","http://127.0.0.1","http://[::1]","http://foo.local",
            "http://host.example.org:8080","http://u:p@host.example.org","http://host.example.org/#value","https://host.example.org"))
            assertFalse(address,ok(url=address))
        assertFalse(FusionScript.client.followRedirects)
        assertFalse(FusionScript.client.followSslRedirects)
    }
    @Test fun rejectSecretsAndBodies(){
        for(field in listOf("authorization","cookie","x-client","x-token","x-card-key","x-license","x-request-key","x-api-key","X-Token","host"))
            assertFalse(field,ok(headers=fields+(field to "fixture")))
        for(key in listOf("key","token","card_key","apiKey","access_token","%6bey","signature","auth","id&token"))
            assertFalse(key,ok(url="http://host.example.org/?$key=fixture"))
        assertFalse(ok(method="POST"))
        assertFalse(ok(body="content"))
        assertFalse(ok(headers=fields+("user-agent" to "bad\nvalue")))
        assertFalse(ok(headers=fields+("tag" to "abc")))
    }
    @Test fun bothAdaptersAndTwoLegacyBuilds(){
        assertTrue(ok(allowed.copy(kind="MusicFree"),"http://host.example.org/?id=42&quality=128k",headers=emptyMap()))
        assertFalse(ok(allowed.copy(kind="MusicFree")))
        for(id in listOf("4f677c4c655ffe353116db8921fd8b14aa06bb6c94787f317863ec33a637e2c4",
            "dfbba18d9e949a9fcfc74e4ca8a8be64ae7105524110314ed29159372307ce3f")){
            assertTrue(ok(allowed.copy(key=id)))
            assertTrue(SourceRepair.advisory(id,true)!!.contains("已开启"))
            assertTrue(SourceRepair.advisory(id,false)!!.contains("允许 HTTP 接口"))
        }
    }
}
