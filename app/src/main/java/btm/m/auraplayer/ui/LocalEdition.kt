// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import kotlinx.coroutines.*

/** Do not consume account radio cursors (or refresh the displayed directory) to build a local row. */
internal suspend fun AuraViewModel.candidatesFor(id: String, seeds: List<Song>, round: Int): List<Song> = when (id) {
    "local" -> songs.drop(60).take(150)
    "netease" -> {
        val seed = seeds.getOrNull(round % seeds.size.coerceAtLeast(1))
        val similar = if (seed != null) loadSection { app.api.similarSongs(seed.id, limit = 40) } else emptyList()
        val playlist = cloudRecommendedPlaylists.filter { it.section == "recommended" }.drop(round).firstOrNull()
        similar + if (playlist != null) loadSection { app.api.playlistSongs(playlist.id, limit = 40).items }
            else loadSection { app.api.discoverySongs() }
    }
    "qq" -> loadQqRecommendedSingles(round + 1, emptySet())
    KG -> app.concept.newSongs(round + 1)
    KG_APP -> app.concept.newSongs(round + 1).map { it.forKugou(KG_APP) }
    KW, BD -> extraDiscovery(this, id, round + 1)
    QS -> withContext(Dispatchers.IO) {
        val picks = seeds.filter { it.uri.isNotBlank() }.distinctBy { it.artist }.take(100)
        val batches = (0..2).mapNotNull { i ->
            if (picks.isEmpty()) null else picks[(round * 7 + i * 13 + 5) % picks.size]
        }.distinctBy { it.key }.map { song ->
            async { loadSection { CatalogClient.sodaExpansion(song.uri.substringBefore('?').substringAfterLast('/')) } }
        }.awaitAll()
        MixRank.shelves(batches, 150)
    }
    else -> emptyList()
}

@Composable
internal fun LocalEditionSection(
    model: AuraViewModel, providers: List<String>, shown: List<Song>, inset: Dp,
    reserve: List<Song> = emptyList(), recent: List<Song> = emptyList(), saved: List<Song> = emptyList(),
    combined: Boolean = false,
) {
    val settings = model.settings.value
    if (!settings.localTaste || settings.localReorder || !model.cloudEnabled || providers.isEmpty() || shown.isEmpty()) return
    val ids = providers.filter { it == "local" || it in settings.activePlatforms }
    if (ids.isEmpty()) return
    val scopes = ids.associateWith { id ->
        val owner = when (id) {
            "netease" -> model.account?.userId
            "qq" -> listOf(model.qqAccount?.userId, model.app.qqEndpoint)
            "local" -> null
            else -> model.catalogAccount(id).let { listOf(it.profile?.id, it.loginEpoch) }
        }
        listOf(owner, AccountWire.today())
    }
    val state = remember(scopes, combined) { CloudSinglesState() }
    // When an official stream grows, keep surviving rows in place. Never change an active queue.
    // Snapshot recent plays only on a user refresh. Tapping a song must not remove it from the strip.
    val blocked = remember(state, state.refresh) { recent.take(9) }
    val excluded = remember(shown, blocked) { shown + blocked }
    val marks = model.interests.marks
    var appliedMarks by remember(state) { mutableStateOf(marks) }
    var publishedRound by remember(state) { mutableIntStateOf(-1) }
    // Publish the replacement and its exclusions together. While it is being ranked keep the
    // displayed songs mounted, even if the provider has already updated its own recommendations.
    val visible = remember(state.tracks, marks) { state.tracks.recommended(marks) }
    val surviving=remember(visible,excluded) { HomeSingles.available(listOf(visible),excluded).single() }
    LaunchedEffect(state, state.refresh, shown, reserve, marks) {
        state.loading = true
        try {
            val taste = model.tasteForBatch(true) ?: return@LaunchedEffect
            val round = state.refresh
            val newRound = round != publishedRound
            val previous = if (newRound) state.tracks else emptyList()
            val pools = coroutineScope {
                ids.map { id -> async {
                    val scope = scopes.getValue(id)
                    val spare = reserve.filter { MixRank.source(it) == id }
                    val cached = model.localCandidates.read(id, scope, System.currentTimeMillis()).orEmpty()
                    val ready = (spare + cached).recommended(marks)
                    val usable = if (ready.isEmpty()) emptyList() else withContext(Dispatchers.Default) {
                        HomeSingles.available(listOf(ready), excluded + previous).single()
                    }
                    if (usable.size >= (if (combined) 6 else 25) || (cached.isNotEmpty() && usable.isNotEmpty() && !newRound)) ready
                    else {
                        val rows = withTimeoutOrNull(13000) { loadSection {
                            model.candidatesFor(id, shown.recommended(marks).filter { MixRank.source(it) == id }, round)
                        } }.orEmpty().filter { MixRank.source(it) == id }
                        ensureActive()
                        if (id != "local") model.localCandidates.store(id, scope, System.currentTimeMillis(), rows)
                        (spare + rows + cached).recommended(marks)
                    }
                } }.awaitAll()
            }
            val ranked = withContext(Dispatchers.Default) {
                val selected = HomeSingles.localEdition(pools, taste, round, recent, saved, excluded, previous)
                orderEdition(selected, marks, shown.recommended(marks))
            }
            ensureActive()
            val next=if (!newRound && marks == appliedMarks && surviving.isNotEmpty())
                (surviving + HomeSingles.available(listOf(ranked),surviving).single()).take(25) else ranked
            if(next.isNotEmpty() || marks!=appliedMarks)state.tracks=next
            appliedMarks = marks
            publishedRound = round
        } finally { state.loading = false }
    }
    if (visible.isNotEmpty()) Box(Modifier.padding(top = 16.dp)) {
        CloudSinglesSection(model, state,
            source = model.singlesSource(ids, state.refresh, combined, localEdition = true, seeds = shown, reserve = reserve),
            displayTracks = visible, personalize = false, horizontalPadding = inset,
            sectionTitle = if (combined) "本机推荐 · 跨平台" else "本机推荐", showSources = combined)
    }
}

