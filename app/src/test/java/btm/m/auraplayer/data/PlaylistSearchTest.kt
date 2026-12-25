package btm.m.auraplayer.data

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class PlaylistSearchTest {
    @Test fun interleavesUnevenPagesWithoutCollapsingPlatforms() {
        val a = PlaylistSearchTarget(PROVIDER_QQ,"1","喜欢").hit()
        val b = PlaylistSearchTarget("netease","1","喜欢").hit()
        val c = PlaylistSearchTarget(PROVIDER_QQ,"2","喜欢").hit()
        assertEquals(listOf(a,b,c),weavePlaylists(listOf(listOf(a,c,a),emptyList(),listOf(b))))
    }
    @Test fun everyProviderAndAggregateHasAPlaylistChip() {
        for (id in nativeSources + MIX) assertTrue(SearchCategory.PLAYLIST in
            SearchSettingsConfig().categories(SearchContentScope.CLOUD,id))
    }
    @Test fun duplicateNamesKeepPlatformAndOwnership() {
        val rows = nativeSources.map { PlaylistSearchTarget(it,"103","华语流行") }
        val longer = rows.first().copy(id="104",title="华语流行 · 精选")
        val hits = matchLists("华语 流行",listOf(longer) + rows + rows)
        assertEquals(rows.size+1,hits.size)
        assertEquals(rows.size+1,hits.distinctBy { it.key }.size)
        assertEquals(longer,hits.last().playlist)
        assertTrue(matchLists("华语 古典", rows).isEmpty())
    }
    @Test fun opaqueIdsAndLargeNumbersAreNotRounded() {
        val rows = JSONArray("""[{"id":"9007199254740993","name":"轻音乐","trackCount":132},{"id":0,"name":"bad"}]""")
        val hit = playlistHits(rows,"netease").single()
        assertEquals("9007199254740993",hit.playlist?.id)
        assertEquals(132,hit.playlist?.count)
        val qq = playlistHits(JSONArray("""[{"dissid":25,"dissname":"<em>夜</em>晚","song_count":17}]"""),PROVIDER_QQ)
        assertEquals("夜晚",qq.single().title)
        assertEquals(17,qq.single().playlist?.count)
    }
}
