package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test
import javax.net.ssl.SSLPeerUnverifiedException

class SourceHealth62Test {
    private var now=1L
    private val health=SourceHealth{now}
    private val qq=SourceHealth.Route("all","tx","flac")
    private val kg=qq.copy(platform="kg")
    private val wy=qq.copy(platform="wy")
    @Test fun maintenanceAndTimeoutAreScoped(){
        health.fail(qq,SourceHealth.Problem.MAINTENANCE)
        health.fail(kg,SourceHealth.Problem.TIMEOUT)
        assertNull(health.blocked(wy))
        assertNull(health.blocked(qq.copy(tier="192k")))
        assertNull(health.blocked(qq.copy(source="alternate")))
        now+=30000
        assertNull(health.blocked(kg))
        assertEquals(SourceHealth.Problem.MAINTENANCE,health.blocked(qq))
        now+=870000
        assertNull(health.blocked(qq))
    }
    @Test fun badCertificateDoesNotDisableTheProviderOrAlternativeHosts(){
        val err=java.io.IOException(SSLPeerUnverifiedException("Hostname MEDIA.example not verified"))
        val host=SourceHealth.certificateHost(err,"other.example")!!
        health.link(kg,host)
        health.rejectHost(host)
        assertTrue(health.hostBlocked("media.example"))
        assertFalse(health.hostBlocked("other.example"))
        assertNull(health.blocked(kg))
        assertTrue(health.summary("all","kg").contains("证书"))
        now+=600000L
        assertFalse(health.hostBlocked(host))
    }
    @Test fun onlyInvalidConfigurationBlocksTheEntireSource(){
        health.fail(qq,SourceHealth.Problem.KEY)
        assertEquals(SourceHealth.Problem.KEY,health.blocked(wy))
        assertNull(health.blocked(kg.copy(source="spare")))
        health.forget("all")
        assertNull(health.blocked(qq))
        assertNull(health.blocked(kg))
    }
    @Test fun addressIsNotPlaybackOrDownload(){
        health.address(wy,"digest")
        assertEquals(wy,health.issuedRoute("all","digest"))
        assertFalse(health.summary("all","wy").contains("起播"))
        health.readable(wy)
        assertFalse(health.details("all","wy").single().contains("下载"))
        health.decoded(wy,"FLAC")
        health.success("all","wy","flac")
        assertTrue(health.details("all","wy").single().contains("起播"))
        health.downloaded(wy)
        assertTrue(health.details("all","wy").single().contains("完整下载"))
        health.clear()
        assertTrue(health.details("all","wy").isEmpty())
        assertNull(health.issuedRoute("all","digest"))
    }
    @Test fun rejectionIsSpecificToTheTransportAndShortLived(){
        health.reject("stale")
        health.reject("preview",true)
        assertFalse(health.invalid("fresh"))
        now+=61000
        assertFalse(health.invalid("stale"))
        assertTrue(health.invalid("preview"))
        now+=86400000
        assertFalse(health.invalid("preview"))
    }
    private val origin=Song(881L,"试音","乐手","专辑",duration=151000,uri="aura://netease/881",cloud=true,provider="netease")
    private val alternate=origin.copy(id=998L,uri="aura://catalog/kuwo/998",provider=KW)
    @Test fun wrongEditionDoesNotPoisonOtherTracksOrSources() {
        health.opened("one",origin,alternate)
        assertEquals(alternate,health.last("one",origin))
        health.rejectEdition("one",origin,alternate)
        health.opened("one",origin,alternate)
        assertNull(health.last("one",origin))
        assertFalse(health.accepted("one",origin,alternate))
        assertTrue(health.accepted("one",origin,origin))
        assertTrue(health.accepted("two",origin,alternate))
        assertTrue(health.accepted("one",origin.copy(id=882L),alternate))
        now+=86_400_000L
        assertTrue(health.accepted("one",origin,alternate))
    }
    @Test fun downloadWinnerRequiresCurrentOrderAndExactQuality() {
        val ids=listOf("first","other")
        health.opened("other",origin,alternate)
        assertNull(health.lastDownload(origin,"flac",ids))
        health.saved(origin,"flac","other",alternate,ids)
        assertEquals(alternate,health.lastDownload(origin,"flac",ids)?.track)
        assertNull(health.lastDownload(origin,"128k",ids))
        assertNull(health.lastDownload(origin,"flac",ids.reversed()))
        assertNull(health.lastDownload(origin,"flac",ids.take(1)))
        health.rejectEdition("other",origin,alternate)
        assertNull(health.lastDownload(origin,"flac",ids))
        health.saved(origin,"flac","first",origin,ids)
        now+=1_800_000L
        assertNull(health.lastDownload(origin,"flac",ids))
    }
    @Test fun forgottenSourceReleasesItsEditionAndDownloadRecords() {
        val ids=listOf("one")
        health.rejectEdition("one",origin,alternate)
        health.saved(origin,"flac","one",origin,ids)
        health.forget("one")
        assertTrue(health.accepted("one",origin,alternate))
        assertNull(health.lastDownload(origin,"flac",ids))
    }
    @Test fun manualRecheckOnlyReopensTheVerifiedTier() {
        health.fail(qq,SourceHealth.Problem.MAINTENANCE)
        health.fail(kg,SourceHealth.Problem.TIMEOUT)
        health.readable(qq)
        assertNull(health.blocked(qq))
        assertEquals(SourceHealth.Problem.TIMEOUT,health.blocked(kg))
        assertFalse(health.summary("all","tx").contains("已起播"))
        health.rejectEdition("one",origin,alternate)
        assertEquals(1,health.rejectedEditions())
        health.restoreEditions()
        assertEquals(0,health.rejectedEditions())
        assertTrue(health.accepted("one",origin,alternate))
        assertEquals(SourceHealth.Problem.TIMEOUT,health.blocked(kg))
    }
}
