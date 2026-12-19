package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test

class Overlay205Test {
    @Test fun closestQualityWins() {
        val all = AudioQuality.labels.keys
        assertEquals(listOf("flac","320k","128k"),AudioQuality.nearest("flac24bit",listOf("320k","128k","flac")))
        assertEquals(listOf("standard","320k"),AudioQuality.nearest("128k",listOf("320k","standard")))
        for (request in all) assertEquals(request,AudioQuality.nearest(request,all).first())
        assertTrue(AudioQuality.nearest("invalid",all).isEmpty())
    }
    @Test fun noSilentGrant() {
        val x=FusionScript.Levels(listOf("128k","flac"),null)
        assertEquals(emptyList<String>(), FusionScript.downloadLevels(x,false))
        assertEquals(x.play, FusionScript.downloadLevels(x,true))
        assertTrue(FusionScript.downloadLevels(null,true).isEmpty())
        assertTrue(FusionScript.downloadLevels(x.copy(save=emptyList()),true).isEmpty())
        assertEquals(listOf("128k"),FusionScript.downloadLevels(x.copy(save=listOf("128k")),true))
    }
    @Test fun sixPlatformsAndQuality() {
        val info = listOf("wy","tx","kg","qs","bodian","kw").associateWith { FusionScript.Levels(listOf("128k"),null) }
        for (id in nativeSources) {
            assertEquals(5,FusionScript.downloadTargets(info,id,nativeSources,"128k",true).size)
            assertTrue(FusionScript.downloadTargets(info,id,nativeSources,"flac",true).isEmpty())
            assertTrue(FusionScript.downloadTargets(info,id,nativeSources,"128k").isEmpty())
            assertTrue(FusionScript.downloadTargets(info,id,listOf(id),"128k",true).isEmpty())
        }
    }
    @Test fun heartMatchesMergedList() {
        val row=Song(1,"a","","",uri="local")
        for (saved in listOf(true,false)) for (onServer in listOf(true,false)) for (muted in listOf(true,false)) {
            val rows=scopedTracks(TrackScope.ALL,if(saved) listOf(row) else emptyList(),
                if(onServer) listOf(row) else emptyList(),if(muted) setOf(row.key) else emptySet())
            assertEquals(isMergedFavorite(saved,onServer,muted),rows.isNotEmpty())
            assertTrue(rows.size<=1)
        }
    }
    @Test fun reorderWithoutChangingCloudOrDuplicatingPages() {
        val original=(1..4).map { Song(it.toLong(),"s","","",uri="u$it") }
        val order=listOf("local:u3","local:u2","local:u3","missing")
        assertEquals(listOf(3L,2L,1L,4L),orderedOverlay(original,order).map{it.id})
        assertEquals(listOf(1L,2L,3L,4L),original.map{it.id})
    }
}
