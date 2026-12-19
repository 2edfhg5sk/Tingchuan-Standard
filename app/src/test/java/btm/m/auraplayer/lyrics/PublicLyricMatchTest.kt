package btm.m.auraplayer.lyrics

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class PublicLyricMatchTest {
    private fun track(name: String = "Light", singer: String = "May", album: String = "Days",
                      seconds: Double = 180.0, text: String = "[00:02.30]one") =
        JSONObject().put("trackName", name).put("artistName", singer).put("albumName", album)
            .put("duration", seconds).put("syncedLyrics", text).put("id", 1)

    private fun found(vararg results: JSONObject, ms: Long = 180000, album: String = "Days"): String? {
        val q = NcmLyrics.Query("Light","May",album,ms)
        val data = results.joinToString(",", "[", "]")
        return WebLyrics.search(data,q)?.body
    }

    @Test fun liveBeforeStudioMustNotWinATie() {
        assertEquals("[00:02.30]one",found(track("Light (Live)",text="[00:01.00]live"),track()))
    }
    @Test fun artistPrefixAndTitleSubstringAreNotIdentities() {
        assertNull(found(track(singer="Maybe")))
        assertNull(found(track(name="Daylight")))
    }
    @Test fun noDurationNeedsAlbumAndUnambiguousTiming() {
        assertNotNull(found(track(),ms=0))
        assertNull(found(track(),ms=0,album=""))
        assertNull(found(track(),track(seconds=198.0),ms=0))
    }
    @Test fun disallowMetadataOnlyOrOutOfRange() {
        assertNull(found(track(text="[ar:May]")))
        assertNull(found(track(seconds=189.0)))
        assertNull(found(track(seconds=185.12)))
        assertNull(found(track().put("instrumental",true)))
    }
    @Test fun knownLengthAllowsDifferentAlbum() {
        assertNotNull(found(track(album="Best Of", seconds=179.9),album=""))
    }

    @Test fun missExpiresAndRetryIsScopedToOneRecording() {
        val miss = Any()
        val cache = LyricResultCache<Any>(4,miss)
        cache.put("x",miss)
        cache.put("y",miss)
        assertSame(miss,cache.get("x",false,System.nanoTime()))
        assertNull(cache.get("x",true,System.nanoTime()))
        assertSame(miss,cache.get("y",false,System.nanoTime()))
        assertNull(cache.get("y",false,System.nanoTime()+31_000_000_000L))
    }
    @Test fun staleFailureCannotReplaceResolvedLyrics() {
        val miss = Any()
        val good = Any()
        val cache = LyricResultCache<Any>(2,miss)
        cache.put("a",good)
        cache.put("a",miss)
        assertSame(good,cache.get("a",true,System.nanoTime()))
        cache.put("b",miss)
        cache.put("c",miss)
        assertNull(cache.get("a",false,System.nanoTime()))
    }
    @Test fun malformedAndUnknownMetadataAreNotEvidence() {
        assertNull(found(track(album="<unknown>"),ms=0,album="<unknown>"))
        assertNull(found(track(text="[00:02.30]   ")))
        assertNull(WebLyrics.search("not json",NcmLyrics.Query("a","b","c",1)))
    }
    @Test fun preferClosestOtherwiseEqualMatch() {
        assertEquals("[00:02.30]one",found(track(seconds=179.0,text="[00:10.20]farther"),track()))
    }
}
