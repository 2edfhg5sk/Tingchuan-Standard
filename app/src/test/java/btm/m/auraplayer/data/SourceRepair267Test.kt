package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class SourceRepair267Test {
    private val fields=mapOf("ver" to "2.0.0","source-ver" to "1.0.0","tag" to "01abcdef","x-client-software" to "lx")
    @Test fun scopedProtocolMetadata(){
        assertEquals(fields,SourceRepair.metadata("洛雪",fields))
        assertTrue(SourceRepair.metadata("MusicFree",fields).isEmpty())
        assertTrue(SourceRepair.metadata("洛雪",mapOf("tag" to "0102")).isEmpty())
        assertTrue(SourceRepair.metadata("洛雪",mapOf("x-client-software" to "other")).isEmpty())
        assertEquals(fields-"tag",SourceRepair.metadata("洛雪",fields+("tag" to "abc")))
        assertEquals(fields-"tag",SourceRepair.metadata("洛雪",fields+("tag" to "a1".repeat(257))))
        assertEquals(mapOf("x-client-software" to "lx"),SourceRepair.metadata("洛雪",fields+("ver" to "1.0\r\n")))
    }
    @Test fun noAccountOrExtraHeaders(){
        val extras=listOf("cookie","authorization","x-card-key","x-request-key","x-api-key","x-random")
        assertEquals(fields,SourceRepair.metadata("洛雪",fields+extras.associateWith { "fixture" }))
        assertFalse(FusionScript.permitted("http://example.org/item"))
        assertFalse(FusionScript.permitted("https://127.0.0.1/item"))
        assertFalse(FusionScript.client.followRedirects)
        val req=okhttp3.Request.Builder().url("https://example.org/item").apply{
            (fields.keys+extras).forEach{ header(it,"fixture") }
        }.build()
        val next=FusionScript.audioRedirect(req,"https://cdn.example.org/s")
        assertTrue((fields.keys+extras).none { next.header(it)!=null })
    }
    @Test fun distinctReasons(){
        assertTrue(SourceRepair.message("source_http")!!.contains("HTTPS"))
        assertTrue(SourceRepair.message("source_http_auth")!!.contains("授权"))
        assertTrue(SourceRepair.message("source_config")!!.contains("授权"))
        assertFalse(SourceRepair.message("requires_header")!!.contains("配置"))
        assertNull(SourceRepair.message("secret"))
    }
    @Test fun orderedFallbackNeverRepeatsOrEnables(){
        fun row(k:String,on:Boolean=true)=FusionScript.Source(k,k,"洛雪",on)
        val list=listOf(row("a"),row("b",false),row("c"),row("d"),row("e"),row("f"),row("g"))
        assertEquals(listOf("c","e","f"),SourceRepair.alternatives(list,"a",setOf("d")).map{it.key})
        assertTrue(SourceRepair.alternatives(list,"a",list.map{it.key}.toSet()).isEmpty())
    }
    @Test fun fixedHostHintDoesNotBlacklistUpdates(){
        val id="4a81129240ecae3ebf6b42f28c73e2d37bbcb6fccac9a73a401d90cdd36bee5f"
        assertTrue(SourceRepair.fixedFailure(id,SourceRepair.DNS))
        assertFalse(SourceRepair.fixedFailure(id,"音频头无效"))
        assertFalse(SourceRepair.fixedFailure("updated",SourceRepair.DNS))
        assertNull(SourceRepair.advisory("updated"))
        assertTrue(SourceRepair.fixedFailure("cc5150108b833a2e1d92a0d43cca7667e571055043c51bcfca1348cca610c681",SourceRepair.message("source_http_auth")!!))
    }
    @Test fun scheduleRoundTripAndFingerprints(){
        val id=FusionScript.digest("abc")
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",id)
        val spec="tingchuan-schedule-v1\nkuwo.play=$id\nkuwo.save=auto"
        assertEquals(spec,SourceSchedule.read(spec.byteInputStream()).encode())
    }
}
