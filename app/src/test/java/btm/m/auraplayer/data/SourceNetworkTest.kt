package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class SourceNetworkTest {
    @Test fun audioHeadersArePreservedOnlyAtOriginalOrigin() {
        val req=okhttp3.Request.Builder().url("https://music.example.org/file")
            .header("Range","bytes=0-4095").header("X-Client-Id","music").header("Referer","https://music.example.org/").build()
        val same=FusionScript.audioRequest(req,req.url.toString())
        assertEquals("music",same.header("X-Client-Id"))
        assertEquals("https://music.example.org/",FusionScript.audioRedirect(same,"/other").header("Referer"))
        val cdn=FusionScript.audioRedirect(same,"https://cdn.example.org/a")
        assertNull(cdn.header("X-Client-Id"))
        assertNull(cdn.header("Referer"))
        assertEquals("bytes=0-4095",cdn.header("Range"))
    }
    @Test fun shorterLivedUrlsDoNotStayWarm() {
        val cache=TierWindow<String>()
        val key=TierWindow.Key("track",100000,"abc","auto:standard:follow")
        cache.remember(key,"first",1000,2000)
        assertEquals("first",cache.hit(key,2999))
        assertNull(cache.hit(key,3000))
    }

    @Test fun obfuscatedMusicFreePluginIsRecognized() {
        val code = """
            /**
             * @name one-酷我
             * @version 1.2.0 */
            'use strict';(function(){ const k='getMedia'+'Source'; module['exp'+'orts']={platform:'kw',getMediaSource:function(){},getLyric:function(){}}; })
        """.trimIndent()
        assertEquals("MusicFree", FusionScript.format(code))
    }

    @Test fun lxAndWanMarkersKeepPriority() {
        val lx = "// @name x\n// @version 1\nlx.on(lx.EVENT_NAMES.request,function(){})\nlx.send(lx.EVENT_NAMES.inited,{})"
        assertEquals("洛雪", FusionScript.format(lx))
        val mf = "// @name x\n// @version 1\nmodule.exports={getMediaSource:function(){}}"
        assertEquals("MusicFree", FusionScript.format(mf))
    }

    @Test fun splitInputKeepsQueryCommasAndSplitsWhitespace() {
        val one = "https://www.imwzh.com/musicfree/index.php?ids=2,3&.json"
        assertEquals(listOf(one), SourceNetwork.splitInput(one))
        val batch = "$one\nhttps://example.com/plugin.js  https://example.org/index.json"
        assertEquals(listOf(one, "https://example.com/plugin.js", "https://example.org/index.json"), SourceNetwork.splitInput(batch))
    }

    @Test fun httpConsentDetectsAnyHttpEntry() {
        assertFalse(SourceNetwork.needsHttpConsent("https://example.com/a.js\nhttps://example.org/b.js"))
        assertTrue(SourceNetwork.needsHttpConsent("https://example.com/a.js\nhttp://example.org/b.js"))
    }

    @Test fun networkAddressPolicyAcceptsLanImports() {
        assertNotNull(SourceNetwork.normalizeUrl("http://10.0.2.2:18457/test.js"))
        assertNotNull(SourceNetwork.normalizeUrl("http://nas.local/script.js"))
        assertEquals("洛雪", FusionScript.format("lx.on('request',()=>{});lx.send('inited',{})"))
        assertNotNull(SourceNetwork.normalizeUrl("https://example.com/plugin.js"))
        assertNotNull(SourceNetwork.normalizeUrl("example.com/plugin.js"))
        assertNotNull(SourceNetwork.normalizeUrl("https://88.lxmusic.xn--fiqs8s/a.js"))
        assertNotNull(SourceNetwork.normalizeUrl("http://example.com/a.js"))
        assertNotNull(SourceNetwork.normalizeUrl("http://127.0.0.1/a.js"))
        assertNotNull(SourceNetwork.normalizeUrl("http://localhost:7890/a.js"))
        assertNull(SourceNetwork.normalizeUrl("file:///sdcard/a.js"))
        assertNull(SourceNetwork.normalizeUrl("ftp://example.com/a.js"))
    }
}
