// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import androidx.lifecycle.viewModelScope
import btm.m.auraplayer.AuraViewModel
import kotlinx.coroutines.*

internal data class FavoriteInput(val savedKeys: Set<String>, val library: List<Song>,
    val owners: Map<String, String>, val enabled: List<String>, val cloud: List<Song>)

// Follow the server cursor rather than counting visible (deduplicated) rows.
internal suspend fun favoritePages(load: suspend (Int) -> CloudPage<Song>?): Pair<List<Song>, Boolean> {
    val songs = linkedMapOf<String, Song>()
    var cursor = 0
    var stale = 0
    repeat(10) {
        val page = try { load(cursor) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            ?: return songs.values.toList() to false
        val before = songs.size
        page.items.forEach { songs.putIfAbsent(it.key, it) }
        if (!page.hasMore || songs.size >= 500) return songs.values.take(500) to true
        stale = if (songs.size == before) stale + 1 else 0
        if (stale >= 2 || page.nextOffset <= cursor) return songs.values.toList() to false
        cursor = page.nextOffset
    }
    return songs.values.take(500) to true
}

// Main-thread, process-local. A delayed response may never populate another account's sample.
internal class FavoriteSamples {
    private val rows = mutableMapOf<String, List<Song>>()
    private val last = mutableMapOf<String, Long>()
    private var owners = emptyMap<String,String>()
    var job: Job? = null
    fun bind(next: Map<String,String>) {
        if (next == owners) return
        job?.cancel()
        job = null
        for (id in owners.keys) if (owners[id] != next[id]) {
            rows.remove(id)
            last.remove(id)
        }
        owners = next
    }
    fun due(id: String, now: Long) = id in owners && (last[id]?.let { now - it >= 900000L } ?: true)
    fun preview(id: String, owner: String, songs: List<Song>) {
        if (owners[id] != owner || songs.isEmpty()) return
        rows[id] = (songs + rows[id].orEmpty()).asSequence()
            .filter { it.cloud && MixRank.source(it) == id }.distinctBy { it.key }.take(500).toList()
    }
    fun put(id: String, owner: String, songs: List<Song>, now: Long, complete: Boolean = true) {
        if (owners[id] != owner) return
        if (!complete) {
            preview(id, owner, songs)
            last[id] = now - 840000L // retry after one minute, not on every composition
            return
        }
        rows[id] = songs.filter { it.cloud && it.provider.ifBlank { "netease" } == id }
            .distinctBy { it.key }.take(500)
        last[id] = now
    }
    fun all(likedIds: Set<Long>?): List<Song> = rows.values.flatten().filter {
        !it.netease || likedIds == null || it.id in likedIds
    }
}

internal fun AuraViewModel.tasteOwners(): Map<String,String> = buildMap {
    if (!cloudEnabled || !settings.value.localTaste) return@buildMap
    for (id in settings.value.activePlatforms) when (id) {
        "netease" -> account?.let { put(id, it.userId.toString()) }
        "qq" -> qqAccount?.let { put(id, "${it.userId}:${app.qqEndpoint}") }
        else -> catalogAccount(id).let { acc -> acc.profile?.let { put(id, "${it.id}:${acc.loginEpoch}") } }
    }
}

internal fun AuraViewModel.favoriteTasteInput(): FavoriteInput {
    val owners = tasteOwners()
    val samples = favoriteSamples
    samples.bind(owners)
    val now = System.currentTimeMillis()
    // One bounded background read per available library. Do not wait on a network call to render home.
    if (samples.job?.isActive != true && owners.keys.any { samples.due(it, now) }) {
        samples.job = viewModelScope.launch {
            for ((id, owner) in owners) {
                if (!samples.due(id, now) || tasteOwners()[id] != owner) continue
                val native = when (id) {
                    "netease" -> cloudPlaylists.firstOrNull { it.specialType == 5 && it.creatorId == account?.userId }
                    "qq" -> qqPlaylists.firstOrNull { it.specialType == 5 }
                    else -> null
                }
                val list = if (id in catalogSources) catalogAccount(id).profile?.lists?.firstOrNull { it.liked } else null
                if (list == null && native == null) continue
                try {
                    val page = withTimeoutOrNull(18000) { favoritePages { offset ->
                        ensureActive()
                        if (tasteOwners()[id] != owner) return@favoritePages null
                        when (id) {
                            "netease" -> app.api.playlistSongs(checkNotNull(native).id, offset)
                            "qq" -> app.qq.playlistSongs(checkNotNull(native).id, offset)
                            else -> catalogAccount(id).tracks(checkNotNull(list), offset)
                        }
                    } }
                    ensureActive()
                    if (tasteOwners()[id] == owner && samples.due(id, now)) {
                        samples.put(id, owner, page?.first.orEmpty(), System.currentTimeMillis(), page?.second == true)
                    }
                } catch (e: CancellationException) { throw e } catch (_: Exception) {
                    // A library being offline must not prevent use of other platforms.
                }
            }
        }
    }
    val cloud = samples.all(cloudLikedIds.takeIf { cloudLikesReady }) +
        if ("netease" in owners) knownLikedSongs() else emptyList()
    return FavoriteInput(history.favorites(), songs, owners, if (cloudEnabled) settings.value.activePlatforms else emptyList(), cloud)
}
