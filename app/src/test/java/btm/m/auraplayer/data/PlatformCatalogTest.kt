package btm.m.auraplayer.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PlatformCatalogTest {
    @Test fun failedFirstRequestMustStayRetryable() = runBlocking {
        val req = PlatformCatalog(song(KW), true)
        val problem = java.io.IOException()
        val failure = runCatching { req.page(0, listOf(song(KW)), emptyList(), { emptyList() }) { _,_ -> throw problem } }
        assertSame(problem, failure.exceptionOrNull())
    }

    @Test fun sparsePagesKeepCursorAndDoNotReplaySeed() = runBlocking {
        val req = PlatformCatalog(song(KG), true)
        val (_, page) = req.page(24, listOf(song(KG)), emptyList(), { emptyList() }) { _, cursor ->
            CloudPage(listOf(song(KG)), cursor + 24, true)
        }
        assertEquals(96, page.nextOffset)
        assertTrue(page.hasMore)
        assertTrue(page.items.isEmpty())
        val (_, stopped) = req.page(96, listOf(song(KG)), emptyList(), { emptyList() }) { _,_ ->
            CloudPage(listOf(song(KG)), 96, true)
        }
        assertFalse(stopped.hasMore)
    }

    @Test fun missingReleaseRetriesWithTitleAndRejectsPlaceholders() = runBlocking {
        val seed = song(KG).copy(album = "null", albumRemoteId = "null")
        val (_, page) = PlatformCatalog(seed, false).page(0, emptyList(), emptyList(), { emptyList() }) { q,_ ->
            CloudPage(if (q == seed.title) listOf(song(KG)) else emptyList(), 24, false)
        }
        assertEquals("未必", page.items.single().album)
        assertFalse(PlatformCatalog(song(KG).copy(albumRemoteId="null"), false)
            .matches(song(KG,2).copy(album="其他", albumRemoteId="null")))
    }

    private fun song(provider: String, id: Int = 1) = Song(id.toLong(), "未必 (DJ铁柱版)", "言瑾羽", "未必",
        uri = "aura://catalog/$provider/$id", provider = provider, cloud = true, duration = 181000)

    @Test fun noNumericIdNeededForFourCatalogsButNativeGuardsRemain() {
        val keys = mutableSetOf<String>()
        for (provider in catalogSources) {
            val seed = song(provider)
            for (artist in listOf(false, true)) {
                assertTrue(seed.canBrowseRelease(artist))
                val request = PlatformCatalog(seed, artist)
                assertTrue(keys.add(request.key))
                assertNull(request.key.substringAfterLast(':').toLongOrNull())
                assertFalse(request.matches(song(if (provider == KG) QS else KG)))
                assertFalse(song(PROVIDER_QQ).canBrowseRelease(artist))
                assertFalse(song("").canBrowseRelease(artist))
            }
        }
    }

    @Test fun missingAlbumMustNotBorrowOtherVersionOrAmbiguousTitle() {
        val seed = song(KG).copy(album = "")
        val request = PlatformCatalog(seed, false)
        assertEquals("查找所属专辑", seed.albumCaption)
        assertEquals("", request.resolve(listOf(song(KG,2).copy(title = "未必"), song(KW))).name)
        assertEquals("", request.resolve(listOf(song(KG,2), song(KG,3).copy(album = "其他"))).name)
        assertEquals("未必", request.resolve(listOf(song(KG))).name)
        assertFalse(PlatformCatalog(song(KG), false).matches(song(KG,2).copy(artist = "同名专辑")))
    }

    @Test fun artistPagesKeepCollaborationsAndDoNotCountSearchNoise() = runBlocking {
        val request = PlatformCatalog(song(BD), true)
        val duo = song(BD, 2).copy(artist = "另一位 / 言瑾羽")
        val (_, page) = request.page(0, emptyList(), emptyList(), { error("album") }) { _, offset ->
            if (offset == 0) CloudPage(listOf(song(BD,3).copy(artist = "言瑾羽乐队")),24,true,500)
            else CloudPage(listOf(duo,duo,song(KW)),48,true,500)
        }
        assertEquals(48, page.nextOffset)
        assertNull(page.total)
        assertEquals(listOf(duo, song(BD)),page.items)
        assertEquals(2, request.releases(page.items).single().tracks.size)
    }

    @Test fun sodaAlbumUsesProviderOrderAndFullRemoteId() = runBlocking {
        val id = "9182736450987654321000"
        val original = song(QS).copy(albumRemoteId = id)
        val rows = listOf(song(QS,2),original)
        val (_,page) = PlatformCatalog(original, false).page(0,emptyList(),emptyList(), {
            assertEquals(id, it); rows
        }) { _,_ -> error("no search") }
        assertEquals(rows, page.items)
        assertFalse(page.hasMore)
    }
}
