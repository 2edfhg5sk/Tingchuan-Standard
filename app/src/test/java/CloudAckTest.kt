package btm.m.auraplayer

import org.junit.Assert.*
import org.junit.Test

class CloudAckTest {
    @Test fun rejectedWritesDoNotCommit(){
        var local="old"
        fun rename(accepted:Boolean){requireCloudAck(accepted);local="new"}
        assertThrows(java.io.IOException::class.java){rename(false)}
        assertEquals("old",local)
        rename(true);assertEquals("new",local)
    }
    @Test fun independentTracksArePreserved(){
        assertEquals(setOf("b"),restoreMutedKey(setOf("a","b"),emptySet(),"a"))
        assertEquals(setOf("a"),restoreMutedKey(emptySet(),setOf("a","b"),"a"))
    }
}
