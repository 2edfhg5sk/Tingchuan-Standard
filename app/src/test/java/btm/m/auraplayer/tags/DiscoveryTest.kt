package btm.m.auraplayer.tags
import btm.m.auraplayer.data.Song
import org.junit.Assert.*
import org.junit.Test
class DiscoveryTest {
    private val first=Song(1,"稻香 - 周杰伦","","",fileName="稻香 - 周杰伦.mp3",duration=223000,uri="file:///test.mp3")
    @Test fun cleanedTitleGetsItsOwnSearchBeforeExtraArtistForms() {
        val forms=PlaybackTags.searchForms(first.copy(title="03. 稻香 (Live)【无损】",artist="周杰伦"))
        val queries=PlaybackTags.lookupQueries(forms)
        assertEquals("稻香 (Live)",queries[1])
        assertTrue("稻香 (Live) 周杰伦" in queries)
        assertFalse("稻香" == queries[1])
        assertEquals(queries.distinct(),queries)
        assertTrue(PlaybackTags.lookupQueries(listOf(first.copy(title="https://invalid"))).isEmpty())
    }
    @Test fun reverseFilenameIsReviewOnly() {
        val track=PlaybackTags.target(first)!!
        val options=PlaybackTags.searchForms(track)
        assertEquals("周杰伦",track.title)
        assertTrue(options.any { it.title=="稻香" && it.artist=="周杰伦" })
        val candidate=OnlineTagCandidate(OnlineMetadataSource.NETEASE,"a","稻香","周杰伦",durationMs=223000)
        assertNull(PlaybackTags.best(track,listOf(candidate)))
        assertEquals(listOf(candidate),PlaybackTags.rankedChoices(options.last(),listOf(candidate)))
    }
    @Test fun removesQualityNotPerformance() {
        val forms=PlaybackTags.searchForms(first.copy(title="03. 稻香 (Live)【无损】",artist="周杰伦"))
        assertTrue(forms.any { it.title=="稻香 (Live)" })
        assertFalse(forms.any { it.title=="稻香" })
    }
    @Test fun unspacedFilenameWorks() {
        val forms=PlaybackTags.searchForms(first.copy(title="苏公堤-啊Yueyue"))
        assertTrue(forms.any { it.title=="苏公堤" && it.artist=="啊Yueyue" })
    }
}
