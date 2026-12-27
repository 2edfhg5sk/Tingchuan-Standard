// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.BookmarkSelected
import top.yukonga.miuix.kmp.icon.symbol.Notes
import top.yukonga.miuix.kmp.icon.symbol.Music1
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem

internal fun Appearance.mixBannerTarget() = mixBannerParent()

internal fun Appearance.mixProfile() = HomeBannerProfile(localAvatarPath,
    localUserName.ifBlank { "全部平台" }, localHomeSignature)

internal fun Appearance.chooseHome(id: String) = copy(homeContent = id)

@Composable
internal fun ProviderSignIn(id: String, ready: Boolean = true, user: String? = null, launch: () -> Unit) {
    val summary = when {
        user != null -> "已登录：$user"
        !ready -> "正在验证账号…"
        id == QS -> sodaAccessSummary()
        id == KG_APP -> "用酷狗音乐 App 扫码并在手机上确认"
        id == KG -> tr("kugou_login_summary", "用酷狗概念版 App 扫码并在手机上确认")
        id == BD -> tr("bodian_login_summary", "用波点音乐 App 扫码并在手机上确认")
        id == KW -> tr("kuwo_login_summary", "用酷我音乐 App 扫码并在手机上确认")
        else -> tr("official_login_summary", "在应用内打开官方登录页，使用官方提供的网页方式登录")
    }
    Preference(when (id) {
        "netease" -> tr("official_login", "网易云音乐官方登录")
        "qq" -> tr("qq_official_login", "QQ音乐官方登录")
        QS -> tr("qs_login", "汽水音乐登录")
        KG_APP -> "酷狗音乐 App 扫码登录"
        KG -> tr("kugou_login", "酷狗概念版扫码登录")
        else -> "${sourceLabel(id)}登录"
    }, summary, ready, onClick = launch)
}

@Composable
private fun MixStrip(songs: List<Song>, model: AuraViewModel) {
    PopularSongStrip(songs, model, subtitle = {
        "${sourceLabel(MixRank.source(it))} · ${it.artist}"
    }) { index -> model.playInOrder(songs, index) }
}

internal fun dailyCardTitle(id:String) = when (id) {
    BD -> "潮趣日听"
    QS -> "今日推荐"
    else -> "每日推荐"
}

