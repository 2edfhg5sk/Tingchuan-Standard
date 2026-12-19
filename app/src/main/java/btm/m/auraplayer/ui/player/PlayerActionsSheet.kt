package btm.m.auraplayer.ui.player

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.CommentsClient
import btm.m.auraplayer.data.isCatalog
import btm.m.auraplayer.data.canBrowseRelease
import btm.m.auraplayer.data.albumCaption
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.data.creditedArtists
import btm.m.auraplayer.data.isQq
import btm.m.auraplayer.data.netease
import btm.m.auraplayer.data.workshopPluginId
import btm.m.auraplayer.lyrics.*
import btm.m.auraplayer.playback.*
import btm.m.auraplayer.ui.*
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AddFolder
import top.yukonga.miuix.kmp.icon.symbol.Album2
import top.yukonga.miuix.kmp.icon.symbol.AppRecording
import top.yukonga.miuix.kmp.icon.symbol.ContactsCircle
import top.yukonga.miuix.kmp.icon.symbol.EditSubtitle
import top.yukonga.miuix.kmp.icon.symbol.File
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.Merge
import top.yukonga.miuix.kmp.icon.symbol.Messages
import top.yukonga.miuix.kmp.icon.symbol.SearchDevice
import top.yukonga.miuix.kmp.icon.symbol.SoundWave
import top.yukonga.miuix.kmp.icon.symbol.Video
import top.yukonga.miuix.kmp.icon.symbol.Timer
import top.yukonga.miuix.kmp.icon.symbol.VolumeUp
import top.yukonga.miuix.kmp.symbol.toImageVector
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text as MochiText
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun InterestAction(model: AuraViewModel, song: btm.m.auraplayer.data.Song, colors: PlayerExpressiveColors?) {
    val store = model.interests
    val id = remember(song) { btm.m.auraplayer.data.interestId(song) }
    val vote = store.marks[id] ?: 0
    val choices = listOf(1 to "感兴趣", -1 to "不感兴趣", 0 to "未标记")
    val hint = if (model.settings.value.localTaste) "仅用于本机推荐" else "开启本机个性化后生效"
    SheetDropdown(MiuixIcons.Symbol.Merge.toImageVector(), "推荐偏好",
        choices.first { it.first == vote }.second + " · " + hint,
        DropdownEntry(choices.map { (value, label) ->
            DropdownItem(if (value == 0) "清除标记" else label, selected = value == vote,
                onClick = { store.mark(song, value) })
        }), expressive = colors)
}

