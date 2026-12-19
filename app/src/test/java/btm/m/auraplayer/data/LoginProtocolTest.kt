// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException

class LoginProtocolTest {
    @Test fun validationPageIsNotTreatedAsNetworkFailure() {
        val problem = runCatching { loginPayload("  <html><script>verify</script></html>") }.exceptionOrNull()
        assertTrue(problem is LoginIssue)
        assertTrue(loginError("验证账号", problem as Exception).contains("验证网页"))
    }
    @Test fun musicSiteMustProvideBothFields() {
        assertNull(musicWebSession(KG,"userid=12"))
        assertNull(musicWebSession(KG,"userid=0; token=demo"))
        assertNull(musicWebSession(KG,"userid=1; userid=2; token=demo"))
        assertNull(musicWebSession(KG,"userid=1; token=demo\n"))
    }
    @Test fun kugouSessionNeverStoresDeviceId() {
        // dfid 是设备级标识，由 ConceptBridge.device() 读取已持久化值后统一附加；会话不固化旧 dfid。
        val result=musicWebSession(KG,"userid=123; token=fixture; dfid=abcDEF123")!!
        assertEquals("token=fixture; userid=123",result.value)
        assertEquals("123",result.accountId)
        val plain=musicWebSession(KG,"userid=123; token=fixture")!!
        assertEquals("token=fixture; userid=123",plain.value)
    }
    @Test fun onlyMusicFieldsSurvive() {
        val result=musicWebSession(KG,"unrelated=123; userid=123; token=fixture==")!!
        assertEquals("123",result.accountId)
        assertEquals("token=fixture==; userid=123",result.value)
        assertNull(musicWebSession(QS,result.value))
    }
    @Test fun desktopNeverInvokesApp() {
        val origin="https://www.kugou.com/"
        val dest="weixin://authorize?state=demo"
        assertTrue(authClients(origin,dest,true,true).isEmpty())
        assertTrue(authClients(origin,dest,false,false).isEmpty())
        assertEquals(listOf("com.tencent.mm"),authClients(origin,dest,false,true))
    }
    @Test fun untrustedTargetsAreBlocked() {
        assertTrue(authClients("https://www.kugou.com.example/","weixin://authorize?state=demo",false,true).isEmpty())
        assertTrue(authClients("https://www.kugou.com/","weixin://home?next=login",false,true).isEmpty())
        assertTrue(authClients("https://www.kugou.com/","intent://authorize?state=demo",false,true).isEmpty())
    }
    @Test fun errorTextDoesNotContainRequestContent() {
        assertFalse(loginError("验证账号", java.io.IOException("private URL")).contains("private"))
        assertTrue(loginError("验证账号", LoginHttp(429)).contains("频繁"))
    }
    @Test fun cancellationStopsRetry() = runBlocking {
        var calls = 0
        val error = runCatching { retryLoginRead<Unit> { calls++; throw CancellationException() } }.exceptionOrNull()
        assertTrue(error is CancellationException); assertEquals(1,calls)
    }
    @Test fun sodaCookieImportNeedsSessionFieldAndNormalizes() {
        assertEquals("sessionid=s1; ttwid=t1", sodaCookieText("Cookie: sessionid=s1; ttwid=t1; sessionid=s1"))
        assertNull(sodaCookieText("ttwid=t1; odin_tt=t2"))
        assertNull(sodaCookieText("sessionid=\n"))
        assertNull(sodaCookieText("   "))
        assertEquals("sid_tt=abc", sodaCookieText("sid_tt=abc"))
    }
    @Test fun interruptedReadRetriesOnlyOnce() = runBlocking {
        var calls = 0
        val value = retryLoginRead { if (++calls == 1) throw java.net.SocketTimeoutException() else "ok" }
        assertEquals("ok",value); assertEquals(2,calls)
    }
    @Test fun transientHttp5xxRetriesButSessionExpiryDoesNot() = runBlocking {
        var calls = 0
        val value = retryLoginRead { if (++calls == 1) throw LoginHttp(503) else "ok" }
        assertEquals("ok", value); assertEquals(2, calls)
        var expired = 0
        runCatching { retryLoginRead<Unit> { expired++; throw CloudApiException(301, "SESSION_EXPIRED") } }
        assertEquals(1, expired)
    }
}
