package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class PublicStreamWindowTest {
    private var clock = 0L
    private val w = PublicStreamWindow { clock }
    private var calls = 0
    private fun read(id:String=BD, track:String="1", tier:String="128") =
        w.resolve(id,track,tier) { (++calls).toString() }

    @Test fun exactPublicStreamOnly() {
        assertEquals("1",read())
        assertEquals("1",read())
        assertEquals("2",read(KW))
        assertEquals("3",read(track="2"))
        assertEquals("4",read(tier="320"))
        assertEquals("5",read())
    }
    @Test fun timeoutAndFailedOpensAreNotReplayed() {
        assertNull(w.resolve(BD,"1","128") { null })
        assertEquals("1",read())
        clock=44999
        assertEquals("1",read())
        clock++
        assertEquals("2",read())
        w.invalidate(BD,"1")
        assertEquals("3",read())
    }
    @Test fun staleFetchCannotRepopulateAfterFailure() {
        w.resolve(BD,"1","128") { w.invalidate(BD,"1"); "bad" }
        assertEquals("1",read())
    }
}
