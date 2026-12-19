// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** OriginOS 原子随身听协议要点：能力位必须始终给满 4095，不能随歌词/收藏态回落。 */
class AtomIslandSupportTest {
    @Test
    fun supportEventsAlwaysCarriesAllCapabilityBits() {
        assertEquals(4095L, VIVO_SUPPORT_EVENT_FULL)
        assertEquals(4095L, ColorOsLyrics.supportEvents())
        // 旧版本只给 0x1f(31)：补齐后仍是 4095。
        assertEquals(4095L, ColorOsLyrics.supportEvents(0x1fL))
        assertTrue(ColorOsLyrics.supportEvents(0L) and 64L != 0L)   // ❤️ 收藏
        assertTrue(ColorOsLyrics.supportEvents(0L) and 128L != 0L)  // 循环
        assertTrue(ColorOsLyrics.supportEvents(0L) and 256L != 0L)  // 当前播放列表
        assertTrue(ColorOsLyrics.supportEvents(0L) and 512L != 0L)  // 喜欢列表
        assertTrue(ColorOsLyrics.supportEvents(0L) and 1024L != 0L) // 本地列表
    }

    @Test
    fun supportEventKeyMatchesVivoAtomProtocol() {
        assertEquals("vivomusicmix.media.metadata.support_event", VIVO_SUPPORT_EVENT)
        assertEquals("vivomusicmix_current_list", PlaybackService.ATOM_CURRENT_LIST)
        assertEquals("vivomusicmix_favorite_list", PlaybackService.ATOM_FAVORITE_LIST)
        assertEquals("vivomusicmix_local_list", PlaybackService.ATOM_LOCAL_LIST)
        assertEquals("vivomusicmix_root", PlaybackService.ATOM_ROOT_ID)
    }

    @Test fun browseOnlyBuildsTheRequestedPageAndRejectsOverflow() {
        val tracks = (0..9).toList()
        assertEquals(listOf(8,9), atomPage(tracks,2,4))
        assertEquals(tracks, atomPage(tracks,0,Int.MAX_VALUE))
        assertTrue(atomPage(tracks,Int.MAX_VALUE,Int.MAX_VALUE).isEmpty())
        assertTrue(atomPage(tracks,-1,2).isEmpty())
        assertTrue(atomPage(tracks,0,0).isEmpty())
    }
}
