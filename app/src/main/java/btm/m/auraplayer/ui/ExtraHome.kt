// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged

private val channels = listOf("华语流行","粤语","民谣","古典","电子","摇滚","轻音乐","爵士","国风","说唱","影视原声","R&B").map { CatalogShelf(it,it,"") }

internal suspend fun extraDiscovery(model:AuraViewModel,id:String,round:Int):List<Song> = withContext(Dispatchers.IO) {
    val day = System.currentTimeMillis()/86400000L
    val shelves = if(id==BD) BodianClient.charts(model.app) else KuwoClient.charts
    val tracks = loadSection {
        val shelf = shelves.takeIf { it.isNotEmpty() }?.let { it[((day+round)%it.size).toInt()] } ?: return@loadSection emptyList()
        if(id==KW) KuwoClient.chartTracks(shelf.id,0,72).items else BodianClient.chartTracks(model.app,shelf.id,0,72).items
    }
    tracks.ifEmpty { CatalogClient.query(model.app,id,"热门",0).items }
}

@Composable internal fun ExtraHome(model:AuraViewModel,id:String,padding:PaddingValues,open:(String)->Unit,initial:Int,immersiveTop:Dp=0.dp) {
    if(!model.cloudEnabled) { Box(Modifier.padding(padding)){ EmptyState("云端功能已关闭") }; return }
    val account = model.catalogAccount(id)
    val bodian = id==BD
    val slots = remember(id) { RecommendationSlot.forPlatform(id) }
    val slot = slots.firstOrNull { it.tab == initial }
    LaunchedEffect(id) { account.resume() }
    if (slot != null) {
        PlaylistLinkPage(model, slot, padding, open)
        return
    }
    if (id == KW && initial == 1) {
        KuwoChannels(model, padding)
        return
    }
    val title = if(bodian) "歌单广场" else "分类频道"
    val label = sourceLabel(id)
    var retry by remember { mutableIntStateOf(0) }
    var charts by remember { mutableStateOf(if(bodian) emptyList() else KuwoClient.charts) }
    var lists by remember { mutableStateOf(if(bodian) emptyList() else channels) }
    var busy by remember { mutableStateOf(bodian) }
    var more by remember { mutableStateOf(false) }
    var offset by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(id,retry,offset) {
        if(!bodian) return@LaunchedEffect
        busy=true; failed=false
        try {
            if(initial==2) charts=loadSection { withContext(Dispatchers.IO){ BodianClient.charts(model.app) } }
            else if(initial==0 && offset==0) launch { charts=loadSection { withContext(Dispatchers.IO){ BodianClient.charts(model.app) } } }
            if(initial!=2) {
                val rows=loadSection { withContext(Dispatchers.IO){ BodianClient.plaza(model.app,offset) } }
                val merged=(lists+rows).distinctBy { it.id }
                more=rows.size>=CatalogClient.SIZE && merged.size>lists.size
                failed=rows.isEmpty()
                lists=merged
            }
        } finally { busy=false }
    }
    if(initial!=0) {
        val ranks=initial==2
        val rows=if(ranks) charts else lists
        LazyColumn(pageContentModifier(),contentPadding=padding) {
            item { HomeSectionHeader(if(ranks) "排行榜" else title) }
            items(rows,key={it.id}) { row ->
                Preference(row.title,row.count?.let { "$it 首" }.orEmpty(),startAction={
                    if(row.cover.isNotBlank()) Artwork(row.cover,Modifier.padding(end=12.dp).size(48.dp),cornerRadius=12.dp)
                }) { model.openDiscovery(id,row,ranks) }
            }
            if(busy || rows.isEmpty() || failed || more) item {
                CloudPagingFooter(busy,!busy && (failed || rows.isEmpty())) {
                    if(failed || rows.isEmpty()) retry++ else if(more) offset+=CatalogClient.SIZE
                }
            }
        }
        return
    }
    val settings=model.settings.value
    val target = if (bodian) HomeSectionTarget.BODIAN else HomeSectionTarget.KUWO
    val layout = settings.homeLayout(target)
    val visible = layout.order.filterNot { it in layout.hidden }
    val banner=settings.displayBanner(if(bodian) HomeBannerTarget.NETEASE else HomeBannerTarget.QQ)
    val bg = banner.styleConfig(banner.style).backgroundStyle
    val theme = if (immersiveTop > 0.dp && bg != HomeBackgroundStyle.DEFAULT) rememberHomeBannerTheme(banner.imagePath) else null
    @Composable fun Tile(card: CloudSpotlightCard) {
        CloudSpotlightTile(card, theme, bg == HomeBackgroundStyle.COLOR_BLUR)
    }
    val margin=LocalAuraLayout.current.pageMargin
    val inset=if(immersiveTop>0.dp) margin else 0.dp
    val pull=rememberImmersiveHomePullState(enabled=immersiveTop>0.dp)
    val recent=platformSongs(model,id,true)
    val singles=rememberCloudSingles(model,limit=72) { refresh,_ -> loadSection { extraDiscovery(model,id,refresh) } }
    val owner = account.profile?.id
    val links = remember(id, owner, account.revision, account.linkRevision) {
        slots.associateWith { account.linkedPlaylist(it) }
    }
    var editorials by remember(id) { mutableStateOf(emptyList<CatalogShelf>()) }
    LaunchedEffect(id) {
        if (!bodian) editorials = loadSection { withContext(Dispatchers.IO) { KuwoClient.editorialLists() } }
    }
    val feedKey = listOf(id, owner, account.loginEpoch, AccountWire.today())
    val modules = remember(feedKey) { mutableStateMapOf<BodianStation, BodianModule>() }
    var stations by remember(feedKey) { mutableStateOf(emptyList<BodianStation>()) }
    var themes by remember(feedKey) { mutableStateOf(emptyList<BodianGroup>()) }
    var groups by remember(feedKey) { mutableStateOf(emptyList<BodianGroup>()) }
    val details = remember(feedKey) { mutableStateMapOf<BodianGroup, List<Song>>() }
    var reload by remember(feedKey) { mutableIntStateOf(0) }
    var fetching by remember(feedKey) { mutableStateOf(false) }
    val stream = rememberAccountRadio(model, id, "suggestions" in visible)?.let { homeFeed(model, it) }
    var kwDaily by remember(feedKey) { mutableStateOf(emptyList<Song>()) }
    val kwGuess = if (bodian) emptyList() else stream?.songs.orEmpty()
    LaunchedEffect(feedKey, reload) {
        if (!bodian || owner == null) return@LaunchedEffect
        fetching = true
        try {
            suspend fun fill(cards: List<BodianGroup>) {
                for (pair in cards.chunked(2)) coroutineScope {
                    pair.forEach { group -> launch {
                        val songs = loadSection {
                            if (group.daily) account.dailyRecommendations(group) else account.groupSongs(group)
                        }
                        if (songs.isNotEmpty()) details[group] = songs
                    } }
                }
            }
            coroutineScope {
                val directory = loadSection { account.bodianHome() }
                stations = directory.ifEmpty { listOf(3, 10) }.mapNotNull { id ->
                    BodianStation.entries.firstOrNull { it.module == id }
                }
                for (station in stations) launch {
                    val block = loadSection { listOfNotNull(account.bodianModule(station)) }.firstOrNull()
                    if (block != null && block.title != "潮趣日推") modules[station] = block
                }
                val thematic = async {
                    if (directory.isEmpty() || 12 in directory) loadSection { account.bodianGroups(12) } else emptyList()
                }
                groups = loadSection { account.bodianGroups() }.sortedByDescending { it.daily }.take(4)
                fill(groups)
                themes = thematic.await().filterNot { t -> groups.any { it.title == t.title } }.distinctBy { it.title }.take(4)
                fill(themes)
                details.keys.retainAll((groups + themes).toSet())
            }
        } finally { fetching = false }
    }
    LaunchedEffect(feedKey, reload) {
        if (bodian || id != KW || owner == null) return@LaunchedEffect
        val list = loadSection { withContext(Dispatchers.IO) { account.kuwoDaily() } }
        if (list.isNotEmpty()) kwDaily = list
    }
    val rolling = mutableMapOf<Int, CloudPlaylistContent>().apply {
        if (!owner.isNullOrBlank()) {
            for (group in groups + themes) {
                val seed = details[group] ?: continue
                if (group.daily) continue
                put(group.slot, key(group.slot) { remember(feedKey, group, seed) {
                    model.feedContent(PlatformPage.Feed(BD, owner, group), group.title, seed)
                } })
            }
            for (station in stations) {
                val block = modules[station] ?: continue
                put(-station.module, key(station) { remember(feedKey, block) {
                    model.feedContent(PlatformPage.Feed(BD, owner, station = station), block.title, block.songs)
                } })
            }
        }
    }
    val dailyReady = groups.any { it.daily && it in details }
    val batch=singles.tracks
    val explore={ n:Int -> open("platform_explore:$id:$n") }
    val homeScroll = androidx.compose.foundation.lazy.rememberLazyListState()
    val layoutStudio1=rememberStudio()
    StudioColumn(pageContentModifier(), state = homeScroll, contentPadding=padding, verticalArrangement=Arrangement.spacedBy(18.dp),
        overscrollEffect=pull?.overscrollEffect ?: rememberOverscrollEffect()) {
        studioList(layoutStudio1,"home.$id"){
        item("profile") {
            HomeProfileHeader(account.profile?.avatar.orEmpty(),account.profile?.name ?: label,
                if(account.profile==null) "登录$label" else if(model.settings.value.cloudShowVipLevel) "$label · ${model.accountStatus(id)}" else label,banner.style,banner.imagePath,banner.styleConfig(),
                immersiveTop,margin,banner.motionPlayMode,pull) { open(if(account.profile==null) "catalog_login:$id" else "catalog_cloud:$id") }
        }
        for (section in visible) {
            when (section) {
                "spotlight" -> {
                    item("spotlight") {
                        Column(Modifier.padding(horizontal=inset),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                            val tiles=buildList<CloudSpotlightCard> {
                                if (kwDaily.isNotEmpty()) run {
                                    add(CloudSpotlightCard("kw-daily","酷我","每日推荐",
                                        kwDaily.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty(),
                                        { model.openPlatformSongs(KW, "每日推荐", kwDaily) }, { model.playInOrder(kwDaily, 0) }))
                                }
                                groups.forEach { group ->
                                    val songs = details[group] ?: return@forEach
                                    run {
                                        val feed = rolling[group.slot]
                                        add(CloudSpotlightCard("personal:${group.index}", if (feed == null) "波点" else "波点 · 续播", group.title,
                                            songs.firstOrNull { it.artwork.isNotBlank() }?.artwork ?: group.cover,
                                            { if (feed != null) model.openFeed(feed) else model.openPlatformSongs(id, group.title, songs) },
                                            { if (feed != null) model.playFeed(feed) else model.playInOrder(songs, 0) }))
                                    }
                                }
                                themes.filter { it.slot in rolling }.distinctBy { it.slot }.forEach { group ->
                                    run {
                                        val feed = rolling.getValue(group.slot)
                                        add(CloudSpotlightCard("theme:${group.slot}", "你的主题歌单", group.title,
                                            feed.songs.firstOrNull { it.artwork.isNotBlank() }?.artwork ?: group.cover,
                                            { model.openFeed(feed) }, { model.playFeed(feed) }))
                                    }
                                }
                                stations.forEach { station ->
                                    val block = modules[station] ?: return@forEach
                                    run {
                                        val songs = block.songs
                                        val feed = rolling[-station.module]
                                        add(CloudSpotlightCard("module:${station.module}", "波点 · 续播", block.title,
                                            songs.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty(),
                                            { feed?.let(model::openFeed) }, { if (feed != null) model.playFeed(feed) }))
                                    }
                                }
                                if (!bodian) editorials.take(2).forEach { row ->
                                    add(CloudSpotlightCard("web:"+row.id, "酷我歌单", row.title, row.cover,
                                        { model.openDiscovery(KW, row, false) }, { model.playDiscovery(KW, row) }))
                                }
                                if(batch.isNotEmpty() && owner == null) run {
                                    val heading = "曲库精选"
                                    add(CloudSpotlightCard("selection","榜单选曲",heading,batch.first().artwork,
                                        {model.openPlatformSongs(id,heading,batch)},{model.playInOrder(batch,0)}))
                                }
                                charts.take(4).forEach { row ->
                                    add(CloudSpotlightCard("rank:"+row.id,label,row.title.removePrefix("酷我").replace("短视频热歌榜","短视频榜").let { if(it.length>4) it.replace("热歌榜","榜") else it },row.cover,
                                        {model.openDiscovery(id,row,true)},{model.playDiscovery(id,row)}))
                                }
                            }
                            StudioCarousel("spotlight",tiles,{it.key},{it.title}) { Tile(it) }
                            if (bodian && owner != null && !fetching && !dailyReady) {
                                Preference("潮趣日推暂未返回", "点击重试，不使用榜单替代") { reload++ }
                            }
                            val remaining = if (id == KW && owner == null) emptyList() else slots.filter {
                                if (it == RecommendationSlot.KUWO_DAILY) kwDaily.isEmpty() else owner == null && kwGuess.isEmpty()
                            }
                            if (remaining.isNotEmpty()) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                                remaining.forEach { feed ->
                                    val linked = links[feed]
                                    val hint = if (linked == null) "关联歌单" else "云端歌单"
                                    CatalogLink("${feed.title} · $hint", Modifier.weight(1f)) {
                                        if (linked == null || owner == null) explore(feed.tab)
                                        else model.openPlatformPlaylist(id, owner, linked, linked.cover)
                                    }
                                }
                            }
                        }
                    }
                }
                "suggestions" -> {
                    if (stream != null) item("suggestions") { RadioSection(model, stream, inset, homeScroll) }
                }
                "kuwo-playlists" -> {
                    if (editorials.size > 2) item("kuwo-playlists") {
                        Column(Modifier.padding(horizontal = inset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            HomeSectionHeader("酷我推荐歌单")
                            StudioCarousel("editorial",editorials.drop(2),{it.id.toString()},{it.title}) { row ->
                                CloudFeatureCard(row.title, row.cover, Modifier.width(142.dp)) { model.openDiscovery(KW, row, false) }
                            }
                        }
                    }
                }
                "local-edition" -> {
                    if (settings.localTaste && !fetching && !singles.loading) item("local-edition") {
                        val shown = batch + kwDaily + stream?.songs.orEmpty() + details.filterKeys { it.daily }.values.flatten() + rolling.values.flatMap { it.songs }
                        LocalEditionSection(model, listOf(id), shown, inset, reserve = singles.reserve, recent = recent)
                    }
                }
                "singles" -> {
                    item("singles") { CloudSinglesSection(model, singles, horizontalPadding = inset, accentOverride = theme?.takeIf { it.isCustom }?.accent, personalize = false, sectionTitle = "曲库精选") }
                }
                "channels" -> {
                    item("channels") {
                        HomeShelfStrip(title, lists, inset, { explore(1) }, { model.openDiscovery(id, it, false) })
                    }
                }
                "charts" -> {
                    item("charts") {
                        HomeShelfStrip("排行榜", charts, inset, { explore(2) }, { model.openDiscovery(id, it, true) })
                    }
                }
                "recent" -> {
                    if (!bodian && recent.isNotEmpty()) item("recent") { ContinueListening(model, recent) { open("catalog_recent:$id") } }
                }
            }
        }
        if (visible.none { section ->
                when (section) {
                    "suggestions" -> stream != null
                    "kuwo-playlists" -> editorials.size > 2
                    "recent" -> recent.isNotEmpty()
                    "local-edition" -> false
                    else -> true
                }
            }) item("restore-sections") {
            Box(Modifier.padding(horizontal = inset)) {
                Preference("自定义首页", if (visible.isEmpty()) "所有栏目已隐藏" else "按账号和可用内容显示栏目") { open("home_order:$id") }
            }
        }
        }
    }
}

