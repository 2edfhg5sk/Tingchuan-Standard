package btm.m.auraplayer.playback

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * 非网易云平台播放回传：曲目标识解析（纯函数）与挂接/门控源码契约。
 */
class PlatformScrobbleTrackerTest {
    private fun parse(
        key: String,
        provider: String = "",
        rawUri: String = "",
        albumId: Long = 0L,
        albumRemoteId: String? = null,
    ) = PlatformScrobbleTracker.parseTrackSpec(key, provider, rawUri, albumId, albumRemoteId)

    @Test fun parsesKugouCatalogUri() {
        val hash = "0123456789ABCDEF0123456789ABCDEF"
        val spec = parse("cloud:kugou:$hash", "kugou", "aura://catalog/kugou/12345678/$hash?quality=high")
        assertNotNull(spec)
        assertEquals(PlatformScrobbleTracker.Kind.KUGOU, spec!!.kind)
        assertEquals(12345678L, spec.numericId)
        assertEquals(hash.lowercase(), spec.hash)
        assertEquals(hash.lowercase(), spec.rawId)
        assertEquals(0L, spec.albumId)
    }

    @Test fun parsesKugouFallbackHashFromKeyAndAlbumExtras() {
        val hash = "abcdefabcdefabcdefabcdefabcdefab"
        val spec = parse("cloud:kugou:$hash", "kugou", "", albumId = 77L, albumRemoteId = "88")
        assertEquals(PlatformScrobbleTracker.Kind.KUGOU, spec!!.kind)
        assertEquals(0L, spec.numericId)
        assertEquals(hash, spec.hash)
        assertEquals(77L, spec.albumId)
        val spec2 = parse("cloud:kugou:$hash", "kugou", "aura://catalog/kugou/99999/$hash", 0L, "88")
        assertEquals(99999L, spec2!!.numericId)
        assertEquals(88L, spec2.albumId)
    }

    @Test fun parsesQishuiBodianKuwoFromUriOrKey() {
        val qs = parse("cloud:qishui:123", "qishui", "aura://catalog/qishui/7707598859087480851?x=1")
        assertEquals(PlatformScrobbleTracker.Kind.QISHUI, qs!!.kind)
        assertEquals("7707598859087480851", qs.rawId)
        assertEquals(7707598859087480851L, qs.numericId)

        val qsKey = parse("cloud:qishui:7707598859087480851", "qishui", "")
        assertEquals("7707598859087480851", qsKey!!.rawId)

        val bd = parse("cloud:bodian:123", "bodian", "aura://catalog/bodian/9876543210")
        assertEquals(PlatformScrobbleTracker.Kind.BODIAN, bd!!.kind)
        assertEquals("9876543210", bd.rawId)

        val kw = parse("cloud:kuwo:123", "kuwo", "aura://catalog/kuwo/4567890/")
        assertEquals(PlatformScrobbleTracker.Kind.KUWO, kw!!.kind)
        assertEquals("4567890", kw.rawId)
        assertEquals(4567890L, kw.numericId)
    }

    @Test fun parsesQqMidFromUriOrKey() {
        val fromUri = parse("cloud:qq:001", "qq", "aura://qqmusic/0039MnYb0qxYhV?quality=lossless")
        assertEquals(PlatformScrobbleTracker.Kind.QQ, fromUri!!.kind)
        assertEquals("0039MnYb0qxYhV", fromUri.mid)
        assertEquals("0039MnYb0qxYhV", fromUri.rawId)
        val fromKey = parse("cloud:qq:0039MnYb0qxYhV", "qq", "")
        assertEquals("0039MnYb0qxYhV", fromKey!!.mid)
        val fromProvider = parse("cloud:qq:0039MnYb0qxYhV", "qq", "aura://other/x")
        assertEquals("0039MnYb0qxYhV", fromProvider!!.mid)
    }

    @Test fun rejectsLocalNeteaseAndEmptyIdentifiers() {
        assertNull(parse("local:content://1", "", ""))
        assertNull(parse("cloud:netease:42", "netease", "aura://netease/42"))
        assertNull(parse("cloud:kugou:", "", ""))
        assertNull(parse("cloud:qishui:", "", ""))
        assertNull(parse("cloud:qq:", "", ""))
    }

