package btm.m.auraplayer.playback
import org.junit.Assert.*
import org.junit.Test

class ScreenCastTest {
    private val local=byteArrayOf(192.toByte(),168.toByte(),1,50)
    @Test fun rejectsOutsideLan(){
        assertFalse(sameSubnet(local,byteArrayOf(192.toByte(),168.toByte(),2,50),24))
        assertFalse(sameSubnet(local,byteArrayOf(10,0,0,5),8))
        assertTrue(sameSubnet(local,byteArrayOf(192.toByte(),168.toByte(),1,200.toByte()),24))
    }
    @Test fun nonBytePrefix(){
        assertTrue(sameSubnet(local,local.clone().also{it[3]=52},29))
        assertFalse(sameSubnet(local,local.clone().also{it[3]=57},29))
    }
    @Test fun rejectsInvalidAddressOrPrefix(){
        assertFalse(sameSubnet(local,ByteArray(16),24))
        assertFalse(sameSubnet(local,local,0))
        assertFalse(sameSubnet(local,local,33))
    }
    @Test fun remotePlaybackMustActuallyAdvance(){
        assertFalse(finishedRemotely(180000,-1,180000))
        assertFalse(finishedRemotely(180000,2000,3000))
        assertTrue(finishedRemotely(180000,179000,0))
    }
    @Test fun unexpectedStopRetainsOnlyTheInterruptedQueueOccurrence(){
        val mark=CastInterruption(4,"same",14350L)
        assertEquals(14350L,mark.forItem(4,"same",false))
        assertNull(mark.forItem(4,"same",true))
        assertNull(mark.forItem(5,"same",false))
        assertNull(mark.forItem(4,"new",false))
    }
    @Test fun stoppedClockCanBeZeroStaleOrMovedByTheUser(){
        assertEquals(13000L,castResumeAt(60000,0,13000))
        assertEquals(3000L,castResumeAt(60000,3000,13000))
        assertEquals(14000L,castResumeAt(60000,62000,14000))
        assertEquals(11000L,castResumeAt(-1,11000,3000))
        assertNull(castResumeAt(60000,0,-1))
        assertNull(castResumeAt(60000,60000,62000))
    }
    @Test fun supportsHourAndFractionalSeconds(){
        assertEquals(3612500L,transportMillis("01:00:12.500"))
        assertEquals(-1L,transportMillis("01:60:00"))
    }
}
