package btm.m.auraplayer.data
import btm.m.auraplayer.playback.NextSlot
import org.junit.Assert.*
import org.junit.Test
import java.io.Closeable

class NextSlotTest {
    private class Item:Closeable {var closed=0; override fun close(){ closed++ }}
    @Test fun exactTransportOnlyAndOneConsumer(){
        val slot=NextSlot<Item>()
        val i=Item()
        assertTrue(slot.offer(slot.begin(),"one#input-1",i))
        assertNull(slot.take("one#input-2"))
        assertSame(i,slot.take("one#input-1"))
        assertNull(slot.take("one#input-1"))
        slot.expire(i)
        slot.shutdown()
        assertEquals(0,i.closed)
    }
    @Test fun staleWriterAndDestruction(){
        val slot=NextSlot<Item>()
        val stale=slot.begin()
        val latest=slot.begin()
        val i=Item()
        assertFalse(slot.offer(stale,"x",Item()))
        assertTrue(slot.offer(latest,"x",i))
        slot.shutdown()
        slot.expire(i)
        assertEquals(1,i.closed)
        assertFalse(slot.offer(slot.begin(),"y",Item()))
    }
    @Test fun evictionAndExpiration(){
        val slot=NextSlot<Item>()
        val i=Item()
        val j=Item()
        slot.offer(slot.begin(),"x",i)
        slot.offer(slot.begin(),"y",j)
        slot.expire(i)
        assertEquals(1,i.closed)
        slot.expire(j)
        assertEquals(1,j.closed)
        assertNull(slot.take("y"))
    }
}
