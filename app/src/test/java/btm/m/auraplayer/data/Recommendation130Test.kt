package btm.m.auraplayer.data

import btm.m.auraplayer.playback.StreamQuality
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class Recommendation130Test {
    private fun row(i:Int, artist:String="A$i", tag:String="DJ")=Song(i.toLong(),"song$i",artist,"album",uri="aura://catalog/qishui/$i",provider=QS,cloud=true,listeningTags=listOf(tag))
    @Test fun appendPreservesOrderAndUnionsTags() {
        val pool=(1..145).map { row(it) }
        val more=(140..160).map { row(it,tag="国风") }+row(161).copy(provider=KG)
        val combined=SodaModes.expand(pool,more)
        assertEquals((1L..160L).toList(),combined.map { it.id })
        assertEquals(21,SodaModes.groups(combined,emptyList(),emptyList())["国风"]?.size)
        assertEquals(combined,SodaModes.expand(combined,more))
    }
    @Test fun sodaCardsKeepSmallCategoriesWithoutDuplicatingModesOrQueues() {
        val songs = (1..50).map { row(it) }
        val groups = linkedMapOf("默认模式" to songs, "熟悉模式" to songs.take(14),
            "新鲜模式" to songs.takeLast(15), "说唱" to songs.take(8), "摇滚" to songs.takeLast(5),
            "华语流行" to songs.take(34), "同批" to songs.take(8).reversed(), "少量" to songs.take(4))
        assertEquals(listOf("华语流行", "说唱", "摇滚"), SodaModes.homeCategories(groups).map { it.key })
        assertTrue(SodaModes.homeCategories(emptyMap()).isEmpty())
    }
    @Test fun sodaModeCardsPreferEntireFeedAndKeepLocalFallbacksSeparate() {
        val directory = (1..55).map { row(it) }
        val recent = listOf(row(4), row(2), row(8).copy(provider = KG))
        val modes = SodaModes.groups(directory, recent, listOf(row(3), row(2)))
        assertEquals(listOf(4L, 2L, 3L), SodaModes.cardTracks(emptyList(), modes, "熟悉模式").map { it.id })
        val fresh = SodaModes.cardTracks(emptyList(), modes, "新鲜模式")
        assertEquals(30, fresh.size)
        assertTrue(fresh.none { it.id in 2L..4L })
        val feed = directory.reversed()
        assertSame(feed, SodaModes.cardTracks(feed, modes, "新鲜模式"))
        assertTrue(SodaModes.cardTracks(emptyList(), emptyMap(), "熟悉模式").isEmpty())
    }
    @Test fun chooseDistinctRelevantUnvisitedSeeds() {
        val pool=listOf(row(1,tag="民谣"),row(2,"X"),row(3,"X"),row(4),row(5),row(6))
        assertEquals(listOf(2L,5L,6L),SodaModes.seeds(pool,"DJ",setOf(row(4).key)).map { it.id })
        assertTrue(SodaModes.seeds(pool,"DJ",pool.map { it.key }.toSet()).isEmpty())
    }
    @Test fun publicPagesSupportMultipleShapes() {
        val page=JSONObject("""{"artistTracks":[{"track":{"id":"7200303561195061287","name":"Alpha"}}],"chartTracks":[{"id":"7200303561195061287","name":"Alpha"}],"albumTracks":[{"id":"7200303561195061288","name":"Beta"}],"relatedTracks":[{"name":"invalid"}]}""")
        assertEquals(listOf("Alpha","Beta"),CatalogClient.relatedSodaTracks(page).map { it.title })
    }
    @Test fun sodaSingleStreamAndService() {
        assertNull(ManualQuality.warning(row(1),StreamQuality.STANDARD,false,false,false))
        assertNotNull(ManualQuality.warning(row(1),StreamQuality.HIGH,true,false,false))
        assertNull(ManualQuality.warning(row(1),StreamQuality.HIGH,false,true,false))
    }
    @Test fun conceptLoginAndMembershipAreSeparate() {
        val song=row(1).copy(provider=KG)
        assertNotNull(ManualQuality.warning(song,StreamQuality.HIGH,false,false,false))
        assertNull(ManualQuality.warning(song,StreamQuality.HIGH,false,false,true))
        assertNotNull(ManualQuality.warning(song,StreamQuality.LOSSLESS,false,false,true))
        assertNull(ManualQuality.warning(song,StreamQuality.LOSSLESS,true,false,true))
    }
    @Test fun trialOrLowerLevelCanPrompt() {
        assertTrue(ManualQuality.downgraded(StreamQuality.HIGH,"standard",false))
        assertTrue(ManualQuality.downgraded(StreamQuality.HIGH,"exhigh",true))
        assertFalse(ManualQuality.downgraded(StreamQuality.HIGH,"exhigh",false))
        assertFalse(ManualQuality.downgraded(StreamQuality.HIGH,"unknown",false))
    }
    @Test fun exactRequestsDoNotSelectLowerTiers() {
        assertEquals(listOf("flac","flac24bit"),FusionScript.sourceLevels("lossless",false))
        assertEquals(listOf("320k"),FusionScript.sourceLevels("exhigh",false))
        assertEquals(listOf("high"),FusionScript.sourceLevels("exhigh",true))
        assertTrue(FusionScript.sourceLevels("hires",true).isEmpty())
    }
    @Test fun redirectsAlwaysUseTlsWithoutPrivateHeaders() {
        val req=okhttp3.Request.Builder().url("https://example.org/a").header("Range","bytes=10-").header("Cookie","dummy").build()
        val next=FusionScript.audioRedirect(req,"http://cdn.example.net/t.mp3?q=1")
        assertEquals("https://cdn.example.net/t.mp3?q=1",next.url.toString())
        assertNull(next.header("Cookie"));assertEquals("bytes=10-",next.header("Range"))
        assertEquals("https://example.org/b",FusionScript.audioRedirect(req,"/b").url.toString())
        val local=FusionScript.audioRedirect(req,"http://127.0.0.1/file")
        assertTrue(local.url.isHttps)
        assertNull(local.header("Cookie"))
        assertEquals("bytes=10-",local.header("Range"))
        listOf("http://example.org/a","http://example.net:8080/","https://u@example.org/").forEach {
            assertTrue(runCatching { FusionScript.audioRedirect(req,it) }.isFailure)
        }
    }
    @Test fun finalLegacyHopIsAudioOnlyAndStripsHeaders() {
        val req=okhttp3.Request.Builder().url("https://example.org/a").header("Range","bytes=50-")
            .header("Cookie","dummy").header("Authorization","dummy").header("Referer","https://example.org").build()
        val next=FusionScript.audioRedirect(req,"http://8.8.8.8:46000/track")
        assertEquals(setOf("Range","Accept-Encoding"),next.headers.names())
        assertEquals("bytes=50-",next.header("Range"))
        assertFalse(FusionScript.permitted(next.url.toString()))
        assertTrue(runCatching { FusionScript.audioRedirect(next,"https://example.org/another") }.isFailure)
        for(host in listOf("127.0.0.1","169.254.169.254","192.168.1.1","10.0.2.2","172.16.0.1","100.64.0.2","example.org","[::1]","u@8.8.8.8","2130706433")) {
            assertTrue(host,runCatching { FusionScript.audioRedirect(req,"http://$host:46000/a") }.isFailure)
        }
        assertTrue(runCatching { FusionScript.audioRedirect(req,"http://8.8.8.8:46001/a") }.isFailure)
    }
    @Test fun rejectWebContentOnMediaHop() {
        assertTrue(FusionScript.validAudioPrefix("ID3.............".toByteArray()))
        assertTrue(FusionScript.validAudioPrefix("....ftypM4A ".toByteArray()))
        assertFalse(FusionScript.validAudioPrefix("<html>error page".toByteArray()))
        assertFalse(FusionScript.validAudioPrefix(byteArrayOf()))
    }
}
