// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlatformDiscoveryTest {
    private val old = "workshop:aura.source.qishui-music"
    private fun plugin(id: String, enabled: Boolean = true): InstalledWorkshopPlugin {
        val raw = """{"id":"$id","name":"Demo","schemaVersion":1,"category":"SOURCE","payload":{"source":{"protocol":"HTTP_JSON"}}}"""
        return InstalledWorkshopPlugin(WorkshopCodec.parseManifest(raw), enabled, 1L, "test", raw)
    }

    @Test fun conceptDurationUsesFirstPositiveFieldAndKeepsMilliseconds() {
        assertEquals(187000L, CatalogClient.conceptDuration(JSONObject().put("duration", 0).put("timelen", "187")))
        assertEquals(184123L, CatalogClient.conceptDuration(JSONObject().put("timelength_128", 184123)))
        assertEquals(0L, CatalogClient.conceptDuration(JSONObject().put("duration", -1)))
    }
    @Test fun migrateBothSelectorsBeforeFilteringWorkshop() {
        assertEquals(QS, normalizeHomeContent(old))
        assertEquals(QS, normalizeCloudDisplay(old))
        assertEquals(QS, AuraSettings.normalizeCloudSearchSource(old, "qq"))
        assertEquals(QS, AuraSettings.normalizeCloudSearchSource(null, old))
        assertEquals("qq", AuraSettings.normalizeCloudSearchSource("qq", old))
        assertEquals("catalog:qishui", canonicalCatalogRoute("workshop_source:aura.source.qishui-music"))
    }
    @Test fun noPrefixMatchingOrResetOfOtherChoices() {
        listOf(old + ".other", "workshop:demo", KG, QS, "qq", "netease").forEach {
            assertEquals(it, normalizeCloudDisplay(it)); assertEquals(it, normalizeHomeContent(it))
        }
        assertEquals(MIX, normalizeCloudDisplay("workshop:"))
        assertEquals(MIX, normalizeCloudDisplay("all"))
        assertEquals("local", normalizeHomeContent("local"))
        assertEquals("workshop_source:demo", canonicalCatalogRoute("workshop_source:demo"))
    }
    @Test fun installedSodaRetainedButNotEnumerated() {
        val original = plugin(SODA_PLUGIN_ID)
        val state = WorkshopState(installed = listOf(original, plugin("demo"), plugin("inactive", false)))
        assertEquals(listOf("demo"), state.standaloneSources.map { it.manifest.id })
        assertEquals(2, state.standalonePlugins.size)
        assertEquals(original, state.installed.first())
        assertEquals(1, nativeSources.count { it == QS })
    }
    @Test fun registryHidesBundledSourceOnly() {
        val registry = WorkshopCodec.parseRegistry("""{"schemaVersion":1,"plugins":[{"id":"$SODA_PLUGIN_ID","manifestPath":"a.json"},{"id":"demo","name":"demo","manifestPath":"b.json"}]}""")
        assertEquals(listOf("demo"), registry.plugins.map { it.id })
    }
    @Test fun chartAndPlaylistIdentitiesAreSeparateAndExact() {
        val data = JSONObject("""{"data":{"info":[{"rankid":17,"rankname":"<b>热歌</b>","imgurl":"https://img.example.org/{size}/a.png"},{"rankid":"17","rankname":"duplicate"},{"rankid":"x/1","name":"invalid"}]}}""")
        val chart = conceptCollections(data, ConceptShelf.CHARTS).single()
        assertEquals(ConceptCollection("17", "热歌", "https://img.example.org/400/a.png", ConceptShelf.CHART), chart)
        val pl = conceptCollections(JSONObject("""{"data":{"special_list":[{"global_collection_id":"12345678901234567890","specialname":"春风"},{"listid":"local","name":"private"}]}}"""), ConceptShelf.CHANNELS).single()
        assertEquals("12345678901234567890", pl.id)
        assertEquals(ConceptShelf.PLAYLIST, pl.shelf)
    }
    @Test fun publicRequestsAreTypedAndPaged() {
        assertEquals("2", ConceptShelf.CHART.params(24, "3")["page"])
        assertEquals("3", ConceptShelf.CHART.params(0, "3")["rankid"])
        assertEquals("ABC", ConceptShelf.PLAYLIST.params(0, "ABC")["global_collection_id"])
        assertEquals(setOf("type", "page", "pagesize"), ConceptShelf.NEW.params(0).keys)
        assertTrue(runCatching { ConceptShelf.CHART.params(1, "4") }.isFailure)
        assertTrue(runCatching { ConceptShelf.CHART.params(0, "5&custom=x") }.isFailure)
    }
    @Test fun playlistsKeepAccountAndLocalLikesSeparate() {
        val liked = AccountList("1", "我喜欢", true, 1, true)
        val own = AccountList("2", "创建", true, 8)
        val collected = AccountList("2", "收藏", false, 3)
        val all = listOf(liked, own, collected)
        assertEquals(listOf(own), accountSections(KG, all, 0))
        assertEquals(listOf(collected), accountSections(KG, all, 1))
        assertEquals(all, accountSections(QS, all, 2))
    }
    @Test fun malformedSongsDoNotTurnIntoSuccessfulEmptyChart() {
        assertTrue(runCatching { conceptSongs(JSONObject("""{"data":{"song_list":[{"title":"no hash"}]}}"""), 0) }.isFailure)
        val page = conceptSongs(JSONObject("""{"data":{"song_list":[{"file_hash":"1234567890abcdef1234567890abcdef","songname":"one"}]}}"""), 0)
        assertEquals("one", page.items.single().title)
        assertEquals(KG, page.items.single().provider)
    }

    @Test fun nestedConceptChartRowsRetainTitleIdentityAndBadge() {
        val row = JSONObject("""{"data":{"info":[{"audio_info":{"hash_128":"1234567890abcdef1234567890abcdef","audio_name":"歌手 - 风","album_audio_id":32},"album_info":{"album_sizable_cover":"https://img.example.org/{size}/image.jpg"},"privilege":{"pay_type":1}}]}}""")
        val song = conceptSongs(row, 0).items.single()
        assertEquals("风", song.title); assertEquals("歌手", song.artist)
        assertEquals(32L, song.id); assertTrue(song.vip)
        assertEquals("https://img.example.org/400/image.jpg", song.artwork)
    }
    @Test fun publicChartIgnoresMissingAndDuplicateTracks() {
        val page = JSONObject("""{"chartTracks":[{"track":{"name":"A","id":"7654496187366426641"}},{"track":{"name":"B","id":"7654496187366426641"}},{"track":{"id":"1"}}]}""")
        assertEquals("A", CatalogClient.chartTracks(page).single().title)
        assertTrue(CatalogClient.chartTracks(JSONObject()).isEmpty())
    }
    @Test fun coverDirectoryUsesOnlyTheKnownPublicImageHostAndKey() {
        fun artwork(host: String, key: String): String = CatalogClient.sodaSong(JSONObject("""{"id":"7654496187366426641","name":"A","album":{"url_cover":{"urls":["https://$host/img/"],"uri":"$key"}}}"""))!!.artwork
        val valid = "tos-cn-v-2774c002/abcxyz123"
        assertEquals("https://p3-luna.douyinpic.com/img/$valid~c5_375x375.jpg", artwork("p3-luna.douyinpic.com", valid))
        assertEquals("", artwork("img.example.org", valid))
        assertEquals("", artwork("p3-luna.douyinpic.com", "../bad/abcxyz123"))
    }

    private val kgRaw = """{"id":"$KUGOU_PLUGIN_ID","name":"酷狗音乐","schemaVersion":1,"category":"SOURCE","payload":{"source":{"providerId":"kugou-music","protocol":"KUGOU_BUILTIN","builtinApi":true}}}"""
    @Test fun kugouIsInstallableButUsesNativeCatalog() {
        val registry = WorkshopCodec.parseRegistry("""{"schemaVersion":1,"plugins":[{"id":"$KUGOU_PLUGIN_ID","manifestPath":"plugin.json"}]}""")
        assertEquals(KUGOU_PLUGIN_ID, registry.plugins.single().id)
        val plugin = InstalledWorkshopPlugin(WorkshopCodec.parseManifest(kgRaw),true,1L,"test",kgRaw)
        val state = WorkshopState(installed=listOf(plugin))
        assertEquals(plugin,state.standalonePlugins.single())
        assertEquals(true,state.standaloneSources.isEmpty())
        assertEquals(true,state.kugouPluginEnabled)
        assertEquals(false,state.copy(installed=listOf(plugin.copy(enabled=false))).kugouPluginEnabled)
        assertEquals(KG_APP,canonicalSource("workshop:$KUGOU_PLUGIN_ID"))
        assertEquals("catalog:$KG_APP",canonicalCatalogRoute("workshop_source:$KUGOU_PLUGIN_ID"))
    }
    @Test fun kugouCannotRedirectAccountOrFallBackToHttpJson() {
        listOf(kgRaw.replace(KUGOU_PLUGIN_ID,"demo.source"),kgRaw.replace("KUGOU_BUILTIN","HTTP_JSON"),
            kgRaw.replace("true", """true,"baseUrl":"https://example.org" """)).forEach {
            assertEquals(true,runCatching { WorkshopCodec.parseManifest(it) }.isFailure)
        }
    }

    @Test fun separateKugouIdentityAndDailyCardTitles(){
        val original = Song(1L,"A","B","",uri="aura://catalog/kugou/1/abc",cloud=true,provider=KG)
        val regular=original.forKugou(KG_APP)
        assertEquals("aura://catalog/kugou_music/1/abc",regular.uri)
        assertEquals(false,original.key==regular.key)
        assertEquals("cloud:kugou_music:abc",regular.key)
        assertEquals("潮趣日听",btm.m.auraplayer.ui.dailyCardTitle(BD))
        assertEquals("每日推荐",btm.m.auraplayer.ui.dailyCardTitle(KG_APP))
        assertEquals("今日推荐",btm.m.auraplayer.ui.dailyCardTitle(QS))
        assertEquals(true,KG in Appearance().enablePlatform(KG_APP,false).activePlatforms)
    }
}
