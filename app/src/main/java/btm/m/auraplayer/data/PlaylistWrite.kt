// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

internal fun kugouIdentity(song: Song): Pair<Long, String> {
    val rest = song.uri.substringBefore('?').removePrefix("aura://catalog/kugou/")
    val parts = rest.split('/')
    val mix = parts.getOrNull(0)?.toLongOrNull()?.takeIf { it > 0L } ?: 0L
    val uriHash = parts.getOrNull(1).orEmpty().takeIf { Regex("[0-9a-fA-F]{32}").matches(it) }
    val keyHash = song.key.removePrefix("cloud:kugou:").takeIf { Regex("[0-9a-fA-F]{32}").matches(it) }
    return mix to (uriHash ?: keyHash).orEmpty().lowercase()
}

internal fun catalogRawId(song: Song, prefix: String): String {
    val raw = song.uri.substringBefore('?').removePrefix(prefix).trim('/').substringBefore('/')
    return raw.takeIf { it.isNotBlank() && !it.contains(':') } ?: song.key.substringAfterLast(':')
}

private val sodaTrackId = Regex("[0-9]{10,22}")

/** Only send native identifiers to their own platform. Other tracks stay in the device overlay. */
internal fun Song.playlistWritePlatform(): String? {
    if (!cloud) return null
    val source = MixRank.source(this)
    if (isCatalog && !uri.startsWith("aura://catalog/$source/")) return null
    val valid = when (source) {
        "netease" -> netease && id > 0
        PROVIDER_QQ -> isQq && uri.startsWith("aura://qqmusic/") && qqMid().isNotBlank()
        KG -> kugouIdentity(this).let { (mix, hash) -> mix > 0 || hash.isNotBlank() }
        QS, BD, KW -> {
            val pattern = when (source) { QS -> sodaTrackId; BD -> bodianPattern; else -> kuwoPattern }
            val raw = catalogRawId(this, "aura://catalog/$source/")
            pattern.matches(raw) && raw.any { it != '0' }
        }
        else -> false
    }
    return source.takeIf { valid }
}

internal fun List<Song>.playlistWriteGroups() =
    distinctBy(Song::key).mapNotNull { song -> song.playlistWritePlatform()?.let { it to song } }
        .groupBy({ it.first }, { it.second })

internal data class BodianCollectionTarget(val owner: String, val epoch: Int, val id: String)

internal fun PlatformPage.Discover.bodianCollectionTarget(profile: MemberProfile?, epoch: Int): BodianCollectionTarget? {
    if (provider != BD || chart || profile == null || profile.id.isBlank()) return null
    if (!bodianPattern.matches(row.id) || (row.id.toLongOrNull() ?: 0) <= 0) return null
    if (profile.lists.orEmpty().any { it.id == row.id && (it.own || it.liked) }) return null
    return BodianCollectionTarget(profile.id, epoch, row.id)
}

internal enum class CollectionKind { ALBUM, ARTIST }

internal data class SongCollectionTarget(
    val provider: String, val owner: String, val epoch: Int,
    val kind: CollectionKind, val id: String, val label: String
)

/** Accept only platform metadata. A local MediaStore ID or an artist name is never a remote ID. */
internal fun Song.collectionTargets(owner: String, epoch: Int): List<SongCollectionTarget> {
    if (owner.isBlank() || provider !in setOf(QS, BD, KG) || playlistWritePlatform() != provider) return emptyList()
    return buildList {
        fun append(kind: CollectionKind, raw: String, name: String) {
            if (name.isBlank() || !raw.matches(Regex("[1-9][0-9]{0,21}"))) return
            if (provider != QS && raw.toLongOrNull() == null) return
            add(SongCollectionTarget(provider, owner, epoch, kind, raw, name))
        }
        if (provider != KG) append(CollectionKind.ALBUM, albumRemoteId, album)
        artists.distinctBy { it.remoteId }.forEach { append(CollectionKind.ARTIST, it.remoteId, it.name) }
    }
}

internal fun nativeArtists(rows: org.json.JSONArray?): List<SongArtist> =
    (0 until (rows?.length() ?: 0)).mapNotNull { index ->
        val item = rows?.optJSONObject(index) ?: return@mapNotNull null
        val name = item.optString("name").trim()
        val id = item.optString("artist_id").ifBlank { item.optString("artistId") }.ifBlank { item.optString("id") }
        if (name.isBlank()) null else SongArtist(id.toLongOrNull() ?: 0, name, remoteId = id)
    }

internal fun SodaCollection.canEditCollection(profile: MemberProfile?): Boolean =
    profile != null && profile.id.isNotBlank() && type in setOf("album", "playlist") &&
        sodaTrackId.matches(id) && id.any { it != '0' } &&
        (type != "playlist" || profile.lists.orEmpty().none { it.id == id && (it.own || it.liked) })
