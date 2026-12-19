package btm.m.auraplayer.data
import btm.m.auraplayer.playback.StreamQuality
import org.junit.Assert.*
import org.junit.Test

class Quality206Test {
    @Test fun labelFollowsFileNotRequest() {
        assertEquals("320k",AudioQuality.measuredLevel("128k","mp3",320000,0))
        assertEquals("128k",AudioQuality.measuredLevel("high","aac",128000,0))
        assertEquals("flac24bit",AudioQuality.measuredLevel("flac","flac",0,24))
        assertNull(AudioQuality.measuredLevel("standard","m4a",192000,0))
        assertNull(AudioQuality.measuredLevel(null,"mp3",320000,0))
    }
    @Test fun allPlaybackTiersAreOrderedByDistanceForEarlyExit() {
        for(target in StreamQuality.entries) for(plugin in listOf(false,true)) {
            val ordered=SourceQuality.choices(target,plugin,emptyList(),null)
            val distances=ordered.map{DefaultUpgrade.distance(requireNotNull(SourceQuality.codeRank(it)),target)}
            assertEquals(distances.sorted(),distances)
        }
    }
}
