package btm.m.auraplayer.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.R
import btm.m.auraplayer.data.CatalogAlbum
import btm.m.auraplayer.data.CloudFollow
import btm.m.auraplayer.data.CloudPlaylist
import btm.m.auraplayer.data.CloudVipInfo
import btm.m.auraplayer.data.SearchCategory
import btm.m.auraplayer.data.cloudSection
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Album1
import top.yukonga.miuix.kmp.icon.symbol.BookmarkSelected
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Music1
import top.yukonga.miuix.kmp.icon.symbol.Notes
import top.yukonga.miuix.kmp.icon.symbol.UploadCloud
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiChipGroup
import ui.feice.mochi.icons.MochiIconStyle
import ui.feice.mochi.icons.MochiIonicon

@Composable
internal fun CloudHubPage(
    model: AuraViewModel,
    padding: PaddingValues,
    login: () -> Unit,
    loginQq: () -> Unit,
    openFollows: () -> Unit,
    openReport: () -> Unit,
    openPurchased: () -> Unit,
    openQqPurchased: () -> Unit,
    openQqCharts: () -> Unit,
    openLyricBookmarks: () -> Unit,
    openWorkshopSource: (String) -> Unit,
    openCatalog: (String) -> Unit,
    open: (String) -> Unit,
) {
    val user = model.account
    val settings = model.settings.value
    val source = settings.cloudSource
    if (source == "mix") { MixCloud(model, padding, open); return }
    val workshopStore = model.app.workshop
    val workshopState by workshopStore.state.collectAsState()
    val lang = I18n.language
    val enabledWorkshopSources = remember(workshopState.installed) {
        workshopState.standaloneSources
    }
    val dedicatedWorkshopSource = remember(source, enabledWorkshopSources) {
        if (source.startsWith("workshop:")) {
            enabledWorkshopSources.firstOrNull { "workshop:${it.manifest.id}" == source }
        } else null
    }
    if (dedicatedWorkshopSource != null) {
        WorkshopSourceHomePage(
            model = model,
            plugin = dedicatedWorkshopSource,
            padding = padding,
        )
        return
    }
    if (source in btm.m.auraplayer.data.catalogSources) {
        PlatformCloud(model, source, padding, open)
        return
    }
    val showNetease = source == "netease" || source.startsWith("workshop:")
    val showQq = source == "qq" || source.startsWith("workshop:")
    val pullToRefreshState = rememberPullToRefreshState()
    var isRefreshing by remember { mutableStateOf(false) }

    LaunchedEffect(isRefreshing) {
        if (!isRefreshing) return@LaunchedEffect
        val start = System.currentTimeMillis()
        try {
            model.refreshLibrary()
            if(showNetease) model.refreshCloud(withQq=showQq) else if(showQq) model.refreshQqLists(force=true)
            if (showNetease) model.refreshCloudHubExtras(force = true)
            snapshotFlow { model.cloudPlaylistsLoading || model.subscribedAlbumsLoading || model.qqLoading }.first { !it }
            val elapsed = System.currentTimeMillis() - start
            if (elapsed < 350L) delay(350L - elapsed)
        } finally {
            isRefreshing = false
        }
    }

    LaunchedEffect(showQq, model.app.qqEndpoint, model.qqAccount?.userId) {
        if (showQq && model.qqPlaylists.isEmpty() && (model.qqRecommended.isEmpty() || model.qqAccount!=null)) model.refreshQq()
    }
    LaunchedEffect(showNetease, user?.userId) {
        if (showNetease && user != null) model.refreshCloudHubExtras(force = false)
    }

    val recentNetease=neteaseTimeline(model)
    val likedNeteasePlaylist = remember(model.cloudPlaylists, user?.userId, model.history.revision) {
        user?.let { u ->
            model.cloudPlaylists.firstOrNull { it.specialType == 5 && it.creatorId == u.userId && !model.history.playlistHidden(model.playlistRef(it)) }
        }
    }
    val createdNeteasePlaylists = remember(model.cloudPlaylists, user?.userId, likedNeteasePlaylist?.id) {
        if (user == null) emptyList()
        else model.cloudPlaylists.filter { it.creatorId == user.userId && it.id != likedNeteasePlaylist?.id }
    }
    val collectedNeteasePlaylists = remember(model.cloudPlaylists, user?.userId) {
        if (user == null) emptyList()
        else model.cloudPlaylists.filter { it.creatorId != user.userId }
    }
    val neteasePurchasedCount = remember(
        model.cloudPurchasedAlbumsTotal,
        model.cloudPurchasedAlbums.size,
        model.cloudPurchasedSongsTotal,
        model.cloudPurchasedSongs.size,
    ) {
        maxOf(model.cloudPurchasedAlbumsTotal, model.cloudPurchasedAlbums.size) +
            maxOf(model.cloudPurchasedSongsTotal, model.cloudPurchasedSongs.size)
    }
    val neteasePurchasedArtwork = remember(model.cloudPurchasedAlbums, model.cloudPurchasedSongs) {
        model.cloudPurchasedAlbums.firstOrNull()?.artwork?.takeIf { it.isNotBlank() }
            ?: model.cloudPurchasedSongs.firstOrNull()?.artwork.orEmpty()
    }
    val reportCoverArtwork = remember(user?.userId, model.cloudRankPreviewSongs, model.cloudRecentSongs) {
        val topCandidates = (model.cloudRankPreviewSongs.ifEmpty { model.cloudRecentSongs })
            .take(10)
            .mapNotNull { it.artwork.takeIf(String::isNotBlank) }
            .distinct()
        val rankTopArtwork = model.cloudRankPreviewSongs.firstOrNull()?.artwork.orEmpty()
        val pool = topCandidates.filterNot { it == rankTopArtwork }.ifEmpty { topCandidates }
        pool.randomOrNull().orEmpty()
    }

    val pageMargin = LocalAuraLayout.current.pageMargin
    val verticalPadding = PaddingValues(
        top = padding.calculateTopPadding(),
        bottom = padding.calculateBottomPadding(),
    )
    PullToRefresh(
        isRefreshing = isRefreshing,
        onRefresh = { isRefreshing = true },
        modifier = Modifier.fillMaxSize(),
        pullToRefreshState = pullToRefreshState,
        contentPadding = padding,
        topAppBarScrollBehavior = LocalPageScroll.current,
        color = MiuixTheme.colorScheme.primary,
        refreshTexts = listOf(
            tr("pull_to_refresh", "下拉刷新"),
            tr("release_to_refresh", "松开刷新"),
            tr("refreshing", "正在刷新…"),
            tr("refresh_completed", "刷新完成"),
        ),
    ) {
        val layoutStudio0=rememberStudio()
        StudioColumn(pageContentModifier(), contentPadding = verticalPadding, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            studioList(layoutStudio0,"cloud.$source"){
            if (source.startsWith("workshop:")) {
                item("catalog_sources") {
                    Box(Modifier.padding(horizontal = pageMargin)) {
                        SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
                            btm.m.auraplayer.data.catalogSources.forEach { id ->
                                Preference(sourceLabel(id)) { openCatalog(id) }
                            }
                        }
                    }
                }
                items(enabledWorkshopSources, key = { "workshop:${it.manifest.id}" }) { plugin ->
                    Box(Modifier.padding(horizontal = pageMargin)) {
                        SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
                            Preference(
                                title = plugin.catalogLabel(lang),
                                summary = plugin.manifest.localizedSummary(lang),
                            ) { openWorkshopSource(plugin.manifest.id) }
                        }
                    }
                }
            }
            if (showNetease) {
                item("account") {
                    CloudAccountHeaderCard(
                        avatar = user?.avatar.orEmpty(),
                        name = user?.nickname ?: tr("netease", "网易云音乐"),
                        idLabel = user?.let { "UID ${it.userId}" }.orEmpty(),
                        vipInfo = model.platformVip("netease") ?: CloudVipInfo(),
                        showVipLevel = settings.cloudShowVipLevel,
                        modifier = Modifier.padding(horizontal = pageMargin),
                        onClick = login,
                    )
                }
                item("netease_quick_cards") {
                    val bookmarks = remember(model.lyricBookmarks.revision) { model.lyricBookmarks.all() }
                    val preview = likedNeteasePlaylist?.let { model.likesPreview(it) }
                    val quickCards = listOf(
                        CloudQuickCardData(
                            key = "liked",
                            title = model.history.playlistName(likedNeteasePlaylist?.let { model.playlistRef(it) }, tr("liked_short", "喜欢")),
                            count = preview?.count, partial = preview?.partial == true,
                            artwork = preview?.art.orEmpty(),
                            fallbackIcon = MiuixIcons.Symbol.Music1.toImageVector(),
                            playable = true,
                            onClick = {
                                when {
                                    user == null -> login()
                                    likedNeteasePlaylist != null -> model.openCloudPlaylist(likedNeteasePlaylist)
                                    else -> model.refreshCloud()
                                }
                            },
                            onPlay = {
                                when {
                                    user == null -> login()
                                    likedNeteasePlaylist != null -> model.playCloudPlaylist(likedNeteasePlaylist)
                                    else -> model.refreshCloud()
                                }
                            },
                        ),
                        CloudQuickCardData(
                            key = "recent", title = "最近播放", count = recentNetease.size,
                            artwork = recentNetease.firstOrNull()?.artwork.orEmpty(),
                            fallbackIcon = MiuixIcons.Symbol.Notes.toImageVector(), playable = recentNetease.isNotEmpty(),
                            onClick = { open("catalog_recent:netease") }, onPlay = { if(recentNetease.isNotEmpty())model.play(recentNetease) },
                        ),
                        CloudQuickCardData(
                            key = "report",
                            title = tr("listening_report", "听歌报告"),
                            count = null,
                            artwork = reportCoverArtwork,
                            fallbackIcon = MiuixIcons.Symbol.Notes.toImageVector(),
                            playable = false,
                            onClick = { if (user == null) login() else openReport() },
                        ),
                        CloudQuickCardData(
                            key = "rank",
                            title = tr("listening_rank", "听歌排行"),
                            count = model.cloudRankPreviewSongs.size.takeIf { it > 0 },
                            artwork = model.cloudRankPreviewSongs.firstOrNull()?.artwork.orEmpty(),
                            fallbackIcon = MiuixIcons.Symbol.Music1.toImageVector(),
                            playable = true,
                            onClick = { if (user == null) login() else model.openListeningRank() },
                            onPlay = {
                                when {
                                    user == null -> login()
                                    model.cloudRankPreviewSongs.isNotEmpty() -> model.play(model.cloudRankPreviewSongs, 0)
                                    else -> model.openListeningRank()
                                }
                            },
                        ),
                        CloudQuickCardData(
                            key = "music_cloud_drive",
                            title = tr("netease_cloud_drive", "音乐云盘"),
                            count = null,
                            artwork = model.cloudDriveArtwork.orEmpty(),
                            fallbackIcon = MiuixIcons.Symbol.UploadCloud.toImageVector(),
                            playable = false,
                            onClick = { if (user == null) login() else model.openNeteaseCloudDrive() },
                        ),
                        CloudQuickCardData(
                            key = "follows",
                            title = tr("my_follows", "我的关注"),
                            count = model.cloudFollowsTotal.takeIf { it > 0 },
                            artwork = model.cloudFollowsPreview.firstOrNull()?.avatar.orEmpty(),
                            fallbackIcon = MiuixIcons.Symbol.Music1.toImageVector(),
                            playable = false,
                            onClick = { if (user == null) login() else openFollows() },
                        ),
                        CloudQuickCardData(
                            key = "lyric_bookmarks",
                            title = tr("lyric_bookmarks", "歌词收藏夹"),
                            count = bookmarks.size.takeIf { it > 0 },
                            artwork = bookmarks.firstOrNull { it.songArtwork.isNotBlank() }?.songArtwork.orEmpty(),
                            fallbackIcon = MiuixIcons.Symbol.BookmarkSelected.toImageVector(),
                            playable = false,
                            onClick = openLyricBookmarks,
                        ),
                        CloudQuickCardData(
                            key = "purchased",
                            title = tr("purchased_music", "已购"),
                            count = neteasePurchasedCount.takeIf { it > 0 },
                            artwork = neteasePurchasedArtwork,
                            fallbackIcon = MiuixIcons.Symbol.Album1.toImageVector(),
                            playable = true,
                            onClick = { if (user == null) login() else openPurchased() },
                            onPlay = {
                                when {
                                    user == null -> login()
                                    model.cloudPurchasedSongs.isNotEmpty() -> model.play(model.cloudPurchasedSongs, 0)
                                    model.cloudPurchasedAlbums.isNotEmpty() -> model.openCatalogAlbum(model.cloudPurchasedAlbums.first().toCatalogAlbum())
                                    else -> openPurchased()
                                }
                            },
                        ),
                    )
                    CloudQuickAccessRow(quickCards, PaddingValues(horizontal = pageMargin))
                }
                if(recentNetease.isNotEmpty()) item("netease_continue") { Box(Modifier.padding(horizontal=pageMargin)) {
                    ContinueListening(model,recentNetease) { open("catalog_recent:netease") }
                } }
                item("netease_library_card") {
                    CloudLibraryTabsCard(
                        loggedIn = user != null,
                        loginPrompt = tr("login_required", "请先登录网易云音乐"),
                        onLogin = login,
                        model = model, source = "netease", owner = model.account?.userId.toString(),
                        createdPlaylists = createdNeteasePlaylists,
                        collectedPlaylists = collectedNeteasePlaylists,
                        savedAlbums = model.subscribedAlbums,
                        playlistsLoading = model.cloudPlaylistsLoading,
                        playlistsFailed = model.cloudPlaylistsFailed,
                        playlistsHasMore = model.cloudPlaylistsHasMore,
                        onLoadMorePlaylists = model::loadMoreCloudPlaylists,
                        albumsLoading = model.subscribedAlbumsLoading,
                        albumsFailed = model.subscribedAlbumsFailed,
                        albumsHasMore = model.subscribedAlbumsHasMore,
                        onLoadMoreAlbums = { model.loadMoreSubscribedAlbums() },
                        onOpenPlaylist = model::openCloudPlaylist,
                        onOpenAlbum = model::openCatalogAlbum,
                        modifier = Modifier.padding(horizontal = pageMargin),
                    )
                }
            }
            if (showQq) qqSection(model, settings.cloudShowVipLevel, pageMargin, loginQq, openQqPurchased, openQqCharts, { open("catalog_saved:qq") }) { open("catalog_recent:qq") }
            }
        }
    }

}

