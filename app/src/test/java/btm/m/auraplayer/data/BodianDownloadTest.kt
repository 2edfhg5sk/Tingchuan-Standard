// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class BodianDownloadTest {
    private val source = Song(1,"星光","甲、乙","原声",duration=210000L,uri="aura://catalog/bodian/1",cloud=true,provider=BD)
    private val hit = source.copy(id=2, uri="aura://catalog/kuwo/2",provider=KW,artist=source.artist,duration=210200L)
    @Test fun oneUniqueRecordingIgnoresDuplicateRows() {
        assertEquals(hit,SourceRoute.uniqueRecording(source,listOf(hit,hit)))
    }
    @Test fun twoNearTiesAreNotAutoSelected() {
        assertNull(SourceRoute.uniqueRecording(source,listOf(hit,hit.copy(id=4,uri="aura://catalog/kuwo/4",duration=210220L))))
    }
    @Test fun noCrossVersionOrForeignIdentifiers() {
        for (miss in listOf(hit.copy(vip=true),hit.copy(provider="netease"),hit.copy(cloud=false),hit.copy(title="星光 Live"),
            hit.copy(artist="甲"),hit.copy(album="精选"),hit.copy(duration=215000L))) {
            assertNull(SourceRoute.uniqueRecording(source,listOf(miss)))
        }
    }
    @Test fun missingAlbumCannotCertifySameRelease() {
        val noAlbum=source.copy(album="")
        val exact=hit.copy(artist=source.artist)
        assertNull(SourceRoute.uniqueRecording(noAlbum,listOf(exact)))
        assertNull(SourceRoute.uniqueRecording(noAlbum,listOf(exact.copy(duration=211000L))))
    }
}
