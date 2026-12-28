// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.LocalSearchField
import btm.m.auraplayer.data.SEARCH_DEBOUNCE_MS_RANGE
import btm.m.auraplayer.data.SEARCH_HISTORY_LIMITS
import btm.m.auraplayer.data.SearchContentScope
import btm.m.auraplayer.data.SearchSettingsConfig
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import kotlin.math.roundToInt

internal fun searchContentScopeLabel(scope: SearchContentScope): String = when (scope) {
    SearchContentScope.LOCAL -> tr("local", "本地")
    SearchContentScope.CLOUD -> tr("cloud", "云端")
}

internal fun formatSearchSourcesSummary(
    sources: Set<SearchContentScope>,
    cloudDisabled: Boolean,
): String {
    val effective = if (cloudDisabled) {
        setOf(SearchContentScope.LOCAL)
    } else {
        sources.ifEmpty { setOf(SearchContentScope.LOCAL) }
    }
    val ordered = SearchContentScope.entries.filter { it in effective }
    return ordered.joinToString(" + ") { searchContentScopeLabel(it) }
}

internal fun toggleSearchContentScope(
    current: Set<SearchContentScope>,
    target: SearchContentScope,
    cloudDisabled: Boolean,
): Set<SearchContentScope> {
    if (cloudDisabled) return setOf(SearchContentScope.LOCAL)
    val base = current.ifEmpty { setOf(SearchContentScope.LOCAL) }
    return if (target in base) {
        val next = base - target
        next.ifEmpty { base }
    } else {
        base + target
    }
}

internal fun localSearchFieldLabel(field: LocalSearchField): String = when (field) {
    LocalSearchField.TITLE -> tr("search_field_title", "歌曲标题")
    LocalSearchField.ARTIST -> tr("search_field_artist", "艺术家")
    LocalSearchField.ALBUM -> tr("search_field_album", "专辑")
    LocalSearchField.FILENAME -> tr("search_field_filename", "文件名")
}

internal fun formatLocalSearchFieldsSummary(fields: Set<LocalSearchField>): String {
    val effective = fields.ifEmpty { LocalSearchField.DEFAULT_SET }
    return LocalSearchField.entries.filter { it in effective }.joinToString(" / ") { localSearchFieldLabel(it) }
}

internal fun toggleLocalSearchField(
    current: Set<LocalSearchField>,
    target: LocalSearchField,
): Set<LocalSearchField> {
    val base = current.ifEmpty { LocalSearchField.DEFAULT_SET }
    return if (target in base) {
        val next = base - target
        next.ifEmpty { base }
    } else {
        base + target
    }
}

