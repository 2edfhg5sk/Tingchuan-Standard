// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class LocalEdition142Test {
    private val cold = ListeningTaste(emptyList(), 0)
    private fun track(n: Int, provider: String = "netease") = Song(n.toLong(), "曲目 $n", "歌手 $n", "",
        uri = "aura://catalog/$provider/$n", provider = provider, cloud = true)

    @Test fun dailyMustHaveThirtyDistinctProviderTracks() {
        val exact = (1..30).map { track(it) }
        assertEquals(exact, dailySnapshot(exact + track(31)))
        assertEquals(exact, dailySnapshot(listOf(track(1)) + exact))
        assertTrue(dailySnapshot(exact.dropLast(1) + exact.first()).isEmpty())
        assertTrue(dailySnapshot(emptyList()).isEmpty())
    }
    @Test fun matchingIdsAndCrossServiceTypographyDoNotLeakButVersionsSurvive() {
        val shown = track(1).copy(title="Ｓｏｎｇ (Live)", artist="甲 / 乙")
        val alias = track(2, "qq").copy(title="song【LIVE】", artist="乙、甲")
        val studio = alias.copy(id=3, title="Song")
        val remix = alias.copy(id=4, title="Song Remix")
        val cover = alias.copy(id=5, artist="丙")
        val rows = listOf(shown.copy(title="Wrong"), alias, studio, remix, cover)
        assertEquals(listOf(studio, remix, cover), HomeSingles.localEdition(listOf(rows),cold,0,excluded=listOf(shown)))
    }
    @Test fun coldStartExcludesTheWholeStripNotJustFirstColumn() {
        for (id in nativeSources) {
            val featured = (1..145).map { track(it,id) }
            val pool = (1..180).map { track(it,id) }
            val ranked = HomeSingles.localEdition(listOf(pool), cold, 0, excluded=featured)
            assertEquals((146..170).map { track(it,id) }, ranked)
            assertTrue(HomeSingles.localEdition(listOf(featured),cold,0,excluded=featured).isEmpty())
        }
    }
    @Test fun combinedExcludesAllSourcesAndRefreshDoesNotMutateTheQueue() {
        val shown = (1..25).map { track(it) }
        val pools = nativeSources.mapIndexed { i, p -> (1..25).map { track(it,p) } + (101..145).map { track(i*1000+it,p) } }
        val first = HomeSingles.localEdition(pools,cold,0,excluded=shown)
        assertEquals(25,first.size); assertEquals(nativeSources.toSet(),first.map(MixRank::source).toSet())
        assertTrue(first.none { it.title in shown.map(Song::title) })
        val queue = first.toList()
        val refreshed = HomeSingles.localEdition(pools,cold,1,excluded=shown,previous=first)
        assertTrue(refreshed.none { it in queue }); assertEquals(25,refreshed.size); assertEquals(queue,first)
        val expanded = shown + queue[9]
        assertEquals(queue - queue[9],HomeSingles.available(listOf(queue),expanded).single())
    }
    @Test fun sparsePoolCannotBePaddedFromOfficialRows() {
        val source = (1..30).map { track(it) }
        assertEquals(listOf(track(30)),HomeSingles.localEdition(listOf(source),cold,8,excluded=source.take(29)))
    }
    @Test fun cacheCannotCrossPlatformAccountDayRevisionOrExpiry() {
        val cache = LocalCandidateCache()
        val scope = listOf("u1",3,20261216)
        val seeds = listOf(track(1,BD))
        cache.store(BD,scope,100,seeds)
        assertEquals(seeds,cache.read(BD,scope,101))
        assertNull(cache.read(KW,scope,101)); assertNull(cache.read(BD,scope,99))
        assertNull(cache.read(BD,scope,600101)); assertNull(cache.read(BD,listOf("u2",3,20261216),101))
        assertNull(cache.read(BD,listOf("u1",4,20261216),101));assertNull(cache.read(BD,listOf("u1",3,20261217),101))
    }
    @Test fun prefetchUsesTheActualVisibleColumnsAndHasAnUpperBound() {
        assertFalse(needsRadioBuffer(360f,0,0))
        assertTrue(needsRadioBuffer(360f,5,1));assertFalse(needsRadioBuffer(360f,10,2))
        assertTrue(needsRadioBuffer(1024f,15,3));assertTrue(needsRadioBuffer(1024f,14,2))
        assertFalse(needsRadioBuffer(1024f,20,4));assertFalse(needsRadioBuffer(2000f,2,6))
    }
    @Test fun singleArtistCannotMonopolizeAColdEdition() {
        val many = (1..40).map { track(it,QS).copy(artist="歌手A") }
        val more = (41..80).map { track(it,QS) }
        val local = HomeSingles.localEdition(listOf(many+more),cold,0)
        assertEquals(25,local.size); assertEquals(3,local.count { it.artist=="歌手A" })
    }
    @Test fun coverFallbackIgnoresInvalidPrimary() {
        val row = org.json.JSONObject().put("id",33).put("name","track").put("albumPic","null")
            .put("albumPic120","").put("pic","http://img1.kwcdn.kuwo.cn/33.jpg")
        assertEquals("https://img1.kuwo.cn/33.jpg",BodianClient.song(row)?.artwork)
    }
}
