// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test
import btm.m.auraplayer.ui.conceptTabIndex
import btm.m.auraplayer.ui.player.sodaSwipeStep
import btm.m.auraplayer.lyrics.qqLyricId
import btm.m.auraplayer.lyrics.lyricProviderPackage

class Integration148Test {
    @Test fun oldConceptLinksRemainStable() {
        assertEquals(listOf(0,0,1,0), listOf(0,1,2,99).map(::conceptTabIndex))
    }
    @Test fun onlyCommittedVerticalSwipesChangeTracks() {
        assertEquals(1, sodaSwipeStep(-48f))
        assertEquals(-1, sodaSwipeStep(48f))
        assertEquals(0, sodaSwipeStep(47f))
        assertEquals(0, sodaSwipeStep(-12f))
    }
    @Test fun qqLyricsNeverUseSurrogateIds() {
        val qq = song(3).copy(provider = "qq", cloud = true, uri = "aura://qqmusic/Mid123")
        assertEquals("3", qqLyricId(qq))
        assertNull(qqLyricId(qq.copy(id = "Mid123".hashCode().toLong() and 0x7fffffffL)))
        assertNull(qqLyricId(qq.copy(cloud = false)))
        assertNull(qqLyricId(qq.copy(provider = BD)))
    }
    @Test fun preferNativeLyricsOnlyForMatchingCatalogs() {
        val cloud = song(1).copy(cloud = true)
        assertEquals("com.kugou.android", lyricProviderPackage(cloud.copy(provider = KG)))
        assertEquals("cn.kuwo.player", lyricProviderPackage(cloud.copy(provider = KW)))
        assertEquals("btm.m.auraplayer", lyricProviderPackage(cloud.copy(provider = QS)))
        assertEquals("btm.m.auraplayer", lyricProviderPackage(song(1)))
    }

    private fun song(i: Int) = Song(i.toLong(), "S$i", "A", "B", uri="file:///song$i")
    @Test fun localOverlayIsStableAcrossPagesAndIsolatedByAccount() {
        val ref = PlaylistRef(KW,"owner","true:1234")
        assertNotEquals(ref.storageKey, ref.copy(owner="other").storageKey)
        assertNotEquals(ref.storageKey, ref.copy(platform=QS).storageKey)
        assertNotEquals(ref.storageKey, ref.copy(remote="false:1234").storageKey)
        val local = listOf(song(3), song(1))
        val upstream = listOf(song(1), song(2), song(3), song(4))
        assertEquals(listOf(3L,1L,2L,4L), unionTracks(local,upstream).map { it.id })
        assertEquals(listOf(1L,2L,3L,4L), upstream.map { it.id })
    }
    @Test fun partialCountNeverBecomesAnInventedTotal() {
        assertEquals("已加载 24 首", PlaylistSize(null,24,false).label())
        assertEquals("云端 261 首 · 已加载 50 首", PlaylistSize(261,50,false).label())
        assertEquals("已载入 259 首 · 平台标注 261 首", PlaylistSize(261,259,true).label())
        assertEquals(259, PlaylistSize(261,259,true).resolved)
        assertEquals("本地与云端合并 · 共 260 首（本机新增 1 首）", PlaylistSize(261,259,true).label(1))
        assertEquals("共 0 首", PlaylistSize(0,0,true).label())
    }
    @Test fun detailTotalSurvivesPagingAndListRefreshInvalidatesOldCount() {
        val content = CloudPlaylistContent(CloudPlaylist(101L, "Test", 80, ""))
        content.songs = (1..20).map(::song)
        content.recordPageTotal(125)
        assertEquals(125, content.playlistSize().cardCount(80))
        assertEquals(138, content.playlistSize().cardCount(138))
        content.songs = (1..40).map(::song)
        content.recordPageTotal(20)
        assertEquals("云端 125 首 · 已加载 40 首", content.playlistSize().label())
        content.recordPageTotal(null)
        assertEquals(125, content.total)
        content.hasMore = false
        content.recordPageTotal(40)
        assertEquals(40, content.playlistSize().cardCount(80))
    }

    @Test fun unknownTotalCannotBeGuessedFromFirstPage() {
        val content = CloudPlaylistContent(CloudPlaylist(202L, "Test", 0, ""))
        content.songs = (1..20).map(::song)
        content.recordPageTotal(20)
        assertNull(content.playlistSize().cardCount(null))
        content.hasMore = false
        content.recordPageTotal(null)
        assertEquals(20, content.playlistSize().cardCount(null))
        assertEquals(261, PlaylistSize(261,259,true).cardCount(261))
    }
    @Test fun explicitInterestIsReversibleAndDoesNotMutateOfficialData() {
        val raw = (1..5).map(::song)
        val marks = mapOf(interestId(raw.first()) to -1, interestId(raw.last()) to 1)
        val result = orderEdition(raw, marks)
        assertEquals(listOf(5L,2L,3L,4L,1L), result.map { it.id })
        assertEquals(listOf(1L,2L,3L,4L,5L), raw.map { it.id })
        assertSame(raw, orderEdition(raw, emptyMap()))
        assertNotEquals(interestId(raw.first()), interestId(raw.first().copy(title="S1 (Live)")))
    }
    @Test fun providerAffinityIsWeakAndNeverOverridesNegativeVote() {
        val input = listOf(song(1),song(2).copy(artist="B"),song(3).copy(artist="C"))
        val seeds = listOf(song(4).copy(artist="C"),song(5).copy(artist="C"),song(6).copy(artist="C"))
        assertEquals(3L, orderEdition(input,emptyMap(),seeds).first().id)
        assertEquals(3L, orderEdition(input,mapOf(interestId(input[2]) to -1),seeds).last().id)
    }
    @Test fun bodianRanksHighConfidenceAlternatesOnly() {
        val seed = song(1).copy(title="星光", artist="甲、乙", album="原声", duration=210000L)
        val good = seed.copy(artist="乙 / 甲", duration=210300L)
        assertNotNull(Recording.bodianScore(seed,good))
        assertTrue(Recording.bodianScore(seed,seed)!! > Recording.bodianScore(seed,good)!!)
        assertTrue(Recording.bodianScore(seed,good)!! > Recording.bodianScore(seed,seed.copy(album="精选"))!!)
        for (miss in listOf(good.copy(album="精选"), good.copy(duration=215000L), seed.copy(artist="乙"),
            seed.copy(title="星光 Live"),seed.copy(album="原声 (慢版)"),seed.copy(duration=0L)))
            assertNull(Recording.bodianScore(seed,miss))
    }
}
