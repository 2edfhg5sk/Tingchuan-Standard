// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import btm.m.auraplayer.ui.player.Cover
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.withContext

/** The first six results are just a page. Publish it promptly and continue on its live cursor. */
@Composable
internal fun rememberSodaToday(model: AuraViewModel, enabled: Boolean, retry: Int): CloudPlaylistContent? {
    if (!enabled) return null
    val raw = model.accountRadio(QS) ?: return null
    LaunchedEffect(raw, retry) {
        if (raw.songs.isEmpty()) {
            if (!raw.loading) raw.hasMore = true
            model.primeSodaToday(raw, target = 1)
        }
    }
    if (raw.songs.isEmpty()) return raw
    val current = homeFeed(model, raw) ?: return null
    LaunchedEffect(current, retry) { model.primeSodaToday(current) }
    return current
}

/** The profile comes only from this platform. Banner styling and section order follow Aura. */
@Composable
internal fun PlatformHome(model: AuraViewModel, id: String, padding: PaddingValues, immersiveTop: Dp,
    open: (String) -> Unit) = if(id==KW || id==BD) key(id) { ExtraHome(model,id,padding,open,0,immersiveTop) } else key(id) {
    val soda = id == QS
    val settings = model.settings.value
    val banner = settings.displayBanner(HomeBannerTarget.fromPage(id))
    val layout = settings.homeLayout(if (soda) HomeSectionTarget.SODA else HomeSectionTarget.KUGOU)
    val sections = layout.order.filterNot { it in layout.hidden }
    val margin = LocalAuraLayout.current.pageMargin
    val immersive = banner.style in listOf(LocalBannerStyle.IMMERSIVE, LocalBannerStyle.IMMERSIVE_GLASS) && immersiveTop > 0.dp
    val inset = if (immersive) margin else 0.dp
    val backgroundStyle = banner.styleConfig(banner.style).backgroundStyle
    val theme = if (immersive && backgroundStyle != HomeBackgroundStyle.DEFAULT) rememberHomeBannerTheme(banner.imagePath) else null
    val compact = LocalAuraLayout.current.landscape && LocalAuraLayout.current.height < 540f
    val pull = rememberImmersiveHomePullState(enabled = immersiveTop > 0.dp)
    val account = model.catalogAccount(id)
    LaunchedEffect(id) { account.resume() }
    val owner = account.profile
    val label = sourceLabel(id)
    val login = { open("catalog_login:$id") }
    val explore = { index: Int -> open("platform_explore:$id:$index") }
    val service = model.app.concept
    val recent = if (soda) platformRecent(model, id) else platformSongs(model, id, true)
    var attempt by remember { mutableIntStateOf(0) }
    val day = AccountWire.today()
    var fromSearch by remember(id,owner?.id,account.loginEpoch,day) { mutableStateOf(false) }
    var playlists by remember { mutableStateOf(emptyList<ConceptCollection>()) }
    var charts by remember { mutableStateOf(emptyList<ConceptCollection>()) }
    var daily by remember(id, owner?.id, account.loginEpoch, day, "daily_radar" in sections) { mutableStateOf(emptyList<Song>()) }
    val radio = rememberAccountRadio(model, if(soda) KG else id, !soda && ("daily_radar" in sections || "singles" in sections))?.let { homeFeed(model, it) }
    // Keep card feeds independent: a slow mode cannot hold up today's list.
    val showCards = soda && "daily_radar" in sections
    val showToday = soda && ("singles" in sections || showCards) && model.cloudEnabled && owner != null
    val rawSodaFeeds = remember(id, owner?.id, account.loginEpoch, showToday, showCards, day, attempt) {
        mutableStateMapOf<String, CloudPlaylistContent>()
    }
    val today = rememberSodaToday(model, showToday, attempt)
    LaunchedEffect(rawSodaFeeds, showToday, showCards, owner?.id, account.loginEpoch, day, attempt) {
        if (!showToday || !showCards || owner == null) return@LaunchedEffect
        val feeds = listOf("familiar" to "熟悉模式", "fresh" to "新鲜模式")
        for ((key, title) in feeds) launch {
            try {
                val page = account.sodaFeed(key, emptyList(), 1)
                ensureActive()
                if (page.status == 0 && page.songs.isNotEmpty()) {
                    account.rememberModeCover(key, page.songs)
                    rawSodaFeeds[key] = model.feedContent(PlatformPage.Feed(QS, owner.id,
                        loginEpoch = account.loginEpoch, mode = key), title, page.songs).also { it.hasMore = page.hasMore }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                AppJournal.activity("PAGE_FAILED_DETAIL", "$QS | soda_feed=$key | ${e.javaClass.simpleName}: ${diagnosticDetail(e.message)}")
                AppJournal.record(AppEvent.PAGE_FAILED, QS)
            }
        }
    }
    val sodaFeeds = rawSodaFeeds
    val personal = radio?.songs.orEmpty()
    val needTracks = if (soda) "recommend" in sections || showCards
        else "daily_radar" in sections || "singles" in sections
    val singles = key(id,attempt, needTracks, owner?.id, account.loginEpoch,day) { rememberCloudSingles(model, limit=if(soda) Int.MAX_VALUE else 72) { refresh, _ ->
        if (!needTracks) emptyList()
        else if (soda) loadSection { withContext(Dispatchers.IO) { if(refresh>0) CatalogClient.refreshSodaDirectory(); CatalogClient.sodaDirectory("") } }
        else {
            val fresh = loadSection { service.newSongs(refresh).map { it.forKugou(id) } }
            val rows=fresh.ifEmpty { loadSection { CatalogClient.search(model, id, "", 0).items.mapNotNull { it.song } } }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if(rows.isNotEmpty())fromSearch=fresh.isEmpty()
            rows
        }
    } }
    LaunchedEffect(attempt, "playlists" in sections) {
        if (!soda && "playlists" in sections) playlists = loadSection {
            conceptCollections(checkNotNull(service.discovery(ConceptShelf.CHANNELS)), ConceptShelf.CHANNELS)
        }
    }
    var chartSongs by remember("charts" in sections) { mutableStateOf(emptyList<Song>()) }
    LaunchedEffect(attempt, "charts" in sections, day) {
        if ("charts" in sections) {
            if (soda) chartSongs = loadSection { withContext(Dispatchers.IO) {
                val list = SodaLists.charts(refresh = attempt > 0)
                val hot = list.firstOrNull { it.title == "热歌榜" } ?: list.firstOrNull()
                hot?.let { SodaLists.full(it, refresh = attempt > 0).songs }.orEmpty()
            } }
            if (!soda) charts = loadSection { conceptCollections(checkNotNull(service.discovery(ConceptShelf.CHARTS)), ConceptShelf.CHARTS) }
        }
    }
    LaunchedEffect(id, attempt, owner?.id, account.loginEpoch, account.revision, day, "daily_radar" in sections) {
        if (!soda && owner != null && "daily_radar" in sections) {
            val rows=loadSection { account.dailyRecommendations() }
            ensureActive()
            if(rows.isNotEmpty())daily=rows
        }
    }
    val rowPadding = PaddingValues(horizontal = inset)
    val tracks = singles.tracks
    val saved = if (soda && (showCards || (settings.localTaste && !settings.localReorder))) platformSongs(model, QS, false) else emptyList()
    val artists = remember(tracks, soda, "recommend" in sections) {
        if (!soda || "recommend" !in sections) emptyList() else tracks.filter { it.artist.isNotBlank() }.groupBy { it.artist }
            .values.filter { it.size > 1 }.sortedByDescending { it.size }.take(12)
    }
    val modes = remember(tracks, chartSongs, recent, saved, showCards) {
        if (showCards) SodaModes.groups(tracks + chartSongs, recent, saved) else emptyMap()
    }
    val categories = remember(modes) { SodaModes.homeCategories(modes) }
    // One bounded enrichment per directory, independent of the removed singles filter.
    LaunchedEffect(singles, showCards, singles.loading, model.cloudEnabled) {
        if (!showCards || singles.loading || !model.cloudEnabled || tracks.isEmpty() ||
            categories.count { it.value.size >= 10 } >= 3 || NetworkTrafficPolicy.isMetered(model.app)
        ) return@LaunchedEffect
        val extra = SodaModes.seeds(tracks, "默认模式", emptySet()).map { seed ->
            async(Dispatchers.IO) {
                loadSection { CatalogClient.sodaExpansion(seed.uri.substringBefore('?').substringAfterLast('/')) }
            }
        }.awaitAll().flatten()
        ensureActive()
        if (extra.isNotEmpty()) {
            CatalogClient.rememberSodaTracks(extra)
            singles.tracks = SodaModes.expand(tracks, extra)
        }
    }
    val hasVisibleCollections = ("charts" in sections && charts.isNotEmpty()) || ("playlists" in sections && playlists.isNotEmpty())
    val spotlightTitle = when {
        soda -> "随心听"
        daily.isNotEmpty() -> "每日推荐"
        fromSearch -> "华语新歌"
        else -> "今日新声"
    }
    val homeScroll = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(singles, singles.loading, needTracks) {
        if (needTracks && !singles.loading) AppJournal.record(
            if (tracks.isEmpty()) AppEvent.PAGE_FAILED else AppEvent.PAGE_LOADED, id, tracks.size)
    }
    val layoutStudio0=rememberStudio()
    StudioColumn(pageContentModifier().sodaModeSwipe(soda && model.cloudEnabled) { open("soda_modes") }, state = homeScroll, contentPadding = padding, verticalArrangement = Arrangement.spacedBy(if(compact) 10.dp else 18.dp),
        overscrollEffect = pull?.overscrollEffect ?: rememberOverscrollEffect()) {
        studioList(layoutStudio0,"home.$id"){
        item("profile") {
            HomeProfileHeader(avatarUri = account.profile?.avatar.orEmpty(), displayName = owner?.name ?: label,
                    signature = when {
                        owner != null -> if(model.settings.value.cloudShowVipLevel) "$label · ${model.accountStatus(id)}" else label
                        account.saved -> account.message.ifBlank { "点按验证账号" }
                        soda -> "访客模式"
                        else -> "登录$label"
                    },
                    bannerStyle = banner.style, bannerUri = banner.imagePath, styleConfig = banner.styleConfig(),
                    immersiveTopPadding = immersiveTop, pageMargin = margin, motionPlayMode = banner.motionPlayMode,
                    pullState = pull, onClick = login)
        }
        sections.forEach { section ->
            when (section) {
                "daily_radar" -> item(section) {
                    Column(Modifier.padding(horizontal = inset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val usedCovers=mutableSetOf<String>()
                        val cards = buildList<CloudSpotlightCard> {
                            fun tracksCard(key: String, title: String, input: List<Song>, random: Boolean = false, feedOverride: CloudPlaylistContent? = null) {
                                val batch = if (key == "recent" || key == "charts") input else input.recommended(model.interests.marks)
                                if(batch.isEmpty()) return
                                val cover = batch.firstOrNull { it.artwork.isNotBlank() && usedCovers.add(it.artwork.substringBefore('?')) }?.artwork
                                    ?: batch.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty()
                                val feed = feedOverride ?: radio?.takeIf { key == "personal" }
                                val badge = when {
                                    feed != null && soda -> "汽水 · 续播"
                                    feed != null -> "酷狗 · 连续听"
                                    else -> if (random) "漫游" else if (soda) "汽水" else label
                                }
                                add(CloudSpotlightCard(key, badge, title, cover,
                                    onOpen = {
                                        if (soda && key == "charts") explore(1)
                                        else if (feed != null) model.openFeed(feed, cover)
                                        else model.openPlatformSongs(id, title, batch, cover)
                                    },
                                    onPlay = {
                                        when {
                                            feed != null -> model.playFeed(feed)
                                            soda && key == "fresh" -> model.startSodaMode(title, batch)
                                            random -> model.play(batch, shuffle = true)
                                            else -> model.playInOrder(batch)
                                        }
                                    }))
                            }
                            if(soda) {
                                tracksCard("main", spotlightTitle, tracks, random = true)
                                // The card is a shortcut into the same paged feed, not a second recommendation request.
                                if (today != null)
                                    tracksCard("today", "今日推荐", today.songs, feedOverride = today)
                                val familiar=sodaFeeds["familiar"]?.songs.orEmpty()
                                val fresh=sodaFeeds["fresh"]?.songs.orEmpty()
                                tracksCard("familiar", "熟悉模式", SodaModes.cardTracks(familiar, modes, "熟悉模式"),
                                    feedOverride = sodaFeeds["familiar"])
                                tracksCard("fresh", "新鲜模式", SodaModes.cardTracks(fresh, modes, "新鲜模式"),
                                    feedOverride = sodaFeeds["fresh"])
                                if("charts" in sections) tracksCard("charts","汽水榜单",chartSongs)
                                categories.forEach {
                                    tracksCard("genre-${it.key}",it.key,it.value.take(30))
                                }
                                if ("recent" in sections) tracksCard("recent", "接着听", recent)
                            } else {
                                tracksCard("main", spotlightTitle, daily.ifEmpty { tracks })
                                if ("singles" !in sections && personal != daily) tracksCard("personal", "私人 FM", personal)
                                if ("charts" in sections) charts.take(3).forEach { row ->
                                    add(CloudSpotlightCard("chart-${row.id}",label,row.title,row.cover,{ model.openPlatformShelf(row,id) },{
                                        model.playPlatformShelf(row,id)
                                    }))
                                }
                            }

                        }
                        StudioCarousel("spotlight",cards,{it.key},{it.title}) { card ->
                            key(card.key) { CloudSpotlightTile(card, theme, backgroundStyle == HomeBackgroundStyle.COLOR_BLUR) }
                        }
                        if (soda) {
                            // Match the first tile even with Aura's built-in gradient (no banner image).
                            val modeTheme = when {
                                theme == null -> null
                                theme.isCustom -> theme
                                else -> rememberHomeBannerTheme(cards.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty())
                            }
                            SeamlessCard(
                                Modifier.fillMaxWidth(), cornerRadius = 20.dp, insideMargin = PaddingValues(0.dp),
                                colors = homeTileColors(modeTheme?.takeIf { it.isCustom }, backgroundStyle == HomeBackgroundStyle.COLOR_BLUR)
                            ) {
                                val modeCover = (today?.songs.orEmpty().asSequence() + tracks.asSequence())
                                    .firstOrNull { it.artwork.isNotBlank() && it.artwork.substringBefore('?') !in usedCovers }
                                    ?.artwork ?: cards.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty()
                                Preference("听歌模式", if (owner != null) "熟悉、新鲜与场景 · 也可左滑进入" else "沉浸播放 · 也可左滑进入",
                                    enabled = model.cloudEnabled, startAction = { ModeArtwork("soda", modeCover) }) { open("soda_modes") }
                            }
                        }
                    }
                }
                "singles" -> item(section) {
                    Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        if (radio != null) RadioSection(model, radio, inset, homeScroll)
                        if (soda) {
                            when {
                                today != null -> RadioSection(model, today, inset, homeScroll)
                                owner == null -> Box(Modifier.padding(horizontal = inset)) {
                                    Preference("今日推荐", "登录汽水音乐后查看账号推荐", onClick = login)
                                }
                                showToday -> Box(Modifier.padding(horizontal = inset)) {
                                    Preference("正在加载今日推荐…", enabled = false) {}
                                }
                                else -> Box(Modifier.padding(horizontal = inset)) {
                                    Preference("今日推荐", "暂未获取到歌曲，点按重试") { attempt++ }
                                }
                            }
                            if (today != null) LocalEditionSection(model, listOf(QS), today.songs + chartSongs,
                                inset, reserve = tracks, recent = recent, saved = saved)
                        } else {
                            CloudSinglesSection(model, singles, source = model.singlesSource(listOf(id), singles.refresh, reserve = singles.reserve), personalize = false, horizontalPadding = inset,
                                accentOverride = theme?.takeIf { it.isCustom }?.accent,
                                sectionTitle = if (fromSearch) "华语新歌 · 搜索结果" else "新歌速递")
                            if (tracks.isNotEmpty() || !singles.loading) LocalEditionSection(model, listOf(id), tracks + daily + personal,
                                inset, reserve = singles.reserve, recent = recent)
                        }
                    }
                }
                "playlists", "charts" -> {
                    val ranks = section == "charts"
                    val rows = if (ranks) charts else playlists
                    if (soda && ranks && chartSongs.isNotEmpty()) item(section) {
                        Column(Modifier.padding(horizontal = inset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            HomeSectionHeader("汽水榜单", arrow = true) { explore(1) }
                            PopularSongStrip(chartSongs, model, subtitle = { it.artist }) { model.playInOrder(chartSongs,it) }
                        }
                    } else if (!soda) item(section) {
                        val preview = remember(rows) { rows.distinctBy { it.id }.take(12) }
                        HomeShelfStrip(if (ranks) "排行榜" else "精选频道",
                            preview.map { CatalogShelf(it.id, it.title, it.cover) }, inset,
                            { explore(if (ranks) 2 else 1) },
                            { selected -> preview.firstOrNull { it.id == selected.id }?.let { model.openPlatformShelf(it,id) } })
                    }
                }
                "recent" -> if (recent.isNotEmpty()) item(section) {
                    Column(Modifier.padding(horizontal = inset)) {
                        HomeSectionHeader("最近播放", arrow = true) { open("catalog_recent:$id") }
                        PopularSongStrip(recent.take(9), model, subtitle = { it.artist }) { model.playInOrder(recent,it) }
                    }
                }
                "recommend" -> if (soda && artists.isNotEmpty()) item(section) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.padding(horizontal = inset)) { HomeSectionHeader("歌手发现") }
                        StudioCarousel("artists",artists,{it.first().artist},{it.first().artist},rowPadding,16) { songs ->
                            val name = songs.first().artist
                            Column(Modifier.width(88.dp).clip(RoundedCornerShape(16.dp)).clickable { model.openPlatformSongs(id, name, songs) },
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Cover(songs.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty(), Modifier.size(76.dp), 38.dp)
                                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MiuixTheme.textStyles.body2)
                            }
                        }
                    }
                }
            }
        }
        if (sections.isEmpty()) item("edit") {
            Box(Modifier.padding(horizontal = inset)) { Preference("自定义首页", "所有栏目已隐藏") { open("home_order:$id") } }
        }
        if (sections.isNotEmpty() && !(soda && ("daily_radar" in sections || "singles" in sections)) && !needTracks && ("recent" !in sections || recent.isEmpty()) && !hasVisibleCollections) item("fallback") {
            Box(Modifier.padding(horizontal = inset)) {
                Preference("暂无可显示的内容", "调整首页栏目") { open("home_order:$id") }
            }
        }
        if (needTracks && !singles.loading && tracks.isEmpty()) item("retry") {
            Box(Modifier.padding(horizontal = inset)) { Preference("重新加载", "暂未获取到歌曲") { attempt++ } }
        }
        }
    }
}

@Composable
internal fun CatalogLink(title: String, modifier: Modifier, onClick: () -> Unit) {
    SeamlessCard(modifier, cornerRadius = 18.dp, insideMargin = PaddingValues(0.dp), onClick = onClick) {
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(title, style = MiuixTheme.textStyles.body2, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
