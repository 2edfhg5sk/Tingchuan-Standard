package btm.m.auraplayer.playback

import androidx.media3.datasource.DataSpec
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlaybackAudioCacheTest {
    @get:Rule val folders = TemporaryFolder()
    @Test fun onlyExactNonTrialStreamsCanSupplyTheRequestedTier() {
        for (host in listOf("netease", "qqmusic")) {
            val key = checkNotNull(playbackAudioCacheKey(host, "42", "lossless", "fixture"))
            val lossless = StreamInfo("lossless", "flac", 940000, 44100, 16)
            assertTrue(lossless.fitsCacheKey(key))
            assertFalse(lossless.copy(isTrial = true).fitsCacheKey(key))
            assertFalse(lossless.copy(level = "standard", codec = "mp3", bitrate = 128000).fitsCacheKey(key))
            assertFalse(lossless.copy(codec = "AAC").fitsCacheKey(key))
            assertFalse(lossless.fitsCacheKey(""))
        }
    }
    @Test fun streamObservationHistoryIsBoundedAndKeepsRecentlyUsedTracks() {
        val recent = recentStreams<Int>()
        val info = StreamInfo("standard", "mp3", 128000, 44100)
        repeat(8192) { recent[it] = info; assertNotNull(recent[0]) }
        assertTrue(recent.size <= 256)
        assertNull(recent[1]);assertNotNull(recent[8191])
    }

    @Test fun finiteStreamsWithoutAContentLengthStillWriteFragments() {
        val flags = playbackAudioCacheFlags(DataSpec.FLAG_DONT_CACHE_IF_LENGTH_UNKNOWN or DataSpec.FLAG_ALLOW_GZIP)
        assertEquals(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION or DataSpec.FLAG_ALLOW_GZIP, flags)
    }

    @Test fun cloudCacheDistinguishesQualityForBothNeteaseAndQq() {
        assertEquals("aura://netease/42?quality=lossless", playbackAudioCacheKey("netease", "42", "lossless"))
        assertNotEquals(playbackAudioCacheKey("netease", "42", "standard"), playbackAudioCacheKey("netease", "42", "lossless"))
        assertEquals("aura://qqmusic/test?quality=lossless", playbackAudioCacheKey("qqmusic", "test", "lossless"))
        assertNotEquals(playbackAudioCacheKey("qqmusic", "test", "standard"), playbackAudioCacheKey("qqmusic", "test", "lossless"))
        assertEquals("aura://qqmusic/test?quality=lossless&scope=q10086", playbackAudioCacheKey("qqmusic", "test", "lossless", "q10086"))
        assertNull(playbackAudioCacheKey("local", "42", "standard"))
    }

    @Test fun migrationKeepsMedia3UidAndAudioSpansTogether() {
        val legacy = folders.newFolder("legacy")
        val persistent = folders.root.resolve("persistent")
        legacy.resolve("123.uid").createNewFile()
        legacy.resolve("0").mkdirs()
        legacy.resolve("0/0.0.1.v3.exo").writeText("cached bytes")
        assertEquals(persistent, migratePlaybackAudioCache(legacy, persistent))
        assertTrue(persistent.resolve("123.uid").isFile)
        assertEquals("cached bytes", persistent.resolve("0/0.0.1.v3.exo").readText())
        assertFalse(legacy.exists())
        assertEquals(persistent, migratePlaybackAudioCache(legacy, persistent))
    }

    @Test fun codecAndBitrateConflictsPreventReusingHighTierBytes() {
        val hi = checkNotNull(playbackAudioCacheKey("netease", "42", "lossless", "fixture"))
        assertFalse(StreamInfo("lossless","audio/mpeg",128000,44100).fitsCacheKey(hi))
        assertFalse(StreamInfo("lossless","",0,0).fitsCacheKey(hi))
        assertTrue(StreamInfo("lossless","audio/flac",0,44100).fitsCacheKey(hi))
        val high = checkNotNull(playbackAudioCacheKey("qqmusic", "ab", "exhigh", "fixture"))
        assertFalse(StreamInfo("exhigh","mp3",128000,44100).fitsCacheKey(high))
        assertTrue(StreamInfo("exhigh","mp3",320000,44100).fitsCacheKey(high))
    }

}
