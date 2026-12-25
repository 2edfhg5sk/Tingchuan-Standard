package btm.m.auraplayer.data
import btm.m.auraplayer.tags.CompleteTags
import org.json.*
import org.junit.Assert.*
import org.junit.Test
class Release126Test {
    private val track=Song(1,"歌","人","",uri="aura://catalog/qishui/1",cloud=true,provider=QS)
    @Test fun upgradeOnlyStandardMediaLinks() {
        assertEquals("https://audio.example.org/track?a=b%2Bc",FusionScript.mediaLink("http://audio.example.org/track?a=b%2Bc").toString())
        assertNull(FusionScript.mediaLink("http://user@audio.example.org/track"))
        assertNull(FusionScript.mediaLink("http://audio.example.org:8000/track"))
        assertEquals("https://127.0.0.1/track",FusionScript.mediaLink("http://127.0.0.1/track").toString())
        assertEquals("http://127.0.0.1/track",FusionScript.mediaLink("http://127.0.0.1/track",true).toString())
        assertNull(FusionScript.mediaLink("file:///tmp/file.mp3"))
        assertFalse(FusionScript.permitted("http://audio.example.org/track"))
    }
    @Test fun oldAccountMustMatchAndUseOnlyOriginalEndpoint() {
        val old=WorkshopSourceCredentials(accountId="123",cookie="test")
        val me=MemberProfile("123","",null)
        assertTrue(canRestoreSoda(old,me))
        assertFalse(canRestoreSoda(old.copy(accountId="456"),me))
        assertFalse(canRestoreSoda(old.copy(baseUrl="https://example.org/"),me))
        assertFalse(canRestoreSoda(old.copy(cookie=""),me))
    }
    @Test fun genreAndRights() {
        val row=CatalogClient.sodaSong(JSONObject("""{"id":"123456789012","trackName":"歌","duration":133594,"tags":[{"second_level_tag":{"tag_name":"DJ"}}],"lang_codes":["CT"],"label_info":{"only_vip_playable":true}}"""))!!
        assertEquals(listOf("DJ","粤语"),row.listeningTags); assertTrue(row.vip);assertEquals(133594L,row.duration)
    }
    @Test fun modesRespectQueue() {
        val other=track.copy(uri="aura://catalog/qishui/2",listeningTags=listOf("国风"))
        val groups=SodaModes.groups(listOf(track,other,track),listOf(track),listOf(track,track.copy(provider=KG)))
        assertEquals(listOf(track,other),groups["默认模式"]);assertEquals(listOf(track),groups["熟悉模式"])
        assertEquals(listOf(other),groups["新鲜模式"]);assertEquals(listOf(other),groups["国风"])
    }
    @Test fun unknownMemberIsNotFalse() {
        assertNull(AccountWire.membership(JSONObject()));assertNull(AccountWire.membership(JSONObject("""{"is_vip":-1}""")))
        assertEquals(false,AccountWire.membership(JSONObject("""{"is_vip":0}""")))
        assertEquals(true,AccountWire.membership(JSONObject("""{"vip_info":{"is_vip":true}}""")))
    }
    @Test fun sameNameDistinctLists() {
        val rows=AccountWire.qishuiLists(JSONArray("""[{"id":"123456789012","name":"我喜欢的音乐"},{"id":"123456789013","name":"我喜欢的音乐","track_count":20,"playlist_type":"liked","cover_url":"https://images.example.org/a.jpg"}]"""))
        assertEquals(2,rows.size);assertFalse(rows.first().liked);assertTrue(rows.last().liked);assertEquals(20,rows.last().count);assertTrue(rows.last().cover.isNotBlank())
    }
    @Test fun inferFromFilenameOnlyWhenUnambiguous() {
        val item=track.copy(artist="未知歌手",fileName="甲 - 乙.mp3")
        val hint=CompleteTags.lookupTarget(item,"","","")
        assertEquals("甲",hint.artist);assertEquals("乙",hint.title)
        assertEquals("丙",CompleteTags.lookupTarget(item,"丙","","").title)
    }

    @Test fun sparseCategoriesNeverPadWithUnrelatedTracks() {
        val pool=(1..80).map { i -> track.copy(uri="aura://catalog/qishui/$i",artist="a$i",listeningTags=if(i==77) listOf("国风") else emptyList()) }
        val groups=SodaModes.groups(pool+pool,emptyList(),emptyList())
        val queue=SodaModes.queue(groups,"国风")
        assertEquals(1,queue.exact);assertEquals(pool[76],queue.songs.first())
        assertEquals(listOf(pool[76]),queue.songs)
        assertEquals(0,SodaModes.queue(groups,"熟悉模式").songs.size)
        assertEquals(pool,SodaModes.queue(groups,"默认模式").songs)
        assertEquals(0,SodaModes.queue(emptyMap(),"国风").songs.size)
    }
    @Test fun reliabilityIsTemporary() {
        val now=1000000000L
        assertEquals(-1,FusionScript.rank(now-1000,now))
        assertEquals(1,FusionScript.rank(-now+1000,now))
        assertEquals(0,FusionScript.rank(-now+1000000,now))
        assertEquals(0,FusionScript.rank(now-700000000,now))
        assertEquals(0,FusionScript.rank(now+1,now))
    }

    private class Ticket(vararg events:ScanEvent):MusicChallenge {
        val stream=events.iterator()
        override val code="fixture"
        override val validMillis=5000L
        var closed=false
        override suspend fun next()=stream.next()
        override fun close(){closed=true}
    }
    @Test fun confirmedMusicIdentityOnly()=kotlinx.coroutines.runBlocking {
        val t=Ticket(ScanEvent.Scanned,ScanEvent.Scanned,ScanEvent.Confirmed("grant","22"))
        var count=0
        val result=runMusicScan({t},{assertEquals("fixture",it)},{count++}) {MemberProfile("22","",null)}
        assertEquals(1,count);assertTrue(t.closed);assertEquals("22",result.profile.id)
    }
    @Test fun cancelledExpiredAndWrongIdentity()=kotlinx.coroutines.runBlocking {
        for(event in listOf(ScanEvent.Denied,ScanEvent.Expired,ScanEvent.Confirmed("grant","22"))) {
            val t=Ticket(event)
            var verified=false
            val error=runCatching { runMusicScan({t},{},{}) { verified=true;MemberProfile("33","",null) } }.exceptionOrNull()
            assertTrue(t.closed);assertNotNull(error);assertEquals(event is ScanEvent.Confirmed,verified)
        }
    }

    @Test fun legacyConceptChallengeHandlesAlternateFields() {
        val qr=conceptChallenge("challenge",JSONObject().put("qrcodeurl","https://www.kugou.com/test").put("qrcode_img","image"))
        assertEquals("image",qr.imageBase64);assertEquals("https://www.kugou.com/test",qr.url)
        assertEquals("challenge",qr.key)
        assertTrue(runCatching { conceptChallenge("",JSONObject().put("url","x")) }.exceptionOrNull() is LoginIssue)
        assertTrue(runCatching { conceptChallenge("test",JSONObject().put("url","null")) }.exceptionOrNull() is LoginIssue)
    }
}