@Composable
internal fun PlayerActionsSheet(
    model: AuraViewModel,
    show: Boolean,
    appearance: NowPlayingConfig,
    dismiss: () -> Unit,
    openPage: (String) -> Unit,
    closePlayer: () -> Unit,
    onBusy: (Boolean) -> Unit,
    expressive: PlayerExpressiveColors? = null,
) {
    val effectiveExpressive = expressive ?: if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        LocalAuraExpressiveScheme.current?.toPlayerExpressiveColors()
    } else null
    val song = model.current ?: return
    var casting by remember { mutableStateOf(false) }
    if (casting && show) {
        CastPanel(model, effectiveExpressive) { casting=false }
    }
    LaunchedEffect(show) { if (!show) casting=false }
    var pickedSong by remember { mutableStateOf<btm.m.auraplayer.data.Song?>(null) }
    var pickerOpen by remember { mutableStateOf(false) }
    val actionsContext = LocalContext.current
    val miplaySupported = remember(actionsContext) { btm.m.auraplayer.playback.isMiplaySupported(actionsContext) }
    val miplayCastingState by remember(actionsContext) {
        (actionsContext.applicationContext as AuraApplication).miplayCastMonitor.state
    }.collectAsState()
    val effects = (actionsContext.applicationContext as AuraApplication).effects
    val effectsState by effects.state.collectAsState()
    // Both menus include the actual stream when the catalogue has not arrived yet.
    val levels = model.playbackLevels
    var artists by remember(song.key) { mutableStateOf(song.creditedArtists()) }
    var audioInfoOpen by remember(song.key) { mutableStateOf(false) }
    LaunchedEffect(show, song.key) { if (show) artists = model.resolveSongArtists(song) }
    LaunchedEffect(show, song.key) { if (show && song.cloud) model.refreshQualities() }
    LaunchedEffect(show) { onBusy(show); if (!show) audioInfoOpen = false }
    DisposableEffect(Unit) { onDispose { onBusy(false) } }
    AuraActionSheet(
        show = show && !casting,
        onDismissRequest = dismiss,
        dismissEnabled = !audioInfoOpen && !pickerOpen && !model.downloadBusy,
        initiallyExpanded = true,
        contentPadding = PaddingValues(top = 20.dp, bottom = 12.dp),
        spaceShortContent = true,
        containerColor = effectiveExpressive?.surfaceContainerLow ?: Color.Unspecified,
        enableDropdownNavigation = true,
        compactControls = true,
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SheetSongHeader(song, effectiveExpressive)
            fun openCollectionFromSheet(launch: () -> Unit) {
                dismiss()
                val beforeId = model.activeCollectionId
                launch()
                closePlayer()
                val afterId = model.activeCollectionId
                if (afterId > 0L && (afterId != beforeId || model.collection != null)) {
                    openPage("collection:$afterId")
                }
            }
            btm.m.auraplayer.ui.StudioStack("actions"){
                part("0","歌曲操作"){
            SheetActionCard(effectiveExpressive) {
                btm.m.auraplayer.ui.StudioStack("actions.primary"){
                    part("0","收藏到歌单"){
                SheetActionRow(MiuixIcons.Symbol.AddFolder.toImageVector(), tr("add_to_playlist", "收藏到歌单"),
                    expressive = effectiveExpressive) { pickedSong = song; pickerOpen = true }

                    }
                    part("1","播放设备"){
                SheetActionRow(MiuixIcons.Symbol.SearchDevice.toImageVector(), "播放设备",
                    btm.m.auraplayer.playback.PlaybackService.activeInstance?.casting?.state?.value?.device
                        ?.takeIf { it.isNotBlank() }?.let { "DLNA · $it" } ?: "蓝牙投放 · DLNA",
                    expressive = effectiveExpressive) { casting=true }
                if (miplaySupported) {
                    SheetActionRow(
                        MiuixIcons.Symbol.SoundWave.toImageVector(),
                        tr("miplay_title", "小米妙播"),
                        if (btm.m.auraplayer.playback.isMiplayCasting(miplayCastingState)) {
                            tr("miplay_state_casting", "正在妙播：音频已投送到妙播设备")
                        } else {
                            tr("miplay_entry_summary", "小米妙播与米家全屋播放投送入口")
                        },
                        expressive = effectiveExpressive,
                    ) {
                        dismiss()
                        closePlayer()
                        openPage("miplay")
                    }
                }
                    part("display269","正在播放界面"){
                        SheetActionRow(MiuixIcons.Symbol.AppRecording.toImageVector(), "正在播放界面",
                            "封面、歌词、动效与操作", expressive = effectiveExpressive) {
                            dismiss()
                            closePlayer()
                            openPage("now_playing_settings")
                        }
                    }

                    }
                    part("display269","正在播放界面"){
                        SheetActionRow(MiuixIcons.Symbol.AppRecording.toImageVector(), "正在播放界面",
                            "封面、歌词、动效与操作", expressive = effectiveExpressive) {
                            dismiss()
                            closePlayer()
                            openPage("now_playing_settings")
                        }
                    }
                    part("2","偏好"){
                InterestAction(model, song, effectiveExpressive)

                    }
                    part("3","下载"){
                DownloadActions(model,song,show,effectiveExpressive,dismiss)


                    }
                    if(song.cloud)part("4","音质"){
                if (song.cloud) {
                    val soda = song.provider == btm.m.auraplayer.data.QS
                    val selected = streamQuality(model.streamInfo)?.quality
                    val specs = model.measuredInput?.let(btm.m.auraplayer.data.SourceQuality::specs).orEmpty()
                    val summary = listOf(playingQualitySummary(model, song.isQq), specs)
                        .filter { it.isNotEmpty() }.joinToString(" · ")
                    SheetDropdown(MiuixIcons.Symbol.AppRecording.toImageVector(), if(soda) "音质偏好" else tr("select_quality", "选择音质"),
                        summary,
                        DropdownEntry(buildList {
                            if (model.qualityError) add(DropdownItem(tr("quality_retry", "获取音质失败，点击重试"), onClick = model::refreshQualities))
                            addAll(qualityDropdownItems(levels, selected, { cloudQualityText(it, isQq = song.isQq) }) { model.selectQuality(it.quality) })
                            if (isEmpty()) add(DropdownItem(if (model.qualityLoading) tr("loading", "加载中…") else tr("quality_unavailable", "此歌曲暂无可用音质"), enabled = false))
                        }), expressive = effectiveExpressive)
                }

                    }
                    part("5","音效"){
                SheetActionRow(MiuixIcons.Symbol.VolumeUp.toImageVector(), tr("audio_effects", "音效"), presetName(effectsState.current),
                    expressive = effectiveExpressive) { dismiss(); closePlayer(); openPage("audio_effects") }
                    }
                }
            }

                }
                part("1","歌曲资料"){
            SheetActionCard(effectiveExpressive) {
                btm.m.auraplayer.ui.StudioStack("actions.info"){
                    part("album","专辑"){
                SheetActionRow(MiuixIcons.Symbol.Album2.toImageVector(), tr("album", "专辑"), song.albumCaption, song.canBrowseRelease(false),
                    expressive = effectiveExpressive) {
                    openCollectionFromSheet { model.openSongAlbum(song) }
                }

                    }
                    part("artists","艺术家"){
                if (artists.size > 1) {
                    SheetDropdown(MiuixIcons.Symbol.ContactsCircle.toImageVector(), tr("artist", "艺术家"), song.artist,
                        DropdownEntry(artists.map { artist ->
                            DropdownItem(artist.name, enabled = song.canBrowseRelease(true, artist),
                                icon = { modifier -> Artwork(artist.artwork, modifier.size(30.dp), circular = true) },
                                onClick = { openCollectionFromSheet { model.openSongArtist(song, artist) } })
                        }), expressive = effectiveExpressive)
                } else SheetActionRow(MiuixIcons.Symbol.ContactsCircle.toImageVector(), tr("artist", "艺术家"), song.artist, song.canBrowseRelease(true),
                    expressive = effectiveExpressive) {
                    openCollectionFromSheet { model.openSongArtist(song) }
                }

                    }
                    if(song.cloud && (!song.isCatalog || (model.settings.value.commentsEnabled && CommentsClient.supports(song)))) part("credits","制作团队与评论"){
                if (song.cloud) {
                    if (!song.isCatalog) SheetActionRow(
                        MiuixIcons.Symbol.Merge.toImageVector(),
                        tr("production_team", "制作团队"),
                        expressive = effectiveExpressive,
                    ) {
                        model.rememberSongForCredits(song)
                        dismiss()
                        closePlayer()
                        openPage(songCreditsRoute(song))
                    }
                    if (model.settings.value.commentsEnabled && CommentsClient.supports(song)) SheetActionRow(
                        MiuixIcons.Symbol.Messages.toImageVector(),
                        tr("view_comments", "查看评论"),
                        expressive = effectiveExpressive,
                    ) {
                        model.rememberSongForComments(song)
                        dismiss()
                        closePlayer()
                        openPage(songCommentsRoute(song))
                    }
                    if (model.canOpenMv(song)) SheetActionRow(
                        MiuixIcons.Symbol.Video.toImageVector(),
                        tr("mv_play", "播放 MV"),
                        expressive = effectiveExpressive,
                    ) {
                        model.rememberSongForMv(song)
                        dismiss()
                        closePlayer()
                        openPage(mvRoute(song))
                    }
                }
                    }
                    if(!song.cloud && song.workshopPluginId==null) part("tags","标签编辑器"){
                    if (song.workshopPluginId == null) {
                        SheetActionRow(MiuixIcons.Symbol.File.toImageVector(), tr("tag_editor", "标签编辑器"),
                            expressive = effectiveExpressive) {
                            dismiss(); closePlayer(); openPage(tagEditorRoute(song))
                        }
                    }

                    }
                    if(!song.cloud) part("info","音频信息"){
                    SheetActionRow(MiuixIcons.Symbol.Info.toImageVector(), tr("audio_info", "音频信息"),
                        expressive = effectiveExpressive) {
                        audioInfoOpen = true
                    }
                    }

                }
            }

                }
                part("2","播放选项"){
            SheetActionCard(effectiveExpressive) {
                btm.m.auraplayer.ui.StudioStack("actions.options"){
                    part("timer","定时关闭"){
                val timerEnd = model.sleepTimerEnd
                val timerRunning = model.sleepRemaining > 0
                val albumEnd = tr("sleep_timer_album_end", "当前专辑播完")
                val queueEnd = tr("sleep_timer_queue_end", "当前队列播完")
                SheetDropdown(
                    icon = MiuixIcons.Symbol.Timer.toImageVector(),
                    title = tr("sleep_timer", "定时关闭"),
                    summary = when (timerEnd) {
                        SleepTimerEnd.ALBUM -> albumEnd
                        SleepTimerEnd.QUEUE -> queueEnd
                        null -> if (timerRunning) timerText(model.sleepRemaining) else tr("timer_off", "未开启")
                    },
                    entry = DropdownEntry(buildList {
                        add(DropdownItem(tr("cancel_timer", "取消定时关闭"),
                            selected = !timerRunning && timerEnd == null, onClick = { model.setSleepTimer(0) }))
                        add(DropdownItem(albumEnd, selected = timerEnd == SleepTimerEnd.ALBUM,
                            onClick = { model.setSleepTimerEnd(SleepTimerEnd.ALBUM) }))
                        add(DropdownItem(queueEnd, selected = timerEnd == SleepTimerEnd.QUEUE,
                            onClick = { model.setSleepTimerEnd(SleepTimerEnd.QUEUE) }))
                        for (minutes in listOf(5, 10, 15, 30, 45, 60, 90, 120)) {
                            add(DropdownItem("$minutes ${tr("minutes", "分钟")}",
                                selected = timerRunning && model.playbackPreferences.sleepMinutes == minutes,
                                onClick = { model.setSleepTimer(minutes) }))
                        }
                    }),
                    expressive = effectiveExpressive,
                )

                    }
                    part("speed","倍速播放"){
                SheetMultiplierPage(
                    icon = MiuixIcons.Symbol.SearchDevice.toImageVector(),
                    title = tr("playback_speed", "倍速播放"),
                    summary = if (model.usesCustomPlaybackSpeed) multiplierText(model.playbackSpeed) else speedText(model.playbackSpeed),
                    expressive = effectiveExpressive,
                ) {
                    AuraSheetListCard {
                        for (speed in PLAYBACK_SPEED_PRESETS) {
                            MochiSheetListRow(
                                title = speedText(speed),
                                checked = !model.usesCustomPlaybackSpeed && speed == model.playbackSpeed,
                                onClick = { model.changePlaybackSpeed(speed, custom = false) },
                            )
                        }
                        MochiSheetListRow(
                            title = tr("custom", "自定义"),
                            checked = model.usesCustomPlaybackSpeed,
                            onClick = model::selectCustomPlaybackSpeed,
                        )
                    }
                    BlurAnimatedVisibility(model.usesCustomPlaybackSpeed, label = "custom-playback-speed") {
                        var draft by remember(model.playbackSpeed) { mutableFloatStateOf(model.playbackSpeed) }
                        SheetMultiplierCard(
                            title = tr("playback_speed", "倍速播放"),
                            value = draft,
                            range = PLAYBACK_SPEED_RANGE,
                            defaultValue = DEFAULT_PLAYBACK_SPEED,
                            onChange = { draft = it },
                            onChangeFinished = { model.changePlaybackSpeed(draft, custom = true) },
                            onReset = { model.changePlaybackSpeed(DEFAULT_PLAYBACK_SPEED, custom = true) },
                        )
                    }
                }

                    }
                    if(appearance.lyricSizeInMoreSheet) part("size","歌词大小"){
                if (appearance.lyricSizeInMoreSheet) {
                    SheetMultiplierPage(
                        icon = MiuixIcons.Symbol.EditSubtitle.toImageVector(),
                        title = tr("lyrics_size", "歌词大小"),
                        summary = if (model.usesCustomLyricScale) multiplierText(model.customLyricScale) else lyricSizeLabel(model.lyricSize),
                        expressive = effectiveExpressive,
                    ) {
                        SheetLyricSizePreview(model.playerLyricScale, appearance, effectiveExpressive)
                        AuraSheetListCard {
                            for (size in LyricSize.entries) {
                                MochiSheetListRow(
                                    title = lyricSizeLabel(size),
                                    checked = !model.usesCustomLyricScale && size == model.lyricSize,
                                    onClick = { model.changeLyricSize(size) },
                                )
                            }
                            MochiSheetListRow(
                                title = tr("custom", "自定义"),
                                checked = model.usesCustomLyricScale,
                                onClick = { model.changeCustomLyricScale(model.customLyricScale) },
                            )
                        }
                        BlurAnimatedVisibility(model.usesCustomLyricScale, label = "custom-lyric-size") {
                            SheetMultiplierCard(
                                title = tr("lyrics_size", "歌词大小"),
                                value = model.customLyricScale,
                                range = CUSTOM_LYRIC_SCALE_RANGE,
                                defaultValue = DEFAULT_CUSTOM_LYRIC_SCALE,
                                onChange = model::changeCustomLyricScale,
                                onChangeFinished = {},
                                onReset = { model.changeCustomLyricScale(DEFAULT_CUSTOM_LYRIC_SCALE) },
                            )
                        }
                    }
                }

                    }
                    part("reader","查看歌词"){
                MochiSheetListRow(
                    title = tr("view_lyrics", "查看歌词"),
                    leading = { ui.feice.mochi.icons.MochiIonicon("reader", style = ui.feice.mochi.icons.MochiIconStyle.Filled, tint = ui.feice.mochi.theme.MochiTheme.colorScheme.onSurface) },
                    onClick = {
                        model.rememberSongForLyrics(song)
                        dismiss()
                        closePlayer()
                        openPage(btm.m.auraplayer.ui.lyricReaderRoute(song))
                    },
                )
                    }
                }
            }
                }
            }
        }
    }
    pickedSong?.let { target ->
        SongPlaylistPicker(model, target, show && pickerOpen,
            dismiss = { pickerOpen = false }, onDismissFinished = { pickedSong = null; pickerOpen = false })
    }
    if (!song.cloud) {
        AudioInfoDialog(
            song = song,
            show = show && audioInfoOpen,
            playingFormat = model.audioFormat.takeIf { model.current?.key == song.key },
            onDismissRequest = { audioInfoOpen = false },
        )
    }

}

