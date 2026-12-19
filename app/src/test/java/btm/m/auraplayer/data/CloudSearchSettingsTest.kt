package btm.m.auraplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSearchSettingsTest {
    @Test
    fun lyricSearchPreservesTheOldCloudCategoryAndPersistsOptOut() {
        val previous = AuraSettings.decodeSearchSettingsConfig("""{"defaultCategory":"lyrics"}""")
        assertTrue(previous.searchLyrics)
        assertTrue(SearchCategory.LYRICS in previous.categories(SearchContentScope.LOCAL, "netease"))
        assertTrue(SearchCategory.LYRICS in previous.categories(SearchContentScope.CLOUD, PROVIDER_QQ))

        val disabled = previous.copy(searchLyrics = false)
        val restored = AuraSettings.decodeSearchSettingsConfig(AuraSettings.encodeSearchSettingsConfig(disabled))
        assertEquals(disabled, restored)
        assertEquals(setOf(SearchCategory.ALL, SearchCategory.SONG, SearchCategory.ALBUM, SearchCategory.ARTIST, SearchCategory.PLAYLIST),
            restored.categories(SearchContentScope.LOCAL, "netease").toSet())
        assertEquals(SearchCategory.entries - SearchCategory.LYRICS, restored.categories(SearchContentScope.CLOUD, "netease"))
        // MV 仅在云端搜索可用；本地与纯原生云端（netease/qq）的可用分类以同一过滤器展开。
        assertTrue(SearchCategory.MV !in restored.categories(SearchContentScope.LOCAL, "netease"))
        assertEquals(restored.categories(SearchContentScope.LOCAL, "netease"),
            restored.categories(SearchContentScope.CLOUD, PROVIDER_QQ).filter { it != SearchCategory.MV })
    }

    @Test
    fun upgradesExistingQqSearchPreferenceWhileAllowingIndependentSelection() {
        assertEquals("qq", AuraSettings.normalizeCloudSearchSource(null, "qq"))
        assertEquals("netease", AuraSettings.normalizeCloudSearchSource(null, "all"))
        assertEquals("netease", AuraSettings.normalizeCloudSearchSource("netease", "qq"))
        assertEquals("qq", AuraSettings.normalizeCloudSearchSource("qq", "netease"))
        assertEquals("netease", AuraSettings.normalizeCloudSearchSource("unsupported", "qq"))
    }

    @Test fun catalogShortcutDoesNotRebindSavedSearchOrExposeUnselectableAll() {
        for (saved in nativeSources + MIX) for (platform in catalogSources) {
            val cfg = Appearance(cloudSearchSource = saved, homeContent = platform, linkHomeCloud = true)
                .alignPlatforms(null)
            val shortcut = cfg.catalogSearchOverride(platform)
            assertEquals(platform, shortcut)
            assertEquals(SearchCategory.SONG, cfg.searchCategoryFor(SearchCategory.ALL, true, shortcut!!))
            assertEquals(SearchCategory.ALBUM, cfg.searchCategoryFor(SearchCategory.ALBUM, true, shortcut))
            assertEquals(saved, cfg.catalogSearchOverride(null) ?: cfg.cloudSearchSource)
            assertEquals(saved, cfg.cloudSearchSource)
        }
    }

    @Test fun disabledAndLocalScopesRejectCatalogOverrides() {
        for (id in catalogSources) {
            assertEquals(null, Appearance(disabledPlatforms = setOf(id)).catalogSearchOverride(id))
            assertEquals(null, Appearance(cloudDisabled = true).catalogSearchOverride(id))
            val local = SearchSettingsConfig(sources = setOf(SearchContentScope.LOCAL))
            assertEquals(null, Appearance(search = local).catalogSearchOverride(id))
        }
        assertEquals(SearchCategory.ALL, Appearance().searchCategoryFor(SearchCategory.ALL, false, QS))
    }
}
