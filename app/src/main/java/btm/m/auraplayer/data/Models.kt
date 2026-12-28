package btm.m.auraplayer.data

data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long = 0,
    val artistId: Long = 0,
    val duration: Long = 0,
    val uri: String,
    val artwork: String = "",
    val relativePath: String = "",
    val added: Long = 0,
    val track: Int = 0,
    val cloud: Boolean = false,
    val volume: String = "external_primary",
    val year: Int = 0,
    val modified: Long = 0,
    val composer: String = "",
    val albumArtist: String = "",
    val artists: List<SongArtist> = emptyList(),
    val playCount: Int = 0,
    val provider: String = "",
    val fileName: String = "",
    val vip: Boolean = false,
    val albumRemoteId: String = "",
    val listeningTags: List<String> = emptyList(),
    @Transient internal val sourceAttempts: List<String> = emptyList(),
    @Transient internal val audioRequest: AudioRequestHeaders? = null,
) {
    val key: String get() = when {
        !cloud -> "local:$uri"
        provider == PROVIDER_QQ -> "cloud:qq:$id"
        isCatalog -> "cloud:$provider:" + uri.substringBefore('?').substringAfterLast('/')
        else -> "cloud:$id"
    }
}

data class MusicCollection(val key: String, val title: String, val subtitle: String, val songs: List<Song>, val artwork: String = "")
data class LocalPlaylist(val id: String, val name: String, val songKeys: List<String>)

/** Never replace the saved tracks with the sheet's snapshot. */
internal fun List<LocalPlaylist>.renamedLocalPlaylist(id: String, input: String): List<LocalPlaylist>? {
    val name = input.trim()
    val current = singleOrNull { it.id == id } ?: return null
    if (name.isBlank() || name == current.name || name.any { it.isISOControl() }) return null
    if (any { it.id != id && it.name.trim().equals(name, ignoreCase = true) }) return null
    return map { if (it.id == id) it.copy(name = name) else it }
}
data class MusicDirectory(val title: String, val collections: List<MusicCollection>, val artists: Boolean = false, val separate:List<MusicCollection> = emptyList())

data class CloudPlaylist(val id: Long, val name: String, val count: Int, val artwork: String, val specialType: Int = 0, val creatorId: Long = 0, val provider: String = "", val dirId: Long = 0)
data class CloudAccount(val userId: Long, val nickname: String, val avatar: String)
data class CloudVipInfo(
    val label: String = "",
    val level: Int = 0,
    val tier: String = "",
    val active: Boolean = false,
)
data class CloudPurchasedAlbum(
    val id: Long,
    val title: String,
    val artist: String,
    val artwork: String,
    val artistId: Long = 0L,
    val boughtTime: Long = 0L,
    val amount: Int = 1,
    val trackCount: Int = 0,
    val provider: String = "",
    val remoteId: String = "",
) {
    fun toCatalogAlbum(): CatalogAlbum = CatalogAlbum(
        id = id,
        title = title,
        artwork = artwork,
        artistId = artistId,
        artist = artist,
        published = boughtTime,
        count = trackCount,
        provider = provider,
        remoteId = remoteId,
    )
}
data class CloudFollow(val userId: Long, val nickname: String, val avatar: String, val signature: String)

/** Server supplied NetEase home recommendation item; never backed by the user's playlists. */
data class CloudHomeItem(
    val id: Long,
    val title: String,
    val subtitle: String = "",
    val artwork: String = "",
    val kind: String = "playlist",
    val sourceId: Long = id,
    val section: String = "",
    val actionType: String = "",
    val actionId: Long = id,
)

internal val SCAN_MINIMUM_SECONDS_RANGE = 0..120

/** Paths are MediaStore RELATIVE_PATH values, including a final slash. */
object LibraryFilter {
    fun normalize(path: String): String = path.replace('\\', '/').trim('/').let { if (it.isEmpty()) "" else "$it/" }
    fun acceptsDuration(duration: Long, enabled: Boolean, minimumSeconds: Int): Boolean =
        !enabled || duration >= minimumSeconds.coerceIn(SCAN_MINIMUM_SECONDS_RANGE) * 1000L

    fun accepts(path: String, duration: Long, white: Boolean, blocked: Set<String>, filterDuration: Boolean, minimumSeconds: Int, volume: String = "external_primary"): Boolean {
        val normalized = normalize(path)
        if (!acceptsDuration(duration, filterDuration, minimumSeconds)) return false
        if (white) return normalized.startsWith("Music/", ignoreCase = true)
        return blocked.none { entry ->
            val targetVolume = entry.substringBefore(':', "")
            val targetPath = normalize(if (':' in entry) entry.substringAfter(':') else entry)
            (targetVolume.isEmpty() || targetVolume.equals(volume, ignoreCase = true)) &&
                targetPath.isNotEmpty() && normalized.startsWith(targetPath, ignoreCase = true)
        }
    }
}


enum class SearchCategory(val apiType: Int) { ALL(0), SONG(1), ALBUM(10), ARTIST(100), LYRICS(1006), VOICE(2000), BLOG(1009), PLAYLIST(1000), MV(1004) }
data class MusicSearchRequest(val query: String = "", val cloud: Boolean = false, val category: SearchCategory = SearchCategory.ALL,
                              val source: String = "netease", val revision: Int = 0)
data class MusicSearchHit(val id: Long, val kind: SearchCategory, val title: String, val subtitle: String,
                          val artwork: String = "", val song: Song? = null, val artistId: Long = 0, val cloud: Boolean = true, val group:List<Song> = emptyList(), val origin:String = "", val playlist: PlaylistSearchTarget? = null,
                          val mvId: String = "", val mvProvider: String = "", val mvDurationMs: Long = 0L) {
    val key: String get() = when {
        playlist != null -> "playlist:${playlist.key}"
        kind == SearchCategory.MV -> "mv:${mvProvider.ifBlank { "any" }}:${mvId.ifBlank { title }}"
        origin.startsWith("group:") -> "$kind:$origin"
        !cloud && (kind == SearchCategory.SONG || kind == SearchCategory.LYRICS) && song != null -> "$kind:${song.key}"
        !cloud -> "local:${song?.volume.orEmpty()}:$kind:$id:$title"
        origin.isNotBlank() -> "$origin:$kind:${song?.key ?: title}"
        song?.isCatalog == true -> "$kind:${song.key}"
        else -> "cloud:${song?.provider?.takeIf { it.isNotBlank() } ?: "netease"}:$kind:$id"
    }
}

internal fun searchPreviews(pages: List<CloudPage<MusicSearchHit>>): CloudPage<MusicSearchHit> {
    val hits = pages.flatMap { it.items }.groupBy { it.kind }.values.flatMap { rows ->
        combineSearchHits(emptyList(), rows).take(30)
    }
    return CloudPage(hits, 0, pages.any { it.hasMore })
}