/** No extra request on the main screen. Keep genres usable even if the hot feed fails. */
@Composable
private fun KuwoChannels(model: AuraViewModel, padding: PaddingValues) {
    var rows by remember { mutableStateOf(emptyList<CatalogShelf>()) }
    var page by remember { mutableIntStateOf(0) }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var more by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(page, retry) {
        loading = true
        failed = false
        val batch = loadSection { withContext(Dispatchers.IO) { listOf(KuwoClient.hotShelves(page)) } }.singleOrNull()
        if (batch == null || (page == 0 && batch.items.isEmpty())) {
            failed = true
        } else {
            val next = (rows + batch.items).distinctBy { it.id }
            more = batch.hasMore && next.size > rows.size
            rows = next
        }
        loading = false
    }
    LazyColumn(pageContentModifier(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { HomeSectionHeader("分类频道") }
        items(channels.chunked(4), key = { "channel:${it.first().id}" }) { line ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                line.forEach { row -> CatalogLink(row.title, Modifier.weight(1f)) { model.openDiscovery(KW, row, false) } }
            }
        }
        item { HomeSectionHeader("热门歌单") }
        items(rows, key = { "hot:${it.id}" }) { row ->
            Preference(row.title, row.count?.let { "$it 首" }.orEmpty(), startAction = {
                if (row.cover.isNotBlank()) Artwork(row.cover, Modifier.padding(end = 12.dp).size(48.dp), cornerRadius = 12.dp)
            }) { model.openDiscovery(KW, row, false) }
        }
        if (more || failed) item("load-hot") {
            CloudPagingFooter(loading, failed) {
                if (!loading) {
                    loading = true
                    if (failed) retry++ else page++
                }
            }
        }
    }
}

