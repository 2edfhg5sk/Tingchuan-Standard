package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class FlacFrameEndTest {
    @Test fun skipsConstantAndVerbatimSamplesWithoutCountingTrailingTags() {
        val frame = byteArrayOf(1, 0, 0, 0, 2, 0,1, 1,3, 0,0, 5,6,7)
        assertEquals(11,flacFrameEnd(frame,1,2,16,1))
        assertNull(flacFrameEnd(frame.copyOf(10),1,2,16,1))
    }
    @Test fun handlesStereoSideChannelsAndRejectsReservedSubframes() {
        // A constant mid channel (16 bits) and a side channel (17 bits) followed by seven pad bits.
        val frame = ByteArray(14)
        assertEquals(10,flacFrameEnd(frame,1,20,16,10))
        frame[7] = 1
        assertNull(flacFrameEnd(frame,1,20,16,10))
        frame[7] = 0
        frame[1] = 4
        assertNull(flacFrameEnd(frame,1,20,16,10))
    }
    @Test fun boundedRicePartitionsCannotReadAFalseFooter() {
        // Predictor order zero, method 0, one partition, Rice parameter zero, two samples of value zero.
        val frame=byteArrayOf(0,16,0,48,0,0,9,10)
        assertEquals(6,flacFrameEnd(frame,1,2,16,0))
        frame[2]=(-64).toByte()
        assertNull(flacFrameEnd(frame,1,2,16,0))
    }
}

