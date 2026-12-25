// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import btm.m.auraplayer.playback.CastEncoding
import btm.m.auraplayer.playback.ScreenSize
import org.junit.Assert.*
import org.junit.Test

class CastOptions72Test {
    @Test fun existingAudioPreferencesKeepTheirWireValues() {
        assertEquals(listOf(CastEncoding.AUTO, CastEncoding.ORIGINAL, CastEncoding.WAVE), CastEncoding.entries)
        assertEquals(listOf("自动兼容", "原格式直投", "兼容 WAV"), CastEncoding.entries.map { it.label })
    }

    @Test fun displayOptionsRoundTripAcrossPanelReopens() {
        val sizes = listOf(null, ScreenSize(1920,1080), ScreenSize(1024,768), ScreenSize(2560,1080), ScreenSize(1080,1920))
        assertEquals(sizes, CastAspect.entries.map { it.size })
        assertEquals(CastAspect.entries, sizes.map { CastAspect.fromSize(it) })
        assertEquals(CastAspect.AUTO, CastAspect.fromSize(ScreenSize(1234, 567)))
    }
}