@Composable
internal fun MixHome(model: AuraViewModel, padding: PaddingValues, top: Dp, open: (String) -> Unit) {
    val chosen=model.settings.value.activeMixSources
    val platforms=nativeSources.filter { it in chosen }
    val kg = model.catalogAccount(KG)
    val qs = model.catalogAccount(QS)
    val extra=listOf(BD,KW,KG_APP).map { model.catalogAccount(it) }
    val library by rememberHomeLibrary(model)
    val qqRecent = platformSongs(model,"qq",true)
    val kgRecent = platformSongs(model, KG, true)+platformSongs(model,KG_APP,true)
    val qsRecent = platformSongs(model, QS, true)+platformSongs(model,BD,true)+platformSongs(model,KW,true)
    val saved = if (model.settings.value.localTaste) library.favorites + platformSongs(model, KG, false) + platformSongs(model,KG_APP,false) + platformSongs(model, QS, false)+platformSongs(model,BD,false)+platformSongs(model,KW,false) else emptyList()
    val wyRecent=neteaseTimeline(model)
    val recent = remember(library.history, wyRecent, qqRecent, kgRecent, qsRecent,chosen,model.history.revision) {
        MixRank.timeline(library.history+wyRecent+qqRecent+kgRecent+qsRecent,chosen,model.history::recent).take(24)
    }
    val accounts = listOf(model.account?.userId, model.qqAccount?.userId, kg.profile?.id, qs.profile?.id)+extra.map { it.profile?.id }
    val personalized = model.settings.value.localTaste
    LaunchedEffect(chosen) { platforms.filter { it in catalogSources }.forEach { model.catalogAccount(it).resume() } }
    val scope = listOf(chosen, accounts, model.app.qqEndpoint, AccountWire.today(), (extra + kg + qs).map { it.loginEpoch })
    val singles = remember(scope) { CloudSinglesState().apply { tracks=model.mixEdition.current(scope) } }
    val round = singles.refresh
    // A new batch belongs to the selected section, never to the whole home screen.
    val pending = remember(scope, round) { mutableStateMapOf<String, List<Song>>() }
    val results = remember(scope) { mutableStateMapOf<String, List<Song>>() }
    val dailyRows = remember(scope) { mutableStateMapOf<String, List<Song>>() }
    var retry by remember(scope) { mutableIntStateOf(0) }
    val settings = model.settings.value
    val target = settings.mixBannerTarget()
    val layout = settings.homeLayout(if (target==HomeBannerTarget.NETEASE) HomeSectionTarget.NETEASE else HomeSectionTarget.QQ)
    val sections = layout.order.filterNot { it in layout.hidden }
    val sodaToday = rememberSodaToday(model, QS in platforms && model.cloudEnabled && qs.profile != null &&
        "daily_radar" in sections, retry)
    LaunchedEffect(scope, retry) {
        for (id in platforms.filter { it != QS && it in catalogSources && dailyRows[it].isNullOrEmpty() }) launch {
            val account=model.catalogAccount(id)
            if (account.profile == null) return@launch
            val rows=withTimeoutOrNull(18000) { loadSection {
                when (id) {
                    KW -> account.kuwoDaily()
                    else -> account.dailyRecommendations()
                }
            } }.orEmpty()
            ensureActive()
            dailyRows[id]=rows
        }
    }
    LaunchedEffect(scope) {
        if ("netease" in chosen) model.refreshCloudHome(force = false)
        if ("qq" in chosen) model.refreshQqSpotlight()
        if ("qq" in chosen && model.qqRecommended.isEmpty()) model.refreshQq()
    }
    LaunchedEffect(scope,round) {
        val newSongs = async(start=CoroutineStart.LAZY) { withTimeoutOrNull(17000) { loadSection { model.app.concept.newSongs(round) } }.orEmpty() }
        if (platforms.none { it==KG || it==KG_APP }) newSongs.cancel()
        for (id in platforms) launch {
            val tracks = withTimeoutOrNull(18000) { loadSection {
                when (id) {
                    KG, KG_APP -> newSongs.await().map { it.forKugou(id) }
                    BD -> extraDiscovery(model,id,round)
                    KW -> extraDiscovery(model,id,round)
                    QS -> withContext(Dispatchers.IO) { CatalogClient.sodaDirectory("") }
                    "qq" -> model.loadQqRecommendedSingles(round, emptySet())
                    else -> model.loadCloudRecommendedSingles(round > 0)
                }
            } }.orEmpty()
            ensureActive()
            if(round==0 || id !in results)results[id]=tracks
            pending[id]=tracks
        }
    }
    val local = remember(model.songs, round) {
        val songs = model.songs
        val first = if (songs.isEmpty()) 0 else (round * 25) % songs.size
        List(minOf(60, songs.size)) { songs[(first + it) % songs.size] }
    }
    val pools = listOf(local.filter { MixRank.source(it) in chosen }, results["netease"].orEmpty().ifEmpty { model.cloudDailySongs },
        results["qq"].orEmpty().ifEmpty { model.qqDailySongs + model.qqNewSongs }, results[KG].orEmpty(), results[QS].orEmpty(),results[BD].orEmpty(),results[KW].orEmpty(), results[KG_APP].orEmpty()).mapIndexed { i, tracks -> if ((listOf("local")+nativeSources)[i] in chosen) tracks else emptyList() }
    val marks = model.interests.marks
    val eligiblePools = remember(pools, marks) { pools.map { it.recommended(marks) } }
    val mix = remember(singles.tracks, marks, eligiblePools) {
        val kept = singles.tracks.recommended(marks)
        if (kept.size == singles.tracks.size) kept else
            (kept + HomeSingles.mixed(HomeSingles.available(eligiblePools, kept), null, emptyList(), emptyList())).take(25)
    }
    val orderedMix = homeOrder(model, mix, retainBatch = true)
    val mixSource = model.singlesSource((listOf("local") + nativeSources).filter { it in chosen }, round,
        mixed = true, reserve = remember(pools) { pools.flatten() })
    val margin = LocalAuraLayout.current.pageMargin
    val banner = settings.displayBanner(HomeBannerTarget.MIXED)
    val profile = settings.mixProfile()
    val bgStyle=banner.styleConfig().backgroundStyle
    val theme=if(top>0.dp && bgStyle!=HomeBackgroundStyle.DEFAULT) rememberHomeBannerTheme(banner.imagePath) else null
    val pull = rememberImmersiveHomePullState(enabled = top > 0.dp)
    val inset = if (top > 0.dp) margin else 0.dp
    val rowPadding = PaddingValues(horizontal = inset)
    val radios = listOfNotNull(
        rememberAccountRadio(model, KG, KG in platforms && "daily_radar" in sections),
        rememberAccountRadio(model, KG_APP, KG_APP in platforms && "daily_radar" in sections),
        rememberAccountRadio(model, BD, BD in platforms && "daily_radar" in sections),
    )
    val showKuwo = KW in platforms && sections.any { it == "recommend" || it == "playlists" }
    var editorial by remember(showKuwo) { mutableStateOf(emptyList<CatalogShelf>()) }
    LaunchedEffect(showKuwo, scope) {
        if (showKuwo) editorial = loadSection { withContext(Dispatchers.IO) { KuwoClient.editorialLists() } }
    }
    val loading = pending.size < platforms.size
    // Publish after all selected providers finish. Never reorder an active edition on history updates.
    var published by remember(scope,round) { mutableStateOf(round==0 && mix.isNotEmpty()) }
    LaunchedEffect(scope,round,loading,pools.any { it.isNotEmpty() }) {
        singles.loading=loading && !published
        if(!loading && !published) {
            singles.tracks=if(round==0)model.mixEdition.publish(scope,HomeSingles.mixed(eligiblePools,null,emptyList(),emptyList()))
                else model.mixEdition.refresh(scope,eligiblePools,pending.mapValues { it.value.recommended(marks) })
            published=singles.tracks.isNotEmpty()
            singles.loading=false
        }
    }
    fun openBatch(name:String, songs:List<Song>) {
        model.openCollection(MusicCollection("mix:batch:$name",name,"",songs,pickerCover("",songs)))
    }
    val cards = buildList {
        val covers = mutableSetOf<String>()
        fun cover(songs:List<Song>) = songs.firstOrNull { it.artwork.isNotBlank() && covers.add(it.artwork.substringBefore('?')) }?.artwork
            ?: songs.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty()
        val combined=orderedMix.ifEmpty { mix.ifEmpty { HomeSingles.mixed(eligiblePools,null,emptyList(),emptyList()) } }
        if(combined.isNotEmpty()) add(CloudSpotlightCard("mix", "为你合选", "推荐合集", cover(combined),
            { model.openRecommendations(MusicCollection("mix:batch:推荐合集", "推荐合集", "", combined,
                pickerCover("", combined)), mixSource) }, { model.playRecommendations(combined, -1, mixSource) }))
        for (id in platforms) {
            val tracks=when(id) {
                "netease" -> model.cloudDailySongs
                "qq" -> model.qqDailySongs
                QS -> sodaToday?.songs.orEmpty()
                else -> dailyRows[id].orEmpty()
            }.recommended(marks)
            val title=dailyCardTitle(id)
            val name=sourceLabel(id)
            val loggedIn=when(id) {
                "netease" -> model.account!=null
                "qq" -> model.qqAccount!=null
                else -> model.catalogAccount(id).profile!=null
            }
            if (id == QS && sodaToday != null && tracks.isNotEmpty() && loggedIn) {
                add(CloudSpotlightCard("daily:$id", name, title, cover(tracks),
                    { model.openFeed(sodaToday) }, { model.playFeed(sodaToday) }))
            } else if (tracks.isNotEmpty() && loggedIn) {
                add(CloudSpotlightCard("daily:$id",name,title,cover(tracks),
                    { openBatch("$name · $title",tracks) }, { model.playInOrder(tracks) }))
            } else {
                val action:()->Unit = {
                    if(!loggedIn) open(when(id) { "netease"->"login"; "qq"->"qq_login"; else->"catalog_login:$id" })
                    else when(id) {
                        "netease" -> model.refreshCloudHome(force=true)
                        "qq" -> model.refreshQqSpotlight(force=true)
                        else -> { retry++ }
                    }
                }
                add(CloudSpotlightCard("daily:$id",name,title,cover(pools[nativeSources.indexOf(id)+1]),
                    action, action, if(!loggedIn) "登录" else "重试"))
            }
        }
    }
    val playlists=MixRank.shelves(listOf(
        if("netease" in chosen) model.cloudRecommendedPlaylists.filter { it.section=="recommended" }.map { item -> MixFeature(item.title,item.artwork) { model.openCloudHomeItem(item) } } else emptyList(),
        if("qq" in chosen) model.qqRecommended.map { row -> MixFeature(row.name,row.artwork) { model.openCloudPlaylist(row) } } else emptyList(),
        listOf(KG,KG_APP).filter { it in chosen }.map { id -> MixFeature(sourceLabel(id)+"频道",results[id]?.firstOrNull()?.artwork.orEmpty()) { open("platform_explore:$id:1") } },
        if(BD in chosen) listOf(MixFeature("波点歌单广场",results[BD]?.firstOrNull()?.artwork.orEmpty()) { open("platform_explore:$BD:1") }) else emptyList(),
        if(KW in chosen) editorial.take(4).map { row -> MixFeature(row.title, row.cover) { model.openDiscovery(KW, row, false) } }
            .ifEmpty { listOf(MixFeature("酷我分类频道", results[KW]?.firstOrNull()?.artwork.orEmpty()) { open("platform_explore:$KW:1") }) } else emptyList(),
        if(QS in chosen) listOf(MixFeature("听歌模式",results[QS]?.firstOrNull()?.artwork.orEmpty()) { open("soda_modes") }) else emptyList()
    ),12)
    val layoutStudio0=rememberStudio()
    StudioColumn(pageContentModifier(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(18.dp),
        overscrollEffect = pull?.overscrollEffect ?: androidx.compose.foundation.rememberOverscrollEffect()) {
        studioList(layoutStudio0,"home.mix"){
        if (profile.isVisible(banner.style)) item("identity") {
            HomeProfileHeader(avatarUri = profile.avatar, displayName = profile.name, signature = profile.signature,
                bannerStyle = banner.style, bannerUri = banner.imagePath, styleConfig = banner.styleConfig(),
                immersiveTopPadding = top, pageMargin = margin, motionPlayMode = banner.motionPlayMode,
                pullState = pull, onClick = { open("discovery_settings") })
        }
        sections.forEach { section ->
            when(section) {
                "daily_radar" -> if(cards.isNotEmpty()) item(section) {
                    StudioCarousel("spotlight",cards,{it.key},{it.title},rowPadding) { CloudSpotlightTile(it,theme,bgStyle==HomeBackgroundStyle.COLOR_BLUR)
                    }
                }
                "singles" -> item(section) {
                    CloudSinglesSection(model, singles, source = mixSource, displayTracks = mix, horizontalPadding = inset, accentOverride = theme?.takeIf { it.isCustom }?.accent,
                        sectionTitle = "跨平台精选", showSources = true)
                    if (personalized && mix.isNotEmpty()) LocalEditionSection(model,
                        (listOf("local") + nativeSources).filter { it in chosen }, pools.flatten() + mix + radios.flatMap { it.songs },
                        inset, recent = recent, saved = saved, combined = true)
                }
                "recent" -> if(recent.isNotEmpty()) item(section) {
                    Column(Modifier.padding(horizontal=inset),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        HomeSectionHeader("最近播放", arrow=true) { openBatch("最近播放",recent) }
                        MixStrip(recent.take(9),model)
                    }
                }
                "recommend", "playlists" -> if(playlists.isNotEmpty()) item(section) { MixShelf("推荐歌单",playlists,inset) }
                "charts" -> if(platforms.isNotEmpty()) item(section) {
                    MixShelf("排行榜", platforms.map { id ->
                        MixFeature(sourceLabel(id),pools[nativeSources.indexOf(id)+1].getOrNull(1)?.artwork.orEmpty()) {
                            open(when(id){ "qq"->"qq_charts"; "netease"->"cloud_charts"; KG->"platform_explore:$KG:2"; QS->"platform_explore:$QS:1";else->"platform_explore:$id:2" })
                        }
                    },inset)
                }
                "discover_albums" -> {
                    val albums=mix.filter { it.album.isNotBlank() }.groupBy { it.album to it.artist }.values.filter { it.size>1 }
                    if(albums.isNotEmpty()) item(section) { MixShelf("发现专辑",albums.map { tracks ->
                        MixFeature(tracks.first().album,tracks.first().artwork) { openBatch(tracks.first().album,tracks) }
                    },inset) }
                }
            }
        }
        if ("local" in chosen && settings.showLibraryShortcuts && model.songs.isNotEmpty()) item("local-shortcuts") {
            Box(Modifier.padding(horizontal = inset)) { LibraryShortcutBar(model, library) }
        }
        if(!loading && mix.isEmpty()) item { Preference("暂无可用歌曲","点按检查账号与来源") { open("cloud_settings") } }
        }
    }
}

private data class MixFeature(val name:String,val art:String,val click:()->Unit)
@Composable private fun MixShelf(title:String,rows:List<MixFeature>,inset:Dp) {
    Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Box(Modifier.padding(horizontal=inset)) { HomeSectionHeader(title) }
        StudioCarousel("mix-shelf",rows,{it.name},{it.name},PaddingValues(horizontal=inset)) { row -> CloudFeatureCard(row.name,row.art,Modifier.width(142.dp),row.click)
        }
    }
}