@Composable
private fun SheetMultiplierPage(
    icon: ImageVector,
    title: String,
    summary: String,
    expressive: PlayerExpressiveColors?,
    content: @Composable () -> Unit,
) {
    MochiSheetPageLink(
        title = title,
        enabled = true,
        anchor = { onClick, enabled ->
            SheetActionRow(icon, title, summary, enabled = enabled, expressive = expressive, onClick = onClick)
        },
    ) { content() }
}

@Composable
private fun SheetMultiplierCard(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    defaultValue: Float,
    onChange: (Float) -> Unit,
    onChangeFinished: () -> Unit,
    onReset: () -> Unit,
) {
    AuraSheetListCard {
        Column(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
            EditableSliderPreference(
                title = title,
                value = value,
                valueText = multiplierText(value),
                valueRange = range,
                steps = 0,
                defaultValue = defaultValue,
                onValueChange = { onChange((it * 100f).roundToInt() / 100f) },
                onValueChangeFinished = onChangeFinished,
            )
            MochiButton(
                onClick = onReset,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                style = MochiButtonStyle.Tonal,
            ) { MochiText(tr("恢复默认数值", "恢复默认数值")) }
        }
    }
}

@Composable
private fun SheetLyricSizePreview(
    scale: Float,
    appearance: NowPlayingConfig,
    expressive: PlayerExpressiveColors?,
) {
    val previewScale = scale * .8f
    val mainScale = previewScale * lyricScaleMultiplier(appearance.mainLyricScalePercent)
    val secondaryScale = previewScale * lyricScaleMultiplier(appearance.bgLyricScalePercent)
    val foreground = expressive?.onSurface ?: sheetForeground()
    val spec = lyricThemeSpec(appearance.lyricTheme)
    AuraSheetListCard {
        Column(
            Modifier.fillMaxWidth()
                .height(168.dp)
                .verticalScroll(rememberScrollState())
                .horizontalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp, androidx.compose.ui.Alignment.CenterVertically),
        ) {
            if (mainScale > 0f) {
                MochiText(
                    tr("lyric_size_preview_original", "「こんな歌あったね」って\n出会いを数えられるように"),
                    color = foreground,
                    style = TextStyle(
                        fontSize = (PLAYER_MAIN_LYRIC_SP * mainScale).sp,
                        lineHeight = (PLAYER_MAIN_LYRIC_SP * mainScale * 1.2f).sp,
                        fontWeight = FontWeight(spec.mainWeight),
                    ),
                )
            }
            if (secondaryScale > 0f) {
                val size = PLAYER_SECONDARY_LYRIC_SP * secondaryScale
                val pronunciation = tr("lyric_size_preview_pronunciation", "“Konna uta atta ne” tte,\ndeai o kazoerareru yō ni")
                val translation = tr("lyric_size_preview_translation", "愿我们能说着「有过这样一首歌呢」\n细数每一次相遇")
                MochiText(
                    text = "$pronunciation\n$translation",
                    color = foreground.copy(alpha = .75f),
                    style = TextStyle(
                        fontSize = size.sp,
                        lineHeight = (size * 1.25f).sp,
                        fontWeight = FontWeight(spec.subWeight),
                    ),
                )
            }
        }
    }
}

