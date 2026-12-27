package btm.m.auraplayer.data

import androidx.compose.runtime.*
import kotlinx.coroutines.Job

data class CloudPage<T>(val items: List<T>, val nextOffset: Int, val hasMore: Boolean, val total: Int? = null)

/** Keep the last 30 IDs in listening order, but deduplicate against the entire feed.
 * One repeated batch is not an end marker. Never poll beyond one extra batch. */
internal suspend fun nextSodaBatch(
    offset: Int,
    seen: Set<String>,
    request: suspend (List<String>, Int) -> SodaFeedPage,
): CloudPage<Song> {
    val recent = seen.toList().takeLast(30).map { it.substringAfterLast(':') }
        .filter { it.length in 10..22 && it.all { c -> c in '0'..'9' } }
    repeat(2) { attempt ->
        val cursor = offset + attempt + 1
        val page = request(recent, cursor)
        check(page.status == 0) { "Soda feed unavailable" }
        val fresh = page.songs.distinctBy { it.key }.filterNot { it.key in seen }
        if (fresh.isNotEmpty() || !page.hasMore || attempt == 1) {
            return CloudPage(fresh, cursor, fresh.isNotEmpty() && page.hasMore)
        }
    }
    error("Unreachable")
}

internal const val NETEASE_CLOUD_DRIVE_SOURCE = "netease_cloud_drive"

/** Shared by the visible collection and its playback queue, including after the page is closed. */
class CloudPlaylistContent(val playlist: CloudPlaylist, val source: String = "playlist", val remoteId: String = "") {
    internal var trackScope by mutableStateOf(TrackScope.ALL)
    internal var platformCatalog: PlatformCatalog? = null
    internal var platformPage: PlatformPage? = null
    internal var rankHomePages = false
    // Scoped to the account/day feed. Avoid losing a paged edition on navigation.
    internal var homeEdition: Pair<Map<String,Int>, CloudPlaylistContent>? = null
    // Re-ranking after an interest change must preserve the longest snapshot
    // and its own provider cursor, without mutating an existing play queue.
    internal fun homeSeed(): CloudPlaylistContent =
        homeEdition?.second ?: this
    internal var continuationAt by mutableIntStateOf(-1)
    internal var continuationCursor = 0
    var songs by mutableStateOf<List<Song>>(emptyList()); internal set
    var loading by mutableStateOf(false); internal set
    var failed by mutableStateOf(false); internal set
    var hasMore by mutableStateOf(true); internal set
    internal var reportedTotal by mutableStateOf<Int?>(null)
    var total by mutableIntStateOf(playlist.count); internal set
    var catalog by mutableStateOf<CatalogInfo?>(null); internal set
    var albums by mutableStateOf<List<CatalogAlbum>>(emptyList()); internal set
    var albumsLoading by mutableStateOf(false); internal set
    var albumsFailed by mutableStateOf(false); internal set
    var albumsHasMore by mutableStateOf(true); internal set
    internal var albumsOffset = 0
    internal var albumsJob: Job? = null
    internal var albumTracksJob: Job? = null
    internal var offset = 0
    internal var loadedAt = 0L
    internal var job: Job? = null
}

data class CatalogAlbum(
    val id: Long,
    val title: String,
    val artwork: String,
    val artistId: Long,
    val artist: String,
    val published: Long = 0,
    val count: Int = 0,
    val type: String = "",
    val subType: String = "",
    val tracks: List<Song> = emptyList(),
    val provider: String = "",
    val remoteId: String = "",
)
data class CatalogInfo(val artistId: Long = 0, val artist: String = "", val published: Long = 0,
                       val company: String = "", val description: String = "", val albums: List<CatalogAlbum> = emptyList(),
                       val artistAliases: List<String> = emptyList(), val artistIdentity: String = "",
                       val artistSongCount: Int = 0, val artistAlbumCount: Int = 0)
data class CloudCatalogPage(val title: String, val artwork: String, val page: CloudPage<Song>, val info: CatalogInfo? = null)

/** Each detail route retains its own content and scroll composition while another route covers it. */
class CollectionDestination(val id: Long, initial: MusicCollection, initialCloud: CloudPlaylistContent?) {
    internal var recommendationSource: RecommendationSource? = null
    internal var manageSelection: Set<String>? = null
    internal var recommendationRound = 0
    internal var previousRecommendations: List<Song> = emptyList()
    internal var replacing by mutableStateOf(false)
    var collection by mutableStateOf(initial); internal set
    var cloud by mutableStateOf(initialCloud); internal set
}

/** One short-lived entry per mode. Never store account or song data on disk. */
internal class SodaModeHistory {
    private data class Entry(val page: CloudPage<Song>, val seen: Set<String>)
    private val entries = linkedMapOf<String, Entry>()
    private var identity: Pair<String?, Int>? = null

    fun clear() { entries.clear(); identity = null }

    // Main-thread only. Commit after the controller accepts the new queue, never on a failed tap.
    suspend fun enter(
        owner: String?, epoch: Int, mode: String, refresh: Boolean,
        valid: () -> Boolean,
        directory: suspend () -> List<Song>,
        request: suspend (List<String>, Int) -> SodaFeedPage,
        start: (CloudPage<Song>) -> Boolean,
    ): Boolean {
        if (!valid()) return false
        val key = owner to epoch
        if (identity != key) { clear(); identity = key }
        val old = entries[mode]
        if (!refresh && old != null) return start(old.page)
        val seen = old?.seen.orEmpty()
        val page = if (owner == null) {
            val tracks = directory().distinctBy { it.key }
            // Guest catalogues can be static. Rotate the first block, not just the first track.
            val order = if (!refresh) tracks else {
                val (new, recent) = tracks.shuffled().partition { it.key !in seen }
                val last = old?.page?.items?.firstOrNull()?.key
                new + recent.filterNot { it.key == last } + recent.filter { it.key == last }
            }
            CloudPage(order, 0, false)
        } else {
            val cursor = old?.page?.takeIf { it.hasMore }?.nextOffset ?: 0
            nextSodaBatch(cursor, seen) { ids, count ->
                check(identity == key && valid())
                request(ids, count)
            }
        }
        if (page.items.isEmpty() || identity != key || !valid() || entries[mode] !== old) return false
        if (!start(page)) return false
        val recent = (seen.toList() + page.items.take(30).map { it.key }).takeLast(30).toSet()
        entries.remove(mode)
        entries[mode] = Entry(page, recent)
        if (entries.size > 24) entries.remove(entries.keys.first())
        return true
    }
}
