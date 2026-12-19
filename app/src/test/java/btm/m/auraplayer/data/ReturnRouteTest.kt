package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test
class ReturnRouteTest {
    private val a=Song(1,"a","b","c",uri="aura://netease/1",cloud=true)
    @Test fun manualSelectionMatchesRecordingAndCurrentTransportOnly() {
        val routes=ReturnRoutes()
        val orig=a.copy(title="Sneaky Snitch",artist="Kevin MacLeod",duration=180000)
        val same=orig.copy(id=2,provider=KW,uri="aura://catalog/kuwo/2")
        fun put(record: Song, denied:Boolean=false) = routes.put(7,ReturnRoutes.Route(orig,record,"direct",denied))
        put(same)
        assertEquals(same,routes.manualCandidate(7,orig))
        assertNull(routes.manualCandidate(6,orig))
        assertNull(routes.manualCandidate(7,same))
        put(same,true);assertNull(routes.manualCandidate(7,orig))
        for (invalid in listOf(same.copy(vip=true),same.copy(cloud=false),same.copy(artist="Other"),
            same.copy(title="Sneaky Snitch (Live)"),same.copy(duration=90000))) {
            put(invalid);assertNull(routes.manualCandidate(7,orig))
        }
    }
    @Test fun roundTripAndDuplicateQueueKeys() {
        val r=ReturnRoutes()
        val x=ReturnRoutes.Route(a,a.copy(provider=KW),"script:1",true)
        val y=x.copy(tag="script:2",denied=false)
        r.put(1,x);r.put(2,y)
        assertNull(r.get(1,"wrong"))
        assertEquals(y,r.get(2,a.key))
        assertEquals(x,r.get(1,a.key))
        r.clear();assertNull(r.get(1,a.key))
    }
    @Test fun cloudTagDependsOnMembershipNotTrackType() {
        for (id in nativeSources) {
            val item=a.copy(provider=id)
            assertEquals("本机",playlistOrigin(item,emptySet()))
            assertEquals("云端",playlistOrigin(item,setOf(item.key)))
            assertEquals("",playlistOrigin(item,null))
            assertEquals(listOf(item),unionTracks(listOf(item),listOf(item)))
        }
    }
    @Test fun evictsOldestWithoutStoringAudioLinks() {
        val routes=ReturnRoutes()
        for(i in 0L..96L) routes.put(i,ReturnRoutes.Route(a,a,"script:$i",false))
        assertNull(routes.get(0L,a.key))
        assertNotNull(routes.get(96L,a.key))
    }
    @Test fun firstActualArtOrOriginal() {
        assertEquals("second",pickerCover("fallback",listOf(a,a.copy(artwork="second"))))
        assertEquals("fallback",pickerCover("fallback",listOf(a)))
    }
}
