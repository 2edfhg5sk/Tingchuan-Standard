// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import org.junit.Assert.*
import org.junit.Test

class IslandDelivery63Test {
    @Test fun permissionGrantedAndLivePromotionIgnoredStillPublishesLyrics() {
        assertEquals(IslandDelivery.NOTIFICATION,IslandDelivery.choose(true,true,true,false,true))
        assertEquals(IslandDelivery.LIVE_REQUEST,IslandDelivery.choose(true,true,true,true,true))
        assertEquals(IslandDelivery.NOTIFICATION,IslandDelivery.choose(true,true,true,true,false))
    }
    @Test fun optInAndNotificationChannelAreRespectedEvenForPreview() {
        assertEquals(IslandDelivery.OFF,IslandDelivery.choose(false,true,true,true,true))
        assertEquals(IslandDelivery.OFF,IslandDelivery.choose(true,false,true,true,true,true))
        assertEquals(IslandDelivery.CHANNEL_BLOCKED,IslandDelivery.choose(true,true,false,true,true,true))
        assertEquals(IslandDelivery.NOTIFICATION,IslandDelivery.choose(false,true,true,false,false,true))
        assertEquals(IslandDelivery.LIVE_REQUEST,IslandDelivery.choose(false,true,true,true,false,true))
    }
    @Test fun noRepeatedCancelsWhileIdleOrChannelDisabled() {
        val visible=IslandVisibility()
        assertTrue(visible.cancelOnce())
        assertTrue(visible.cleanLegacyOnce())
        repeat(468){ assertFalse(visible.cancelOnce());assertFalse(visible.cleanLegacyOnce()) }
        visible.posted();visible.posted()
        assertTrue(visible.cancelOnce())
        assertFalse(visible.cleanLegacyOnce())
        assertFalse(visible.cancelOnce())
    }
}
