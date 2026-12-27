// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.lyrics

import btm.m.auraplayer.data.*
import btm.m.auraplayer.playback.*
import io.github.proify.lyricon.provider.RemotePlayer
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class Lyricon69Test {
    private val opts = LyriconOptions(enabled = true)
    private val track = Song(25, "山间来信", "听川", "测试", duration = 5000L, uri = "file:///private/never-share.wav")
    private val line = LyricLine("山川", "mountains", "shan chuan", 100, 1000, true,
        intArrayOf(100, 500), intArrayOf(500, 950), intArrayOf(1, 2)).apply {
        bg = LyricLine("风", null, 200, 800, false, intArrayOf(200), intArrayOf(800), intArrayOf(1))
    }
    private val frame = LyriconFrame(track, listOf(line), 250L, 5000L, true, 1f, 1000L, opts)
    private val live = HyperIslandLyricsProvider.LIVE_UPDATE
    private val enhanced = HyperIslandLyricsProvider.HYPERLYRICS_ENHANCED

    @Test fun separateSwitchWorksOnAllSystemsAndSharesLegacySession() {
        val old = HyperIslandLyricsCodec.decode("""{"enabled":true,"provider":"HYPERLYRICS_ENHANCED","showTranslation":false}""")
        assertFalse(old.lyricon.enabled)
        assertNull(old.lyriconOutput(live))
        assertTrue(old.wantsNotification(live))
        assertFalse(old.wantsNotification(enhanced))
        assertFalse(old.lyriconOutput(enhanced)!!.translation)
        for (mode in HyperIslandLyricsProvider.entries) {
            val separate = old.copy(enabled = false, lyricon = opts)
            assertEquals(opts, separate.lyriconOutput(mode))
            assertFalse(separate.wantsNotification(mode))
            assertEquals(opts, separate.copy(enabled = true).lyriconOutput(mode))
            assertNull(HyperIslandLyricsConfig().lyriconOutput(mode))
        }
    }

    @Test fun preferencesRoundTripIndependentlyWithSafeBounds() {
        val cfg = HyperIslandLyricsConfig(lyricon = LyriconOptions(true, false, false, false, false, -588))
        assertEquals(cfg, HyperIslandLyricsCodec.decode(HyperIslandLyricsCodec.encode(cfg)))
        val huge = HyperIslandLyricsCodec.decode("""{"lyricon":{"offsetMs":8000}}""")
        assertEquals(2000, huge.lyricon.offsetMs)
        assertFalse(huge.lyricon.enabled)
        assertEquals(-2000, opts.copy(offsetMs = -99999).safe().offsetMs)
        assertFalse(HyperIslandLyricsCodec.decode("malformed").lyricon.enabled)
    }

    @Test fun opaqueIdAndFullSyllablesTranslationDuetRoma() {
        val song = frame.payload()!!
        assertFalse(song.id.orEmpty().contains("private"))
        assertNotNull(song.id)
        assertEquals(song.id, frame.copy(positionMs = 999L).payload()!!.id)
        assertNotEquals(song.id, frame.copy(song = track.copy(uri = "content://other")).payload()!!.id)
        val row = song.lyrics!!.single()
        assertEquals("山川", row.text)
        assertTrue(row.isAlignedRight)
        assertEquals("风", row.secondary)
        assertEquals(200L, row.secondaryWords!!.single().begin)
        assertEquals("mountains", row.translation)
        assertEquals("shan chuan", row.roma)
        assertEquals(listOf("山", "川"), row.words!!.map { it.text })
        assertEquals(listOf(100L, 500L), row.words!!.map { it.begin })
    }

    @Test fun disabledFieldsAreNotSentAndCorruptTimingsFallBackToLines() {
        val plain = frame.copy(options = LyriconOptions(true, false, false, false, false)).payload()!!.lyrics!!.single()
        assertEquals("山川", plain.text)
        assertTrue(plain.words.isNullOrEmpty())
        assertTrue(plain.secondaryWords.isNullOrEmpty())
        assertTrue(plain.secondary.isNullOrEmpty())
        assertTrue(plain.translation.isNullOrEmpty())
        assertTrue(plain.roma.isNullOrEmpty())
        assertFalse(plain.isAlignedRight)
        val broken = LyricLine("山🌊川", null, 200, 900, false, intArrayOf(210, 350), intArrayOf(340, 800), intArrayOf(2, 4))
        val blank = LyricLine(" ", null, 50, 600, false, null, null, null)
        val rows = frame.copy(lyrics = listOf(broken, blank, line)).payload()!!.lyrics!!
        assertEquals(2, rows.size)
        assertEquals(100L, rows.first().begin)
        assertEquals("山🌊川", rows.last().text)
        assertTrue(rows.last().words.isNullOrEmpty())
        assertNull(frame.copy(song = null).payload())
    }

    @Test fun offsetSpeedPauseAndDurationAreAppliedOnlyToOutgoingTime() {
        assertEquals(250L, frame.position(500L))
        assertEquals(250L, frame.copy(playing = false).position(9000L))
        assertEquals(0L, frame.copy(options = opts.copy(offsetMs = -900)).position(1250L))
        assertEquals(950L, frame.copy(speed = 2f, options = opts.copy(offsetMs = 200)).position(1250L))
        assertEquals(5000L, frame.position(9999L))
        assertEquals(5000L, frame.copy(durationMs = 0L).duration)
        assertEquals(250L, frame.positionMs)
    }

    @Test fun hyperLyricsUsesOriginalClockAndDoesNotRepublishIdenticalLyrics() {
        val calls = mutableListOf<Pair<String, Any?>>()
        val fake = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(RemotePlayer::class.java)) { _, method, args ->
            calls += method.name to args?.firstOrNull()
            true
        } as RemotePlayer
        val remote = LyriconPublisher(fake)
        val first = frame.copy(hyperLyrics = true, positionMs = 500L, options = opts.copy(offsetMs = 0))
        remote.publish(first, 5000L)
        remote.publish(first.copy(positionMs = 750L, lyrics = ArrayList(first.lyrics)), 5250L)
        assertEquals(1, calls.count { it.first == "setSong" })
        assertEquals(listOf(500L, 750L), calls.filter { it.first == "setPosition" }.map { it.second })
        assertEquals(listOf("setPlaybackState", "setPosition"), calls.takeLast(2).map { it.first })
        assertFalse(calls.any { it.first == "seekTo" })
    }

    @Test fun failedSendIsNotCachedAsASuccess() {
        var calls = 0
        val fake = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(RemotePlayer::class.java)) { _, method, _ ->
            method.name != "setSong" || ++calls > 1
        } as RemotePlayer
        val remote = LyriconPublisher(fake)
        assertTrue(runCatching { remote.publish(frame, 1000L) }.isFailure)
        assertEquals(0, remote.lineCount)
        remote.publish(frame, 1020L)
        assertEquals(2, calls)
        assertEquals(1, remote.lineCount)
    }

    @Test fun dedupTicksResendLyricsSeekPauseClearAndReconnect() {
        val calls = mutableListOf<Pair<String, Any?>>()
        val fake = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(RemotePlayer::class.java)) { _, method, args ->
            calls += method.name to args?.firstOrNull()
            true
        } as RemotePlayer
        val remote = LyriconPublisher(fake)
        remote.publish(frame, 1000)
        remote.publish(frame.copy(song = track.copy()), 1070)
        remote.publish(frame, 1250)
        assertEquals(1, calls.count { it.first == "setSong" })
        assertEquals(2, calls.count { it.first == "setPosition" })
        val paused = frame.copy(positionMs = 3750L, playing = false, at = 1300L)
        remote.publish(paused, 1300)
        assertTrue(calls.contains("seekTo" to 3750L))
        assertTrue(calls.contains("setPlaybackState" to false))
        val count = calls.size
        remote.publish(paused, 2000)
        assertEquals(count, calls.size)
        remote.publish(paused.copy(options = opts.copy(translation = false)), 2200)
        assertEquals(2, calls.count { it.first == "setSong" })
        assertTrue(calls.contains("setDisplayTranslation" to false))
        remote.publish(frame.copy(song = null), 2250)
        assertEquals("setSong" to null, calls.last())
        assertEquals(0, remote.lineCount)
        val reconnected = LyriconPublisher(fake)
        reconnected.publish(frame, 2900)
        assertEquals(4, calls.count { it.first == "setSong" })
        assertEquals(1, reconnected.lineCount)
        assertTrue(calls.contains("setPosition" to 2150L))
    }
}
