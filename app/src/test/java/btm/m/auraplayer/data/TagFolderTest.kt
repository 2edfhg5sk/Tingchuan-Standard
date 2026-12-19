package btm.m.auraplayer.data

import btm.m.auraplayer.tags.TagFolder
import org.junit.Assert.*
import org.junit.Test

class TagFolderTest {
    @Test fun acceptsSystemAudioAcrossVolumes() {
        for (volume in listOf("external_primary","external","45AB-097C"))
            assertTrue(TagFolder.supported("content://media/$volume/audio/media/18","曲目.FLAC"))
    }
    @Test fun rejectsCollectionsNonAudioAndUntrustedUris() {
        val uri = "content://media/external/audio/media/18"
        for (bad in listOf(uri + "?x=1", uri + "/../19",uri.replace("18","0"),uri.replace("audio","images"),
            uri.replace("media/","media.fake/"),"file:///sdcard/music/song.mp3","content://media/external/audio/media"))
            assertFalse(TagFolder.supported(bad,"song.mp3"))
        assertFalse(TagFolder.supported(uri,"not-a-song.pdf"))
    }
    @Test fun matchingLabelsForPlaybackOnly() {
        val a = Song(1,"劫","王雨桐","劫 (完整版)", duration=225000,uri="test",cloud=true,provider=BD)
        val b = a.copy(title="劫 (完整版)", album="劫",provider=KW)
        assertNotNull(Recording.playbackScore(a,b))
        assertNull(Recording.bodianScore(a,b))
        for (s in listOf(b.copy(title="劫 (Live)"), b.copy(artist="歌手"),b.copy(album="现场"),b.copy(duration=227000)))
            assertNull(Recording.playbackScore(a,s))
    }
}
