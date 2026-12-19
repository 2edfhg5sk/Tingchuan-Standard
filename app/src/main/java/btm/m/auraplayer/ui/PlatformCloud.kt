// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import kotlinx.coroutines.ensureActive
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.sync.withPermit
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.BookmarkSelected
import top.yukonga.miuix.kmp.icon.symbol.Music1
import top.yukonga.miuix.kmp.icon.symbol.Notes
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.toImageVector

@Composable
internal fun platformSongs(model: AuraViewModel, id: String, recent: Boolean): List<Song> =
    remember(id, recent, model.history.revision, model.cloudEnabled,
        if (id == KG) model.kugouLikedSongs else emptyList(),
        if (id == PROVIDER_QQ) model.qqLikedSongs else emptyList(),
        if (id == PROVIDER_QQ) model.qqMutedLikes else emptySet(),
        if (id == PROVIDER_QQ) model.qqAccount?.userId else null) {
        val keys = if (recent) model.history.catalogHistory(id) else model.history.favorites()
        val rows=model.savedWorkshopSongs(keys.filter { validRecentKey(id,it) }).filter { MixRank.source(it)==id }
        if(recent) rows else {
            val merged = when (id) {
                KG -> (rows + model.effectiveKugouLiked()).distinctBy { it.key }
                PROVIDER_QQ -> (rows + model.effectiveQqLiked()).distinctBy { it.key }
                else -> rows
            }
            merged.sortedByDescending(model.history::savedAt)
        }
    }

@Composable internal fun PlaylistScope(scope: TrackScope, enabled: Boolean = true, theme: HomeBannerTheme? = null, change: (TrackScope) -> Unit) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
        // Inline tabs are part of the layer recorded for the toolbar, not a separate overlay.
        CompositionLocalProvider(LocalToolbarBackdrop provides null) {
            SoftGlassHeaderTabs(listOf("合并", "仅本机", "仅云端"), scope.ordinal, playlistTheme = theme) {
                if (enabled) change(TrackScope.entries[it])
            }
        }
    }
}

@Composable
internal fun PlatformLocalSongs(model: AuraViewModel, id: String, padding: PaddingValues, recent: Boolean) {
    val songs = if((id==QS || id==KW) && recent) platformRecent(model, id) else if(id=="netease" && recent) neteaseTimeline(model) else if (!recent) remember(id, model.history.revision) { model.localLikes(id) } else platformSongs(model, id, true)
    val title = if(recent) "最近播放" else "我的喜欢"
    CollectionPage(model=model, padding=padding, cloud=null,
        collection=MusicCollection("timeline:$id:$recent",title,sourceLabel(id),songs,pickerCover("",songs)),
        extraActions = {
            if(id=="netease" && recent && model.account!=null) Group("网易云音乐") {
                Preference("账号播放记录","查看网易云返回的完整记录") { model.openCloudRecent() }
            }
        })
}

