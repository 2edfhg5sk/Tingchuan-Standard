package btm.m.auraplayer.data

import btm.m.auraplayer.playback.StreamQuality
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class Recommendation129Test {
    private val now = 200L * 86400000
    private fun song(i: Int, artist: String = "artist$i", tags: List<String> = emptyList()) =
        Song(i.toLong(), "song$i",artist,"album",uri="aura://catalog/qishui/$i",provider=QS,cloud=true,listeningTags=tags)
    private fun record(artist: String, title: String = "sample", played: Int = 179, days: Int = 2) =
        ListeningProfileRecord("1",ListeningSource.LOCAL,"local:1",1L,title,artist,"album",0,0,"","","",180,played,now-days*86400000L)
    @Test fun missingHistoryAndExpiredRecordsPreserveOrder() {
        val rows = listOf(song(2),song(1))
        assertSame(rows, ListeningTaste(emptyList(),now).rank(rows))
        assertSame(rows, ListeningTaste(listOf(record("artist1",days=121),record("artist1",played=1)),now).rank(rows))
    }
    @Test fun crossPlatformTimeAndRecencyMatter() {
        val taste=ListeningTaste(listOf(record("A",played=12,days=90),record("B")),now)
        for (id in listOf("",PROVIDER_QQ,KG,QS)) {
            val rows=listOf(song(1,"A"),song(2,"b")).map { it.copy(provider=id) }
            assertEquals(rows.last(),taste.rank(rows).first())
        }
    }
    @Test fun penalizeRecentlyPlayedRecordingWithoutDroppingIt() {
        val taste=ListeningTaste(listOf(record("A",title="song1",days=0)),now)
        val rows=listOf(song(1,"A"),song(2,"A"),song(3))
        assertEquals(listOf(rows[1],rows[2],rows[0]),taste.rank(rows))
    }
    @Test fun stableWindowsWithDiversity() {
        val taste=ListeningTaste(List(15) { record("A") },now)
        val rows=(0..499).map { if(it%3==0) song(it,"A") else song(it) }
        val ranked=taste.rank(rows)
        assertEquals(ranked,taste.rank(rows));assertEquals(rows.size,ranked.size)
        assertEquals(rows.toSet(), ranked.toSet());assertNotEquals("A",ranked[4].artist)
        assertTrue(ranked.take(10).zipWithNext().none { it.first.artist==it.second.artist })
    }
    @Test fun normalizeAndDeduplicateRealTags() {
        val tags=SodaModes.tags(JSONObject("""{"tags":["DJ",{"tag_name":"dj"},{"third_level_tag":{"tag_name":"  rock "}},{"tag_name":"not music"}],"lang_codes":["yue","ja"]}"""))
        assertEquals(listOf("DJ","摇滚","粤语","日语"),tags)
    }
    @Test fun strongerMetadataAndStrictGroups() {
        val rows=listOf(song(1),song(1,tags=listOf("国风","国风")),song(2,tags=listOf("摇滚")),song(3))
        val groups=SodaModes.groups(rows,listOf(song(2)),listOf(song(2),song(1)))
        assertEquals(listOf(1L),SodaModes.queue(groups,"国风").songs.map { it.id })
        assertEquals(listOf(3L),SodaModes.queue(groups,"新鲜模式").songs.map { it.id })
        assertEquals(listOf(2L,1L),SodaModes.queue(groups,"熟悉模式").songs.map { it.id })
    }
    @Test fun sourceSearchAtScaleKeepsOriginalPriority() {
        val rows=(0 until 5000).map { FusionScript.Source("$it","Source $it",if(it%2==0) "MusicFree" else "洛雪",it%3!=0) }
        val reports=rows.filter { it.key.toInt()%7==0 }.associate { it.key to listOf("汽水 · 播放 320k") }
        assertEquals(rows.filter { it.key.toInt()%14==0 },FusionScript.filterSources(rows,"汽水 320K",5,reports,emptySet()))
        assertEquals(rows.filterNot { it.enabled },FusionScript.filterSources(rows,"",2,reports,emptySet()))
        assertEquals(listOf(rows[10]),FusionScript.filterSources(rows,"",3,reports,setOf("10")))
        assertEquals(listOf(rows.last()),FusionScript.filterSources(rows,"sOuRcE 4999",0,reports,emptySet()))
    }
    @Test fun qualityDescentNeverUpgrades() {
        assertEquals(listOf("flac","320","128"),CatalogClient.serviceLevels(StreamQuality.LOSSLESS))
        assertEquals(listOf("320","128"),CatalogClient.serviceLevels(StreamQuality.HIGH))
        assertEquals(listOf("128"),CatalogClient.serviceLevels(StreamQuality.STANDARD))
    }
}
