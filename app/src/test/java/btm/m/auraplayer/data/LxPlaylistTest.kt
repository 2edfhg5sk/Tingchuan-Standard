package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

class LxPlaylistTest {
    private val wy="""{"name":"晴天","source":"wy","interval":"04:30","meta":{"songId":2668397359}}"""
    @Test fun compressedBackupAndDeduplication(){
        val json="""{"type":"playList_v2","data":[{"name":"测试","list":[$wy,$wy,{"source":"local"}]},{"name":"QQ","list":[{"name":"歌","source":"tx","meta":{"songId":"abc123","id":123}}]}]}"""
        val bytes=ByteArrayOutputStream()
        GZIPOutputStream(bytes).use {it.write(json.toByteArray())}
        val result=LxPlaylist.read(bytes.toByteArray().inputStream())
        assertEquals(2,result.lists.size)
        assertEquals(1,result.skipped)
        assertEquals(1,result.duplicates)
        assertEquals(270000L,result.lists.first().songs.single().duration)
        assertEquals("aura://qqmusic/abc123",result.lists.last().songs.single().uri)
        assertTrue(result.lists.all{it.songs.single().canRestoreNativeFavorite()})
    }
    @Test fun flatOldAndV2(){
        val data="""{"type":"playListPart","data":{"name":"歌单","list":[{"name":"A","source":"kw","songmid":"MUSIC_1234"},{"name":"B","source":"kg","songmid":11,"hash":"0123456789abcdef0123456789abcdef"},$wy]}}"""
        val songs=LxPlaylist.read(data.byteInputStream()).lists.single().songs
        assertEquals(listOf(KW,KG,"netease"),songs.map{it.provider})
        assertEquals(3,songs.map{it.key}.distinct().size)
    }
    @Test fun invalidLinksAreNeverUsed(){
        assertTrue(runCatching {LxPlaylist.read("""[{"source":"wy","name":"x","songmid":"file:///test"}]""".byteInputStream())}.isFailure)
    }
}
