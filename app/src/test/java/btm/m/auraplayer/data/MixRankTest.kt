// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import btm.m.auraplayer.ui.Upstream
import btm.m.auraplayer.ui.chooseHome
import btm.m.auraplayer.ui.mixBannerTarget
import org.junit.Assert.*
import org.junit.Test

class MixRankTest {
    private fun song(id: Int, title: String = "Song $id", artist: String = "Artist $id", source: String = "") =
        Song(id.toLong(), title, artist, "", uri = "test://tracks/$id", cloud = source.isNotEmpty(), provider = source)
    private fun mix(vararg songs: Song) = MixRank.songs(listOf(songs.toList()), emptyList(), emptyList())
    @Test fun sharedBannerAndLayoutTarget() {
        assertEquals(HomeBannerTarget.NETEASE,Appearance().mixBannerTarget())
        assertEquals(HomeBannerTarget.QQ,Appearance(mixSources=setOf("qq",KG,QS)).mixBannerTarget())
        assertEquals(HomeBannerTarget.NETEASE,Appearance(mixSources=setOf(QS,"local")).mixBannerTarget())
        assertEquals(HomeBannerTarget.LOCAL,Appearance(mixSources=setOf("local")).mixBannerTarget())
    }
    @Test fun normalizedSelections() {
        assertEquals(MIX, normalizeHomeContent(MIX)); assertEquals(MIX, normalizeCloudDisplay(MIX))
        assertEquals(MIX, normalizeCloudDisplay("all")); assertEquals("local", normalizeHomeContent(null))
        assertEquals(1, homeContentSources.count { it == QS }); assertFalse(MIX in nativeSources)
    }
    @Test fun searchRemainsIndependent() {
        val config = Appearance(cloudSearchSource = "qq", cloudSource = KG).chooseHome(MIX)
        assertEquals(MIX, config.homeContent); assertEquals(KG, config.cloudSource); assertEquals("qq", config.cloudSearchSource)
        assertEquals(KG, config.chooseHome(QS).cloudSource)
    }
    @Test fun linkedPagesFollowEitherPageButNotSearch() {
        val old = Appearance(homeContent = BD, cloudSource = KG, cloudSearchSource = "qq")
        val initial = old.copy(linkHomeCloud = true).alignPlatforms(old)
        assertEquals(BD, initial.cloudSource)
        for (id in nativeSources + MIX + "workshop:radio") {
            val home = initial.chooseHome(id).alignPlatforms(initial)
            val cloud = initial.copy(cloudSource = id).alignPlatforms(initial)
            assertEquals(id, home.cloudSource)
            assertEquals(id, cloud.homeContent)
            assertEquals("qq", cloud.cloudSearchSource)
            assertEquals(home, home.alignPlatforms(null))
        }
        val off = initial.copy(linkHomeCloud = false).alignPlatforms(initial)
        assertEquals(BD, off.chooseHome(QS).alignPlatforms(off).cloudSource)
    }
    @Test fun linkedPagesHandleLocalAndDisabledSources() {
        val old = Appearance(homeContent = "local", cloudSource = KG)
        val linked = old.copy(linkHomeCloud = true).alignPlatforms(old)
        assertEquals(KG, linked.homeContent)
        val removed = linked.enablePlatform(KG, false).alignPlatforms(linked)
        assertEquals(MIX, removed.homeContent)
        assertEquals(MIX, removed.cloudSource)
        assertEquals(MIX, removed.copy(cloudSource = KG).alignPlatforms(removed).homeContent)
    }
    @Test fun duplicatesRetainOriginalKeyAndObject() {
        val first = song(1, "Ａ  Song", "DJ")
        val second = song(2, "a SONG ", "dj", KG)
        assertSame(first, mix(first, second).single())
    }
    @Test fun alternateRecordingsRemainSeparate() {
        assertEquals(4, mix(*listOf("Song", "Song (Live)", "Song - Remix", "Song (伴奏)").mapIndexed { i,t -> song(i,t,"A") }.toTypedArray()).size)
    }
    @Test fun emptyArtistsDoNotCollapse() { assertEquals(2, mix(song(1,"A",""), song(2,"A","" )).size) }
    @Test fun fairEvenWithEmptyPools() {
        val pools = listOf((1..30).map { song(it) }, emptyList(), listOf(song(88,source=QS)), listOf(song(99,source=KG)))
        assertEquals(listOf(1L,88L,99L), MixRank.songs(pools, emptyList(), emptyList(),3).map { it.id })
    }
    @Test fun favoriteBoostAndRepeatPenalty() {
        val a = song(1); val b = song(2); val p = listOf(listOf(a,b))
        assertSame(b, MixRank.songs(p, emptyList(), listOf(b)).first())
        assertSame(a, MixRank.songs(p, listOf(b), emptyList()).first())
    }
    @Test fun avoidsConsecutiveArtists() {
        assertEquals(listOf(1L,3L,2L), mix(song(1,artist="A"),song(2,artist="A"),song(3,artist="B")).map { it.id })
    }
    @Test fun handlesNoContentAndLimits() {
        assertTrue(mix().isEmpty()); assertEquals(25,mix(*(1..88).map { song(it) }.toTypedArray()).size)
        assertTrue(MixRank.songs(listOf(listOf(song(1))),emptyList(),emptyList(),0).isEmpty())
    }
    @Test fun collectionsNeverMergedByDisplayName() {
        assertEquals(listOf("A","A","D","B"), MixRank.shelves(listOf(listOf("A","B","C"),listOf("A"),listOf("D")),4))
    }
    @Test fun upstreamBaselineIndependentOfFork() {
        assertFalse(Upstream.newer(1010040)); assertFalse(Upstream.newer(1020039)); assertTrue(Upstream.newer(1020040))
        assertFalse(Upstream.newer(1020040,1020040)); assertFalse(Upstream.newer(1020041,1020042))
    }

    @Test fun nativeFavoriteKeepsMusicIdentity() {
        val qq = song(8, source = "qq").copy(uri = "aura://qqmusic/AMid")
        assertTrue(qq.canRestoreNativeFavorite())
        assertTrue(song(8, source = "netease").copy(uri = "aura://netease/8").canRestoreNativeFavorite())
        assertNotEquals(qq.key, qq.copy(provider = "").key)
    }
    @Test fun nativeFavoriteRejectsTemporaryPlaybackUrls() {
        val qq = song(8, source = "qq")
        listOf("https://example.invalid/8", "aura://qqmusic/", "aura://qqmusic/abc?quality=1").forEach {
            assertFalse(qq.copy(uri = it).canRestoreNativeFavorite())
        }
        assertFalse(song(8, source = "netease").copy(uri = "aura://netease/9").canRestoreNativeFavorite())
    }
    @Test fun pinKeysIsolateAccountsAndSources() {
        assertNotEquals(cloudPinKey("qq", "1", "2"), cloudPinKey("netease", "1", "2"))
        assertNotEquals(cloudPinKey(KG, "1:2", "3"), cloudPinKey(KG, "1", "2:3"))
        assertNotEquals(cloudPinKey(QS, "1", "2"), cloudPinKey(QS, "3", "2"))
    }
}