@Composable
private fun PlaylistLinkPage(model: AuraViewModel, slot: RecommendationSlot, padding: PaddingValues, open: (String) -> Unit) {
    val account = model.catalogAccount(slot.provider)
    val label = sourceLabel(slot.provider)
    val me = account.profile
    val linked = remember(slot, me, account.revision, account.linkRevision) { account.linkedPlaylist(slot) }
    val lists = remember(me, slot) {
        me?.lists.orEmpty().filterNot { it.liked }.distinctBy { it.key }.sortedByDescending { it.name == slot.title }
    }
    LazyColumn(pageContentModifier(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Group(slot.title) {
                Preference("从云端歌单同步", "暂不支持直接读取客户端推荐。请在${label}中把想听的推荐保存到歌单，再在这里关联。按云端顺序读取，不自动换日，也不会修改原歌单。", false) {}
                if (!account.saved) Preference("登录$label", "使用与官方客户端相同的账号") { open("catalog_login:${slot.provider}") }
                else Preference(if (account.busy) "同步中…" else "刷新云端歌单", if (me == null) account.message else "${lists.size} 个可关联歌单", !account.busy) { account.refresh() }
                if (me != null && linked != null) {
                    Preference("打开 · ${linked.name}", "已关联 · 按云端顺序播放") {
                        model.openPlatformPlaylist(slot.provider, me.id, linked, linked.cover)
                    }
                    Preference("取消关联", "仅移除本机快捷方式", !account.busy) { account.linkPlaylist(slot, me.id, null) }
                }
            }
        }
        if (me != null && !account.busy && lists.isEmpty()) item { EmptyState("暂无可关联的歌单，请保存后刷新") }
        if (me != null && lists.isNotEmpty()) {
            item { HomeSectionHeader(if (linked == null) "选择歌单" else "更换歌单") }
            items(lists, key = { it.key }) { row ->
                Preference(row.name, if (row == linked) "已关联" else row.count?.let { "$it 首" } ?: "关联此歌单",
                    !account.busy && linked != row, startAction = {
                        if (row.cover.isNotBlank()) Artwork(row.cover, Modifier.padding(end = 12.dp).size(48.dp), cornerRadius = 12.dp)
                    }) { account.linkPlaylist(slot, me.id, row) }
            }
        }
    }
}

