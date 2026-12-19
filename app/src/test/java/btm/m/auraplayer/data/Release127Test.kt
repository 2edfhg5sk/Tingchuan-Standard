package btm.m.auraplayer.data

import btm.m.auraplayer.download.MusicDownloads
import btm.m.auraplayer.download.downloadResults
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class Release127Test {
    private val song = Song(1, "Blue", "Echo", "天空", uri = "content://media/1", fileName = "demo.flac")
    private val other = song.copy(title = "Amber", uri = "content://media/2", fileName = "live.mp3")
    private val queue = listOf("a", "a", "b")
    private val now = 900000000L

    @Test fun waitingForPlaybackDoesNotCount() {
        val a = PlaybackAttempt(song, "script:a", 1)
        assertNull(a.accept(song.key, 1, false, false))
        assertEquals(true, a.accept(song.key, 1, true, false))
        assertNull(a.accept(song.key, 1, true, false))
    }
    @Test fun staleTokenAndOtherTrackAreIgnored() {
        val a = PlaybackAttempt(song, "script:b", 2)
        assertNull(a.accept(song.key, 1, true, false))
        assertNull(a.accept(other.key, 2, false, true))
        assertNull(a.accept(song.key, null, false, true))
        assertEquals(false, a.accept(song.key, 2, false, true))
        assertNull(a.accept(song.key, 2, true, false))
    }
    @Test fun playbackErrorOverridesInitialStartOnce() {
        val a = PlaybackAttempt(song, "script:a", 8)
        assertEquals(true, a.accept(song.key, 8, true, false))
        assertEquals(false, a.accept(song.key, 8, true, true))
        assertNull(a.accept(song.key, 8, false, true))
    }
    @Test fun dragCancellationCannotMoveDuplicate() {
        assertFalse(canCommitQueueDrag(queue, queue, 3, 1, 2, true))
        assertTrue(canCommitQueueDrag(queue, queue, 3, 1, 2, false))
    }
    @Test fun rejectChangedQueueAndHiddenTargets() {
        assertFalse(canCommitQueueDrag(queue, queue + "c", 3, 1, 2, false))
        assertFalse(canCommitQueueDrag(queue, listOf("b", "a", "a"), 3, 1, 2, false))
        assertFalse(canCommitQueueDrag(queue, queue, 2, 1, 2, false))
        assertFalse(canCommitQueueDrag(queue, queue, 3, -1, 2, false))
    }
    @Test fun scanOnlyEnabledAndDue() {
        assertFalse(FusionScript.needsCheck(false, false, 0, 0, now))
        assertTrue(FusionScript.needsCheck(true, false, now, 0, now))
        assertTrue(FusionScript.needsCheck(true, true, now, -now, now))
        assertTrue(FusionScript.needsCheck(true, true, 0, 0, now))
    }
    @Test fun sevenDayExpiryAndClockRollback() {
        assertFalse(FusionScript.needsCheck(true, true, now - 604800000, 0, now))
        assertTrue(FusionScript.needsCheck(true, true, now - 604800001, 0, now))
        assertTrue(FusionScript.needsCheck(true, true, now + 1, 0, now))
    }
    private fun record(s: Song, time: Long) = JSONObject().put("id", s.id).put("uri", s.uri)
        .put("title", s.title).put("completed", time).toString()
    @Test fun malformedRecordsDoNotHideGoodDownloads() {
        val input = listOf(5, "{", record(song.copy(uri=""), 4), record(song, 1))
        assertEquals(listOf(song.uri), MusicDownloads.decodeDownloads(input).map { it.uri })
    }
    @Test fun newestRecordWinsWithoutLosingOtherQualities() {
        val input = listOf(record(song, 1), record(other, 2), record(song.copy(title="New"), 3))
        assertEquals(listOf("New", "Amber"), MusicDownloads.decodeDownloads(input).map { it.title })
    }
    @Test fun stableDownloadOrderOnTies() {
        val list = listOf(record(other, 3), record(song, 3))
        assertEquals(MusicDownloads.decodeDownloads(list), MusicDownloads.decodeDownloads(list.reversed()))
    }
    @Test fun combineFilenameArtistAndAlbum() {
        val input = listOf(song, other)
        assertEquals(listOf(song), downloadResults(input, " ECHO  天空 FLAC ", false))
        assertTrue(downloadResults(input, "live blue", false).isEmpty())
    }
    @Test fun sortingDoesNotMutateOriginal() {
        val input = listOf(song, other)
        assertEquals(input.reversed(), downloadResults(input, "", true))
        assertSame(input, downloadResults(input, "  ", false))
        assertEquals(song, input.first())
    }
}
