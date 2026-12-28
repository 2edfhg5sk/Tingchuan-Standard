package btm.m.auraplayer.data

import btm.m.auraplayer.ui.playlistPlayingRow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SearchAndLocate81Test {
    @Test fun overviewKeepsMoreThanSixRowsAndSignalsPaging() = runBlocking {
        val rows = (1L..12L).map { n ->
            val s = track(PROVIDER_QQ, n)
            MusicSearchHit(n, SearchCategory.SONG, "测试$n", "甲", song = s)
        }
        val page = searchPreviews(listOf(CloudPage(rows, 1, true)))
        assertEquals(12, page.items.size)
        assertTrue(page.hasMore)
    }
    @Test fun overviewContinuesOnlyUnfinishedSections() = runBlocking {
        var next:OverviewOffsets?=null
        val requests=mutableListOf<Pair<SearchCategory,Int>>()
        for(round in 0..1) {
            val page=pagedOverview(listOf("netease"),SearchSettingsConfig(),"beyond",round,next,{next=it}) { id,kind,start ->
                if(round==1) requests.add(kind to start)
                if(kind==SearchCategory.SONG) CloudPage((1..50).map { n ->
                    val song=track(id,(n+start).toLong())
                    MusicSearchHit(song.id,kind,"beyond","",song=song)
                },start+50,round==0) else results(id,kind)
            }
            assertEquals(50,page.items.count { it.kind==SearchCategory.SONG })
            assertEquals(round==0,page.hasMore)
        }
        assertEquals(listOf(SearchCategory.SONG to 50),requests)
    }
    private fun track(id: String, n: Long = 5) = Song(n, "测试", "甲", "乙", uri="aura://catalog/$id/$n", provider=id, cloud=true)
    private fun results(id: String, kind: SearchCategory): CloudPage<MusicSearchHit> {
        val song = track(id)
        val hit = when(kind) {
            SearchCategory.PLAYLIST -> PlaylistSearchTarget(id,"7","测试").hit()
            SearchCategory.MV -> MusicSearchHit(7,kind,"测试","甲",mvId="7",mvProvider=id)
            else -> MusicSearchHit(7,kind,"测试","甲",song=song)
        }
        return CloudPage(listOf(hit),1,false)
    }

    @Test fun eachOverviewIncludesAllAvailableKinds() = runBlocking {
        val config=SearchSettingsConfig()
        for (id in nativeSources + MIX) {
            val sources=if (id==MIX) nativeSources else listOf(id)
            val page=searchOverview(sources,config,"甲",::results)
            assertEquals(id,config.categories(SearchContentScope.CLOUD,id).toSet()-SearchCategory.ALL,page.items.map { it.kind }.toSet())
            assertEquals(page.items.size,page.items.distinctBy { it.key }.size)
            assertFalse(page.hasMore)
        }
    }
    @Test fun partialFailuresAndLyricsOptOut() = runBlocking {
        val config=SearchSettingsConfig(searchLyrics=false)
        val page=searchOverview(listOf("netease", PROVIDER_QQ),config,"甲") { id,kind ->
            check(kind != SearchCategory.LYRICS)
            if (kind==SearchCategory.MV) throw java.io.IOException("fixture")
            results(id,kind)
        }
        assertTrue(page.items.none { it.kind==SearchCategory.LYRICS || it.kind==SearchCategory.MV })
        assertEquals(2,page.items.count { it.kind==SearchCategory.ALBUM })
        assertTrue(page.items.any { it.kind==SearchCategory.PLAYLIST })
        assertTrue(SearchCategory.MV !in config.categories(SearchContentScope.CLOUD,MIX,listOf(QS,BD)))
    }
    @Test fun dedupeIsPerCategoryAndPerFile() {
        val local=track("local").copy(cloud=false,uri="content://media/external/audio/media/5")
        val a=MusicSearchHit(5,SearchCategory.SONG,"同名","",song=local,cloud=false)
        val b=a.copy(song=local.copy(uri="content://media/external/audio/media/6"))
        assertEquals(3,searchPreviews(listOf(CloudPage(listOf(a,b,a,a.copy(kind=SearchCategory.LYRICS)),1,false))).items.size)
    }
    @Test fun missingDirectoriesStillOpenMatchingRecordings() = runBlocking {
        val page=searchOverview(listOf(PROVIDER_QQ),SearchSettingsConfig(),"甲") { id,kind ->
            if (kind==SearchCategory.SONG) results(id,kind) else CloudPage(emptyList(),0,false)
        }
        for (kind in listOf(SearchCategory.ALBUM,SearchCategory.ARTIST)) {
            assertEquals(track(PROVIDER_QQ).key,page.items.single { it.kind==kind }.group.single().key)
        }
    }
    @Test fun positionUsesVisibleOrderAndHeaderCount() {
        val songs=(1L..18L).map { track(PROVIDER_QQ,it) }
        assertEquals(10,playlistPlayingRow(songs,songs[8].key,1,2))
        assertEquals(7,playlistPlayingRow(songs.reversed(),songs[8].key,2,3))
        assertEquals(1,playlistPlayingRow(songs.takeLast(1),songs.last().key,1,1))
        assertNull(playlistPlayingRow(songs,track("netease").key,2,3))
    }
}
