// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import org.junit.Assert.*
import org.junit.Test

class RemovedTask69Test {
    @Test fun taskRemovalBlocksLateCardAndResumeCannotReviveAnOldRequest() {
        val card = IslandVisibility()
        val old = card.generation
        assertTrue(card.accepts(old))
        card.posted()
        card.removeTask()
        assertTrue(card.cancelOnce())
        assertFalse(card.cancelOnce())
        assertFalse(card.accepts(old))
        assertFalse(card.accepts(card.generation))
        card.resumeTask()
        assertFalse(card.accepts(old))
        assertTrue(card.accepts(card.generation))
    }
    @Test fun keepRealPlaybackAndCastingOnly() {
        for (active in listOf(false,true)) {
            assertTrue(keepPlaybackAfterRemoval(true,active,false,false,false))
            assertTrue(keepPlaybackAfterRemoval(false,true,active,false,false))
            assertTrue(keepPlaybackAfterRemoval(true,false,active,true,true))
            assertFalse(keepPlaybackAfterRemoval(false,false,active,true,false))
            assertFalse(keepPlaybackAfterRemoval(false,false,active,false,true))
        }
        assertTrue(keepPlaybackAfterRemoval(false,false,true,false,false))
        assertFalse(keepPlaybackAfterRemoval(false,false,false,false,false))
    }
}
