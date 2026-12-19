package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test
class LocalArtistCreditTest {
    private fun track(id:Long,name:String)=Song(id,"title",name,"album",albumId=17,artistId=8,uri="content://local/$id",added=id)
    @Test fun splitAndDeduplicate(){
        assertEquals(listOf("不是花火呀","小田音乐社"),LocalArtistCredit.names(track(1,"不是花火呀/小田音乐社、不是花火呀")))
        assertEquals(listOf("甲","乙","丙"),LocalArtistCredit.names(track(2,"甲 feat. 乙 & 丙")))
    }
    @Test fun preserveBandsAndStructuredNames(){
        assertEquals(listOf("AC/DC","甲"),LocalArtistCredit.names(track(1,"AC/DC / 甲")))
        assertEquals(listOf("A/B","甲"),LocalArtistCredit.names(track(1,"bad").copy(artists=listOf(SongArtist(1,"A/B"),SongArtist(2,"甲")))))
    }
    @Test fun retainContributorsAndRankOrder(){
        val duet=track(2,"甲/乙")
        val solo=track(1,"乙").copy(artistId=9)
        val lib=HomeLibrary.from(listOf(duet,solo),emptySet(),emptyMap(),mapOf(solo.key to 4,duet.key to 3),0,0)
        assertEquals(listOf("乙","甲"),lib.topCredits.map{it.title})
        assertEquals(listOf("甲","乙"),lib.recentCredits.map{it.title})
        assertEquals(listOf(duet,solo),lib.topCredits.first().songs)
        assertEquals("甲/乙",lib.recentArtists.first().title)
        assertEquals(1,lib.recentAlbums.size)
        assertEquals(listOf(duet,solo),lib.recentAlbums.single().songs)
        assertNotEquals(HomeLibrary.albumKey(duet.copy(albumId=0)),HomeLibrary.albumKey(solo.copy(albumId=0)))
    }
}
