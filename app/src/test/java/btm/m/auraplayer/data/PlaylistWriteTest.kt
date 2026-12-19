// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class PlaylistWriteTest {
    private fun track(source: String, uri: String) =
        Song(42, "Track", "Artist", "Album", uri = uri, cloud = true, provider = source)

    @Test fun mixedSelectionRoutesEachTrackOnlyToItsOwnPlatform() {
        val tracks = mapOf(
            "netease" to track("", "aura://netease/42"),
            PROVIDER_QQ to track(PROVIDER_QQ, "aura://qqmusic/mid42"),
            KG to track(KG, "aura://catalog/kugou/0/" + "a".repeat(32)),
            QS to track(QS, "aura://catalog/qishui/1234567890123456789"),
            BD to track(BD, "aura://catalog/bodian/42"),
            KW to track(KW, "aura://catalog/kuwo/42")
        )
        val mixed = tracks.values.toList() + tracks.values + tracks.values.first().copy(cloud = false)
        assertEquals(tracks.mapValues { listOf(it.value) }, mixed.playlistWriteGroups())
    }

    @Test fun rejectsMissingMismatchedAndInvalidIdentifiers() {
        val invalid = listOf(
            track("", "").copy(id = 0),
            track(PROVIDER_QQ, "aura://qqmusic/"),
            track(KG, "aura://catalog/kugou/0/bad"),
            track(QS, "aura://catalog/qishui/42"),
            track(BD, "aura://catalog/bodian/000"),
            track(KW, "aura://catalog/bodian/42"),
            track("other", "aura://catalog/kuwo/42")
        )
        assertTrue(invalid.playlistWriteGroups().isEmpty())
    }

    @Test fun collectionRequiresPublicBodianPlaylistAndCurrentOwner() {
        val page = PlatformPage.Discover(BD, CatalogShelf("42", "Title", ""), false)
        val me = MemberProfile("7", "User", emptyList())
        val target = page.bodianCollectionTarget(me, 1)
        assertEquals(BodianCollectionTarget("7", 1, "42"), target)
        assertNotEquals(target, page.bodianCollectionTarget(me, 2))
        assertNotEquals(target, page.bodianCollectionTarget(me.copy(id = "8"), 1))
        assertNull(page.bodianCollectionTarget(null, 1))
        assertNull(page.copy(chart = true).bodianCollectionTarget(me, 1))
        assertNull(page.copy(provider = KW).bodianCollectionTarget(me, 1))
        assertNull(page.bodianCollectionTarget(me.copy(lists = listOf(AccountList("42", "Own", true, 0))), 1))
    }

    @Test fun collectionUsesExplicitRemoteIdsAndPreservesLargeArtistNumbers() {
        val rows = org.json.JSONArray("""[{"name":"Artist","id":"12345678901234567890"},{"name":"Unknown"}]""")
        val song = track(QS, "aura://catalog/qishui/1234567890123").copy(
            artists = nativeArtists(rows), albumRemoteId = "12345678901234"
        )
        val targets = song.collectionTargets("7", 1)
        assertEquals(listOf(CollectionKind.ALBUM, CollectionKind.ARTIST), targets.map { it.kind })
        assertEquals("12345678901234567890", targets.last().id)
        assertTrue(song.collectionTargets("", 1).isEmpty())
        assertFalse(targets.first() in song.collectionTargets("7", 2))
        assertTrue(song.copy(artists = listOf(SongArtist(42, "Artist")), albumRemoteId = "", albumId = 42)
            .collectionTargets("7", 1).isEmpty())
    }

    @Test fun kugouExposesOnlyArtistFollowAndBodianSupportsAlbums() {
        val artist = SongArtist(55, "Artist", remoteId = "55")
        val kg = track(KG, "aura://catalog/kugou/42/" + "a".repeat(32)).copy(artists = listOf(artist), albumRemoteId = "4")
        assertEquals(CollectionKind.ARTIST, kg.collectionTargets("7", 1).single().kind)
        val bd = track(BD, "aura://catalog/bodian/42").copy(albumRemoteId = "4")
        assertEquals(CollectionKind.ALBUM, bd.collectionTargets("7", 1).single().kind)
        assertTrue(bd.copy(albumRemoteId = "0").collectionTargets("7", 1).isEmpty())
    }

    @Test fun sodaCollectionExcludesSystemAndOwnedPlaylists() {
        val row = SodaCollection("playlist", "12345678901234", "Title", "")
        val profile = MemberProfile("7", "User", listOf(AccountList(row.id, "Own", true, 1)))
        assertFalse(row.canEditCollection(profile))
        assertFalse(row.canEditCollection(null))
        assertFalse(row.copy(type = "station").canEditCollection(profile))
        assertTrue(row.copy(type = "album").canEditCollection(profile))
        assertTrue(row.canEditCollection(profile.copy(lists = emptyList())))
    }
}