@Composable
internal fun SearchSettingsPage(model: AuraViewModel, padding: PaddingValues) {
    val settings = model.settings.value
    val search = settings.search
    val cloudDisabled = settings.cloudDisabled
    val backdrop = LocalToolbarBackdrop.current
    var confirmClearHistory by remember { mutableStateOf(false) }

    fun updateSearch(transform: (SearchSettingsConfig) -> SearchSettingsConfig) {
        model.updateSettings { it.copy(search = transform(it.search).normalized()) }
    }

    val availableScopes = if (cloudDisabled) {
        listOf(SearchContentScope.LOCAL)
    } else {
        SearchContentScope.entries
    }
    val activeScopes = search.effectiveSources(cloudDisabled)
    val selectedScopeIndices = availableScopes.mapIndexedNotNull { idx, scope ->
        idx.takeIf { scope in activeScopes }
    }.toSet()
    val effectiveDefaultScope = search.effectiveDefaultScope(cloudDisabled)
    val defaultCategories = search.categories(effectiveDefaultScope, settings.cloudSearchSource, settings.activePlatforms)

    val layoutEditor=rememberStudio()
    SettingsSections(layoutEditor,"settings.Search",padding) {
        item(key = "scope") {
            Group(tr("search_settings_scope", "搜索内容与来源")) {
                val categoryIndex = defaultCategories.indexOf(search.defaultCategory).takeIf { it >= 0 } ?: 0
                SettingRows("SearchSettingsPage.search_settings_scope") {
                    field("search_content_sources", tr("search_content_sources", "搜索内容")) { rowTitle ->
                        GlassMultiSelectDropdownPreference(
                            title = rowTitle,
                            items = availableScopes.map { searchContentScopeLabel(it) },
                            selectedIndices = selectedScopeIndices,
                            summaryText = formatSearchSourcesSummary(activeScopes, cloudDisabled),
                            enabled = !cloudDisabled,
                            backdrop = backdrop,
                        ) { index ->
                            val target = availableScopes.getOrNull(index) ?: return@GlassMultiSelectDropdownPreference
                            updateSearch { current ->
                                val nextSources = toggleSearchContentScope(current.sources, target, cloudDisabled)
                                val nextDefault = if (current.defaultScope in nextSources) current.defaultScope else nextSources.first()
                                current.copy(sources = nextSources, defaultScope = nextDefault)
                            }
                        }
        
                        BlurAnimatedVisibility(
                            visible = !cloudDisabled && activeScopes.size > 1,
                            label = "search-default-scope",
                        ) {
                            val scopeOptions = SearchContentScope.entries
                            GlassDropdownPreference(
                                title = tr("default_search_source", "默认搜索源"),
                                items = scopeOptions.map { searchContentScopeLabel(it) },
                                selectedIndex = scopeOptions.indexOf(effectiveDefaultScope).coerceAtLeast(0),
                                backdrop = backdrop,
                            ) { index ->
                                updateSearch { it.copy(defaultScope = scopeOptions[index]) }
                            }
                        }
        
                        BlurAnimatedVisibility(
                            visible = !cloudDisabled && SearchContentScope.CLOUD in activeScopes,
                            label = "search-cloud-provider",
                        ) {
                            val providers = model.settings.value.activePlatforms
                            GlassDropdownPreference(
                                title = tr("cloud_search_source", "云端搜索内容"),
                                items = providers.map(::sourceLabel),
                                selectedIndex = providers.indexOf(settings.cloudSearchSource).coerceAtLeast(0),
                                backdrop = backdrop,
                            ) { index ->
                                model.updateSettings { it.copy(cloudSearchSource = providers[index]) }
                            }
                        }
                    }
                    field("search_lyrics", tr("search_lyrics", "搜索歌词")) { rowTitle ->
                        SwitchPreference(
                            title = rowTitle,
                            summary = tr("search_lyrics_summary", "在综合搜索中匹配歌词，并显示歌词分类"),
                            checked = search.searchLyrics,
                            onCheckedChange = { checked -> updateSearch { it.copy(searchLyrics = checked) } },
                        )
                    }
                    field("search_show_category_tabs", tr("search_show_category_tabs", "显示分类筛选栏")) { rowTitle ->
                        SwitchPreference(
                            title = rowTitle,
                            summary = tr("search_show_category_tabs_summary", "关闭后隐藏搜索界面中的综合、单曲、专辑等分类标签，结果列表自动上移"),
                            checked = search.showCategoryTabs,
                            onCheckedChange = { checked -> updateSearch { it.copy(showCategoryTabs = checked) } },
                        )
                    }
                    field("search_default_category", tr("search_default_category", "默认搜索分类")) { rowTitle ->
                        GlassDropdownPreference(
                            title = rowTitle,
                            items = defaultCategories.map { searchCategoryLabel(it) },
                            selectedIndex = categoryIndex,
                            backdrop = backdrop,
                        ) { index ->
                            updateSearch { it.copy(defaultCategory = defaultCategories[index]) }
                        }
                    }
                }
            }
        }

        item(key = "local_matching") {
            BlurAnimatedVisibility(
                visible = SearchContentScope.LOCAL in activeScopes,
                label = "search-local-group",
            ) {
                Group(tr("search_settings_local", "本地搜索匹配")) {
                    val fields = LocalSearchField.entries
                    val selectedFieldIndices = fields.mapIndexedNotNull { idx, field ->
                        idx.takeIf { field in search.localFields }
                    }.toSet()
                    SettingRows("SearchSettingsPage.search_settings_local") {
                        field("search_local_fields", tr("search_local_fields", "本地匹配字段")) { rowTitle ->
                            GlassMultiSelectDropdownPreference(
                                title = rowTitle,
                                items = fields.map { localSearchFieldLabel(it) },
                                selectedIndices = selectedFieldIndices,
                                summaryText = formatLocalSearchFieldsSummary(search.localFields),
                                backdrop = backdrop,
                            ) { index ->
                                val target = fields.getOrNull(index) ?: return@GlassMultiSelectDropdownPreference
                                updateSearch { it.copy(localFields = toggleLocalSearchField(it.localFields, target)) }
                            }
                        }
                        field("search_multi_keyword", tr("search_multi_keyword", "多关键词分词匹配")) { rowTitle ->
                            SwitchPreference(
                                title = rowTitle,
                                summary = tr("search_multi_keyword_summary", "使用空格分隔多个关键词时，同时匹配全部关键词"),
                                checked = search.multiKeyword,
                                onCheckedChange = { checked -> updateSearch { it.copy(multiKeyword = checked) } },
                            )
                        }
                        field("search_ignore_case", tr("search_ignore_case", "忽略大小写")) { rowTitle ->
                            SwitchPreference(
                                title = rowTitle,
                                summary = tr("search_ignore_case_summary", "匹配英文歌曲、艺术家与文件名时不区分字母大小写"),
                                checked = search.ignoreCase,
                                onCheckedChange = { checked -> updateSearch { it.copy(ignoreCase = checked) } },
                            )
                        }
                        field("search_prioritize_title", tr("search_prioritize_title", "优先展示标题匹配")) { rowTitle ->
                            SwitchPreference(
                                title = rowTitle,
                                summary = tr("search_prioritize_title_summary", "在本地歌曲结果中，标题命中的曲目优先排在前面"),
                                checked = search.prioritizeTitleMatch,
                                onCheckedChange = { checked -> updateSearch { it.copy(prioritizeTitleMatch = checked) } },
                            )
                        }
                    }
                }
            }
        }

        item(key = "behavior") {
            Group(tr("search_settings_behavior", "交互与体验")) {
                SettingRows("SearchSettingsPage.search_settings_behavior") {
                    field("search_restore_on_back", tr("search_restore_on_back", "保留搜索界面")) { rowTitle ->
                        SwitchPreference(
                            title = rowTitle,
                            summary = tr("search_restore_on_back_summary", "从搜索结果进入详情后，返回时恢复搜索界面与当前结果"),
                            checked = search.restoreSearchOnBack,
                            onCheckedChange = { checked -> updateSearch { it.copy(restoreSearchOnBack = checked) } },
                        )
                    }
                    field("search_remember_query", tr("search_remember_query", "保留上次搜索关键词")) { rowTitle ->
                        SwitchPreference(
                            title = rowTitle,
                            summary = tr("search_remember_query_summary", "重新打开搜索界面时保留上次输入的关键词与结果"),
                            checked = search.rememberQuery,
                            onCheckedChange = { checked -> updateSearch { it.copy(rememberQuery = checked) } },
                        )
                    }
                    field("search_remember_filters", tr("search_remember_filters", "记住上次搜索筛选")) { rowTitle ->
                        SwitchPreference(
                            title = rowTitle,
                            summary = tr("search_remember_filters_summary", "重新打开搜索界面时沿用上次的搜索源与分类，关闭则每次恢复默认项"),
                            checked = search.rememberFilters,
                            onCheckedChange = { checked -> updateSearch { it.copy(rememberFilters = checked) } },
                        )
                    }
                    field("search_close_on_play", tr("search_close_on_play", "点击播放后关闭搜索")) { rowTitle ->
                        SwitchPreference(
                            title = rowTitle,
                            summary = tr("search_close_on_play_summary", "点击搜索结果中的歌曲开始播放后自动收起搜索界面"),
                            checked = search.closeOnPlay,
                            onCheckedChange = { checked -> updateSearch { it.copy(closeOnPlay = checked) } },
                        )
                    }
                    field("search_show_result_more", tr("search_show_result_more", "显示结果快捷菜单")) { rowTitle ->
                        SwitchPreference(
                            title = rowTitle,
                            summary = tr("search_show_result_more_summary", "在歌曲搜索结果末尾显示更多操作按钮（下载、加入队列、收藏等）"),
                            checked = search.showResultMore,
                            onCheckedChange = { checked -> updateSearch { it.copy(showResultMore = checked) } },
                        )
                    }
                    field("search_debounce_ms", tr("search_debounce_ms", "实时搜索防抖延迟")) { rowTitle ->
                        SliderPreference(
                            title = rowTitle,
                            value = search.debounceMs.toFloat(),
                            range = SEARCH_DEBOUNCE_MS_RANGE.first.toFloat()..SEARCH_DEBOUNCE_MS_RANGE.last.toFloat(),
                            valueText = "${search.debounceMs} ms",
                            steps = (SEARCH_DEBOUNCE_MS_RANGE.last - SEARCH_DEBOUNCE_MS_RANGE.first) / 50 - 1,
                            defaultValue = 300f,
                        ) { value ->
                            val snapped = ((value.roundToInt() + 25) / 50) * 50
                            updateSearch { it.copy(debounceMs = snapped) }
                        }
                    }
                }
            }
        }

        item(key = "history") {
            Group(tr("search_settings_history", "搜索历史")) {
                SettingRows("SearchSettingsPage.search_settings_history") {
                    field("search_history_enabled", tr("search_history_enabled", "启用搜索历史")) { rowTitle ->
                        SwitchPreference(
                            title = rowTitle,
                            summary = tr("search_history_enabled_summary", "在搜索框为空时展示最近搜索关键词，点击可快速搜索"),
                            checked = search.historyEnabled,
                            onCheckedChange = { checked -> updateSearch { it.copy(historyEnabled = checked) } },
                        )
                        BlurAnimatedVisibility(
                            visible = search.historyEnabled,
                            label = "search-history-options",
                        ) {
                            Column {
                                GlassDropdownPreference(
                                    title = tr("search_history_limit", "历史记录数量上限"),
                                    items = SEARCH_HISTORY_LIMITS.map { tr("search_history_limit_option", "%d 条").format(it) },
                                    selectedIndex = SEARCH_HISTORY_LIMITS.indexOf(search.historyLimit).coerceAtLeast(0),
                                    backdrop = backdrop,
                                ) { index ->
                                    updateSearch { it.copy(historyLimit = SEARCH_HISTORY_LIMITS[index]) }
                                }
                                val historyCount = model.searchHistory.size
                                Preference(
                                    title = tr("search_history_clear", "清空搜索历史"),
                                    summary = if (historyCount > 0) {
                                        tr("search_history_count", "当前已保存 %d 条记录").format(historyCount)
                                    } else {
                                        tr("search_history_empty", "暂无搜索记录")
                                    },
                                ) {
                                    if (historyCount > 0) confirmClearHistory = true
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    WindowDialog(
        show = confirmClearHistory,
        title = tr("search_history_clear_title", "清空搜索历史？"),
        summary = tr("search_history_clear_summary", "将移除所有已保存的最近搜索关键词"),
        onDismissRequest = { confirmClearHistory = false },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GlassDialogButton({ confirmClearHistory = false }, Modifier.weight(1f)) {
                Text(tr("cancel", "取消"))
            }
            GlassDialogButton(
                onClick = {
                    model.clearSearchHistory()
                    confirmClearHistory = false
                },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text(tr("clear", "清空"))
            }
        }
    }
}