// Fork only the home edition. The cloud page retains the provider order, and
// an already-playing queue keeps its own cursor when settings or votes change.
@Composable
internal fun homeFeed(model: AuraViewModel, raw: CloudPlaylistContent): CloudPlaylistContent? {
    val settings = model.settings.value
    if (!settings.localTaste || !settings.localReorder || raw.songs.isEmpty()) return raw
    val marks = model.interests.marks
    val cached = raw.homeEdition?.takeIf { it.first == marks }?.second
    if (cached != null) return cached
    val previous = remember(raw, marks) { raw.homeSeed() }
    val seed = remember(raw, marks) { previous.songs }
    val offset = remember(raw, marks) { previous.offset }
    val more = remember(raw, marks) { previous.hasMore }
    val sorted = homeOrder(model, seed)
    if (sorted.isEmpty()) return previous.takeIf { it !== raw || seed.recommended(marks).isEmpty() }
    val edition = remember(raw, marks, sorted) {
        CloudPlaylistContent(raw.playlist, raw.source, raw.remoteId).also {
            it.platformPage = raw.platformPage
            // Keep excluded rows for provider continuation and undo. Only visiblePlaylist publishes them.
            it.songs = sorted + seed.filter { row -> marks.voteFor(row) < 0 }
            it.total = sorted.size
            it.offset = offset
            it.hasMore = more
            it.continuationAt = previous.continuationAt
            it.continuationCursor = previous.continuationCursor
            it.rankHomePages = true
        }
    }
    SideEffect { raw.homeEdition = marks to edition }
    return edition
}

/** Publish an immutable order. Page appends can never move the currently visible prefix. */
@Composable
internal fun homeOrder(model: AuraViewModel, candidates: List<Song>, retainBatch:Boolean=false): List<Song> {
    val settings = model.settings.value
    val marks = model.interests.marks
    val input = remember(candidates, marks) { candidates.recommended(marks) }
    if (!settings.localTaste || !settings.localReorder || input.size < 2) return input
    var source by remember { mutableStateOf(emptyList<Song>()) }
    var order by remember { mutableStateOf(emptyList<Song>()) }
    var rankedMarks by remember { mutableStateOf(marks) }
    LaunchedEffect(input, marks) {
        val prior = if (rankedMarks==marks && source.isNotEmpty() && input.size >= source.size && input.take(source.size) == source) order else emptyList()
        val taste = model.tasteForBatch(true)
        val ranked = withContext(Dispatchers.Default) {
            val tail = input.drop(prior.size)
            orderEdition(taste?.rank(tail) ?: tail, marks)
        }
        ensureActive()
        rankedMarks=marks
        order = prior + ranked
        source = input
    }
    return when {
        rankedMarks!=marks -> input
        retainBatch && order.isNotEmpty() -> order
        source == input -> order
        source.isNotEmpty() && source.size < input.size && input.take(source.size) == source -> order
        else -> emptyList()
    }
}