    @Test fun kindFollowsProviderWhenKeyPrefixIsGeneric() {
        assertEquals(PlatformScrobbleTracker.Kind.KUGOU, parse("cloud:generic", "kugou", "aura://catalog/kugou/1/0123456789abcdef0123456789abcdef")!!.kind)
        assertEquals(PlatformScrobbleTracker.Kind.QISHUI, parse("cloud:generic", "qishui", "aura://catalog/qishui/7707598859087480851")!!.kind)
        assertEquals(PlatformScrobbleTracker.Kind.BODIAN, parse("cloud:generic", "bodian", "aura://catalog/bodian/123456")!!.kind)
        assertEquals(PlatformScrobbleTracker.Kind.KUWO, parse("cloud:generic", "kuwo", "aura://catalog/kuwo/123456")!!.kind)
        assertEquals(PlatformScrobbleTracker.Kind.QQ, parse("cloud:generic", "qq", "aura://qqmusic/0039MnYb0qxYhV")!!.kind)
    }

    @Test fun serviceHooksTrackTransitionsAndFlushes() {
        val service = File("src/main/java/btm/m/auraplayer/playback/PlaybackService.kt").readText(Charsets.UTF_8)
        assertTrue(service.contains("private var platformScrobble: PlatformScrobbleTracker? = null"))
        assertTrue(service.contains("PlatformScrobbleTracker(app)"))
        assertTrue(service.contains("platformTracker.onAutoTransition(player)"))
        assertTrue(service.contains("platformTracker.onMediaItemTransition(player)"))
        assertTrue(service.contains("platformTracker.onPlaybackStateChanged(player)"))
        assertTrue(service.contains("platformTracker.onTick(player)"))
        assertTrue(service.contains("platformScrobble?.flushOnStop()"))
    }

    @Test fun historyWritebackIsImmediateWithout30sThreshold() {
        assertTrue(NeteaseScrobbleTracker.isQualifiedListen(1, 240, false))
        assertTrue(NeteaseScrobbleTracker.isQualifiedListen(1, 240, true))
        assertFalse(NeteaseScrobbleTracker.isQualifiedListen(0, 240, false))
        val netease = File("src/main/java/btm/m/auraplayer/playback/NeteaseScrobbleTracker.kt").readText(Charsets.UTF_8)
        assertFalse(netease.contains("playedSec >= 30"))
        assertFalse(netease.contains("playedSec >= 10"))
        val tracker = File("src/main/java/btm/m/auraplayer/playback/PlatformScrobbleTracker.kt").readText(Charsets.UTF_8)
        assertTrue(tracker.contains("if (!session.reported) {"))
        assertFalse(tracker.contains("!session.reported && session.kind != Kind.QISHUI"))
        assertFalse(tracker.contains("playedMs < 10_000"))
        assertFalse(tracker.contains("playedMs < 5000"))
        assertFalse(tracker.contains("playedSec >= 30"))
        val profile = File("src/main/java/btm/m/auraplayer/playback/ListeningProfileTracker.kt").readText(Charsets.UTF_8)
        assertTrue(profile.contains("isProfileQualifiedListen(playedSec, totalSec, completed)"))
    }

    @Test fun trackerGatesEveryPlatformAndUsesQualifiedListenThreshold() {
        val tracker = File("src/main/java/btm/m/auraplayer/playback/PlatformScrobbleTracker.kt").readText(Charsets.UTF_8)
        assertTrue(tracker.contains("if (settings.cloudDisabled) return false"))
        for (field in listOf(
            "sodaScrobbleEnabled", "bodianScrobbleEnabled", "qqScrobbleEnabled",
            "kugouScrobbleEnabled", "kuwoScrobbleEnabled",
        )) {
            assertTrue("缺少开关门控 $field", tracker.contains("settings.$field"))
        }
        assertTrue(tracker.contains("NeteaseScrobbleTracker.isQualifiedListen(playedSec, totalSec, completed)"))
        assertTrue(tracker.contains("if (session.reported) return"))
        assertTrue(tracker.contains("COOLDOWN_MS"))
    }

