// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HomeRoutingTest {
    private val first = Song(1,"星光","甲","原声",duration=210000L,uri="aura://catalog/kuwo/1",cloud=true,provider=KW)
    private val second = first.copy(id=2, uri="aura://catalog/kuwo/2")
    @Test fun changingInterestsPreservesPagedHomeWithoutChangingOriginalOrder() {
        val list = CloudPlaylist(1L, "猜你喜欢", 0, "")
        val raw = CloudPlaylistContent(list).apply { songs = listOf(first); offset = 30 }
        val page = CloudPlaylistContent(list).apply { songs = listOf(second, first); offset = 90 }
        raw.homeEdition = emptyMap<String, Int>() to page
        assertSame(page, raw.homeSeed())
        assertEquals(90, raw.homeSeed().offset)
        assertEquals(listOf(first), raw.songs)
        raw.songs = listOf(first, second, first.copy(id=3))
        assertSame(raw, raw.homeSeed())
    }
    @Test fun aBackupUrlCannotOverrideTrialRestrictions() {
        for (flag in listOf("preview","isTrial","is_trial")) {
            assertTrue(CatalogClient.blocked(org.json.JSONObject().put(flag,true).put("backupUrl","https://example.org/song")))
            assertTrue(CatalogClient.blocked(org.json.JSONObject().put(flag,1)))
        }
        assertFalse(CatalogClient.blocked(org.json.JSONObject().put("isTrial",false)))
    }
    @Test fun onlyUpgradeOfficialHttpCdn() {
        assertEquals("https://a.kuwo.cn/file.mp3",catalogMediaLink("http://a.kuwo.cn/file.mp3"))
        assertNull(catalogMediaLink("http://fakekuwo.cn/file.mp3"))
        assertNull(catalogMediaLink("http://user:pass@a.kuwo.cn/file.mp3"))
        assertNull(catalogMediaLink("http://a.kuwo.cn:7000/file.mp3"))
    }
    @Test fun normalTracksAndMemberErrorsDoNotTriggerAlternatives() {
        for (member in listOf(true,false)) for (trial in listOf(true,false)) {
            assertFalse(needsCatalogAlternative(false,member,true,trial))
            assertFalse(needsCatalogAlternative(true,true,true,trial))
        }
        assertFalse(needsCatalogAlternative(true,false,false,false))
        assertTrue(needsCatalogAlternative(true,false,true,false))
        assertTrue(needsCatalogAlternative(true,false,false,true))
    }
    @Test fun guessFeedIsDistinctFromDaily() {
        assertEquals("guess",PlatformPage.Feed(KW,"owner",mode="guess").mode)
        assertTrue(runCatching { PlatformPage.Feed(KW,"owner",mode="daily") }.isFailure)
    }
    @Test fun guessUsesOffsetAndDropsRepeatedRows() = runBlocking {
        val page = nextKuwoGuess(30,setOf(first.key)) { cursor ->
            assertEquals(30,cursor)
            CloudPage(listOf(first,second,second),60,true)
        }
        assertEquals(listOf(second),page.items)
        assertTrue(page.canAdvance(30,1))
    }
    @Test fun guessDoesNotSpinOnRepeatedWindow() = runBlocking {
        val offsets = mutableListOf<Int>()
        val page = nextKuwoGuess(60,setOf(first.key)) { cursor ->
            offsets.add(cursor)
            CloudPage(listOf(first),cursor+30,true)
        }
        assertEquals(listOf(60,0),offsets)
        assertFalse(page.hasMore)
    }
    @Test fun rotatingFirstWindowCanContinue() = runBlocking {
        val page = nextKuwoGuess(30,setOf(first.key)) { cursor ->
            CloudPage(if (cursor==0) listOf(second) else emptyList(),cursor+30,false)
        }
        assertEquals(listOf(second),page.items)
        assertTrue(page.canAdvance(30,1))
    }
    @Test fun noCatalogCanSendDownloadToNetease() {
        val hit=first.copy(id=5,provider="",uri="aura://netease/5")
        for (provider in listOf(BD,KW,KG,QS)) {
            val original=first.copy(provider=provider)
            assertFalse(original.netease)
            assertNull(SourceRoute.uniqueRecording(original,listOf(hit)))
        }
    }
}
