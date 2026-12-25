package btm.m.auraplayer.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import kotlinx.coroutines.CancellationException

@Composable
internal fun CatalogPage(model: AuraViewModel, id: String, padding: PaddingValues, showSource: Boolean = true, open: ((String) -> Unit)? = null, searchNow: Boolean = false) = key(id) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val saved = tab==2
    val account=model.catalogAccount(id)
    var query by rememberSaveable { mutableStateOf("") }
    var edit by rememberSaveable { mutableStateOf(searchNow) }
    var draft by rememberSaveable { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    var offset by remember(query,account.profile?.id) { mutableIntStateOf(0) }
    var next by remember(query,account.profile?.id) { mutableStateOf<Int?>(null) }
    var hits by remember(query,account.profile?.id) { mutableStateOf(emptyList<MusicSearchHit>()) }
    var busy by remember(query) { mutableStateOf(true) }
    var failed by remember(query) { mutableStateOf(false) }
    val enabled = !model.settings.value.cloudDisabled
    val configured = CatalogClient.endpoint(model.app,id).isNotBlank()
    val label = sourceLabel(id)
    val hint = when {
        id == QS && account.profile!=null -> "搜索歌曲，或粘贴汽水歌曲、歌单分享链接"
        id == QS && !configured -> "在公开歌单内搜索，或粘贴汽水歌曲、歌单分享链接"
        id == QS -> "搜索歌曲，或粘贴汽水分享链接"
        else -> "搜索歌名或歌手"
    }
    val identity=account.profile?.id
    LaunchedEffect(enabled, query, offset, retry, tab, identity) {
        if (tab!=0) return@LaunchedEffect
        if (!enabled) { hits = emptyList(); busy = false; return@LaunchedEffect }
        busy = true; failed = false
        try {
            val page = CatalogClient.search(model, id, query, offset)
            val previousSize = hits.size
            hits = ((if (offset == 0) emptyList() else hits) + page.items).distinctBy { it.song?.key }
            next = page.nextOffset.takeIf { page.hasMore && it > offset && (offset == 0 || hits.size > previousSize) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        finally { busy = false }
    }
    val kugouLiked = if (id == KG) model.kugouLikedSongs else if (id == KG_APP) model.kugouAppLikedSongs else emptyList()
    val qqLiked = if (id == PROVIDER_QQ) model.qqLikedSongs else emptyList()
    val qqMuted = if (id == PROVIDER_QQ) model.qqMutedLikes else emptySet()
    val songs = remember(hits, saved, model.history.revision, enabled, kugouLiked, qqLiked, qqMuted) {
        if (!enabled) emptyList() else if (saved) {
            val local = model.savedWorkshopSongs(model.history.favorites()).filter { it.provider == id }
            when (id) {
                KG -> (local + model.effectiveKugouLiked()).distinctBy { it.key }
                KG_APP -> (local + model.effectiveKugouAppLiked()).distinctBy { it.key }
                PROVIDER_QQ -> (local + model.effectiveQqLiked()).distinctBy { it.key }
                else -> local
            }
        } else hits.mapNotNull { it.song }
    }
    val alternatives = !saved && songs.any { it.provider != id }
    val subtitles = remember(hits, alternatives) {
        if (!alternatives) emptyMap() else hits.mapNotNull { hit ->
            hit.song?.let { it.key to hit.subtitle.substringAfter("其他来源 · ").substringBefore(" · ") }
        }.toMap()
    }
    if (tab==1) {
        PlatformCloud(model,id,padding,open,returnToCatalog = { tab=0 })
    } else LazyColumn(pageContentModifier(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showSource) item { HomeSectionHeader(label) }
        item {
            CatalogTabs(id,tab) { tab=it }
        }
        if (!saved && enabled) item {
            Group(if (query.isEmpty()) (if (id == QS) "精选歌单" else "华语新歌 · 搜索结果") else "搜索结果") {
                Preference(query.ifBlank { tr("search", "搜索") }, hint) { draft = query; edit = true }
                if (query.isNotEmpty()) Preference("返回推荐") { query = "" }
                if (alternatives) Preference("其他来源", "汽水未返回结果，以下为其他来源的候选歌曲。", false) {}
                if (songs.isNotEmpty()) Preference(tr("play_all", "播放全部"), "已加载 ${songs.size} 首 · 播放取决于音源和授权") { model.play(songs) }
            }
        }
        itemsIndexed(songs, key = { _, song -> song.key }) { index, song ->
            subtitles[song.key]?.takeIf { it.isNotBlank() }?.let { HomeSectionHeader(it) }
            SongRow(song, model, onClick = { model.play(songs, index) })
        }
        item {
            when {
                saved && songs.isEmpty() -> EmptyState("暂无本机收藏", "收藏的${label}歌曲会显示在这里")
                saved -> Unit
                !enabled -> EmptyState("云端功能已关闭")
                busy -> EmptyState("正在加载…")
                failed -> EmptyState("暂时无法读取曲库", "请检查网络或音源服务设置", "重试") { retry++ }
                next != null -> Preference("加载更多") { next?.let { offset = it } }
                songs.isEmpty() -> EmptyState("未找到歌曲", hint, "重新搜索") { draft = query; edit = true }
                else -> Preference("重新加载") { offset = 0; retry++ }
            }
        }
    }
    AuraInputSheet(edit, label, { edit = false }, { query = draft.trim(); offset = 0; retry++; edit = false },
        summary = hint, confirmLabel = tr("search", "搜索")) {
        MochiFormField(draft, { draft = it.take(512) }, Modifier.fillMaxWidth(), label = tr("search", "搜索"), singleLine = true)
    }
}

@Composable private fun CatalogTabs(id:String,tab:Int,select:(Int)->Unit) {
    AuraSegmentedControl(listOf(if (id==QS) "精选" else "歌曲","账号歌单","本机收藏"),tab,Modifier.fillMaxWidth(),onSelected=select)
}