    @Test fun settingsExposeAllCloudWriteAndScrobbleSwitches() {
        val settings = File("src/main/java/btm/m/auraplayer/data/AuraSettings.kt").readText(Charsets.UTF_8)
        for (field in listOf(
            "qqScrobbleEnabled", "kugouScrobbleEnabled", "kuwoScrobbleEnabled",
            "bodianScrobbleEnabled", "sodaScrobbleEnabled",
            "kugouCloudWriteEnabled", "kuwoCloudWriteEnabled",
            "bodianCloudWriteEnabled", "sodaCloudWriteEnabled",
        )) {
            assertTrue("缺少字段 $field", Regex("""val\s+$field\s*:\s*Boolean\s*=\s*false""").containsMatchIn(settings))
            assertTrue("缺少持久化 $field", settings.contains("""putBoolean("$field", v.$field)"""))
            assertTrue("缺少读取 $field", settings.contains("""prefs.getBoolean("$field", false)"""))
        }
    }

    @Test fun catalogSettingsPageExposesScrobbleAndHeartSwitches() {
        val page = File("src/main/java/btm/m/auraplayer/ui/CatalogPreferences.kt").readText(Charsets.UTF_8)
        assertTrue(page.contains("item(\"\$id:cloud_write\")"))
        assertTrue(page.contains("\"云端回传\""))
        for (field in listOf("kugouScrobbleEnabled", "sodaScrobbleEnabled", "bodianScrobbleEnabled", "kuwoScrobbleEnabled")) {
            assertTrue("缺少开关 $field", page.contains(field))
        }
        for (field in listOf("kugouCloudWriteEnabled", "sodaCloudWriteEnabled", "bodianCloudWriteEnabled")) {
            assertTrue("缺少红心开关 $field", page.contains(field))
        }
        // 酷我已接入红心/歌单写回：开关与 summary 覆盖 KW
        assertTrue(page.contains("KW -> settings.kuwoCloudWriteEnabled"))
        assertTrue(page.contains("id == KW"))
    }

    @Test fun qqSettingsPageExposesScrobbleSwitch() {
        val page = File("src/main/java/btm/m/auraplayer/ui/SettingsPages.kt").readText(Charsets.UTF_8)
        assertTrue(page.contains("qq_scrobble"))
        assertTrue(page.contains("qqScrobbleEnabled"))
        val qq = page.substringAfter("private fun LazyListScope.qqCloudItems(").substringBefore("@Composable\nfun LoginPage(")
        assertTrue(qq.contains("qq_scrobble"))
        assertTrue(qq.contains("qq_cloud_write"))
    }

    @Test fun viewModelHeartWriteBackIsGatedAndRollsBack() {
        val vm = File("src/main/java/btm/m/auraplayer/AuraViewModel.kt").readText(Charsets.UTF_8)
        assertTrue(vm.contains("writeCatalogCloudLike(song, source, target)"))
        assertTrue(vm.contains("private fun catalogCloudWriteAllowed(source: String): Boolean"))
        assertTrue(vm.contains("if (!cloudEnabled) return false"))
        for (field in listOf("kugouCloudWriteEnabled", "sodaCloudWriteEnabled", "bodianCloudWriteEnabled", "qqCloudWriteEnabled")) {
            assertTrue("缺少门控 $field", vm.contains("s.$field"))
        }
        assertTrue(vm.contains("syncCatalogLike(song, source, want) { sameAccount() && catalogCloudWriteAllowed(source) }"))
        assertTrue(vm.contains("if (sameAccount()) restoreCatalogLike(source, key, snapshot)"))
        assertTrue(vm.contains("noteCloudWriteFailure(catalogWriteFailure(source, e))"))
        val syncBody = vm.substringAfter("private suspend fun syncCatalogLike(").substringBefore("private fun kugouIdentity(")
        assertTrue(syncBody.contains("valid: () -> Boolean"))
        for (provider in listOf("KG, KG_APP", "QS", "BD", "KW", "PROVIDER_QQ")) {
            val branch = syncBody.substringAfter("$provider -> {").substringBefore(10.toChar().toString() + "            }")
            assertTrue(provider,branch.contains("verifyAccount()"))
        }
        assertTrue(syncBody.contains("requireCloudAck(KuwoClient.setFavorite(app, cookie, id, liked))"))
        assertFalse(syncBody.contains("if (cookie.isBlank()) return"))
    }

