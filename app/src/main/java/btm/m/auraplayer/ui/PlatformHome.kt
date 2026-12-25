// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.foundation.background
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun PlatformExplore(model: AuraViewModel, id: String, padding: PaddingValues, open: (String) -> Unit, initialTab: Int) = if(id==KW || id==BD) key(id) { ExtraHome(model,id,padding,open,initialTab) } else key(id) {
    val account = model.catalogAccount(id)
    val soda = id == QS
    var selectedTab by rememberSaveable(id) { mutableIntStateOf(if (soda) initialTab else conceptTabIndex(initialTab)) }
    val options = if (soda) listOf("听歌模式", "汽水榜单") else listOf("频道", "榜单")
    val tab = selectedTab.coerceIn(options.indices)
    val profile = account.profile
    val compact = LocalConfiguration.current.screenHeightDp < 480
    val controls: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // AppPage records this row into its toolbar layer. Sampling it here creates a draw cycle.
            AuraSegmentedControl(options, tab, Modifier.weight(1f), backdrop = null) {
                selectedTab = it
                AppJournal.record(AppEvent.CHANGE_TAB, id, it)
            }
            Box(Modifier.size(42.dp).clip(CircleShape).background(MiuixTheme.colorScheme.surfaceVariant)
                .clickable { open("catalog_login:$id") }, contentAlignment = Alignment.Center) {
                Text(profile?.name?.take(1) ?: "登录", fontSize = 13.sp, color = MiuixTheme.colorScheme.primary)
            }
        }
    }
    val content: @Composable () -> Unit = {
        if (model.cloudEnabled) {
            if (soda && tab == 0) SodaListeningModesPage(model, PaddingValues(0.dp), open)
            else if (soda) SodaRanking(model)
            else AnimatedMainTabs(tab) { page -> ConceptHome(model, page, open,id) }
        } else EmptyState("云端功能已关闭")
    }
    if (compact && LocalConfiguration.current.screenWidthDp >= 590) {
        Row(Modifier.fillMaxSize().padding(padding), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.width(if (soda) 213.dp else 263.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HomeSectionHeader(sourceLabel(id))
                controls()
            }
            Box(Modifier.weight(1f).fillMaxHeight()) { content() }
        }
    } else Column(Modifier.fillMaxSize().padding(padding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        controls()
        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
    }
}

@Composable
private fun SodaRanking(model: AuraViewModel) {
    var attempt by remember { mutableIntStateOf(0) }
    var chosen by rememberSaveable { mutableIntStateOf(0) }
    var discovered by remember(attempt) { mutableStateOf<List<SodaLists.Chart>?>(null) }
    LaunchedEffect(attempt) {
        discovered = loadSection { withContext(Dispatchers.IO) { SodaLists.charts(refresh = attempt > 0) } }
    }
    val charts = discovered.orEmpty()
    val current = charts.getOrNull(chosen) ?: charts.firstOrNull()
    var ranking by remember(attempt, current?.id) { mutableStateOf<SodaLists.Chart?>(null) }
    LaunchedEffect(attempt, current?.id) {
        if (current != null) ranking = try {
            withContext(Dispatchers.IO) { SodaLists.full(current, refresh = attempt > 0) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { current }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (charts.size > 1) AuraSegmentedControl(charts.map { it.title }, charts.indexOfFirst { it.id == current?.id }.coerceAtLeast(0),
            Modifier.fillMaxWidth(), backdrop = null, scrollable = charts.size > 4) { chosen = it }
        val chart = ranking
        val rows = chart?.songs
        if (chart != null && !rows.isNullOrEmpty()) {
            if (chart.fromCache || !chart.complete) {
                val status = when {
                    chart.fromCache -> "刷新失败，正在显示上次的 ${rows.size} 首"
                    chart.total == null -> "已加载 ${rows.size} 首，暂未确认总数"
                    else -> "已加载 ${rows.size} / ${chart.total} 首"
                }
                Preference(status, "点按重新获取榜单") { attempt++ }
            }
            key(chart.id) {
                CollectionPage(model=model,padding=PaddingValues(0.dp),cloud=null,
                    collection=MusicCollection("soda:rank:${chart.id}",chart.title,"汽水音乐",rows,pickerCover("",rows)))
            }
        } else {
            LazyColumn(pageContentModifier(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    discovered == null || current != null && ranking == null -> item { EmptyState("正在加载榜单…") }
                    else -> item { EmptyState("榜单暂不可用", "", "重试") { attempt++ } }
                }
            }
        }
    }
}

internal suspend fun <T> loadSection(block: suspend () -> List<T>): List<T> = try { block() }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { emptyList() }
    catch (_: LinkageError) { emptyList() }

// Routes 1 and 2 are persisted and used by cloud and aggregate entry points.
// Old route 0 (removed recommendations) opens channels.
internal fun conceptTabIndex(route: Int) = if (route == 2) 1 else 0

@Composable
private fun ConceptHome(model: AuraViewModel, tab: Int, open: (String) -> Unit, provider:String) = key(tab) {
    val service = model.app.concept
    val charts = tab == 1
    val section = if (charts) ConceptShelf.CHARTS else ConceptShelf.CHANNELS
    var attempt by remember { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf(emptyList<ConceptCollection>()) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(attempt) {
        loading = true
        rows = loadSection { conceptCollections(checkNotNull(service.discovery(section)), section) }.distinctBy { it.id }
        loading = false
    }
    LazyColumn(pageContentModifier(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Preference("搜索音乐", "歌曲、歌手") { open("catalog_search:$provider") } }
        if (rows.isNotEmpty()) item { HomeSectionHeader(if (charts) "音乐榜单" else "歌单频道") }
        items(rows, key = { it.id }) { row ->
            SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 20.dp, insideMargin = PaddingValues(12.dp), onClick = { model.openPlatformShelf(row,provider) }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Artwork(row.cover, Modifier.size(76.dp), cornerRadius = 12.dp)
                    Text(row.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        item { when {
            loading -> Preference("正在加载…", enabled = false) {}
            rows.isEmpty() -> Preference(if (charts) "重新加载榜单" else "重新加载频道", "部分内容暂不可用") { attempt++ }
            else -> Preference("刷新") { attempt++ }
        } }
        if (!loading && rows.isEmpty()) item { Preference("浏览其他歌曲") { open("catalog:$provider") } }
    }
}