@Composable
internal fun rememberAccountRadio(model: AuraViewModel, id: String, enabled: Boolean): CloudPlaylistContent? {
    val account = model.catalogAccount(id)
    val radio = remember(model, id, enabled, account.profile?.id, account.loginEpoch, AccountWire.today()) {
        if (enabled) model.accountRadio(id) else null
    }
    LaunchedEffect(radio) {
        if (radio != null && radio.songs.isEmpty() && !radio.loading) {
            radio.hasMore = true
            model.loadMoreCloudSongsFor(radio)
        }
    }
    return radio
}

/** A live feed shares one append-only snapshot across the strip, detail and playing queue. */
/** 首页竖向滑到末尾（最后 2 个可见项）时触发一次续拉；仅 false→true 边沿触发，避免追加后原地循环。 */
@Composable
internal fun AutoLoadOnPageEnd(state: LazyListState, key: Any?, enabled: Boolean, onLoadMore: () -> Unit) {
    val current by rememberUpdatedState(onLoadMore)
    val active by rememberUpdatedState(enabled)
    LaunchedEffect(state, key) {
        snapshotFlow {
            val info = state.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 2
        }.distinctUntilChanged().collect { atEnd -> if (atEnd && active) current() }
    }
}

@Composable
internal fun RadioSection(model: AuraViewModel, content: CloudPlaylistContent, inset: Dp, pageState: LazyListState? = null) {
    val songs = content.songs
    // A five-song first batch fits exactly one column: there is no scroll gesture to trigger more.
    val layout = LocalAuraLayout.current
    val available = layout.width - 2 * layout.pageMargin.value
    LaunchedEffect(content, songs.size, content.loading, available) {
        if (needsRadioBuffer(available, songs.size, content.offset) && !content.loading && !content.failed && content.hasMore)
            model.loadMoreCloudSongsFor(content)
    }
    val more = {
        if (!content.loading) {
            content.hasMore = true
            model.loadMoreCloudSongsFor(content)
        }
    }
    // 页面竖向滑到底部也自动续拉（无需手动点击）。
    if (pageState != null) AutoLoadOnPageEnd(pageState, content, content.hasMore && !content.loading && !content.failed, more)
    // 播放/切到该栏歌曲时自动拉取下一批（同一首只触发一次；忽略首次组合/返回首页的静态值）。
    var lastRadioPlay by remember(content) { mutableStateOf<String?>(null) }
    val radioKeys = remember(songs) { songs.mapTo(HashSet()) { it.key } }
    val triggeredRadioKeys = remember(content) { linkedSetOf<String>() }
    LaunchedEffect(content, radioKeys) {
        snapshotFlow { model.current?.key }.collect { currentKey ->
            if (lastRadioPlay != currentKey) {
                val previous = lastRadioPlay
                lastRadioPlay = currentKey
                if (currentKey == null || previous == null) return@collect
                if (currentKey !in radioKeys) return@collect
                if (!triggeredRadioKeys.add(currentKey)) return@collect
                while (triggeredRadioKeys.size > 256) triggeredRadioKeys.remove(triggeredRadioKeys.first())
                if (content.hasMore && !content.loading && !content.failed) more()
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.padding(horizontal = inset)) {
            HomeSectionHeader(content.playlist.name, arrow = songs.isNotEmpty()) {
                if (songs.isNotEmpty()) model.openFeed(content) else more()
            }
        }
        if (songs.isNotEmpty()) {
            PopularSongStrip(songs, model, margin = inset, subtitle = { it.artist },
                onNearEnd = if (content.hasMore && !content.failed) more else null) { index ->
                if (songs.getOrNull(index)?.key == content.songs.getOrNull(index)?.key) model.playFeed(content, index)
            }
        }
        if (content.failed || !content.hasMore || songs.isEmpty()) Box(Modifier.padding(horizontal = inset)) {
            Preference(when {
                content.loading -> "正在加载…"
                content.failed -> "推荐加载失败，点击重试"
                else -> "暂时没有新歌，点击再试"
            }, enabled = !content.loading, onClick = more)
        }
    }
}