internal data class CloudQuickCardData(
    val key: String,
    val title: String,
    val count: Int? = null,
    val artwork: String = "",
    val fallbackIcon: ImageVector,
    val playable: Boolean = false,
    val onClick: () -> Unit,
    val onPlay: (() -> Unit)? = null,
    val partial: Boolean = false,
    val origin: String? = null,
)

@Composable
internal fun CloudAccountHeaderCard(
    avatar: String,
    name: String,
    idLabel: String,
    vipInfo: CloudVipInfo,
    showVipLevel: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    SeamlessCard(modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(26.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (avatar.isNotBlank()) {
                Artwork(avatar, Modifier.padding(end = 14.dp).size(48.dp), circular = true)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = name,
                    style = MiuixTheme.textStyles.headline2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val shouldShowVip = showVipLevel && vipInfo.label.isNotBlank()
                if (shouldShowVip) {
                    CloudVipBadgeBox(vipInfo)
                } else if (idLabel.isNotBlank()) {
                    Text(
                        text = idLabel,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Image(
                imageVector = MiuixIcons.Symbol.ChevronForward.toImageVector(),
                contentDescription = null,
                modifier = Modifier.padding(start = 8.dp).size(18.dp),
                colorFilter = ColorFilter.tint(MiuixTheme.colorScheme.onSurfaceVariantSummary),
            )
        }
    }
}

@Composable
internal fun CloudVipBadgeBox(vipInfo: CloudVipInfo, modifier: Modifier = Modifier) {
    val dark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val (accent, container) = when (vipInfo.tier) {
        "svip" -> if (dark) Color(0xFFFFD580) to Color(0xFF3E2E14) else Color(0xFF9A6300) to Color(0xFFFFF2D6)
        "vip" -> if (dark) Color(0xFFFF9E9E) to Color(0xFF3D1E20) else Color(0xFFB3261E) to Color(0xFFFFE5E4)
        "qq_svip" -> if (dark) Color(0xFFFFD580) to Color(0xFF3B2E12) else Color(0xFF8F6200) to Color(0xFFFFF3D1)
        "qq_green" -> if (dark) Color(0xFF7BE3A1) to Color(0xFF153823) else Color(0xFF137333) to Color(0xFFE0F7E9)
        else -> MiuixTheme.colorScheme.primary to MiuixTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    }
    val text = if (vipInfo.level > 0) "${vipInfo.label} · Lv.${vipInfo.level}" else vipInfo.label
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(container)
            .border(0.75.dp, accent.copy(alpha = 0.45f), shape)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = accent,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

// Keep the two muscle-memory positions stable while recommendations load.
internal fun cloudCardPriority(key: String, count: Int?, playable: Boolean): Int = when (key.substringBefore(':')) {
    "liked", "likes", "saved", "qq_liked" -> 0
    "history", "recent", "qq_recent" -> 1
    "daily", "soda-today", "downloads", "music_cloud_drive" -> 2
    "radio", "kw-guess", "soda-scenes", "lyrics", "lyric_bookmarks" -> 3
    "purchased", "qq_purchased" -> if ((count ?: 0) > 0) 2 else 6
    "discovery", "qq_charts", "rank", "sources" -> 4
    "channels", "follows" -> 5
    "report" -> 7
    else -> if (playable) 3 else 6
}

@Composable
internal fun CloudQuickAccessRow(
    cards: List<CloudQuickCardData>,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    StudioCarousel("quick",cards.sortedBy { cloudCardPriority(it.key,it.count,it.playable) },
        { it.key }, { it.title }, contentPadding) { card -> CloudQuickAccessCard(card) }
}

@Composable
internal fun CloudQuickAccessCard(data: CloudQuickCardData, modifier: Modifier = Modifier) {
    // Separate the source note from the primary action, and reserve room for partial counts.
    val countChars = (data.count?.toString()?.length ?: 0) + if (data.partial) 1 else 0
    val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
    val contentWidth = (maxOf(data.title.length, 4) * 15 + countChars * 9 + 8) * scale
    val width = maxOf(if (data.origin == null) 166f else 202f, 64f + contentWidth).coerceAtMost(340f)
    val scheme = MiuixTheme.colorScheme
    SeamlessCard(
        modifier = modifier.width(width.dp)
            .clip(RoundedCornerShape(22.dp))
            .clickable(onClick = data.onClick),
        cornerRadius = 22.dp,
        insideMargin = PaddingValues(14.dp),
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StackedCoverThumb(
                    artwork = data.artwork,
                    fallbackIcon = data.fallbackIcon,
                    seed = data.key,
                )
                data.origin?.let { label ->
                    Text(
                        text = label,
                        modifier = Modifier.padding(start = 6.dp),
                        fontSize = 11.sp,
                        color = scheme.onSurfaceVariantSummary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f).padding(end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = data.title,
                        modifier = Modifier.weight(1f, fill = false),
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (data.count != null) {
                        Text(
                            text = data.count.toString() + if (data.partial) "+" else "",
                            fontSize = 13.5.sp,
                            color = scheme.onSurfaceVariantSummary,
                            maxLines = 1,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(scheme.onSurface.copy(alpha = 0.07f))
                        .clickable(onClick = data.onPlay ?: data.onClick),
                    contentAlignment = Alignment.Center,
                ) {
                    if (data.playable) {
                        Image(
                            painter = painterResource(R.drawable.ic_player_play),
                            contentDescription = tr("play", "播放"),
                            modifier = Modifier.size(13.dp),
                            colorFilter = ColorFilter.tint(scheme.onSurface.copy(alpha = 0.85f)),
                        )
                    } else {
                        Image(
                            imageVector = MiuixIcons.Symbol.ChevronForward.toImageVector(),
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            colorFilter = ColorFilter.tint(scheme.onSurface.copy(alpha = 0.72f)),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StackedCoverThumb(
    seed: String,
    artwork: String,
    fallbackIcon: ImageVector,
) {
    val scheme = MiuixTheme.colorScheme
    Box(
        modifier = Modifier.width(94.dp).height(76.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = 18.dp)
                .size(width = 74.dp, height = 52.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(scheme.onSurface.copy(alpha = 0.055f)),
        )
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = 9.dp)
                .size(width = 74.dp, height = 64.dp)
                .clip(RoundedCornerShape(13.dp))
                .background(scheme.onSurface.copy(alpha = 0.095f)),
        )
        if (artwork.isNotBlank()) {
            Artwork(
                uri = artwork,
                modifier = Modifier.size(76.dp),
                cornerRadius = 15.dp,
            )
        } else {
            Box(
                modifier = Modifier
                    .size(76.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .background(scheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                RecordSleeve(seed,Modifier.fillMaxSize(),symbol=true)
                Image(
                    imageVector = fallbackIcon,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    colorFilter = ColorFilter.tint(androidx.compose.ui.graphics.Color.White),
                )
            }
        }
    }
}

@Composable
private fun CloudLibraryTabsCard(
    model: AuraViewModel, source: String, owner: String,
    loggedIn: Boolean,
    loginPrompt: String,
    onLogin: () -> Unit,
    createdPlaylists: List<CloudPlaylist>,
    collectedPlaylists: List<CloudPlaylist>,
    savedAlbums: List<CatalogAlbum>,
    playlistsLoading: Boolean,
    playlistsFailed: Boolean,
    playlistsHasMore: Boolean,
    onLoadMorePlaylists: () -> Unit,
    albumsLoading: Boolean,
    albumsFailed: Boolean,
    albumsHasMore: Boolean,
    onLoadMoreAlbums: () -> Unit,
    onOpenPlaylist: (CloudPlaylist) -> Unit,
    onOpenAlbum: (CatalogAlbum) -> Unit,
    modifier: Modifier = Modifier,
    recentPage: (() -> Unit)? = null,
    emptyPlaylistMessage: String = tr("no_cloud_playlists", "暂无歌单"),
) {
    val pins = remember(model.history.revision) { model.history.pins() }
    fun pinKey(playlist: CloudPlaylist) = btm.m.auraplayer.data.cloudPinKey(source, owner, playlist.id.toString())
    val tabs = listOf(
        tr("created_playlists", "自建歌单"),
        tr("collected_playlists", "收藏歌单"),
        tr("saved_albums", "收藏专辑"),
    ) + if(recentPage!=null) listOf("最近播放") else emptyList()
    LibraryPager(tabs, modifier) { page ->
        if (page==3 && recentPage!=null) {
            val recents=platformSongs(model,source,true)
            Preference("最近播放", "此设备 · ${recents.size} 首 · 查看全部",onClick=recentPage)
            if(recents.isEmpty()) Preference("暂无播放记录", "播放 QQ 音乐后会同步显示在首页和全部平台",false) {}
            val visible=recents.take(6)
            visible.forEachIndexed { index, song -> SongRow(song,model,onClick={model.playInOrder(visible,index)}) }
        } else if (!loggedIn) {
            Preference(loginPrompt, onClick = onLogin)
        } else {
            when (page) {
                0 -> {
                    val visibleRows = createdPlaylists.filterNot { model.history.playlistHidden(model.playlistRef(it)) }
                    visibleRows.sortedByDescending { pinKey(it) in pins }.forEach { playlist ->
                        PinnedPlaylistRow(model, pinKey(playlist), pins, playlist.name,
                            model.playlistSummary(model.playlistRef(playlist),playlist.count), ref = model.playlistRef(playlist), leading = {
                                Artwork(model.shelf(model.playlistRef(playlist),playlist.count,playlist.artwork).art, Modifier.padding(end = 12.dp).size(48.dp), cornerRadius = ListArtworkCornerRadius)
                            }) { onOpenPlaylist(playlist) }
                    }
                    if (visibleRows.isEmpty() && !playlistsLoading) {
                        Text(
                            emptyPlaylistMessage,
                            Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    if (playlistsHasMore || playlistsLoading || playlistsFailed) {
                        CloudPagingFooter(playlistsLoading, playlistsFailed, onLoadMorePlaylists)
                    }
                }
                1 -> {
                    val visibleRows = collectedPlaylists.filterNot { model.history.playlistHidden(model.playlistRef(it)) }
                    visibleRows.sortedByDescending { pinKey(it) in pins }.forEach { playlist ->
                        PinnedPlaylistRow(model, pinKey(playlist), pins, playlist.name,
                            model.playlistSummary(model.playlistRef(playlist),playlist.count), ref = model.playlistRef(playlist), leading = {
                                Artwork(model.shelf(model.playlistRef(playlist),playlist.count,playlist.artwork).art, Modifier.padding(end = 12.dp).size(48.dp), cornerRadius = ListArtworkCornerRadius)
                            }) { onOpenPlaylist(playlist) }
                    }
                    if (visibleRows.isEmpty() && !playlistsLoading) {
                        Text(
                            tr("no_collected_playlists", "暂无收藏歌单"),
                            Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    if (playlistsHasMore || playlistsLoading || playlistsFailed) {
                        CloudPagingFooter(playlistsLoading, playlistsFailed, onLoadMorePlaylists)
                    }
                }
                else -> {
                    savedAlbums.forEach { album ->
                        ArrowPreference(
                            title = album.title,
                            summary = album.artist,
                            onClick = { onOpenAlbum(album) },
                            startAction = {
                                Artwork(
                                    album.artwork,
                                    Modifier.padding(end = 12.dp).size(48.dp),
                                    cornerRadius = ListArtworkCornerRadius,
                                )
                            },
                        )
                    }
                    if (savedAlbums.isEmpty() && !albumsLoading) {
                        Text(
                            tr("no_saved_albums", "暂无收藏的专辑"),
                            Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    if (albumsHasMore || albumsLoading || albumsFailed) {
                        CloudPagingFooter(albumsLoading, albumsFailed, onLoadMoreAlbums)
                    }
                }
            }
        }
    }
}

@Composable
internal fun LibraryPager(tabs: List<String>, modifier: Modifier, content: @Composable (Int) -> Unit) {
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { tabs.size })
    val scope = rememberCoroutineScope()
    val chipRequesters = remember(tabs.size) { List(tabs.size) { BringIntoViewRequester() } }
    LaunchedEffect(pagerState, chipRequesters) {
        snapshotFlow { pagerState.settledPage }.drop(1).collectLatest { page ->
            chipRequesters.getOrNull(page)?.bringIntoView()
        }
    }

    SeamlessCard(modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp)) {
            AuraMochiTheme {
                MochiChipGroup(modifier = Modifier.fillMaxWidth().selectableGroup()) {
                    tabs.forEachIndexed { index, label ->
                        MochiChip(
                            label = label,
                            selected = pagerState.currentPage == index,
                            modifier = Modifier.bringIntoViewRequester(chipRequesters[index]),
                            onClick = {
                                if (pagerState.targetPage != index) {
                                    scope.launch { pagerState.animateScrollToPage(index) }
                                }
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            HorizontalPager(
                state = pagerState,
                verticalAlignment = Alignment.Top,
                modifier = Modifier.fillMaxWidth(),
            ) { page ->
                Column(Modifier.fillMaxWidth()) {
                    if (page in tabs.indices) content(page)
                }
            }
        }
    }
}

@Composable
internal fun CloudFollowsPage(model: AuraViewModel, padding: PaddingValues) {
    val user = model.account?.takeIf { model.cloudEnabled } ?: return
    val follows = remember(user.userId) { mutableStateListOf<CloudFollow>() }
    var offset by remember(user.userId) { mutableIntStateOf(0) }
    var hasMore by remember(user.userId) { mutableStateOf(true) }
    var loading by remember(user.userId) { mutableStateOf(true) }
    var failed by remember(user.userId) { mutableStateOf(false) }
    var request by remember(user.userId) { mutableIntStateOf(0) }
    LaunchedEffect(user.userId, request) {
        loading = true
        failed = false
        val page = cloudSection { model.app.api.follows(user.userId, offset) }
        if (page == null) failed = true
        else {
            val existing = follows.mapTo(hashSetOf()) { it.userId }
            follows.addAll(page.items.filter { existing.add(it.userId) })
            offset = page.nextOffset
            hasMore = page.hasMore
        }
        loading = false
    }
    val listState = rememberLazyListState()
    var wasEmpty by remember(user.userId) { mutableStateOf(follows.isEmpty()) }
    LaunchedEffect(follows.isEmpty()) {
        if (wasEmpty && follows.isNotEmpty() && listState.firstVisibleItemIndex > 0) {
            listState.scrollToItem(0)
        }
        wasEmpty = follows.isEmpty()
    }
    LazyColumn(pageContentModifier(), state = listState, contentPadding = padding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(follows, key = { it.userId }) { follow ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Artwork(follow.avatar, Modifier.size(46.dp), circular = true)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(follow.nickname, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (follow.signature.isNotBlank()) Text(
                        follow.signature,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (loading || failed || hasMore) item(if (follows.isEmpty()) "initial_more" else "more") {
            CloudPagingFooter(loading, failed) { if (!loading) request++ }
        } else if (follows.isEmpty()) item("empty") {
            Text(tr("no_follows", "暂无关注"), color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
    }
}

/** QQ Music section of the Cloud tab: account/service entry, quick cards, Neutral Pills library card, then recommendations. */
private fun androidx.compose.foundation.lazy.LazyListScope.qqSection(
    model: AuraViewModel,
    showVipLevel: Boolean,
    pageMargin: androidx.compose.ui.unit.Dp,
    loginQq: () -> Unit,
    openQqPurchased: () -> Unit,
    openCharts: () -> Unit,
    openQqLikes: () -> Unit,
    openQqRecent: () -> Unit,
) {
    val qqUser = model.qqAccount
    val hasUser = qqUser != null || model.app.qqUin.isNotBlank() || model.app.qqCookie.isNotBlank()
    val likedQqPlaylist = model.qqPlaylists.firstOrNull { it.specialType == 5 && !model.history.playlistHidden(model.playlistRef(it)) }
    val qqOwnerId = qqUser?.userId ?: model.app.qq.userUin().toLongOrNull() ?: 0L
    val createdQqPlaylists = model.qqPlaylists.filter {
        it.id != likedQqPlaylist?.id && (qqOwnerId <= 0L || it.creatorId == qqOwnerId)
    }
    val collectedQqPlaylists = model.qqPlaylists.filter {
        it.id != likedQqPlaylist?.id && qqOwnerId > 0L && it.creatorId != qqOwnerId
    }

    item("qq_account") {
        CloudAccountHeaderCard(
            avatar = qqAccountAvatar(qqUser),
            name = qqUser?.nickname ?: tr("qq_music", "QQ音乐"),
            idLabel = qqUser?.takeIf { it.userId > 0L }?.let { "QQ ${it.userId}" }.orEmpty(),
            vipInfo = model.platformVip("qq") ?: CloudVipInfo(),
            showVipLevel = showVipLevel,
            modifier = Modifier.padding(horizontal = pageMargin),
            onClick = loginQq,
        )
    }
    item("qq_quick_cards") {
        val recent = platformSongs(model,"qq",true)
        val localLikes=remember(model.history.revision,model.cloudEnabled) { model.localLikes("qq") }
        val preview = likedQqPlaylist?.let { model.likesPreview(it) }
        val qqCards = listOf(
            CloudQuickCardData(
                key = "qq_liked", title = model.history.playlistName(likedQqPlaylist?.let { model.playlistRef(it) }, "我的喜欢"),
                count = if(preview==null) localLikes.size else preview.count, partial = preview?.partial == true,
                artwork = preview?.art ?: localLikes.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty(),
                fallbackIcon = MiuixIcons.Symbol.Music1.toImageVector(),
                playable = localLikes.isNotEmpty() || likedQqPlaylist!=null,
                onClick = { if (likedQqPlaylist != null) model.openCloudPlaylist(likedQqPlaylist) else openQqLikes() },
                onPlay = { when {
                    likedQqPlaylist!=null -> model.playCloudPlaylist(likedQqPlaylist)
                    localLikes.isNotEmpty() -> model.play(localLikes)
                    else -> openQqLikes()
                } },
            ),
            CloudQuickCardData("qq_recent", "最近播放", recent.size, recent.firstOrNull()?.artwork.orEmpty(),
                MiuixIcons.Symbol.Notes.toImageVector(), recent.isNotEmpty(), openQqRecent,
                { if (recent.isNotEmpty()) model.play(recent) else openQqRecent() }),
            CloudQuickCardData(
                key = "qq_charts",
                title = tr("charts", "排行榜"),
                count = null,
                artwork = model.qqCharts.firstOrNull()?.charts?.firstOrNull()?.playlist?.artwork.orEmpty(),
                fallbackIcon = MiuixIcons.Symbol.Notes.toImageVector(),
                playable = false,
                onClick = openCharts,
            ),
            CloudQuickCardData(
                key = "qq_purchased",
                title = tr("purchased_music", "已购"),
                count = (model.qqPurchasedAlbums.size + model.qqPurchasedSongs.size).takeIf { it > 0 },
                artwork = model.qqPurchasedAlbums.firstOrNull()?.artwork?.takeIf { it.isNotBlank() }
                    ?: model.qqPurchasedSongs.firstOrNull()?.artwork.orEmpty(),
                fallbackIcon = MiuixIcons.Symbol.Album1.toImageVector(),
                playable = true,
                onClick = { if (!hasUser) loginQq() else openQqPurchased() },
                onPlay = {
                    when {
                        !hasUser -> loginQq()
                        model.qqPurchasedSongs.isNotEmpty() -> model.play(model.qqPurchasedSongs, 0)
                        model.qqPurchasedAlbums.isNotEmpty() -> model.openCatalogAlbum(model.qqPurchasedAlbums.first().toCatalogAlbum())
                        else -> openQqPurchased()
                    }
                },
            ),
        )
        CloudQuickAccessRow(qqCards, PaddingValues(horizontal = pageMargin))
    }
    item("qq_continue") { Box(Modifier.padding(horizontal=pageMargin)) {
        ContinueListening(model,platformSongs(model,"qq",true),openQqRecent)
    } }
    item("qq_library_card") {
        CloudLibraryTabsCard(
            loggedIn = hasUser,
            loginPrompt = tr("qq_login_required", "请先登录 QQ音乐"),
            onLogin = loginQq,
            model = model, source = "qq", owner = qqOwnerId.toString(),
            createdPlaylists = createdQqPlaylists,
            collectedPlaylists = collectedQqPlaylists,
            savedAlbums = model.qqSubscribedAlbums,
            playlistsLoading = model.qqLoading,
            playlistsFailed = model.qqFailed,
            playlistsHasMore = false,
            onLoadMorePlaylists = model::refreshQq,
            albumsLoading = model.qqLoading,
            albumsFailed = false,
            albumsHasMore = false,
            onLoadMoreAlbums = model::refreshQq,
            onOpenPlaylist = model::openCloudPlaylist,
            onOpenAlbum = model::openCatalogAlbum,
            modifier = Modifier.padding(horizontal = pageMargin),
            recentPage = openQqRecent,
            emptyPlaylistMessage = if (model.qqFailed) model.qqMessage else tr("no_qq_playlists", "暂无 QQ音乐 歌单"),
        )
    }
    if (model.qqRecommended.isNotEmpty()) item("qq_recommended") {
        Box(Modifier.padding(horizontal = pageMargin)) {
            Group(tr("recommended_playlists", "推荐歌单")) {
                model.qqRecommended.take(12).forEach { playlist ->
                    ArrowPreference(
                        title = playlist.name,
                        summary = if (playlist.count > 0) "${playlist.count} ${tr("song_count", "首歌曲")}" else null,
                        onClick = { model.openCloudPlaylist(playlist) },
                        startAction = {
                            Artwork(
                                playlist.artwork,
                                Modifier.padding(end = 12.dp).size(48.dp),
                                cornerRadius = ListArtworkCornerRadius,
                            )
                        },
                    )
                }
            }
        }
    }
}

internal fun searchCategoryLabel(category: SearchCategory): String = when (category) {
    SearchCategory.ALL -> tr("search_all", "综合")
    SearchCategory.SONG -> tr("search_song", "单曲")
    SearchCategory.ALBUM -> tr("albums", "专辑")
    SearchCategory.ARTIST -> tr("artists", "艺术家")
    SearchCategory.LYRICS -> tr("lyrics", "歌词")
    SearchCategory.VOICE -> tr("search_voice", "声音")
    SearchCategory.BLOG -> tr("search_blog", "博客")
    SearchCategory.PLAYLIST -> "歌单"
    SearchCategory.MV -> "MV"
}


@Composable
private fun AuraViewModel.likesPreview(row: CloudPlaylist): btm.m.auraplayer.data.ShelfPreview {
    val ref = playlistRef(row)
    val preview = shelf(ref, row.count, row.artwork)
    LaunchedEffect(ref, row.count, cloudEnabled) {
        if (ref == null || !cloudEnabled || (!preview.partial && preview.art.isNotBlank())) return@LaunchedEffect
        val page = try {
            if (ref.platform == "qq") app.qq.playlistSongs(row.id) else app.api.playlistSongs(row.id)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { return@LaunchedEffect }
        if (playlistRef(row) != ref || !cloudEnabled) return@LaunchedEffect
        if (page.hasMore && !shelf(ref,row.count,row.artwork).partial) return@LaunchedEffect
        rememberSize(ref,btm.m.auraplayer.data.PlaylistSize(page.total ?: row.count,page.items.size,!page.hasMore,row.count))
        recordLikes(ref,page.items,!page.hasMore)
    }
    return preview
}
