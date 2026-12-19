// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.tags

import btm.m.auraplayer.data.Song
import org.junit.Assert.*
import org.junit.Test

class BatchDecisionTest {
    private val song=Song(1,"候鸟","歌手","",duration=210000,uri="content://media/external/audio/media/1")
    private val near=OnlineTagCandidate(OnlineMetadataSource.KUWO,"7","候鸟","歌手","专辑甲",durationMs=210500)
    private val other=near.copy(source=OnlineMetadataSource.QQ_MUSIC,id="9",album="专辑乙",durationMs=210600)
    @Test fun tiedAlbumsArePrefilledInStableOrderForReview() {
        assertNull(PlaybackTags.best(song,listOf(near,other)))
        assertEquals(listOf(near,other),PlaybackTags.rankedChoices(song,listOf(other,near,other)))
        assertEquals(listOf(near,other),PlaybackTags.rankedChoices(song,listOf(near,other)))
    }
    @Test fun rankUsesReleaseYearAndRejectsLiveOrDifferentSinger() {
        val known=other.copy(year="2025")
        val rows=listOf(near,known,near.copy(artist="另一人"),near.copy(title="候鸟 (Live)"),
            near.copy(album="现场"),near.copy(durationMs=250000))
        assertEquals(listOf(known,near),PlaybackTags.rankedChoices(song.copy(year=2025),rows))
        assertEquals(near,PlaybackTags.rankedChoices(song.copy(artist=""),listOf(near)).first())
    }
    @Test fun changingCandidateAndUndoOnlyAffectBatchAdditions() {
        val orig=AudioTagDocument(mapOf(AudioTagField.ARTIST to "手填", AudioTagField.LYRICS to "原歌词"),null)
        val first=AudioTagDocument(mapOf(AudioTagField.ALBUM to "甲",AudioTagField.YEAR to "2020"),null)
        val second=AudioTagDocument(mapOf(AudioTagField.ALBUM to "乙",AudioTagField.ARTIST to "平台"),null)
        val auto=PlaybackTags.draft(orig,first)
        val added=PlaybackTags.additions(orig,auto)
        val changed=PlaybackTags.revise(auto,added,second)
        assertEquals("乙",changed[AudioTagField.ALBUM])
        assertEquals("",changed[AudioTagField.YEAR])
        assertEquals("手填",changed[AudioTagField.ARTIST])
        assertEquals("原歌词",changed[AudioTagField.LYRICS])
        val undo=PlaybackTags.revise(auto,added,AudioTagDocument(emptyMap(),null))
        for (field in AudioTagField.entries) assertEquals(orig[field],undo[field])
        assertTrue(runCatching { PlaybackTags.revise(auto.edited(AudioTagField.ALBUM,"手改"),added,second) }.isFailure)
    }
    @Test fun replacementStillUndoesBackToTheFirstDocumentAfterRestart() {
        val original=AudioTagDocument(mapOf(AudioTagField.TITLE to "本地"),null)
        val first=original.edited(AudioTagField.ALBUM,"自动").edited(AudioTagField.YEAR,"2022")
        val second=original.edited(AudioTagField.ALBUM,"人工筛选").edited(AudioTagField.TRACK,"3")
        val changes=TagReceipt.changes(first,PlaybackTags.additions(original,first),second)
        assertEquals(setOf(AudioTagField.ALBUM,AudioTagField.TRACK),changes.keys)
        val hash=ByteArray(32) { it.toByte() }
        val (fields,digest)=requireNotNull(TagReceipt.decode(TagReceipt.encode(changes,hash)))
        assertArrayEquals(hash,digest)
        val undone=PlaybackTags.revise(second,fields,AudioTagDocument(emptyMap(),null))
        for (key in AudioTagField.entries) assertEquals(original[key],undone[key])
        assertTrue(TagReceipt.changes(second,fields,undone).isEmpty())
    }
    @Test fun corruptReceiptCannotClearLyricsOrSubsequentEdits() {
        assertNull(TagReceipt.decode("invalid"))
        val raw=TagReceipt.encode(mapOf(AudioTagField.TITLE to "first"),ByteArray(32))
        assertNull(TagReceipt.decode(raw.replace("TITLE","LYRICS")))
        assertNull(TagReceipt.decode(raw.replace("sha256","broken")))
        val after=AudioTagDocument(mapOf(AudioTagField.TITLE to "new edit"),null)
        assertTrue(runCatching { PlaybackTags.revise(after,TagReceipt.decode(raw)!!.first,after) }.isFailure)
    }
    @Test fun coverOnlyFilesCanBeRestoredAndExistingArtIsNotReplaced() {
        val art=TagCover(byteArrayOf(1,2,3),"image/png")
        val existing=TagCover(byteArrayOf(7),"image/jpeg")
        val empty=AudioTagDocument(emptyMap(),null)
        assertSame(art,PlaybackTags.draft(empty,empty.copy(cover=art)).cover)
        assertSame(existing,PlaybackTags.draft(empty.copy(cover=existing),empty.copy(cover=art)).cover)
        val receipt=TagReceipt.encode(emptyMap(),ByteArray(32),true)
        assertTrue(TagReceipt.decode(receipt)!!.third)
        val filled=song.copy(year=2023,album="甲",track=9,composer="A",albumArtist="A",fileName="song.mp3")
        assertEquals(listOf(filled),PlaybackTags.batch(listOf(filled)))
        assertTrue(OnlineTagMetadataClient.catalogArtUrl("https://p1.music.126.net/cover.jpg"))
        assertFalse(OnlineTagMetadataClient.catalogArtUrl("https://p1.music.126.net.example.org/cover.jpg"))
        assertFalse(OnlineTagMetadataClient.catalogArtUrl("http://127.0.0.1/cover.jpg"))
    }
    @Test fun sameRecordingWithMetadataBeatsAnEmptyAlbumPlaceholder() {
        assertEquals(near,PlaybackTags.rankedChoices(song,listOf(near.copy(album="",id="2",durationMs=song.duration),near)).first())
    }
}