private data class MixList(val source: String, val title: String, val count: Int?, val cloud: CloudPlaylist? = null, val list: AccountList? = null)

@Composable
private fun rememberMixLists(model: AuraViewModel): List<MixList> {
    val enabled = model.settings.value.mixSources
    val kg = model.catalogAccount(KG)
    val qs = model.catalogAccount(QS)
    val extra=listOf(BD,KW,KG_APP).map { model.catalogAccount(it) }
    val owners = listOf(model.account?.userId, model.qqAccount?.userId, kg.profile?.id, qs.profile?.id)+extra.map { it.profile?.id }
    val pins = remember(model.history.revision) { model.history.pins() }
    fun pinKey(row: MixList): String = cloudPinKey(row.source, owners[nativeSources.indexOf(row.source)].toString(), (row.cloud?.id ?: row.list?.key).toString())
    fun ref(row: MixList) = row.cloud?.let { model.playlistRef(it) } ?: row.list?.let { model.playlistRef(row.source,it.key) }
    return remember(enabled,pins, owners, model.history.revision, model.cloudPlaylists, model.qqPlaylists, kg.profile, qs.profile,extra.map { it.profile }) {
        val shelves = listOf(
            if (model.account == null) emptyList() else model.cloudPlaylists.map { MixList("netease", it.name, it.count, cloud = it) },
            model.qqPlaylists.map { MixList("qq", it.name, it.count, cloud = it) },
            kg.profile?.lists.orEmpty().map { MixList(KG, it.name, it.count, list = it) },
            qs.profile?.lists.orEmpty().map { MixList(QS, it.name, it.count, list = it) }) + extra.map { acc -> acc.profile?.lists.orEmpty().map { MixList(acc.id,it.name,it.count,list=it) } }
        MixRank.shelves(shelves.map { pool -> pool.sortedByDescending { it.list?.liked == true || it.cloud?.specialType == 5 } }, Int.MAX_VALUE).filter { it.source in enabled && !model.history.playlistHidden(ref(it)) }.sortedByDescending { pinKey(it) in pins }
    }
}

