package btm.m.auraplayer.lyrics

import btm.m.auraplayer.data.KG
import btm.m.auraplayer.data.QS
import btm.m.auraplayer.data.Song
import org.junit.Assert.*
import org.junit.Test

/** 1.4.48: a Kugou catalogue song asks for lyrics by its own recording hash first. */
class KugouLyricHashTest {
    private val hash = "9218d81686c6ac681bc7ca621958ad6d"
    private fun kg(uri: String = "aura://catalog/kugou/32144418/$hash") = Song(32144418L, "七里香", "周杰伦", "七里香",
        uri = uri, provider = KG, cloud = true, duration = 299000)

    @Test fun hashComesOnlyFromAWellFormedKugouCatalogUri() {
        assertEquals(hash, kugouLyricHash(kg()))
        assertEquals(hash,kugouLyricHash(kg("aura://catalog/kugou_music/32144418/$hash").copy(provider="kugou_music")))
        assertNull(kugouLyricHash(kg().copy(provider="kugou_music")))
        assertEquals(hash, kugouLyricHash(kg("aura://catalog/kugou/32144418/$hash?quality=high")))
        assertEquals(hash, kugouLyricHash(kg("aura://catalog/kugou/32144418/${hash.uppercase()}")))
        assertNull(kugouLyricHash(kg("aura://catalog/kugou/32144418/bad")))
        assertNull(kugouLyricHash(kg("aura://catalog/kugou/$hash")))
        assertNull(kugouLyricHash(kg("https://cdn.example/song.mp3")))
        assertNull(kugouLyricHash(kg().copy(provider = QS)))
        assertNull(kugouLyricHash(kg().copy(cloud = false)))
    }

    @Test fun lyricsLookupStartsWithTheRecordingHashBeforeTheProviderRace() {
        val repo = java.io.File("src/main/java/btm/m/auraplayer/lyrics/LyricsRepository.kt").readText(Charsets.UTF_8)
        val hashLockup = repo.substringAfter("val kgHash = kugouLyricHash(song)").substringBefore("if (neteaseSong)")
        assertTrue(hashLockup.contains("request(0)"))
        assertTrue(hashLockup.contains("WebLyrics.byRecordingHash(kgHash, query)"))
        val recording = java.io.File("src/main/java/btm/m/auraplayer/lyrics/RecordingLyrics.kt").readText(Charsets.UTF_8)
        assertTrue(recording.contains("kugouLyricHash(song)?.let"))
    }
}