package btm.m.auraplayer.ui.player

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import kotlinx.coroutines.sync.withPermit
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.isCatalog
import btm.m.auraplayer.R
import btm.m.auraplayer.data.*
import btm.m.auraplayer.ui.*
import com.kyant.backdrop.Backdrop
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AddFolder
import top.yukonga.miuix.kmp.icon.symbol.Album2
import top.yukonga.miuix.kmp.icon.symbol.ContactsCircle
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.File
import top.yukonga.miuix.kmp.icon.symbol.Hide
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.Layers
import top.yukonga.miuix.kmp.icon.symbol.Merge
import top.yukonga.miuix.kmp.icon.symbol.Messages
import top.yukonga.miuix.kmp.icon.symbol.Playlist
import top.yukonga.miuix.kmp.icon.symbol.UploadCloud
import top.yukonga.miuix.kmp.icon.symbol.Video
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text as MochiText

internal data class SongActionRequest(val song: Song, val backdrop: Backdrop?, val remove: (() -> Unit)? = null)
internal val LocalSongActions = staticCompositionLocalOf<(SongActionRequest) -> Unit> { {} }
internal val LocalOpenTagEditor = staticCompositionLocalOf<(Song) -> Unit> { {} }

@Composable
internal fun SongActionsSheet(model: AuraViewModel, request: SongActionRequest, show: Boolean,
                              dismiss: () -> Unit, onDismissFinished: () -> Unit,
                              openPage: (String) -> Unit = {}) {
    val song = request.song
    val isWorkshop = song.workshopPluginId != null
    val showCloudUpload = !song.cloud && !isWorkshop && model.showLocalCloudUpload
    val editTags = LocalOpenTagEditor.current
    val expressive = if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        LocalAuraExpressiveScheme.current?.toPlayerExpressiveColors()
    } else null
    var artists by remember(song.key) { mutableStateOf(song.creditedArtists()) }
    var playlistOpen by remember(song.key) { mutableStateOf(false) }
    var playlistMounted by remember(song.key) { mutableStateOf(false) }
    var audioInfoOpen by remember(song.key) { mutableStateOf(false) }
    val collectionTargets = model.songCollectionTargets(song)
    var collectionChoice by remember(song.key, collectionTargets) { mutableStateOf<Pair<SongCollectionTarget, Boolean>?>(null) }
    var blockConfirmOpen by remember(song.key) { mutableStateOf(false) }
    LaunchedEffect(show) {
        if (!show) {
            audioInfoOpen = false
            blockConfirmOpen = false
            collectionChoice = null
        }
    }
    LaunchedEffect(song.key) { artists = model.resolveSongArtists(song) }
    val historyRevision = model.history.revision
    val favorite = model.isFavorite(song)
    AuraActionSheet(
        show = show,
        onDismissRequest = dismiss,
        onDismissFinished = onDismissFinished,
        initiallyExpanded = true,
        contentPadding = PaddingValues(top = 20.dp, bottom = 12.dp),
        spaceShortContent = true,
        containerColor = expressive?.surfaceContainerLow ?: Color.Unspecified,
        dismissEnabled = !model.downloadBusy && !playlistOpen && !audioInfoOpen && !blockConfirmOpen,
        enableDropdownNavigation = true,
        compactControls = true,
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SheetSongHeader(song, expressive) {
                PlayerButton(
                    icon = if (favorite) R.drawable.ic_player_favorite_on else R.drawable.ic_player_favorite,
                    label = if (favorite) tr("unfavorite", "取消收藏") else tr("favorite", "收藏"),
                    color = expressive?.onSurface ?: sheetForeground(),
                    iconSize = 32.dp,
                    touchSize = 48.dp,
                    onClick = { model.toggleFavorite(song) },
                )
            }
            SheetActionCard(expressive) {
                DownloadActions(model,song,show,expressive,dismiss)
                SheetActionRow(MiuixIcons.Symbol.Layers.toImageVector(), tr("play_next", "下一首播放"),
                    expressive = expressive) { model.enqueueNext(song); dismiss() }
                SheetActionRow(MiuixIcons.Symbol.Playlist.toImageVector(), tr("add_to_queue", "添加到播放队列"),
                    expressive = expressive) { model.enqueue(song); dismiss() }
                SheetActionRow(MiuixIcons.Symbol.AddFolder.toImageVector(), tr("add_to_playlist", "收藏到歌单"),
                    expressive = expressive) { playlistMounted = true; playlistOpen = true }
                InterestAction(model, song, expressive)
                if (showCloudUpload) {
                    SheetActionRow(
                        MiuixIcons.Symbol.UploadCloud.toImageVector(),
                        tr("netease_cloud_upload", "上传到音乐云盘"),
                        enabled = model.neteaseCloudUploadProgress == null,
                        expressive = expressive,
                    ) {
                        model.uploadLocalSongsToNetease(listOf(song))
                        dismiss()
                    }
                }
                request.remove?.let { remove ->
                    SheetActionRow(MiuixIcons.Symbol.Delete.toImageVector(), tr("remove_from_playlist", "从歌单移除"),
                        expressive = expressive) { remove(); dismiss() }
                }
            }
            SheetActionCard(expressive) {
                SheetActionRow(MiuixIcons.Symbol.Album2.toImageVector(), tr("album", "专辑"), song.albumCaption, song.canBrowseRelease(false),
                    expressive = expressive) { model.openSongAlbum(song); dismiss() }
                if (artists.size > 1) SheetDropdown(MiuixIcons.Symbol.ContactsCircle.toImageVector(), tr("artist", "艺术家"), song.artist,
                    DropdownEntry(artists.map { artist -> DropdownItem(artist.name, enabled = song.canBrowseRelease(true, artist),
                        icon = { Artwork(artist.artwork, it.size(30.dp), circular = true) },
                        onClick = { model.openSongArtist(song, artist); dismiss() }) }), expressive = expressive)
                else SheetActionRow(MiuixIcons.Symbol.ContactsCircle.toImageVector(), tr("artist", "艺术家"), song.artist, song.canBrowseRelease(true),
                    expressive = expressive) { model.openSongArtist(song); dismiss() }
                if (collectionTargets.isNotEmpty()) {
                    val verb = if (song.provider == KG) "关注" else "收藏"
                    SheetDropdown(MiuixIcons.Symbol.UploadCloud.toImageVector(), "${cloudPlaylistPlatformName(song.provider)}云端$verb",
                        if (song.provider == KG) "艺人" else "专辑或艺人",
                        DropdownEntry(collectionTargets.flatMap { target ->
                            val kind = if (target.kind == CollectionKind.ALBUM) "专辑" else "艺人"
                            listOf(true, false).map { on ->
                                val action = if (on) verb else "取消$verb"
                                DropdownItem("$action$kind · ${target.label}", onClick = { collectionChoice = target to on })
                            }
                        }), expressive = expressive)
                }
                if (song.cloud) {
                    if (!song.isCatalog) SheetActionRow(
                        MiuixIcons.Symbol.Merge.toImageVector(),
                        tr("production_team", "制作团队"),
                        expressive = expressive,
                    ) {
                        model.rememberSongForCredits(song)
                        dismiss()
                        openPage(songCreditsRoute(song))
                    }
                    if (model.settings.value.commentsEnabled && CommentsClient.supports(song)) SheetActionRow(
                        MiuixIcons.Symbol.Messages.toImageVector(),
                        tr("view_comments", "查看评论"),
                        expressive = expressive,
                    ) {
                        model.rememberSongForComments(song)
                        dismiss()
                        openPage(songCommentsRoute(song))
                    }
                    if (model.canOpenMv(song)) SheetActionRow(
                        MiuixIcons.Symbol.Video.toImageVector(),
                        tr("mv_play", "播放 MV"),
                        expressive = expressive,
                    ) {
                        model.rememberSongForMv(song)
                        dismiss()
                        openPage(mvRoute(song))
                    }
                } else {
                    if (!isWorkshop) {
                        SheetActionRow(MiuixIcons.Symbol.File.toImageVector(), tr("tag_editor", "标签编辑器"),
                            expressive = expressive) { dismiss(); editTags(song) }
                    }
                    SheetActionRow(MiuixIcons.Symbol.Info.toImageVector(), tr("audio_info", "音频信息"),
                        expressive = expressive) { audioInfoOpen = true }
                }
            }
            if (!song.cloud) {
                SheetActionCard(expressive) {
                    SheetActionRow(
                        icon = MiuixIcons.Symbol.Hide.toImageVector(),
                        title = tr("block_song", "屏蔽该歌曲"),
                        expressive = expressive,
                        destructive = true,
                        onClick = { blockConfirmOpen = true },
                    )
                }
            }
            SheetActionCard(expressive) {
                MochiSheetListRow(
                    title = tr("view_lyrics", "查看歌词"),
                    leading = { ui.feice.mochi.icons.MochiIonicon("reader", style = ui.feice.mochi.icons.MochiIconStyle.Filled, tint = ui.feice.mochi.theme.MochiTheme.colorScheme.onSurface) },
                    onClick = {
                        model.rememberSongForLyrics(song)
                        dismiss()
                        openPage(btm.m.auraplayer.ui.lyricReaderRoute(song))
                    },
                )
            }
        }
    }
    collectionChoice?.let { (target, on) ->
        val verb = if (target.provider == KG) "关注" else "收藏"
        val action = if (on) verb else "取消$verb"
        val kind = if (target.kind == CollectionKind.ALBUM) "专辑" else "艺人"
        AuraConfirmationDialog(
            show = show, title = "$action$kind「${target.label}」？",
            summary = "将修改${cloudPlaylistPlatformName(target.provider)}账号中的${verb}状态。",
            confirmLabel = action, destructive = !on, onDismissRequest = { collectionChoice = null }
        ) {
            collectionChoice = null
            model.collectSongItem(song, target, on)
        }
    }
    if (playlistMounted) SongPlaylistPicker(model, song, playlistOpen,
        dismiss = { playlistOpen = false }, onDismissFinished = { playlistMounted = false })
    if (!song.cloud) {
        AudioInfoDialog(
            song = song,
            show = show && audioInfoOpen,
            playingFormat = model.audioFormat.takeIf { model.current?.key == song.key },
            onDismissRequest = { audioInfoOpen = false },
        )
        AuraConfirmationDialog(
            show = show && blockConfirmOpen,
            title = tr("block_song_confirm_title", "屏蔽该歌曲？"),
            summary = tr(
                "block_song_confirm_summary",
                "屏蔽后，「%s」将不会在本地音乐库中显示，你可以在“设置 - 音频 - 扫描 - 已屏蔽的歌曲”中随时取消屏蔽。",
            ).format(song.title.ifBlank { tr("unknown_title", "未命名歌曲") }),
            confirmLabel = tr("block_song_confirm_action", "屏蔽"),
            destructive = true,
            onDismissRequest = { blockConfirmOpen = false },
            onConfirm = {
                blockConfirmOpen = false
                model.blockSong(song)
                dismiss()
            },
        )
    }
}