internal const val MIXED_LIKES = "mix:hearts"
internal class MixedLikes(val collection: MusicCollection, val partial: Boolean, val view: MixedLibraryView)

@Composable
internal fun rememberMixedLikes(model: AuraViewModel, full: Boolean, refresh: Int = 0, previewLibrary: HomeLibrary? = null): MixedLikes {
    val enabled = model.settings.value.mixSources
    val kg = model.catalogAccount(KG)
    val qs = model.catalogAccount(QS)
    val extra=listOf(BD,KW,KG_APP).map { model.catalogAccount(it) }
    val owners = listOf(model.account?.userId, model.qqAccount?.userId, kg.profile?.id, qs.profile?.id)+extra.map { it.profile?.id }
    val library = previewLibrary ?: rememberHomeLibrary(model).value
    val deviceLikes=remember(library.favorites,enabled,model.history.revision) {
        MixRank.timeline(library.favorites,enabled + "local",model.history::savedAt)
    }
    val pins = remember(model.history.revision) { model.history.pins() }
    fun pinKey(row: MixList): String = cloudPinKey(row.source, owners[nativeSources.indexOf(row.source)].toString(), (row.cloud?.id ?: row.list?.key).toString())
    fun ref(row: MixList) = row.cloud?.let { model.playlistRef(it) } ?: row.list?.let { model.playlistRef(row.source,it.key) }
    val collections = rememberMixLists(model)
    fun openList(row:MixList) {
        when {
            row.cloud!=null -> model.openCloudPlaylist(row.cloud)
            row.list!=null -> ref(row)?.let { model.openPlatformPlaylist(row.source, it.owner, row.list, row.list.cover) }
        }
    }
    val likes=collections.filter { ref(it)?.matchesLike(it.cloud, it.list) == true }.distinctBy { pinKey(it) }
    val localRows = remember(deviceLikes, likes, owners, model.history.revision) {
        unionTracks(deviceLikes, likes.flatMap { row -> ref(row)?.let { model.localRows(it) }.orEmpty() })
    }
    val muted = likes.flatMap { row -> ref(row)?.let { model.mutedLikes(it) }.orEmpty() }.toSet()
    fun complete(row: MixList) = ref(row)?.let { model.mixedComplete(it,row.count) } == true
    var refreshLikes by remember(refresh) { mutableIntStateOf(refresh) }
    var syncing by remember(owners,enabled,likes,full) { mutableStateOf(false) }
    LaunchedEffect(owners,enabled,likes,full,refreshLikes,model.cloudEnabled) {
        if(!model.cloudEnabled || likes.isEmpty()) return@LaunchedEffect
        syncing=true
        try {
            likes.chunked(2).forEach { batch -> coroutineScope {
                batch.forEach { row -> launch {
                    val owner=model.tasteOwners()[row.source]
                    if(!full && refresh == 0 && complete(row)) return@launch
                    var offset=0
                    var total: Int? = null
                    var reachedEnd = false
                    val playlistRef = ref(row)
                    val songs=linkedMapOf<String,Song>()
                    try {
                        do {
                            val page=withTimeoutOrNull(12000) {
                                when(row.source) {
                                    "qq" -> model.app.qq.playlistSongs(checkNotNull(row.cloud).id,offset,refresh=refreshLikes>0 && offset==0)
                                    "netease" -> model.app.api.playlistSongs(checkNotNull(row.cloud).id,offset,refresh=refreshLikes>0 && offset==0)
                                    else -> model.catalogAccount(row.source).tracks(checkNotNull(row.list),offset)
                                }
                            } ?: break
                            ensureActive()
                            if (playlistRef == null || ref(row) != playlistRef) return@launch
                            val before=songs.size
                            page.items.forEach { songs[it.key]=it }
                            val n = songs.size
                            total = page.total?.takeIf { it > n || (it == n && !page.hasMore) } ?: total?.takeIf { it >= n }
                            reachedEnd = !page.hasMore
                            if(reachedEnd || page.nextOffset<=offset || before==songs.size) break
                            offset=page.nextOffset
                        } while(full && songs.size<10000)
                        val loaded=songs.values.toList()
                        if (playlistRef == null || ref(row) != playlistRef) return@launch
                        if (!reachedEnd && loaded.isEmpty()) return@launch
                        // A late preview must not truncate an already complete detail result.
                        if (!full && !reachedEnd && complete(row)) return@launch
                        model.rememberSize(playlistRef, PlaylistSize(total ?: row.count, loaded.size, reachedEnd, row.count))
                        model.recordLikes(playlistRef, loaded, reachedEnd)
                        if(owner!=null && model.tasteOwners()[row.source]==owner && (full || loaded.isNotEmpty())) {
                            model.favoriteSamples.bind(model.tasteOwners())
                            if (reachedEnd) model.favoriteSamples.put(row.source,owner,loaded,System.currentTimeMillis())
                            else model.favoriteSamples.preview(row.source,owner,loaded)
                        }
                    } catch(e:CancellationException){ throw e } catch(_:Exception){
                        if (playlistRef != null && ref(row) == playlistRef && songs.isNotEmpty())
                            model.recordLikes(playlistRef,songs.values.toList(),false)
                    }
                } }
            } }
        } finally { syncing=false }
    }
    var scope by remember(owners,enabled,full) { mutableStateOf(TrackScope.ALL) }
    val batches = likes.map { row -> ref(row)?.let(model::mixedRows).orEmpty() }
    val remoteLikes = remember(batches) { batches.flatten().distinctBy { it.key } }
    val remoteKeys = remember(remoteLikes) { remoteLikes.mapTo(hashSetOf()) { it.key } }
    val favorites=remember(localRows,remoteLikes,muted) { scopedTracks(TrackScope.ALL,localRows,remoteLikes,muted) }
    val localKeys = remember(localRows) { localRows.mapTo(hashSetOf()) { it.key } }
    var showSources by remember(owners,enabled) { mutableStateOf(false) }
    val tracks = when(scope) {
        TrackScope.DEVICE -> localRows
        TrackScope.CLOUD -> remoteLikes
        TrackScope.ALL -> favorites
    }
    val partial = likes.any { !complete(it) }
    val counts = likes.map { model.playlistCount(ref(it),it.count) }
    val total = if (!partial) remoteLikes.size else if (counts.all { it != null }) counts.filterNotNull().sum() else null
    val summary = scopeSummary(scope,total,remoteLikes.size,tracks.size)
    val collection = MusicCollection(MIXED_LIKES,"我的喜欢","",tracks,pickerCover("",tracks))
    return MixedLikes(collection,partial,MixedLibraryView(scope,remoteKeys,localKeys,summary,{ scope=it },{
        if (!syncing) refreshLikes++
    }) {
        Group("收藏来源") {
            SwitchPreference("展开各平台歌单", if (syncing) "正在同步…" else
                "本机 ${localRows.size} 首 · 云端已读取 ${remoteLikes.size} 首",showSources) { showSources=it }
            if (showSources) likes.forEach { row ->
                val target=ref(row)
                val image=model.shelf(target,row.count,row.cloud?.artwork ?: row.list?.cover.orEmpty()).art
                PinnedPlaylistRow(model,pinKey(row),pins,row.title,
                    sourceLabel(row.source)+" · "+model.playlistSummary(target,row.count),ref=target,
                    leading={ Artwork(image,Modifier.size(48.dp),cornerRadius=ListArtworkCornerRadius) }) { openList(row) }
            }
        }
    })
}

