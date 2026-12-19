package btm.m.auraplayer.ui

import org.junit.Assert.*
import org.junit.Test

class StudioCardsTest {
    @Test fun noDuplicateOrVolatileSlot() {
        val original=CardOrder.ids(listOf("FM","top","FM"))
        val loaded=CardOrder.ids(listOf("new","FM","top","FM"))
        assertEquals(3,original.distinct().size)
        assertEquals(original,loaded.drop(1))
        val moved=StudioOrder.move(original,original[0],1)
        val restored=StudioOrder.normalize(StudioOrder.merge(null,moved),loaded)
        assertEquals(moved+loaded.first(),restored)
    }
    @Test fun alwaysKeepLiveCards() {
        val obsolete=(0..200).joinToString("|")
        val newer=listOf("chart","daily","new")
        val saved=StudioOrder.merge(obsolete,newer)
        assertEquals(128,saved.split('|').size)
        assertEquals(newer,StudioOrder.normalize(saved,newer.reversed()))
    }
    @Test fun axisThresholds() {
        assertEquals(0,CardOrder.delta(9f,100,12f))
        assertEquals(1,CardOrder.delta(37f,100,12f))
        assertEquals(-2,CardOrder.delta(-220f,100,12f))
        assertEquals(0,CardOrder.delta(Float.NaN,100,12f))
    }
    @Test fun onlyDestinationCardsCanBeCustomized() {
        for(slot in listOf("artists","playlists","albums","charts","home-items","collections","editorial","unknown")){
            assertFalse(CardOrder.category("home.qq.recent",slot))
            assertFalse(CardOrder.retained("off:cards.home.qq.recent.$slot:obsolete"))
        }
        assertFalse(CardOrder.category("","quick"))
        assertTrue(CardOrder.category("home.qq.daily_radar","spotlight"))
        assertTrue(CardOrder.category("cloud.mix.shortcuts","quick"))
        assertFalse(CardOrder.retained("order:tracks.home.qq.singles"))
        assertFalse(CardOrder.retained("off:tracks.cloud.mix.continue:old"))
        assertTrue(CardOrder.retained("order:home.qq"))
        assertTrue(CardOrder.retained("order:cards.cloud.mix.shortcuts.quick"))
        assertTrue(CardOrder.retained("off:cards.home.qq.daily_radar.spotlight:top"))
        assertTrue(CardOrder.retained("off:home.mix:recent"))
    }
}