    @Test fun homeBatchesAdvanceOnExplicitRefreshOrAnotherEndSwipe() {
        val row = File("src/main/java/btm/m/auraplayer/ui/CatalogDetails.kt").readText(Charsets.UTF_8)
        assertTrue(row.contains("recommendationSwipe(keys,onNearEnd"))
        assertTrue(row.contains("!scroll.canScrollForward"))
        val gesture=File("src/main/java/btm/m/auraplayer/ui/RecommendationSwipe.kt").readText()
        assertTrue(gesture.contains("guard.begin(edge,scrolling"))
        assertTrue(gesture.contains("guard.finish(endNow())"))
        val cloud = File("src/main/java/btm/m/auraplayer/ui/CloudHomePage.kt").readText(Charsets.UTF_8)
        val section=cloud.substringAfter("internal fun CloudSinglesSection(").substringBefore("internal fun QqHomePage(")
        assertTrue(section.contains("state.requestRefresh()"))
        assertTrue(section.contains("onNearEnd = refreshAction"))
        assertTrue(section.contains("model.playRecommendations(tracks, it, source)"))
        assertFalse(section.contains("model.current"))
        val local = File("src/main/java/btm/m/auraplayer/ui/LocalHomePage.kt").readText(Charsets.UTF_8)
        assertFalse(local.contains("snapshotFlow { model.current?.key }"))
        assertTrue(local.contains("onClick = advanceMix"))
        val radio = File("src/main/java/btm/m/auraplayer/ui/ExtraHome.kt").readText(Charsets.UTF_8)
        assertFalse(radio.contains("lastRadioPlay"))
    }

    @Test fun liveUpdatesPermissionFallsBackToAppOp() {
        val support = File("src/main/java/btm/m/auraplayer/ui/SystemIslandSupport.kt").readText(Charsets.UTF_8)
        assertTrue(support.contains("android:post_promoted_notifications"))
        assertTrue(support.contains("canPostPromotedNotifications(context)"))
        val controller = File("src/main/java/btm/m/auraplayer/playback/HyperIslandLyricsController.kt").readText(Charsets.UTF_8)
        assertTrue(controller.contains("canPostPromotedNotifications(app)"))
    }

    @Test fun cloudWriteFixesStayInPlace() {
        val tracker = File("src/main/java/btm/m/auraplayer/playback/PlatformScrobbleTracker.kt").readText(Charsets.UTF_8)
        assertTrue(tracker.contains("Always try the start report"))
        val kugou = File("src/main/java/btm/m/auraplayer/data/KugouGateway.kt").readText(Charsets.UTF_8)
        assertTrue(kugou.contains("ensureConceptDfid(session)"))
        assertTrue(kugou.contains("risk/v2/r_register_dev"))
        val bodian = File("src/main/java/btm/m/auraplayer/data/ExtraCatalogs.kt").readText(Charsets.UTF_8)
        assertTrue(bodian.contains("private fun postWrite("))
        assertTrue(bodian.contains("session.isNotBlank() -> args + listOf("))
        val netease = File("src/main/java/btm/m/auraplayer/data/OfficialNeteaseClient.kt").readText(Charsets.UTF_8)
        assertTrue(netease.contains("eapi") && netease.contains("pathWithoutApi"))
        assertTrue(netease.contains("setSongLike"))
    }