@Composable
internal fun MixCloud(model: AuraViewModel, padding: PaddingValues, open: (String) -> Unit) {
    val manageDownloads = LocalDownloads.current
    val enabled = model.settings.value.mixSources
    val providers = nativeSources.filter { it in enabled }
    val kg = model.catalogAccount(KG)
    val qs = model.catalogAccount(QS)
    val extra=listOf(BD,KW,KG_APP).map { model.catalogAccount(it) }
    val users = listOf(model.account?.nickname, model.qqAccount?.nickname, kg.profile?.name, qs.profile?.name)+extra.map { it.profile?.name }
    val owners = listOf(model.account?.userId, model.qqAccount?.userId, kg.profile?.id, qs.profile?.id)+extra.map { it.profile?.id }
    val library by rememberHomeLibrary(model)
    val wy=neteaseTimeline(model)
    val qq=platformSongs(model,"qq",true)
    val concept=platformSongs(model,KG,true)+platformSongs(model,KG_APP,true)
    val soda=platformSongs(model,QS,true)+platformSongs(model,BD,true)+platformSongs(model,KW,true)
    val history=remember(library.history,wy,qq,concept,soda,enabled,model.history.revision) {
        MixRank.timeline(library.history+wy+qq+concept+soda,enabled,model.history::recent)
    }
    val downloads=model.downloadedSongs
    LaunchedEffect(owners,enabled) {
        if ("netease" in enabled && model.account != null) {
            model.refreshCloudHubExtras(force=false)
            if(model.subscribedAlbums.isEmpty() && !model.subscribedAlbumsLoading) model.loadMoreSubscribedAlbums(reset=true)
        }
        if ("qq" in enabled && model.qqAccount != null && model.qqPlaylists.isEmpty()) model.refreshQq()
        providers.filter { it in catalogSources }.forEach { model.catalogAccount(it).resume() }
        model.refreshDownloadedSongs()
    }
    val pins = remember(model.history.revision) { model.history.pins() }
    fun pinKey(row: MixList): String = cloudPinKey(row.source, owners[nativeSources.indexOf(row.source)].toString(), (row.cloud?.id ?: row.list?.key).toString())
    fun ref(row: MixList) = row.cloud?.let { model.playlistRef(it) } ?: row.list?.let { model.playlistRef(row.source,it.key) }
    val collections = rememberMixLists(model)
    val prefs=remember { model.app.getSharedPreferences("fusion.tools",0) }
    var expanded by remember { mutableStateOf(prefs.getBoolean("accountsExpanded",false)) }
    fun openList(row:MixList) {
        when {
            row.cloud!=null -> model.openCloudPlaylist(row.cloud)
            row.list!=null -> ref(row)?.let { model.openPlatformPlaylist(row.source, it.owner, row.list, row.list.cover) }
        }
    }
    val likes = collections.filter { ref(it)?.matchesLike(it.cloud,it.list) == true }
    var refreshLikes by remember { mutableIntStateOf(0) }
    val merged = rememberMixedLikes(model,full=false,refresh=refreshLikes,previewLibrary=library)
    val favorites = merged.collection.songs
    val online = providers.count { users[nativeSources.indexOf(it)]!=null }
    val loading = ("netease" in enabled && model.cloudPlaylistsLoading) || ("qq" in enabled && model.qqLoading) || (KG in enabled && kg.busy) || (QS in enabled && qs.busy) || extra.any { it.id in enabled && it.busy }
    PullToRefresh(isRefreshing=loading, onRefresh={
        if("netease" in enabled && model.account!=null) { model.refreshCloud(withQq="qq" in enabled);model.refreshCloudHubExtras(force=true) }
        if("qq" in enabled && model.qqAccount!=null && ("netease" !in enabled || model.account==null)) model.refreshQqLists(force=true)
        model.refreshDownloadedSongs()
        if(KG in enabled && kg.saved && !kg.busy) kg.refresh()
        if(QS in enabled && qs.saved && !qs.busy) qs.refresh()
        extra.filter { it.id in enabled && it.saved && !it.busy }.forEach { it.refresh() }
        refreshLikes++
    },modifier=Modifier.fillMaxSize(),pullToRefreshState=rememberPullToRefreshState(),contentPadding=padding,
        topAppBarScrollBehavior=LocalPageScroll.current,color=MiuixTheme.colorScheme.primary,
        refreshTexts=listOf("下拉刷新","松开刷新","正在刷新…","刷新完成")) {
    val layoutStudio1=rememberStudio()
    StudioColumn(pageContentModifier(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        studioList(layoutStudio1,"cloud.mix"){
        item("accounts") {
            CloudAccountHeaderCard(model.settings.value.localAvatarPath,model.settings.value.localUserName.ifBlank { "我的音乐" },
                if(providers.isEmpty()) "仅本地 · 编辑平台组合" else "云端账号 · $online/${providers.size}　${if(expanded) "收起" else "展开"}",CloudVipInfo(),false) {
                if(providers.isEmpty()) open("cloud_settings") else { expanded=!expanded; prefs.edit().putBoolean("accountsExpanded",expanded).apply() }
            }
        }
        if(expanded && providers.isNotEmpty()) item("accounts-card") { SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
            nativeSources.forEachIndexed { index, id ->
                if(id !in enabled) return@forEachIndexed
                val account = if (id in catalogSources) model.catalogAccount(id) else null
                val summary = users[index] ?: when {
                    account?.busy == true -> "正在同步…"
                    account?.saved == true -> "授权待验证"
                    id == QS -> sodaAccessSummary()
                    else -> "登录并同步歌单"
                }
                val vip=if(model.settings.value.cloudShowVipLevel && users[index]!=null) model.accountStatus(id) else null
                Preference(title = sourceLabel(id), summary = if(vip==null) summary else "$vip · $summary", onClick = {
                    if (users[index] != null || id==QS) model.updateSettings { it.copy(cloudSource = id) }
                    else open(when (id) { "netease" -> "login"; "qq" -> "qq_login"; else -> "catalog_login:$id" })
                })
            }
        } }
        item("shortcuts") {
            CloudQuickAccessRow(listOf(
                CloudQuickCardData("liked","我的喜欢",favorites.size.takeIf { it > 0 || !merged.partial },
                    merged.collection.artwork,MiuixIcons.Symbol.BookmarkSelected.toImageVector(),favorites.isNotEmpty(),
                    { model.openCollection(merged.collection) },
                    if (favorites.isEmpty()) null else ({
                        model.playCollection(model.playlistSortOrder(MIXED_LIKES).applyToPlaylist(favorites),content=null)
                    }),partial=merged.partial, origin="本机与云端"),
                CloudQuickCardData("history","最近播放",history.size,history.firstOrNull()?.artwork.orEmpty(),MiuixIcons.Symbol.Notes.toImageVector(),history.isNotEmpty(),{ model.openCollection(MusicCollection("mix:recent","最近播放","",history,pickerCover("",history))) },if (history.isEmpty()) null else ({ model.play(history) })),
                CloudQuickCardData("downloads","已下载",downloads.size,downloads.firstOrNull()?.artwork.orEmpty(),MiuixIcons.Symbol.Music1.toImageVector(),downloads.isNotEmpty(),manageDownloads,{ if(downloads.isNotEmpty()) model.playInOrder(downloads) else manageDownloads() }),
                CloudQuickCardData("lyrics","歌词收藏",fallbackIcon=MiuixIcons.Symbol.BookmarkSelected.toImageVector(),onClick={ open("lyric_bookmarks") }),
                CloudQuickCardData("sources","平台组合",fallbackIcon=MiuixIcons.Symbol.Music1.toImageVector(),onClick={ open("cloud_settings") })
            ))
        }
        if(history.isNotEmpty()) item("continue") { ContinueListening(model,history) { model.openCollection(MusicCollection("mix:recent","最近播放","",history,pickerCover("",history))) } }
        item("library") {
            LibraryPager(listOf("自建歌单","收藏歌单","置顶歌单","收藏专辑","平台服务"),Modifier.fillMaxWidth()) { page ->
                var limit by remember(page,owners,enabled) { mutableIntStateOf(12) }
                if(page==4) {
                    if("netease" in enabled) {
                        Preference("音乐云盘","网易云音乐") { if(model.account==null)open("login") else model.openNeteaseCloudDrive() }
                        Preference("听歌报告","网易云音乐") { open(if(model.account==null) "login" else "cloud_report") }
                        Preference("我的关注","网易云音乐") { open(if(model.account==null) "login" else "cloud_follows") }
                        Preference("已购音乐","网易云音乐") { open(if(model.account==null) "login" else "cloud_purchased") }
                    }
                    if("qq" in enabled) {
                        Preference("我的喜欢","QQ音乐 · 本机与账号") { open("catalog_saved:qq") }
                        Preference("已购音乐","QQ音乐") { open(if(model.qqAccount==null) "qq_login" else "qq_purchased") }
                        Preference("排行榜","QQ音乐") { open("qq_charts") }
                    }
                    if(KG in enabled) Preference("会员中心","酷狗概念版") { open("catalog_login:$KG") }
                    if(KG_APP in enabled) Preference("会员中心","酷狗音乐") { open("catalog_login:$KG_APP") }
                    if(QS in enabled) Preference("打开分享链接","汽水音乐") { open("catalog_search:$QS") }
                    Preference("管理平台组合") { open("cloud_settings") }
                } else if(page==3) {
                    val albums=MixRank.shelves(listOf(if("netease" in enabled)model.subscribedAlbums else emptyList(),if("qq" in enabled)model.qqSubscribedAlbums else emptyList()),Int.MAX_VALUE)
                    albums.take(limit).forEach { album -> Preference(album.title,sourceLabel(album.provider.ifBlank { "netease" })+" · "+album.artist,startAction={
                        Artwork(album.artwork,Modifier.padding(end=12.dp).size(48.dp),cornerRadius=ListArtworkCornerRadius)
                    }) { model.openCatalogAlbum(album) } }
                    if(albums.isEmpty()) Preference(if(model.subscribedAlbumsLoading) "正在同步专辑…" else "暂无收藏专辑","网易云音乐与 QQ 音乐",false) {}
                    if(albums.size>limit) Preference("查看更多专辑") {limit+=24}
                    else if("netease" in enabled && model.subscribedAlbumsHasMore) Preference("加载更多专辑") {model.loadMoreSubscribedAlbums()}
                } else {
                    val rows=collections.filter { row ->
                        val owner=owners[nativeSources.indexOf(row.source)]?.toString()?.toLongOrNull()
                        val created=row.list?.own ?: (row.cloud?.let { it.creatorId<=0 || it.creatorId==owner }==true)
                        if(page==2) pinKey(row) in pins else row !in likes && (page==0)==created
                    }
                    if(rows.isEmpty()) Preference(when { page==2 -> "还没有置顶歌单"; loading -> "正在同步…"; online==0 -> "登录后查看歌单"; page==0 -> "暂无自建歌单";else -> "暂无收藏歌单" },
                        if(page==2) "在歌单右侧菜单选择置顶" else "账号与同步",page!=2) { if(providers.isEmpty()) open("cloud_settings") else expanded=true }
                    rows.take(limit).forEach { row ->
                        PinnedPlaylistRow(model,pinKey(row),pins,row.title,sourceLabel(row.source)+" · "+model.playlistSummary(row.cloud?.let(model::playlistRef) ?: row.list?.let { model.playlistRef(row.source,it.key) }, row.count),ref=ref(row),leading={
                            val art=model.shelf(ref(row),row.count,row.cloud?.artwork ?: row.list?.cover.orEmpty()).art
                            if(art.isNotBlank())Artwork(art,Modifier.padding(end=12.dp).size(48.dp),cornerRadius=ListArtworkCornerRadius)
                        }) { openList(row) }
                    }
                    if(rows.size>limit) Preference("查看更多歌单", "余下 ${rows.size-limit} 个") { limit+=24 }
                    else if(page!=2) {
                        if("netease" in enabled && model.cloudPlaylistsHasMore) Preference("加载更多 · 网易云音乐",enabled=!model.cloudPlaylistsLoading) {model.loadMoreCloudPlaylists()}
                        if(KG_APP in enabled && model.regularKugouAccount.profile?.more==true) Preference("加载更多 · 酷狗音乐",enabled=!model.regularKugouAccount.busy) {model.regularKugouAccount.refresh(more=true)}
                        if(KG in enabled && kg.profile?.more==true) Preference("加载更多 · 酷狗概念版",enabled=!kg.busy) {kg.refresh(more=true)}
                    }
                }
            }
        }
        }
    }
    }
}


