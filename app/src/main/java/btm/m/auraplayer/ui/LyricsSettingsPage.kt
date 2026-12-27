@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package btm.m.auraplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.data.HyperIslandLyricsProvider
import btm.m.auraplayer.lyrics.LyricReaderBackgroundColorMode
import btm.m.auraplayer.lyrics.LyricReaderBackgroundStyle
import btm.m.auraplayer.lyrics.LyricReaderPreferences
import btm.m.auraplayer.playback.LyricCopyMode
import btm.m.auraplayer.playback.PlaybackPreferences
import btm.m.auraplayer.playback.PlaybackService

@Composable
internal fun BluetoothTitlePreference(prefs: PlaybackPreferences, config: btm.m.auraplayer.data.HyperIslandLyricsConfig) {
    var stable by remember(prefs, config.enabled, config.lyricon.enabled) {
        mutableStateOf(prefs.stableBluetoothTitle(config))
    }
    SwitchPreference("蓝牙歌词防跳动",
        if (stable) "手机和车机保留歌名，避免灵动岛把换行当成换歌。歌词网页照常同步。"
        else "车机标题逐行显示歌词，手机媒体标题也会变化，可能引起灵动岛跳动。",
        stable) { enabled ->
        prefs.setStableBluetoothTitle(enabled)
        stable = enabled
        PlaybackService.activeInstance?.refreshBluetoothLyrics()
    }
}