@Composable
internal fun SongPlaylistPicker(model: AuraViewModel, song: Song, show: Boolean,
                               dismiss: () -> Unit, onDismissFinished: () -> Unit) {
    val revision = model.history.revision
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var createOpen by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val writePlatform = remember(song) { song.playlistWritePlatform() }
    var cloudCreatePlatform by remember { mutableStateOf<String?>(null) }
    var cloudName by remember { mutableStateOf("") }
    AuraActionSheet(
        show = show,
        title = tr("add_to_playlist", "收藏到歌单"),
        onDismissRequest = dismiss,
        onDismissFinished = onDismissFinished,
        dismissEnabled = !busy && !createOpen,
        initiallyExpanded = true,
        contentPadding = PaddingValues(top = 20.dp, bottom = 12.dp),
        spaceShortContent = true,
    ) {
        val secondary = MiuixTheme.colorScheme.onSurfaceVariantSummary
        val rowMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
        val playlists = remember(revision) { model.history.playlists() }
        SheetActionCard() {
            MochiSheetListRow(title = tr("new_playlist", "新建歌单"), subtitle = "仅保存在本机",
                chevron = true, enabled = !busy, onClick = { createOpen = true })
            for (platform in model.cloudPlaylistCreatePlatforms().filter { it == writePlatform }) {
                MochiSheetListRow(title = cloudPlaylistCreateTitle(platform),
                    subtitle = cloudPlaylistCreateHint(platform),
                    chevron = true, enabled = !busy, onClick = { cloudName = ""; cloudCreatePlatform = platform })
            }
            for (playlist in playlists) {
                val exists = song.key in playlist.songKeys
                MochiSheetListRow(title = playlist.name, subtitle = "本地歌单 · ${playlist.songKeys.size} 首",
                    leading = {
                        val art = remember(playlist, revision, model.songs) {
                            model.localPlaylistTracks(playlist).firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty()
                        }
                        Artwork(art, Modifier.size(36.dp), cornerRadius = ListArtworkCornerRadius)
                    }, leadingSize = 36.dp,
                    checked = exists, enabled = !busy && !exists, onClick = {
                        model.addSongsToLocalPlaylist(playlist.id, listOf(song))
                        dismiss()
                    })
            }
        }
        val coverSlots = remember { kotlinx.coroutines.sync.Semaphore(2) }
        val targets = model.playlistTargets().groupBy { it.ref.platform }
        if (targets.isNotEmpty()) {
            val hint = when {
                targets[writePlatform]?.any { model.canWriteCloudPlaylist(it.ref) } == true ->
                    tr("playlist_cloud_write_hint_on", "云端自动写入已开启 · 对可写自建歌单的添加/移除会同时写入平台云端（「我喜欢」除外）")
                else -> tr("playlist_cloud_write_hint", "本地与云端合并 · 添加或移除仅对本机生效，不修改平台歌单")
            }
            Text(hint, Modifier.padding(rowMargin), color = secondary)
            SheetActionCard() {
                for ((provider, lists) in targets) {
                    val showing = expanded == provider
                    MochiSheetListRow(title = sourceLabel(provider), value = if (showing) "收起" else "${lists.size} 个歌单",
                        chevron = !showing, enabled = !busy, onClick = { expanded = if (showing) null else provider })
                    if (showing) {
                        for (row in lists) {
                            key(row.ref) {
                            val added = model.localMember(row.ref, song)
                            val scope = if (writePlatform == provider && model.canWriteCloudPlaylist(row.ref)) "本机与云端" else "仅本机"
                            MochiSheetListRow(title = row.name,
                                subtitle = if (added) "$scope · 点按移除" else "$scope · ${model.playlistSummary(row.ref, row.count)}",
                                checked = added, enabled = !busy,
                                leading = {
                                    val account = if (provider in catalogSources) model.catalogAccount(provider) else null
                                    val epoch = account?.loginEpoch
                                    val list = account?.profile?.lists?.firstOrNull { it.key == row.ref.remote }
                                    val art by produceState(row.artwork, row, epoch, account?.revision, show, model.cloudEnabled, revision) {
                                        value = row.artwork
                                        if (!show || !model.cloudEnabled) return@produceState
                                        if (value.isBlank()) {
                                            val keys = model.history.additions(row.ref)
                                            if (keys.isNotEmpty()) value = model.localPlaylistTracks(LocalPlaylist("", "", keys))
                                                .firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty()
                                        }
                                        if (account == null || list == null || (list.count == 0 && provider != QS) ||
                                            (value.isNotBlank() && !list.liked && provider != KW && provider != QS)) return@produceState
                                        val artRows = coverSlots.withPermit {
                                            if (account.profile?.id != row.ref.owner || account.loginEpoch != epoch) emptyList()
                                            else loadSection { account.tracks(list,0).items }
                                        }
                                        if (account.profile?.id == row.ref.owner && account.loginEpoch == epoch && model.cloudEnabled)
                                            value = pickerCover(value, artRows)
                                    }
                                    val image = model.shelf(row.ref,row.count,art).art
                                    key(row.ref,image) { Artwork(image, Modifier.size(36.dp), cornerRadius = ListArtworkCornerRadius) }
                                },
                                leadingSize = 36.dp, onClick = {
                                    if (model.toggleLocalAddition(row.ref, song)) dismiss() else failed = true
                                })
                            }
                        }
                        if (provider == "netease" && (model.cloudPlaylistsHasMore || model.cloudPlaylistsFailed || model.cloudPlaylistsLoading)) {
                            CloudPagingFooter(model.cloudPlaylistsLoading, model.cloudPlaylistsFailed, model::loadMoreCloudPlaylists)
                        }
                    }
                }
            }
        }
        if (busy) Text(tr("saving", "正在保存…"), Modifier.padding(rowMargin), color = secondary)
        if (failed) Text(tr("playlist_add_failed", "添加失败，请点击歌单重试"), Modifier.padding(rowMargin), color = MiuixTheme.colorScheme.error)
    }
    PlaylistNameSheet(createOpen, name, { name = it }, onDismissRequest = { createOpen = false }) {
        model.createLocalPlaylistWithSongs(name, listOf(song))
        createOpen = false
        dismiss()
    }
    cloudCreatePlatform?.let { platform ->
        AuraInputSheet(
            show = true,
            title = cloudPlaylistCreateTitle(platform),
            summary = cloudPlaylistCreateHint(platform),
            onDismissRequest = { cloudCreatePlatform = null },
            onConfirm = {
                val target = cloudName.trim()
                if (target.isNotEmpty()) {
                    busy = true
                    val done: (Boolean) -> Unit = { ok ->
                        busy = false
                        if (ok) {
                            Toast.makeText(context, tr("cloud_playlist_created", "已创建云端歌单"), Toast.LENGTH_SHORT).show()
                            cloudCreatePlatform = null
                            dismiss()
                        } else failed = true
                    }
                    model.createCloudPlaylistForPlatform(platform, target, listOf(song), done)
                }
            },
            confirmEnabled = cloudName.trim().isNotEmpty() && !busy,
            confirmLabel = tr("create", "创建"),
        ) { MochiFormField(cloudName, { cloudName = it }, label = tr("playlist_name", "歌单名称"), singleLine = true) }
    }
}
