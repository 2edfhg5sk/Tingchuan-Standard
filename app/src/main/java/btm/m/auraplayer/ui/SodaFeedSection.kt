// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import kotlin.math.abs
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.sync.withPermit

/** Observe after the row recognisers. Never steal a carousel, a vertical scroll or a tap. */
@Composable internal fun Modifier.sodaModeSwipe(enabled: Boolean, open: () -> Unit): Modifier {
    val action by rememberUpdatedState(open)
    if (!enabled) return this
    return pointerInput(Unit) {
        val threshold = 48.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var captured = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                val change = event.changes.singleOrNull() ?: break
                if (change.id != down.id || !change.pressed) break
                // A clickable consumes DOWN. Only a child that claims movement owns the gesture.
                if (change.position == change.previousPosition) continue
                if (change.isConsumed && !captured) break
                val delta = change.position - down.position
                if (delta.x > viewConfiguration.touchSlop || abs(delta.y) > maxOf(viewConfiguration.touchSlop, abs(delta.x) * 0.65f)) break
                if (-delta.x > viewConfiguration.touchSlop) captured = true
                if (captured) change.consume()
                if (captured && delta.x < -threshold) {
                    action()
                    break
                }
            }
        }
    }
}

@Composable internal fun SodaListeningModesPage(model: AuraViewModel, padding: PaddingValues, open: (String) -> Unit) {
    val account = model.catalogAccount(QS)
    val owner = account.profile?.id
    val active = model.cloudEnabled && QS in model.settings.value.activePlatforms
    var retry by remember { mutableIntStateOf(0) }
    var scenes by remember(owner, account.loginEpoch) { mutableStateOf<List<SodaScene>?>(null) }
    LaunchedEffect(owner, account.loginEpoch, retry, active) {
        if (active && owner != null) {
            scenes = null
            scenes = loadSection { account.sodaScenes() }.filter { (it.id.toLongOrNull() ?: 0L) > 0L && it.title.isNotBlank() }
                .distinctBy { it.id }.distinctBy { it.title.trim() }
        }
    }
    val scope = rememberCoroutineScope()
    val coverSlots = remember { kotlinx.coroutines.sync.Semaphore(4) }
    var loading by remember(owner, account.loginEpoch) { mutableStateOf<String?>(null) }
    var failure by remember(owner, account.loginEpoch) { mutableStateOf<String?>(null) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val epochKey = account.loginEpoch
    val day = AccountWire.today()
    val attempted = remember(owner, epochKey, day, retry) { mutableSetOf<String>() }
    LaunchedEffect(owner, epochKey, day, scenes, active, loading) {
        if (!active || loading != null) return@LaunchedEffect
        account.prepareModeCovers()
        if (owner == null) {
            if (account.modeCovers[""] == null) {
                val songs = loadSection { withContext(Dispatchers.IO) { CatalogClient.sodaDirectory("") } }
                ensureActive()
                if (account.loginEpoch == epochKey && account.profile == null) account.rememberModeCover("", songs)
            }
            return@LaunchedEffect
        }
        val blocks = scenes.orEmpty().chunked(6).associateBy { "scene:" + it.first().id }
        // Each rounded scene card contains several rows. Only sample rows inside the viewport.
        snapshotFlow {
            val info = listState.layoutInfo
            if (listState.isScrollInProgress) emptyList() else info.visibleItemsInfo.flatMap { item ->
                if (item.key == "personal") listOf("", "familiar", "fresh")
                else {
                    val block = blocks[item.key.toString()].orEmpty()
                    block.mapIndexedNotNull { i, scene ->
                        val top = item.offset + item.size * i / block.size
                        val bottom = item.offset + item.size * (i + 1) / block.size
                        if (bottom > info.viewportStartOffset && top < info.viewportEndOffset) "scene:" + scene.id else null
                    }
                }
            }
        }.collectLatest { visible ->
            val todo = visible.filter { it !in attempted && it !in account.modeCovers }
            coroutineScope {
                todo.map { mode ->
                    async {
                        coverSlots.withPermit {
                            if (!active || mode in attempted || mode in account.modeCovers) return@withPermit
                            if (account.loginEpoch != epochKey || account.profile?.id != owner) return@withPermit
                            attempted.add(mode)
                            val page = try { account.sodaFeed(mode, emptyList(), 1) }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { null }
                            ensureActive()
                            if (page?.status == 0 && account.loginEpoch == epochKey && account.profile?.id == owner)
                                account.rememberModeCover(mode, page.songs)
                        }
                    }
                }.awaitAll()
            }
        }
    }
    fun choose(mode: String, title: String) {
        if (loading != null || !active) return
        val epoch = account.loginEpoch
        loading = title
        failure = null
        scope.launch {
            try {
                val started = account.modeHistory.enter(
                    owner, epoch, mode, account.refreshSodaModes,
                    valid = { isActive && account.profile?.id == owner && account.loginEpoch == epoch &&
                        model.cloudEnabled && QS in model.settings.value.activePlatforms },
                    directory = { withContext(Dispatchers.IO) { CatalogClient.sodaDirectory("") } },
                    request = { ids, count -> account.sodaNextFeed(mode, ids, count) }
                ) { page ->
                    account.rememberModeCover(mode, page.items)
                    if (owner == null) model.startSodaMode(title, page.items)
                    else {
                        val feed = model.feedContent(PlatformPage.Feed(QS, owner, loginEpoch = epoch, mode = mode), title, page.items)
                        feed.offset = page.nextOffset
                        feed.hasMore = page.hasMore
                        model.playFeed(feed)
                    }
                }
                if (!started) failure = title
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failure = title
            } finally { loading = null }
        }
    }
    @Composable fun Mode(title: String, mode: String, hint: String = "", art:String = "") {
        val subtitle = when (title) {
            loading -> "正在加载…"
            failure -> "暂无新歌曲，可重试或关闭刷新"
            else -> hint
        }
        Preference(title, subtitle.takeIf { it.isNotBlank() }, loading == null && active,
            startAction={ ModeArtwork(mode, account.modeCovers[mode] ?: art) }) { choose(mode, title) }
    }
    LazyColumn(pageContentModifier(), state = listState, contentPadding = padding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (active) item("refresh") {
            Group("沉浸播放 · 上下滑动切歌") {
                SwitchPreference("每次进入时刷新推荐",
                    if (!account.refreshSodaModes) "本次运行中，再次点选同一模式时沿用上一批"
                    else if (owner == null) "点选时重新排列汽水精选，优先播放上次靠后的歌曲"
                    else "点选模式时获取新一批，优先避开最近推荐过的歌曲",
                    account.refreshSodaModes, loading == null, account::changeSodaRefresh)
            }
        }
        if (!active || owner == null) {
            item { Group("我的汽水") {
                if (active) Mode("汽水精选", "", "访客模式")
                Preference("登录汽水音乐", "同步个人偏好与场景", active, startAction={ ModeArtwork("account","") }) { open("catalog_login:$QS") }
            } }
            return@LazyColumn
        }
        item("personal") {
            Column {
                HomeSectionHeader("按口味听")
                SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
                    Mode("今日推荐", "", "跟随你的听歌习惯")
                    Mode("熟悉模式", "familiar", "多听偏爱的风格")
                    Mode("新鲜模式", "fresh", "发现不同的声音")
                }
            }
        }
        val rows = scenes
        item("header") { HomeSectionHeader("按场景听" + (rows?.takeIf { it.isNotEmpty() }?.let { " · ${it.size}" } ?: "")) }
        if (rows.isNullOrEmpty()) {
            item { SeamlessCard(Modifier.fillMaxWidth(),cornerRadius=24.dp,insideMargin=PaddingValues(0.dp)) {
                Preference(if (rows == null) "正在获取场景…" else "暂未获取场景，点按重试", enabled = rows != null,
                    startAction={ ModeArtwork("retry","") }) { retry++ }
            } }
        } else {
            items(rows.chunked(6), key = { "scene:" + it.first().id }) { block ->
                SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
                    block.forEach { row ->
                        Mode(row.title, "scene:${row.id}",art=row.image)
                    }
                }
            }
        }
    }
}