@Composable
fun LyricsSettingsPage(
    padding: PaddingValues,
    open: (String) -> Unit = {},
    readerPreferences: LyricReaderPreferences,
) {
    val context = LocalContext.current
    val app = context.applicationContext as AuraApplication
    val store = app.nowPlaying
    val floatingStore = app.floatingLyrics
    val floatingController = app.floatingLyricsController
    val islandStore = app.hyperIslandLyrics
    val llmState by app.llmTranslation.state.collectAsState()
    val libraryEntries by app.lyricLibrary.entriesState.collectAsState()
    val state by store.state.collectAsState()
    val floatingConfig by floatingStore.state.collectAsState()
    val capsule by app.surfaceSettings.capsule.collectAsState()
    val mode by app.surfaceSettings.floatingMode.collectAsState()
    val activeFloating=floatingConfig.enabled || capsule.enabled
    val islandConfig by islandStore.state.collectAsState()
    val playbackPreferences = remember(app) { PlaybackPreferences(app) }
    var bluetoothLyricsEnabled by remember(playbackPreferences) {
        mutableStateOf(playbackPreferences.bluetoothLyricsEnabled)
    }
    var readerBackground by remember(readerPreferences) { mutableStateOf(readerPreferences.backgroundStyle) }
    var readerBackgroundColorMode by remember(readerPreferences) { mutableStateOf(readerPreferences.backgroundColorMode) }
    var readerBackgroundColor by remember(readerPreferences) { mutableIntStateOf(readerPreferences.backgroundColor) }
    var readerUsesOklab by remember(readerPreferences) { mutableStateOf(readerPreferences.useOklabCoverColor) }
    var canDrawFloatingLyrics by remember { mutableStateOf(FloatingLyricsBrandAdapter.canDrawOverlays(context)) }
    var pendingFloatingLyricsEnable by remember { mutableStateOf(false) }
    var showFloatingLyricsPermDialog by remember { mutableStateOf(false) }

    LifecycleResumeEffect(Unit) {
        val granted = FloatingLyricsBrandAdapter.canDrawOverlays(context)
        canDrawFloatingLyrics = granted
        if (pendingFloatingLyricsEnable && granted) {
            pendingFloatingLyricsEnable = false
            floatingController.selectFloating(mode,true)
        } else if (!granted && floatingConfig.enabled) {
            floatingStore.update { it.copy(enabled = false, locked = false) }
        }
        floatingController.onOverlayPermissionMayHaveChanged()
        onPauseOrDispose {}
    }

    val listState = rememberLazyListState()
    val layoutEditor=rememberStudio()
    SettingsSections(layoutEditor,"settings.Lyrics",padding,listState) {
        item(key = "lyrics_source_library") {
            Group(tr("lyrics_group_source_library", "来源与歌词库")) {
                SettingRows("LyricsSettingsPage.lyrics_group_source_library") {
                    field("prefer_lyric_library", tr("prefer_lyric_library", "优先使用歌词库内歌词")) { rowTitle ->
                        SettingsHighlightItem("prefer_lyric_library") {
                            SwitchPreference(
                                title = rowTitle,
                                summary = tr(
                                    "prefer_lyric_library_summary",
                                    "开启后，歌词库匹配到歌曲时优先使用歌词库内的歌词，覆盖内置与网络歌词",
                                ),
                                checked = state.preferLyricLibrary,
                            ) { enabled ->
                                store.update { it.copy(preferLyricLibrary = enabled) }
                                app.lyricsRepository.clear()
                            }
                        }
                    }
                    field("lyric_library", tr("lyric_library", "歌词库")) { rowTitle ->
                        SettingsHighlightItem("lyric_library") {
                            Preference(
                                title = rowTitle,
                                summary = if (libraryEntries.isNotEmpty()) {
                                    tr("lyric_library_count_summary", "已管理 %d 首本地歌词").format(libraryEntries.size)
                                } else {
                                    tr("lyric_library_empty_summary", "导入与管理本地 LRC / TTML 歌词文件，支持批量导出")
                                },
                            ) { open("lyric_library") }
                        }
                    }
                    field("player_prefer_embedded_lyrics", tr("player_prefer_embedded_lyrics", "优先显示音频内置歌词")) { rowTitle ->
                        SettingsHighlightItem("prefer_embedded_lyrics") {
                            SwitchPreference(
                                title = rowTitle,
                                summary = tr(
                                    "player_prefer_embedded_lyrics_summary",
                                    "本地歌曲包含内置歌词时优先显示，关闭后将优先匹配网络歌词",
                                ),
                                checked = state.preferEmbeddedLyrics,
                            ) { enabled ->
                                store.update { it.copy(preferEmbeddedLyrics = enabled) }
                                app.lyricsRepository.clear()
                            }
                        }
                    }
                    field("lyric_reader_background_style", tr("lyric_reader_background_style", "查看歌词界面背景样式")) { rowTitle ->
                        SettingsHighlightItem("lyric_reader_background_style") {
                            GlassDropdownPreference(
                                title = rowTitle,
                                items = LyricReaderBackgroundStyle.entries.map { style ->
                                    when (style) {
                                        LyricReaderBackgroundStyle.DEFAULT -> tr("default", "默认")
                                        LyricReaderBackgroundStyle.AURORA -> tr("player_theme_aurora", "流光")
                                        LyricReaderBackgroundStyle.BLUR -> tr("player_theme_blur", "模糊")
                                        LyricReaderBackgroundStyle.AURORA_BLUR -> tr("player_theme_aurora_blur", "流光模糊")
                                        LyricReaderBackgroundStyle.COLOR -> tr("player_theme_color", "颜色")
                                    }
                                },
                                selectedIndex = readerBackground.ordinal,
                                backdrop = LocalToolbarBackdrop.current,
                            ) { index ->
                                readerBackground = LyricReaderBackgroundStyle.entries[index]
                                readerPreferences.backgroundStyle = readerBackground
                            }
                        }
                        if (readerBackground == LyricReaderBackgroundStyle.COLOR) {
                            GlassDropdownPreference(
                                title = tr("lyric_reader_background_color", "查看歌词界面背景颜色"),
                                items = listOf(tr("default", "默认"), tr("follow_cover", "跟随封面"), tr("custom", "自定义")),
                                selectedIndex = readerBackgroundColorMode.ordinal,
                                backdrop = LocalToolbarBackdrop.current,
                            ) { index ->
                                readerBackgroundColorMode = LyricReaderBackgroundColorMode.entries[index]
                                readerPreferences.backgroundColorMode = readerBackgroundColorMode
                            }
                            if (readerBackgroundColorMode == LyricReaderBackgroundColorMode.FOLLOW_COVER) {
                                val useOklab = readerUsesOklab ?: app.settings.value.isOklabColor
                                GlassDropdownPreference(
                                    title = tr("color_extraction_mode", "取色模式"),
                                    items = listOf(
                                        tr("color_extraction_oklab", "Oklab 颜色"),
                                        tr("color_extraction_monet", "Monet 颜色"),
                                    ),
                                    selectedIndex = if (useOklab) 0 else 1,
                                    backdrop = LocalToolbarBackdrop.current,
                                ) { index ->
                                    val selectedOklab = index == 0
                                    readerPreferences.useOklabCoverColor = selectedOklab
                                    readerUsesOklab = selectedOklab
                                }
                            }
                            if (readerBackgroundColorMode == LyricReaderBackgroundColorMode.CUSTOM) {
                                ThemeSeedColorPreference(
                                    title = tr("choose_color", "选择颜色"),
                                    color = readerBackgroundColor,
                                    onPreviewColor = {},
                                    onDismissPreview = {},
                                ) { color ->
                                    readerPreferences.backgroundColor = color
                                    readerBackgroundColor = color
                                }
                            }
                        }
                    }
                }
            }
        }
        item(key = "lyrics_translation_interaction") {
            Group(tr("lyrics_group_translation_interaction", "翻译与交互")) {
                SettingRows("LyricsSettingsPage.lyrics_group_translation_interaction") {
                    field("llm_translation", tr("llm_translation", "大模型翻译")) { rowTitle ->
                        SettingsHighlightItem("llm_translation") {
                            Preference(
                                title = rowTitle,
                                summary = if (llmState.enabled) {
                                    llmState.activeModel().ifBlank {
                                        tr("llm_translation_enabled_summary", "使用兼容大模型智能翻译歌词")
                                    }
                                } else {
                                    null
                                },
                            ) { open("llm_translation") }
                        }
                    }
                    field("player_lyric_copy_mode", tr("player_lyric_copy_mode", "歌词复制方式")) { rowTitle ->
                        SettingsHighlightItem("lyric_copy_mode") {
                            GlassDropdownPreference(
                                title = rowTitle,
                                items = lyricCopyModeLabels(),
                                selectedIndex = state.lyricCopyMode.ordinal,
                                backdrop = LocalToolbarBackdrop.current,
                            ) { index ->
                                store.update { it.copy(lyricCopyMode = LyricCopyMode.entries[index]) }
                            }
                        }
                    }
                }
            }
        }
        item(key = "lyrics_external_display") {
            Group(tr("lyrics_group_external_lyrics", "桌面与系统歌词")) {
                SettingRows("LyricsSettingsPage.lyrics_group_external_lyrics") {
                    field("floating_lyrics_title", tr("floating_lyrics_title", "悬浮歌词")) { rowTitle ->
                        SettingsHighlightItem("floating_lyrics") {
                            SwitchPreference(
                                title = rowTitle,
                                summary = when {
                                    !canDrawFloatingLyrics -> tr(
                                        "floating_lyrics_perm_needed_summary",
                                        "需要授予悬浮窗权限，开启后可在应用外浮窗同步显示歌词并在系统媒体控件中快捷开关",
                                    )
                                    capsule.enabled -> if(capsule.locked) "胶囊位置已锁定，轻点展开，长按解锁" else "灵动胶囊 · ${capsule.style.title}，手势与退出动画可在下方设置"
                                    floatingConfig.enabled && floatingConfig.locked -> tr(
                                        "floating_lyrics_locked_summary",
                                        "已开启（当前已锁定防误触，可在通知栏或设置中解锁）",
                                    )
                                    floatingConfig.enabled -> tr(
                                        "floating_lyrics_enabled_summary",
                                        "已开启，轻触悬浮歌词可展开控制条并拖动调整位置",
                                    )
                                    else -> tr(
                                        "floating_lyrics_disabled_summary",
                                        "在应用外通过悬浮窗同步显示歌词，并联动系统媒体控件「词」按钮",
                                    )
                                },
                                checked = activeFloating && canDrawFloatingLyrics,
                            ) { checked ->
                                if (!checked) {
                                    pendingFloatingLyricsEnable = false
                                    floatingController.selectFloating(mode,false)
                                } else if (FloatingLyricsBrandAdapter.canDrawOverlays(context)) {
                                    canDrawFloatingLyrics = true
                                    floatingController.selectFloating(mode,true)
                                } else {
                                    showFloatingLyricsPermDialog = true
                                }
                            }
                        }
                    }
                    field("bluetooth_lyrics", tr("bluetooth_lyrics", "蓝牙歌词")) { rowTitle ->
                        SettingsHighlightItem("bluetooth_lyrics") {
                            SwitchPreference(
                                title = rowTitle,
                                summary = "开启后可在投放面板打开歌词网页，或将歌词同步到车机标题栏。",
                                checked = bluetoothLyricsEnabled,
                            ) { enabled ->
                                playbackPreferences.bluetoothLyricsEnabled = enabled
                                bluetoothLyricsEnabled = enabled
                                PlaybackService.activeInstance?.refreshBluetoothLyrics()
                            }
                        }
                    }
                    if (bluetoothLyricsEnabled) {
                        field("bluetooth_lyrics_stable", "蓝牙歌词防跳动") { _ ->
                            BluetoothTitlePreference(playbackPreferences, islandConfig)
                        }
                    }
                    field("customize", "悬浮歌词与灵动胶囊") { rowTitle ->
                        Preference(rowTitle, "${mode.title} · 切换样式、位置、动效与手势") { open("floating_lyrics") }
                    }
                    field("lyricon", "词幕 · Lyricon") { rowTitle ->
                        val status by app.lyriconProviderController.connection.collectAsState()
                        Preference(rowTitle, if (islandConfig.lyriconOutput() != null) lyriconStatus(status)
                            else "在状态栏同步逐字歌词、翻译、罗马音和对唱") { open("lyricon") }
                    }
                    field("system_island", tr("system_island_title", "系统灵动岛")) { rowTitle ->
                        SettingsHighlightItem("system_island") {
                            Preference(
                                title = rowTitle,
                                summary = tr(
                                    "system_island_entry_summary",
                                    "管理歌词岛、通知与 OriginOS 原子随身听",
                                ),
                            ) { open("system_island") }
                        }
                    }
                    field("island",islandLyricsTitle()) { rowTitle ->
                        SettingsHighlightItem("island_lyrics") {
                            Preference(
                                title = rowTitle,
                                summary = when (islandConfig.effectiveProvider) {
                                    HyperIslandLyricsProvider.LIVE_UPDATE -> liveUpdateLyricsSummary()
                                    HyperIslandLyricsProvider.HYPERLYRICS_ENHANCED -> tr(
                                        "island_lyrics_provider_hyperlyrics_enhanced",
                                        "HyperLyrics Enhanced 兼容实现",
                                    )
                                    HyperIslandLyricsProvider.AURA_PLAYER -> if (islandConfig.enabled) {
                                        tr(
                                            "island_lyrics_entry_enabled_summary",
                                            "已开启，点击配置摘要态图标、展开样式与 Shizuku 限制绕过",
                                        )
                                    } else {
                                        tr(
                                            "island_lyrics_entry_summary",
                                            "在小米超级岛同步显示实时歌词，支持摘要态图标、展开卡片与可选 Shizuku 绕过",
                                        )
                                    }
                                },
                            ) { open("island_lyrics") }
                        }
                    }
                }
            }
        }
    }

    FloatingLyricsOverlayPermissionDialog(
        show = showFloatingLyricsPermDialog,
        onDismiss = { showFloatingLyricsPermDialog = false },
        onGrantClick = {
            showFloatingLyricsPermDialog = false
            pendingFloatingLyricsEnable = true
            FloatingLyricsBrandAdapter.openOverlayPermissionSettings(context)
        },
    )
}
