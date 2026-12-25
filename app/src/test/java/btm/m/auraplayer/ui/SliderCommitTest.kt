package btm.m.auraplayer.ui

import btm.m.auraplayer.audio.BuiltInEqBandPresets
import org.junit.Assert.assertEquals
import org.junit.Test

class SliderCommitTest {
    @Test fun neutralGainAndQSurviveRestore() {
        val flat = BuiltInEqBandPresets.all.single { it.id == "flat" }.band
        assertEquals(flat.gainDb.toFloat(), sliderCommitValue(0f, -9f, 0f, -9f..6f, 29), 0f)
        assertEquals(flat.q.toFloat(), sliderCommitValue(.707f, .7f, .707f, .3f..3f, 26), 0f)
    }

    @Test fun confirmationPreservesOffGridPresets() {
        for (item in BuiltInEqBandPresets.all) {
            val gain = item.band.gainDb.toFloat()
            assertEquals(gain, sliderCommitValue(formatSliderInput(gain).toFloat(), gain, 0f, -9f..6f, 29), 0f)
        }
        val precise = .7345678f
        assertEquals(precise, sliderCommitValue(formatSliderInput(precise).toFloat(), precise, .707f, .3f..3f, 26), 0f)
    }

    @Test fun manualChangesStillSnapAndRespectBounds() {
        assertEquals(.8f, sliderCommitValue(.76f, .707f, .707f, .3f..3f, 26), .000001f)
        assertEquals(2.5f, sliderCommitValue(2.73f, 2.8f, 0f, -9f..6f, 29), 0f)
        assertEquals(6f, sliderCommitValue(9f, 1f, 9f, -9f..6f, 29), 0f)
        assertEquals(1.72f, sliderCommitValue(1.72f, 1f, 1f, 1f..2f, 0), 0f)
    }

    @Test fun formattingDoesNotSaturateLargeRanges() {
        assertEquals("48000", formatSliderInput(48000f))
        assertEquals("0.707", formatSliderInput(.707f))
        assertEquals("0", formatSliderInput(-0f))
    }
}
