// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.CloudPlaylistContent
import btm.m.auraplayer.data.Song
import btm.m.auraplayer.data.*
import btm.m.auraplayer.data.SongSort
import btm.m.auraplayer.data.isQq
import btm.m.auraplayer.data.qqMid
import btm.m.auraplayer.data.netease
import btm.m.auraplayer.download.MusicDownloads
import btm.m.auraplayer.playback.CloudQuality
import btm.m.auraplayer.playback.StreamQuality
import btm.m.auraplayer.ui.player.SheetActionCard
import btm.m.auraplayer.ui.player.SheetActionRow
import btm.m.auraplayer.ui.player.SheetCardRowPadding
import btm.m.auraplayer.ui.player.cloudDownloadText
import btm.m.auraplayer.ui.player.qualityName
import btm.m.auraplayer.ui.player.sheetForeground
import kotlinx.coroutines.CancellationException
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.AddCircle
import top.yukonga.miuix.kmp.icon.symbol.AddFolder
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.ConvertFile
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Download
import top.yukonga.miuix.kmp.icon.symbol.Hide
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.SelectAll
import top.yukonga.miuix.kmp.icon.symbol.UploadCloud
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text as MochiText

@Composable
internal fun SongMultiSelectFloatingToolbar(
    visible: Boolean,
    hasTracks: Boolean,
    selectedCount: Int,
    showDownload: Boolean,
    downloadEnabled: Boolean,
    showDelete: Boolean,
    deleteAsHide: Boolean = false,
    busy: Boolean,
    bottomPadding: Dp,
    onSelectAll: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onAddToQueue: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onClose: () -> Unit,
    onUpload: (() -> Unit)? = null,
    uploadEnabled: Boolean = false,
) {
    Box(Modifier.padding(bottom = bottomPadding)) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(180)) + scaleIn(tween(220), initialScale = .86f),
            exit = fadeOut(tween(140)) + scaleOut(tween(160), targetScale = .9f),
        ) {
            GlassLyricFloatingToolbar {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        enabled = hasTracks && !busy,
                        onClick = onSelectAll,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            MiuixIcons.Symbol.SelectAll.toImageVector(),
                            tr("select_all", "全选"),
                            Modifier.size(24.dp),
                        )
                    }
                    if (showDownload) {
                        IconButton(
                            enabled = downloadEnabled && !busy,
                            onClick = onDownload,
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                MiuixIcons.Symbol.Download.toImageVector(),
                                tr("download", "下载"),
                                Modifier.size(24.dp),
                            )
                        }
                    }
                    if (showDelete) {
                        IconButton(
                            enabled = selectedCount > 0 && !busy,
                            onClick = onDelete,
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                if (deleteAsHide) MiuixIcons.Symbol.Hide.toImageVector() else MiuixIcons.Symbol.Delete.toImageVector(),
                                if (deleteAsHide) tr("block_song", "屏蔽该歌曲") else tr("delete", "删除"),
                                Modifier.size(24.dp),
                                tint = if (selectedCount > 0 && !busy) {
                                    Color(0xFFD32F2F)
                                } else {
                                    Color(0xFFD32F2F).copy(alpha = 0.38f)
                                },
                            )
                        }
                    }
                    IconButton(
                        enabled = selectedCount > 0 && !busy,
                        onClick = onAddToQueue,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            MiuixIcons.Symbol.AddCircle.toImageVector(),
                            tr("add_to_queue", "添加到播放队列"),
                            Modifier.size(24.dp),
                        )
                    }
                    IconButton(
                        enabled = selectedCount > 0 && !busy,
                        onClick = onAddToPlaylist,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            MiuixIcons.Symbol.AddFolder.toImageVector(),
                            tr("add_to_playlist", "收藏到歌单"),
                            Modifier.size(24.dp),
                        )
                    }
                    if (onUpload != null) {
                        IconButton(
                            enabled = uploadEnabled && !busy,
                            onClick = onUpload,
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                MiuixIcons.Symbol.UploadCloud.toImageVector(),
                                tr("netease_cloud_upload", "上传到音乐云盘"),
                                Modifier.size(24.dp),
                            )
                        }
                    }
                    IconButton(
                        enabled = !busy,
                        onClick = onClose,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            MiuixIcons.Symbol.Close1.toImageVector(),
                            tr("close", "关闭"),
                            Modifier.size(24.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun BatchDeleteConfirmDialog(
    show: Boolean,
    title: String,
    summary: String,
    confirmLabel: String,
    busy: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    WindowDialog(
        show = show,
        title = title,
        summary = summary,
        dismissEnabled = !busy,
        onDismissRequest = onDismiss,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MochiButton(
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
                enabled = !busy,
                style = MochiButtonStyle.Tonal,
            ) { MochiText(tr("cancel", "取消")) }
            MochiButton(
                onClick = onConfirm,
                modifier = Modifier.weight(1f),
                enabled = !busy,
                style = MochiButtonStyle.Filled,
            ) {
                MochiText(if (busy) tr("saving", "正在保存…") else confirmLabel)
            }
        }
    }
}

@Composable
internal fun BatchDownloadQualitySheet(
    model: AuraViewModel,
    songs: List<Song>,
    show: Boolean,
    dismiss: () -> Unit,
    onDismissFinished: () -> Unit,
    onComplete: (succeeded: Int, failed: Int) -> Unit,
) {
    val context = LocalContext.current
    val foreground = sheetForeground()
    val expressive = if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        LocalAuraExpressiveScheme.current?.toPlayerExpressiveColors()
    } else null
    val neteaseSongs = remember(songs) { songs.filter { it.netease } }
    val singleSong = neteaseSongs.singleOrNull()
    var singleLevels by remember(singleSong?.key) { mutableStateOf<List<CloudQuality>>(emptyList()) }
    var loading by remember(singleSong?.key) { mutableStateOf(singleSong != null) }
    var failed by remember(singleSong?.key) { mutableStateOf(false) }
    var retry by remember(singleSong?.key) { mutableIntStateOf(0) }

    LaunchedEffect(show, singleSong?.key, retry) {
        val target = singleSong ?: run {
            loading = false
            failed = false
            return@LaunchedEffect
        }
        if (!show) return@LaunchedEffect
        loading = true
        failed = false
        try {
            singleLevels = model.app.api.qualityDetails(target.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }

    AuraActionSheet(
        show = show,
        initiallyExpanded = true,
        contentPadding = PaddingValues(top = 20.dp, bottom = 12.dp),
        spaceShortContent = true,
        title = tr("select_quality", "选择音质"),
        onDismissRequest = { if (!model.downloadBusy) dismiss() },
        onDismissFinished = onDismissFinished,
        containerColor = expressive?.surfaceContainerLow ?: Color.Unspecified,
        dismissEnabled = !model.downloadBusy,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp),
        ) {
            val subtitle = if (neteaseSongs.size <= 1 && singleSong != null) {
                singleSong.title
            } else {
                tr("batch_download_count", "已选择 %d 首可下载歌曲").format(neteaseSongs.size)
            }
            Text(
                text = subtitle,
                color = expressive?.secondaryInk ?: foreground.copy(alpha = .68f),
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(6.dp))
            if (neteaseSongs.isEmpty()) {
                Text(
                    text = tr("batch_download_unavailable", "所选歌曲暂无支持下载的云端音源"),
                    color = foreground.copy(alpha = .68f),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                )
            } else if (singleSong != null) {
                when {
                    loading && singleLevels.isEmpty() -> {
                        Text(
                            text = tr("loading", "正在加载…"),
                            color = foreground.copy(alpha = .68f),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        )
                    }
                    failed && singleLevels.isEmpty() -> {
                        SheetActionCard(expressive) {
                            SheetActionRow(
                                icon = MiuixIcons.Symbol.Refresh.toImageVector(),
                                title = tr("quality_retry", "获取音质失败，点击重试"),
                                enabled = !model.downloadBusy,
                                expressive = expressive,
                                onClick = { retry++ },
                            )
                        }
                    }
                    else -> {
                        val options = singleLevels.ifEmpty {
                            StreamQuality.entries.map { CloudQuality(it, btm.m.auraplayer.playback.AudioDetails()) }
                        }
                        SheetActionCard(expressive) {
                            options.forEach { option ->
                                val downloaded = MusicDownloads.isDownloaded(context, singleSong, option.quality)
                                val label = (if (downloaded) tr("downloaded", "已下载") + " · " else "") + cloudDownloadText(option, singleSong)
                                BatchQualityOptionRow(
                                    title = label,
                                    selected = option.quality == model.neteaseQuality,
                                    enabled = !model.downloadBusy,
                                    expressive = expressive,
                                ) {
                                    model.downloadSongs(neteaseSongs, option.quality) { ok, fail ->
                                        onComplete(ok, fail)
                                        dismiss()
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                val qualities = StreamQuality.entries
                SheetActionCard(expressive) {
                    qualities.forEach { quality ->
                        BatchQualityOptionRow(
                            title = qualityName(quality),
                            selected = quality == model.neteaseQuality,
                            enabled = !model.downloadBusy,
                            expressive = expressive,
                        ) {
                            model.downloadSongs(neteaseSongs, quality) { ok, fail ->
                                onComplete(ok, fail)
                                dismiss()
                            }
                        }
                    }
                }
            }
            if (model.downloadBusy) {
                Text(
                    text = tr("preparing_download", "正在准备…"),
                    color = expressive?.secondaryInk ?: foreground.copy(alpha = .72f),
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun BatchQualityOptionRow(
    title: String,
    selected: Boolean,
    enabled: Boolean,
    expressive: btm.m.auraplayer.ui.player.PlayerExpressiveColors?,
    onClick: () -> Unit,
) {
    SheetActionRow(
        icon = MiuixIcons.Symbol.Download.toImageVector(),
        title = title,
        summary = if (selected) tr("current_default_quality", "当前默认音质") else null,
        enabled = enabled,
        expressive = expressive,
        onClick = onClick,
    )
}

@Composable
internal fun BatchPlaylistPickerSheet(
    model: AuraViewModel,
    songs: List<Song>,
    show: Boolean,
    dismiss: () -> Unit,
    onDismissFinished: () -> Unit,
    onCompleted: () -> Unit,
) {
    val context = LocalContext.current
    val foreground = sheetForeground()
    val revision = model.history.revision
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var createOpen by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }
    var cloudCreatePlatform by remember { mutableStateOf<String?>(null) }
    val localSongs = songs.distinctBy(Song::key)
    val groups = remember(localSongs) { localSongs.playlistWriteGroups() }
    val expressive = if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        LocalAuraExpressiveScheme.current?.toPlayerExpressiveColors()
    } else null
    AuraActionSheet(
        show = show,
        initiallyExpanded = true,
        contentPadding = PaddingValues(top = 20.dp, bottom = 12.dp),
        spaceShortContent = true,
        title = "添加到歌单 · ${localSongs.size} 首",
        onDismissRequest = { if (!busy) dismiss() },
        onDismissFinished = onDismissFinished,
        dismissEnabled = !busy && !createOpen && cloudCreatePlatform == null,
        containerColor = expressive?.surfaceContainerLow ?: Color.Unspecified,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp),
        ) {
            Column {
                for ((provider, group) in model.playlistTargets().groupBy { it.ref.platform }) {
                    var expanded by remember(provider) { mutableStateOf(false) }
                    val eligible = groups[provider].orEmpty().size
                    val writeOn = eligible > 0 && group.any { model.canWriteCloudPlaylist(it.ref) }
                    SheetActionCard(expressive) {
                        MochiSheetListRow(title = sourceLabel(provider),
                            subtitle = if (writeOn) "${group.size} 个歌单 · 可同步 $eligible 首同平台歌曲" else "${group.size} 个歌单 · 仅修改本机",
                            chevron = true, onClick = { expanded = !expanded })
                        if (expanded) group.forEach { row ->
                            val sync = writeOn && model.canWriteCloudPlaylist(row.ref)
                            MochiSheetListRow(title = row.name,
                                subtitle = if (sync) "本机添加 ${localSongs.size} 首 · 云端同步 $eligible 首" else "仅本机 · ${model.playlistSummary(row.ref, row.count)}",
                                leading = { Artwork(model.shelf(row.ref,row.count,row.artwork).art, Modifier.size(36.dp), cornerRadius = ListArtworkCornerRadius) },
                                leadingSize = 36.dp, onClick = {
                                    if (model.editPlaylist(row.ref, localSongs, true)) {
                                        Toast.makeText(context, if (sync) "已更新本机歌单，正在同步 $eligible 首" else "已更新本机歌单", Toast.LENGTH_SHORT).show()
                                        onCompleted()
                                        dismiss()
                                    } else failed = true
                                })
                        }
                    }
                }
                val localPlaylists = remember(revision) { model.history.playlists() }
                SheetActionCard(expressive) {
                    localPlaylists.forEach { playlist ->
                        val tracks = model.localPlaylistTracks(playlist)
                        MochiSheetListRow(
                            title = playlist.name,
                            subtitle = "${tracks.size} ${tr("song_count", "首歌曲")}",
                            leading = {
                                Artwork(
                                    tracks.firstOrNull()?.artwork.orEmpty(),
                                    Modifier.size(36.dp),
                                    cornerRadius = ListArtworkCornerRadius,
                                )
                            },
                            leadingSize = 36.dp,
                            chevron = true,
                            onClick = {
                                model.addSongsToLocalPlaylist(playlist.id, localSongs)
                                Toast.makeText(
                                    context,
                                    tr("added_to_playlist_count", "已添加到歌单（%d 首）").format(localSongs.size),
                                    Toast.LENGTH_SHORT,
                                ).show()
                                onCompleted()
                                dismiss()
                            },
                        )
                    }
                    MochiSheetListRow(
                        title = tr("new_playlist", "新建歌单"),
                        leading = {
                            Image(
                                MiuixIcons.Symbol.Add.toImageVector(),
                                null,
                                Modifier.size(22.dp),
                                colorFilter = ColorFilter.tint(foreground),
                            )
                        },
                        leadingStyle = ui.feice.mochi.list.MochiListLeadingStyle.Symbol,
                        chevron = true,
                        onClick = {
                            newPlaylistName = ""
                            createOpen = true
                        },
                    )
                    for (platform in model.cloudPlaylistCreatePlatforms().filter { it in groups }) MochiSheetListRow(
                        title = cloudPlaylistCreateTitle(platform),
                        subtitle = "仅写入同平台的 ${groups[platform].orEmpty().size} 首歌曲",
                        leading = {
                            Image(
                                MiuixIcons.Symbol.Add.toImageVector(),
                                null,
                                Modifier.size(22.dp),
                                colorFilter = ColorFilter.tint(foreground),
                            )
                        },
                        leadingStyle = ui.feice.mochi.list.MochiListLeadingStyle.Symbol,
                        chevron = true,
                        enabled = !busy,
                        onClick = { newPlaylistName = ""; cloudCreatePlatform = platform },
                    )
                }
            }
            if (busy) Text(tr("saving", "正在保存…"), Modifier.padding(horizontal = 16.dp, vertical = 12.dp), color = foreground)
            if (failed) Text(tr("playlist_add_failed", "添加失败，请点击歌单重试"), Modifier.padding(horizontal = 16.dp, vertical = 12.dp), color = MiuixTheme.colorScheme.error)
        }
    }

    PlaylistNameSheet(
        show = createOpen,
        name = newPlaylistName,
        onNameChange = { newPlaylistName = it },
        onDismissRequest = { createOpen = false },
    ) {
        run {
            model.createLocalPlaylistWithSongs(newPlaylistName, localSongs)
            createOpen = false
            Toast.makeText(
                context,
                tr("added_to_playlist_count", "已添加到歌单（%d 首）").format(localSongs.size),
                Toast.LENGTH_SHORT,
            ).show()
            onCompleted()
            dismiss()
        }
    }
    cloudCreatePlatform?.let { platform ->
        AuraInputSheet(
            show = true,
            title = cloudPlaylistCreateTitle(platform),
            summary = "仅写入同平台的 ${groups[platform].orEmpty().size} 首歌曲",
            onDismissRequest = { if (!busy) cloudCreatePlatform = null },
            onConfirm = {
                val target = newPlaylistName.trim()
                if (target.isNotEmpty()) {
                    busy = true
                    failed = false
                    val done: (Boolean) -> Unit = { ok ->
                        busy = false
                        if (ok) {
                            cloudCreatePlatform = null
                            Toast.makeText(
                                context,
                                tr("cloud_playlist_created", "已创建云端歌单"),
                                Toast.LENGTH_SHORT,
                            ).show()
                            onCompleted()
                            dismiss()
                        } else failed = true
                    }
                    model.createCloudPlaylistForPlatform(platform, target, localSongs, done)
                }
            },
            confirmEnabled = newPlaylistName.trim().isNotEmpty() && !busy,
            confirmLabel = tr("create", "创建"),
        ) { MochiFormField(newPlaylistName, { newPlaylistName = it }, label = tr("playlist_name", "歌单名称"), singleLine = true) }
    }
}

@Composable
internal fun PlaylistNameSheet(
    show: Boolean,
    name: String,
    onNameChange: (String) -> Unit,
    onDismissRequest: () -> Unit,
    onCreate: () -> Unit,
) {
    AuraActionSheet(
        show = show,
        title = tr("new_playlist", "新建歌单"),
        onDismissRequest = onDismissRequest,
        initiallyExpanded = true,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        MochiFormField(
            name,
            onNameChange,
            singleLine = true,
            label = tr("playlist_name", "歌单名称"),
            modifier = Modifier.fillMaxWidth(),
        )
        MochiButton(
            onClick = onCreate,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            enabled = name.isNotBlank(),
            style = MochiButtonStyle.Filled,
        ) {
            MochiText(tr("create", "创建"))
        }
    }
}

@Composable
internal fun PlaylistToolbarMenu(
    model: AuraViewModel,
    isLocalUserPlaylist: Boolean,
    cloud: CloudPlaylistContent?,
    isDailyCollection: Boolean,
    tracks: List<Song>,
    sortOrder: SongSort,
    companion: ToolbarAction?,
    onAddSongs: () -> Unit,
    onEnterMultiSelect: () -> Unit,
    onSelectSort: (SongSort) -> Unit,
) {
    val firstAction = if (isLocalUserPlaylist) {
        ToolbarMenuItem(tr("add_songs", "添加歌曲"), MiuixIcons.Symbol.Add.toImageVector(), onClick = onAddSongs)
    } else {
        ToolbarMenuItem(tr("refresh", "刷新"), MiuixIcons.Symbol.Refresh.toImageVector()) {
            when {
                cloud != null -> if (!cloud.loading) model.refreshCloudSongs()
                isDailyCollection -> model.refreshCloudDailyCollection()
                else -> model.refreshLibrary()
            }
        }
    }
    val page = cloud?.platformPage
    val target = model.bodianCollectionTarget(page)
    var collect by remember(page, target) { mutableStateOf<Boolean?>(null) }
    if (target != null && collect != null) {
        val desired = collect == true
        val action = if (desired) "收藏" else "取消收藏"
        AuraConfirmationDialog(
            show = true, title = "在波点${action}此歌单？",
            summary = "将修改波点音乐账号中「${cloud?.playlist?.name.orEmpty()}」的收藏状态。",
            confirmLabel = action, destructive = !desired, onDismissRequest = { collect = null }
        ) {
            collect = null
            model.collectBodianPlaylist(page, target, desired)
        }
    }
    val collectionActions = if (target == null) emptyList() else listOf(
        ToolbarMenuItem("在波点收藏歌单", MiuixIcons.Symbol.Add.toImageVector()) { collect = true },
        ToolbarMenuItem("在波点取消收藏", MiuixIcons.Symbol.Hide.toImageVector()) { collect = false }
    )
    SongSortToolbarMenu(
        actions = listOf(
            firstAction,
            ToolbarMenuItem(tr("shuffle", "随机播放"), MiuixIcons.Symbol.ConvertFile.toImageVector()) {
                if (tracks.isNotEmpty()) model.playCollection(tracks, shuffle = true, content = cloud)
            },
            ToolbarMenuItem(tr("multi_select", "多选"), MiuixIcons.Symbol.SelectAll.toImageVector(), onClick = onEnterMultiSelect),
        ) + collectionActions,
        sortOrder = sortOrder,
        onSelectSort = onSelectSort,
        companion = companion,
    )
}
