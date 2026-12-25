package btm.m.auraplayer.data


internal const val PLATFORM_CATALOG = "platform_catalog"

internal fun Song.canBrowseRelease(artistPage: Boolean, credit: SongArtist? = null): Boolean {
    if (!cloud) return true
    if (!isCatalog) return (if (artistPage) credit?.id ?: artistId else albumId) > 0L
    return (if (artistPage) credit?.name ?: artist else album).catalogText().isNotBlank() ||
        (credit == null && title.isNotBlank())
}

private fun String.catalogText() = trim().takeUnless {
    it.lowercase() in setOf("", "-", "null", "<unknown>", "unknown", "未知专辑", "未知歌手", "未知艺术家")
}.orEmpty()

internal val Song.albumCaption: String get() =
    if (isCatalog && album.catalogText().isBlank()) "查找所属专辑" else album

private fun Song.releaseId() = albumRemoteId.catalogText().takeUnless { it.isEmpty() || it == "0" || it == "-1" }
    ?: albumId.takeIf { it > 0 }?.toString().orEmpty()

// Keep artist and album names separate from numeric IDs used by the original two services.
internal data class PlatformCatalog(val seed: Song, val artistPage: Boolean) {
    val provider = seed.provider
    val name = (if (artistPage) seed.artist else seed.album).catalogText()
    val title = name.ifBlank { if (artistPage) "艺术家" else "专辑" }
    val key: String get() {
        val identity = when {
            name.isBlank() -> seed.key
            artistPage -> name.lowercase()
            else -> name.lowercase() + "|" + seed.artist.lowercase() + "|" + seed.releaseId()
        }
        return "cloud:" + (if (artistPage) "artist:" else "album:") + provider + ":ref-" +
            java.util.UUID.nameUUIDFromBytes(identity.toByteArray())
    }

    fun matches(row: Song): Boolean {
        if (!row.isCatalog || row.provider != provider || name.isEmpty()) return false
        if (artistPage) return row.artist.trim().equals(name, true) ||
            row.creditedArtists().any { it.name.trim().equals(name, true) }
        val id = seed.releaseId()
        if (id.isNotBlank() && row.releaseId().isNotBlank()) return id == row.releaseId()
        if (!row.album.trim().equals(name, true)) return false
        val singers = seed.creditedArtists().map { it.name.trim().lowercase() }
        return row.key == seed.key || row.creditedArtists().any { it.name.trim().lowercase() in singers }
    }

    fun resolve(rows: List<Song>): PlatformCatalog {
        if (name.isNotEmpty()) return this
        val candidates = rows.filter { it.isCatalog && it.provider == provider &&
            (if (artistPage) it.artist else it.album).catalogText().isNotBlank() }
        val match = candidates.firstOrNull { it.key == seed.key }
            ?: candidates.filter { Recording.same(seed, it) }.distinctBy {
                if (artistPage) it.artist.trim().lowercase() else it.album to it.releaseId()
            }.singleOrNull()
            ?: return this
        return copy(seed = seed.copy(artist = match.artist.ifBlank { seed.artist }, album = match.album,
            albumId = match.albumId, albumRemoteId = match.albumRemoteId, artists = match.artists,
            artwork = match.artwork.ifBlank { seed.artwork }))
    }

    fun releases(rows: List<Song>): List<CatalogAlbum> {
        if (!artistPage) return emptyList()
        return rows.filter { it.provider == provider && it.album.catalogText().isNotBlank() }
            .groupBy { it.releaseId().ifEmpty { it.album.trim().lowercase() } }
            .values.mapIndexed { i, songs ->
                val first = songs.first()
                // Negative list keys are presentation-only. Navigate via the real track below.
                CatalogAlbum(-1L - i, first.album, songs.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty(),
                    first.artistId, first.artist, tracks = songs, provider = provider, remoteId = first.releaseId())
            }
    }

    suspend fun page(
        offset: Int, existing: List<Song>, local: List<Song>,
        albumTracks: suspend (String) -> List<Song>,
        query: suspend (String, Int) -> CloudPage<Song>,
    ): Pair<PlatformCatalog, CloudPage<Song>> {
        val seen = existing.mapTo(hashSetOf()) { it.key }
        val request = resolve(local).let { known ->
            if (known.name.isNotBlank()) known else {
                val words = (seed.title + " " + seed.artist.catalogText()).trim()
                val found = known.resolve(query(words, 0).items)
                if (found.name.isNotBlank() || words == seed.title.trim()) found
                else known.resolve(query(seed.title.trim(), 0).items)
            }
        }
        val source = request.seed
        if (!artistPage && provider == QS && offset == 0 && source.releaseId().matches(Regex("[0-9]{10,22}"))) {
            val album = cloudSection { albumTracks(source.releaseId()) }.orEmpty().filter { it.isCatalog && it.provider == QS }
                .distinctBy { it.key }
            if (album.any { it.key == source.key }) {
                return request.resolve(album) to CloudPage(album, album.size, false, album.size)
            }
        }
        // KG albums are addressed by their own album id; a text search cannot list every
        // track of an album whose name is not in the song titles. Fall back to search only
        // when the album endpoint has nothing (or the seed is not in it).
        if (!artistPage && (provider == KG || provider == KG_APP) && offset == 0 && source.releaseId().matches(Regex("[0-9]{1,18}"))) {
            val album = try { albumTracks(source.releaseId()) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { emptyList() }
                .filter { it.isCatalog && it.provider == provider }.distinctBy { it.key }
            if (album.any { it.key == source.key }) {
                val resolved = request.resolve(album)
                val cover = album.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty()
                return resolved.copy(seed = resolved.seed.copy(artwork = resolved.seed.artwork.ifBlank { cover })) to
                    CloudPage(album, album.size, false, album.size)
            }
        }
        if (request.name.isBlank()) return request to CloudPage(emptyList(), 0, false)
        val batch = mutableListOf<Song>()
        var cursor = offset
        var more = false
        val term = if (artistPage) request.name else (request.name + " " + source.artist).trim()
        // A sparse page may contain unrelated search results. Never report raw search totals as album counts.
        for (attempt in 0..2) {
            // The caller owns retry state. Do not mask an outage as a complete one-track release.
            val result = query(term, cursor)
            batch += result.items.filter { request.matches(it) && seen.add(it.key) }
            more = result.hasMore && result.nextOffset > cursor
            if (result.nextOffset > cursor) cursor = result.nextOffset
            if (!more || batch.isNotEmpty()) break
        }
        // Retry only once, keeping the primary cursor and strict release checks.
        if (offset == 0 && !artistPage && term != request.name && batch.none { it.key != source.key }) {
            val alternate = cloudSection { query(request.name, 0) }
            batch += alternate?.items.orEmpty().filter { request.matches(it) && seen.add(it.key) }
        }
        if (offset == 0) batch += (listOf(source) + local).filter { request.matches(it) && seen.add(it.key) }
        // Sparse pages can be followed by matches. Cap the scan even if a provider repeats forever.
        val cover = if (artistPage) "" else (batch + existing).firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty()
        if (cover.isBlank()) return request to CloudPage(batch, cursor, more && cursor < 2000)
        fun covered(row: Song) = if (row.artwork.isBlank()) row.copy(artwork = cover) else row
        return request.copy(seed = covered(source)) to CloudPage(batch.map(::covered), cursor, more && cursor < 2000)
    }
}