    @Test fun cloudWriteAndAutoFillFixesRound142() {
        val kugou = File("src/main/java/btm/m/auraplayer/data/KugouGateway.kt").readText(Charsets.UTF_8)
        assertTrue(kugou.contains("private fun playlistListJson("))
        assertTrue(kugou.contains("conceptRequest") && kugou.contains("v7/get_all_list"))
        assertTrue(kugou.contains("val listVer = playlistVersion(auth, device, dfid, listId, regular) ?: 0L"))
        assertTrue(kugou.contains("val dfid = if (regular) ensureStandardDfid(session) else ensureConceptDfid(session)"))

        val tracker = File("src/main/java/btm/m/auraplayer/playback/PlatformScrobbleTracker.kt").readText(Charsets.UTF_8)
        assertTrue(tracker.contains("THRESHOLD(\"threshold\")"))
        assertTrue(tracker.contains("flushCurrent(Reason.THRESHOLD, completed = false)"))
        assertTrue(tracker.contains("KUGOU_HISTORY_REJECTED"))

        val netease = File("src/main/java/btm/m/auraplayer/data/NeteaseApi.kt").readText(Charsets.UTF_8)
        val likeBody = netease.substringAfter("suspend fun likeSong(").substringBefore("sendComment")
        assertTrue(likeBody.contains("request(\"playlist/tracks\""))
        assertTrue(likeBody.contains("official.setSongLike"))

        val vm = File("src/main/java/btm/m/auraplayer/AuraViewModel.kt").readText(Charsets.UTF_8)
        assertTrue(vm.contains("private fun catalogExplicitPlaylistAllowed("))
        assertTrue(vm.contains("maybeAutoFillQueue(player)"))
        assertTrue(vm.contains("remainingItems <= 3"))
        assertTrue(vm.contains("queueFillRetryAtMs"))
        assertTrue(vm.contains("playerQueueKeys"))

        val ui = File("src/main/java/btm/m/auraplayer/ui/CloudHomePage.kt").readText(Charsets.UTF_8)
        assertFalse(ui.contains("lastPlaybackTrigger"))
        assertTrue(ui.contains("state.publish(candidates,limit)"))
        assertTrue(ui.contains("if (singles.tracks.isNotEmpty() || !singles.loading) LocalEditionSection"))
        val radio = File("src/main/java/btm/m/auraplayer/ui/ExtraHome.kt").readText(Charsets.UTF_8)
        assertFalse(radio.contains("triggeredRadioKeys"))
        assertTrue(radio.contains("model.playFeed(content, index)"))
        val cloudNames = File("src/main/java/btm/m/auraplayer/ui/CloudPlaylistWriteUi.kt").readText(Charsets.UTF_8)
        assertTrue(cloudNames.contains("KW -> \"酷我音乐\""))
        val support = File("src/main/java/btm/m/auraplayer/ui/SystemIslandSupport.kt").readText(Charsets.UTF_8)
        assertTrue(support.contains("promotedPermissionDiagnostics"))
    }

    @Test fun mvBadgeAndSearchAutoLoadContracts() {
        val resolver = File("src/main/java/btm/m/auraplayer/data/MvResolver.kt").readText(Charsets.UTF_8)
        assertTrue(resolver.contains("suspend fun probe(app: AuraApplication, song: Song)"))
        assertTrue(resolver.contains("resolveQishui(app, song)"))
        assertTrue(resolver.contains("BodianClient.mvInfoStrict"))
        val models = File("src/main/java/btm/m/auraplayer/data/MvModels.kt").readText(Charsets.UTF_8)
        assertTrue(models.contains("provider == KG || provider == KG_APP || provider == KW || provider == BD || provider == QS"))
        assertTrue(models.contains("parseSodaMvInfo"))
        val vm = File("src/main/java/btm/m/auraplayer/AuraViewModel.kt").readText(Charsets.UTF_8)
        assertTrue(vm.contains("cloudLikedConfirmed"))
        assertTrue(vm.contains("val serverLiked = song.id in (cloudLikedConfirmed ?: emptySet())"))
        assertTrue(vm.contains("fun canOpenMv(song: Song)"))
        assertTrue(vm.contains("MvResolver.probe(app, target)"))
        assertTrue(vm.contains("searchLoadingMore"))
        assertTrue(vm.contains("SEARCH_MORE"))
        val page = File("src/main/java/btm/m/auraplayer/ui/MusicSearchPage.kt").readText(Charsets.UTF_8)
        assertTrue(page.contains("mvSong = hit.song?.takeIf"))
        assertTrue(page.contains("else result.mvSong?.let { MvBadge(model, it, compact = true) }"))
        assertTrue(page.contains("snapshotFlow {"))
        assertTrue(page.contains("正在加载...."))
        val actions = File("src/main/java/btm/m/auraplayer/ui/player/PlayerActionsSheet.kt").readText(Charsets.UTF_8)
        assertTrue(actions.contains("model.canOpenMv(song)"))
    }

    @Test fun localizedStringsExistForNewSwitches() {
        val assets = File("src/main/assets/languages")
        for (lang in listOf("en", "ja")) {
            val text = File(assets, "$lang.json").readText(Charsets.UTF_8)
            assertTrue("$lang 缺少 qq_scrobble", text.contains("\"qq_scrobble\":"))
            assertTrue("$lang 缺少 qq_scrobble_summary", text.contains("\"qq_scrobble_summary\":"))
            assertTrue("$lang 缺少 qq_cloud_write_summary", text.contains("\"qq_cloud_write_summary\":"))
        }
    }
}