@Composable
internal fun PlatformCloud(model: AuraViewModel, id: String, padding: PaddingValues, open: ((String) -> Unit)?,
    returnToCatalog: (() -> Unit)? = null) = key(id) {
    val account = model.catalogAccount(id)
    val me = account.profile
    val pins = remember(model.history.revision) { model.history.pins() }
    val soda = id == QS
    val tabs = remember(id, me?.lists, me?.id, model.history.revision) {
        catalogLibraryTabs(id, me?.lists.orEmpty().filterNot { model.history.playlistHidden(model.playlistRef(id, it.key)) })
    }
    val saved = remember(id, model.history.revision, model.cloudEnabled) { model.localLikes(id) }
    val recent = if (soda || id == KW) platformRecent(model, id) else platformSongs(model, id, true)
    var rankCover by remember(id) { mutableStateOf(if(id==KW) KuwoClient.charts.first().cover else "") }
    // 汽水登录态「今日推荐」：由账号推送队列（feed/song-tab）生成，匿名或未登录时为空。
    var sodaToday by remember(id, me?.id, account.revision, account.loginEpoch) { mutableStateOf<CloudPlaylistContent?>(null) }
    LaunchedEffect(id, me?.id, account.revision, account.loginEpoch, model.cloudEnabled) {
        if (id != QS || me == null || !model.cloudEnabled) { sodaToday = null; return@LaunchedEffect }
        val epoch = account.loginEpoch
        val page = runCatching { account.sodaFeed("", emptyList(), 1) }.getOrNull()
        if (page != null && page.status == 0 && page.songs.isNotEmpty() &&
            account.loginEpoch == epoch && account.profile?.id == me.id && model.cloudEnabled) {
            sodaToday = model.feedContent(PlatformPage.Feed(QS, me.id, loginEpoch = epoch), "今日推荐", page.songs)
                .also { it.hasMore = page.hasMore }
        }
    }
    val cloudScope = rememberCoroutineScope()
    val station = rememberAccountRadio(model, id, open != null && model.cloudEnabled && (id == BD || id == KG))
    var dailySongs by remember(id, me?.id, account.revision) { mutableStateOf(emptyList<Song>()) }
    var kwGuess by remember(id, me?.id, account.revision) { mutableStateOf(emptyList<Song>()) }
    LaunchedEffect(id, me?.id, account.revision, model.cloudEnabled) {
        if (id == QS || me == null || !model.cloudEnabled || open == null) { dailySongs = emptyList(); kwGuess = emptyList(); return@LaunchedEffect }
        dailySongs = loadSection { if (id == KW) account.kuwoDaily() else account.dailyRecommendations() }
        if (id != KW) return@LaunchedEffect
        kwGuess = runCatching { account.kuwoGuessLike(0, 30) }.getOrNull()?.items.orEmpty()
    }
    var sodaScenes by remember(id, me?.id, account.revision) { mutableStateOf(emptyList<SodaScene>()) }
    var sodaCollections by remember(id, me?.id, account.revision) { mutableStateOf(emptyList<SodaCollection>()) }
    LaunchedEffect(id, me?.id, account.revision, model.cloudEnabled) {
        if (id != QS || me == null || !model.cloudEnabled) { sodaScenes = emptyList(); sodaCollections = emptyList(); return@LaunchedEffect }
        sodaScenes = runCatching { account.sodaScenes() }.getOrDefault(emptyList())
        sodaCollections = loadSection { account.sodaCollections() }.distinctBy { it.type to it.id }
            .filterNot { row -> row.type != "album" && me.lists.orEmpty().any { it.id == row.id } }
    }
    var channelCover by remember(id) { mutableStateOf("") }
    LaunchedEffect(id,model.cloudEnabled,open!=null) {
        if(model.cloudEnabled && open!=null) when(id) {
            KW -> channelCover=loadSection { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                KuwoClient.search(model.app,"华语流行",0).items
            } }.firstOrNull()?.artwork.orEmpty()
            BD -> {
                rankCover=loadSection { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){ BodianClient.charts(model.app) } }.firstOrNull()?.cover.orEmpty()
                channelCover=loadSection { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){ BodianClient.plaza(model.app,0) } }.firstOrNull()?.cover.orEmpty()
            }
        }
    }
    val coverSlots=remember { kotlinx.coroutines.sync.Semaphore(2) }
    val covers=remember(id,me?.id,account.revision) { mutableStateMapOf<String,String>() }
    LaunchedEffect(me, account.revision, model.cloudEnabled) {
        if(!model.cloudEnabled || me==null) return@LaunchedEffect
        val rows = tabs.flatMap { it.second }.distinctBy { it.key }
        val keys = rows.mapTo(hashSetOf()) { it.key }
        covers.keys.toList().filterNot { it in keys }.forEach { covers.remove(it) }
        rows.filter { it.count == 0 || (!it.liked && it.cover.isNotBlank()) || covers[it.key].isNullOrBlank() }
            .forEach { covers.remove(it.key) }
        for (row in rows.filter { it.count != 0 && (it.liked || it.cover.isBlank()) && (id!=KW || it.liked) }.sortedByDescending { it.liked }.take(4)) {
            val page = loadSection { listOf(account.tracks(row,0)) }.firstOrNull() ?: continue
            if (account.profile?.id != me.id) return@LaunchedEffect
            if (row.liked) model.playlistRef(id,row.key)?.let { ref ->
                if (!page.hasMore || model.shelf(ref,row.count,row.cover).partial) {
                    model.rememberSize(ref,PlaylistSize(page.total ?: row.count,page.items.size,!page.hasMore,row.count))
                    model.recordLikes(ref,page.items,!page.hasMore)
                }
            }
            val first=page.items.firstOrNull { it.artwork.isNotBlank() }
            if(first!=null && account.profile?.id==me.id) covers[row.key]=first.artwork
        }
    }
    val label = sourceLabel(id)
    fun openList(row: AccountList) {
        val owner = me?.id ?: return
        model.openPlatformPlaylist(id, owner, row, covers[row.key]?.takeIf { it.isNotBlank() } ?: row.cover)
    }
    val login = { open?.invoke("catalog_login:$id"); Unit }
    val summary = when {
        !account.saved && soda -> "访客模式 · 公开曲库"
        !account.saved -> "登录$label · 同步账号歌单"
        account.busy -> "正在同步…"
        me == null -> account.message.ifBlank { "授权待验证" }
        else -> account.message.ifBlank { "管理账号与连接" }
    }
    val cloudScroll = androidx.compose.foundation.lazy.rememberLazyListState()
    BackHandler(returnToCatalog != null && model.activeCollectionId == 0L) { returnToCatalog?.invoke() }
    if (!model.cloudEnabled) Box(Modifier.padding(padding)) { EmptyState("云端功能已关闭") }
    else PullToRefresh(
        isRefreshing = account.busy,
        onRefresh = { if (account.saved && !account.busy) account.refresh() },
        modifier = Modifier.fillMaxSize(), pullToRefreshState = rememberPullToRefreshState(),
        contentPadding = padding, topAppBarScrollBehavior = LocalPageScroll.current,
        color = MiuixTheme.colorScheme.primary,
        refreshTexts = listOf("下拉刷新", "松开刷新", "正在刷新…", "刷新完成"),
    ) {
      val layoutStudio0=rememberStudio()
      StudioColumn(pageContentModifier(), state = cloudScroll, contentPadding = padding, verticalArrangement = Arrangement.spacedBy(14.dp)) {
          studioList(layoutStudio0,"cloud.$id"){
        if (returnToCatalog != null) item { Preference("返回曲库", onClick = returnToCatalog) }
        item {
            CloudAccountHeaderCard(me?.avatar.orEmpty(), me?.name ?: label, summary,
                model.platformVip(id) ?: CloudVipInfo(),
                model.settings.value.cloudShowVipLevel, onClick = login)
        }
        if (open == null) item { Group("账号与同步") { CatalogAccountRows(model, id) } }
        if (open != null) {
            item("shortcuts") {
                val recentCard = CloudQuickCardData("recent", "最近播放", recent.size,
                    recent.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty(),
                    MiuixIcons.Symbol.Notes.toImageVector(), recent.isNotEmpty(), { open("catalog_recent:$id") },
                    if (recent.isEmpty()) null else ({ model.playInOrder(recent, 0) }))
                val savedCard = CloudQuickCardData("saved", "本机收藏", saved.size,
                    saved.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty(),
                    MiuixIcons.Symbol.BookmarkSelected.toImageVector(), saved.isNotEmpty(), { open("catalog_saved:$id") },
                    if (saved.isEmpty()) null else ({ model.playInOrder(saved, 0) }))
                val liked = tabs.asSequence().flatMap { it.second.asSequence() }.firstOrNull { it.liked }
                val preview = liked?.let { model.shelf(model.playlistRef(id,it.key),it.count,covers[it.key]?.takeIf(String::isNotBlank) ?: it.cover) }
                val favorites = if (liked == null) savedCard else CloudQuickCardData("likes", model.history.playlistName(model.playlistRef(id,liked.key), "我的喜欢"), preview?.count,
                    preview?.art.orEmpty(), MiuixIcons.Symbol.Music1.toImageVector(), false, { openList(liked) },partial=preview?.partial==true)
                CloudQuickAccessRow(buildList {
                    add(favorites)
                    add(recentCard)
                    if (soda && me != null) sodaToday?.let { todayFeed ->
                        add(CloudQuickCardData("soda-today", "今日推荐", todayFeed.songs.size.takeUnless { todayFeed.hasMore },
                            todayFeed.songs.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty(),
                            MiuixIcons.Symbol.Music1.toImageVector(), true, { model.openFeed(todayFeed) },
                            { model.playFeed(todayFeed) }))
                    }
                    val dailyTitle = if (id == BD) "潮趣日推" else "每日推荐"
                    if (dailySongs.isNotEmpty()) add(CloudQuickCardData("daily:$id", dailyTitle, dailySongs.size,
                        dailySongs.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty(),
                        MiuixIcons.Symbol.Music1.toImageVector(), true, { model.openPlatformSongs(id, dailyTitle, dailySongs) },
                        { model.playInOrder(dailySongs, 0) }))
                    if (station != null && station.songs.isNotEmpty()) add(CloudQuickCardData(
                        "radio:$id", station.playlist.name, null, station.songs.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty(),
                        MiuixIcons.Symbol.Music1.toImageVector(), true, { model.openFeed(station) }, { model.playFeed(station) }))
                    if (id == KW && kwGuess.isNotEmpty()) add(CloudQuickCardData("kw-guess", "猜你喜欢", kwGuess.size,
                        kwGuess.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty(),
                        MiuixIcons.Symbol.Notes.toImageVector(), true, { model.openPlatformSongs(KW, "猜你喜欢", kwGuess) },
                        { model.playInOrder(kwGuess, 0) }))
                    if (soda) add(CloudQuickCardData("soda-scenes", "听歌模式", sodaScenes.size.takeIf { it > 0 },
                        sodaScenes.firstOrNull { it.image.isNotBlank() }?.image.orEmpty(),
                        MiuixIcons.Symbol.Music1.toImageVector(), false, { open("soda_modes") }))
                    add(CloudQuickCardData("discovery",if(soda) "汽水榜单" else "排行榜",artwork=rankCover,fallbackIcon=MiuixIcons.Symbol.Notes.toImageVector(),
                        onClick={ open(if(soda) "platform_explore:$id:1" else "platform_explore:$id:2") }))
                    if (!soda) add(CloudQuickCardData("channels",when(id){KW->"分类频道";BD->"歌单广场";else->"精选频道"},artwork=channelCover,fallbackIcon=MiuixIcons.Symbol.Music1.toImageVector(),
                        onClick={ open("platform_explore:$id:1") }))
                })
            }
            if (recent.isNotEmpty()) item("continue") { ContinueListening(model, recent) { open("catalog_recent:$id") } }
        }
        if (soda && sodaCollections.isNotEmpty()) item("soda-collections") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HomeSectionHeader("收藏的专辑与歌单")
                StudioCarousel("collections",sodaCollections,{it.type+":"+it.id},{it.title}) { row ->
                    val epoch = account.loginEpoch
                    val owner = me?.id.orEmpty()
                    var removed by remember(row, owner, epoch) { mutableStateOf(false) }
                    var confirm by remember(row, owner, epoch) { mutableStateOf(false) }
                    var writing by remember(row, owner, epoch) { mutableStateOf(false) }
                    Column(Modifier.width(142.dp)) {
                        CloudFeatureCard(row.title + (row.count?.let { " · $it 首" } ?: ""), row.cover, Modifier.width(142.dp)) {
                            cloudScope.launch {
                                val songs = kotlinx.coroutines.withContext(Dispatchers.IO) {
                                    if (row.type == "album") account.sodaAlbumTracks(row.id) else account.sodaPlaylistSongs(row.id)
                                }
                                if (account.loginEpoch == epoch && account.profile?.id == owner && songs.isNotEmpty()) model.openPlatformSongs(QS, row.title, songs)
                            }
                        }
                        if (model.canEditSodaCollection(row)) {
                            val action = if (removed) "重新收藏" else "取消收藏"
                            Box(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(
                                    enabled = !writing, role = androidx.compose.ui.semantics.Role.Button
                                ) { confirm = true },
                                contentAlignment = androidx.compose.ui.Alignment.Center
                            ) { Text(if (writing) "同步中…" else action) }
                            if (confirm) AuraConfirmationDialog(
                                show = true, title = "$action「${row.title}」？",
                                summary = "将修改汽水音乐账号中的收藏状态，不会删除原作品。",
                                confirmLabel = action, destructive = !removed, onDismissRequest = { confirm = false }
                            ) {
                                confirm = false
                                writing = true
                                val desired = removed
                                model.editSodaCollection(row, owner, epoch, desired) { ok ->
                                    writing = false
                                    if (ok) removed = !desired
                                }
                            }
                        }
                    }
                }
            }
        }
        item("library") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val content: @Composable (Int) -> Unit = { page ->
                    val rows = tabs.getOrNull(page)?.second.orEmpty()
                    rows.sortedByDescending { cloudPinKey(id, me?.id.orEmpty(), it.key) in pins }.forEach { row ->
                        key(row.key) {
                            val group = when { row.liked -> "账号喜欢"; soda -> "汽水音乐"; row.own -> "自建"; else -> "收藏" }
                            PinnedPlaylistRow(model, cloudPinKey(id, me?.id.orEmpty(), row.key), pins, row.name,
                                listOf(group, model.playlistSummary(model.playlistRef(id,row.key),row.count)).joinToString(" · "), ref = model.playlistRef(id,row.key), leading = {
                                    if(id==KW && !row.liked && row.count!=0 && row.key !in covers) LaunchedEffect(id,me?.id,row.key,account.revision) {
                                        val song=coverSlots.withPermit { loadSection { account.tracks(row,0).items }.firstOrNull { it.artwork.isNotBlank() } }
                                        if(song!=null && account.profile?.id==me?.id) covers[row.key]=song.artwork
                                    }
                                    val art=model.shelf(model.playlistRef(id,row.key),row.count,covers[row.key]?.takeIf { it.isNotBlank() } ?: row.cover).art
                                    key(id,me?.id,row.key,art) { Artwork(art,Modifier.size(48.dp),cornerRadius=12.dp) }
                                }) { openList(row) }
                        }
                    }
                    if (rows.isEmpty() && !account.busy) {
                        if (me == null) Preference("账号歌单", if (account.saved) "查看同步状态" else "连接后查看歌单与喜欢的音乐", onClick = login)
                        else Preference(if (me.lists == null) "暂未读取到歌单" else "暂无账号歌单", "点按重新同步") { account.refresh() }
                    }
                    if (me?.more == true || account.busy) CloudPagingFooter(account.busy, false) { account.refresh(more = true) }
                }
                val labels = tabs.map { if(it.first=="全部") "我的歌单" else it.first+"歌单" }
                key(me?.id, labels) { LibraryPager(labels, Modifier.fillMaxWidth(), content) }
            }
        }
        if (open != null) {
            item("tools") {
                SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
                    if (soda) Preference("打开汽水分享链接", "歌曲、歌单或歌曲 ID") { open("catalog_search:$id") }
                    else if (id == KG) Preference(if (account.automatic) "每日会员 · 已开启自动领取" else "会员中心",
                        if (me == null) "查看领取记录与自动领取设置" else account.receipt.text, onClick = login)
                    val downloads = LocalDownloads.current
                    Preference("下载管理", "全部平台 · 已下载 ${model.downloadedSongs.size} 首", onClick = downloads)
                    if (account.saved) Preference("同步账号与歌单", if (account.busy) "正在同步…" else null, !account.busy) { account.refresh() }
                }
            }

        }
          }
      }
    }

}