internal fun qualityDropdownItems(
    levels: List<CloudQuality>,
    selected: StreamQuality?,
    label: (CloudQuality) -> String,
    onSelected: (CloudQuality) -> Unit,
): List<DropdownItem> = levels.map { level ->
    DropdownItem(label(level), selected = level.quality == selected, onClick = { onSelected(level) })
}

internal fun cloudQualityText(value: CloudQuality, stream: StreamInfo? = null, format: androidx.media3.common.Format? = null, isQq: Boolean = false): String {
    var audio = value.audio
    if (stream != null) audio = audio.copy(codec = stream.codec.ifBlank { audio.codec }, sampleRate = stream.sampleRate.takeIf { it > 0 } ?: audio.sampleRate,
        bitrate = stream.bitrate.takeIf { it > 0 } ?: audio.bitrate, bits = stream.bits.takeIf { it > 0 } ?: audio.bits).withFormat(format)
    return buildList {
        add(qualityName(value.quality, isQq)); if (audio.codec.isNotBlank()) add(audio.codec.uppercase())
        val specs = buildList {
            if (audio.sampleRate > 0) add("${java.text.DecimalFormat("0.###").format(audio.sampleRate / 1000.0)} ${tr("khz", "kHz")}")
            if (audio.bits > 0) add("${audio.bits}-${tr("bit", "bit")}")
            if (audio.bitrate > 0) add("${audio.bitrate / 1000}${tr("kbps", "kb/s")}")
        }
        if (specs.isNotEmpty()) add(specs.joinToString(" / "))
    }.joinToString(" · ")
}

internal fun cloudDownloadText(value: CloudQuality, song: btm.m.auraplayer.data.Song): String {
    val bytes = if (value.audio.bitrate > 0 && song.duration > 0)
        value.audio.bitrate.toLong() * song.duration / 1000L / 8L else 0L
    val size = if (bytes > 0) String.format(Locale.US, "%.1f MB", bytes / (1024f * 1024f)) else "—"
    return "${qualityName(value.quality)} · $size"
}
private fun timerText(ms: Long) = "${(ms + 999) / 60_000}:${((ms + 999) / 1000 % 60).toString().padStart(2, '0')}"
private fun speedText(speed: Float) = speed.toString().removeSuffix(".0") + "×"
private fun multiplierText(value: Float) = String.format(Locale.US, "%.2f×", value)
