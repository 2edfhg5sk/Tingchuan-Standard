// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class CatalogLayoutTest {
    @Test fun independentHomeSectionsRoundTrip() {
        for (target in listOf(HomeSectionTarget.BODIAN, HomeSectionTarget.KUWO)) {
            val before = Appearance()
            val after = before.withHomeLayout(target) {
                it.copy(order = listOf("charts","charts","invalid"), hidden = setOf("spotlight","invalid"))
            }
            val layout = after.homeLayout(target)
            assertEquals("charts", layout.order.first())
            assertEquals(setOf("spotlight"), layout.hidden)
            assertEquals(defaultHomeSectionOrder(target).size, layout.order.distinct().size)
            assertEquals(target == HomeSectionTarget.KUWO, "recent" in layout.order)
            assertEquals(layout, AuraSettings.decodeHomeSectionLayout(AuraSettings.encodeHomeSectionLayout(layout,target),target))
            for (other in HomeSectionTarget.entries.filterNot { it==target })
                assertEquals(before.homeLayout(other),after.homeLayout(other))
            assertEquals(before.homeLayout(target), after.withHomeLayout(target) { HomeSectionLayoutConfig() }.homeLayout(target))
        }
    }
    @Test fun likedAndCollectedAreNotLostWhenNoPersonalListsExist() {
        val liked = AccountList("a", "喜欢", true, 0, true)
        val collected = AccountList("b", "歌单", false, 10)
        val tabs = catalogLibraryTabs(KG, listOf(liked, collected, liked))
        assertEquals(listOf("全部", "收藏"), tabs.map { it.first })
        assertEquals(listOf(liked, collected), tabs.first().second)
        assertEquals(listOf(collected), tabs.last().second)
    }
    @Test fun emptyOrSingleGroupUsesOneTab() {
        assertEquals(1, catalogLibraryTabs(KG, emptyList()).size)
        val lists = listOf(AccountList("a", "A", false, 2), AccountList("b", "B", false, 1))
        assertEquals(listOf("全部" to lists), catalogLibraryTabs(KG, lists))
        assertEquals(listOf("全部" to lists), catalogLibraryTabs(QS, lists))
    }
    @Test fun layoutsInheritUntilFirstEditThenRoundTripSeparately() {
        for ((target,parent) in listOf(HomeSectionTarget.KUGOU to HomeSectionTarget.QQ, HomeSectionTarget.SODA to HomeSectionTarget.NETEASE)) {
            val shared = Appearance().withHomeLayout(parent) { it.copy(hidden = setOf("recent")) }
            val first = shared.homeLayout(target)
            assertEquals(setOf("recent"), first.hidden)
            assertFalse("discover_albums" in first.order)
            val changed = shared.withHomeLayout(target) { it.copy(hidden = setOf("charts")) }
                .withHomeLayout(parent) { it.copy(hidden = setOf("singles")) }
            assertEquals(setOf("charts"), changed.homeLayout(target).hidden)
            assertEquals(setOf("singles"), changed.homeLayout(parent).hidden)
            val json = AuraSettings.encodeHomeSectionLayout(changed.homeLayout(target), target)
            assertEquals(changed.homeLayout(target), AuraSettings.decodeHomeSectionLayout(json, target))
        }
    }
    @Test fun bannerFollowAndIndependentEditsDoNotChangeOtherPages() {
        val shared = Appearance(sharedHomeBanner = false).withBannerConfig(HomeBannerTarget.QQ) { it.copy(imagePath="qq") }
            .withBannerConfig(HomeBannerTarget.NETEASE) { it.copy(imagePath="wy") }
        assertEquals("qq", shared.displayBanner(HomeBannerTarget.KUGOU).imagePath)
        assertEquals("wy", shared.displayBanner(HomeBannerTarget.SODA).imagePath)
        val edited = shared.withBannerConfig(HomeBannerTarget.SODA) { it.copy(followTarget=null, imagePath="soda") }
        assertEquals("soda", edited.displayBanner(HomeBannerTarget.SODA).imagePath)
        assertEquals("wy", edited.displayBanner(HomeBannerTarget.NETEASE).imagePath)
        assertFalse(edited.canFollowBanner(HomeBannerTarget.QQ, HomeBannerTarget.KUGOU))
    }
    @Test fun importedAlbumsWithoutMediaIdsStaySeparate() {
        val a = Song(1,"A","甲","同名",uri="file:a",added=100)
        val b = a.copy(id=2, title="B", artist="乙", uri="file:b")
        val library = HomeLibrary.from(listOf(a,b), emptySet(), emptyMap(), emptyMap(), 0, 0)
        assertEquals(2, library.recentAlbums.size)
        assertEquals(2, library.recentArtists.size)
        assertEquals(HomeLibrary.albumKey(a.copy(albumArtist="合辑")), HomeLibrary.albumKey(b.copy(albumArtist="合辑")))
    }
}
