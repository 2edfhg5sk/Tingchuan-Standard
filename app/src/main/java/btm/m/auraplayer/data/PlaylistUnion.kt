// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

/** Cloud ids are not globally unique; local additions never cross an account boundary. */
internal data class PlaylistRef(val platform: String, val owner: String, val remote: String) {
    init { require(platform in nativeSources && owner.isNotBlank() && remote.isNotBlank()) }
    val storageKey by lazy { "localAdditions." + CloudMetadataCache.digest("$platform:${owner.length}:$owner:$remote") }
}

internal data class PlaylistTarget(val ref: PlaylistRef, val name: String, val artwork: String, val count: Int?)

/** Keep additions at the front while network pages arrive. A later remote match cannot move a row. */
internal fun unionTracks(local: List<Song>, remote: List<Song>): List<Song> =
    if (local.isEmpty()) remote else (local + remote).distinctBy(Song::key)

internal data class PlaylistSize(val catalog: Int?, val loaded: Int, val complete: Boolean, val listing: Int? = catalog) {
    val resolved get() = if (complete) loaded else catalog?.takeIf { it >= loaded && it > 0 }
    // A detail response can correct an out-of-date list card. Ignore the correction
    // when the list is subsequently refreshed with a different nonzero count.
    fun cardCount(current: Int?): Int? {
        val known = current?.takeIf { it > 0 }
        if (known != null && known != listing && known != catalog) return known
        return catalog?.takeIf { it >= loaded && it > 0 } ?: resolved
    }
    fun label(extra: Int = 0): String = when {
        complete && extra > 0 -> "本地与云端合并 · 共 ${loaded + extra} 首（本机新增 $extra 首）"
        complete && catalog != null && catalog > loaded -> "已载入 $loaded 首 · 平台标注 $catalog 首"
        complete -> "共 $loaded 首"
        else -> listOfNotNull(
            if (extra > 0) "本地与云端合并 · 本机添加 $extra 首" else null,
            resolved?.let { "云端 $it 首" },
            "已加载 $loaded 首"
        ).joinToString(" · ")
    }
}

internal fun CloudPlaylistContent.playlistSize(): PlaylistSize {
    val listing = playlist.count.takeIf { it > 0 }
    return PlaylistSize(reportedTotal ?: listing, songs.size, !hasMore && !failed && !loading, listing)
}

/** A missing total or an apparent page length is not a new playlist total. */
internal fun CloudPlaylistContent.recordPageTotal(value: Int?) {
    val n = songs.size
    val valid = value?.takeIf { it > n || (it == n && !hasMore) }
    reportedTotal = valid ?: reportedTotal?.takeIf { it >= n }
    total = maxOf(n, reportedTotal ?: playlist.count)
}

internal enum class TrackScope { ALL, DEVICE, CLOUD }

internal fun scopedTracks(
    scope: TrackScope, local: List<Song>, cloud: List<Song>, muted: Set<String> = emptySet()
): List<Song> = when (scope) {
    TrackScope.DEVICE -> local
    TrackScope.CLOUD -> cloud
    TrackScope.ALL -> unionTracks(local, if (muted.isEmpty()) cloud else cloud.filterNot { it.key in muted })
}

internal fun scopeSummary(scope: TrackScope, total: Int?, loaded: Int, visible: Int): String {
    if (scope == TrackScope.DEVICE) return "仅本机 · $visible 首"
    val count = total?.takeIf { it >= loaded }?.let { "云端共 $it 首" }
    return listOfNotNull(count, if (total != loaded) "已加载 $loaded 首" else null,
        if (scope == TrackScope.ALL) "合并后 $visible 首" else null).joinToString(" · ")
}

internal fun playlistOrigin(song: Song, remote: Set<String>?, local: Set<String> = emptySet()): String = when {
    remote != null && song.key in remote && song.key in local -> "本机与云端"
    remote == null -> ""
    song.key in remote -> "云端"
    else -> "本机"
}

internal fun pickerCover(fallback: String, tracks: List<Song>): String =
    tracks.firstOrNull { it.artwork.isNotBlank() }?.artwork ?: fallback


/** A view of the current accounts, never a copy in the local playlist database. */
internal fun playlistShelf(
    rows: List<PlaylistTarget>, active: Collection<String>, provider: String?,
    pins: Set<String>
): List<PlaylistTarget> {
    val groups = rows.asSequence().filter {
        it.ref.platform in active && (provider == null || provider == it.ref.platform)
    }.distinctBy { it.ref }.groupBy { it.ref.platform }
    return MixRank.shelves(nativeSources.mapNotNull { groups[it] }, Int.MAX_VALUE)
        .sortedByDescending { cloudPinKey(it.ref.platform, it.ref.owner, it.ref.remote) in pins }
}

internal fun qqPlaylistTotal(data: org.json.JSONObject): Int? {
    val directory = data.optJSONObject("dirinfo")
    return listOf(data.optInt("total_song_num"), directory?.optInt("songnum") ?: 0,
        directory?.optInt("song_cnt") ?: 0, data.optInt("songnum"), data.optInt("song_cnt"),
        data.optInt("total")).firstOrNull { it > 0 }
}

internal fun qqNextPage(offset: Int, size: Int, limit: Int, total: Int?, more: Boolean): Boolean =
    size > 0 && (more || if (total != null) offset + size < total else size == limit)

internal fun PlaylistRef.matchesLike(native: CloudPlaylist?, account: AccountList?): Boolean =
    when (platform) {
        "netease", PROVIDER_QQ -> native?.id?.toString() == remote && native.specialType == 5 &&
            (platform == PROVIDER_QQ || native.creatorId.toString() == owner)
        else -> account?.key == remote && account.liked
    }

/** Only the merged view uses the local sort. The platform cursor and source list are immutable. */
internal fun orderedOverlay(rows: List<Song>, order: List<String>): List<Song> {
    if (order.isEmpty()) return rows
    val pool = rows.associateByTo(linkedMapOf(), Song::key)
    return order.mapNotNull { pool.remove(it) } + pool.values
}

internal fun isMergedFavorite(local: Boolean, remote: Boolean, hidden: Boolean): Boolean =
    local || (remote && !hidden)

internal data class ShelfPreview(val count: Int?, val art: String, val partial: Boolean)

internal fun shelfPreview(local: List<Song>, cloud: List<Song>, hidden: Set<String>,
                          order: List<String>, total: Int?, complete: Boolean, fallback: String): ShelfPreview {
    val rows = orderedOverlay(scopedTracks(TrackScope.ALL, local, cloud, hidden), order)
    val exact = complete
    val plain = local.isEmpty() && hidden.isEmpty()
    val count = when {
        exact -> rows.size
        plain && total != null && total > rows.size -> total
        else -> rows.size.takeIf { it > 0 }
    }
    val art = pickerCover(if (exact && rows.isEmpty()) "" else fallback, rows)
    return ShelfPreview(count, art, !exact && (!plain || total == null || total <= rows.size))
}
