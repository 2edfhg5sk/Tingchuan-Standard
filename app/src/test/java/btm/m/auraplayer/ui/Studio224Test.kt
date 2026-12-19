package btm.m.auraplayer.ui

import btm.m.auraplayer.data.AudioQuality
import btm.m.auraplayer.data.FusionScript
import org.junit.Assert.*
import org.junit.Test

class Studio224Test {
    @Test fun restoredOrder() {
        assertEquals(listOf("b","a","new"),StudioOrder.normalize("b|missing|b|a",listOf("a","b","new","a")))
        assertEquals("c|hidden|a|b",StudioOrder.merge("a|hidden|b|c",listOf("c","a","b")))
        assertEquals("c|hidden|b|a",StudioOrder.merge("c|hidden|a|b",listOf("c","b","a","b")))
    }
    @Test fun boundedMoves() {
        val ids=listOf("a","b","c")
        assertEquals(listOf("b","c","a"),StudioOrder.move(ids,"a",22))
        assertEquals(listOf("c","a","b"),StudioOrder.move(ids,"c",-9))
        assertEquals(ids,StudioOrder.move(ids,"x",2))
        assertEquals(emptyList<String>(),StudioOrder.move(emptyList(),"a",1))
    }
    @Test fun boundedLine() {
        val x=StudioLine(-40,10,2,2,true)
        assertEquals(x,StudioLine.decode(x.encode()))
        assertEquals(x,StudioLine.decode("-222,120,2,99,1"))
        assertEquals(StudioLine(),StudioLine.decode("broken"))
    }
    @Test fun pluginLevelIsNotAnEntitlement() {
        assertEquals("standard",AudioQuality.equivalent("128k",listOf("standard")))
        assertEquals("320k",AudioQuality.equivalent("high",listOf("320k","flac")))
        assertNull(AudioQuality.equivalent("flac24bit",listOf("super","flac")))
        assertEquals("super",AudioQuality.equivalent("super",listOf("flac","super")))
        val deny=FusionScript.Levels(listOf("high"),emptyList())
        assertNull(AudioQuality.equivalent("320k",FusionScript.downloadLevels(deny,true)))
        assertNull(AudioQuality.equivalent("320k",FusionScript.downloadLevels(deny.copy(save=null),false)))
    }
}
