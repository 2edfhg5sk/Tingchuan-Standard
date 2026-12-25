// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class PowerPolicyTest {
    @Test fun manualChoiceWinsAndUnknownSettingsAreAutomatic() {
        for (saver in listOf(false,true)) for (lowRam in listOf(false,true)) {
            assertEquals(saver||lowRam,PowerMode.AUTO.reduced(saver,lowRam))
            assertTrue(PowerMode.ECONOMY.reduced(saver,lowRam))
            assertFalse(PowerMode.STANDARD.reduced(saver,lowRam))
        }
        assertEquals(PowerMode.AUTO,PowerMode.read(null))
        assertEquals(PowerMode.AUTO,PowerMode.read("unknown"))
        PowerMode.entries.forEach { assertEquals(it,PowerMode.read(it.name)) }
    }
    @Test fun backgroundTransportPollsLessOftenWhileCastTimingIsPreserved() {
        assertEquals(100L,positionPollMs(true,true,false,false))
        assertEquals(200L,positionPollMs(true,true,true,false))
        assertEquals(500L,positionPollMs(true,false,false,false))
        assertEquals(100L,positionPollMs(true,false,true,true))
        assertEquals(1000L,positionPollMs(false,false,true,false))
    }
}
