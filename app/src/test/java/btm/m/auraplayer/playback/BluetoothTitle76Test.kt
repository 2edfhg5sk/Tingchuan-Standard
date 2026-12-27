package btm.m.auraplayer.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothTitle76Test {
    @Test fun hyperOsProtectsEvenWithAnExternalReceiverOnly() {
        assertTrue(defaultStableBluetoothTitle(true, false, false))
    }
    @Test fun systemIslandKeepsRealTitle() {
        assertTrue(defaultStableBluetoothTitle(false, true, false))
    }
    @Test fun standaloneLyriconKeepsRealTitle() {
        assertTrue(defaultStableBluetoothTitle(false, false, true))
    }
    @Test fun carWithoutAnIslandRetainsLegacyLyrics() {
        assertFalse(defaultStableBluetoothTitle(false, false, false))
    }
}