@Composable
internal fun PinnedPlaylistRow(
    model: AuraViewModel, pin: String, pins: Set<String>, title: String, details: String,
    ref: PlaylistRef? = null, leading: (@Composable () -> Unit)? = null, open: () -> Unit,
) = key(pin) {
    val pinned = pin in pins
    val displayName = model.history.playlistName(ref, title)
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable(onClick = open).padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            leading?.invoke()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(displayName, style = MiuixTheme.textStyles.body1, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (pinned) "置顶 · $details" else details, style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurface.copy(alpha = .68f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        CloudPlaylistMenu(model, ref, pin, pinned, displayName)
    }
}

@Composable
internal fun CloudPlaylistMenu(model: AuraViewModel, ref: PlaylistRef?, pin: String, pinned: Boolean, title: String) = key(ref, pin) {
    var edit by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    var cloudEdit by remember { mutableStateOf(false) }
    var cloudRemove by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    val history = model.history
    val canCloudWrite = ref != null && model.canWriteCloudPlaylist(ref)
    fun current() = ref != null && model.playlistRef(ref.platform, ref.remote) == ref
    GlassIconDropdownMenu(DropdownEntry(buildList {
        add(DropdownItem(if (pinned) "取消置顶" else "置顶", onClick = { history.flipPin(pin) }))
        if (ref != null) {
            add(DropdownItem("重命名", onClick = { name = title; edit = true }))
            if (history.playlistName(ref, "").isNotBlank()) add(DropdownItem("恢复原名", onClick = { if (current()) history.aliasPlaylist(ref, null) }))
            add(DropdownItem("从本机删除", onClick = { remove = true }))
            if (canCloudWrite) {
                add(DropdownItem(tr("cloud_rename_playlist", "云端重命名"), onClick = { name = title; cloudEdit = true }))
                add(DropdownItem(tr("cloud_delete_playlist", "从云端删除歌单"), onClick = { cloudRemove = true }))
            }
        }
    }), LocalToolbarBackdrop.current) { Text("···", Modifier.padding(10.dp)) }
    if (ref != null && edit) AuraInputSheet(
        show = true, title = "重命名歌单", summary = "仅在本机显示，不会修改云端歌单。",
        onDismissRequest = { edit = false },
        onConfirm = { if (current()) history.aliasPlaylist(ref, name); edit = false },
        confirmEnabled = name.trim().isNotEmpty() && name.trim() != title && name.none { it.isISOControl() },
        confirmLabel = "保存"
    ) { MochiFormField(name, { name = it }, label = "歌单名称", singleLine = true) }
    if (ref != null && remove) AuraConfirmationDialog(
        show = true, title = "从本机删除歌单？",
        summary = "只在本机隐藏「$title」，不会删除云端歌单、音乐或本机添加记录。可在本地 → 播放列表 → 仅云端中恢复。",
        confirmLabel = "从本机删除", destructive = true, onDismissRequest = { remove = false }
    ) { if (current()) history.hidePlaylist(ref, true); remove = false }
    if (ref != null && cloudEdit) AuraInputSheet(
        show = true, title = tr("cloud_rename_playlist", "云端重命名"),
        summary = "会同步修改你在平台账号中的歌单名称。",
        onDismissRequest = { cloudEdit = false },
        onConfirm = {
            val target = ref
            val next = name.trim()
            if (current() && next.isNotEmpty()) model.renameCloudPlaylist(target, next)
            cloudEdit = false
        },
        confirmEnabled = name.trim().isNotEmpty() && name.trim() != title && name.none { it.isISOControl() },
        confirmLabel = "保存"
    ) { MochiFormField(name, { name = it }, label = "歌单名称", singleLine = true) }
    if (ref != null && cloudRemove) AuraConfirmationDialog(
        show = true, title = tr("cloud_delete_playlist", "从云端删除歌单"),
        summary = "会从平台账号中永久删除「$title」，云端歌单内的曲目将无法恢复。",
        confirmLabel = tr("delete", "删除"), destructive = true, onDismissRequest = { cloudRemove = false }
    ) {
        val target = ref
        cloudRemove = false
        if (current()) model.deleteCloudPlaylist(target)
    }
}

@Composable internal fun MixSelection(model:AuraViewModel) {
    val value=model.settings.value
    if(value.homeContent!=MIX && value.cloudSource!=MIX) return
    val ids=listOf("local")+value.activePlatforms
    ids.forEach { id ->
        val selected=id in value.mixSources
        MixPlatformSwitch(model,id,sourceLabel(id),selected)
    }
}

@Composable internal fun MixPlatformSwitch(model:AuraViewModel,id:String,title:String,selected:Boolean) {
        val value=model.settings.value
        SwitchPreference(title, if(selected && value.mixSources.size==1) "至少保留一个来源" else "参与首页与聚合云端", selected, !selected || value.mixSources.size>1) { enabled ->
            model.updateSettings { current ->
                val next=if(enabled) current.mixSources+id else current.mixSources-id
                current.copy(mixSources=next.ifEmpty { setOf(id) })
            }
        }
}
@Composable internal fun ContentShortcuts(model:AuraViewModel) {
    val v=model.settings.value
    val homeContentSources=listOf(MIX,"local")+v.activePlatforms
    val cloud=listOf(MIX)+v.activePlatforms
    val search=listOf(MIX)+v.activePlatforms
    GlassDropdownPreference(if (v.linkHomeCloud) "首页和云端平台" else "云端内容显示",cloud.map(::sourceLabel),cloud.indexOf(v.cloudSource).coerceAtLeast(0),backdrop=LocalToolbarBackdrop.current) { i -> model.updateSettings { it.copy(cloudSource=cloud[i]) } }
    GlassDropdownPreference("云端搜索内容",listOf("聚合搜索")+v.activePlatforms.map(::sourceLabel),search.indexOf(v.cloudSearchSource).coerceAtLeast(0),backdrop=LocalToolbarBackdrop.current) { i -> model.updateSettings { it.copy(cloudSearchSource=search[i]) } }
    if (!v.linkHomeCloud) GlassDropdownPreference("首页内容",listOf("自由组合","本地")+v.activePlatforms.map(::sourceLabel),homeContentSources.indexOf(v.homeContent).coerceAtLeast(0),backdrop=LocalToolbarBackdrop.current) { i -> model.updateSettings { it.chooseHome(homeContentSources[i]) } }
    MixSelection(model)
}
