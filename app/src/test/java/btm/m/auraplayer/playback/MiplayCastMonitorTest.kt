// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 小米妙播投送状态解析：仅 1 视为正在妙播，其余与缺失值一律按空闲处理。 */
class MiplayCastMonitorTest {
    @Test
    fun parsesOnlyOneAsCasting() {
        assertEquals(1, parseMiplayCastState("1"))
        assertEquals(1, parseMiplayCastState(" 1 "))
        assertEquals(0, parseMiplayCastState("0"))
        assertEquals(0, parseMiplayCastState("2"))
        assertEquals(0, parseMiplayCastState("-1"))
    }

    @Test
    fun missingOrMalformedValuesDegradeToIdle() {
        assertEquals(0, parseMiplayCastState(null))
        assertEquals(0, parseMiplayCastState(""))
        assertEquals(0, parseMiplayCastState("casting"))
        assertEquals(0, parseMiplayCastState("1.0"))
    }

    @Test
    fun castingPredicateMatchesParsedState() {
        assertTrue(isMiplayCasting(parseMiplayCastState("1")))
        assertFalse(isMiplayCasting(parseMiplayCastState("0")))
        assertFalse(isMiplayCasting(parseMiplayCastState(null)))
    }

    @Test
    fun protocolConstantsMatchXiaomiSystemContract() {
        assertEquals("miplay_audio_cast_state", MIPLAY_CAST_STATE_KEY)
        assertEquals("miui.intent.action.ACTIVITY_MIPLAY_DETAIL", MIPLAY_DETAIL_ACTION)
        assertEquals("com.milink.service", MILINK_PACKAGE)
        assertEquals("android.settings.CAST_SETTINGS", MIPLAY_CAST_SETTINGS_ACTION)
    }
}
