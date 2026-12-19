package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class RescueSearchTest {
    private val original = Song(1,"弱水三千（阮言版）","阮言Ruany","弱水三千（阮言版）",duration=175300,
        uri="aura://catalog/bodian/1",cloud=true,provider=BD)
    private val qq = original.copy(id=2,provider=PROVIDER_QQ,uri="aura://qqmusic/abc",
        title="弱水三千 (阮言版)",duration=175000)

    @Test fun bareTitleAsInManualSearch() {
        assertEquals(listOf("弱水三千（阮言版） 阮言Ruany","弱水三千"), Recording.queries(original))
        assertEquals(listOf("弱水三千"), Recording.queries(qq.copy(title="弱水三千",artist="")))
    }
    @Test fun deepHitWithIncompleteDuplicate() {
        val other = (1..23).map { qq.copy(id=100L+it, artist="其他歌手") }
        val rows = listOf(qq.copy(duration=0)) + other + qq
        assertEquals(listOf(qq), FusionSearch.playbackCandidates(original,rows,emptySet()))
        assertTrue(FusionSearch.playbackCandidates(original,rows,setOf(qq.key)).isEmpty())
    }
    @Test fun onlySingerLabelCanVary() {
        val simple = qq.copy(title="弱水三千", album="弱水三千")
        assertNotNull(Recording.playbackScore(original,simple))
        for (row in listOf(simple.copy(artist="石头 / 张晓棠"),simple.copy(duration=169000),simple.copy(album="现场"))) {
            assertNull(Recording.playbackScore(original,row))
        }
        for (label in listOf("0.8xDJ版","降调版","Live","梨花飘落在你窗前","08","伴奏","慢版","另一歌手版"))
            assertNull(Recording.playbackScore(original,simple.copy(title="弱水三千 ($label)")))
    }

    @Test fun vipRetryUsesTargetIdentityAndOnlyEnabledServices() {
        kotlinx.coroutines.runBlocking {
            val a = qq.copy(vip=true)
            val b = a.copy(id=8,provider=KW,uri="aura://catalog/kuwo/8")
            val resolved = a.copy(cloud=false, provider="script:example", uri="https://example.org/song")
            val calls = mutableListOf<Song>()
            val tried = mutableSetOf<String>()
            val hit = FusionSearch.sourceForVip(listOf(qq,b,b,a),listOf(KW,"qq"),tried) {
                calls += it
                if(it.isQq) resolved else null
            }
            assertEquals(listOf(b,a),calls)
            assertEquals(a to resolved, hit)
            assertNull(FusionSearch.sourceForVip(listOf(a),listOf("qq"),tried) { error("repeated") })
            assertNull(FusionSearch.sourceForVip(listOf(a),listOf(KW),mutableSetOf()) { error("disabled") })
            assertNull(FusionSearch.sourceForVip(listOf(a),listOf("qq"),mutableSetOf()) { a })
        }
    }

    @Test fun actualPlaybackEventUsesQueueKeyButReportsCandidateProvider() {
        val attempt = PlaybackAttempt(original,"script:example",1,qq)
        assertNull(attempt.accept(qq.key,1,true,false))
        assertEquals(true, attempt.accept(original.key,1,true,false))
        assertEquals(qq,attempt.sourceTrack)
    }

    @Test fun bandCreditPlaybackOnly() {
        val song = original.copy(provider=QS,title="追梦赤子心",artist="GALA乐队",duration=317000,album="追梦痴子心")
        val row = qq.copy(title=song.title, artist="GALA",album=song.album,duration=316100)
        assertNotNull(Recording.playbackScore(song,row))
        assertNotNull(Recording.playbackScore(row,song))
        assertNull(Recording.bodianScore(song,row))
        assertFalse(Recording.same(song,row))
        val exact = row.copy(id=13,artist=song.artist)
        assertEquals(listOf(exact,row), FusionSearch.playbackCandidates(song,listOf(row,exact),emptySet()))
        for (wrong in listOf(row.copy(title="追梦赤子心 (Live)"),row.copy(artist="GALA & 嘉宾"),
            row.copy(album="现场"),row.copy(duration=305000),row.copy(duration=315000,album="合辑"),
            row.copy(duration=0),row.copy(artist="GALA乐团"))) assertNull(Recording.playbackScore(song,wrong))
    }

    @Test fun declaredQualityIsNotProof() {
        val head = ByteArray(64).apply { "ID3".toByteArray().copyInto(this) }
        assertTrue(SourceRoute.plausible(head, 2536000,317000))
        assertFalse(SourceRoute.plausible(head, 2536000,317000,"128k"))
        assertTrue(SourceRoute.plausible(head, 5072000,317000,"128k"))
        assertFalse(SourceRoute.plausible(head, 5072000,317000,"high"))
        assertTrue(SourceRoute.plausible(head, -1,317000,"320k"))
    }

    @Test fun exactTierWinsAcrossServices() {
        for (quality in btm.m.auraplayer.playback.StreamQuality.entries) {
            val goal = DefaultUpgrade.goal(quality)
            for (rank in -1..4) if (rank != goal)
                assertTrue(DefaultUpgrade.distance(goal,quality) < DefaultUpgrade.distance(rank,quality))
        }
    }
}
