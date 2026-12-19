package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test

class TierWindowTest {
    private val w=TierWindow<String>()
    private val key=TierWindow.Key("qq:X",120000,"one","320k")
    @Test fun noCrossRecordingOrSourceReuse() {
        w.remember(key,"hit",100)
        for(other in listOf(key.copy(duration=90000),key.copy(track="bd:X"),key.copy(source="two"),key.copy(level="flac")))
            assertNull(w.hit(other,101))
        assertEquals("hit",w.hit(key,60099))
        assertNull(w.hit(key,60100))
    }
    @Test fun failedTierDoesNotEvictFallback() {
        val other=key.copy(level="flac")
        w.remember(key,"hit",0)
        w.remember(other,null,0)
        assertTrue(w.cooling(other,29999))
        assertFalse(w.cooling(key,29999))
        assertFalse(w.cooling(other,30000))
        assertEquals("hit",w.hit(key,30000))
        w.invalidate("one")
        assertNull(w.hit(key,30001))
    }
    @Test fun boundedAndResettable() {
        w.remember(key,"hit",0)
        for(i in 1..48) w.remember(key.copy(duration=i.toLong()),"value",1)
        assertNull(w.hit(key,2))
        w.clear()
        assertNull(w.hit(key.copy(duration=2L),3))
    }
    @org.junit.Test fun discardOnlyCheckedInstanceAndKeepOtherSource() {
        val window=TierWindow<String>()
        val k=TierWindow.Key("track",1000L,"source","auto:1")
        val b=k.copy(source="other")
        val old=String(charArrayOf('a'))
        val fresh=String(charArrayOf('a'))
        window.remember(k,old,1L)
        window.remember(b,old,1L)
        window.remember(k,fresh,2L)
        window.discard(k,old)
        org.junit.Assert.assertSame(fresh,window.hit(k,3L))
        window.discard(k,fresh)
        org.junit.Assert.assertNull(window.hit(k,4L))
        org.junit.Assert.assertSame(old,window.hit(b,4L))
        window.invalidate("other")
        org.junit.Assert.assertNull(window.hit(b,5L))
    }
}