/** 最近播放：本机记录 + 平台云端记录（汽水 recently-played-media / 酷我 recentlisten；其余平台仅本机）。 */
@Composable internal fun platformRecent(model:AuraViewModel, id:String):List<Song> {
    val local=platformSongs(model,id,true)
    val account=model.catalogAccount(id)
    val me=account.profile
    var remote by remember(id,me?.id,account.revision) { mutableStateOf(emptyList<Song>()) }
    LaunchedEffect(id,me?.id,account.revision,model.cloudEnabled) {
        if (me==null || !model.cloudEnabled || (id!=QS && id!=KW)) { remote=emptyList(); return@LaunchedEffect }
        remote=runCatching { if(id==QS) account.sodaRecent(40) else account.kuwoRecent(40) }.getOrDefault(emptyList())
    }
    return remember(local,remote) { (local+remote).distinctBy { it.key } }
}

@Composable internal fun neteaseTimeline(model:AuraViewModel):List<Song> {
    val local=platformSongs(model,"netease",true)
    return remember(local,model.cloudRecentSongs,model.account?.userId) {
        (local+model.cloudRecentSongs.filter { it.netease }).distinctBy { it.key }
    }
}

@Composable internal fun ContinueListening(model:AuraViewModel, songs:List<Song>, more:()->Unit) {
    if(songs.isEmpty())return
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        HomeSectionHeader("接着听",arrow=true,onClick=more)
        PopularSongStrip(songs.take(9),model,subtitle={ it.artist }) { model.playInOrder(songs,it) }
    }
}

@Composable internal fun QqLikesPage(model:AuraViewModel,padding:PaddingValues) {
    val local=remember(model.history.revision,model.cloudEnabled) { model.localLikes(PROVIDER_QQ) }
    val remote=model.qqPlaylists.firstOrNull { it.specialType==5 }
    val ref=remote?.let { model.playlistRef(it) }
    if(remote!=null && ref!=null && !model.history.playlistHidden(ref)) key(ref,remote.count) {
        LaunchedEffect(ref) { model.openCloudPlaylist(remote) }
    } else CollectionPage(model=model,padding=padding,cloud=null,
        collection=MusicCollection("timeline:qq:saved","我的喜欢","QQ音乐",local,pickerCover("",local)),
        extraActions={ Group("QQ音乐") {
            Preference("本机收藏",if(model.qqLoading) "正在更新账号歌单…" else "仅保存在此设备，登录后可一并查看账号歌单",false) {}
        } })
}
